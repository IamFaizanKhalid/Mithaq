package com.iamfaizankhalid.mithaq.sdk

import android.content.Context
import android.os.Looper
import android.os.NetworkOnMainThreadException
import java.io.BufferedInputStream
import java.io.ByteArrayInputStream
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadFactory
import java.util.concurrent.atomic.AtomicInteger

/** Shared defaults and limits for the Mithaq HTTP/1.1 layer. */
object MithaqHttp {
    /** Port used when a `mithaq://` URL omits the port. */
    const val DEFAULT_PORT: Int = 80

    const val DEFAULT_CONNECT_TIMEOUT_MS: Long = 30_000L
    const val DEFAULT_READ_TIMEOUT_MS: Long = 30_000L
    const val DEFAULT_MAX_HEADER_BYTES: Int = 32 * 1024
    const val DEFAULT_MAX_HEADER_COUNT: Int = 100
    const val DEFAULT_MAX_BODY_BYTES: Long = 16L * 1024 * 1024
    const val DEFAULT_MAX_WORKERS: Int = 4
}

/** A response body or wire message that violated the configured HTTP limits. */
class MithaqHttpException(message: String, cause: Throwable? = null) : IOException(message, cause)

/** One HTTP header. Names and values are validated when set or parsed. */
data class MithaqHttpHeader(val name: String, val value: String)

/**
 * A parsed `mithaq://DEVICE_ID[:PORT][/path][?query]` address.
 *
 * Device IDs are opaque, case-sensitive strings. No DNS lookup or URL
 * normalization is performed on the authority.
 */
class MithaqHttpUrl internal constructor(
    val deviceId: String,
    val port: Int,
    val path: String,
    val query: String?,
) {
    /** Path plus optional query, as sent on the HTTP request line. */
    val target: String get() = if (query == null) path else "$path?$query"

    /** Authority as sent in the Host header. */
    internal val authority: String
        get() = if (port == MithaqHttp.DEFAULT_PORT) deviceId else "$deviceId:$port"

    override fun toString(): String = "mithaq://$authority$target"

    companion object {
        /**
         * Parses a `mithaq://` URL. The scheme is case-insensitive; the device
         * ID and path/query are preserved exactly. Fragments, credentials,
         * IPv6 literals and whitespace are rejected.
         */
        @JvmStatic
        fun parse(raw: String): MithaqHttpUrl {
            val scheme = "mithaq://"
            if (!raw.regionMatches(0, scheme, 0, scheme.length, ignoreCase = true)) {
                throw IllegalArgumentException("URL must start with mithaq://")
            }
            if (raw.any { it.code <= 0x20 || it.code >= 0x7f } || '#' in raw) {
                throw IllegalArgumentException("URL contains an invalid character or fragment")
            }
            val rest = raw.substring(scheme.length)
            val authorityEnd = rest.indexOfFirst { it == '/' || it == '?' }
                .let { if (it < 0) rest.length else it }
            val authority = rest.substring(0, authorityEnd)
            if (authority.isEmpty() || '@' in authority || '[' in authority || ']' in authority) {
                throw IllegalArgumentException("invalid mithaq authority")
            }
            val colon = authority.lastIndexOf(':')
            val host: String
            val port: Int
            if (colon >= 0) {
                if (authority.indexOf(':') != colon) throw IllegalArgumentException("invalid port")
                host = authority.substring(0, colon)
                val portText = authority.substring(colon + 1)
                if (portText.isEmpty() || !portText.all { it in '0'..'9' }) {
                    throw IllegalArgumentException("invalid port")
                }
                port = portText.toIntOrNull()
                    ?: throw IllegalArgumentException("port must be in 1..65535")
                if (!MithaqSdk.isValidPort(port)) {
                    throw IllegalArgumentException("port must be in 1..65535")
                }
            } else {
                host = authority
                port = MithaqHttp.DEFAULT_PORT
            }
            if (host.isEmpty() || !host.all { it in 'A'..'Z' || it in 'a'..'z' || it in '0'..'9' || it in "._~-" }) {
                throw IllegalArgumentException("invalid device ID")
            }
            val tail = rest.substring(authorityEnd)
            val path: String
            val query: String?
            if (tail.isEmpty()) {
                path = "/"
                query = null
            } else if (tail[0] == '?') {
                path = "/"
                query = tail.substring(1)
            } else {
                val question = tail.indexOf('?')
                if (question < 0) {
                    path = tail
                    query = null
                } else {
                    path = tail.substring(0, question)
                    query = tail.substring(question + 1)
                }
            }
            if (!path.startsWith('/')) throw IllegalArgumentException("invalid path")
            return MithaqHttpUrl(host, port, path, query)
        }
    }
}

