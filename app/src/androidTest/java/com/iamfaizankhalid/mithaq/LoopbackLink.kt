package com.iamfaizankhalid.mithaq

import com.iamfaizankhalid.mithaq.core.contacts.Endpoint
import com.iamfaizankhalid.mithaq.core.identity.Identity
import com.iamfaizankhalid.mithaq.core.identity.IdentityHandshake
import com.iamfaizankhalid.mithaq.core.noise.Noise
import com.iamfaizankhalid.mithaq.core.protocol.EncryptedFrameCodec
import com.iamfaizankhalid.mithaq.core.session.PeerConnection
import com.iamfaizankhalid.mithaq.core.session.PeerConnectionHost
import com.iamfaizankhalid.mithaq.core.session.PeerTransport
import com.iamfaizankhalid.mithaq.core.transport.DuplexChannel
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

/**
 * One encrypted loopback link for instrumentation tests. Both ends run the
 * real Noise handshake and frame codec in-process; only the socket is replaced
 * by a pair of pipes.
 */
internal class LoopbackLink(
    val contactId: String,
    val local: PeerConnection,
    val remote: PeerConnection,
    val host: RemotePeerHost,
) : AutoCloseable {
    override fun close() {
        runCatching { remote.close("test finished") }
        runCatching { local.close("test finished") }
    }
}

private class PipeDuplex(
    override val input: InputStream,
    override val output: OutputStream,
) : DuplexChannel {
    override val remoteEndpoint: Endpoint = Endpoint("127.0.0.1", 1)

    override fun setReadTimeout(millis: Int) = Unit

    override fun close() {
        runCatching { input.close() }
        runCatching { output.close() }
    }
}

/**
 * In-memory byte pipe that does not care which thread wrote last. Unlike
 * PipedInputStream it stays open after the handshake thread exits.
 */
private class BytePipe {
    @Suppress("PLATFORM_CLASS_MAPPED_TO_KOTLIN")
    private val lock = Object()
    private val chunks = ArrayDeque<ByteArray>()
    private var head = 0
    private var closed = false

    val input: InputStream = object : InputStream() {
        override fun read(): Int {
            val one = ByteArray(1)
            return if (read(one, 0, 1) <= 0) -1 else one[0].toInt() and 0xff
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (length == 0) return 0
            synchronized(lock) {
                while (chunks.isEmpty()) {
                    if (closed) return -1
                    lock.wait()
                }
                val first = chunks.first()
                val count = minOf(length, first.size - head)
                System.arraycopy(first, head, buffer, offset, count)
                head += count
                if (head == first.size) {
                    chunks.removeFirst()
                    head = 0
                }
                return count
            }
        }

        override fun close() = closePipe()
    }

    val output: OutputStream = object : OutputStream() {
        override fun write(byte: Int) = write(byteArrayOf(byte.toByte()), 0, 1)

        override fun write(buffer: ByteArray, offset: Int, length: Int) {
            if (length == 0) return
            synchronized(lock) {
                if (closed) throw IOException("pipe closed")
                chunks.addLast(buffer.copyOfRange(offset, offset + length))
                lock.notifyAll()
            }
        }

        override fun close() = closePipe()
    }

    @Suppress("PLATFORM_CLASS_MAPPED_TO_KOTLIN")
    private fun closePipe() {
        synchronized(lock) {
            closed = true
            lock.notifyAll()
        }
    }
}

/**
 * Remote end of a loopback link whose peer is the Mithaq engine. The engine
 * side is constructed separately because it must use [MithaqEngine] as host.
 */
