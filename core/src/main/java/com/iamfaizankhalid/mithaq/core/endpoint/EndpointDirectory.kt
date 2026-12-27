package com.iamfaizankhalid.mithaq.core.endpoint

import com.iamfaizankhalid.mithaq.core.contacts.Contact
import com.iamfaizankhalid.mithaq.core.contacts.ContactStore
import com.iamfaizankhalid.mithaq.core.identity.Identity
import com.iamfaizankhalid.mithaq.core.transport.IrohTicket
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

data class EndpointPublishResult(
    val contacts: Int,
    val stored: Int,
    val skipped: Int = 0,
    val failed: Int = 0,
) {
    /**
     * True when every eligible contact is either confirmed by at least one
     * DHT node or already current. One unconfirmed contact leaves the run
     * unconfirmed so the caller can retry only what failed.
     */
    val confirmed: Boolean get() = failed == 0
}

/**
 * Publishes and resolves signed endpoint records on the public DHT.
 *
 * Publication is opt-in and happens only when the engine starts, the network
 * changes or the user enables the setting. Lookups happen only when a
 * connection is being attempted and its saved ticket did not answer. Nothing
 * here runs on a timer or in the background.
 */
class EndpointDirectory(
    private val identity: Identity,
    private val contacts: ContactStore,
    private val dht: DhtClient,
    private val clock: () -> Long = System::currentTimeMillis,
    private val log: (String) -> Unit = {},
    private val recordTtlMs: Long = EndpointRecord.DEFAULT_TTL_MS,
    private val selectedRelays: (() -> List<String>)? = null,
) {
    private fun saltFor(ownIdentity: Identity, contact: Contact): ByteArray? = runCatching {
        EndpointLookup.pairwiseSalt(
            ownContactId = ownIdentity.contactId,
            peerContactId = contact.contactId,
            ownPrivateKey = ownIdentity.privateKey,
            peerPublicKey = contact.publicKey,
        )
    }.onFailure {
        log("endpoint refresh: could not derive lookup token: ${it.message}")
    }.getOrNull()

    /** The local key pair a contact currently knows for us. */
    private fun ownIdentityFor(contact: Contact): Identity =
        identity.handshakeIdentity(contact.knownLocalKeyId, contact.awaitingMyRotation)

    /**
     * Pairwise lookup salts a contact might still have published under.
     * Normally the contact knows our current key. While it has not learned
     * our restored key yet, use the exact old key pair recorded for it; a
     * legacy contact without a recorded key tries every retired pair.
     */
    private fun lookupSaltsFor(contact: Contact): List<ByteArray> {
        val ownIdentities = if (contact.awaitingMyRotation && contact.knownLocalKeyId == null) {
            identity.handshakeIdentities()
        } else {
            listOf(ownIdentityFor(contact))
        }
        val salts = ArrayList<ByteArray>(ownIdentities.size)
        for (ownIdentity in ownIdentities) {
            val salt = saltFor(ownIdentity, contact) ?: continue
            if (salts.none { it.contentEquals(salt) }) salts += salt
        }
        return salts
    }

    private data class PublishedRecord(
        val ownContactId: String,
        val target: ByteArray,
        val record: EndpointRecord,
        val dhtGeneration: Long,
    )

    private val publishedCache = HashMap<String, PublishedRecord>()
    private val publishedCacheLock = Any()

    private fun sameAddress(record: EndpointRecord, cached: EndpointRecord): Boolean =
        record.contactId == cached.contactId &&
            record.endpointId == cached.endpointId &&
            record.relay == cached.relay &&
            record.relays == cached.relays &&
            record.directAddresses == cached.directAddresses &&
            record.tcpAddresses == cached.tcpAddresses

    private fun renewMarginMs(): Long = (recordTtlMs / 4).coerceAtLeast(1L)

    suspend fun publishAll(local: LocalEndpoint): EndpointPublishResult {
        val issuedAt = clock()
        // One signed record per local key pair in use: restored contacts may
        // still know an older pair and verify a record under that identity.
        val records = HashMap<String, EndpointRecord?>()
        fun recordFor(ownIdentity: Identity): EndpointRecord? {
            if (records.containsKey(ownIdentity.contactId)) {
                return records[ownIdentity.contactId]
            }
            val record = runCatching {
                EndpointRecord.create(
                    identity = ownIdentity,
                    local = local,
                    issuedAt = issuedAt,
                    ttlMs = recordTtlMs,
                )
            }.onFailure {
                log("endpoint refresh: could not build record: ${it.message}")
            }.getOrNull()
            if (record != null) {
                val value = record.toBytes()
                if (Bencode.encode(value).size > Bep44.MAX_VALUE_BYTES) {
                    log("endpoint refresh: signed record is too large (${value.size} bytes)")
                    records[ownIdentity.contactId] = null
                    return null
                }
            }
            records[ownIdentity.contactId] = record
            return record
        }
        var published = 0
        var stored = 0
        var skipped = 0
        var failed = 0
        val generation = dht.configurationGeneration()
        val renewBefore = renewMarginMs()
        for (contact in contacts.all()) {
            currentCoroutineContext().ensureActive()
            if (!contact.approved || contact.blocked || contact.unpaired) continue
            if (contact.signingKey == null) continue
            val ownIdentity = ownIdentityFor(contact)
            val salt = saltFor(ownIdentity, contact) ?: continue
            val record = recordFor(ownIdentity) ?: continue
            val target = EndpointLookup.dhtTarget(ownIdentity.signingPublicKey, salt)
            val cached = synchronized(publishedCacheLock) { publishedCache[contact.contactId] }
            if (cached != null &&
                cached.dhtGeneration == generation &&
                cached.ownContactId == ownIdentity.contactId &&
                cached.target.contentEquals(target) &&
                sameAddress(record, cached.record) &&
                issuedAt < cached.record.expiresAt - renewBefore
            ) {
                skipped++
                continue
            }
            val value = record.toBytes()
            val accepted = try {
                val signature = Bep44.sign(
                    ownIdentity.signingPrivateKey,
                    salt,
                    issuedAt,
                    value,
                )
                dht.putMutable(
                    target = target,
                    key = ownIdentity.signingPublicKey,
                    salt = salt,
                    seq = issuedAt,
                    value = value,
                    signature = signature,
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                log("endpoint refresh: publish for ${contact.displayName} failed: ${error.message}")
                0
            }
            if (accepted > 0) {
                published++
                stored += accepted
                synchronized(publishedCacheLock) {
                    publishedCache[contact.contactId] = PublishedRecord(
                        ownContactId = ownIdentity.contactId,
                        target = target.copyOf(),
                        record = record,
                        dhtGeneration = generation,
                    )
                }
            } else {
                failed++
            }
        }
        if (published > 0 || skipped > 0) {
            log(
                "endpoint refresh: published current address for $published contact(s) " +
                    "to $stored DHT node(s)" +
                    if (skipped > 0) ", skipped $skipped unchanged" else "",
            )
        }
        if (failed > 0) {
            log("endpoint refresh: $failed contact(s) unconfirmed by any DHT node")
        }
        return EndpointPublishResult(published, stored, skipped, failed)
    }

    /**
     * Fetches and verifies [contact]'s current signed record, saves the ticket
     * for later dials and returns the record. Returns null on any lookup,
     * signature, identity, age or expiry failure so the caller keeps using
     * the saved ticket.
     */
    suspend fun lookup(contact: Contact): EndpointRecord? {
        val signingKey = contact.signingKey
        if (signingKey == null || signingKey.size != 32) {
            log("endpoint refresh: ${contact.displayName} has no signing key")
            return null
        }
        val salts = lookupSaltsFor(contact)
        if (salts.isEmpty()) return null
        val started = System.currentTimeMillis()
        val outcomes = coroutineScope {
            salts.map { salt ->
                async(Dispatchers.IO) {
                    val target = EndpointLookup.dhtTarget(signingKey, salt)
                    dht.getMutable(target, signingKey, salt)
                }
            }.awaitAll()
        }
        val elapsed = System.currentTimeMillis() - started
        val value = outcomes.mapNotNull { it.value }.maxByOrNull { it.seq }
        val nodes = outcomes.maxOfOrNull { it.nodes } ?: 0
        if (value == null) {
            log(
                "endpoint refresh: no record for ${contact.displayName} " +
                    "($nodes node(s), ${elapsed}ms)",
            )
            return null
        }
        val record = EndpointRecord.fromBytes(value.value)
        if (record == null) {
            log("endpoint refresh: rejected malformed record for ${contact.displayName}")
            return null
        }
        val latest = contacts.get(contact.contactId) ?: return null
        if (!latest.approved || latest.blocked || latest.unpaired) {
            log("endpoint refresh: ignored record for ${contact.displayName}: contact changed")
            return null
        }
        val now = clock()
        val reason = record.rejectionReason(latest, now)
        if (reason != null) {
            log("endpoint refresh: rejected record for ${contact.displayName}: $reason")
            return null
        }
        // The Noise handshake still authenticates the contact, so a changed
        // Iroh endpoint id is safe and can be the very thing a reinstall or a
        // restored endpoint key needs to fix.
        val recordTicket = record.toTicket()
        val merged = IrohTicket.preserveRelays(recordTicket, latest.irohTicket)
        val ticket = selectedRelays?.let { provider ->
            IrohTicket.retainRelays(merged, provider())
        } ?: merged
        if (ticket != recordTicket) {
            val hadRecordRelay = IrohTicket.relays(recordTicket).isNotEmpty()
            log(
                if (!hadRecordRelay && IrohTicket.relays(ticket).isNotEmpty()) {
                    "endpoint refresh: ${contact.displayName} record has no relay; " +
                        "keeping the previously saved selected relay"
                } else {
                    "endpoint refresh: ${contact.displayName} record relays filtered to selected relays"
                },
            )
        }
        contacts.setIroh(contact.contactId, ticket)
        val ageSeconds = ((now - record.issuedAt) / 1_000L).coerceAtLeast(0L)
        val expiresInSeconds = ((record.expiresAt - now) / 1_000L).coerceAtLeast(0L)
        log(
            "endpoint refresh: ${contact.displayName} record age=${ageSeconds}s " +
                "expiresIn=${expiresInSeconds}s relay=${record.relay ?: "none"} " +
                "relays=${record.relays.size} addrs=${record.directAddresses.size} " +
                "tcp=${record.tcpAddresses.size} nodes=$nodes ${elapsed}ms",
        )
        return record
    }
}
