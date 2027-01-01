package com.iamfaizankhalid.mithaq.core.endpoint

import com.iamfaizankhalid.mithaq.core.contacts.Device
import com.iamfaizankhalid.mithaq.core.contacts.DeviceStore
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
    val devices: Int,
    val stored: Int,
    val skipped: Int = 0,
    val failed: Int = 0,
) {
    /**
     * True when every eligible device is either confirmed by at least one
     * DHT node or already current. One unconfirmed device leaves the run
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
    private val devices: DeviceStore,
    private val dht: DhtClient,
    private val clock: () -> Long = System::currentTimeMillis,
    private val log: (String) -> Unit = {},
    private val recordTtlMs: Long = EndpointRecord.DEFAULT_TTL_MS,
    private val selectedRelays: (() -> List<String>)? = null,
) {
    private fun saltFor(ownIdentity: Identity, device: Device): ByteArray? = runCatching {
        EndpointLookup.pairwiseSalt(
            ownContactId = ownIdentity.contactId,
            peerContactId = device.contactId,
            ownPrivateKey = ownIdentity.privateKey,
            peerPublicKey = device.publicKey,
        )
    }.onFailure {
        log("endpoint refresh: could not derive lookup token: ${it.message}")
    }.getOrNull()

    /** The local key pair a device currently knows for us. */
    private fun ownIdentityFor(device: Device): Identity =
        identity.handshakeIdentity(device.knownLocalKeyId, device.awaitingMyRotation)

    /**
     * Pairwise lookup salts a device might still have published under.
     * Normally the device knows our current key. While it has not learned
     * our restored key yet, use the exact old key pair recorded for it; a
     * legacy device without a recorded key tries every retired pair.
     */
    private fun lookupSaltsFor(device: Device): List<ByteArray> {
        val ownIdentities = if (device.awaitingMyRotation && device.knownLocalKeyId == null) {
            identity.handshakeIdentities()
        } else {
            listOf(ownIdentityFor(device))
        }
        val salts = ArrayList<ByteArray>(ownIdentities.size)
        for (ownIdentity in ownIdentities) {
            val salt = saltFor(ownIdentity, device) ?: continue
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
        // One signed record per local key pair in use: restored devices may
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
        for (device in devices.all()) {
            currentCoroutineContext().ensureActive()
            if (!device.approved || device.blocked || device.unpaired) continue
            if (device.signingKey == null) continue
            val ownIdentity = ownIdentityFor(device)
            val salt = saltFor(ownIdentity, device) ?: continue
            val record = recordFor(ownIdentity) ?: continue
            val target = EndpointLookup.dhtTarget(ownIdentity.signingPublicKey, salt)
            val cached = synchronized(publishedCacheLock) { publishedCache[device.contactId] }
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
                log("endpoint refresh: publish for ${device.displayName} failed: ${error.message}")
                0
            }
            if (accepted > 0) {
                published++
                stored += accepted
                synchronized(publishedCacheLock) {
                    publishedCache[device.contactId] = PublishedRecord(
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
                "endpoint refresh: published current address for $published device(s) " +
                    "to $stored DHT node(s)" +
                    if (skipped > 0) ", skipped $skipped unchanged" else "",
            )
        }
        if (failed > 0) {
            log("endpoint refresh: $failed device(s) unconfirmed by any DHT node")
        }
        return EndpointPublishResult(published, stored, skipped, failed)
    }

    /**
     * Fetches and verifies [device]'s current signed record, saves the ticket
     * for later dials and returns the record. Returns null on any lookup,
     * signature, identity, age or expiry failure so the caller keeps using
     * the saved ticket.
     */
    suspend fun lookup(device: Device): EndpointRecord? {
        val signingKey = device.signingKey
        if (signingKey == null || signingKey.size != 32) {
            log("endpoint refresh: ${device.displayName} has no signing key")
            return null
        }
        val salts = lookupSaltsFor(device)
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
                "endpoint refresh: no record for ${device.displayName} " +
                    "($nodes node(s), ${elapsed}ms)",
            )
            return null
        }
        val record = EndpointRecord.fromBytes(value.value)
        if (record == null) {
            log("endpoint refresh: rejected malformed record for ${device.displayName}")
            return null
        }
        val latest = devices.get(device.contactId) ?: return null
        if (!latest.approved || latest.blocked || latest.unpaired) {
            log("endpoint refresh: ignored record for ${device.displayName}: device changed")
            return null
        }
        val now = clock()
        val reason = record.rejectionReason(latest, now)
        if (reason != null) {
            log("endpoint refresh: rejected record for ${device.displayName}: $reason")
            return null
        }
        // The Noise handshake still authenticates the device, so a changed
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
                    "endpoint refresh: ${device.displayName} record has no relay; " +
                        "keeping the previously saved selected relay"
                } else {
                    "endpoint refresh: ${device.displayName} record relays filtered to selected relays"
                },
            )
        }
        devices.setIroh(device.contactId, ticket)
        val ageSeconds = ((now - record.issuedAt) / 1_000L).coerceAtLeast(0L)
        val expiresInSeconds = ((record.expiresAt - now) / 1_000L).coerceAtLeast(0L)
        log(
            "endpoint refresh: ${device.displayName} record age=${ageSeconds}s " +
                "expiresIn=${expiresInSeconds}s relay=${record.relay ?: "none"} " +
                "relays=${record.relays.size} addrs=${record.directAddresses.size} " +
                "tcp=${record.tcpAddresses.size} nodes=$nodes ${elapsed}ms",
        )
        return record
    }
}
