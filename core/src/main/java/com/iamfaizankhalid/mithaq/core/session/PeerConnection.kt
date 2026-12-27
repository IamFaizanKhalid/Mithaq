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
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/** Ordered bytes for one virtual stream, with back-pressure and explicit close. */
class StreamBuffer(private val maximumBytes: Int = 2 * 1024 * 1024) {
    private val lock = Object()
    private val chunks = ArrayDeque<ByteArray>()
    private var buffered = 0
    private var closed = false
    private var closeReason: String? = null
    private var dropped = false

    fun push(data: ByteArray) {
        synchronized(lock) {
            if (closed || dropped) return
            if (buffered + data.size > maximumBytes) {
                dropped = true
                closed = true
                closeReason = "stream buffer overflow"
                chunks.clear()
                buffered = 0
                lock.notifyAll()
                return
            }
            chunks.addLast(data)
            buffered += data.size
            lock.notifyAll()
        }
    }

    fun close(reason: String? = null) {
        synchronized(lock) {
            if (closed) return
            closed = true
            closeReason = reason
            lock.notifyAll()
        }
    }

    val isDropped: Boolean get() = synchronized(lock) { dropped }

    fun read(maxBytes: Int, timeoutMs: Long): ByteArray? {
        synchronized(lock) {
            val deadline = System.currentTimeMillis() + timeoutMs
            while (chunks.isEmpty() && !closed) {
                val remaining = deadline - System.currentTimeMillis()
                if (remaining <= 0) return null
                lock.wait(remaining.coerceAtMost(250))
            }
            if (chunks.isEmpty()) return null
            val first = chunks.removeFirst()
            if (first.size <= maxBytes) {
                buffered -= first.size
                return first
            }
            val head = first.copyOfRange(0, maxBytes)
            val tail = first.copyOfRange(maxBytes, first.size)
            chunks.addFirst(tail)
            buffered -= maxBytes
            return head
        }
    }
}

interface PeerConnectionHost {
    /** Returns false when no application accepts the stream. */
    fun onIncomingStream(
        connection: PeerConnection,
        remoteStreamId: Int,
        appId: String,
        streamName: String,
        token: Long,
    ): Boolean

    fun onStreamData(connection: PeerConnection, remoteStreamId: Int, offset: Long, data: ByteArray)
    fun onStreamAck(connection: PeerConnection, remoteStreamId: Int, offset: Long) = Unit
    fun onStreamClosed(connection: PeerConnection, remoteStreamId: Int, reason: String?)
    fun onAvailability(contactId: String, apps: List<String>)
    fun onConnectionClosed(connection: PeerConnection, reason: String)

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
     * A contact proved this identity was moved to a newer device. The old
     * installation must stop using the superseded identity.
     */
    fun onIdentitySuperseded() = Unit

    /** An authenticated peer asked to become a contact. */
    fun onContactRequest(connection: PeerConnection, payload: ByteArray) = Unit

    /** The peer answered a contact request. */
    fun onContactResponse(connection: PeerConnection, payload: ByteArray) = Unit

    /** The peer removed this device from its own contact book. */
    fun onContactRemoved(contactId: String) = Unit

    /**
     * The peer explicitly refused our handshake with a key mismatch or
     * "not a contact" reason, so the contact must stop being dialled.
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
     * A MithaqDrop offer arrived. Called before the pending contact is stored,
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
 * One authenticated Noise connection to one contact, carrying multiplexed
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
    private val pendingOpens = ConcurrentHashMap<Int, CompletableDeferred<Boolean>>()
    private val streams = ConcurrentHashMap<Int, StreamBuffer>()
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

    /** Updated on every authenticated frame; its age drives the keepalive. */
    @Volatile
    private var lastInboundAtEpochMs = System.currentTimeMillis()

    /** Safe to call more than once: a session may move from backup to active. */
    fun start() {
        if (started) return
        started = true
        readJob = scope.launch { readLoop() }
        keepaliveJob = scope.launch { keepaliveLoop() }
    }

    fun isAlive(): Boolean = alive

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

