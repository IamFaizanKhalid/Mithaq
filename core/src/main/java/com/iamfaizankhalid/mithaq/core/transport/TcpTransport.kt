package com.iamfaizankhalid.mithaq.core.transport

import com.iamfaizankhalid.mithaq.core.contacts.Endpoint
import java.io.InputStream
import java.io.OutputStream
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
    private var serverSocket: ServerSocket? = null

    @Volatile
    var port: Int = 0
        private set

    fun start(accept: (TcpChannel) -> Unit) {
        val socket = tryBind(DEFAULT_PORT)
        serverSocket = socket
        port = socket.localPort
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

    fun stop() {
        runCatching { serverSocket?.close() }
        serverSocket = null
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

    private fun tryBind(desired: Int): ServerSocket {
        return runCatching {
            ServerSocket().apply {
                reuseAddress = true
                bind(InetSocketAddress(desired))
            }
        }.getOrElse {
            ServerSocket().apply {
                reuseAddress = true
                bind(InetSocketAddress(0))
            }
        }
    }

    companion object {
        const val DEFAULT_PORT = 47821
        const val DIAL_TIMEOUT_MS = 5_000
        const val HANDSHAKE_TIMEOUT_MS = 10_000
    }
}
