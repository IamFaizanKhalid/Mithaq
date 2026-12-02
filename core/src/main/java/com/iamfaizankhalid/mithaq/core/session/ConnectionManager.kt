package com.iamfaizankhalid.mithaq.core.session

import com.iamfaizankhalid.mithaq.core.contacts.Contact
import com.iamfaizankhalid.mithaq.core.contacts.ContactStore
import com.iamfaizankhalid.mithaq.core.contacts.Endpoint
import com.iamfaizankhalid.mithaq.core.contacts.InviteCode
import com.iamfaizankhalid.mithaq.core.discovery.DiscoveredPeer
import com.iamfaizankhalid.mithaq.core.discovery.LanDiscovery
import com.iamfaizankhalid.mithaq.core.identity.ContactId
import com.iamfaizankhalid.mithaq.core.identity.Identity
import com.iamfaizankhalid.mithaq.core.noise.Noise
import com.iamfaizankhalid.mithaq.core.noise.HandshakeRejected
import com.iamfaizankhalid.mithaq.core.noise.ReplayGuard
import com.iamfaizankhalid.mithaq.core.protocol.EncryptedFrameCodec
import com.iamfaizankhalid.mithaq.core.transport.BleChannel
import com.iamfaizankhalid.mithaq.core.transport.BlePeer
import com.iamfaizankhalid.mithaq.core.transport.BleTransport
import com.iamfaizankhalid.mithaq.core.transport.DuplexChannel
import com.iamfaizankhalid.mithaq.core.transport.TcpChannel
import com.iamfaizankhalid.mithaq.core.transport.TcpTransport
import com.iamfaizankhalid.mithaq.core.util.Base32
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.io.InputStream
import java.net.SocketTimeoutException
import java.util.concurrent.ConcurrentHashMap

object Reachability {
    const val UNKNOWN = 0
    const val UNREACHABLE = 1
    const val CONNECTING = 2
    const val REACHABLE = 3
}

/**
 * Owns transport selection, connection establishment, one authenticated
 * session per contact, and reachability. Discovery is invoked only when a
 * connection is actually needed.
 */
