package com.iamfaizankhalid.mithaq.core.session

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import com.iamfaizankhalid.mithaq.core.contacts.Endpoint
import com.iamfaizankhalid.mithaq.core.protocol.EncryptedFrameCodec
import com.iamfaizankhalid.mithaq.core.protocol.FrameType
import com.iamfaizankhalid.mithaq.core.protocol.WireFrame
import com.iamfaizankhalid.mithaq.core.transport.ConnectionPathInfo
import com.iamfaizankhalid.mithaq.core.transport.DuplexChannel
import com.iamfaizankhalid.mithaq.core.transport.IrohChannel
import org.json.JSONArray
import java.io.EOFException
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

interface PeerConnectionHost {
    /** Returns false when no application accepts the stream. */
    fun onIncomingStream(
        connection: PeerConnection,
        remoteStreamId: Int,
        appId: String,
        port: Int,
        token: Long,
    ): Boolean

    fun onStreamData(connection: PeerConnection, remoteStreamId: Int, offset: Long, data: ByteArray)
    fun onStreamAck(connection: PeerConnection, remoteStreamId: Int, offset: Long) = Unit
    fun onStreamFin(connection: PeerConnection, remoteStreamId: Int)
    fun onStreamReset(connection: PeerConnection, remoteStreamId: Int, reason: String?)
    fun onAvailability(contactId: String, apps: List<String>)
    fun onConnectionClosed(connection: PeerConnection, reason: String)

    /** True when a long-lived application stream is open for this contact. */
    fun isStreamActive(contactId: String): Boolean = false

    /**
     * A better path became active while the previous link stayed alive as a
     * warm backup. Streams move to [current] without the old link dying.
     */
    fun onActiveConnectionChanged(
        contactId: String,
        previous: PeerConnection,
        current: PeerConnection,
    ) = Unit

    fun onReachability(contactId: String, code: Int)
    fun onLog(message: String)

    /**
     * A device proved this identity was moved to a newer device. The old
     * installation must stop using the superseded identity.
     */
    fun onIdentitySuperseded() = Unit

    /** An authenticated peer asked to become a device. */
    fun onContactRequest(connection: PeerConnection, payload: ByteArray) = Unit

    /** The peer answered a device request. */
    fun onContactResponse(connection: PeerConnection, payload: ByteArray) = Unit

    /** The peer removed this device from its own device book. */
    fun onContactRemoved(contactId: String) = Unit

    /**
     * The peer explicitly refused our handshake with a key mismatch or
     * "not a device" wire reason, so the device must stop being dialled.
     */
    fun onContactNotAContact(contactId: String, reason: String) = Unit

    /** The peer challenged us to prove work before accepting the request. */
    fun onContactChallenge(connection: PeerConnection, payload: ByteArray) = Unit

    /** A new inbound request was stored and should be shown to the user. */
    fun onContactRequested(
        contactId: String,
        displayName: String,
        dropOffer: Boolean = false,
    ) = Unit

    /**
     * A MithaqDrop offer arrived. Called before the pending device is stored,
     * so the very first snapshot already knows the request came from a phone
     * held close.
     */
    fun onDropOffer(contactId: String) = Unit

    /** A pending request was answered, locally or by the peer. */
    fun onContactDecision(contactId: String, approved: Boolean) = Unit

    /** The peer advertised its internet address ticket. */
    fun onEndpointInfo(connection: PeerConnection, payload: ByteArray) = Unit

    /** A new network is available; retry any streams waiting for a path. */
    fun onNetworkAvailable() = Unit
}

/**
 * One authenticated Noise connection to one device, carrying multiplexed
 * virtual streams. It never inspects application payloads.
 */
enum class PeerTransport(val rank: Int, val label: String, val internet: Boolean = false) {
    BLUETOOTH(0, "Bluetooth"),
    WIFI_DIRECT(1, "Wi-Fi Direct"),
    WIFI_AWARE(2, "Wi-Fi Aware"),
    WI_FI(3, "Wi-Fi"),
    IROH(4, "Iroh", internet = true),
    TCP(5, "TCP", internet = true),
    RELAY(6, "Relay", internet = true),
}