    suspend fun openRemoteStream(
        appId: String,
        streamName: String,
        token: Long,
        timeoutMs: Long = 8_000,
        onAllocated: ((Int) -> Unit)? = null,
    ): Int {
        check(alive) { "connection is closed" }
        val streamId = nextStreamId.getAndAdd(2)
        // Let the caller map the stream before the peer can answer. A resumed
        // stream is replayed by the peer as soon as it accepts the open, and
        // those frames arrive before the acknowledgement this call waits for.
        onAllocated?.invoke(streamId)
        val ack = CompletableDeferred<Boolean>()
        pendingOpens[streamId] = ack
        val name = streamName.toByteArray(Charsets.UTF_8)
        val app = appId.toByteArray(Charsets.UTF_8)
        val payload = ByteArray(2 + app.size + name.size + 8)
        payload[0] = (app.size ushr 8).toByte()
        payload[1] = app.size.toByte()
        app.copyInto(payload, 2)
        name.copyInto(payload, 2 + app.size)
        for (i in 0 until 8) {
            payload[2 + app.size + name.size + i] = (token ushr (56 - i * 8)).toByte()
        }
        write(FrameType.OPEN, streamId, payload)
        val accepted = try {
            withTimeoutOrNull(timeoutMs) { ack.await() }
        } finally {
            pendingOpens.remove(streamId)
        }
        if (accepted != true) {
            throw IllegalStateException("peer did not accept the stream")
        }
        return streamId
    }

    fun sendData(remoteStreamId: Int, offset: Long, data: ByteArray) {
        write(FrameType.DATA, remoteStreamId, data, offset)
    }

    /** Tells the peer how many stream bytes we have safely buffered. */
    fun sendAck(remoteStreamId: Int, offset: Long) {
        write(FrameType.ACK, remoteStreamId, ByteArray(0), offset)
    }

    fun closeRemoteStream(remoteStreamId: Int) {
        runCatching { write(FrameType.CLOSE, remoteStreamId, ByteArray(0)) }
    }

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
                    FrameType.OPEN_ACK -> pendingOpens.remove(frame.streamId)?.complete(true)
                    FrameType.OPEN_REJECT -> pendingOpens.remove(frame.streamId)?.complete(false)
                    FrameType.DATA -> host.onStreamData(
                        this,
                        frame.streamId,
                        frame.offset,
                        frame.payload,
                    )
                    FrameType.ACK -> host.onStreamAck(this, frame.streamId, frame.offset)
                    FrameType.CLOSE -> host.onStreamClosed(this, frame.streamId, null)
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
            delay(KEEPALIVE_CHECK_MS)
            if (!alive) return
            val idle = System.currentTimeMillis() - lastInboundAtEpochMs
            if (idle >= KEEPALIVE_TIMEOUT_MS) {
                close("keepalive timeout")
                return
            }
            if (idle >= KEEPALIVE_PING_AFTER_MS) {
                write(FrameType.PING, 0, ByteArray(0))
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
        if (appSize <= 0 || frame.payload.size < 2 + appSize + 8) {
            write(FrameType.OPEN_REJECT, frame.streamId, "malformed open".toByteArray())
            return
        }
        val appId = String(frame.payload, 2, appSize, Charsets.UTF_8)
        val nameEnd = frame.payload.size - 8
        val streamName = String(
            frame.payload,
            2 + appSize,
            nameEnd - 2 - appSize,
            Charsets.UTF_8,
        )
        var token = 0L
        for (i in nameEnd until frame.payload.size) {
            token = (token shl 8) or (frame.payload[i].toLong() and 0xff)
        }
        val accepted = host.onIncomingStream(this, frame.streamId, appId, streamName, token)
        if (accepted) {
            write(FrameType.OPEN_ACK, frame.streamId, ByteArray(0))
        } else {
            write(FrameType.OPEN_REJECT, frame.streamId, "application not registered".toByteArray())
        }
    }

    fun close(reason: String) {
        if (!alive) return
        alive = false
        pendingOpens.values.forEach { it.complete(false) }
        pendingOpens.clear()
        readJob?.cancel()
        runCatching { channel.close() }
        scope.coroutineContext[Job]?.cancel()
        host.onConnectionClosed(this, reason)
    }

    companion object {
        private const val MAX_FRAMES_PER_SECOND = 1_000
        private const val KEEPALIVE_CHECK_MS = 1_000L
        private const val KEEPALIVE_PING_AFTER_MS = 3_000L
        // A dead relay or iroh path used to stay "connected" for 12 seconds,
        // long enough to lose a whole sentence of a call. A missing reply for
        // six seconds now drops the link so a standby path or a redial can
        // take over; live audio keeps the inbound timer fresh.
        private const val KEEPALIVE_TIMEOUT_MS = 6_000L
    }
}