class ConnectionManager(
    private val identity: Identity,
    private val contacts: ContactStore,
    private val transport: TcpTransport,
    private val discovery: LanDiscovery,
    private val ble: BleTransport,
    private val localCard: () -> String,
    private val discoverable: () -> Boolean,
    private val scope: CoroutineScope,
    private val localApps: () -> List<String>,
    private val host: PeerConnectionHost,
    private val hasActiveStreams: (String) -> Boolean = { false },
) : PeerConnectionHost {

    private val sessions = ConcurrentHashMap<String, PeerConnection>()
    private val connecting = ConcurrentHashMap<String, Deferred<PeerConnection>>()
    private val reachability = ConcurrentHashMap<String, Int>()
    private val upgrades: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private val sessionsLock = Any()
    private val replayGuard = ReplayGuard()

    fun start() {
        transport.start { channel -> handleInbound(channel) }
        discovery.start()
        ble.start { channel -> handleInboundBle(channel) }
    }

    fun restartBluetooth() {
        ble.stop()
        ble.start { channel -> handleInboundBle(channel) }
    }

    fun stop() {
        discovery.stop()
        transport.stop()
        ble.stop()
        sessions.values.forEach { it.close("service stopped") }
        sessions.clear()
        upgrades.clear()
    }

    fun activeEndpoint(contactId: String): Endpoint? =
        sessions[contactId]?.takeIf { it.isAlive() }?.endpoint

    fun currentReachability(contactId: String): Int =
        if (sessions[contactId]?.isAlive() == true) Reachability.REACHABLE
        else reachability[contactId] ?: Reachability.UNKNOWN

    fun setReachability(contactId: String, code: Int) {
        reachability[contactId] = code
        host.onReachability(contactId, code)
    }

    fun requestReachability(contactId: String) {
        if (contacts.get(contactId) == null) return
        if (sessions[contactId]?.isAlive() == true) {
            setReachability(contactId, Reachability.REACHABLE)
            return
        }
        setReachability(contactId, Reachability.CONNECTING)
        scope.launch {
            runCatching { ensureConnection(contactId) }
                .onFailure {
                    setReachability(contactId, Reachability.UNREACHABLE)
                    host.onLog("reachability: $contactId failed: ${it.message}")
                }
                .onSuccess { setReachability(contactId, Reachability.REACHABLE) }
        }
    }

    fun broadcastAvailability() {
        val apps = localApps()
        sessions.values.forEach { it.sendAvailability(apps) }
    }

    suspend fun ensureConnection(contactId: String): PeerConnection {
        val contact = contacts.get(contactId)
            ?: throw IOException("unknown contact")
        if (contact.blocked) throw IOException("contact is blocked")
        sessions[contactId]?.takeIf { it.isAlive() }?.let { return it }
        val deferred = synchronized(sessionsLock) {
            connecting[contactId] ?: scope.async { connect(contact) }.also {
                connecting[contactId] = it
            }
        }
        try {
            return deferred.await()
        } finally {
            synchronized(sessionsLock) {
                if (connecting[contactId] === deferred) connecting.remove(contactId)
            }
        }
    }

    fun find(contactId: String): PeerConnection? =
        sessions[contactId]?.takeIf { it.isAlive() }

    fun allSessions(): List<PeerConnection> = sessions.values.filter { it.isAlive() }

    private suspend fun connect(contact: com.iamfaizankhalid.mithaq.core.contacts.Contact): PeerConnection {
        setReachability(contact.contactId, Reachability.CONNECTING)
        val endpoints = LinkedHashMap<String, Endpoint>()
        contact.lastEndpoint?.let { endpoints[it.label()] = it }
        val probed = runCatching {
            discovery.probe(3_000, contact.contactId)
        }.getOrDefault(emptyList())
        probed.forEach { endpoints[it.endpoint.label()] = it.endpoint }

        var lastError: Exception? = null
        for (endpoint in endpoints.values) {
            try {
                val session = if (isBluetooth(endpoint.host)) {
                    dialBluetooth(contact, endpoint)
                } else {
                    dialAndHandshake(contact, endpoint)
                }
                setReachability(contact.contactId, Reachability.REACHABLE)
                return session
            } catch (error: Exception) {
                lastError = error
                host.onLog("connect: ${contact.displayName} at ${endpoint.label()} failed: ${error.message}")
            }
        }
        // No Wi-Fi path worked; try the peer if it is advertising nearby.
        repeat(3) { attempt ->
            val peer = ble.freshest(BleTransport.tagFor(contact.publicKey)) ?: return@repeat
            try {
                val session = dialBluetooth(contact, Endpoint(peer.mac, peer.psm))
                setReachability(contact.contactId, Reachability.REACHABLE)
                return session
            } catch (error: Exception) {
                lastError = error
                host.onLog("connect: ${contact.displayName} over Bluetooth failed: ${error.message}")
                delay(600L * (attempt + 1))
            }
        }
        setReachability(contact.contactId, Reachability.UNREACHABLE)
        throw IOException("no reachable endpoint for ${contact.contactId}", lastError)
    }

    private suspend fun dialAndHandshake(
        contact: com.iamfaizankhalid.mithaq.core.contacts.Contact,
        endpoint: Endpoint,
    ): PeerConnection {
        val channel = transport.dial(endpoint)
        try {
            channel.output.write(Base32.decode(identity.contactId))
            channel.output.flush()
            val result = Noise.initiate(
                local = identity,
                remotePublicKey = contact.publicKey,
                initiatorContactId = identity.contactId,
                responderContactId = contact.contactId,
                input = channel.input,
                output = channel.output,
            )
            channel.setReadTimeout(0)
            val session = PeerConnection(
                contactId = contact.contactId,
                initiatedLocally = true,
                endpoint = endpoint,
                transport = PeerTransport.WI_FI,
                channel = channel,
                codec = EncryptedFrameCodec(result.channel),
                handshakeHash = result.handshakeHash,
                host = this,
            )
            return adopt(session)
        } catch (error: Exception) {
            runCatching { channel.close() }
            throw error
        }
    }

    /** One-tap pairing and connection over Bluetooth LE, no Wi-Fi needed. */
    suspend fun addBluetooth(peer: BlePeer): Pair<String, String> = withContext(Dispatchers.IO) {
        val contactId = runCatching {
            val channel = ble.dial(peer.mac, peer.psm)
            channel.setReadTimeout(5_000)
            try {
                val card = exchangeCards(channel)
                if (card.contactId == identity.contactId) {
                    return@runCatching ""
                }
                val existing = contacts.get(card.contactId)
                if (existing != null && !existing.publicKey.contentEquals(card.publicKey)) {
                    return@runCatching "!"
                }
                channel.setReadTimeout(0)
                channel.output.write(2)
                channel.output.write(Base32.decode(identity.contactId))
                channel.output.flush()
                val result = Noise.initiate(
                    local = identity,
                    remotePublicKey = card.publicKey,
                    initiatorContactId = identity.contactId,
                    responderContactId = card.contactId,
                    input = channel.input,
                    output = channel.output,
                )
                val session = PeerConnection(
                    contactId = card.contactId,
                    initiatedLocally = true,
                    endpoint = Endpoint(peer.mac, peer.psm),
                    transport = PeerTransport.BLUETOOTH,
                    channel = channel,
                    codec = EncryptedFrameCodec(result.channel),
                    handshakeHash = result.handshakeHash,
                    host = this@ConnectionManager,
                )
                if (contacts.get(card.contactId) == null) {
                    contacts.add(card.contactId, card.displayName, card.publicKey, Endpoint(peer.mac, peer.psm))
                }
                adopt(session)
                card.contactId
            } catch (error: Exception) {
                runCatching { channel.close() }
                throw error
            }
        }.getOrElse { error ->
            host.onLog("bluetooth: ${peer.name} failed: ${error.message}")
            return@withContext "" to (error.message ?: "Could not reach ${peer.name}")
        }
        if (contactId.isEmpty()) return@withContext "" to "Could not reach ${peer.name}"
        if (contactId == "!") return@withContext "" to "That contact already exists with a different key"
        val contact = contacts.get(contactId)
        return@withContext contactId to (contact?.displayName ?: peer.name)
    }

    private suspend fun dialBluetooth(contact: Contact, endpoint: Endpoint): PeerConnection =
        withContext(Dispatchers.IO) {
            val peer = ble.freshest(BleTransport.tagFor(contact.publicKey))
                ?: throw IOException("${contact.displayName} is not reachable over Bluetooth")
            val channel = ble.dial(peer.mac, peer.psm)
            channel.setReadTimeout(5_000)
            try {
                val card = exchangeCards(channel)
                if (card.contactId != contact.contactId ||
                    !card.publicKey.contentEquals(contact.publicKey)
                ) {
                    throw IOException("Bluetooth peer identity changed")
                }
                contacts.updateEndpoint(contact.contactId, Endpoint(peer.mac, peer.psm))
                channel.setReadTimeout(0)
                channel.output.write(2)
                channel.output.write(Base32.decode(identity.contactId))
                channel.output.flush()
                val result = Noise.initiate(
                    local = identity,
                    remotePublicKey = contact.publicKey,
                    initiatorContactId = identity.contactId,
                    responderContactId = contact.contactId,
                    input = channel.input,
                    output = channel.output,
                )
                PeerConnection(
                    contactId = contact.contactId,
                    initiatedLocally = true,
                    endpoint = Endpoint(peer.mac, peer.psm),
                    transport = PeerTransport.BLUETOOTH,
                    channel = channel,
                    codec = EncryptedFrameCodec(result.channel),
                    handshakeHash = result.handshakeHash,
                    host = this@ConnectionManager,
                ).let { adopt(it) }
            } catch (error: Exception) {
                runCatching { channel.close() }
                throw error
            }
        }

    private fun handleInboundBle(channel: BleChannel) {
        scope.launch(Dispatchers.IO) {
            var completed = false
            scope.launch {
                delay(12_000)
                if (!completed) runCatching { channel.close() }
            }
            try {
                // Both sides speak first, so a stale queued connection can
                // never desynchronise a live one.
                writeMagic(channel)
                writeCard(channel, localCard())
                readMagic(channel)
                val type = channel.input.read()
                require(type == 1) { "not a Mithaq initiator ($type)" }
                val card = readCard(channel)
                val existing = contacts.get(card.contactId)
                if (existing?.blocked == true) {
                    host.onLog("bluetooth: blocked initiator ${card.contactId}")
                    channel.close()
                    return@launch
                }
                if (existing == null && !discoverable()) {
                    host.onLog("bluetooth: unknown initiator ${card.contactId}")
                    channel.close()
                    return@launch
                }
                if (existing != null && !existing.publicKey.contentEquals(card.publicKey)) {
                    host.onLog("bluetooth: key mismatch for ${card.contactId}")
                    channel.close()
                    return@launch
                }
                val handshakeType = channel.input.read()
                if (handshakeType != 2) {
                    host.onLog("bluetooth: unexpected handshake byte $handshakeType")
                    channel.close()
                    return@launch
                }
                val initiatorId = Base32.encode(readFully(channel.input, ContactId.BYTE_LENGTH))
                if (initiatorId != card.contactId) {
                    host.onLog("bluetooth: initiator id mismatch")
                    channel.close()
                    return@launch
                }
                var revealedKey: ByteArray? = null
                val result = Noise.respond(
                    local = identity,
                    initiatorContactId = initiatorId,
                    responderContactId = identity.contactId,
                    input = channel.input,
                    output = channel.output,
                    acceptRemote = { remoteKey ->
                        val matchesId = ContactId.fromPublicKey(remoteKey) == initiatorId
                        val matchesCard = remoteKey.contentEquals(card.publicKey)
                        if (matchesId && matchesCard) revealedKey = remoteKey.copyOf()
                        matchesId && matchesCard
                    },
                )
                channel.setReadTimeout(0)
                if (existing == null) {
                    val key = revealedKey ?: run {
                        host.onLog("bluetooth: initiator key was not revealed")
                        channel.close()
                        return@launch
                    }
                    contacts.add(
                        initiatorId,
                        card.displayName,
                        key,
                        Endpoint(channel.remoteEndpoint.host, channel.psm),
                    )
                    host.onLog("bluetooth: paired ${card.displayName} ($initiatorId)")
                }
                val session = PeerConnection(
                    contactId = initiatorId,
                    initiatedLocally = false,
                    endpoint = channel.remoteEndpoint,
                    transport = PeerTransport.BLUETOOTH,
                    channel = channel,
                    codec = EncryptedFrameCodec(result.channel),
                    handshakeHash = result.handshakeHash,
                    host = this@ConnectionManager,
                )
                adopt(session)
                completed = true
            } catch (error: Exception) {
                completed = true
                host.onLog("bluetooth: inbound failed: ${error.message}")
                runCatching { channel.close() }
            }
        }
    }

    private fun exchangeCards(channel: DuplexChannel): InviteCode.Parsed {
        writeMagic(channel)
        channel.output.write(1)
        writeCard(channel, localCard())
        readMagic(channel)
        return readCard(channel)
    }

    private fun writeMagic(channel: DuplexChannel) {
        channel.output.write(BT_MAGIC)
        channel.output.flush()
    }

    private fun readMagic(channel: DuplexChannel) {
        val magic = readFully(channel.input, BT_MAGIC.size)
        require(magic.contentEquals(BT_MAGIC)) { "not a Mithaq Bluetooth peer" }
    }

    private fun writeCard(channel: DuplexChannel, code: String) {
        val bytes = code.toByteArray(Charsets.UTF_8)
        val header = byteArrayOf(
            (bytes.size ushr 24).toByte(),
            (bytes.size ushr 16).toByte(),
            (bytes.size ushr 8).toByte(),
            bytes.size.toByte(),
        )
        channel.output.write(header)
        channel.output.write(bytes)
        channel.output.flush()
    }

    private fun readCard(channel: DuplexChannel): InviteCode.Parsed {
        val header = readFully(channel.input, 4)
        val length = ((header[0].toInt() and 0xff) shl 24) or
            ((header[1].toInt() and 0xff) shl 16) or
            ((header[2].toInt() and 0xff) shl 8) or
            (header[3].toInt() and 0xff)
        require(length in 1..8_192) { "invalid identity card" }
        val parsed = InviteCode.parse(
            readFully(channel.input, length).toString(Charsets.UTF_8),
        )
        require(ContactId.fromPublicKey(parsed.publicKey) == parsed.contactId) {
            "identity card key does not match id"
        }
        return parsed
    }

    private fun isBluetooth(host: String): Boolean = MAC.matches(host)

    private fun handleInbound(channel: DuplexChannel) {
        scope.launch(Dispatchers.IO) {
            try {
                channel.setReadTimeout(10_000)
                val initiatorBytes = readFully(channel.input, ContactId.BYTE_LENGTH)
                val initiatorId = Base32.encode(initiatorBytes)
                var contact = contacts.get(initiatorId)
                if (contact?.blocked == true) {
                    host.onLog("inbound: blocked initiator $initiatorId")
                    channel.close()
                    return@launch
                }
                // An unknown peer is accepted only if it announced itself on
                // this LAN within the nearby window and we are visible. The
                // Noise handshake still proves possession of the static key.
                val nearby = if (contact == null) {
                    if (discoverable()) {
                        discovery.known().firstOrNull { it.contactId == initiatorId }
                            ?: if (discovery.sawRecently(initiatorId)) {
                                DiscoveredPeer(
                                    contactId = initiatorId,
                                    displayName = "Mithaq ${initiatorId.takeLast(4)}",
                                    endpoint = Endpoint(channel.remoteEndpoint.host, 0),
                                    lastSeenEpochMs = System.currentTimeMillis(),
                                    publicKeyBase64 = "",
                                )
                            } else {
                                null
                            }
                    } else {
                        null
                    }
                } else {
                    null
                }
                if (contact == null && nearby == null) {
                    host.onLog("inbound: unknown initiator $initiatorId")
                    channel.close()
                    return@launch
                }
                var revealedKey: ByteArray? = null
                when (replayGuard.admit(initiatorId)) {
                    ReplayGuard.Decision.RATE_LIMITED -> {
                        host.onLog("inbound: rate limited $initiatorId")
                        channel.close()
                        return@launch
                    }
                    else -> Unit
                }
                val result = Noise.respond(
                    local = identity,
                    initiatorContactId = initiatorId,
                    responderContactId = identity.contactId,
                    input = channel.input,
                    output = channel.output,
                    acceptRemote = { remoteKey ->
                        val keyMatchesId = ContactId.fromPublicKey(remoteKey) == initiatorId
                        val keyMatchesContact = contact == null ||
                            remoteKey.contentEquals(contact!!.publicKey)
                        if (keyMatchesId && keyMatchesContact) revealedKey = remoteKey.copyOf()
                        keyMatchesId && keyMatchesContact
                    },
                    admitsFirstMessage = { msg1 ->
                        when (val decision = replayGuard.record(msg1)) {
                            ReplayGuard.Decision.ACCEPT -> null
                            ReplayGuard.Decision.REPLAY -> "replayed handshake"
                            ReplayGuard.Decision.CACHE_FULL -> "REPLAY_CACHE_FULL"
                            ReplayGuard.Decision.RATE_LIMITED -> "rate limited"
                        }
                    },
                )
                channel.setReadTimeout(0)
                if (contact == null && nearby != null) {
                    val key = revealedKey ?: run {
                        host.onLog("inbound: peer did not reveal a key")
                        channel.close()
                        return@launch
                    }
                    contacts.add(
                        initiatorId,
                        nearby.displayName,
                        key,
                        nearby.endpoint.takeIf { it.port > 0 },
                    )
                    host.onLog("inbound: paired nearby ${nearby.displayName} ($initiatorId)")
                }
                val session = PeerConnection(
                    contactId = initiatorId,
                    initiatedLocally = false,
                    endpoint = channel.remoteEndpoint,
                    transport = PeerTransport.WI_FI,
                    channel = channel,
                    codec = EncryptedFrameCodec(result.channel),
                    handshakeHash = result.handshakeHash,
                    host = this@ConnectionManager,
                )
                adopt(session)
            } catch (_: SocketTimeoutException) {
                runCatching { channel.close() }
            } catch (error: HandshakeRejected) {
                host.onLog("inbound: handshake rejected: ${error.reason}")
                runCatching { channel.close() }
            } catch (error: Exception) {
                host.onLog("inbound: handshake failed: ${error.message}")
                runCatching { channel.close() }
            }
        }
    }

    private fun adopt(session: PeerConnection): PeerConnection {
        var chosen = session
        synchronized(sessionsLock) {
            val existing = sessions[session.contactId]
            val localIsInitiator = identity.contactId < session.contactId
            if (existing != null && existing.isAlive() && existing !== session) {
                // A faster path always wins. Between two links of the same
                // kind, prefer the direction both sides expect, so a pair of
                // simultaneous dials cannot leave two sessions in place.
                val keepExisting = when {
                    existing.transport != session.transport ->
                        existing.transport.rank > session.transport.rank
                    else -> existing.initiatedLocally == localIsInitiator
                }
                if (keepExisting) {
                    session.close("duplicate connection")
                    chosen = existing
                } else {
                    existing.close("superseded by ${session.transport.label.lowercase()}")
                    sessions[session.contactId] = session
                }
            } else {
                sessions[session.contactId] = session
            }
        }
        if (chosen === session) {
            contacts.markConnected(session.contactId)
            session.sendHello()
            session.sendAvailability(localApps())
            session.start()
            host.onLog(
                "session: connected to ${session.contactId} over " +
                    "${session.transport.label} (${session.remoteApps.size} apps)",
            )
            setReachability(session.contactId, Reachability.REACHABLE)
            maybeUpgrade(session)
        }
        return chosen
    }

    /**
     * A Bluetooth connection is enough to start, but a shared LAN is faster
     * and cheaper. When a Bluetooth session is adopted, the peer with the
     * lower ContactID looks for the same contact on the local network and
     * dials it. Exactly one side dials, and the new Wi-Fi session replaces
     * the Bluetooth one instead of running beside it.
     */
    private fun maybeUpgrade(connection: PeerConnection) {
        if (connection.transport != PeerTransport.BLUETOOTH) return
        if (identity.contactId >= connection.contactId) return
        if (!upgrades.add(connection.contactId)) return
        scope.launch(Dispatchers.IO) {
            try {
                upgradeToWiFi(connection)
            } finally {
                upgrades.remove(connection.contactId)
            }
        }
    }

    private suspend fun upgradeToWiFi(bluetooth: PeerConnection) {
        val contactId = bluetooth.contactId
        var waitMs = 750L
        var probes = 0
        while (bluetooth.isAlive() && sessions[contactId] === bluetooth) {
            delay(waitMs)
            waitMs = (waitMs * 2).coerceAtMost(60_000L)
            if (!bluetooth.isAlive() || sessions[contactId] !== bluetooth) return
            // Never interrupt a stream that an application is using. Check
            // again after discovery, because a stream can open in the gap.
            if (hasActiveStreams(contactId)) continue
            val contact = contacts.get(contactId) ?: return
            val found = runCatching { discovery.probe(2_000, contactId) }
                .getOrDefault(emptyList())
                .firstOrNull { it.contactId == contactId && it.endpoint.port > 0 }
            probes++
            if (found == null) {
                if (probes == 1) {
                    host.onLog("upgrade: ${contact.displayName} not on Wi-Fi yet; will keep checking")
                }
                continue
            }
            if (hasActiveStreams(contactId) || !bluetooth.isAlive() ||
                sessions[contactId] !== bluetooth
            ) {
                continue
            }
            contacts.updateEndpoint(contactId, found.endpoint)
            host.onLog("upgrade: ${contact.displayName} found on Wi-Fi at ${found.endpoint.host}")
            try {
                val upgraded = dialAndHandshake(contact, found.endpoint)
                if (upgraded.transport == PeerTransport.WI_FI &&
                    sessions[contactId] === upgraded
                ) {
                    host.onLog("upgrade: ${contact.displayName} switched to Wi-Fi")
                    return
                }
            } catch (error: Exception) {
                host.onLog("upgrade: ${contact.displayName} Wi-Fi attempt failed: ${error.message}")
            }
        }
    }

    override fun onIncomingStream(
        connection: PeerConnection,
        remoteStreamId: Int,
        appId: String,
        streamName: String,
    ): Boolean = host.onIncomingStream(connection, remoteStreamId, appId, streamName)

    override fun onStreamData(connection: PeerConnection, remoteStreamId: Int, data: ByteArray) =
        host.onStreamData(connection, remoteStreamId, data)

    override fun onStreamClosed(connection: PeerConnection, remoteStreamId: Int, reason: String?) =
        host.onStreamClosed(connection, remoteStreamId, reason)

    override fun onAvailability(contactId: String, apps: List<String>) =
        host.onAvailability(contactId, apps)

    override fun onConnectionClosed(connection: PeerConnection, reason: String) {
        synchronized(sessionsLock) {
            if (sessions[connection.contactId] === connection) {
                sessions.remove(connection.contactId)
                reachability[connection.contactId] = Reachability.UNREACHABLE
            }
        }
        host.onReachability(connection.contactId, Reachability.UNREACHABLE)
        host.onConnectionClosed(connection, reason)
        host.onLog("session: ${connection.contactId} closed ($reason)")
    }

    override fun onReachability(contactId: String, code: Int) = host.onReachability(contactId, code)
    override fun onLog(message: String) = host.onLog(message)

    private fun readFully(input: InputStream, size: Int): ByteArray {
        val buffer = ByteArray(size)
        var offset = 0
        while (offset < size) {
            val count = input.read(buffer, offset, size - offset)
            if (count < 0) throw IOException("connection closed")
            offset += count
        }
        return buffer
    }

    companion object {
        private val MAC = Regex("^([0-9A-Fa-f]{2}:){5}[0-9A-Fa-f]{2}$")
        private val BT_MAGIC = "MTHQ-BT1".toByteArray(Charsets.US_ASCII)
    }
}
