package com.iamfaizankhalid.mithaq.core.transport

import android.content.Context
import com.iamfaizankhalid.mithaq.core.contacts.Endpoint
import com.iamfaizankhalid.mithaq.core.net.addressHost
import com.iamfaizankhalid.mithaq.core.net.sanitizeDialAddresses
import com.iamfaizankhalid.mithaq.core.net.sanitizeTicketAddresses
import computer.iroh.Accepting
import computer.iroh.BiStream
import computer.iroh.Connection
import computer.iroh.EndpointAddr
import computer.iroh.EndpointId
import computer.iroh.EndpointOptions
import computer.iroh.HomeRelayCallback
import computer.iroh.Incoming
import computer.iroh.PathChangeCallback
import computer.iroh.PathSnapshot
import computer.iroh.RelayConfig
import computer.iroh.RelayMode
import computer.iroh.WatchHandle
import computer.iroh.presetMinimal
import computer.iroh.presetN0DisableRelay
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.coroutineContext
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
import java.util.concurrent.atomic.AtomicInteger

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
    private val lifecycle = Mutex()
    private val stateLock = Any()
    @Volatile private var ready = CompletableDeferred<Boolean>()
    @Volatile private var endpoint: computer.iroh.Endpoint? = null
    @Volatile private var endpointStop: CompletableDeferred<Unit>? = null
    /** Bumped whenever a bind-time setting changes and a rebind is required. */
    @Volatile private var configRevision = 0L
    @Volatile private var endpointRevision = -1L
    private val activeDials = AtomicInteger(0)
    private var acceptJob: Job? = null
    @Volatile private var running = false
    @Volatile private var lastLoggedTicket: String? = null
    @Volatile private var relayEnabled = false
    @Volatile private var relayTrafficEnabled = true
    @Volatile private var relayUrls: List<String> = emptyList()
    @Volatile private var relayFallbackActive = false
    private var relayFallbackJob: Job? = null
    private var relayCleanupJob: Job? = null
    /** Fallbacks we inserted live; removed once the preferred relay is attached. */
    private val stagedFallbackUrls = LinkedHashSet<String>()
    /** True once a fallback relay is present in the current endpoint's relay map. */
    @Volatile private var fallbackRelayReady = false
    /** Relays the current endpoint reports as actually connected. */
    @Volatile private var connectedRelayUrls: List<String> = emptyList()
    /** Completes once a selected relay is attached to the current endpoint. */
    @Volatile private var relayReadySignal = CompletableDeferred<Unit>()
    private var homeRelayWatch: WatchHandle? = null
    @Volatile private var discoveryEnabled = false
    @Volatile private var incomingCallback: ((IrohChannel) -> Unit)? = null
    @Volatile private var externalAddrs: Set<String> = emptySet()
    private val externalLock = Mutex()
    private val activeChannels = java.util.concurrent.ConcurrentHashMap.newKeySet<IrohChannel>()
    private val limitedLogAt = java.util.concurrent.ConcurrentHashMap<String, Long>()

    /** Rate-limits noisy accept-loop failures while peers keep knocking. */
    private fun logLimited(key: String, intervalMs: Long, message: () -> String) {
        val now = System.currentTimeMillis()
        val previous = limitedLogAt[key]
        if (previous != null && now - previous < intervalMs) return
        limitedLogAt[key] = now
        log(message())
    }

    /**
     * Fires with the UDP port iroh actually bound, so a router mapping can be
     * requested for that exact port. The port can change when the endpoint is
     * recreated (for example when relays are enabled).
     */
    @Volatile var onBound: ((Int) -> Unit)? = null

    val isReady: Boolean get() = endpoint != null

    fun start(onIncoming: (IrohChannel) -> Unit) {
        incomingCallback = onIncoming
        val pending = synchronized(stateLock) {
            running = true
            if (endpoint != null) return
            newReady()
        }
        scope.launch(Dispatchers.IO) {
            lifecycle.withLock {
                if (!running || endpoint != null) {
                    pending.complete(endpoint != null)
                    return@withLock
                }
                bindLocked("start", pending)
            }
        }
    }

    /**
     * Recreates the endpoint after Android's default network changes. The
     * iroh FFI in use has no direct `network_change()` call, and a fresh
     * endpoint bound to the same identity key and UDP port clears stale
     * sockets, relay paths and address observations left on the old network.
     */
    suspend fun rebind(reason: String, fallbackNow: Boolean = false): Boolean {
        if (!running) return false
        return lifecycle.withLock {
            // Once the old endpoint is torn down the rebind has to finish,
            // otherwise a rapid second callback could strand the transport
            // with no endpoint at all.
            withContext(NonCancellable) {
                if (!running) return@withContext false
                log("iroh: rebinding after $reason")
                val pending = newReady()
                val old: computer.iroh.Endpoint?
                val oldStop: CompletableDeferred<Unit>?
                val oldAccept: Job?
                val oldFallback: Job?
                val oldCleanup: Job?
                val oldWatch: WatchHandle?
                synchronized(stateLock) {
                    old = endpoint
                    oldStop = endpointStop
                    oldAccept = acceptJob
                    oldFallback = relayFallbackJob
                    oldCleanup = relayCleanupJob
                    oldWatch = homeRelayWatch
                    endpoint = null
                    endpointStop = null
                    endpointRevision = -1L
                    acceptJob = null
                    relayFallbackJob = null
                    relayCleanupJob = null
                    stagedFallbackUrls.clear()
                    relayFallbackActive = false
                    fallbackRelayReady = false
                    homeRelayWatch = null
                    connectedRelayUrls = emptyList()
                    relayReadySignal = CompletableDeferred()
                }
                disposeHomeRelayWatch(oldWatch)
                oldFallback?.cancel()
                oldCleanup?.cancel()
                oldAccept?.cancel()
                oldStop?.complete(Unit)
                if (oldAccept != null) withTimeoutOrNull(1_000) { oldAccept.join() }
                externalLock.withLock { externalAddrs = emptySet() }
                if (old != null) closeEndpoint(old)
                if (!running) {
                    pending.complete(false)
                    return@withContext false
                }
                bindLocked(reason, pending, fallbackNow)
            }
        }
    }

    private fun newReady(): CompletableDeferred<Boolean> =
        CompletableDeferred<Boolean>().also { ready = it }

    private suspend fun bindLocked(
        reason: String,
        pending: CompletableDeferred<Boolean> = newReady(),
        fallbackNow: Boolean = false,
    ): Boolean {
        if (!running) {
            pending.complete(false)
            return false
        }
        return try {
            computer.iroh.IrohAndroid.installAndroidContext(context)
            val key = loadOrCreateKey()
            val revision = configRevision
            val selectedRelays = if (relayEnabled) relayUrls else emptyList()
            val bootstrapRelays = when {
                selectedRelays.isEmpty() -> emptyList()
                fallbackNow -> selectedRelays
                else -> RelayPolicy.bootstrap(selectedRelays)
            }
            val options = EndpointOptions(
                // Minimal keeps the crypto provider and disables n0
                // DNS/pkarr discovery, which is the default: Mithaq
                // exchanges tickets itself, and that discovery would publish
                // and look up addresses in the background. When the user
                // opts in, replay the n0 preset without its default relays
                // (relayMode below still selects the explicit relay set).
                preset = if (discoveryEnabled) {
                    presetN0DisableRelay()
                } else {
                    presetMinimal()
                },
                secretKey = key,
                alpns = listOf(ALPN),
                relayMode = if (bootstrapRelays.isNotEmpty()) {
                    // The selected set is explicit, so a relay the user
                    // unchecked is never probed or used. When aps1 is selected
                    // it is the only relay at bind time; the other selected
                    // relays are added only if aps1 does not become reachable.
                    RelayMode.customFromUrls(bootstrapRelays)
                } else {
                    RelayMode.disabled()
                },
            )
            // A random UDP port makes every stored ticket stale after a
            // restart: the peer ID stays, but no advertised address is
            // reachable. Pin the port so an old ticket still dials the
            // same endpoint; fall back to an ephemeral port if the fixed
            // one is taken by another app.
            var fixed: computer.iroh.Endpoint? = null
            var fixedError: Throwable? = null
            val fixedStartedAt = System.currentTimeMillis()
            for (attempt in 0 until 60) {
                try {
                    fixed = computer.iroh.Endpoint.bind(
                        options.copy(bindAddr = "$IROH_BIND_ADDRESS:$IROH_BIND_PORT"),
                    )
                    break
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Throwable) {
                    fixedError = error
                    if (attempt < 59) delay(100)
                }
            }
            val bound = fixed ?: run {
                val detail = fixedError?.let { "${it.javaClass.simpleName}: ${it.message}" }
                val waited = System.currentTimeMillis() - fixedStartedAt
                log("iroh: fixed UDP port $IROH_BIND_PORT unavailable after ${waited}ms ($detail)")
                computer.iroh.Endpoint.bind(options)
            }
            val stop = CompletableDeferred<Unit>()
            val installed = synchronized(stateLock) {
                if (!running) {
                    false
                } else {
                    endpoint = bound
                    endpointStop = stop
                    endpointRevision = revision
                    relayFallbackActive = fallbackNow && RelayPolicy.preferred(selectedRelays) != null
                    fallbackRelayReady = relayFallbackActive
                    relayFallbackJob?.cancel()
                    relayFallbackJob = null
                    relayCleanupJob?.cancel()
                    relayCleanupJob = null
                    stagedFallbackUrls.clear()
                    if (fallbackNow && RelayPolicy.preferred(selectedRelays) != null) {
                        stagedFallbackUrls.addAll(RelayPolicy.fallbacks(selectedRelays))
                    }
                    connectedRelayUrls = emptyList()
                    relayReadySignal = CompletableDeferred()
                    homeRelayWatch = null
                    val callback = incomingCallback
                    acceptJob?.cancel()
                    acceptJob = if (callback != null) {
                        scope.launch(Dispatchers.IO) { acceptLoop(bound, stop, callback) }
                    } else {
                        null
                    }
                    true
                }
            }
            if (!installed) {
                closeEndpoint(bound)
                pending.complete(false)
                return false
            }
            val relayReady = synchronized(stateLock) { relayReadySignal }
            val watch = runCatching {
                bound.watchHomeRelay(object : HomeRelayCallback {
                    override suspend fun onChange(relayUrls: List<String>) {
                        val attached = relayUrls
                            .map { it.trim() }
                            .filter { it.isNotEmpty() }
                            .distinct()
                        var usable = emptyList<String>()
                        var changed = false
                        synchronized(stateLock) {
                            if (endpoint !== bound) return@synchronized
                            val selected = if (relayEnabled) this@IrohTransport.relayUrls else emptyList()
                            usable = RelayPolicy.filterSelected(attached, selected)
                            changed = connectedRelayUrls != attached
                            connectedRelayUrls = attached
                            if (usable.isNotEmpty()) relayReady.complete(Unit)
                        }
                        if (changed && usable.isNotEmpty()) {
                            log("iroh: connected relays ${usable.joinToString()}")
                        }
                        if (usable.isNotEmpty()) scheduleFallbackCleanup()
                    }
                })
            }.onFailure {
                log("iroh: home relay watch failed: ${it.message}")
            }.getOrNull()
            val keepWatch = synchronized(stateLock) {
                if (endpoint === bound) {
                    homeRelayWatch = watch
                    true
                } else {
                    false
                }
            }
            if (!keepWatch) disposeHomeRelayWatch(watch)
            pending.complete(true)
            log("iroh: endpoint ${bound.id()}" + if (reason == "start") "" else " ($reason)")
            log("iroh: bound sockets ${bound.boundSockets()}")
            if (bootstrapRelays.isNotEmpty()) {
                val preferred = RelayPolicy.preferred(selectedRelays)
                if (preferred != null) {
                    if (fallbackNow) {
                        log("iroh: using fallback relays ($preferred unreachable)")
                    } else {
                        val fallbacks = RelayPolicy.fallbacks(selectedRelays)
                        log(
                            "iroh: preferred relay $preferred" +
                                if (fallbacks.isNotEmpty()) " (fallbacks staged)" else "",
                        )
                        schedulePreferredFallback(bound, stop)
                    }
                }
            }
            boundUdpPort(bound)?.let { port -> onBound?.invoke(port) }
            true
        } catch (cancelled: CancellationException) {
            pending.complete(false)
            throw cancelled
        } catch (error: Throwable) {
            pending.complete(false)
            log("iroh: bind failed: ${error.message}")
            false
        }
    }

    /**
     * Keeps aps1 as Iroh's only home relay unless it fails to attach within
     * a short grace period. This is a one-shot check per bind, not a periodic
     * poll: network changes rebind and try aps1 first again. When aps1 does
     * not attach, the other selected relays are added to the live endpoint so
     * existing connections are not torn down by a rebind.
     */
    private fun schedulePreferredFallback(
        bound: computer.iroh.Endpoint,
        stop: CompletableDeferred<Unit>,
    ) {
        val job = scope.launch(Dispatchers.IO) {
            if (stop.isCompleted || endpoint !== bound) return@launch
            // addr().relayUrl() can name the configured relay before the
            // endpoint has connected to it. online() resolves only when a
            // usable home relay is actually attached, so a timeout is the
            // signal to add the staged fallbacks.
            val online = try {
                withTimeoutOrNull(PREFERRED_RELAY_FALLBACK_MS) {
                    bound.online()
                    true
                } ?: false
            } catch (cancelled: CancellationException) {
                if (!kotlinx.coroutines.currentCoroutineContext().isActive) throw cancelled
                false
            } catch (_: Throwable) {
                false
            }
            if (stop.isCompleted || endpoint !== bound) return@launch
            if (online) {
                val home = runCatching { bound.addr().relayUrl() }.getOrNull()
                log("iroh: preferred relay reachable (${home ?: "online"})")
                return@launch
            }
            if (!relayEnabled) return@launch
            val selected = relayUrls
            val fallbacks = RelayPolicy.fallbacksWhenOffline(selected, online = false)
            synchronized(stateLock) {
                if (endpoint !== bound || stop.isCompleted) return@launch
                relayFallbackActive = true
            }
            if (fallbacks.isEmpty()) return@launch
            log("iroh: preferred relay unreachable, adding fallback relays: ${fallbacks.joinToString()}")
            for (url in fallbacks) {
                if (stop.isCompleted || endpoint !== bound) return@launch
                log("iroh: adding fallback relay $url")
                runCatching { bound.insertRelay(RelayConfig(url = url, quicPort = RELAY_QUIC_PORT)) }
                    .onSuccess {
                        log("iroh: added fallback relay $url")
                        // A live-inserted fallback can carry relayed traffic
                        // even though online() and the home-relay watcher keep
                        // reporting nothing on some networks. Treat the
                        // endpoint as publish-ready once the fallback relay is
                        // in its live relay map.
                        synchronized(stateLock) {
                            if (endpoint === bound) {
                                fallbackRelayReady = true
                                stagedFallbackUrls.add(url)
                                relayReadySignal.complete(Unit)
                            }
                        }
                        scheduleFallbackCleanup()
                    }
                    .onFailure { log("iroh: fallback relay add failed for $url: ${it.message}") }
            }
        }
        synchronized(stateLock) {
            if (endpoint === bound) {
                relayFallbackJob?.cancel()
                relayFallbackJob = job
            } else {
                job.cancel()
            }
        }
    }

    /**
     * Fallbacks are only meant to hold the endpoint online while the preferred
     * relay is unreachable. Once the preferred relay attaches and no active
     * stream still rides a fallback, remove the extra relay sockets instead of
     * keeping both connected for the rest of the process lifetime.
     */
    private fun scheduleFallbackCleanup() {
        val bound = endpoint ?: return
        val job = scope.launch(start = CoroutineStart.LAZY, context = Dispatchers.IO) {
            try {
                cleanupFallbackRelays(bound)
            } finally {
                val self = coroutineContext[Job]
                synchronized(stateLock) {
                    if (relayCleanupJob === self) relayCleanupJob = null
                }
            }
        }
        synchronized(stateLock) {
            if (endpoint !== bound || relayCleanupJob?.isActive == true) {
                job.cancel()
            } else {
                relayCleanupJob = job
                job.start()
            }
        }
    }

    private suspend fun cleanupFallbackRelays(bound: computer.iroh.Endpoint) {
        val candidates: List<String>
        synchronized(stateLock) {
            if (endpoint !== bound || stagedFallbackUrls.isEmpty()) return
            val selected = if (relayEnabled) relayUrls else emptyList()
            val inUse = activeChannels.flatMapTo(HashSet()) { channel ->
                channel.relayRemoteAddresses().map(RelayPolicy::key)
            }
            candidates = RelayPolicy.removableFallbacks(
                selected = selected,
                fallbackUrls = stagedFallbackUrls,
                attached = connectedRelayUrls,
                inUseKeys = inUse,
            )
        }
        if (candidates.isEmpty()) return
        for (url in candidates) {
            if (endpoint !== bound) return
            val removed = runCatching { bound.removeRelay(url) }.getOrElse { error ->
                log("iroh: fallback relay remove failed for $url: ${error.message}")
                false
            }
            if (removed) {
                log("iroh: removed fallback relay $url (preferred relay attached)")
            }
            synchronized(stateLock) {
                if (endpoint === bound) {
                    stagedFallbackUrls.removeAll { RelayPolicy.key(it) == RelayPolicy.key(url) }
                    if (stagedFallbackUrls.isEmpty()) fallbackRelayReady = false
                }
            }
        }
    }

    private fun disposeHomeRelayWatch(watch: WatchHandle?) {
        if (watch == null) return
        runCatching { watch.close() }
    }

    private suspend fun closeEndpoint(bound: computer.iroh.Endpoint) {
        withContext(NonCancellable) {
            val startedAt = System.currentTimeMillis()
            // Pending connect futures clone the native endpoint, and iroh
            // only releases the UDP socket once every clone is dropped. Wait
            // for retired dials to unwind so the fixed port frees immediately.
            while (activeDials.get() > 0 && System.currentTimeMillis() - startedAt < 1_500) {
                delay(20)
            }
            try {
                withTimeoutOrNull(4_000) { bound.shutdown() }
            } catch (_: Throwable) {
                // The endpoint may already be closed or an in-flight bind failed.
            }
            runCatching { bound.close() }
            log("iroh: closed previous endpoint in ${System.currentTimeMillis() - startedAt}ms")
        }
    }

    suspend fun awaitReady(timeoutMs: Long): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (true) {
            if (endpoint != null) return true
            val pending = ready
            val remaining = deadline - System.currentTimeMillis()
            if (remaining <= 0) return false
            val result = try {
                withTimeoutOrNull(remaining) { pending.await() }
            } catch (cancelled: CancellationException) {
                throw cancelled
            }
            if (result == null || !result) return false
            if (endpoint != null) return true
        }
    }

    /**
     * Waits until the endpoint matches the latest bind-time configuration and,
     * when relays are enabled, has attached to a usable relay. A freshly bound
     * endpoint can report no relay for the first few seconds; publishing its
     * signed record in that window makes peers discard relay reachability.
     * This is a bounded local state check inside the publish job, not a
     * background refresh.
     */
    suspend fun awaitPublishReady(timeoutMs: Long): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (true) {
            val bound: computer.iroh.Endpoint?
            val stop: CompletableDeferred<Unit>?
            val relayReady: CompletableDeferred<Unit>?
            val current: Boolean
            val relaysExpected: Boolean
            synchronized(stateLock) {
                bound = endpoint
                stop = endpointStop
                current = bound != null && stop != null && endpointRevision == configRevision
                relaysExpected = relayEnabled
                relayReady = if (current) relayReadySignal else null
            }
            if (current && bound != null && stop != null && relayReady != null) {
                if (!relaysExpected) return true
                if (relayReady.isCompleted) return true
                val remaining = deadline - System.currentTimeMillis()
                if (remaining <= 0) return false
                // addr().relayUrl() can name a configured relay before the
                // connection to it succeeds. online() resolves once a usable
                // home relay is attached, but a live-inserted fallback relay
                // can carry traffic without making online() resolve. The
                // endpoint's connected-relay watcher covers that case.
                val ready = withTimeoutOrNull(remaining) {
                    coroutineScope {
                        val onlineJob = async {
                            try {
                                bound.online()
                                true
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (_: Throwable) {
                                false
                            }
                        }
                        val relayJob = async {
                            relayReady.await()
                            true
                        }
                        val retiredJob = async {
                            stop.await()
                            false
                        }
                        try {
                            select<Boolean> {
                                onlineJob.onAwait { it }
                                relayJob.onAwait { it }
                                retiredJob.onAwait { false }
                            }
                        } finally {
                            onlineJob.cancel()
                            relayJob.cancel()
                            retiredJob.cancel()
                        }
                    }
                } ?: false
                if (ready && endpoint === bound && endpointRevision == configRevision) return true
            }
            val remaining = deadline - System.currentTimeMillis()
            if (remaining <= 0) return false
            delay(minOf(PUBLISH_READY_POLL_MS, remaining))
        }
    }

    /** Relays currently selected for signaling and traffic, empty when disabled. */
    fun selectedRelayUrls(): List<String> = synchronized(stateLock) {
        if (relayEnabled) relayUrls else emptyList()
    }

    /** Whether [url] is currently selected for signaling and traffic. */
    fun isRelaySelected(url: String): Boolean =
        RelayPolicy.isSelected(url, selectedRelayUrls())

    /** A self-contained address ticket that another device can dial directly. */
    fun ticket(): String? {
        val bound = endpoint ?: return null
        return runCatching {
            val addr = bound.addr()
            val direct = sanitizeTicketAddresses(
                addr.directAddresses(),
                externalAddrs.mapTo(HashSet()) { addressHost(it) },
            )
            val selected = selectedRelayUrls()
            val connected: List<String>
            val fallbackReady: Boolean
            synchronized(stateLock) {
                connected = connectedRelayUrls
                fallbackReady = fallbackRelayReady
            }
            // Prefer a relay the endpoint is actually attached to (or the
            // fallback it inserted once the preferred relay failed) over the
            // bind-time preferred relay.
            val usable = connected.ifEmpty {
                if (fallbackReady) RelayPolicy.fallbacks(selected) else emptyList()
            }
            val candidates = RelayPolicy.ticketRelays(
                configured = addr.relayUrl(),
                selected = selected,
                connected = usable,
            )
            val ticket = JSONObject()
                .put("id", addr.id().toString())
                .apply {
                    candidates.firstOrNull()?.let { put("relay", it) }
                    if (candidates.size > 1) put("relays", JSONArray(candidates.drop(1)))
                    put("addrs", JSONArray(direct))
                }
                .toString()
            // Addresses change when the phone joins another network. Log the
            // ticket only when it changes so a stale direct address is visible.
            if (ticket != lastLoggedTicket) {
                lastLoggedTicket = ticket
                log("iroh: ticket relay=${candidates.firstOrNull() ?: "none"} addrs=$direct")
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
        val hostText = if (host.contains(':') && !host.startsWith("[")) "[$host]" else host
        val wanted = "$hostText:$port"
        scope.launch(Dispatchers.IO) {
            externalLock.withLock {
                val bound = endpoint ?: return@withLock
                val stale = externalAddrs - wanted
                stale.forEach { runCatching { bound.removeExternalAddr(it) } }
                val added = runCatching { bound.addExternalAddr(wanted) }.isSuccess
                if (endpoint !== bound) return@withLock
                externalAddrs = if (added) setOf(wanted) else externalAddrs - wanted
                if (added && stale.isEmpty()) log("iroh: external address $wanted")
            }
        }
    }

    /** Drops a mapping this device published earlier. */
    fun clearExternalAddress() {
        scope.launch(Dispatchers.IO) {
            externalLock.withLock {
                val bound = endpoint ?: return@withLock
                externalAddrs.forEach { runCatching { bound.removeExternalAddr(it) } }
                if (endpoint === bound) externalAddrs = emptySet()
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

    /**
     * Selects which relays may be used and whether Iroh's n0 DNS/pkarr
     * discovery is enabled. Both are bind-time settings, so a change recreates
     * the endpoint without dropping other settings.
     */
    fun syncConfig(
        relayEnabled: Boolean,
        urls: List<String>,
        discovery: Boolean,
        relayTrafficEnabled: Boolean = relayEnabled,
    ) {
        val target = if (relayEnabled) RelayPolicy.distinctByKey(urls) else emptyList()
        var previous: List<String> = emptyList()
        var discoveryChanged = false
        var selectionChanged = false
        var preferredChanged = false
        var modeChanged = false
        var trafficChanged = false
        synchronized(stateLock) {
            previous = relayUrls
            discoveryChanged = discovery != discoveryEnabled
            selectionChanged = previous.map(RelayPolicy::key).toSet() !=
                target.map(RelayPolicy::key).toSet()
            preferredChanged =
                RelayPolicy.preferred(previous)?.let(RelayPolicy::key) !=
                    RelayPolicy.preferred(target)?.let(RelayPolicy::key)
            trafficChanged = relayTrafficEnabled != this.relayTrafficEnabled
            modeChanged = target.isEmpty() != previous.isEmpty() ||
                discoveryChanged || preferredChanged || selectionChanged
            this.relayEnabled = relayEnabled
            this.relayTrafficEnabled = relayTrafficEnabled
            relayUrls = target
            discoveryEnabled = discovery
            if (modeChanged) configRevision++
        }
        if (discoveryChanged) {
            log("iroh: address discovery ${if (discovery) "on" else "off"}")
        }
        if (selectionChanged) {
            log("iroh: selected relays ${target.joinToString().ifEmpty { "none" }}")
        }
        if (selectionChanged || trafficChanged) {
            // Re-check live streams immediately instead of waiting for iroh's
            // next path-change callback; a stream over a relay that was just
            // unchecked or disabled must not keep carrying traffic.
            activeChannels.forEach { runCatching { it.recheckRelayPolicy() } }
        }
        if (modeChanged) {
            // Enabling, disabling or changing relays or discovery changes how
            // the endpoint binds, so the socket has to be recreated. A fresh
            // bind contains only the currently selected relays, never a
            // removed one. Active streams keep their own sessions and rebound
            // paths are picked up by the connection manager.
            val callback = incomingCallback
            scope.launch(Dispatchers.IO) {
                if (running) {
                    rebind(
                        when {
                            discoveryChanged -> "address discovery changed"
                            selectionChanged -> "relay selection changed"
                            preferredChanged -> "preferred relay changed"
                            else -> "relay mode changed"
                        },
                    )
                } else if (callback != null) {
                    start(callback)
                }
            }
            return
        }
        val bound = endpoint ?: return
        val previousKeys = previous.map(RelayPolicy::key).toSet()
        val targetKeys = target.map(RelayPolicy::key).toSet()
        val toAdd = target.filterNot { RelayPolicy.key(it) in previousKeys }
        val toRemove = previous.filterNot { RelayPolicy.key(it) in targetKeys }
        scope.launch(Dispatchers.IO) {
            toAdd.forEach { url ->
                // While aps1 is staged, wait for its one-shot fallback check
                // before adding any alternative relays.
                if (!relayFallbackActive && RelayPolicy.preferred(target) != null) {
                    return@forEach
                }
                runCatching { bound.insertRelay(RelayConfig(url = url, quicPort = RELAY_QUIC_PORT)) }
                    .onSuccess {
                        synchronized(stateLock) {
                            if (endpoint === bound) {
                                fallbackRelayReady = true
                                if (RelayPolicy.preferred(target) != null) {
                                    stagedFallbackUrls.add(url)
                                }
                                relayReadySignal.complete(Unit)
                            }
                        }
                    }
                    .onFailure { log("iroh: relay add failed for $url: ${it.message}") }
            }
            toRemove.forEach { url ->
                runCatching { bound.removeRelay(url) }
                    .onSuccess {
                        synchronized(stateLock) {
                            if (endpoint === bound) {
                                stagedFallbackUrls.removeAll { RelayPolicy.key(it) == RelayPolicy.key(url) }
                                if (stagedFallbackUrls.isEmpty()) fallbackRelayReady = false
                            }
                        }
                    }
                    .onFailure { log("iroh: relay remove failed for $url: ${it.message}") }
            }
        }
    }

    /**
     * Dials a ticket. [relayOnly] drops the direct addresses so the connection
     * is established through the relay first, which is how a warm relay
     * backup exists while a direct path is already carrying the session.
     * [directOnly] removes the relay address completely. [requireDirect] keeps
     * a relay-introduced connection alive until hole punching selects a direct
     * path, and never opens the Mithaq stream over the relay.
     */
    suspend fun dial(
        ticket: String,
        timeoutMs: Long,
        relayOnly: Boolean = false,
        relayOverride: String? = null,
        directOnly: Boolean = false,
        requireDirect: Boolean = false,
    ): IrohChannel = withTimeout(timeoutMs) {
        val startedAt = System.currentTimeMillis()
        val selected = selectedRelayUrls()
        val address = parseAddress(ticket, selected)
        if (relayOverride != null && !RelayPolicy.isSelected(relayOverride, selected)) {
            throw IOException("relay is not selected: $relayOverride")
        }
        val target = when {
            relayOnly -> {
                val relay = relayOverride ?: address.relayUrl()
                    ?: throw IOException("contact has no selected relay address")
                EndpointAddr(address.id(), relay, emptyList())
            }
            directOnly -> {
                val addrs = address.directAddresses()
                if (addrs.isEmpty()) throw IOException("contact has no direct address")
                EndpointAddr(address.id(), null, addrs)
            }
            relayOverride != null -> {
                EndpointAddr(address.id(), relayOverride, address.directAddresses())
            }
            else -> address
        }
        while (true) {
            val bound: computer.iroh.Endpoint?
            val stop: CompletableDeferred<Unit>?
            synchronized(stateLock) {
                bound = endpoint
                stop = endpointStop
            }
            if (bound == null || stop == null) {
                if (!awaitReady(minOf(timeoutMs, 5_000L))) {
                    throw IOException("iroh is not ready")
                }
                continue
            }
            log(
                "iroh: dial relay=${target.relayUrl() ?: "none"} " +
                    "addrs=${target.directAddresses()}" +
                    if (requireDirect) " (direct required)" else "",
            )
            val conn = try {
                connectWithRetire(bound, stop, target)
            } catch (_: EndpointRetiredException) {
                // Network changed mid-dial; retry on the rebound endpoint.
                continue
            }
            var channel: IrohChannel? = null
            try {
                if (requireDirect) {
                    val remaining = (timeoutMs - (System.currentTimeMillis() - startedAt))
                        .coerceAtLeast(0L)
                    if (!awaitDirectPath(conn, remaining, { false }, log)) {
                        throw IOException("no direct path opened")
                    }
                }
                val bi = conn.openBi()
                val opened = openChannel(conn, bi)
                channel = opened
                opened.logPaths()
                opened.watchPaths()
                if (!opened.enforceRelayPolicy()) {
                    throw IOException("relayed path disabled")
                }
                return@withTimeout opened
            } catch (error: Throwable) {
                val opened = channel
                if (opened != null) {
                    runCatching { opened.close() }
                } else {
                    runCatching { conn.close(0L, "direct path unavailable".toByteArray()) }
                    runCatching { conn.destroy() }
                }
                throw error
            }
        }
        @Suppress("UNREACHABLE_CODE")
        error("unreachable")
    }

    private fun openChannel(connection: Connection, stream: BiStream): IrohChannel {
        val channel = IrohChannel(
            connection = connection,
            stream = stream,
            scope = scope,
            log = log,
            allowRelay = { relayTrafficEnabled },
            selectedRelays = { selectedRelayUrls() },
            onClosed = {
                activeChannels.remove(it)
                scheduleFallbackCleanup()
            },
        )
        activeChannels.add(channel)
        return channel
    }

    private suspend fun connectWithRetire(
        bound: computer.iroh.Endpoint,
        stop: CompletableDeferred<Unit>,
        target: EndpointAddr,
    ): Connection {
        activeDials.incrementAndGet()
        try {
            return coroutineScope {
                val dial = async { bound.connect(target, ALPN) }
                val retired = async { stop.await() }
                try {
                    select<Connection> {
                        dial.onAwait { it }
                        retired.onAwait { throw EndpointRetiredException() }
                    }
                } finally {
                    dial.cancel()
                    retired.cancel()
                }
            }
        } finally {
            activeDials.decrementAndGet()
        }
    }

    fun stop() {
        val old: computer.iroh.Endpoint?
        val oldStop: CompletableDeferred<Unit>?
        val oldAccept: Job?
        val oldFallback: Job?
        val oldCleanup: Job?
        val oldWatch: WatchHandle?
        synchronized(stateLock) {
            running = false
            old = endpoint
            oldStop = endpointStop
            oldAccept = acceptJob
            oldFallback = relayFallbackJob
            oldCleanup = relayCleanupJob
            oldWatch = homeRelayWatch
            endpoint = null
            endpointStop = null
            endpointRevision = -1L
            acceptJob = null
            relayFallbackJob = null
            relayCleanupJob = null
            stagedFallbackUrls.clear()
            relayFallbackActive = false
            fallbackRelayReady = false
            homeRelayWatch = null
            connectedRelayUrls = emptyList()
            relayReadySignal = CompletableDeferred()
        }
        disposeHomeRelayWatch(oldWatch)
        oldFallback?.cancel()
        oldCleanup?.cancel()
        oldAccept?.cancel()
        oldStop?.complete(Unit)
        externalAddrs = emptySet()
        ready.complete(false)
        if (old != null) {
            scope.launch(Dispatchers.IO) {
                lifecycle.withLock {
                    withTimeoutOrNull(1_000) { oldAccept?.join() }
                    closeEndpoint(old)
                }
            }
        }
    }

    private suspend fun acceptLoop(
        bound: computer.iroh.Endpoint,
        stop: CompletableDeferred<Unit>,
        onIncoming: (IrohChannel) -> Unit,
    ) {
        while (true) {
            if (stop.isCompleted) return
            val outcome = coroutineScope {
                val accept = async {
                    try {
                        val next = bound.acceptNext()
                        if (next != null) {
                            AcceptOutcome.Arrived(next)
                        } else {
                            AcceptOutcome.Failed(IOException("accept returned null"))
                        }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (error: Throwable) {
                        AcceptOutcome.Failed(error)
                    }
                }
                val retired = async {
                    stop.await()
                    AcceptOutcome.Stopped
                }
                try {
                    select<AcceptOutcome> {
                        accept.onAwait { it }
                        retired.onAwait { it }
                    }
                } finally {
                    accept.cancel()
                    retired.cancel()
                }
            }
            when (outcome) {
                AcceptOutcome.Stopped -> return
                is AcceptOutcome.Failed -> {
                    // A transient accept error must not silently kill inbound
                    // connectivity for the rest of the endpoint's life.
                    log(
                        "iroh: accept failed: " +
                            "${outcome.error.javaClass.simpleName}: ${outcome.error.message}",
                    )
                    delay(200)
                }
                is AcceptOutcome.Arrived -> {
                    val incoming = outcome.incoming
                    scope.launch(Dispatchers.IO) {
                        var accepting: Accepting? = null
                        var conn: Connection? = null
                        var stage = "incoming.accept"
                        try {
                            val pending = incoming.accept()
                            accepting = pending
                            if (!pending.alpn().contentEquals(ALPN)) return@launch
                            stage = "pending.connect"
                            val connected = pending.connect()
                            runCatching { pending.destroy() }
                            accepting = null
                            conn = connected
                            stage = "acceptBi"
                            val bi = connected.acceptBi()
                            val channel = openChannel(connected, bi)
                            conn = null
                            channel.watchPaths()
                            onIncoming(channel)
                        } catch (error: Throwable) {
                            logLimited("inbound-failed-$stage", 60_000L) {
                                "iroh: inbound failed at $stage: " +
                                    "${error.javaClass.simpleName}: ${error.message}"
                            }
                        } finally {
                            runCatching { accepting?.destroy() }
                            runCatching { conn?.destroy() }
                            runCatching { incoming.destroy() }
                        }
                    }
                }
            }
        }
    }

    private fun parseAddress(ticket: String, selected: List<String>): EndpointAddr {
        val trimmed = ticket.trim()
        val json = runCatching { JSONObject(trimmed) }.getOrNull()
            ?: return EndpointAddr(EndpointId.fromString(trimmed), null, emptyList())
        val id = EndpointId.fromString(json.getString("id"))
        // A ticket is peer-controlled input. Only relays selected on this
        // device may be dialled, even if the ticket names another one first.
        val relay = RelayPolicy.filterSelected(IrohTicket.relays(json), selected).firstOrNull()
        val advertised = buildList {
            val array = json.optJSONArray("addrs") ?: JSONArray()
            for (i in 0 until array.length()) add(array.optString(i))
        }
        val addresses = sanitizeDialAddresses(advertised)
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

        /** Grace period for aps1 before other selected relays are added. */
        const val PREFERRED_RELAY_FALLBACK_MS = 5_000L

        /**
         * QUIC address-discovery port matching iroh's RelayConfig.from(url).
         * Leaving quicPort unset disables QAD probes for a live-inserted
         * relay, so net_report can never pick it as the home relay.
         */
        private const val RELAY_QUIC_PORT: UShort = 7842u

        /** Local bind/relay check interval while publishing an endpoint record. */
        private const val PUBLISH_READY_POLL_MS = 100L
    }
}

/** The active path of a session, described by transport and address. */
data class ConnectionPathInfo(val kind: String, val address: String)

private class EndpointRetiredException : IOException("iroh endpoint is being rebound")

private sealed interface AcceptOutcome {
    data class Arrived(val incoming: Incoming) : AcceptOutcome
    data class Failed(val error: Throwable) : AcceptOutcome
    data object Stopped : AcceptOutcome
}

private fun Connection.directSelected(): Boolean = runCatching {
    paths().any { it.isSelected && it.isIp }
}.getOrDefault(false)

/**
 * Waits for iroh's hole punching to move a relay-introduced connection onto a
 * direct IP path. Returns false when the connection closes or time runs out.
 */
private suspend fun awaitDirectPath(
    connection: Connection,
    timeoutMs: Long,
    isClosed: () -> Boolean,
    log: (String) -> Unit,
): Boolean {
    if (connection.directSelected()) return true
    log("iroh: waiting for a direct path after relay introduction")
    val deadline = System.currentTimeMillis() + timeoutMs.coerceAtLeast(0L)
    while (true) {
        if (isClosed()) return false
        if (runCatching { connection.closeReason() }.getOrNull() != null) return false
        if (connection.directSelected()) {
            log("iroh: direct path selected")
            return true
        }
        if (System.currentTimeMillis() >= deadline) return false
        delay(100)
    }
}

/**
 * Adapts one iroh QUIC bi-directional stream to the blocking byte channel the
 * rest of Mithaq already speaks.
 */
class IrohChannel(
    private val connection: Connection,
    private val stream: BiStream,
    private val scope: CoroutineScope,
    private val log: (String) -> Unit = {},
    /** Whether relay paths may carry this stream right now. */
    private val allowRelay: () -> Boolean = { true },
    /** Relays currently selected on this device. */
    private val selectedRelays: () -> List<String> = { emptyList() },
    private val onClosed: (IrohChannel) -> Unit = {},
) : DuplexChannel {
    private val send = stream.send()
    private val recv = stream.recv()
    private val inbound = BytePipe()
    private val outbound = LinkedBlockingQueue<ByteArray>(256)
    private val closed = AtomicBoolean(false)
    private val remoteClosed = CompletableDeferred<Unit>()
    @Volatile private var lastLoggedPaths: String? = null
    @Volatile private var pathWatch: WatchHandle? = null
    @Volatile private var relayPolicyEnforced = false

    val isClosed: Boolean get() = closed.get()

    /** True when iroh is currently carrying this stream over a relay. */
    val relayed: Boolean
        get() = runCatching {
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

    /** Relay URLs still referenced by any candidate path of this stream. */
    internal fun relayRemoteAddresses(): List<String> = runCatching {
        connection.paths().filter { it.isRelay }.map { it.remoteAddr }
    }.getOrDefault(emptyList())

    /**
     * Waits for a direct IP path. Used before reading an inbound relayed
     * connection when Relay traffic is off, so the relay only introduces the
     * peers and never carries the Mithaq handshake.
     */
    suspend fun awaitDirect(timeoutMs: Long): Boolean =
        awaitDirectPath(connection, timeoutMs, { closed.get() }, log)

    /**
     * Starts enforcing the relay policy on this stream. Until this is called,
     * a relay-selected path is only an introduction and the watcher must not
     * close it; once enforced, a later fallback to a relay closes the stream
     * whenever Relay traffic is off.
     */
    fun enforceRelayPolicy(): Boolean {
        relayPolicyEnforced = true
        recheckRelayPolicy()
        return !closed.get()
    }

    /** Re-applies the current relay selection/traffic policy to live paths. */
    fun recheckRelayPolicy() {
        if (closed.get() || !relayPolicyEnforced) return
        val paths = runCatching { connection.paths() }.getOrNull() ?: return
        checkRelayPolicy(paths)
    }

    private fun checkRelayPolicy(paths: List<PathSnapshot>) {
        if (closed.get() || !relayPolicyEnforced) return
        // A relay path whose URL is no longer selected is refused even when it
        // is only a candidate, so iroh can never fall back onto it later.
        val selected = selectedRelays()
        val forbidden = paths.firstOrNull { path ->
            !RelayPolicy.pathAllowed(path.remoteAddr, path.isRelay, selected)
        }
        if (forbidden != null) {
            log("iroh: path uses unselected relay ${forbidden.remoteAddr}; closing stream")
            close()
            return
        }
        if (paths.any { it.isSelected && it.isRelay } && !allowRelay()) {
            log("iroh: relay path is disabled; closing stream")
            close()
        }
    }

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
        runCatching {
            pathWatch = connection.watchPaths(object : PathChangeCallback {
                override suspend fun onChange(paths: List<PathSnapshot>) {
                    if (closed.get()) return
                    logPaths()
                    checkRelayPolicy(paths)
                }
            })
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
            remoteClosed.complete(Unit)
        }
    }

    /**
     * Drains the outbound writer after a final handshake message and waits
     * briefly for the peer to close. [close] sends CONNECTION_CLOSE
     * immediately, which can discard a proof that was queued but not yet
     * handed to the QUIC stream.
     */
    suspend fun finishOutputAndAwaitPeer(timeoutMs: Long) {
        if (closed.get()) return
        runCatching { outbound.put(END) }
        withTimeoutOrNull(timeoutMs) { remoteClosed.await() }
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
        val watch = pathWatch
        pathWatch = null
        if (watch != null) runCatching { watch.destroy() }
        runCatching { connection.close(0L, "closed".toByteArray()) }
        // Drop the native handles explicitly. Sending CONNECTION_CLOSE only
        // tells QUIC to close; its Java wrappers and streams still hold arcs
        // that keep the old endpoint's UDP socket bound until GC, which makes
        // the next rebind fail to reclaim its fixed port.
        runCatching { send.destroy() }
        runCatching { recv.destroy() }
        runCatching { stream.destroy() }
        runCatching { connection.destroy() }
        runCatching { onClosed(this) }
    }

    private companion object {
        val END = ByteArray(0)
    }
}

/** A bounded, blocking byte pipe with a timeout-aware read. */
private class BytePipe {
    private val lock = java.util.concurrent.locks.ReentrantLock()
    private val changed = lock.newCondition()
    private val chunks = ArrayDeque<ByteArray>()
    private var closed = false

    val isClosed: Boolean
        get() {
            lock.lock()
            try {
                return closed
            } finally {
                lock.unlock()
            }
        }

    fun push(data: ByteArray) {
        lock.lock()
        try {
            if (closed) return
            chunks.addLast(data)
            changed.signalAll()
        } finally {
            lock.unlock()
        }
    }

    fun close() {
        lock.lock()
        try {
            closed = true
            changed.signalAll()
        } finally {
            lock.unlock()
        }
    }

    fun read(maxBytes: Int, timeoutMs: Long): ByteArray? {
        lock.lock()
        try {
            val deadline = if (timeoutMs > 0) System.currentTimeMillis() + timeoutMs else 0L
            while (chunks.isEmpty() && !closed) {
                if (deadline == 0L) {
                    changed.await()
                } else {
                    val remaining = deadline - System.currentTimeMillis()
                    if (remaining <= 0) return null
                    changed.await(remaining, java.util.concurrent.TimeUnit.MILLISECONDS)
                }
            }
            if (chunks.isEmpty()) return null
            val first = chunks.removeFirst()
            if (first.size <= maxBytes) return first
            val head = first.copyOfRange(0, maxBytes)
            chunks.addFirst(first.copyOfRange(maxBytes, first.size))
            return head
        } finally {
            lock.unlock()
        }
    }
}