/** An HTTP request as received by [MithaqHttpServer]. */
class MithaqHttpRequest internal constructor(
    val method: String,
    val target: String,
    val path: String,
    val query: String?,
    val httpVersion: String,
    val headers: List<MithaqHttpHeader>,
    val remoteDeviceId: String,
    val localPort: Int,
    private val bodyBytes: ByteArray,
) {
    /** First header value with [name], case-insensitive, or null. */
    fun header(name: String): String? =
        headers.firstOrNull { it.name.equals(name, ignoreCase = true) }?.value

    /** Every header value with [name], case-insensitive, in arrival order. */
    fun headers(name: String): List<String> =
        headers.filter { it.name.equals(name, ignoreCase = true) }.map { it.value }

    fun bodyBytes(): ByteArray = bodyBytes.copyOf()

    fun bodyText(): String = String(bodyBytes, Charsets.UTF_8)

    fun bodyStream(): InputStream = ByteArrayInputStream(bodyBytes)
}

/**
 * An HTTP response. On the server side it is a mutable builder; on the client
 * side it carries the status, headers and body received from the peer.
 */
class MithaqHttpResponse @JvmOverloads constructor(
    val statusCode: Int,
    val reasonPhrase: String = HttpWire.defaultReason(statusCode),
) {
    private val headerList = ArrayList<MithaqHttpHeader>()
    private var bodyBytes: ByteArray? = null

    init {
        require(statusCode in 100..599) { "statusCode must be in 100..599" }
        require(HttpWire.isValidReasonPhrase(reasonPhrase)) { "invalid HTTP reason phrase" }
    }

    /** Alias for [statusCode]. */
    val status: Int get() = statusCode

    val headers: List<MithaqHttpHeader> get() = headerList.toList()

    val bodyLength: Long get() = bodyBytes?.size?.toLong() ?: 0L

    /** Adds a header. Repeated names are allowed and keep their order. */
    fun header(name: String, value: String): MithaqHttpResponse {
        require(HttpWire.isValidHeaderName(name)) { "invalid header name: $name" }
        require(HttpWire.isValidHeaderValue(value)) { "invalid header value for $name" }
        headerList += MithaqHttpHeader(name, value)
        return this
    }

    fun header(name: String): String? =
        headerList.firstOrNull { it.name.equals(name, ignoreCase = true) }?.value

    fun headers(name: String): List<String> =
        headerList.filter { it.name.equals(name, ignoreCase = true) }.map { it.value }

    fun body(value: ByteArray): MithaqHttpResponse {
        bodyBytes = value.copyOf()
        return this
    }

    fun body(value: String): MithaqHttpResponse = body(value.toByteArray(Charsets.UTF_8))

    @JvmOverloads
    fun body(
        input: InputStream,
        maxBytes: Long = MithaqHttp.DEFAULT_MAX_BODY_BYTES,
    ): MithaqHttpResponse {
        require(maxBytes >= 0L) { "maxBytes must not be negative" }
        return body(readBoundedBytes(input, maxBytes))
    }

    fun bodyBytes(): ByteArray = bodyBytes?.copyOf() ?: ByteArray(0)

    fun bodyText(): String = String(bodyBytes ?: ByteArray(0), Charsets.UTF_8)

    fun bodyStream(): InputStream = ByteArrayInputStream(bodyBytes ?: ByteArray(0))

    internal fun rawBody(): ByteArray? = bodyBytes
}