class PeerConnection(
    val contactId: String,
    val initiatedLocally: Boolean,
    val endpoint: Endpoint,
    val transport: PeerTransport,
    val remotePublicKey: ByteArray,
    private val channel: DuplexChannel,
    private val input: java.io.InputStream = channel.input,
    private val output: java.io.OutputStream = channel.output,
    codec: EncryptedFrameCodec,
    private val handshakeHash: ByteArray,
    private val host: PeerConnectionHost,
    /** Ed25519 key the peer presented and bound to its Noise static key. */
    val remoteSigningKey: ByteArray? = null,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val codec = codec
    private val writeLock = Any()
    private val nextStreamId = AtomicInteger(if (initiatedLocally) 1 else 2)
    private val pendingOpens = ConcurrentHashMap<Int, CompletableDeferred<OpenAnswer>>()
    @Volatile
    private var alive = true
    @Volatile
    var remoteApps: List<String> = emptyList()
        private set

    /** Pending proof-of-work challenge issued to an unknown requester. */
    @Volatile
    var challengeNonce: ByteArray? = null
    @Volatile
    var challengeDifficulty: Int = 0
    @Volatile
    var challengeIssuedAtEpochMs: Long = 0L

    /** Cheap per-connection rate limits for control frames. */
    @Volatile
    var lastContactRequestAtEpochMs: Long = 0L
    @Volatile
    var lastChallengeSolvedAtEpochMs: Long = 0L

    private var readJob: Job? = null
    private var keepaliveJob: Job? = null
    private var started = false

    /** Used to prove a newly promoted path stays healthy before streams move to it. */
    val createdAtEpochMs: Long = System.currentTimeMillis()

    /** Updated on every authenticated frame; its age drives the keepalive. */
    @Volatile
    private var lastInboundAtEpochMs = System.currentTimeMillis()

    /** Last keepalive PING sent, used to give its reply a full window. */
    @Volatile
    private var lastPingAtEpochMs = 0L

    /** Safe to call more than once: a session may move from backup to active. */
    fun start() {
        if (started) return
        started = true
        readJob = scope.launch { readLoop() }
        keepaliveJob = scope.launch { keepaliveLoop() }
    }

    fun isAlive(): Boolean = alive

    fun ageMs(now: Long = System.currentTimeMillis()): Long =
        (now - createdAtEpochMs).coerceAtLeast(0L)

    fun lastInboundAgeMs(now: Long = System.currentTimeMillis()): Long =
        (now - lastInboundAtEpochMs).coerceAtLeast(0L)

    fun hasRecentInbound(withinMs: Long, now: Long = System.currentTimeMillis()): Boolean =
        lastInboundAgeMs(now) <= withinMs

    /** Snapshot of the path in use, suitable for display. */
    fun connectionPath(): ConnectionPathInfo {
        if (channel is IrohChannel) {
            (channel as IrohChannel).path()?.let { return it }
            return ConnectionPathInfo(
                if (transport == PeerTransport.RELAY) "relay" else "p2p",
                "",
            )
        }
        val kind = when (transport) {
            PeerTransport.BLUETOOTH -> "bluetooth"
            PeerTransport.WIFI_DIRECT -> "wifi_direct"
            else -> "wifi"
        }
        // A Bluetooth address is the MAC; a colon-suffixed PSM is not useful.
        val address = if (transport == PeerTransport.BLUETOOTH) endpoint.host else endpoint.label()
        return ConnectionPathInfo(kind, address)
    }

    fun sendHello() {
        write(FrameType.HELLO, 0, handshakeHash)
    }

    /** Advertises this device's current iroh address ticket to the peer. */
    fun sendEndpointInfo(ticket: String) {
        write(FrameType.ENDPOINT_INFO, 0, ticket.toByteArray(Charsets.UTF_8))
    }

    fun sendAvailability(apps: List<String>) {
        val array = JSONArray()
        apps.forEach(array::put)
        write(FrameType.AVAILABILITY, 0, array.toString().toByteArray(Charsets.UTF_8))
    }

    fun sendContactRequest(
        displayName: String,
        counter: Long?,
        deviceKind: String = "",
        attempt: Long = 0L,
        drop: Boolean = false,
    ) {
        val json = org.json.JSONObject().put("name", displayName.take(64))
        if (counter != null) json.put("counter", counter)
        if (deviceKind.isNotBlank()) json.put("kind", deviceKind)
        if (attempt > 0L) json.put("attempt", attempt)
        if (drop) json.put("drop", true)
        write(FrameType.CONTACT_REQUEST, 0, json.toString().toByteArray(Charsets.UTF_8))
    }

    fun sendContactResponse(approved: Boolean, pending: Boolean, attempt: Long = 0L) {
        val json = org.json.JSONObject()
            .put("approved", approved)
            .put("pending", pending)
        if (attempt > 0L) json.put("attempt", attempt)
        write(FrameType.CONTACT_RESPONSE, 0, json.toString().toByteArray(Charsets.UTF_8))
    }

    fun sendContactChallenge(nonce: ByteArray, difficulty: Int) {
        val payload = ByteArray(1 + nonce.size)
        payload[0] = difficulty.toByte()
        nonce.copyInto(payload, 1)
        write(FrameType.CONTACT_CHALLENGE, 0, payload)
    }

    /** Tells the peer that this device is no longer one of its contacts. */
    fun sendContactRemoved(): Boolean =
        write(FrameType.CONTACT_REMOVED, 0, ByteArray(0))

    /**
     * Opens one virtual connection on this physical session. The caller may
     * observe [OpenFailure.REJECTED] when the peer application is not listening,
     * [OpenFailure.DISCONNECTED] when the session died, or
     * [OpenFailure.TIMED_OUT] when no answer arrived in the connect window.
     */
    suspend fun openRemoteStream(
        appId: String,
        port: Int,
        token: Long,
        timeoutMs: Long = 8_000,
        onAllocated: ((Int) -> Unit)? = null,
    ): Int {
        require(port in 1..65535) { "port must be in 1..65535" }
        if (!alive) throw StreamOpenException(OpenFailure.DISCONNECTED)
        val streamId = nextStreamId.getAndAdd(2)
        // Let the caller map the stream before the peer can answer. A resumed
        // stream is replayed by the peer as soon as it accepts the open, and
        // those frames arrive before the acknowledgement this call waits for.
        onAllocated?.invoke(streamId)
        val ack = CompletableDeferred<OpenAnswer>()
        pendingOpens[streamId] = ack
        val app = appId.toByteArray(Charsets.UTF_8)
        val payload = ByteArray(2 + app.size + 2 + 8)
        payload[0] = (app.size ushr 8).toByte()
        payload[1] = app.size.toByte()
        app.copyInto(payload, 2)
        val portOffset = 2 + app.size
        payload[portOffset] = (port ushr 8).toByte()
        payload[portOffset + 1] = port.toByte()
        val tokenOffset = portOffset + 2
        for (i in 0 until 8) {
            payload[tokenOffset + i] = (token ushr (56 - i * 8)).toByte()
        }
        if (!write(FrameType.OPEN, streamId, payload)) {
            pendingOpens.remove(streamId)
            throw StreamOpenException(OpenFailure.DISCONNECTED)
        }
        val answer = try {
            withTimeoutOrNull(timeoutMs.coerceAtLeast(1L)) { ack.await() }
        } finally {
            pendingOpens.remove(streamId)
        }
        when (answer) {
            OpenAnswer.ACCEPTED -> return streamId
            OpenAnswer.REJECTED -> throw StreamOpenException(OpenFailure.REJECTED)
            OpenAnswer.CLOSED -> throw StreamOpenException(OpenFailure.DISCONNECTED)
            null -> throw StreamOpenException(OpenFailure.TIMED_OUT)
        }
    }

    /** Returns false when the transport could not accept the frame. */
    fun sendData(remoteStreamId: Int, offset: Long, data: ByteArray): Boolean =
        write(FrameType.DATA, remoteStreamId, data, offset)

    /** Tells the peer how many stream bytes the application has consumed. */
    fun sendAck(remoteStreamId: Int, offset: Long): Boolean =
        write(FrameType.ACK, remoteStreamId, ByteArray(0), offset)

    /** Half-close: no more bytes will follow in this direction. */
    fun sendFin(remoteStreamId: Int): Boolean =
        write(FrameType.FIN, remoteStreamId, ByteArray(0))

    /** Abort: the peer discards buffered bytes and fails the connection. */
    fun sendReset(remoteStreamId: Int): Boolean =
        write(FrameType.RST, remoteStreamId, ByteArray(0))

    private fun write(type: Int, streamId: Int, payload: ByteArray, offset: Long = 0L): Boolean {
        if (!alive) return false
        synchronized(writeLock) {
            return try {
                codec.write(output, WireFrame(type, streamId, payload, offset))
                true
            } catch (error: Exception) {
                close("write failed: ${error.message}")
                false
            }
        }
    }

    private suspend fun readLoop() {
        try {
            var windowStart = System.currentTimeMillis()
            var windowFrames = 0
            while (alive) {
                val frame = codec.read(input)
                val now = System.currentTimeMillis()
                lastInboundAtEpochMs = now
                if (now - windowStart >= 1_000L) {
                    windowStart = now
                    windowFrames = 0
                } else if (++windowFrames > MAX_FRAMES_PER_SECOND) {
                    close("frame rate limit exceeded")
                    return
                }
                when (frame.type) {
                    FrameType.HELLO -> {
                        if (!frame.payload.contentEquals(handshakeHash)) {
                            close("handshake hash mismatch")
                            return
                        }
                    }
                    FrameType.AVAILABILITY -> {
                        val array = runCatching {
                            JSONArray(frame.payload.toString(Charsets.UTF_8))
                        }.getOrNull() ?: JSONArray()
                        remoteApps = buildList {
                            for (i in 0 until array.length()) add(array.optString(i))
                        }
                        host.onAvailability(contactId, remoteApps)
                    }
                    FrameType.OPEN -> handleOpen(frame)
                    FrameType.OPEN_ACK -> pendingOpens.remove(frame.streamId)?.complete(OpenAnswer.ACCEPTED)
                    FrameType.OPEN_REJECT -> pendingOpens.remove(frame.streamId)?.complete(OpenAnswer.REJECTED)
                    FrameType.DATA -> host.onStreamData(
                        this,
                        frame.streamId,
                        frame.offset,
                        frame.payload,
                    )
                    FrameType.ACK -> host.onStreamAck(this, frame.streamId, frame.offset)
                    FrameType.FIN -> host.onStreamFin(this, frame.streamId)
                    FrameType.RST -> host.onStreamReset(this, frame.streamId, null)
                    FrameType.CONTACT_REQUEST -> host.onContactRequest(this, frame.payload)
                    FrameType.CONTACT_RESPONSE -> host.onContactResponse(this, frame.payload)
                    FrameType.CONTACT_CHALLENGE -> host.onContactChallenge(this, frame.payload)
                    FrameType.CONTACT_REMOVED -> host.onContactRemoved(contactId)
                    FrameType.ENDPOINT_INFO -> host.onEndpointInfo(this, frame.payload)
                    FrameType.PING -> write(FrameType.PONG, 0, frame.payload)
                    FrameType.PONG -> Unit
                    FrameType.ERROR -> host.onLog(
                        "peer $contactId reported: ${frame.payload.toString(Charsets.UTF_8)}",
                    )
                }
            }
        } catch (_: EOFException) {
            close("peer closed the connection")
        } catch (error: Exception) {
            if (alive) close("read failed: ${error.message}")
        }
    }

    /**
     * Detects a link that stopped passing traffic even though the socket still
     * looks open. This is the usual failure when Wi-Fi drops while Bluetooth
     * remains available: the dead session must close so the next request can
     * reconnect over another transport.
     */
    private suspend fun keepaliveLoop() {
        while (alive) {
            delay(PeerLivenessPolicy.CHECK_INTERVAL_MS)
            if (!alive) return
            val now = System.currentTimeMillis()
            val timing = PeerLivenessPolicy.timing(
                transport = transport,
                streamActive = host.isStreamActive(contactId),
            )
            when (PeerLivenessPolicy.action(
                nowMs = now,
                timing = timing,
                lastInboundAtMs = lastInboundAtEpochMs,
                lastPingAtMs = lastPingAtEpochMs.takeIf { it > 0L },
            )) {
                PeerLivenessPolicy.Action.CLOSE -> {
                    close("keepalive timeout")
                    return
                }
                PeerLivenessPolicy.Action.PING -> {
                    if (write(FrameType.PING, 0, ByteArray(0))) {
                        lastPingAtEpochMs = now
                    }
                }
                PeerLivenessPolicy.Action.NONE -> Unit
            }
        }
    }

    private fun handleOpen(frame: WireFrame) {
        if (frame.payload.size < 2) {
            write(FrameType.OPEN_REJECT, frame.streamId, "malformed open".toByteArray())
            return
        }
        val appSize = ((frame.payload[0].toInt() and 0xff) shl 8) or
            (frame.payload[1].toInt() and 0xff)
        if (appSize <= 0 || frame.payload.size != 2 + appSize + 2 + 8) {
            write(FrameType.OPEN_REJECT, frame.streamId, "malformed open".toByteArray())
            return
        }
        val appId = String(frame.payload, 2, appSize, Charsets.UTF_8)
        val portOffset = 2 + appSize
        val port = ((frame.payload[portOffset].toInt() and 0xff) shl 8) or
            (frame.payload[portOffset + 1].toInt() and 0xff)
        if (port !in 1..65535) {
            write(FrameType.OPEN_REJECT, frame.streamId, "malformed open".toByteArray())
            return
        }
        var token = 0L
        for (i in portOffset + 2 until frame.payload.size) {
            token = (token shl 8) or (frame.payload[i].toLong() and 0xff)
        }
        val accepted = host.onIncomingStream(this, frame.streamId, appId, port, token)
        if (accepted) {
            write(FrameType.OPEN_ACK, frame.streamId, ByteArray(0))
        } else {
            write(FrameType.OPEN_REJECT, frame.streamId, "application not registered".toByteArray())
        }
    }

    fun close(reason: String) {
        if (!alive) return
        alive = false
        pendingOpens.values.forEach { it.complete(OpenAnswer.CLOSED) }
        pendingOpens.clear()
        readJob?.cancel()
        runCatching { channel.close() }
        scope.coroutineContext[Job]?.cancel()
        host.onConnectionClosed(this, reason)
    }

    enum class OpenFailure { REJECTED, DISCONNECTED, TIMED_OUT }

    class StreamOpenException(val failure: OpenFailure) :
        IOException("could not open virtual connection: ${failure.name}")

    private enum class OpenAnswer { ACCEPTED, REJECTED, CLOSED }

    companion object {
        private const val MAX_FRAMES_PER_SECOND = 1_000
    }
}