internal fun loopbackLinkForEngine(
    engineHost: PeerConnectionHost,
    localIdentity: Identity,
    remoteIdentity: Identity,
    transport: PeerTransport,
    label: String,
): LoopbackLink {
    val localToRemote = BytePipe()
    val remoteToLocal = BytePipe()
    val localToRemoteIn = localToRemote.input
    val localToRemoteOut = localToRemote.output
    val remoteToLocalIn = remoteToLocal.input
    val remoteToLocalOut = remoteToLocal.output

    val remoteResult = AtomicReference<Noise.Result>()
    val handshakeError = AtomicReference<Throwable>()
    val responder = thread(name = "loopback-$label-handshake") {
        try {
            remoteResult.set(
                Noise.respond(
                    local = remoteIdentity,
                    initiatorContactId = localIdentity.contactId,
                    responderContactId = remoteIdentity.contactId,
                    input = localToRemoteIn,
                    output = remoteToLocalOut,
                    acceptRemote = { _, _ -> null },
                    payload = {
                        IdentityHandshake.encode(
                            remoteIdentity.publicKey,
                            remoteIdentity.signingPublicKey,
                        )
                    },
                ),
            )
        } catch (error: Throwable) {
            handshakeError.set(error)
        }
    }
    val localResult = Noise.initiate(
        local = localIdentity,
        remotePublicKey = remoteIdentity.publicKey,
        initiatorContactId = localIdentity.contactId,
        responderContactId = remoteIdentity.contactId,
        input = remoteToLocalIn,
        output = localToRemoteOut,
        payload = IdentityHandshake.encode(
            localIdentity.publicKey,
            localIdentity.signingPublicKey,
        ),
    )
    responder.join(10_000)
    check(!responder.isAlive) { "$label: Noise handshake timed out" }
    handshakeError.get()?.let { throw AssertionError("$label: Noise handshake failed", it) }
    val remoteNoise = checkNotNull(remoteResult.get()) { "$label: missing remote handshake result" }

    val host = RemotePeerHost(label)
    val local = PeerConnection(
        contactId = remoteIdentity.contactId,
        initiatedLocally = true,
        endpoint = Endpoint("127.0.0.1", 1),
        transport = transport,
        remotePublicKey = remoteIdentity.publicKey,
        channel = PipeDuplex(remoteToLocalIn, localToRemoteOut),
        input = remoteToLocalIn,
        output = localToRemoteOut,
        codec = EncryptedFrameCodec(localResult.channel),
        handshakeHash = localResult.handshakeHash,
        host = engineHost,
        remoteSigningKey = remoteIdentity.signingPublicKey,
    )
    val remote = PeerConnection(
        contactId = localIdentity.contactId,
        initiatedLocally = false,
        endpoint = Endpoint("127.0.0.1", 1),
        transport = transport,
        remotePublicKey = localIdentity.publicKey,
        channel = PipeDuplex(localToRemoteIn, remoteToLocalOut),
        input = localToRemoteIn,
        output = remoteToLocalOut,
        codec = EncryptedFrameCodec(remoteNoise.channel),
        handshakeHash = remoteNoise.handshakeHash,
        host = host,
        remoteSigningKey = localIdentity.signingPublicKey,
    )
    host.connection = remote
    local.start()
    remote.start()
    return LoopbackLink(remoteIdentity.contactId, local, remote, host)
}

/** The far end of a loopback link. It records what the engine sends it. */
internal class RemotePeerHost(private val label: String) : PeerConnectionHost {
    data class Incoming(
        val streamId: Int,
        val appId: String,
        val port: Int,
        val token: Long,
    )

    @Suppress("PLATFORM_CLASS_MAPPED_TO_KOTLIN")
    private val lock = Object()
    private val incoming = mutableListOf<Incoming>()
    private val received = mutableMapOf<Int, ByteArrayOutputStream>()
    private val closed = mutableListOf<Pair<Int, String?>>()
    private val fins = mutableSetOf<Int>()
    private val resets = mutableListOf<Int>()
    private val gaps = mutableListOf<String>()
    private val availableApps = mutableListOf<List<String>>()

    @Volatile
    var connection: PeerConnection? = null

    @Volatile
    var acceptStreams: Boolean = true

    /** When false a test must call [acknowledge] to release the engine's send window. */
    @Volatile
    var autoAck: Boolean = true

    /** Optional gate used by failover tests to hold an incoming open. */
    @Volatile
    var incomingGate: java.util.concurrent.CountDownLatch? = null

    override fun onIncomingStream(
        connection: PeerConnection,
        remoteStreamId: Int,
        appId: String,
        port: Int,
        token: Long,
    ): Boolean {
        incomingGate?.await(5, java.util.concurrent.TimeUnit.SECONDS)
        synchronized(lock) {
            if (acceptStreams) {
                incoming += Incoming(remoteStreamId, appId, port, token)
            }
            lock.notifyAll()
            return acceptStreams
        }
    }