/** A prepared client request. Build it with [MithaqHttpClient]'s methods. */
class MithaqHttpCall internal constructor(
    private val client: MithaqHttpClient,
    val method: String,
    val url: MithaqHttpUrl,
) {
    private val headerList = ArrayList<MithaqHttpHeader>()
    private var bodyBytes: ByteArray? = null

    init {
        require(HttpWire.isToken(method)) { "invalid HTTP method" }
    }

    /** Adds a request header. Host, Connection and body framing are managed by the layer. */
    fun header(name: String, value: String): MithaqHttpCall {
        require(HttpWire.isValidHeaderName(name)) { "invalid header name: $name" }
        require(HttpWire.isValidHeaderValue(value)) { "invalid header value for $name" }
        headerList += MithaqHttpHeader(name, value)
        return this
    }

    fun body(value: ByteArray): MithaqHttpCall {
        require(value.size.toLong() <= client.maxRequestBodyBytes) {
            "request body exceeds ${client.maxRequestBodyBytes} bytes"
        }
        bodyBytes = value.copyOf()
        return this
    }

    fun body(value: String): MithaqHttpCall = body(value.toByteArray(Charsets.UTF_8))

    fun body(input: InputStream): MithaqHttpCall =
        body(input, client.maxRequestBodyBytes)

    fun body(input: InputStream, maxBytes: Long): MithaqHttpCall {
        require(maxBytes >= 0L) { "maxBytes must not be negative" }
        val limit = minOf(maxBytes, client.maxRequestBodyBytes)
        val bytes = try {
            readBoundedBytes(input, limit)
        } catch (error: IOException) {
            throw MithaqHttpException(error.message ?: "request body exceeds $limit bytes", error)
        }
        return body(bytes)
    }

    /** Executes the request on the calling thread. Never call this on the main thread. */
    fun execute(): MithaqHttpResponse = client.execute(this)

    internal fun finalHeaders(): List<MithaqHttpHeader> {
        val result = ArrayList<MithaqHttpHeader>(headerList.size + 3)
        result += MithaqHttpHeader("Host", url.authority)
        for (header in headerList) {
            if (header.name.equals("Host", ignoreCase = true) ||
                header.name.equals("Connection", ignoreCase = true) ||
                header.name.equals("Content-Length", ignoreCase = true) ||
                header.name.equals("Transfer-Encoding", ignoreCase = true)
            ) {
                continue
            }
            result += header
        }
        val body = bodyBytes
        if (body != null || method in METHODS_WITH_BODY) {
            result += MithaqHttpHeader("Content-Length", (body?.size ?: 0).toString())
        }
        result += MithaqHttpHeader("Connection", "close")
        return result
    }

    internal fun rawBody(): ByteArray? = bodyBytes

    private companion object {
        val METHODS_WITH_BODY = setOf("POST", "PUT", "PATCH")
    }
}

/**
 * Blocking HTTP/1.1 client over Mithaq connections.
 *
 * Each request uses one Mithaq connection to `deviceId:port` and sends
 * `Connection: close`; concurrent requests use independent connections. The
 * transport is already encrypted and authenticated by Mithaq, so there is no
 * TLS, HTTP/2, WebSocket, redirect, cookie or JSON handling here.
 *
 * Pass an existing [MithaqClient] when the application also uses raw sockets
 * or an HTTP server. The `Context` constructor owns and binds its own client
 * for HTTP-only applications.
 */
