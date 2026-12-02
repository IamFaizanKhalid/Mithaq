package com.iamfaizankhalid.mithaq.core.session

import com.iamfaizankhalid.mithaq.core.contacts.ContactStore
import com.iamfaizankhalid.mithaq.core.contacts.Endpoint
import com.iamfaizankhalid.mithaq.core.discovery.DiscoveredPeer
import com.iamfaizankhalid.mithaq.core.discovery.LanDiscovery
import com.iamfaizankhalid.mithaq.core.identity.ContactId
import com.iamfaizankhalid.mithaq.core.identity.Identity
import com.iamfaizankhalid.mithaq.core.noise.Noise
import com.iamfaizankhalid.mithaq.core.noise.HandshakeRejected
import com.iamfaizankhalid.mithaq.core.noise.ReplayGuard
import com.iamfaizankhalid.mithaq.core.protocol.EncryptedFrameCodec
import com.iamfaizankhalid.mithaq.core.transport.DuplexChannel
import com.iamfaizankhalid.mithaq.core.transport.TcpChannel
import com.iamfaizankhalid.mithaq.core.transport.TcpTransport
import com.iamfaizankhalid.mithaq.core.util.Base32
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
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
    private val discoverable: () -> Boolean,
    private val scope: CoroutineScope,
    private val localApps: () -> List<String>,
    private val host: PeerConnectionHost,
) : PeerConnectionHost {

    private val sessions = ConcurrentHashMap<String, PeerConnection>()
    private val connecting = ConcurrentHashMap<String, Deferred<PeerConnection>>()
    private val reachability = ConcurrentHashMap<String, Int>()
    private val sessionsLock = Any()
    private val replayGuard = ReplayGuard()

    fun start() {
        transport.start { channel -> handleInbound(channel) }
        discovery.start()
    }

    fun stop() {
        discovery.stop()
        transport.stop()
        sessions.values.forEach { it.close("service stopped") }
        sessions.clear()
    }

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
                val session = dialAndHandshake(contact, endpoint)
                setReachability(contact.contactId, Reachability.REACHABLE)
                return session
            } catch (error: Exception) {
                lastError = error
                host.onLog("connect: ${contact.displayName} at ${endpoint.label()} failed: ${error.message}")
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
                val keepExisting = existing.initiatedLocally == localIsInitiator
                if (keepExisting) {
                    session.close("duplicate connection")
                    chosen = existing
                } else {
                    existing.close("superseded by the expected direction")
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
            host.onLog("session: connected to ${session.contactId} (${session.remoteApps.size} apps)")
            setReachability(session.contactId, Reachability.REACHABLE)
        }
        return chosen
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
}
