package com.iamfaizankhalid.mithaq.core.transport

import android.content.Context
import com.iamfaizankhalid.mithaq.core.contacts.Endpoint
import computer.iroh.BiStream
import computer.iroh.Connection
import computer.iroh.EndpointAddr
import computer.iroh.EndpointId
import computer.iroh.EndpointOptions
import computer.iroh.RelayConfig
import computer.iroh.RelayMode
import computer.iroh.presetMinimal
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.SocketTimeoutException
import java.security.SecureRandom
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Internet transport backed by iroh: dial a peer by its public endpoint id and
 * carry the ordinary Mithaq byte stream over one QUIC bi-directional stream.
 * Noise, framing and stream multiplexing stay exactly where they are.
 */
class IrohTransport(
    private val context: Context,
    private val scope: CoroutineScope,
    private val log: (String) -> Unit,
) {
    private val keyFile = File(context.filesDir, "iroh-identity.bin")
    @Volatile private var ready = CompletableDeferred<Boolean>()
    private val starting = AtomicBoolean(false)
    private var endpoint: computer.iroh.Endpoint? = null
    private var acceptJob: Job? = null
    @Volatile private var lastLoggedTicket: String? = null
    @Volatile private var relayEnabled = false
    @Volatile private var relayUrls: List<String> = emptyList()
    @Volatile private var incomingCallback: ((IrohChannel) -> Unit)? = null
    @Volatile private var externalAddrs: Set<String> = emptySet()
    private val externalLock = Mutex()

    /**
     * Fires with the UDP port iroh actually bound, so a router mapping can be
     * requested for that exact port. The port can change when the endpoint is
     * recreated (for example when relays are enabled).
     */
    @Volatile var onBound: ((Int) -> Unit)? = null

    val isReady: Boolean get() = endpoint != null

    fun start(onIncoming: (IrohChannel) -> Unit) {
        incomingCallback = onIncoming
        if (endpoint != null || !starting.compareAndSet(false, true)) return
        ready = CompletableDeferred()
        scope.launch(Dispatchers.IO) {
            try {
                computer.iroh.IrohAndroid.installAndroidContext(context)
                val key = loadOrCreateKey()
                val options = EndpointOptions(
                    // The n0 preset bundles DNS/pkarr address discovery.
                    // Mithaq exchanges tickets itself, so that discovery is
                    // redundant and its background publish/lookup traffic
                    // is what leaves the device without a user action.
                    // Minimal keeps the crypto provider; relayMode below
                    // still selects the default relays.
                    preset = presetMinimal(),
                    secretKey = key,
                    alpns = listOf(ALPN),
                    relayMode = if (relayEnabled && relayUrls.isNotEmpty()) {
                        // The selected set is explicit, so a relay the user
                        // unchecked is never probed or used.
                        RelayMode.customFromUrls(relayUrls)
                    } else {
                        RelayMode.disabled()
                    },
                )
                // A random UDP port makes every stored ticket stale after a
                // restart: the peer ID stays, but no advertised address is
                // reachable. Pin the port so an old ticket still dials the
                // same endpoint; fall back to an ephemeral port if the fixed
                // one is taken by another app.
                val bound = runCatching {
                    computer.iroh.Endpoint.bind(options.copy(bindAddr = "$IROH_BIND_ADDRESS:$IROH_BIND_PORT"))
                }.getOrElse {
                    log("iroh: fixed UDP port $IROH_BIND_PORT unavailable (${it.message})")
                    computer.iroh.Endpoint.bind(options)
                }
                endpoint = bound
                ready.complete(true)
                log("iroh: endpoint ${bound.id()}")
                log("iroh: bound sockets ${bound.boundSockets()}")
                acceptJob = scope.launch(Dispatchers.IO) { acceptLoop(bound, onIncoming) }
                boundUdpPort(bound)?.let { port -> onBound?.invoke(port) }
            } catch (error: Throwable) {
                ready.complete(false)
                log("iroh: bind failed: ${error.message}")
            } finally {
                starting.set(false)
            }
        }
    }

    suspend fun awaitReady(timeoutMs: Long): Boolean {
        if (endpoint != null) return true
        return runCatching {
            withTimeout(timeoutMs) { ready.await() }
        }.getOrDefault(false)
    }

    /** A self-contained address ticket that another device can dial directly. */
    fun ticket(): String? {
        val bound = endpoint ?: return null
        return runCatching {
            val addr = bound.addr()
            val direct = addr.directAddresses()
            val relay = addr.relayUrl()
            val ticket = JSONObject()
                .put("id", addr.id().toString())
                .apply {
                    relay?.let { put("relay", it) }
                    put("addrs", JSONArray(direct))
                }
                .toString()
            // Addresses change when the phone joins another network. Log the
            // ticket only when it changes so a stale direct address is visible.
            if (ticket != lastLoggedTicket) {
                lastLoggedTicket = ticket
                log("iroh: ticket relay=${relay ?: "none"} addrs=$direct")
            }
            ticket
        }.getOrNull()
    }

    fun endpointId(): String? = endpoint?.id()?.toString()

    /** The UDP port iroh bound, or 0 while it is not running. */
    fun boundUdpPort(): Int? = endpoint?.let(::boundUdpPort)

    private fun boundUdpPort(bound: computer.iroh.Endpoint): Int? = runCatching {
        bound.boundSockets().firstNotNullOfOrNull { socket ->
            socket.substringAfterLast(':').trim().toIntOrNull()?.takeIf { it in 1..65535 }
        }
    }.getOrNull()

    /**
     * Publishes the router's external UDP endpoint so peers can dial it
     * directly. Iroh merges this with the addresses it discovers itself, and
     * the ticket only advertises what iroh reports.
     */
    fun setExternalAddress(host: String, port: Int) {
        if (host.isBlank() || port !in 1..65535) return
        val wanted = "$host:$port"
        scope.launch(Dispatchers.IO) {
            val bound = endpoint ?: return@launch
            externalLock.withLock {
                val stale = externalAddrs - wanted
                stale.forEach { runCatching { bound.removeExternalAddr(it) } }
                val added = runCatching { bound.addExternalAddr(wanted) }.isSuccess
                externalAddrs = if (added) setOf(wanted) else externalAddrs - wanted
                if (added && stale.isEmpty()) log("iroh: external address $wanted")
            }
        }
    }

    /** Drops a mapping this device published earlier. */
    fun clearExternalAddress() {
        scope.launch(Dispatchers.IO) {
            val bound = endpoint ?: return@launch
            externalLock.withLock {
                externalAddrs.forEach { runCatching { bound.removeExternalAddr(it) } }
                externalAddrs = emptySet()
            }
        }
    }

    /**
     * Built-in n0 relays, nearest to Pakistan first: Singapore, Europe, US
     * East, US West. Iroh probes whatever set it is given; keeping the list in
     * this order means the closest one is the default selection.
     */
    fun defaultRelayServers(): List<String> = runCatching {
        RelayMode.defaultMode().let { mode ->
            try {
                mode.relayMap().use { map -> map.urls() }
            } finally {
                mode.close()
            }
        }
    }.getOrDefault(emptyList()).let(RelayPolicy::ordered)

    /** Direct addresses iroh currently advertises for this endpoint. */
    fun directAddresses(): List<String> = runCatching {
        endpoint?.addr()?.directAddresses().orEmpty()
    }.getOrDefault(emptyList())

    /** Relay currently selected by iroh, if any. */
    fun relayUrl(): String? = runCatching { endpoint?.addr()?.relayUrl() }.getOrNull()

    /** Selects which relays may be used without dropping live connections. */
    fun syncRelays(enabled: Boolean, urls: List<String>) {
        val target = if (enabled) urls.distinct() else emptyList()
        val previous = relayUrls
        val modeChanged = target.isEmpty() != previous.isEmpty()
        relayEnabled = enabled
        relayUrls = target
        if (modeChanged) {
            // Enabling or disabling relays changes how the endpoint binds, so the
            // socket has to be recreated. Active streams keep their own sessions
            // and rebound paths are picked up by the connection manager.
            val callback = incomingCallback
            acceptJob?.cancel()
            acceptJob = null
            val old = endpoint
            endpoint = null
            externalAddrs = emptySet()
            scope.launch(Dispatchers.IO) {
                if (old != null) runCatching { old.close() }
                if (callback != null) start(callback)
            }
            return
        }
        val bound = endpoint ?: return
        val removed = previous - target.toSet()
        val toAdd = target - previous.toSet()
        val toRemove = removed
        scope.launch(Dispatchers.IO) {
            toAdd.forEach { url ->
                runCatching { bound.insertRelay(RelayConfig(url = url)) }
                    .onFailure { log("iroh: relay add failed for $url: ${it.message}") }
            }
            toRemove.forEach { url ->
                runCatching { bound.removeRelay(url) }
                    .onFailure { log("iroh: relay remove failed for $url: ${it.message}") }
            }
        }
    }

    /**
     * Dials a ticket. [relayOnly] drops the direct addresses so the connection
     * is established through the relay first, which is how a warm relay
     * backup exists while a direct path is already carrying the session.
     */
    suspend fun dial(
        ticket: String,
        timeoutMs: Long,
        relayOnly: Boolean = false,
    ): IrohChannel = withTimeout(timeoutMs) {
        val bound = endpoint ?: throw IOException("iroh is not ready")
        val address = parseAddress(ticket)
        val target = if (relayOnly) {
            val relay = address.relayUrl()
                ?: throw IOException("contact has no relay address")
            EndpointAddr(address.id(), relay, emptyList())
        } else {
            address
        }
        log("iroh: dial relay=${target.relayUrl() ?: "none"} addrs=${target.directAddresses()}")
        val conn = bound.connect(target, ALPN)
        val bi = conn.openBi()
        IrohChannel(conn, bi, scope, log).also {
            it.logPaths()
            it.watchPaths()
        }
    }

    fun stop() {
        acceptJob?.cancel()
        acceptJob = null
        val bound = endpoint
        endpoint = null
        externalAddrs = emptySet()
        if (bound != null) scope.launch(Dispatchers.IO) { runCatching { bound.close() } }
    }

    private suspend fun acceptLoop(
        bound: computer.iroh.Endpoint,
        onIncoming: (IrohChannel) -> Unit,
    ) {
        while (true) {
            val incoming = runCatching { bound.acceptNext() }.getOrNull() ?: return
            scope.launch(Dispatchers.IO) {
                runCatching {
                    val accepting = incoming.accept()
                    if (!accepting.alpn().contentEquals(ALPN)) return@runCatching
                    val conn = accepting.connect()
                    val bi = conn.acceptBi()
                    val channel = IrohChannel(conn, bi, scope, log)
                    channel.watchPaths()
                    onIncoming(channel)
                }.onFailure {
                    log("iroh: inbound failed: ${it.javaClass.simpleName}: ${it.message}")
                }
            }
        }
    }

    private fun parseAddress(ticket: String): EndpointAddr {
        val trimmed = ticket.trim()
        val json = runCatching { JSONObject(trimmed) }.getOrNull()
            ?: return EndpointAddr(EndpointId.fromString(trimmed), null, emptyList())
        val id = EndpointId.fromString(json.getString("id"))
        val relay = json.optString("relay").takeIf { it.isNotEmpty() }
        val addresses = buildList {
            val array = json.optJSONArray("addrs") ?: JSONArray()
            for (i in 0 until array.length()) add(array.optString(i))
        }
        return EndpointAddr(id, relay, addresses)
    }

    private fun loadOrCreateKey(): ByteArray {
        if (keyFile.exists()) {
            val bytes = runCatching { keyFile.readBytes() }.getOrNull()
            if (bytes != null && bytes.size == 32) return bytes
        }
        val key = ByteArray(32).also { SecureRandom().nextBytes(it) }
        val tmp = File(keyFile.parentFile, "${keyFile.name}.tmp")
        tmp.writeBytes(key)
        runCatching {
            tmp.setReadable(false, false)
            tmp.setReadable(true, true)
            tmp.setWritable(false, false)
            tmp.setWritable(true, true)
        }
        if (!tmp.renameTo(keyFile)) {
            keyFile.delete()
            tmp.renameTo(keyFile)
        }
        return key
    }

    companion object {
        val ALPN: ByteArray = "mithaq/1".toByteArray(Charsets.US_ASCII)

        /** IPv4 wildcard: the port that routers and tickets can rely on. */
        const val IROH_BIND_ADDRESS = "0.0.0.0"

        /**
         * Stable UDP port, directly below the TCP port. Keeping it constant
         * means a ticket learned on an earlier run still points at this
         * endpoint after a restart or a network switch.
         */
        const val IROH_BIND_PORT = 47822
    }
}