class MithaqHttpClient private constructor(
    private val client: MithaqClient,
    private val ownsClient: Boolean,
    val connectTimeoutMs: Long,
    val readTimeoutMs: Long,
    val maxRequestBodyBytes: Long,
    val maxResponseBodyBytes: Long,
) : Closeable {
    @JvmOverloads
    constructor(
        client: MithaqClient,
        connectTimeoutMs: Long = MithaqHttp.DEFAULT_CONNECT_TIMEOUT_MS,
        readTimeoutMs: Long = MithaqHttp.DEFAULT_READ_TIMEOUT_MS,
        maxResponseBodyBytes: Long = MithaqHttp.DEFAULT_MAX_BODY_BYTES,
    ) : this(
        client,
        false,
        connectTimeoutMs,
        readTimeoutMs,
        MithaqHttp.DEFAULT_MAX_BODY_BYTES,
        maxResponseBodyBytes,
    )

    @JvmOverloads
    constructor(
        context: Context,
        connectTimeoutMs: Long = MithaqHttp.DEFAULT_CONNECT_TIMEOUT_MS,
        readTimeoutMs: Long = MithaqHttp.DEFAULT_READ_TIMEOUT_MS,
        maxResponseBodyBytes: Long = MithaqHttp.DEFAULT_MAX_BODY_BYTES,
    ) : this(
        ownedHttpClient(context),
        true,
        connectTimeoutMs,
        readTimeoutMs,
        MithaqHttp.DEFAULT_MAX_BODY_BYTES,
        maxResponseBodyBytes,
    )

    init {
        require(connectTimeoutMs > 0L) { "connectTimeoutMs must be positive" }
        require(readTimeoutMs > 0L) { "readTimeoutMs must be positive" }
        require(maxRequestBodyBytes >= 0L) { "maxRequestBodyBytes must not be negative" }
        require(maxResponseBodyBytes >= 0L) { "maxResponseBodyBytes must not be negative" }
        require(maxRequestBodyBytes <= Int.MAX_VALUE.toLong()) { "maxRequestBodyBytes is too large" }
        require(maxResponseBodyBytes <= Int.MAX_VALUE.toLong()) { "maxResponseBodyBytes is too large" }
    }

    @Volatile
    private var closed = false

    fun get(url: String): MithaqHttpCall = call("GET", url)

    fun head(url: String): MithaqHttpCall = call("HEAD", url)

    fun post(url: String): MithaqHttpCall = call("POST", url)

    fun put(url: String): MithaqHttpCall = call("PUT", url)

    fun patch(url: String): MithaqHttpCall = call("PATCH", url)

    fun delete(url: String): MithaqHttpCall = call("DELETE", url)

    fun options(url: String): MithaqHttpCall = call("OPTIONS", url)

    /** Creates a call for any HTTP method token. */
    fun call(method: String, url: String): MithaqHttpCall =
        MithaqHttpCall(this, method, MithaqHttpUrl.parse(url))

    internal fun execute(call: MithaqHttpCall): MithaqHttpResponse {
        check(!closed) { "MithaqHttpClient is closed" }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            throw NetworkOnMainThreadException()
        }
        val body = call.rawBody()
        if (body != null && body.size.toLong() > maxRequestBodyBytes) {
            throw MithaqHttpException("request body exceeds $maxRequestBodyBytes bytes")
        }
        client.awaitService(connectTimeoutMs)
        val connection = client.connect(call.url.deviceId, call.url.port, connectTimeoutMs)
        connection.readTimeoutMs = readTimeoutMs
        try {
            val output = connection.getOutputStream()
            HttpWire.writeRequest(
                output,
                call.method,
                call.url.target,
                call.finalHeaders(),
                body,
            )
            // Half-close tells the server no more request bytes follow. The
            // response is still readable on the other half of the same stream.
            output.close()
            val input = BufferedInputStream(connection.getInputStream(), 16 * 1024)
            return HttpWire.readResponse(
                input,
                call.method,
                HttpLimits(
                    maxHeaderBytes = MithaqHttp.DEFAULT_MAX_HEADER_BYTES,
                    maxHeaderCount = MithaqHttp.DEFAULT_MAX_HEADER_COUNT,
                    maxBodyBytes = maxResponseBodyBytes,
                ),
            )
        } catch (error: HttpWireException) {
            throw MithaqHttpException(error.message ?: "malformed HTTP response", error)
        } finally {
            runCatching { connection.close() }
        }
    }

    /** Closes the owned [MithaqClient], if this instance created one. */
    override fun close() {
        if (closed) return
        closed = true
        if (ownsClient) client.unbind()
    }
}

/** Handles one parsed HTTP request and returns a response. */
fun interface MithaqHttpHandler {
    fun handle(request: MithaqHttpRequest): MithaqHttpResponse
}

/**
 * HTTP/1.1 server on one Mithaq port.
 *
 * Each accepted Mithaq connection carries one request and is answered with
 * `Connection: close`. Handler invocation and body reading happen on a bounded
 * worker pool, never on the binder callback thread. Pass an existing
 * [MithaqClient] when the application also uses raw sockets or an HTTP client;
 * the `Context` constructor owns, binds and later unbinds its own client.
 */