    override fun onStreamData(
        connection: PeerConnection,
        remoteStreamId: Int,
        offset: Long,
        data: ByteArray,
    ) {
        val ackOffset: Long
        synchronized(lock) {
            val out = received.getOrPut(remoteStreamId) { ByteArrayOutputStream() }
            val current = out.size().toLong()
            when {
                offset == current -> out.write(data)
                offset > current ->
                    gaps += "$remoteStreamId: expected $current but got $offset"
                offset + data.size <= current -> Unit
                else -> out.write(data, (current - offset).toInt(), (offset + data.size - current).toInt())
            }
            ackOffset = out.size().toLong()
            lock.notifyAll()
        }
        if (autoAck) connection.sendAck(remoteStreamId, ackOffset)
    }

    override fun onStreamFin(connection: PeerConnection, remoteStreamId: Int) {
        synchronized(lock) {
            if (fins.add(remoteStreamId)) closed += remoteStreamId to null
            lock.notifyAll()
        }
    }

    override fun onStreamReset(connection: PeerConnection, remoteStreamId: Int, reason: String?) {
        synchronized(lock) {
            resets += remoteStreamId
            lock.notifyAll()
        }
    }

    override fun onAvailability(contactId: String, apps: List<String>) {
        synchronized(lock) {
            availableApps += apps
            lock.notifyAll()
        }
    }

    override fun onConnectionClosed(connection: PeerConnection, reason: String) = Unit

    override fun onReachability(contactId: String, code: Int) = Unit

    override fun onLog(message: String) = Unit

    fun awaitIncoming(
        appId: String = "",
        timeoutMs: Long = 5_000,
        port: Int? = null,
    ): Incoming =
        await("incoming stream for '$appId'", timeoutMs) {
            incoming.firstOrNull {
                (appId.isEmpty() || it.appId == appId) && (port == null || it.port == port)
            }
        }

    fun incomingCount(): Int = synchronized(lock) { incoming.size }

    fun awaitIncomingAt(index: Int, timeoutMs: Long = 5_000): Incoming =
        await("incoming stream #$index", timeoutMs) {
            incoming.getOrNull(index)
        }

    fun acknowledge(streamId: Int, offset: Long) {
        connection?.sendAck(streamId, offset)
    }

    fun receivedBytes(streamId: Int): ByteArray = synchronized(lock) {
        received[streamId]?.toByteArray() ?: ByteArray(0)
    }

    fun awaitReceivedSize(streamId: Int, expected: Int, timeoutMs: Long = 5_000) {
        await("stream #$streamId to contain $expected bytes", timeoutMs) {
            val size = synchronized(lock) { received[streamId]?.size() ?: 0 }
            if (size >= expected) Unit else null
        }
    }

    fun awaitReset(streamId: Int, timeoutMs: Long = 5_000) {
        await("reset for #$streamId", timeoutMs) {
            if (streamId in resets) Unit else null
        }
    }

    fun resetCount(): Int = synchronized(lock) { resets.size }

    fun awaitText(streamId: Int, expected: String, timeoutMs: Long = 5_000) {
        try {
            await("stream #$streamId to contain '$expected'", timeoutMs) {
                val text = receivedText(streamId)
                if (text.contains(expected)) Unit else null
            }
        } catch (error: AssertionError) {
            throw AssertionError(
                "${error.message}; got '${receivedText(streamId)}'",
                error,
            )
        }
    }

    fun awaitClosed(streamId: Int, timeoutMs: Long = 5_000): Pair<Int, String?> =
        await("stream #$streamId to close", timeoutMs) {
            closed.lastOrNull { it.first == streamId }
        }

    fun receivedText(streamId: Int): String = synchronized(lock) {
        received[streamId]?.let { String(it.toByteArray(), Charsets.UTF_8) }.orEmpty()
    }

    fun closedCount(): Int = synchronized(lock) { closed.size }

    fun gapsSnapshot(): List<String> = synchronized(lock) { gaps.toList() }

    private fun <T : Any> await(
        description: String,
        timeoutMs: Long,
        block: () -> T?,
    ): T {
        val deadline = System.currentTimeMillis() + timeoutMs
        synchronized(lock) {
            while (true) {
                block()?.let { return it }
                val remaining = deadline - System.currentTimeMillis()
                if (remaining <= 0) {
                    throw AssertionError("$label: timed out waiting for $description")
                }
                lock.wait(remaining)
            }
        }
    }
}