/** The active path of a session, described by transport and address. */
data class ConnectionPathInfo(val kind: String, val address: String)

/**
 * Adapts one iroh QUIC bi-directional stream to the blocking byte channel the
 * rest of Mithaq already speaks.
 */
class IrohChannel(
    private val connection: Connection,
    bi: BiStream,
    private val scope: CoroutineScope,
    private val log: (String) -> Unit = {},
) : DuplexChannel {
    private val send = bi.send()
    private val recv = bi.recv()
    private val inbound = BytePipe()
    private val outbound = LinkedBlockingQueue<ByteArray>(256)
    private val closed = AtomicBoolean(false)
    @Volatile private var lastLoggedPaths: String? = null

    /** True when iroh is currently carrying this stream over a relay. */
    val relayed: Boolean = runCatching {
        connection.paths().firstOrNull { it.isSelected }?.isRelay == true
    }.getOrDefault(false)

    /** The path iroh is using right now: "p2p" or "relay", plus its address. */
    fun path(): ConnectionPathInfo? = runCatching {
        val selected = connection.paths().firstOrNull { it.isSelected } ?: return null
        val kind = when {
            selected.isRelay -> "relay"
            selected.isIp -> "p2p"
            else -> "unknown"
        }
        ConnectionPathInfo(kind, selected.remoteAddr)
    }.getOrNull()

    /** Logs every candidate path once so a failed direct dial is diagnosable. */
    fun logPaths() {
        runCatching {
            val paths = connection.paths().joinToString(", ") {
                "${it.remoteAddr}(selected=${it.isSelected},relay=${it.isRelay},ip=${it.isIp})"
            }
            if (paths == lastLoggedPaths) return
            lastLoggedPaths = paths
            log("iroh: paths [$paths]")
        }
    }

    /**
     * Re-samples the path list for the first two minutes. Hole punching runs
     * in the background, so a direct path often appears well after the relay
     * handshake that the initial sample sees.
     */
    fun watchPaths() {
        scope.launch {
            for (wait in longArrayOf(3_000, 7_000, 15_000, 30_000, 60_000)) {
                delay(wait)
                if (closed.get()) return@launch
                logPaths()
            }
        }
    }

    private val writer: Job = scope.launch(Dispatchers.IO) {
        try {
            while (true) {
                val chunk = outbound.take()
                if (chunk === END) break
                send.writeAll(chunk)
            }
            runCatching { send.finish() }
        } catch (_: Throwable) {
            inbound.close()
        }
    }

    private val reader: Job = scope.launch(Dispatchers.IO) {
        try {
            while (true) {
                val chunk = recv.read(64u * 1024u)
                if (chunk.isEmpty()) break
                inbound.push(chunk)
            }
        } catch (_: Throwable) {
            // Closed or reset; the input side reports EOF.
        } finally {
            inbound.close()
        }
    }

    override val input: InputStream = object : InputStream() {
        override fun read(): Int {
            val one = ByteArray(1)
            val count = read(one, 0, 1)
            return if (count < 0) -1 else one[0].toInt() and 0xff
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (length == 0) return 0
            val chunk = inbound.read(length, readTimeoutMs)
                ?: if (inbound.isClosed) return -1 else throw SocketTimeoutException("iroh read timed out")
            chunk.copyInto(buffer, offset)
            return chunk.size
        }
    }

    override val output: OutputStream = object : OutputStream() {
        override fun write(b: Int) {
            write(byteArrayOf(b.toByte()), 0, 1)
        }

        override fun write(buffer: ByteArray, offset: Int, length: Int) {
            if (length == 0) return
            if (closed.get()) throw IOException("iroh stream is closed")
            outbound.put(buffer.copyOfRange(offset, offset + length))
        }

        override fun flush() = Unit
    }

    override val remoteEndpoint: Endpoint = Endpoint("iroh", 0)

    @Volatile
    private var readTimeoutMs: Long = 0

    override fun setReadTimeout(millis: Int) {
        readTimeoutMs = millis.toLong().coerceAtLeast(0)
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        inbound.close()
        outbound.offer(END)
        writer.cancel()
        reader.cancel()
        runCatching { connection.close(0L, "closed".toByteArray()) }
    }

    private companion object {
        val END = ByteArray(0)
    }
}

/** A bounded, blocking byte pipe with a timeout-aware read. */
private class BytePipe {
    private val lock = Object()
    private val chunks = ArrayDeque<ByteArray>()
    private var closed = false

    val isClosed: Boolean get() = synchronized(lock) { closed }

    fun push(data: ByteArray) {
        synchronized(lock) {
            if (closed) return
            chunks.addLast(data)
            lock.notifyAll()
        }
    }

    fun close() {
        synchronized(lock) {
            closed = true
            lock.notifyAll()
        }
    }

    fun read(maxBytes: Int, timeoutMs: Long): ByteArray? {
        synchronized(lock) {
            val deadline = if (timeoutMs > 0) System.currentTimeMillis() + timeoutMs else 0L
            while (chunks.isEmpty() && !closed) {
                if (deadline == 0L) {
                    lock.wait()
                } else {
                    val remaining = deadline - System.currentTimeMillis()
                    if (remaining <= 0) return null
                    lock.wait(remaining)
                }
            }
            if (chunks.isEmpty()) return null
            val first = chunks.removeFirst()
            if (first.size <= maxBytes) return first
            val head = first.copyOfRange(0, maxBytes)
            chunks.addFirst(first.copyOfRange(maxBytes, first.size))
            return head
        }
    }
}