class MithaqHttpServer private constructor(
    private val externalClient: MithaqClient?,
    private val ownedClient: OwnedHttpServerClient?,
    val port: Int,
    val readTimeoutMs: Long,
    val maxRequestHeaderBytes: Int,
    val maxRequestHeaderCount: Int,
    val maxRequestBodyBytes: Long,
    val maxWorkers: Int,
) : Closeable {
    @JvmOverloads
    constructor(
        client: MithaqClient,
        port: Int = MithaqHttp.DEFAULT_PORT,
        readTimeoutMs: Long = MithaqHttp.DEFAULT_READ_TIMEOUT_MS,
        maxRequestHeaderBytes: Int = MithaqHttp.DEFAULT_MAX_HEADER_BYTES,
        maxRequestHeaderCount: Int = MithaqHttp.DEFAULT_MAX_HEADER_COUNT,
        maxRequestBodyBytes: Long = MithaqHttp.DEFAULT_MAX_BODY_BYTES,
        maxWorkers: Int = MithaqHttp.DEFAULT_MAX_WORKERS,
    ) : this(
        client,
        null,
        port,
        readTimeoutMs,
        maxRequestHeaderBytes,
        maxRequestHeaderCount,
        maxRequestBodyBytes,
        maxWorkers,
    )

    @JvmOverloads
    constructor(
        context: Context,
        port: Int = MithaqHttp.DEFAULT_PORT,
        readTimeoutMs: Long = MithaqHttp.DEFAULT_READ_TIMEOUT_MS,
        maxRequestHeaderBytes: Int = MithaqHttp.DEFAULT_MAX_HEADER_BYTES,
        maxRequestHeaderCount: Int = MithaqHttp.DEFAULT_MAX_HEADER_COUNT,
        maxRequestBodyBytes: Long = MithaqHttp.DEFAULT_MAX_BODY_BYTES,
        maxWorkers: Int = MithaqHttp.DEFAULT_MAX_WORKERS,
    ) : this(
        null,
        OwnedHttpServerClient(context),
        port,
        readTimeoutMs,
        maxRequestHeaderBytes,
        maxRequestHeaderCount,
        maxRequestBodyBytes,
        maxWorkers,
    )

    init {
        require(MithaqSdk.isValidPort(port)) { "port must be in 1..65535" }
        require(readTimeoutMs > 0L) { "readTimeoutMs must be positive" }
        require(maxRequestHeaderBytes > 0) { "maxRequestHeaderBytes must be positive" }
        require(maxRequestHeaderCount > 0) { "maxRequestHeaderCount must be positive" }
        require(maxRequestBodyBytes >= 0L) { "maxRequestBodyBytes must not be negative" }
        require(maxRequestBodyBytes <= Int.MAX_VALUE.toLong()) { "maxRequestBodyBytes is too large" }
        require(maxWorkers > 0) { "maxWorkers must be positive" }
        ownedClient?.onServiceConnected = { onServiceConnected() }
    }

    private val client: MithaqClient
        get() = externalClient ?: ownedClient!!.client

    private val lock = Any()
    private val activeConnections: MutableSet<Connection> =
        Collections.newSetFromMap(ConcurrentHashMap<Connection, Boolean>())

    private var handler: MithaqHttpHandler? = null
    private var listener: Closeable? = null
    private var executor: ExecutorService? = null

    @Volatile
    private var closed = false

    /**
     * Opens [port] and starts serving. A server can be started once at a time;
     * call [stop] before starting again. For an owned client this may be called
     * before the asynchronous Mithaq service connection completes.
     */
    fun start(handler: MithaqHttpHandler) {
        synchronized(lock) {
            check(!closed) { "MithaqHttpServer is closed" }
            check(this.handler == null) { "MithaqHttpServer is already started" }
            this.handler = handler
            val pool = executor ?: Executors.newFixedThreadPool(
                maxWorkers,
                daemonThreadFactory("mithaq-http-server-$port"),
            ).also { executor = it }
            when {
                client.isServiceConnected -> {
                    try {
                        listener = installListener(handler, pool)
                    } catch (error: Exception) {
                        this.handler = null
                        executor = null
                        pool.shutdownNow()
                        throw error
                    }
                }
                ownedClient != null -> {
                    ownedClient.onServiceConnected = { onServiceConnected() }
                }
                else -> {
                    this.handler = null
                    executor = null
                    pool.shutdownNow()
                    throw IllegalStateException("Mithaq service is not connected")
                }
            }
        }
    }

    /** Stops accepting connections, closes active ones and keeps the client bound. */
    fun stop() {
        val oldListener: Closeable?
        val oldExecutor: ExecutorService?
        synchronized(lock) {
            handler = null
            oldListener = listener
            listener = null
            oldExecutor = executor
            executor = null
        }
        runCatching { oldListener?.close() }
        activeConnections.toList().forEach { runCatching { it.close() } }
        oldExecutor?.shutdownNow()
    }

    /** Stops the server and, if owned, unbinds its [MithaqClient]. */
    override fun close() {
        if (closed) return
        closed = true
        stop()
        ownedClient?.let {
            it.onServiceConnected = null
            it.client.unbind()
        }
    }

    private fun onServiceConnected() {
        synchronized(lock) {
            if (closed || handler == null || listener != null) return
            val pool = executor ?: return
            runCatching { listener = installListener(handler!!, pool) }
        }
    }

    private fun installListener(
        handler: MithaqHttpHandler,
        pool: ExecutorService,
    ): Closeable = client.listen(port) { connection ->
        synchronized(lock) {
            if (closed || this.handler !== handler || executor !== pool) {
                runCatching { connection.close() }
                return@listen
            }
            activeConnections += connection
            try {
                pool.execute {
                    try {
                        serve(connection, handler)
                    } finally {
                        activeConnections -= connection
                        runCatching { connection.close() }
                    }
                }
            } catch (_: RejectedExecutionException) {
                activeConnections -= connection
                runCatching { connection.close() }
            }
        }
    }

    private fun serve(connection: Connection, handler: MithaqHttpHandler) {
        var requestMethod = "GET"
        val limits = HttpLimits(
            maxHeaderBytes = maxRequestHeaderBytes,
            maxHeaderCount = maxRequestHeaderCount,
            maxBodyBytes = maxRequestBodyBytes,
        )
        val response = try {
            connection.readTimeoutMs = readTimeoutMs
            val input = BufferedInputStream(connection.getInputStream(), 16 * 1024)
            val wire = HttpWire.readRequest(input, limits)
            requestMethod = wire.method
            val question = wire.target.indexOf('?')
            val path = if (question < 0) wire.target else wire.target.substring(0, question)
            val query = if (question < 0) null else wire.target.substring(question + 1)
            if (!path.startsWith('/')) throw HttpWireException(400, "invalid request target")
            val request = MithaqHttpRequest(
                method = wire.method,
                target = wire.target,
                path = path,
                query = query,
                httpVersion = wire.version,
                headers = wire.headers,
                remoteDeviceId = connection.deviceId,
                localPort = connection.port,
                bodyBytes = wire.body,
            )
            val handled: MithaqHttpResponse? = try {
                handler.handle(request)
            } catch (_: Throwable) {
                MithaqHttpResponse(500)
            }
            handled ?: MithaqHttpResponse(500)
        } catch (error: HttpWireException) {
            MithaqHttpResponse(error.statusCode)
        } catch (_: IOException) {
            // The peer disappeared or timed out before a complete request.
            return
        }
        val safeResponse = if (response.statusCode in 200..599) response else MithaqHttpResponse(500)
        try {
            val output = connection.getOutputStream()
            HttpWire.writeResponse(output, requestMethod, safeResponse)
            output.flush()
        } catch (_: IOException) {
            // Peer closed before reading the response; nothing else to do.
        }
    }
}

private class OwnedHttpServerClient(context: Context) {
    @Volatile
    var onServiceConnected: (() -> Unit)? = null

    private val events = object : MithaqEvents {
        override fun onServiceConnected() {
            onServiceConnected?.invoke()
        }
    }

    val client: MithaqClient = MithaqClient(context, events).also { it.bind() }
}

private fun ownedHttpClient(context: Context): MithaqClient =
    MithaqClient(context).also { it.bind() }

private val httpThreadSequence = AtomicInteger(1)

private fun daemonThreadFactory(prefix: String): ThreadFactory = ThreadFactory { runnable ->
    Thread(runnable, "$prefix-${httpThreadSequence.getAndIncrement()}").apply {
        isDaemon = true
    }
}
