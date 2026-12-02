package com.iamfaizankhalid.mithaq.core.session

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import com.iamfaizankhalid.mithaq.core.contacts.Endpoint
import com.iamfaizankhalid.mithaq.core.protocol.EncryptedFrameCodec
import com.iamfaizankhalid.mithaq.core.protocol.FrameType
import com.iamfaizankhalid.mithaq.core.protocol.WireFrame
import com.iamfaizankhalid.mithaq.core.transport.DuplexChannel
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
    ): Boolean

    fun onStreamData(connection: PeerConnection, remoteStreamId: Int, data: ByteArray)
    fun onStreamClosed(connection: PeerConnection, remoteStreamId: Int, reason: String?)
    fun onAvailability(contactId: String, apps: List<String>)
    fun onConnectionClosed(connection: PeerConnection, reason: String)
    fun onReachability(contactId: String, code: Int)
    fun onLog(message: String)
}

/**
 * One authenticated Noise connection to one contact, carrying multiplexed
 * virtual streams. It never inspects application payloads.
 */
enum class PeerTransport(val rank: Int, val label: String) {
    BLUETOOTH(0, "Bluetooth"),
    WI_FI(1, "Wi-Fi"),
}

class PeerConnection(
    val contactId: String,
    val initiatedLocally: Boolean,
    val endpoint: Endpoint,
    val transport: PeerTransport,
    private val channel: DuplexChannel,
    codec: EncryptedFrameCodec,
    private val handshakeHash: ByteArray,
    private val host: PeerConnectionHost,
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
    private var readJob: Job? = null

    fun start() {
        readJob = scope.launch { readLoop() }
    }

    fun isAlive(): Boolean = alive

    fun sendHello() {
        write(FrameType.HELLO, 0, handshakeHash)
    }

    fun sendAvailability(apps: List<String>) {
        val array = JSONArray()
        apps.forEach(array::put)
        write(FrameType.AVAILABILITY, 0, array.toString().toByteArray(Charsets.UTF_8))
    }

    suspend fun openRemoteStream(
        appId: String,
        streamName: String,
        timeoutMs: Long = 8_000,
    ): Int {
        check(alive) { "connection is closed" }
        val streamId = nextStreamId.getAndAdd(2)
        val ack = CompletableDeferred<Boolean>()
        pendingOpens[streamId] = ack
        val name = streamName.toByteArray(Charsets.UTF_8)
        val app = appId.toByteArray(Charsets.UTF_8)
        val payload = ByteArray(2 + app.size + name.size)
        payload[0] = (app.size ushr 8).toByte()
        payload[1] = app.size.toByte()
        app.copyInto(payload, 2)
        name.copyInto(payload, 2 + app.size)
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

    fun sendData(remoteStreamId: Int, data: ByteArray) {
        write(FrameType.DATA, remoteStreamId, data)
    }

    fun closeRemoteStream(remoteStreamId: Int) {
        runCatching { write(FrameType.CLOSE, remoteStreamId, ByteArray(0)) }
    }

    private fun write(type: Int, streamId: Int, payload: ByteArray) {
        if (!alive) return
        synchronized(writeLock) {
            try {
                codec.write(channel.output, WireFrame(type, streamId, payload))
            } catch (error: Exception) {
                close("write failed: ${error.message}")
            }
        }
    }

    private suspend fun readLoop() {
        try {
            while (alive) {
                val frame = codec.read(channel.input)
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
                    FrameType.DATA -> host.onStreamData(this, frame.streamId, frame.payload)
                    FrameType.CLOSE -> host.onStreamClosed(this, frame.streamId, null)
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

    private fun handleOpen(frame: WireFrame) {
        if (frame.payload.size < 2) {
            write(FrameType.OPEN_REJECT, frame.streamId, "malformed open".toByteArray())
            return
        }
        val appSize = ((frame.payload[0].toInt() and 0xff) shl 8) or
            (frame.payload[1].toInt() and 0xff)
        if (appSize <= 0 || frame.payload.size < 2 + appSize) {
            write(FrameType.OPEN_REJECT, frame.streamId, "malformed open".toByteArray())
            return
        }
        val appId = String(frame.payload, 2, appSize, Charsets.UTF_8)
        val streamName = String(
            frame.payload,
            2 + appSize,
            frame.payload.size - 2 - appSize,
            Charsets.UTF_8,
        )
        val accepted = host.onIncomingStream(this, frame.streamId, appId, streamName)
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
}
