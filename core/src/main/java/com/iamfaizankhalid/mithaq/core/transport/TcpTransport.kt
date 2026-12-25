package com.iamfaizankhalid.mithaq.core.transport

import com.iamfaizankhalid.mithaq.core.contacts.Endpoint
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket

/** A transport-independent ordered byte channel. Only adapters touch sockets. */
interface DuplexChannel : AutoCloseable {
    val input: InputStream
    val output: OutputStream
    val remoteEndpoint: Endpoint

    fun setReadTimeout(millis: Int)
}

class TcpChannel(private val socket: Socket) : DuplexChannel {
    override val input: InputStream get() = socket.getInputStream()
    override val output: OutputStream get() = socket.getOutputStream()
    override val remoteEndpoint: Endpoint
        get() = Endpoint(socket.inetAddress.hostAddress ?: "0.0.0.0", socket.port)

    override fun setReadTimeout(millis: Int) {
        runCatching { socket.soTimeout = millis }
    }

    override fun close() {
        runCatching { socket.close() }
    }
}

/**
 * LAN TCP transport. It only accepts and dials sockets; authentication,
 * framing and stream multiplexing live above it.
 */
class TcpTransport {
    @Volatile
    private var serverSockets: List<ServerSocket> = emptyList()

    /** True when an IPv6 wildcard socket is listening, so a global IPv6 works. */
    @Volatile
    var listensOnIpv6: Boolean = false
        private set

    @Volatile
    var port: Int = 0
        private set

    fun start(accept: (TcpChannel) -> Unit) {
        listensOnIpv6 = false
        val sockets = bindAll()
        serverSockets = sockets
        port = sockets.firstOrNull()?.localPort ?: 0
        sockets.forEach { socket ->
            Thread({
                while (!socket.isClosed) {
                    val client = runCatching { socket.accept() }.getOrNull() ?: break
                    runCatching {
                        client.tcpNoDelay = true
                        client.soTimeout = HANDSHAKE_TIMEOUT_MS
                    }
                    accept(TcpChannel(client))
                }
            }, "mithaq-tcp-accept").apply {
                isDaemon = true
                start()
            }
        }
    }

    fun stop() {
        serverSockets.forEach { runCatching { it.close() } }
        serverSockets = emptyList()
        listensOnIpv6 = false
    }

    fun dial(
        endpoint: Endpoint,
        timeoutMs: Int = DIAL_TIMEOUT_MS,
        socketFactory: javax.net.SocketFactory? = null,
    ): TcpChannel {
        val socket = socketFactory?.createSocket() ?: Socket()
        socket.tcpNoDelay = true
        socket.connect(InetSocketAddress(endpoint.host, endpoint.port), timeoutMs)
        socket.soTimeout = HANDSHAKE_TIMEOUT_MS
        return TcpChannel(socket)
    }

    /**
     * Binds an IPv6 wildcard first, then an IPv4 one on the same port when the
     * v6 socket is v6-only. On a dual-stack kernel the second bind fails and
     * the single socket already accepts IPv4 peers. This is decided by actual
     * binds because Android SELinux hides /proc/sys from apps.
     */
    internal fun bindAll(desiredPort: Int = DEFAULT_PORT): List<ServerSocket> {
        val preferred = bindWildcard(InetAddress.getByName("::"), desiredPort)
            ?: bindWildcard(null, desiredPort)
        if (preferred == null) {
            return listOfNotNull(bindWildcard(null, 0)?.socket)
        }
        val sockets = mutableListOf(preferred.socket)
        listensOnIpv6 = preferred.ipv6
        // A second socket is only needed on a v6-only kernel; on dual-stack the
        // same port is already taken and this quietly fails. Never let this
        // optional IPv4 bind fall back to an ephemeral port: that would leave a
        // second wildcard listener on a random port for the process lifetime.
        bindWildcard(
            InetAddress.getByName("0.0.0.0"),
            preferred.socket.localPort,
            allowEphemeralFallback = false,
        )?.let { sockets += it.socket }
        return sockets
    }

    private data class Bound(val socket: ServerSocket, val ipv6: Boolean)

    private fun bindWildcard(
        address: InetAddress?,
        desired: Int,
        allowEphemeralFallback: Boolean = true,
    ): Bound? {
        fun attempt(port: Int): Bound? = runCatching {
            val socket = ServerSocket()
            socket.reuseAddress = true
            socket.bind(InetSocketAddress(address, port))
            Bound(socket, address != null && address is java.net.Inet6Address)
        }.getOrNull()
        return attempt(desired) ?: if (allowEphemeralFallback && desired != 0) attempt(0) else null
    }

    companion object {
        const val DEFAULT_PORT = 47821
        const val DIAL_TIMEOUT_MS = 5_000
        const val HANDSHAKE_TIMEOUT_MS = 10_000
    }
}
