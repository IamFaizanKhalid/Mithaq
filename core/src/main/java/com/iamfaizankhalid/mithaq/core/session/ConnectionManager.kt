package com.iamfaizankhalid.mithaq.core.session

import com.iamfaizankhalid.mithaq.core.ConnectionOptions
import com.iamfaizankhalid.mithaq.core.contacts.Device
import com.iamfaizankhalid.mithaq.core.contacts.DeviceStore
import com.iamfaizankhalid.mithaq.core.contacts.Endpoint
import com.iamfaizankhalid.mithaq.core.contacts.InviteCode
import com.iamfaizankhalid.mithaq.core.device.DeviceKind
import com.iamfaizankhalid.mithaq.core.discovery.DiscoveredPeer
import com.iamfaizankhalid.mithaq.core.discovery.LanDiscovery
import com.iamfaizankhalid.mithaq.core.endpoint.EndpointRecord
import com.iamfaizankhalid.mithaq.core.identity.ContactId
import com.iamfaizankhalid.mithaq.core.identity.Identity
import com.iamfaizankhalid.mithaq.core.identity.IdentityHandshake
import com.iamfaizankhalid.mithaq.core.net.NetworkCandidates
import com.iamfaizankhalid.mithaq.core.net.PathHealth
import com.iamfaizankhalid.mithaq.core.net.TcpFallback
import com.iamfaizankhalid.mithaq.core.net.isGlobalIpv6Host
import com.iamfaizankhalid.mithaq.core.net.isPublicHost
import com.iamfaizankhalid.mithaq.core.noise.HandshakeRejection
import com.iamfaizankhalid.mithaq.core.noise.HandshakeRejected
import com.iamfaizankhalid.mithaq.core.noise.Noise
import com.iamfaizankhalid.mithaq.core.noise.ReplayGuard
import com.iamfaizankhalid.mithaq.core.protocol.EncryptedFrameCodec
import com.iamfaizankhalid.mithaq.core.security.ProofOfWork
import com.iamfaizankhalid.mithaq.core.security.RequestGuard
import com.iamfaizankhalid.mithaq.core.transport.BleChannel
import com.iamfaizankhalid.mithaq.core.transport.BlePeer
import com.iamfaizankhalid.mithaq.core.transport.BleTransport
import com.iamfaizankhalid.mithaq.core.transport.ConnectionPathInfo
import com.iamfaizankhalid.mithaq.core.transport.DuplexChannel
import com.iamfaizankhalid.mithaq.core.transport.IrohChannel
import com.iamfaizankhalid.mithaq.core.transport.IrohDialPolicy
import com.iamfaizankhalid.mithaq.core.transport.IrohTicket
import com.iamfaizankhalid.mithaq.core.transport.IrohTransport
import com.iamfaizankhalid.mithaq.core.transport.RelayPolicy
import com.iamfaizankhalid.mithaq.core.transport.TcpChannel
import com.iamfaizankhalid.mithaq.core.transport.TcpTransport
import com.iamfaizankhalid.mithaq.core.transport.WifiAwareTransport
import com.iamfaizankhalid.mithaq.core.transport.WifiP2pTransport
import com.iamfaizankhalid.mithaq.core.util.Base32
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ClosedReceiveChannelException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.coroutineContext
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.SocketTimeoutException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Semaphore
import java.util.concurrent.atomic.AtomicInteger
import org.json.JSONObject

object Reachability {
    const val UNKNOWN = 0
    const val UNREACHABLE = 1
    const val CONNECTING = 2
    const val REACHABLE = 3
}

/**
 * Waits up to [waitMs] for a maintenance wake-up. Returns false when the
 * channel was closed by [ConnectionManager.stop], which is the loop's shutdown
 * signal rather than an error to propagate out of the coroutine.
 */
internal suspend fun awaitMaintenanceSignal(signal: Channel<Unit>, waitMs: Long): Boolean =
    withTimeoutOrNull(waitMs) {
        try {
            signal.receive()
            true
        } catch (_: ClosedReceiveChannelException) {
            false
        }
    } != false

/**
 * Owns transport selection, connection establishment, one authenticated
 * session per device, and reachability. Discovery is invoked only when a
 * connection is actually needed.
 */
class ConnectionManager(
    private val identity: Identity,
    private val devices: DeviceStore,
    private val transport: TcpTransport,
    private val discovery: LanDiscovery,
    private val ble: BleTransport,
    private val wifiDirect: WifiP2pTransport,
    private val wifiAware: WifiAwareTransport,
    private val iroh: IrohTransport,
    private val localIrohTicket: () -> String?,
    /** On-demand signed DHT endpoint lookup; null keeps the saved ticket only. */
    private val resolveEndpointRecord: suspend (Device) -> EndpointRecord? = { null },
    private val pairingOpen: () -> Boolean = { false },
    /** MithaqDrop is on: a nearby unknown phone may ask to connect. */
    private val dropEnabled: () -> Boolean = { false },
    private val localCard: () -> String,
    private val discoverable: () -> Boolean,
    private val scope: CoroutineScope,
    private val localApps: () -> List<String>,
    private val localDisplayName: () -> String,
    /** Name shown in a MithaqDrop offer; debug builds add a clear marker. */
    private val localDropName: () -> String = localDisplayName,
    private val localDeviceKind: () -> String = { "" },
    private val host: PeerConnectionHost,
    private val hasActiveStreams: (String) -> Boolean = { false },
    private val options: () -> ConnectionOptions = { ConnectionOptions() },
    private val bluetoothEnabled: () -> Boolean = { true },
    private val localHotspotActive: () -> Boolean = { false },
    private val networkCandidates: () -> List<NetworkCandidates.Candidate> = { emptyList() },
    private val pathHealth: PathHealth = PathHealth(),
    /** Screen/interaction state: background work stays cheap while the phone sleeps. */
    private val isInteractive: () -> Boolean = { true },
    /** Universal shutdown switch: no dials, listeners or inbound admits while true. */
    private val isSuspended: () -> Boolean = { false },
    /** In-memory connection test counters; never persisted or polled. */
    private val metrics: TransportMetrics = TransportMetrics(),
) : PeerConnectionHost {

    private val sessions = ConcurrentHashMap<String, PeerConnection>()
    private val wifiDirectDials = java.util.concurrent.atomic.AtomicInteger()
    /**
     * Wi-Fi Direct asks both phones for permission, so a failed attempt must
     * not repeat on every automatic retry. An explicit Connect bypasses it.
     */
    private val p2pCooldownUntil = ConcurrentHashMap<String, Long>()
    /** One warm link per transport, kept ready for an instant path change. */
    private val standbys = ConcurrentHashMap<String, MutableMap<PeerTransport, PeerConnection>>()
    private val maintenanceJobs = ConcurrentHashMap<String, Job>()
    private val reconnectJobs = ConcurrentHashMap<String, Job>()
    private val requestRetryJobs = ConcurrentHashMap<String, Job>()
    private val reachabilityJobs = ConcurrentHashMap<String, Job>()
    private val reachabilityBackoff = ReachabilityBackoff()
    private val reachabilityLock = Any()
    private val maintenanceSignals = ConcurrentHashMap<String, Channel<Unit>>()
    private val directPath = DirectPathPolicy()
    private val standbyReviewJobs = ConcurrentHashMap<String, Job>()
    @Volatile
    private var stopped = true
    private val maintenanceLock = Any()
    private val connecting = ConcurrentHashMap<String, Deferred<PeerConnection>>()
    private val reachability = ConcurrentHashMap<String, Int>()
    private val upgrades: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private val sessionsLock = Any()
    private val replayGuard = ReplayGuard()
    private val requestGuard = RequestGuard()
    private val inboundPermits = Semaphore(MAX_INBOUND_HANDSHAKES)
    private val inboundPerHost = ConcurrentHashMap<String, AtomicInteger>()
    private val pendingIroh = ConcurrentHashMap<String, String>()
    /**
     * Contacts that received a MithaqDrop offer. Kept until the request is
     * answered so every retry still tells the peer the request came from a
     * phone held close; no code or token is exchanged.
     */
    private val dropOffers = ConcurrentHashMap.newKeySet<String>()
    /**
     * Contacts the user declined a moment ago. Their request link is about to
     * close, so a retry of the same attempt must not turn into a fresh
     * pending request and overwrite the "rejected" state. A newer attempt
     * (the user tapped "Request again") is accepted.
     */
    private val recentDeclines = ConcurrentHashMap<String, Decline>()

    private data class Decline(val attempt: Long, val atEpochMs: Long)

    fun start() {
        if (isSuspended()) {
            stopped = true
            return
        }
        stopped = false
        transport.start { channel -> handleInbound(channel) }
        discovery.start()
        if (options().bluetooth) {
            ble.start { channel -> handleInboundBle(channel) }
        } else {
            ble.stop()
        }
        // Wi-Fi Direct is started on demand. Publishing at launch makes some
        // phones show a system "turn off Wi-Fi Direct / Sharing" prompt, even
        // when a shared network or Bluetooth already works.
        // Wi-Fi Aware and Wi-Fi Direct compete for the same radio on Samsung
        // phones: starting P2P dismisses Wi-Fi Aware, and the Aware restart
        // then tears the group down mid-negotiation. When both are enabled,
        // P2P is the nearby upgrade that carries data, so Aware stays off.
        if (options().wifi && options().wifiAware &&
            !(options().wifiDirect && wifiDirect.supported())
        ) {
            wifiAware.start()
        }
        if (options().iroh) iroh.start { channel -> handleInbound(channel) }
        // A queued request outlives the process: keep trying after a restart.
        devices.all()
            .filter { it.requestQueued && !it.approved && !it.blocked && !it.keyMismatch }
            .forEach { requestAgain(it.contactId) }
    }

    /** Starts or stops the iroh endpoint when its transport switch changes. */
    fun setIrohEnabled(enabled: Boolean) {
        if (isSuspended()) return
        if (enabled) {
            if (!stopped) iroh.start { channel -> handleInbound(channel) }
        } else {
            iroh.stop()
        }
    }

    fun restartBluetooth() {
        if (isSuspended()) return
        if (!options().bluetooth) {
            ble.stop()
            return
        }
        if (!ble.isRunning()) {
            // Do not tear down and rebuild the radio loop on every foreground
            // tick while Bluetooth is off or a permission is missing. start()
            // is already idempotent; only call it when it can succeed.
            if (!ble.canStart()) return
            ble.start { channel -> handleInboundBle(channel) }
        }
    }

    /** Starts or stops Mithaq's Bluetooth listener when its switch changes. */
    fun setBluetoothEnabled(enabled: Boolean) {
        if (isSuspended()) return
        if (enabled) {
            restartBluetooth()
        } else {
            ble.stop()
        }
    }

    fun setDiscoverable(visible: Boolean) {
        if (isSuspended()) return
        // Only forward the change to Wi-Fi Direct when it is already running;
        // enabling it here would surface a system prompt just because the app
        // became visible.
        if (wifiDirect.isRunning()) wifiDirect.setDiscoverable(visible)
        wifiAware.setDiscoverable(visible)
    }

    /** Starts or stops Wi-Fi Aware when its own switch changes. */
    fun setWifiAwareEnabled(enabled: Boolean) {
        if (isSuspended()) return
        if (enabled && options().wifi &&
            !(options().wifiDirect && wifiDirect.supported())
        ) {
            if (!stopped && !wifiAware.isRunning()) wifiAware.start()
        } else {
            wifiAware.stop()
        }
    }

    fun stop(reason: String = "service stopped") {
        stopped = true
        reconnectJobs.values.forEach { it.cancel() }
        reconnectJobs.clear()
        requestRetryJobs.values.forEach { it.cancel() }
        requestRetryJobs.clear()
        synchronized(reachabilityLock) {
            reachabilityJobs.values.forEach { it.cancel() }
            reachabilityJobs.clear()
        }
        reachabilityBackoff.resetAll()
        val pendingConnects = synchronized(sessionsLock) {
            val pending = connecting.values.toList()
            connecting.clear()
            pending
        }
        pendingConnects.forEach { it.cancel() }
        discovery.stop()
        transport.stop()
        ble.stop()
        wifiDirect.stop()
        wifiAware.stop()
        iroh.stop()
        sessions.values.forEach { it.close(reason) }
        sessions.clear()
        standbys.values.forEach { map -> map.values.forEach { it.close(reason) } }
        standbys.clear()
        synchronized(maintenanceLock) {
            maintenanceJobs.values.forEach { it.cancel() }
            maintenanceJobs.clear()
        }
        maintenanceSignals.values.forEach { it.close() }
        maintenanceSignals.clear()
        standbyReviewJobs.values.forEach { it.cancel() }
        standbyReviewJobs.clear()
        directPath.clear()
        upgrades.clear()
        reachability.clear()
    }

    /** In-memory transport counters for the connection test. */
    fun transportMetrics(): TransportMetrics = metrics

    /** How the live channel currently attributes its bytes (Iroh can move to relay). */
    private fun transportFor(
        channel: DuplexChannel,
        declared: PeerTransport,
    ): () -> PeerTransport {
        val irohChannel = channel as? IrohChannel
        return if (irohChannel != null) {
            { if (irohChannel.relayed) PeerTransport.RELAY else PeerTransport.IROH }
        } else {
            { declared }
        }
    }

    private fun countingInput(
        channel: DuplexChannel,
        declared: PeerTransport,
    ): InputStream = CountingInputStream(channel.input, metrics, transportFor(channel, declared))

    private fun countingOutput(
        channel: DuplexChannel,
        declared: PeerTransport,
    ): java.io.OutputStream =
        CountingOutputStream(channel.output, metrics, transportFor(channel, declared))

    private suspend fun <T> trackedDial(
        transport: PeerTransport,
        block: suspend () -> T,
    ): T {
        metrics.noteAttempt(transport)
        return try {
            block().also { metrics.noteSuccess(transport) }
        } catch (error: Throwable) {
            metrics.noteFailure(transport)
            throw error
        }
    }

    fun activeEndpoint(contactId: String): Endpoint? =
        sessions[contactId]?.takeIf { it.isAlive() }?.endpoint

    fun activeTransport(contactId: String): PeerTransport? =
        sessions[contactId]?.takeIf { it.isAlive() }?.transport

    fun activePath(contactId: String): ConnectionPathInfo? =
        sessions[contactId]?.takeIf { it.isAlive() }?.connectionPath()

    fun currentReachability(contactId: String): Int =
        if (sessions[contactId]?.isAlive() == true) Reachability.REACHABLE
        else reachability[contactId] ?: Reachability.UNKNOWN

    fun setReachability(contactId: String, code: Int) {
        reachability[contactId] = code
        host.onReachability(contactId, code)
    }

    fun requestReachability(
        contactId: String,
        force: Boolean = false,
        announce: Boolean = false,
    ) {
        if (isSuspended()) return
        val device = devices.get(contactId) ?: return
        if (device.keyMismatch) return
        if (sessions[contactId]?.isAlive() == true) {
            setReachability(contactId, Reachability.REACHABLE)
            return
        }
        // Callers (apps, UI polls) are not trusted to pace themselves. One
        // attempt per device may run at a time, and a fresh one may not start
        // until the cooldown after the previous failure has elapsed.
        val job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                runCatching {
                    ensureConnection(
                        contactId,
                        allowUnapproved = true,
                        force = force,
                        announce = announce,
                    )
                }
                    .onFailure {
                        setReachability(contactId, Reachability.UNREACHABLE)
                        host.onLog("reachability: $contactId failed: ${it.message}")
                    }
                    .onSuccess { setReachability(contactId, Reachability.REACHABLE) }
            } finally {
                val self = coroutineContext[Job]
                synchronized(reachabilityLock) {
                    if (reachabilityJobs[contactId] === self) {
                        reachabilityJobs.remove(contactId)
                    }
                }
            }
        }
        var cooling = false
        var start = false
        synchronized(reachabilityLock) {
            val existingJob = reachabilityJobs[contactId]
            if (existingJob?.isActive == true) {
                if (!force) {
                    job.cancel()
                    return
                }
                // An explicit request supersedes a background probe that may
                // have started on the network or socket that just changed.
                existingJob.cancel()
                reachabilityJobs.remove(contactId)
            }
            if (force) {
                // An explicit request (user tap, new network) earns a fresh
                // attempt even if the backoff had grown.
                reachabilityBackoff.reset(contactId)
            }
            cooling = !force && reachabilityBackoff.inCooldown(contactId)
            if (cooling) {
                job.cancel()
            } else {
                reachabilityJobs[contactId] = job
                start = true
            }
        }
        if (cooling) {
            // The last attempt just failed. Hold that honest state for the
            // cooldown instead of flapping back to "Connecting…" on every
            // poll from an app.
            if (currentReachability(contactId) != Reachability.UNREACHABLE) {
                setReachability(contactId, Reachability.UNREACHABLE)
            }
            return
        }
        if (start) {
            // A background probe (an app asking for availability, a rebind)
            // must not push the device list back into "Connecting…". Only an
            // attempt the user asked for is announced in the UI.
            if (announce) setReachability(contactId, Reachability.CONNECTING)
            job.start()
        }
    }

    /** Whether background dials for [contactId] are still in their backoff window. */
    fun inReachabilityCooldown(contactId: String): Boolean =
        reachabilityBackoff.inCooldown(contactId)

    /** Remaining reachability backoff for [contactId], or zero outside a cooldown. */
    fun reachabilityCooldownRemainingMs(contactId: String): Long =
        reachabilityBackoff.cooldownRemainingMs(contactId)

    private fun noteReachabilityFailure(contactId: String) {
        val count = reachabilityBackoff.noteFailure(contactId)
        host.onLog(
            "reachability: $contactId failure #$count, next try in " +
                "${reachabilityBackoff.cooldownMs(contactId)}ms",
        )
    }

    private fun noteReachabilitySuccess(contactId: String) {
        reachabilityBackoff.noteSuccess(contactId)
    }

    /**
     * Marks the next request to this device as a MithaqDrop offer. The peer
     * only needs to know that it came from a phone held close, not a code.
     */
    fun setDropOffer(contactId: String, drop: Boolean = true) {
        if (drop) dropOffers.add(contactId) else dropOffers.remove(contactId)
    }

    /**
     * Keeps sending a queued connection request over every available path
     * until it reaches the peer. The user may tap "Request again" while the
     * other device is offline, so this cannot be a single dial.
     */
    fun requestAgain(contactId: String, drop: Boolean = false) {
        if (isSuspended()) return
        if (drop) setDropOffer(contactId)
        val device = devices.get(contactId) ?: return
        if (device.approved || device.blocked || device.keyMismatch) return
        devices.queueRequest(contactId)
        if (requestRetryJobs[contactId]?.isActive == true) return
        val job = scope.launch(Dispatchers.IO) {
            var waitMs = 2_000L
            try {
                while (!stopped) {
                    val current = devices.get(contactId) ?: return@launch
                    if (current.approved || current.blocked || current.keyMismatch ||
                        !current.requestQueued
                    ) {
                        if (current.approved || current.blocked || current.keyMismatch) {
                            dropOffers.remove(contactId)
                        }
                        return@launch
                    }
                    val live = sessions[contactId]?.takeIf { it.isAlive() }
                    if (live != null) {
                        // A live link may already exist from an earlier
                        // attempt (or from delivering a decline). A queued
                        // request is not delivered just by keeping it alive,
                        // so send it over that link instead of dialling again.
                        val drop = contactId in dropOffers
                        val sent = runCatching {
                            live.sendContactRequest(
                                if (drop) localDropName() else localDisplayName(),
                                null,
                                localDeviceKind(),
                                attempt = current.requestAttempt,
                                drop = drop,
                            )
                        }.isSuccess
                        if (!sent) runCatching { live.close("request send failed") }
                    } else {
                        setReachability(contactId, Reachability.CONNECTING)
                        val connected = runCatching {
                            ensureConnection(contactId, allowUnapproved = true, force = true)
                        }.isSuccess
                        if (connected) {
                            setReachability(contactId, Reachability.REACHABLE)
                        } else {
                            setReachability(contactId, Reachability.UNREACHABLE)
                        }
                    }
                    delay(waitMs)
                    waitMs = (waitMs * 2).coerceAtMost(30_000L)
                }
            } finally {
                requestRetryJobs.remove(contactId)
            }
        }
        requestRetryJobs[contactId] = job
    }

    fun broadcastAvailability() {
        if (isSuspended()) return
        val apps = localApps()
        sessions.values
            .filter { devices.get(it.contactId)?.approved == true }
            .forEach { it.sendAvailability(apps) }
    }

    suspend fun ensureConnection(
        contactId: String,
        allowUnapproved: Boolean = false,
        ignoreBlocked: Boolean = false,
        force: Boolean = false,
        announce: Boolean = false,
    ): PeerConnection {
        if (isSuspended()) throw IOException("connections are suspended")
        val device = devices.get(contactId)
            ?: throw IOException("unknown device")
        if (device.blocked && !ignoreBlocked) throw IOException("device is blocked")
        if (device.keyMismatch) throw IOException("device is no longer added")
        if (!device.approved && !allowUnapproved) {
            throw IOException("device has not approved the connection")
        }
        sessions[contactId]?.takeIf { it.isAlive() }?.let { return it }
        val alreadyTrying = synchronized(sessionsLock) { connecting[contactId] }
        if (alreadyTrying == null && !force && inReachabilityCooldown(contactId)) {
            // Fail fast instead of starting another dial. Apps may retry as
            // often as they like; Mithaq owns the pace.
            host.onLog("reachability: $contactId cooling, refusing dial")
            throw IOException("device is not reachable right now")
        }
        val deferred = synchronized(sessionsLock) {
            connecting[contactId] ?: scope.async {
                var retriedRejection = false
                while (true) {
                    if (isSuspended()) throw IOException("connections are suspended")
                    val current = devices.get(contactId)
                        ?: throw IOException("unknown device")
                    if (current.blocked && !ignoreBlocked) throw IOException("device is blocked")
                    if (current.keyMismatch) throw IOException("device is no longer added")
                    if (!current.approved && !allowUnapproved) {
                        throw IOException("device has not approved the connection")
                    }
                    try {
                        // A dial has many independent paths (LAN, Bluetooth,
                        // iroh, Wi-Fi Direct) and each may wait for its own
                        // timeout. Cap the whole attempt so a silent background
                        // probe can never leave the device pinned in a
                        // transient state.
                        return@async withTimeout(CONNECT_ATTEMPT_TIMEOUT_MS) {
                            connect(current, announce = announce)
                        }
                    } catch (timeout: kotlinx.coroutines.TimeoutCancellationException) {
                        host.onLog("connect: ${current.displayName} attempt timed out")
                        if (sessions[contactId]?.isAlive() != true) {
                            noteReachabilityFailure(contactId)
                            setReachability(contactId, Reachability.UNREACHABLE)
                        }
                        throw IOException("connect attempt timed out", timeout)
                    } catch (cancelled: kotlinx.coroutines.CancellationException) {
                        host.onLog("connect: ${current.displayName} cancelled")
                        if (sessions[contactId]?.isAlive() != true) {
                            setReachability(contactId, Reachability.UNREACHABLE)
                        }
                        throw cancelled
                    } catch (rejected: HandshakeRejected) {
                        when (handleHandshakeRejection(current, rejected)) {
                            RejectionHandling.RETRY -> {
                                if (!retriedRejection) {
                                    retriedRejection = true
                                    continue
                                }
                            }
                            RejectionHandling.IGNORED -> {
                                sessions[contactId]?.takeIf { it.isAlive() }?.let {
                                    return@async it
                                }
                            }
                            RejectionHandling.HANDLED -> Unit
                        }
                        if (sessions[contactId]?.isAlive() != true) {
                            setReachability(contactId, Reachability.UNREACHABLE)
                        }
                        throw IOException("connect rejected: ${rejected.reason}", rejected)
                    } catch (error: Exception) {
                        // connect() sets the state itself on a normal failure;
                        // this is the safety net for anything that escapes it.
                        if (sessions[contactId]?.isAlive() != true) {
                            setReachability(contactId, Reachability.UNREACHABLE)
                        }
                        throw error
                    }
                }
                @Suppress("UNREACHABLE_CODE")
                throw IOException("connect loop ended")
            }.also { created ->
                connecting[contactId] = created
                // Keep the slot until the dial itself finishes, not until the
                // caller stops waiting. A timed-out app request must not open
                // the door to a second dial on top of a live one.
                created.invokeOnCompletion {
                    synchronized(sessionsLock) {
                        if (connecting[contactId] === created) connecting.remove(contactId)
                    }
                }
            }
        }
        return deferred.await()
    }

    private enum class RejectionHandling { HANDLED, RETRY, IGNORED }

    /**
     * Applies a peer's explicit handshake rejection. Only KEY_MISMATCH and
     * NOT_A_CONTACT retire a device as "Not added"; RETIRED_KEY means we
     * dialled with an old local identity the peer already replaced, so switch
     * to the current key and retry instead of blaming the peer. Timeouts and
     * network errors never reach here.
     */
    private fun handleHandshakeRejection(
        device: Device,
        rejected: HandshakeRejected,
    ): RejectionHandling {
        val contactId = device.contactId
        val current = devices.get(contactId) ?: return RejectionHandling.IGNORED
        val usingCurrentLocalKey = localIdentityFor(current).contactId == identity.contactId
        host.onLog(
            "connect: ${current.displayName} rejected handshake (${rejected.rejection.label})",
        )
        when (rejected.rejection) {
            HandshakeRejection.RETIRED_KEY -> {
                if (!usingCurrentLocalKey || current.awaitingMyRotation) {
                    devices.markMyRotationDelivered(contactId, identity.contactId)
                    host.onLog(
                        "identity: ${current.displayName} already replaced our old key; " +
                            "retrying with the current key",
                    )
                    return RejectionHandling.RETRY
                }
                return RejectionHandling.IGNORED
            }
            HandshakeRejection.KEY_MISMATCH,
            HandshakeRejection.NOT_A_CONTACT,
            -> {
                // A concurrent path or an earlier attempt may have adopted our
                // current key; never retire the peer based on an old-key dial.
                if (!usingCurrentLocalKey) {
                    devices.markMyRotationDelivered(contactId, identity.contactId)
                    host.onLog(
                        "identity: ${current.displayName} rejected our old key; " +
                            "retrying with the current key",
                    )
                    return RejectionHandling.RETRY
                }
                if (sessions[contactId]?.isAlive() == true) return RejectionHandling.IGNORED
                if (!current.publicKey.contentEquals(device.publicKey)) {
                    return RejectionHandling.IGNORED
                }
                host.onContactNotAContact(contactId, rejected.rejection.label)
                return RejectionHandling.HANDLED
            }
            else -> return RejectionHandling.IGNORED
        }
    }

    /**
     * Stops every background attempt for a device that was just refused so a
     * "Not added" record stays quiet until the user removes or re-pairs it.
     */
    fun cancelContactRetries(contactId: String) {
        requestRetryJobs.remove(contactId)?.cancel()
        reconnectJobs.remove(contactId)?.cancel()
        synchronized(maintenanceLock) { maintenanceJobs.remove(contactId)?.cancel() }
        synchronized(reachabilityLock) { reachabilityJobs.remove(contactId)?.cancel() }
        p2pCooldownUntil.remove(contactId)
        if (sessions[contactId]?.isAlive() != true) {
            setReachability(contactId, Reachability.UNREACHABLE)
        }
    }

    fun find(contactId: String): PeerConnection? =
        sessions[contactId]?.takeIf { it.isAlive() }

    fun allSessions(): List<PeerConnection> = sessions.values.filter { it.isAlive() }

    /** Every live link for every device, active and warm backup. */
    /** The link carrying app data for each device right now. */
    fun activeLinks(): List<PeerConnection> = sessions.values.filter { it.isAlive() }

    fun allLinks(): List<PeerConnection> {
        val result = mutableListOf<PeerConnection>()
        sessions.values.filterTo(result) { it.isAlive() }
        standbys.values.forEach { map ->
            map.values.filterTo(result) { it.isAlive() && result.none { r -> r === it } }
        }
        return result
    }

    /** Active link first, then every warm backup, without duplicates. */
    fun pathsFor(contactId: String): List<Pair<PeerConnection, Boolean>> {
        val result = mutableListOf<Pair<PeerConnection, Boolean>>()
        sessions[contactId]?.takeIf { it.isAlive() }?.let { result += it to true }
        standbys[contactId]?.values?.sortedBy { it.transport.rank }?.forEach { standby ->
            if (standby.isAlive() && result.none { it.first === standby }) {
                result += standby to false
            }
        }
        return result
    }

    /** Closes the active link and every warm backup for a device. */
    fun disconnect(contactId: String, reason: String) {
        val targets = mutableListOf<PeerConnection>()
        synchronized(sessionsLock) {
            sessions.remove(contactId)?.let { targets += it }
            standbys.remove(contactId)?.values?.let { targets += it }
        }
        targets.forEach { it.close(reason) }
    }

    /** Closes every live and warm session, used before a full-state restore. */
    fun disconnectAll(reason: String) {
        val targets = mutableListOf<PeerConnection>()
        synchronized(sessionsLock) {
            targets += sessions.values
            sessions.clear()
            standbys.values.forEach { map -> targets += map.values }
            standbys.clear()
        }
        targets.forEach { it.close(reason) }
    }

    /** Re-announces our current internet ticket to every live session. */
    fun broadcastEndpointInfo() {
        if (isSuspended()) return
        val ticket = localIrohTicket() ?: return
        allSessions().forEach { runCatching { it.sendEndpointInfo(ticket) } }
        standbys.values.forEach { map ->
            map.values.forEach { runCatching { it.sendEndpointInfo(ticket) } }
        }
    }

    private suspend fun connect(device: Device, announce: Boolean = false): PeerConnection {
        if (isSuspended()) throw IOException("connections are suspended")
        host.onLog("connect: begin ${device.displayName}")
        if (announce) setReachability(device.contactId, Reachability.CONNECTING)
        val known = LinkedHashMap<String, Endpoint>()
        device.lastEndpoint?.takeIf(::endpointAllowed)?.let { known[it.label()] = it }
        discovery.returnEndpoints(device.contactId)
            .filter(::endpointAllowed)
            .forEach { known[it.label()] = it }
        // The probe stops at the first answer, which may be the fragile IPv6
        // link-local address while the peer is also reachable on IPv4. Keep
        // every address heard during this or an earlier round.
        discovery.known()
            .filter { it.contactId == device.contactId && endpointAllowed(it.endpoint) }
            .forEach { known[it.endpoint.label()] = it.endpoint }

        // Everything runs at once: a slow probe or a stale local address must
        // not delay the internet path, and whichever transport answers first
        // wins. Local paths get a short head start in the result so a nearby
        // peer stays on Wi-Fi instead of falling back to iroh.
        val lan = scope.async {
            val endpoints = LinkedHashMap(known)
            runCatching { discovery.probe(3_000, device.contactId) }
                .getOrDefault(emptyList())
                .filter { endpointAllowed(it.endpoint) }
                .forEach { endpoints[it.endpoint.label()] = it.endpoint }
            discovery.known()
                .filter { it.contactId == device.contactId && endpointAllowed(it.endpoint) }
                .forEach { endpoints[it.endpoint.label()] = it.endpoint }
            val candidates = endpoints.values.sortedWith(endpointOrder())
            for (endpoint in candidates) {
                val overBluetooth = isBluetooth(endpoint.host)
                if (overBluetooth && !options().bluetooth) continue
                if (!overBluetooth && !options().wifi) continue
                if (overBluetooth) {
                    try {
                        return@async dialBluetooth(device, endpoint)
                    } catch (error: HandshakeRejected) {
                        throw error
                    } catch (error: Exception) {
                        host.onLog(
                            "connect: ${device.displayName} at ${endpoint.label()} failed: " +
                                error.message,
                        )
                    }
                    continue
                }
                // A public address may answer only on Wi-Fi or only on mobile
                // data. Try the default route first, then each physical
                // network, so a dual-connected phone is not stuck on one.
                val factories = if (isPublicHost(endpoint.host)) {
                    networkCandidates().map { it.factory }
                } else {
                    emptyList()
                }
                var lastError: Exception? = null
                for (factory in listOf<javax.net.SocketFactory?>(null) + factories) {
                    try {
                        return@async dialAndHandshake(
                            device,
                            endpoint,
                            socketFactory = factory,
                        )
                    } catch (error: HandshakeRejected) {
                        throw error
                    } catch (error: Exception) {
                        lastError = error
                        host.onLog(
                            "connect: ${device.displayName} at ${endpoint.label()} failed: " +
                                error.message,
                        )
                    }
                }
                if (lastError != null) pathHealth.recordFailure(endpoint.host)
            }
            null
        }
        val localAttempts = mutableListOf<Deferred<PeerConnection?>>(lan)
        if (options().bluetooth) {
            localAttempts += scope.async {
                try {
                    dialBluetoothFallback(device)
                } catch (rejected: HandshakeRejected) {
                    throw rejected
                } catch (_: Exception) {
                    null
                }
            }
        }
        // On-demand signed endpoint lookup. It waits a moment so a local or
        // cached path can win first, and it only runs while this connection
        // request is alive. A cancelled or failed lookup falls back to the
        // saved ticket. No lookup exists outside an explicit connection try.
        val endpointRefresh: Deferred<EndpointRecord?>? = if (
            options().iroh && options().endpointRefresh &&
            device.approved && !device.blocked && !device.unpaired &&
            device.signingKey != null
        ) {
            scope.async {
                delay(ENDPOINT_REFRESH_DELAY_MS)
                try {
                    resolveEndpointRecord(device)
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    host.onLog(
                        "endpoint refresh: lookup for ${device.displayName} failed: " +
                            (error.message ?: error.javaClass.simpleName),
                    )
                    null
                }
            }
        } else {
            null
        }
        val internetAttempts = if (options().iroh) {
            buildList {
                add(
                    scope.async {
                        val ticket = device.irohTicket ?: return@async null
                        dialIrohTicket(device, ticket)
                    },
                )
                if (endpointRefresh != null) {
                    add(
                        scope.async {
                            val record = endpointRefresh.await() ?: return@async null
                            if (record.toTicket() == device.irohTicket) return@async null
                            dialIrohFromRecord(device, record)
                        },
                    )
                }
            }
        } else {
            emptyList()
        }
        val tcpFallbackAttempts = if (options().tcpFallback) {
            listOf(
                scope.async {
                    // A fallback, not a race: give Iroh the first few seconds.
                    delay(TCP_FALLBACK_DELAY_MS)
                    dialTcpFallbackWithRefresh(device, device.irohTicket, endpointRefresh)
                },
            )
        } else {
            emptyList()
        }
        val all = localAttempts + internetAttempts + tcpFallbackAttempts
        try {
            var winner = awaitFirst(all)
            host.onLog("connect: ${device.displayName} branches done, winner=${winner?.transport?.label}")
            if (winner != null && winner.transport.internet) {
                val nearby = withTimeoutOrNull(LOCAL_PREFERENCE_MS) {
                    awaitFirst(localAttempts)
                }
                if (nearby != null) winner = nearby
            }
            if (winner == null && options().wifi && options().wifiAware) {
                // Wi-Fi Aware is silent: no system invitation, no shared AP.
                // It is tried before Wi-Fi Direct for that reason.
                winner = try {
                    dialWifiAware(device)
                } catch (rejected: HandshakeRejected) {
                    throw rejected
                } catch (_: Exception) {
                    null
                }
            }
            if (winner == null && options().wifi && options().wifiDirect &&
                (announce || System.currentTimeMillis() >=
                    (p2pCooldownUntil[device.contactId] ?: 0L))
            ) {
                // Wi-Fi Direct makes Android show a system invitation on the
                // peer, so only try it when no shared network, Bluetooth or
                // internet path already worked. A recent failure waits out a
                // cooldown so automatic retries do not keep prompting.
                winner = try {
                    dialWifiDirect(device)
                } catch (rejected: HandshakeRejected) {
                    throw rejected
                } catch (_: Exception) {
                    null
                }
                if (winner != null) {
                    p2pCooldownUntil.remove(device.contactId)
                } else {
                    p2pCooldownUntil[device.contactId] =
                        System.currentTimeMillis() + P2P_RETRY_COOLDOWN_MS
                }
            }
            if (winner != null) {
                // Start Wi-Fi Direct only on demand, but once the user has
                // approved the interface keep it alive. Stopping it after
                // Bluetooth wins makes the next upgrade ask for approval all
                // over again.
                noteReachabilitySuccess(device.contactId)
                setReachability(device.contactId, Reachability.REACHABLE)
                return winner
            }
        } finally {
            endpointRefresh?.cancel()
            all.forEach { it.cancel() }
        }
        noteReachabilityFailure(device.contactId)
        setReachability(device.contactId, Reachability.UNREACHABLE)
        throw IOException("no reachable endpoint for ${device.contactId}")
    }

    private suspend fun awaitFirst(attempts: List<Deferred<PeerConnection?>>): PeerConnection? {
        // A failed branch (for example iroh with no relay) must not abort the
        // others or escape as an exception: turn each result into a value so
        // the first real connection still wins and a total failure falls
        // through to the honest "unreachable" state below.
        val safe = attempts.map { attempt ->
            scope.async {
                try {
                    attempt.await()
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    // A dial timeout is also a CancellationException. Only a
                    // real cancellation of this job should stop the others.
                    if (!kotlinx.coroutines.currentCoroutineContext().isActive) {
                        throw cancelled
                    }
                    null
                } catch (rejected: HandshakeRejected) {
                    throw rejected
                } catch (error: Exception) {
                    null
                }
            }
        }
        try {
            while (true) {
                val active = safe.filter { it.isActive }
                if (active.isEmpty()) return null
                val value = select<PeerConnection?> {
                    active.forEach { attempt -> attempt.onAwait { it } }
                }
                if (value != null) return value
            }
        } finally {
            safe.forEach { it.cancel() }
        }
    }

    /**
     * Waits for the peer to advertise over Bluetooth. A previously cached
     * sighting may be stale, so actively scan for a fresh one.
     */
    private suspend fun dialBluetoothFallback(device: Device): PeerConnection {
        // Bluetooth may have been switched off while this attempt was being
        // prepared. Never restart the radio work the user just disabled.
        if (!options().bluetooth) throw IOException("Bluetooth is disabled")
        if (!ble.isRunning()) {
            if (!ble.canStart()) throw IOException("Bluetooth is not available")
            if (!ble.start { channel -> handleInboundBle(channel) }) {
                throw IOException("Bluetooth is not available")
            }
        }
        // A sighting may be stale or absent; scan fast for this attempt instead
        // of waiting for the next idle burst.
        ble.requestScanBoost(20_000)
        val tag = BleTransport.tagFor(device.publicKey)
        val bluetoothDeadline = System.currentTimeMillis() + BLE_DISCOVERY_WAIT_MS
        val tried = HashSet<String>()
        var lastError: Exception? = null
        while (System.currentTimeMillis() < bluetoothDeadline) {
            // The user may turn Bluetooth off during the wait. Stop scanning
            // and advertising immediately instead of waiting for the deadline.
            if (!options().bluetooth) throw IOException("Bluetooth is disabled")
            ble.startScanning()
            val peer = ble.freshest(tag, maxAgeMs = BLE_FRESHNESS_MS)
            if (peer != null && tried.add(peer.mac)) {
                try {
                    return dialBluetooth(device, Endpoint(peer.mac, peer.psm))
                } catch (rejected: HandshakeRejected) {
                    throw rejected
                } catch (error: Exception) {
                    lastError = error
                    host.onLog("connect: ${device.displayName} over Bluetooth failed: ${error.message}")
                }
            }
            delay(500)
        }
        throw IOException("${device.displayName} is not on Bluetooth", lastError)
    }

    private suspend fun dialAndHandshake(
        device: com.iamfaizankhalid.mithaq.core.contacts.Device,
        endpoint: Endpoint,
        transportKind: PeerTransport = PeerTransport.WI_FI,
        socketFactory: javax.net.SocketFactory? = null,
        countAttempt: Boolean = true,
    ): PeerConnection {
        // The LAN discovery socket also runs on the Wi-Fi Direct interface.
        // An address on that interface is a P2P path even though it arrived
        // through the same broadcast probe as a shared Wi-Fi address.
        val kind = if (
            transportKind == PeerTransport.WI_FI &&
            WifiP2pTransport.isP2pRemote(endpoint.host)
        ) {
            PeerTransport.WIFI_DIRECT
        } else {
            transportKind
        }
        val dial: suspend () -> PeerConnection = {
            val channel = transport.dial(endpoint, timeoutMs = 3_000, socketFactory = socketFactory)
            val session = handshake(device, channel, endpoint, kind)
            pathHealth.recordSuccess(endpoint.host)
            session
        }
        return if (countAttempt) trackedDial(kind, dial) else dial()
    }

    private suspend fun awaitEndpointRefresh(
        refresh: Deferred<EndpointRecord?>?,
        timeoutMs: Long,
    ): EndpointRecord? {
        if (refresh == null) return null
        return try {
            withTimeoutOrNull(timeoutMs) { refresh.await() }
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            if (!kotlinx.coroutines.currentCoroutineContext().isActive) throw cancelled
            null
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Dials a saved ticket. A network that just came up often drops the first
     * dial, so the primary path is retried after one backoff. Extra relays in
     * the ticket (for example from a signed record whose relay list arrived
     * before its home relay) are tried between the two primary attempts.
     */
    private suspend fun dialIrohTicket(
        device: Device,
        ticket: String,
    ): PeerConnection {
        val relays = if (IrohDialPolicy.usesRelays(options())) {
            RelayPolicy.filterSelected(
                IrohTicket.relays(ticket),
                iroh.selectedRelayUrls(),
            )
        } else {
            emptyList()
        }
        val deadline = System.currentTimeMillis() + IROH_TICKET_BUDGET_MS
        fun remaining(): Long = (deadline - System.currentTimeMillis()).coerceAtLeast(1_000L)
        var last: Exception? = null
        suspend fun attempt(relayOverride: String? = null, timeoutMs: Long): PeerConnection? {
            return try {
                dialIroh(
                    device,
                    ticket,
                    relayOverride = relayOverride,
                    timeoutMs = minOf(timeoutMs, remaining()),
                )
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                if (!kotlinx.coroutines.currentCoroutineContext().isActive) throw cancelled
                last = cancelled
                null
            } catch (rejected: HandshakeRejected) {
                throw rejected
            } catch (error: Exception) {
                last = error
                null
            }
        }
        attempt(timeoutMs = IROH_DIAL_TIMEOUT_MS)?.let { return it }
        for (relay in relays.drop(1)) {
            if (System.currentTimeMillis() >= deadline - MIN_FALLBACK_RELAY_MS) break
            attempt(
                relayOverride = relay,
                timeoutMs = IROH_FALLBACK_RELAY_TIMEOUT_MS,
            )?.let { return it }
        }
        if (System.currentTimeMillis() < deadline - MIN_FALLBACK_RELAY_MS) {
            delay(minOf(IROH_DIAL_BACKOFF_MS, remaining()))
            attempt(timeoutMs = IROH_DIAL_TIMEOUT_MS)?.let { return it }
        }
        throw last ?: IOException("iroh dial failed")
    }

    /**
     * Dials the fresh candidates from a verified signed record: its primary
     * relay first, then the other selected relays the publisher currently
     * homes on. Falling back to saved ticket/relay remains the caller's job.
     */
    private suspend fun dialIrohFromRecord(
        device: Device,
        record: EndpointRecord,
    ): PeerConnection {
        val ticket = record.toTicket()
        val relays = if (IrohDialPolicy.usesRelays(options())) {
            RelayPolicy.filterSelected(
                IrohTicket.relays(ticket),
                iroh.selectedRelayUrls(),
            )
        } else {
            emptyList()
        }
        val primary = relays.firstOrNull()
        val deadline = System.currentTimeMillis() + FRESH_RECORD_BUDGET_MS
        fun remaining(): Long = (deadline - System.currentTimeMillis()).coerceAtLeast(1_000L)
        var last: Exception? = null
        try {
            return dialIroh(
                device,
                ticket,
                timeoutMs = minOf(IROH_DIAL_TIMEOUT_MS, remaining()),
            )
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            if (!kotlinx.coroutines.currentCoroutineContext().isActive) throw cancelled
            last = cancelled
        } catch (rejected: HandshakeRejected) {
            throw rejected
        } catch (error: Exception) {
            last = error
            host.onLog(
                "iroh: ${device.displayName} fresh record path failed: " +
                    (error.message ?: error.javaClass.simpleName),
            )
        }
        for (relay in relays) {
            if (primary != null && RelayPolicy.key(relay) == RelayPolicy.key(primary)) continue
            if (System.currentTimeMillis() >= deadline - MIN_FALLBACK_RELAY_MS) break
            try {
                return dialIroh(
                    device,
                    ticket,
                    relayOverride = relay,
                    timeoutMs = minOf(IROH_FALLBACK_RELAY_TIMEOUT_MS, remaining()),
                )
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                if (!kotlinx.coroutines.currentCoroutineContext().isActive) throw cancelled
                last = cancelled
            } catch (rejected: HandshakeRejected) {
                throw rejected
            } catch (error: Exception) {
                last = error
                host.onLog(
                    "iroh: ${device.displayName} fallback relay $relay failed: " +
                        (error.message ?: error.javaClass.simpleName),
                )
            }
        }
        throw last ?: IOException("fresh endpoint record had no usable path")
    }

    /**
     * Tries the saved ticket's TCP addresses first. If that fails and an
     * on-demand signed lookup is still running, waits for it and gives the
     * refreshed public TCP addresses one more chance.
     */
    private suspend fun dialTcpFallbackWithRefresh(
        device: Device,
        savedTicket: String?,
        refresh: Deferred<EndpointRecord?>?,
    ): PeerConnection {
        var savedError: Exception? = null
        if (savedTicket != null) {
            try {
                return dialTcpFallback(device, savedTicket)
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                if (!kotlinx.coroutines.currentCoroutineContext().isActive) throw cancelled
                savedError = cancelled
            } catch (rejected: HandshakeRejected) {
                throw rejected
            } catch (error: Exception) {
                savedError = error
            }
        }
        if (refresh == null) {
            throw savedError ?: IOException("no public TCP address")
        }
        val record = awaitEndpointRefresh(refresh, TCP_REFRESH_WAIT_MS)
        if (record == null) {
            logEndpointRefreshTimeout(device, savedError)
            throw savedError ?: IOException("no public TCP address")
        }
        val fresh = record.toTicket()
        if (fresh == savedTicket) {
            throw savedError ?: IOException("no public TCP address")
        }
        return dialTcpFallback(device, fresh)
    }

    private fun logEndpointRefreshTimeout(device: Device, savedError: Exception?) {
        host.onLog(
            "endpoint refresh: no fresh TCP ticket for ${device.displayName} " +
                "before fallback (${savedError?.message ?: "no saved TCP address"})",
        )
    }

    /** Dials a saved internet address ticket and authenticates as usual. */
    private suspend fun dialIroh(
        device: Device,
        ticket: String,
        relayOnly: Boolean = false,
        relayOverride: String? = null,
        timeoutMs: Long = IROH_DIAL_TIMEOUT_MS,
        requireDirect: Boolean = false,
    ): PeerConnection {
        if (relayOnly && !options().relay) throw IOException("relayed path disabled")
        val current = options()
        val allowRelaySignaling = IrohDialPolicy.usesRelays(current)
        val allowedOverride = if (allowRelaySignaling) {
            relayOverride?.takeIf { iroh.isRelaySelected(it) }
        } else {
            null
        }
        if (allowRelaySignaling && relayOverride != null && allowedOverride == null) {
            host.onLog("iroh: ${device.displayName} refused unselected relay $relayOverride")
            throw IOException("relay is not selected: $relayOverride")
        }
        var kind = if (relayOnly || allowedOverride != null) PeerTransport.RELAY else PeerTransport.IROH
        metrics.noteAttempt(kind)
        try {
            val channel = try {
                iroh.dial(
                    ticket,
                    timeoutMs = timeoutMs,
                    relayOnly = relayOnly,
                    relayOverride = allowedOverride,
                    directOnly = IrohDialPolicy.directOnly(current) && !relayOnly,
                    requireDirect = (IrohDialPolicy.requireDirect(current) || requireDirect) &&
                        !relayOnly,
                )
            } catch (timeout: kotlinx.coroutines.TimeoutCancellationException) {
                // withTimeout reports a timeout as cancellation; this is a normal
                // failed path, not a reason to cancel the whole connect attempt.
                host.onLog("iroh: ${device.displayName} dial failed: ${timeout.message}")
                throw IOException(timeout.message ?: "iroh dial timed out", timeout)
            } catch (error: Exception) {
                host.onLog("iroh: ${device.displayName} dial failed: ${error.message}")
                throw error
            }
            if (channel.relayed && !options().relay) {
                runCatching { channel.close() }
                throw IOException("relayed path disabled")
            }
            val actual = if (channel.relayed) PeerTransport.RELAY else PeerTransport.IROH
            if (actual != kind) {
                metrics.reclassifyAttempt(kind, actual)
                kind = actual
            }
            host.onLog("iroh: ${device.displayName} connected (${kind.label.lowercase()})")
            val session = handshake(device, channel, channel.remoteEndpoint, kind)
            metrics.noteSuccess(kind)
            return session
        } catch (error: Throwable) {
            metrics.noteFailure(kind)
            throw error
        }
    }

    /**
     * Tries the peer's published public address over plain TCP. This is the
     * path a carrier that blocks UDP/QUIC leaves open, and it needs no relay.
     * Every physical network is tried because the default route is not always
     * the one that can reach the address.
     */
    private suspend fun dialTcpFallback(
        device: Device,
        ticket: String? = device.irohTicket,
    ): PeerConnection {
        val endpoints = TcpFallback.endpoints(ticket)
        if (endpoints.isEmpty()) throw IOException("no public TCP address")
        var last: Exception? = null
        val factories = networkCandidates().map { it.factory }
        for (endpoint in endpoints) {
            var explained = false
            // Each endpoint is dialled once per physical network below; log the
            // target once rather than repeating the same address per candidate.
            host.onLog("tcp fallback: ${device.displayName} at ${endpoint.label()}")
            for (factory in listOf<javax.net.SocketFactory?>(null) + factories) {
                try {
                    return dialAndHandshake(
                        device,
                        endpoint,
                        transportKind = PeerTransport.TCP,
                        socketFactory = factory,
                    )
                } catch (rejected: HandshakeRejected) {
                    throw rejected
                } catch (error: Exception) {
                    if (!explained) {
                        explained = true
                        host.onLog(
                            "tcp fallback: ${endpoint.label()} failed: " +
                                (error.message ?: error.javaClass.simpleName),
                        )
                    }
                    last = error
                }
            }
            pathHealth.recordFailure(endpoint.host)
        }
        throw IOException("public TCP address did not answer", last)
    }

    private fun localIdentityFor(device: Device): Identity =
        identity.handshakeIdentity(device.knownLocalKeyId, device.awaitingMyRotation)

    private fun announceOwnIdentity(): ByteArray =
        IdentityHandshake.encode(identity.publicKey, identity.signingPublicKey)

    /**
     * Older local key pairs a device may still dial while we have not told
     * it about the identity we created by restoring a backup.
     */
    private fun responderAlternatives(device: Device?): List<Identity> {
        if (device?.awaitingMyRotation != true) return emptyList()
        val preferred = identity.handshakeIdentity(device.knownLocalKeyId, true)
        val candidates = listOf(preferred) + identity.handshakeIdentities().drop(1)
        return candidates
            .distinctBy { it.contactId }
            .filter { it.contactId != identity.contactId }
    }

    private suspend fun handshake(
        device: Device,
        channel: DuplexChannel,
        endpoint: Endpoint,
        transportKind: PeerTransport,
    ): PeerConnection {
        try {
            // Count handshake and session bytes through the same streams so
            // the connection test sees every byte the transport carried.
            val input = countingInput(channel, transportKind)
            val output = countingOutput(channel, transportKind)
            // The first connection after a restore uses the key pair the
            // device already knows. The handshake payload announces our
            // current pair so the device can adopt it on this connection.
            val localIdentity = localIdentityFor(device)
            val initiatorId = localIdentity.contactId
            output.write(Base32.decode(initiatorId))
            output.flush()
            val result = Noise.initiate(
                local = localIdentity,
                remotePublicKey = device.publicKey,
                initiatorContactId = initiatorId,
                responderContactId = device.contactId,
                input = input,
                output = output,
                payload = announceOwnIdentity(),
            )
            val response = IdentityHandshake.decode(result.remotePayload)
            val decision = InboundIdentity.acceptKnownDevice(
                devices = devices,
                device = device,
                initiatorId = device.contactId,
                remoteKey = result.remoteStatic,
                handshake = response,
                log = host::onLog,
            )
            if (!decision.accepted) {
                runCatching { channel.close() }
                host.onLog("identity: device presented an unacceptable identity key")
                throw IOException("peer identity could not be verified")
            }
            channel.setReadTimeout(0)
            val sessionContactId = decision.contactId
            val remoteSigningKey = decision.signingKey
            if (devices.get(sessionContactId)?.awaitingMyRotation == true) {
                devices.markMyRotationDelivered(sessionContactId, identity.contactId)
            }
            val session = PeerConnection(
                contactId = sessionContactId,
                initiatedLocally = true,
                endpoint = endpoint,
                transport = transportKind,
                remotePublicKey = result.remoteStatic,
                channel = channel,
                input = input,
                output = output,
                codec = EncryptedFrameCodec(result.channel),
                handshakeHash = result.handshakeHash,
                host = this,
                remoteSigningKey = remoteSigningKey,
            )
            return adopt(session)
        } catch (error: Exception) {
            runCatching { channel.close() }
            throw error
        }
    }

    /**
     * Wi-Fi Aware has no group owner and no system dialog. Both sides publish
     * and search; the lower ContactID dials and the other accepts the data
     * path, then the ordinary Noise handshake runs over the NAN IPv6 link.
     */
    private suspend fun dialWifiAware(device: Device): PeerConnection {
        if (options().wifiDirect && wifiDirect.supported()) {
            throw IOException("Wi-Fi Direct is preferred")
        }
        if (!wifiAware.supported()) throw IOException("Wi-Fi Aware is not supported")
        if (!wifiAware.permitted()) throw IOException("Nearby Wi-Fi permission is missing")
        if (!wifiAware.enabled()) throw IOException("Wi-Fi is off")
        if (!options().wifiAware) throw IOException("Wi-Fi Aware is disabled in settings")
        if (!discoverable()) throw IOException("This device is hidden")
        if (localHotspotActive()) throw IOException("A local hotspot is sharing the Wi-Fi radio")
        if (!wifiAware.isRunning()) wifiAware.start()
        if (!wifiAware.isRunning()) throw IOException("Wi-Fi Aware is not available")
        if (identity.contactId >= device.contactId) {
            // Prefer the lower ContactID as the initiator. If it is not
            // dialing, this side takes over after a short wait, because NAN
            // has no group owner to hand the path to.
            val passiveUntil = System.currentTimeMillis() + NAN_PASSIVE_WAIT_MS
            while (System.currentTimeMillis() < passiveUntil) {
                sessions[device.contactId]
                    ?.takeIf { it.isAlive() && it.transport == PeerTransport.WIFI_AWARE }
                    ?.let { return it }
                delay(200)
            }
        }
        return trackedDial(PeerTransport.WIFI_AWARE) {
            val peer = wifiAware.discover(
                device.contactId,
                device.displayName,
                NAN_DISCOVERY_WAIT_MS,
            ) ?: throw IOException("${device.displayName} is not visible over Wi-Fi Aware")
            val channel = wifiAware.dial(peer, NAN_DIAL_WAIT_MS)
                ?: throw IOException("Wi-Fi Aware data path did not form")
            host.onLog("connect: ${device.displayName} over Wi-Fi Aware")
            handshake(device, channel, channel.remoteEndpoint, PeerTransport.WIFI_AWARE)
        }
    }

    /**
     * Wi-Fi Direct has no router in the path. The lower ContactID starts
     * group formation; the other side waits briefly for the incoming group,
     * then initiates too if the first direction did not work. Only one group
     * can exist at a time, so this is used for nearby peers without a shared
     * LAN.
     */
    /**
     * Both ends of an upgrade have to be visible over Wi-Fi Direct. Starting
     * it only on the side that dials leaves the other phone undiscoverable.
     */
    private fun ensureWifiDirectStarted(name: String) {
        if (wifiDirect.isRunning()) return
        if (!wifiDirect.supported() || !wifiDirect.enabled() || !wifiDirect.permitted()) return
        // Free the radio first: an Aware publication left running makes the
        // system refuse the P2P interface, or tears it down after approval.
        if (wifiAware.isRunning()) {
            host.onLog("upgrade: $name pausing Wi-Fi Aware for Wi-Fi Direct")
            wifiAware.stop()
        }
        host.onLog("upgrade: $name making Wi-Fi Direct visible")
        runCatching { wifiDirect.start() }
    }

    private suspend fun dialWifiDirect(device: Device): PeerConnection {
        // Another device may be forming a P2P group at the same time; keep
        // the shared transport alive until the last dial finishes.
        wifiDirectDials.incrementAndGet()
        return try {
            dialWifiDirectNow(device)
        } finally {
            wifiDirectDials.decrementAndGet()
        }
    }

    private suspend fun dialWifiDirectNow(device: Device): PeerConnection {
        if (localHotspotActive()) {
            throw IOException("A local hotspot is sharing the Wi-Fi radio")
        }
        // Wi-Fi may have been turned on after Mithaq started. The user owns
        // the radio, so only notice and use it; never switch it on.
        if (!wifiDirect.isRunning() && wifiDirect.supported() &&
            wifiDirect.enabled() && wifiDirect.permitted() && discoverable()
        ) {
            wifiDirect.start()
        }
        if (!wifiDirect.isRunning()) throw IOException("Wi-Fi Direct is not available")
        val localIsLower = identity.contactId < device.contactId
        if (!localIsLower) {
            val passiveUntil = System.currentTimeMillis() + P2P_PASSIVE_WAIT_MS
            while (System.currentTimeMillis() < passiveUntil) {
                sessions[device.contactId]
                    ?.takeIf { it.isAlive() && it.transport == PeerTransport.WIFI_DIRECT }
                    ?.let { return it }
                delay(200)
            }
        }
        return trackedDial(PeerTransport.WIFI_DIRECT) {
            dialWifiDirectAttempt(device, localIsLower)
        }
    }

    /** One Wi-Fi Direct group/dial attempt, counted by [dialWifiDirectNow]. */
    private suspend fun dialWifiDirectAttempt(
        device: Device,
        localIsLower: Boolean,
    ): PeerConnection {
        val p2pDevice = wifiDirect.findDevice(
            device.contactId,
            device.displayName,
            P2P_DISCOVER_WAIT_MS,
        )
            ?: throw IOException("${device.displayName} is not visible over Wi-Fi Direct")
        val info = wifiDirect.formGroup(
            contactId = device.contactId,
            deviceAddress = p2pDevice,
            preferGroupOwner = localIsLower,
            timeoutMs = P2P_GROUP_WAIT_MS,
        ) ?: throw IOException("Wi-Fi Direct group did not form")
        if (!info.groupFormed) throw IOException("Wi-Fi Direct group did not form")
        // The group interface appears only now. Joining multicast on it lets
        // the two sides find each other when the chip drops group broadcast.
        discovery.refreshInterfaces()
        if (info.isGroupOwner) {
            val deadline = System.currentTimeMillis() + P2P_INBOUND_WAIT_MS
            var nextProbeAt = System.currentTimeMillis() + 2_000
            while (System.currentTimeMillis() < deadline) {
                sessions[device.contactId]
                    ?.takeIf { it.isAlive() && it.transport == PeerTransport.WIFI_DIRECT }
                    ?.let { return it }
                // The client only dials when it has something to send. If it
                // is idle, a reconnect attempt from this side would wait
                // forever, so find the client on the P2P interface and dial
                // it ourselves. Duplicate connections are resolved in adopt.
                val now = System.currentTimeMillis()
                if (now >= nextProbeAt) {
                    nextProbeAt = now + 5_000
                    val client = runCatching { discovery.probe(1_500, device.contactId) }
                        .getOrDefault(emptyList())
                        .firstOrNull {
                            it.contactId == device.contactId &&
                                it.endpoint.port > 0 &&
                                WifiP2pTransport.isP2pRemote(it.endpoint.host)
                        }
                    if (client != null) {
                        try {
                            val dialed = dialAndHandshake(
                                device,
                                client.endpoint,
                                PeerTransport.WIFI_DIRECT,
                                countAttempt = false,
                            )
                            if (sessions[device.contactId] === dialed) return dialed
                        } catch (rejected: HandshakeRejected) {
                            throw rejected
                        } catch (error: Exception) {
                            host.onLog(
                                "connect: ${device.displayName} over Wi-Fi Direct failed: " +
                                    error.message,
                            )
                        }
                    }
                }
                delay(200)
            }
            throw IOException("Wi-Fi Direct group is up; the peer did not connect")
        }
        val owner = info.groupOwnerAddress?.hostAddress
            ?: throw IOException("Wi-Fi Direct group owner address is missing")
        return dialAndHandshake(
            device,
            Endpoint(owner, transport.port),
            PeerTransport.WIFI_DIRECT,
            countAttempt = false,
        )
    }

    /** One-tap pairing and connection over Bluetooth LE, no Wi-Fi needed. */
    suspend fun addBluetooth(peer: BlePeer, drop: Boolean = false): Pair<String, String> =
        withContext(Dispatchers.IO) {
        metrics.noteAttempt(PeerTransport.BLUETOOTH)
        val contactId = runCatching {
            val channel = ble.dial(peer.mac, peer.psm)
            channel.setReadTimeout(5_000)
            try {
                val input = countingInput(channel, PeerTransport.BLUETOOTH)
                val output = countingOutput(channel, PeerTransport.BLUETOOTH)
                // Type 3 tells the peer this is a MithaqDrop offer; without it
                // an unknown initiator is only accepted while discoverable.
                val card = exchangeCards(input, output, if (drop) 3 else 1)
                if (card.contactId == identity.contactId) {
                    metrics.noteFailure(PeerTransport.BLUETOOTH)
                    return@runCatching ""
                }
                val existing = devices.get(card.contactId)
                if (existing != null && !existing.publicKey.contentEquals(card.publicKey)) {
                    metrics.noteFailure(PeerTransport.BLUETOOTH)
                    return@runCatching "!"
                }
                val offeredSigningKey = card.signingKey
                val existingSigningKey = existing?.signingKey
                if (existingSigningKey != null && offeredSigningKey != null &&
                    !existingSigningKey.contentEquals(offeredSigningKey)
                ) {
                    metrics.noteFailure(PeerTransport.BLUETOOTH)
                    return@runCatching "!"
                }
                channel.setReadTimeout(0)
                output.write(2)
                output.write(Base32.decode(identity.contactId))
                output.flush()
                val result = Noise.initiate(
                    local = identity,
                    remotePublicKey = card.publicKey,
                    initiatorContactId = identity.contactId,
                    responderContactId = card.contactId,
                    input = input,
                    output = output,
                    payload = announceOwnIdentity(),
                )
                val response = IdentityHandshake.decode(result.remotePayload)
                val signingKey = response?.signingKey ?: offeredSigningKey
                if (existingSigningKey != null && signingKey != null &&
                    !existingSigningKey.contentEquals(signingKey)
                ) {
                    runCatching { channel.close() }
                    metrics.noteFailure(PeerTransport.BLUETOOTH)
                    return@runCatching "!"
                }
                val session = PeerConnection(
                    contactId = card.contactId,
                    initiatedLocally = true,
                    endpoint = Endpoint(peer.mac, peer.psm),
                    transport = PeerTransport.BLUETOOTH,
                    remotePublicKey = result.remoteStatic,
                    channel = channel,
                    input = input,
                    output = output,
                    codec = EncryptedFrameCodec(result.channel),
                    handshakeHash = result.handshakeHash,
                    host = this@ConnectionManager,
                    remoteSigningKey = signingKey,
                )
                if (existing == null) {
                    devices.add(
                        card.contactId,
                        card.displayName,
                        card.publicKey,
                        Endpoint(peer.mac, peer.psm),
                        approved = false,
                        pendingOutgoing = true,
                        deviceKind = peer.kind.id,
                        signingKey = signingKey,
                    )
                } else {
                    if (existing.keyMismatch) devices.clearKeyMismatch(card.contactId)
                    if (signingKey != null) devices.setSigningKey(card.contactId, signingKey)
                    if (peer.kind != DeviceKind.UNKNOWN) {
                        // The advertisement knows the device class even when
                        // an older record was stored without one.
                        devices.setDeviceKind(card.contactId, peer.kind.id)
                    }
                }
                adopt(session)
                metrics.noteSuccess(PeerTransport.BLUETOOTH)
                card.contactId
            } catch (error: Exception) {
                runCatching { channel.close() }
                throw error
            }
        }.getOrElse { error ->
            metrics.noteFailure(PeerTransport.BLUETOOTH)
            host.onLog("bluetooth: ${peer.name} failed: ${error.message}")
            return@withContext "" to (error.message ?: "Could not reach ${peer.name}")
        }
        if (contactId.isEmpty()) return@withContext "" to "Could not reach ${peer.name}"
        if (contactId == "!") return@withContext "" to "That device already exists with a different key"
        val device = devices.get(contactId)
        return@withContext contactId to (device?.displayName ?: peer.name)
    }

    private suspend fun dialBluetooth(device: Device, endpoint: Endpoint): PeerConnection =
        withContext(Dispatchers.IO) {
            trackedDial(PeerTransport.BLUETOOTH) {
                val peer = ble.freshest(BleTransport.tagFor(device.publicKey))
                    ?: throw IOException("${device.displayName} is not reachable over Bluetooth")
                val channel = ble.dial(peer.mac, peer.psm)
                channel.setReadTimeout(5_000)
                try {
                    // The card is advisory; Noise pins the device key we stored.
                    // A restored peer may advertise its fresh key in the card and
                    // still authenticate the old key pair we know.
                    exchangeCards(channel)
                    val input = countingInput(channel, PeerTransport.BLUETOOTH)
                    val output = countingOutput(channel, PeerTransport.BLUETOOTH)
                    val localIdentity = localIdentityFor(device)
                    val initiatorId = localIdentity.contactId
                    channel.setReadTimeout(0)
                    output.write(2)
                    output.write(Base32.decode(initiatorId))
                    output.flush()
                    val result = Noise.initiate(
                        local = localIdentity,
                        remotePublicKey = device.publicKey,
                        initiatorContactId = initiatorId,
                        responderContactId = device.contactId,
                        input = input,
                        output = output,
                        payload = announceOwnIdentity(),
                    )
                    val response = IdentityHandshake.decode(result.remotePayload)
                    val decision = InboundIdentity.acceptKnownDevice(
                        devices = devices,
                        device = device,
                        initiatorId = device.contactId,
                        remoteKey = result.remoteStatic,
                        handshake = response,
                        log = host::onLog,
                    )
                    if (!decision.accepted) {
                        runCatching { channel.close() }
                        throw IOException("Bluetooth peer identity could not be verified")
                    }
                    val sessionContactId = decision.contactId
                    val remoteSigningKey = decision.signingKey
                    if (devices.get(sessionContactId)?.awaitingMyRotation == true) {
                        devices.markMyRotationDelivered(sessionContactId, identity.contactId)
                    }
                    devices.updateEndpoint(sessionContactId, Endpoint(peer.mac, peer.psm))
                    if (peer.kind != DeviceKind.UNKNOWN) {
                        devices.setDeviceKind(sessionContactId, peer.kind.id)
                    }
                    PeerConnection(
                        contactId = sessionContactId,
                        initiatedLocally = true,
                        endpoint = Endpoint(peer.mac, peer.psm),
                        transport = PeerTransport.BLUETOOTH,
                        remotePublicKey = result.remoteStatic,
                        channel = channel,
                        input = input,
                        output = output,
                        codec = EncryptedFrameCodec(result.channel),
                        handshakeHash = result.handshakeHash,
                        host = this@ConnectionManager,
                        remoteSigningKey = remoteSigningKey,
                    ).let { adopt(it) }
                } catch (error: Exception) {
                    runCatching { channel.close() }
                    throw error
                }
            }
        }

    private fun handleInboundBle(channel: BleChannel) {
        if (isSuspended() || !options().bluetooth) {
            runCatching { channel.close() }
            return
        }
        if (!inboundPermits.tryAcquire()) {
            runCatching { channel.close() }
            return
        }
        scope.launch(Dispatchers.IO) {
            var completed = false
            scope.launch {
                delay(12_000)
                if (!completed) runCatching { channel.close() }
            }
            try {
                val input = countingInput(channel, PeerTransport.BLUETOOTH)
                val output = countingOutput(channel, PeerTransport.BLUETOOTH)
                // Both sides speak first, so a stale queued connection can
                // never desynchronise a live one.
                writeMagic(output)
                writeCard(output, localCard())
                readMagic(input)
                val type = input.read()
                require(type == 1 || type == 3) { "not a Mithaq initiator ($type)" }
                val dropOffer = type == 3
                if (dropOffer && !dropEnabled()) {
                    host.onLog("bluetooth: ignored MithaqDrop offer")
                    channel.close()
                    return@launch
                }
                val card = readCard(input)
                val handshakeType = input.read()
                if (handshakeType != 2) {
                    host.onLog("bluetooth: unexpected handshake byte $handshakeType")
                    channel.close()
                    return@launch
                }
                val initiatorId = Base32.encode(readFully(input, ContactId.BYTE_LENGTH))
                val device = devices.resolve(initiatorId)
                    ?: devices.findRetiredContactId(initiatorId)
                    ?: devices.resolve(card.contactId)
                if (device?.unpaired == true) {
                    host.onLog("bluetooth: unpaired backup device $initiatorId")
                    rejectInbound(input, output, channel::setReadTimeout, HandshakeRejection.NOT_A_CONTACT)
                    channel.close()
                    return@launch
                }
                if (device?.keyMismatch == true) {
                    host.onLog("bluetooth: rejected key-mismatched device $initiatorId")
                    rejectInbound(input, output, channel::setReadTimeout, HandshakeRejection.NOT_A_CONTACT)
                    channel.close()
                    return@launch
                }
                if (device?.blocked == true && !device.pendingIncoming) {
                    host.onLog("bluetooth: blocked initiator $initiatorId")
                    rejectInbound(input, output, channel::setReadTimeout, HandshakeRejection.BLOCKED)
                    channel.close()
                    return@launch
                }
                var resolvedContactId = device?.contactId ?: initiatorId
                var remoteSigningKey: ByteArray? = device?.signingKey
                val result = Noise.respond(
                    local = identity,
                    initiatorContactId = initiatorId,
                    responderContactId = identity.contactId,
                    input = input,
                    output = output,
                    alternativeLocals = responderAlternatives(device),
                    acceptRemote = { remoteKey, payload ->
                        val handshake = IdentityHandshake.decode(payload)
                        val offeredSigningKey = handshake?.signingKey
                        when {
                            device == null -> {
                                val discoverableNow =
                                    discoverable() || (dropOffer && dropEnabled())
                                if (!discoverableNow) {
                                    HandshakeRejection.NOT_A_CONTACT
                                } else if (
                                    card.publicKey.contentEquals(remoteKey) &&
                                    (handshake?.publicKey == null ||
                                        handshake.publicKey.contentEquals(remoteKey)) &&
                                    ContactId.fromPublicKey(remoteKey) == initiatorId
                                ) {
                                    remoteSigningKey = offeredSigningKey
                                    null
                                } else {
                                    HandshakeRejection.PROTOCOL_ERROR
                                }
                            }
                            else -> {
                                val cardConsistent = card.publicKey.contentEquals(remoteKey) ||
                                    (handshake?.publicKey != null &&
                                        handshake.publicKey.contentEquals(card.publicKey))
                                if (!cardConsistent) {
                                    HandshakeRejection.PROTOCOL_ERROR
                                } else {
                                    val decision = InboundIdentity.acceptKnownDevice(
                                        devices = devices,
                                        device = device,
                                        initiatorId = initiatorId,
                                        remoteKey = remoteKey,
                                        handshake = handshake,
                                        log = host::onLog,
                                    )
                                    if (decision.accepted) {
                                        resolvedContactId = decision.contactId
                                        remoteSigningKey = decision.signingKey
                                        null
                                    } else if (decision.retiredKey) {
                                        HandshakeRejection.RETIRED_KEY
                                    } else {
                                        HandshakeRejection.KEY_MISMATCH
                                    }
                                }
                            }
                        }
                    },
                    payload = { announceOwnIdentity() },
                )
                if (devices.get(resolvedContactId)?.awaitingMyRotation == true) {
                    devices.markMyRotationDelivered(resolvedContactId, identity.contactId)
                }
                channel.setReadTimeout(0)
                val session = PeerConnection(
                    contactId = resolvedContactId,
                    initiatedLocally = false,
                    endpoint = channel.remoteEndpoint,
                    transport = PeerTransport.BLUETOOTH,
                    remotePublicKey = result.remoteStatic,
                    channel = channel,
                    input = input,
                    output = output,
                    codec = EncryptedFrameCodec(result.channel),
                    handshakeHash = result.handshakeHash,
                    host = this@ConnectionManager,
                    remoteSigningKey = remoteSigningKey,
                )
                adopt(session)
                if (device == null) {
                    scope.launch {
                        delay(CONTACT_REQUEST_TIMEOUT_MS)
                        if (devices.get(resolvedContactId) == null) {
                            session.close("no device request")
                        }
                    }
                }
                completed = true
            } catch (error: HandshakeRejected) {
                completed = true
                host.onLog("bluetooth: handshake rejected: ${error.reason}")
                runCatching { channel.close() }
            } catch (error: Exception) {
                completed = true
                host.onLog("bluetooth: inbound failed: ${error.message}")
                runCatching { channel.close() }
            } finally {
                inboundPermits.release()
            }
        }
    }

    private fun exchangeCards(channel: DuplexChannel, type: Int = 1): InviteCode.Parsed =
        exchangeCards(channel.input, channel.output, type)

    private fun exchangeCards(
        input: InputStream,
        output: OutputStream,
        type: Int = 1,
    ): InviteCode.Parsed {
        writeMagic(output)
        output.write(type)
        writeCard(output, localCard())
        readMagic(input)
        return readCard(input)
    }

    private fun writeMagic(output: OutputStream) {
        output.write(BT_MAGIC)
        output.flush()
    }

    private fun readMagic(input: InputStream) {
        val magic = readFully(input, BT_MAGIC.size)
        require(magic.contentEquals(BT_MAGIC)) { "not a Mithaq Bluetooth peer" }
    }

    private fun writeCard(output: OutputStream, code: String) {
        val bytes = code.toByteArray(Charsets.UTF_8)
        val header = byteArrayOf(
            (bytes.size ushr 24).toByte(),
            (bytes.size ushr 16).toByte(),
            (bytes.size ushr 8).toByte(),
            bytes.size.toByte(),
        )
        output.write(header)
        output.write(bytes)
        output.flush()
    }

    private fun readCard(input: InputStream): InviteCode.Parsed {
        val header = readFully(input, 4)
        val length = ((header[0].toInt() and 0xff) shl 24) or
            ((header[1].toInt() and 0xff) shl 16) or
            ((header[2].toInt() and 0xff) shl 8) or
            (header[3].toInt() and 0xff)
        require(length in 1..8_192) { "invalid identity card" }
        val raw = readFully(input, length).toString(Charsets.UTF_8)
        val parsed = runCatching { InviteCode.parse(raw) }.getOrElse {
            // A hostile card may trigger parser errors (including Errors from
            // deeply nested JSON); the caller only expects IOException-like
            // rejection so its catch block can close the channel cleanly.
            throw IllegalArgumentException("invalid identity card", it)
        }
        require(ContactId.fromPublicKey(parsed.publicKey) == parsed.contactId) {
            "identity card key does not match id"
        }
        return parsed
    }

    private fun isBluetooth(host: String): Boolean = MAC.matches(host)

    /**
     * True for an address that is not part of a local subnet, so an inbound
     * TCP connection from it came through the internet (the TCP fallback),
     * not from the Wi-Fi LAN.
     */
    private fun isPublicHost(host: String): Boolean {
        val address = runCatching {
            java.net.InetAddress.getByName(host.substringBefore('%'))
        }.getOrNull() ?: return false
        return !(address.isSiteLocalAddress || address.isLinkLocalAddress ||
            address.isLoopbackAddress || address.isAnyLocalAddress)
    }

    /**
     * An address that belongs to this device is never a peer. Peer endpoint
     * lists can contain the local address of a VPN tunnel, which on these
     * phones is the same 10.111.222.1 on both sides; dialing it only loops
     * back into the tunnel.
     */
    private fun endpointAllowed(endpoint: Endpoint): Boolean {
        if (isBluetooth(endpoint.host)) return true
        if (WifiP2pTransport.isP2pRemote(endpoint.host)) return true
        return endpoint.host.substringBefore('%') !in localHostAddresses()
    }

    @Volatile
    private var localAddressesAt = 0L

    @Volatile
    private var localAddressCache: Set<String> = emptySet()

    private fun localHostAddresses(): Set<String> {
        val now = System.currentTimeMillis()
        if (now - localAddressesAt < 5_000L) return localAddressCache
        val addresses = runCatching {
            java.net.NetworkInterface.getNetworkInterfaces().toList()
                .filter { it.isUp && !it.isLoopback }
                .flatMap { network -> network.interfaceAddresses }
                .mapNotNull { it.address?.hostAddress?.substringBefore('%') }
                .toSet()
        }.getOrDefault(emptySet())
        localAddressCache = addresses
        localAddressesAt = now
        return addresses
    }

    /**
     * Local IPv4 first, then a P2P address, then global IPv6. A link-local
     * address is last: Android stores it with a scope suffix, and a failed
     * dial to it must not hide the peer's IPv4 address on the same interface.
     */
    private fun endpointOrder(): Comparator<Endpoint> =
        compareBy<Endpoint> { pathHealth.rank(it.host) }
            .thenBy { endpointRank(it) }

    private fun endpointRank(endpoint: Endpoint): Int {
        if (isBluetooth(endpoint.host)) return 4
        if (WifiP2pTransport.isP2pRemote(endpoint.host)) return 1
        val address = runCatching { java.net.InetAddress.getByName(endpoint.host) }.getOrNull()
            ?: return 4
        return when {
            address.isLinkLocalAddress -> 5
            address is java.net.Inet6Address -> 2
            address.isSiteLocalAddress -> 0
            else -> 3
        }
    }

    /**
     * Refuses an inbound handshake before Noise starts. The first handshake
     * message is drained first so closing the socket does not reset the
     * connection before the dialer can read the reason frame.
     */
    private fun rejectInbound(channel: DuplexChannel, rejection: HandshakeRejection) {
        rejectInbound(channel.input, channel.output, channel::setReadTimeout, rejection)
    }

    private fun rejectInbound(
        input: InputStream,
        output: OutputStream,
        setReadTimeout: (Int) -> Unit,
        rejection: HandshakeRejection,
    ) {
        runCatching {
            setReadTimeout(1_500)
            Noise.drainFirstMessage(input)
        }
        runCatching { Noise.writeRejection(output, rejection) }
        host.onLog("inbound: rejected handshake (${rejection.label})")
    }

    private fun handleInbound(channel: DuplexChannel) {
        if (isSuspended()) {
            runCatching { channel.close() }
            return
        }
        val irohChannel = channel as? IrohChannel
        if (irohChannel != null) {
            if (!options().iroh) {
                runCatching { channel.close() }
                return
            }
            if (irohChannel.relayed && !options().relay) {
                if (!options().signaling) {
                    host.onLog("iroh: relayed inbound path rejected (relay disabled)")
                    runCatching { channel.close() }
                    return
                }
                // Relay signaling only introduces the peers. Wait for hole
                // punching to select a direct path before reading anything.
                scope.launch(Dispatchers.IO) {
                    if (irohChannel.awaitDirect(IROH_DIRECT_UPGRADE_WAIT_MS)) {
                        admitInbound(channel)
                    } else {
                        host.onLog("iroh: inbound did not open a direct path; closing")
                        runCatching { channel.close() }
                    }
                }
                return
            }
        }
        admitInbound(channel)
    }

    private fun admitInbound(channel: DuplexChannel) {
        if (isSuspended()) {
            runCatching { channel.close() }
            return
        }
        val irohChannel = channel as? IrohChannel
        if (irohChannel != null) {
            if (!options().iroh) {
                runCatching { channel.close() }
                return
            }
            if (!irohChannel.enforceRelayPolicy()) {
                host.onLog("iroh: relayed inbound path rejected (relay disabled)")
                return
            }
        } else if (!options().wifi) {
            runCatching { channel.close() }
            return
        }
        val remoteHost = channel.remoteEndpoint.host
        val perHost = inboundPerHost.computeIfAbsent(remoteHost) { AtomicInteger() }
        if (perHost.incrementAndGet() > MAX_INBOUND_PER_HOST || !inboundPermits.tryAcquire()) {
            perHost.decrementAndGet()
            if (perHost.get() <= 0) inboundPerHost.remove(remoteHost, perHost)
            runCatching { channel.close() }
            return
        }
        scope.launch(Dispatchers.IO) {
            try {
                val transportKind = when {
                    channel is IrohChannel ->
                        if (channel.relayed) PeerTransport.RELAY else PeerTransport.IROH
                    WifiP2pTransport.isP2pRemote(remoteHost) -> PeerTransport.WIFI_DIRECT
                    isPublicHost(remoteHost) -> PeerTransport.TCP
                    else -> PeerTransport.WI_FI
                }
                val input = countingInput(channel, transportKind)
                val output = countingOutput(channel, transportKind)
                channel.setReadTimeout(10_000)
                val initiatorBytes = readFully(input, ContactId.BYTE_LENGTH)
                val initiatorId = Base32.encode(initiatorBytes)
                val device = devices.resolve(initiatorId)
                    ?: devices.findRetiredContactId(initiatorId)
                if (device?.unpaired == true) {
                    host.onLog("inbound: unpaired backup device $initiatorId")
                    rejectInbound(input, output, channel::setReadTimeout, HandshakeRejection.NOT_A_CONTACT)
                    channel.close()
                    return@launch
                }
                if (device?.keyMismatch == true) {
                    host.onLog("inbound: rejected key-mismatched device $initiatorId")
                    rejectInbound(input, output, channel::setReadTimeout, HandshakeRejection.NOT_A_CONTACT)
                    channel.close()
                    return@launch
                }
                if (device?.blocked == true && !device.pendingIncoming) {
                    host.onLog("inbound: blocked initiator $initiatorId")
                    rejectInbound(input, output, channel::setReadTimeout, HandshakeRejection.BLOCKED)
                    channel.close()
                    return@launch
                }
                when (replayGuard.admit(initiatorId)) {
                    ReplayGuard.Decision.RATE_LIMITED -> {
                        host.onLog("inbound: rate limited $initiatorId")
                        rejectInbound(input, output, channel::setReadTimeout, HandshakeRejection.RATE_LIMITED)
                        channel.close()
                        return@launch
                    }
                    else -> Unit
                }
                var resolvedContactId = device?.contactId ?: initiatorId
                var remoteSigningKey: ByteArray? = device?.signingKey
                val result = Noise.respond(
                    local = identity,
                    initiatorContactId = initiatorId,
                    responderContactId = identity.contactId,
                    input = input,
                    output = output,
                    alternativeLocals = responderAlternatives(device),
                    acceptRemote = { remoteKey, payload ->
                        val handshake = IdentityHandshake.decode(payload)
                        val offeredSigningKey = handshake?.signingKey
                        when {
                            device == null -> {
                                val open = discoverable() || pairingOpen() || dropEnabled()
                                if (!open) {
                                    HandshakeRejection.NOT_A_CONTACT
                                } else if (
                                    (handshake?.publicKey == null ||
                                        handshake.publicKey.contentEquals(remoteKey)) &&
                                    ContactId.fromPublicKey(remoteKey) == initiatorId
                                ) {
                                    remoteSigningKey = offeredSigningKey
                                    null
                                } else {
                                    HandshakeRejection.PROTOCOL_ERROR
                                }
                            }
                            else -> {
                                val decision = InboundIdentity.acceptKnownDevice(
                                    devices = devices,
                                    device = device,
                                    initiatorId = initiatorId,
                                    remoteKey = remoteKey,
                                    handshake = handshake,
                                    log = host::onLog,
                                )
                                if (decision.accepted) {
                                    resolvedContactId = decision.contactId
                                    remoteSigningKey = decision.signingKey
                                    null
                                } else if (decision.retiredKey) {
                                    HandshakeRejection.RETIRED_KEY
                                } else {
                                    HandshakeRejection.KEY_MISMATCH
                                }
                            }
                        }
                    },
                    admitsFirstMessage = { msg1 ->
                        when (replayGuard.record(msg1)) {
                            ReplayGuard.Decision.ACCEPT -> null
                            ReplayGuard.Decision.REPLAY -> HandshakeRejection.REPLAY
                            ReplayGuard.Decision.CACHE_FULL -> HandshakeRejection.RATE_LIMITED
                            ReplayGuard.Decision.RATE_LIMITED -> HandshakeRejection.RATE_LIMITED
                        }
                    },
                    payload = { announceOwnIdentity() },
                )
                if (devices.get(resolvedContactId)?.awaitingMyRotation == true) {
                    devices.markMyRotationDelivered(resolvedContactId, identity.contactId)
                }
                channel.setReadTimeout(0)
                val session = PeerConnection(
                    contactId = resolvedContactId,
                    initiatedLocally = false,
                    endpoint = channel.remoteEndpoint,
                    transport = transportKind,
                    remotePublicKey = result.remoteStatic,
                    channel = channel,
                    input = input,
                    output = output,
                    codec = EncryptedFrameCodec(result.channel),
                    handshakeHash = result.handshakeHash,
                    host = this@ConnectionManager,
                    remoteSigningKey = remoteSigningKey,
                )
                adopt(session)
                if (channel !is IrohChannel) {
                    // A peer reached this address from outside, so the path is
                    // proven in the inbound direction even when no dial worked.
                    pathHealth.recordSuccess(remoteHost, inbound = true)
                }
                if (device == null) {
                    scope.launch {
                        delay(CONTACT_REQUEST_TIMEOUT_MS)
                        if (devices.get(resolvedContactId) == null) {
                            session.close("no device request")
                        }
                    }
                }
            } catch (_: SocketTimeoutException) {
                runCatching { channel.close() }
            } catch (error: HandshakeRejected) {
                host.onLog("inbound: handshake rejected: ${error.reason}")
                runCatching { channel.close() }
            } catch (error: Exception) {
                host.onLog("inbound: handshake failed: ${error.message}")
                runCatching { channel.close() }
            } finally {
                inboundPermits.release()
                if (perHost.decrementAndGet() <= 0) inboundPerHost.remove(remoteHost, perHost)
            }
        }
    }

    private fun adopt(session: PeerConnection): PeerConnection {
        if (isSuspended()) {
            runCatching { session.close("connections suspended") }
            throw IOException("connections are suspended")
        }
        var chosen = session
        var becameActive = false
        var replaced: PeerConnection? = null
        var deferredDirect: PeerConnection? = null
        val toClose = mutableListOf<PeerConnection>()
        val standbyStarts = mutableListOf<PeerConnection>()
        synchronized(sessionsLock) {
            // A session that is about to become active must not stay in the
            // backup map, or it would be trimmed as a duplicate.
            val standbyMap = standbys[session.contactId]
            if (standbyMap != null && standbyMap[session.transport] === session) {
                standbyMap.remove(session.transport)
            }
            val existing = sessions[session.contactId]?.takeIf { it.isAlive() }
            val deferDirect = existing != null && existing !== session &&
                isBetterTransport(session.transport, existing.transport, session.contactId) &&
                DirectPathPolicy.shouldDeferPromotion(
                    candidate = session.transport,
                    candidateAgeMs = session.ageMs(),
                    candidateLastInboundAgeMs = session.lastInboundAgeMs(),
                    current = existing.transport,
                    streamsActive = hasActiveStreams(session.contactId),
                )
            when {
                existing == null -> {
                    sessions[session.contactId] = session
                    chosen = session
                    becameActive = true
                }
                existing === session -> chosen = existing
                deferDirect -> {
                    // Relay is already carrying live streams. Keep the fresh
                    // direct link warm, but do not move traffic back to it
                    // until it has stayed healthy for a stability window.
                    chosen = existing
                    if (keepAsStandbyLocked(session.contactId, session, toClose)) {
                        standbyStarts += session
                        deferredDirect = session
                    }
                }
                isBetterTransport(session.transport, existing.transport, session.contactId) -> {
                    // Promote the better link and keep the old one warm. A
                    // path change then costs a rebind, not a fresh handshake.
                    sessions[session.contactId] = session
                    chosen = session
                    becameActive = true
                    replaced = existing
                    if (keepAsStandbyLocked(session.contactId, existing, toClose)) {
                        standbyStarts += existing
                    }
                }
                isBetterTransport(existing.transport, session.transport, session.contactId) -> {
                    chosen = existing
                    if (keepAsStandbyLocked(session.contactId, session, toClose)) {
                        standbyStarts += session
                    }
                }
                else -> {
                    // Same kind of link: keep the one initiated by the lower
                    // ContactID. Both sides compute the same answer, so
                    // simultaneous dials cannot leave two active sessions.
                    // The losing duplicate is always closed: a second live
                    // socket on the same transport would only fight the
                    // winner and trigger spurious stream rebinds.
                    val localIsInitiator = identity.contactId < session.contactId
                    val keepExisting = existing.initiatedLocally == localIsInitiator
                    if (keepExisting) {
                        chosen = existing
                        toClose += session
                    } else {
                        sessions[session.contactId] = session
                        chosen = session
                        becameActive = true
                        replaced = existing
                        toClose += existing
                    }
                }
            }
        }
        toClose.forEach { it.close("duplicate connection") }
        standbyStarts.forEach {
            it.start()
            it.sendHello()
            localIrohTicket()?.let { ticket -> it.sendEndpointInfo(ticket) }
            host.onLog(
                "session: ${it.transport.label} ready as backup for ${it.contactId}",
            )
        }
        deferredDirect?.let { scheduleDirectStandbyReview(it) }
        if (becameActive && chosen === session) {
            replaced?.let { previous ->
                if (previous.transport != session.transport) {
                    metrics.notePathChange(session.contactId, previous.transport, session.transport)
                }
            }
            val device = devices.get(session.contactId)
            val approved = device?.approved == true && !device.blocked
            if (approved) devices.markConnected(session.contactId)
            session.sendHello()
            localIrohTicket()?.let { session.sendEndpointInfo(it) }
            if (approved) session.sendAvailability(localApps())
            session.start()
            if (device != null && !device.approved && device.pendingOutgoing &&
                device.requestQueued
            ) {
                val drop = session.contactId in dropOffers
                session.sendContactRequest(
                    if (drop) localDropName() else localDisplayName(),
                    null,
                    localDeviceKind(),
                    attempt = device.requestAttempt,
                    drop = drop,
                )
            } else if (approved) {
                // If the peer approved us while we were offline, this lets its
                // pending request complete on the next connection.
                session.sendContactResponse(
                    approved = true,
                    pending = false,
                    attempt = device.requestAttempt,
                )
            }
            host.onLog(
                "session: connected to ${session.contactId} over " +
                    "${session.transport.label} (${session.remoteApps.size} apps)",
            )
            if (session.transport == PeerTransport.WIFI_DIRECT) {
                // Remember which P2P device belongs to this device so a
                // later upgrade does not have to guess by device name.
                wifiDirect.peerMac()?.let { wifiDirect.rememberPeer(session.contactId, it) }
            }
            if (replaced?.isAlive() == true) {
                host.onLog(
                    "session: ${replaced.transport.label} kept as backup for " +
                        session.contactId,
                )
            }
            setReachability(session.contactId, Reachability.REACHABLE)
            if (replaced?.isAlive() == true) {
                // The old link stays as a backup, but existing streams should
                // use the faster path now instead of waiting for it to die.
                host.onActiveConnectionChanged(
                    session.contactId,
                    replaced,
                    session,
                )
            }
            maintainPaths(session.contactId)
            if (DirectPathPolicy.isDirect(session.transport)) {
                scheduleDirectStabilityMark(session)
            }
            if (approved) maybeUpgrade(session)
        } else if (chosen === session) {
            session.start()
        }
        return chosen
    }

    /**
     * Keeps a link that is not the active path as a warm backup. At most one
     * local and one internet backup are kept, so a device has an upgraded
     * and a downgraded path ready without accumulating sockets.
     */
    private fun keepAsStandbyLocked(
        contactId: String,
        session: PeerConnection,
        toClose: MutableList<PeerConnection>,
    ): Boolean {
        if (!session.isAlive()) return false
        // A backup on the transport that is already active has no value and
        // would keep a duplicate socket alive next to the winner.
        if (sessions[contactId]?.transport == session.transport) {
            toClose += session
            return false
        }
        val map = standbys.getOrPut(contactId) { ConcurrentHashMap() }
        val current = map[session.transport]
        if (current != null && current !== session && current.isAlive()) {
            val localIsInitiator = identity.contactId < contactId
            val keepCurrent = current.initiatedLocally == localIsInitiator
            if (keepCurrent) {
                toClose += session
                return false
            }
            map[session.transport] = session
            toClose += current
        } else {
            map[session.transport] = session
        }
        val local = map.values
            .filter { !it.transport.internet }
            .maxByOrNull { it.transport.rank }
        // Keep one direct internet path and one relay path. A relay is not
        // just another internet link: it is the only warm path left when a
        // direct route breaks while the network itself stays up.
        val direct = map.values
            .filter { it.transport == PeerTransport.IROH || it.transport == PeerTransport.TCP }
            .minByOrNull { it.transport.rank }
        val relay = map.values
            .filter { it.transport == PeerTransport.RELAY }
            .minByOrNull { it.transport.rank }
        val keep = setOfNotNull(local, direct, relay)
        map.values.filter { it !in keep }.forEach {
            map.remove(it.transport)
            toClose += it
        }
        return session in keep
    }

    private fun takeBestStandbyLocked(
        contactId: String,
        preferRelay: Boolean = false,
    ): PeerConnection? {
        val map = standbys.remove(contactId) ?: return null
        val alive = map.values.filter { it.isAlive() }
        if (alive.isEmpty()) return null
        val best = if (preferRelay) {
            alive.firstOrNull { it.transport == PeerTransport.RELAY }
        } else {
            null
        } ?: alive.reduce { a, b ->
            if (isBetterTransport(a.transport, b.transport, contactId)) a else b
        }
        val remaining = alive.filter { it !== best }
        if (remaining.isNotEmpty()) {
            val next = ConcurrentHashMap<PeerTransport, PeerConnection>()
            remaining.forEach { next[it.transport] = it }
            standbys[contactId] = next
        }
        return best
    }

    private fun hasStandby(
        contactId: String,
        predicate: (PeerConnection) -> Boolean,
    ): Boolean = standbys[contactId]?.values?.any { it.isAlive() && predicate(it) } == true

    /**
     * Closes the warm relay links we opened ourselves; the active session is
     * never in this map. An inbound standby is left alone: closing it just
     * makes the peer redial, which costs more than keeping it.
     */
    private fun dropInternetStandbys(contactId: String) {
        // A relay is worth its radio time while a call or transfer runs: it
        // is the only warm path if the direct route breaks.
        if (hasActiveStreams(contactId)) return
        val map = standbys[contactId] ?: return
        map.values.filter { it.transport.internet && it.initiatedLocally }.forEach {
            map.remove(it.transport)
            runCatching { it.close("idle") }
        }
    }

    /**
     * Keeps a local and an internet backup warm for as long as the device is
     * in use. Without this a Bluetooth-only session has no relay path ready
     * when the user walks away; with it the switch is immediate.
     */
    private fun maintainPaths(contactId: String) {
        val signal = maintenanceSignals.getOrPut(contactId) { Channel(Channel.CONFLATED) }
        synchronized(maintenanceLock) {
            if (maintenanceJobs[contactId] != null) {
                signal.trySend(Unit)
                return
            }
            val job = scope.launch(Dispatchers.IO) {
                try {
                    var nextBluetoothAt = 0L
                    var nextDirectAt = 0L
                    var nextDirectBackoffMs = 30_000L
                    var nextRelayAt = 0L
                    var internetBackoffMs = 2_000L
                    while (true) {
                        val active = sessions[contactId]?.takeIf { it.isAlive() } ?: break
                        val device = devices.get(contactId) ?: break
                        if (device.keyMismatch) break
                        val interactive = isInteractive()
                        // A warm relay standby is only worth its radio time
                        // while the phone is in use. When it sleeps, an
                        // on-demand dial rebuilds the path quickly enough.
                        if (!interactive) dropInternetStandbys(contactId)
                        var waitMs = if (interactive) 15_000L else 60_000L
                        val ticket = device.irohTicket
                        val now = System.currentTimeMillis()
                        val wantsInternet = interactive &&
                            !active.transport.internet && ticket != null &&
                            !hasStandby(contactId) { it.transport.internet }
                        // A relay link can be upgraded to a direct iroh link
                        // once the peers can open a direct path. The dial must
                        // end on a direct path: a relay-introduced dial that
                        // falls back to relay would only create a duplicate
                        // relay session and churn the active link. Retry with
                        // backoff so an away peer is not hammered every loop.
                        val directCooldownMs = directPath.remainingBlockMs(contactId)
                        val wantsDirect = interactive && options().signaling &&
                            active.transport == PeerTransport.RELAY &&
                            ticket != null &&
                            now >= nextDirectAt &&
                            directCooldownMs <= 0L &&
                            !hasStandby(contactId) { it.transport == PeerTransport.IROH }
                        if (active.transport == PeerTransport.RELAY && directCooldownMs > 0L) {
                            // Retry direct shortly after the failure cooldown
                            // instead of waiting for a later full maintenance tick.
                            waitMs = minOf(waitMs, directCooldownMs.coerceAtLeast(1_000L))
                        }
                        if (wantsInternet || wantsDirect) {
                            val ok = if (wantsDirect && !wantsInternet) {
                                runCatching {
                                    val requireFresh = DirectPathPolicy.needsFreshEndpoint(
                                        directPath.failureCount(contactId),
                                    ) && options().endpointRefresh && device.signingKey != null
                                    if (requireFresh) {
                                        // Repeated direct failures often mean
                                        // the peer's saved ticket is stale.
                                        // Refresh the signed endpoint and use
                                        // that address instead of hammering
                                        // the old one.
                                        val record = resolveEndpointRecord(device)
                                            ?: throw IOException("no fresh endpoint record")
                                        dialIroh(
                                            device,
                                            record.toTicket(),
                                            requireDirect = true,
                                        )
                                    } else {
                                        dialIroh(device, ticket, requireDirect = true)
                                    }
                                }.isSuccess
                            } else {
                                runCatching { dialIroh(device, ticket) }.isSuccess
                            }
                            if (wantsDirect) {
                                if (ok) {
                                    nextDirectBackoffMs = 30_000L
                                    nextDirectAt = now + nextDirectBackoffMs
                                } else {
                                    nextDirectAt = now + nextDirectBackoffMs
                                    nextDirectBackoffMs =
                                        (nextDirectBackoffMs * 2)
                                            .coerceAtMost(DIRECT_UPGRADE_MAX_BACKOFF_MS)
                                }
                            }
                            if (!ok) {
                                internetBackoffMs =
                                    (internetBackoffMs * 2).coerceAtMost(30_000L)
                            }
                            waitMs = internetBackoffMs.coerceAtLeast(5_000L)
                        } else {
                            internetBackoffMs = 2_000L
                        }
                        // A direct link is fast but fragile: a NAT rebind or a
                        // route change kills it while the network is still up.
                        // While a call or transfer is live, keep a second iroh
                        // session dialled through the relay so the switch is a
                        // rebind instead of a cold dial.
                        val wantsRelay = options().iroh && options().relay &&
                            active.transport.internet &&
                            active.transport != PeerTransport.RELAY &&
                            ticket != null &&
                            hasActiveStreams(contactId) &&
                            now >= nextRelayAt &&
                            !hasStandby(contactId) { it.transport == PeerTransport.RELAY }
                        if (wantsRelay) {
                            val ok = runCatching {
                                dialIroh(device, ticket, relayOnly = true)
                            }.isSuccess
                            nextRelayAt = now + if (ok) 60_000L else 30_000L
                            waitMs = minOf(waitMs, 15_000L)
                        }
                        // Bluetooth is free and faster than a relay hop, so a
                        // relay-only session looks for a local link. A direct
                        // Iroh path is left alone unless a call or transfer is
                        // running: then the nearby link is the only backup
                        // left when mobile data disappears mid-call.
                        val wantsBluetooth = active.transport == PeerTransport.RELAY ||
                            (active.transport != PeerTransport.BLUETOOTH &&
                                !active.transport.internet) ||
                            (active.transport.internet && hasActiveStreams(contactId))
                        if (wantsBluetooth &&
                            bluetoothEnabled() &&
                            now >= nextBluetoothAt &&
                            !hasStandby(contactId) { it.transport == PeerTransport.BLUETOOTH }
                        ) {
                            nextBluetoothAt = now + 60_000L
                            runCatching { dialBluetoothFallback(device) }
                        }
                        if (!awaitMaintenanceSignal(signal, waitMs)) break
                    }
                } finally {
                    synchronized(maintenanceLock) { maintenanceJobs.remove(contactId) }
                    if (sessions[contactId]?.isAlive() == true) maintainPaths(contactId)
                }
            }
            maintenanceJobs[contactId] = job
        }
    }

    private fun wakeMaintenance(contactId: String) {
        maintenanceSignals[contactId]?.trySend(Unit)
    }

    /**
     * An application stream just opened. A live call or transfer needs more
     * capacity than a Bluetooth link can give, so a routed path already kept
     * as a warm backup takes over once the stream proves long-lived; if there
     * is none, the maintenance loop is woken to dial one now instead of on
     * its next tick. A one-shot message send closes before this fires.
     */
    fun reviewStreamPaths(contactId: String) {
        scope.launch {
            delay(REALTIME_STREAM_MS)
            if (!hasActiveStreams(contactId)) return@launch
            promoteStandbyForStreams(contactId)
            wakeMaintenance(contactId)
        }
    }

    private fun promoteStandbyForStreams(contactId: String) {
        var previous: PeerConnection? = null
        var promoted: PeerConnection? = null
        synchronized(sessionsLock) {
            val current = sessions[contactId]?.takeIf { it.isAlive() } ?: return
            val map = standbys[contactId] ?: return
            // With live streams, pick whichever warm path outranks the
            // active one by the transport hierarchy: LAN over Iroh over
            // Relay over Bluetooth, and routed paths always over Bluetooth.
            // A fresh direct path does not yet qualify to take streams back
            // from a working Relay path; it gets its own review once stable.
            val now = System.currentTimeMillis()
            val directBlocked = directPath.isBlocked(contactId)
            val best = map.values
                .filter { candidate ->
                    candidate.isAlive() &&
                        !(DirectPathPolicy.isDirect(candidate.transport) && directBlocked) &&
                        !DirectPathPolicy.shouldDeferPromotion(
                            candidate = candidate.transport,
                            candidateAgeMs = candidate.ageMs(now),
                            candidateLastInboundAgeMs = candidate.lastInboundAgeMs(now),
                            current = current.transport,
                            streamsActive = true,
                        )
                }
                .reduceOrNull { a, b ->
                    if (isBetterTransport(a.transport, b.transport, contactId)) a else b
                } ?: return
            if (!isBetterTransport(best.transport, current.transport, contactId)) return
            map.remove(best.transport)
            map[current.transport] = current
            sessions[contactId] = best
            previous = current
            promoted = best
        }
        val from = previous ?: return
        val to = promoted ?: return
        if (DirectPathPolicy.isDirect(to.transport)) directPath.recordStable(contactId)
        metrics.notePathChange(contactId, from.transport, to.transport)
        host.onLog(
            "session: $contactId moved to ${to.transport.label} for active streams",
        )
        host.onActiveConnectionChanged(contactId, from, to)
        maintainPaths(contactId)
        maybeUpgrade(to)
    }

    /**
     * A fresh direct link shadowed by a working Relay path is only promoted
     * after it has stayed alive for the stability window and kept receiving
     * authenticated traffic (keepalive replies count). This prevents a newly
     * dialled but silently dead direct path from pulling live streams off
     * Relay immediately after a failover.
     */
    private fun scheduleDirectStandbyReview(candidate: PeerConnection) {
        val contactId = candidate.contactId
        standbyReviewJobs.remove(contactId)?.cancel()
        val job = scope.launch(Dispatchers.IO) {
            try {
                while (candidate.isAlive()) {
                    val stillStandby = synchronized(sessionsLock) {
                        standbys[contactId]?.values?.any { it === candidate } == true
                    }
                    if (!stillStandby) return@launch
                    val now = System.currentTimeMillis()
                    val age = candidate.ageMs(now)
                    if (age >= DirectPathPolicy.STABILITY_MS &&
                        !directPath.isBlocked(contactId) &&
                        candidate.hasRecentInbound(DirectPathPolicy.RECENT_INBOUND_MS, now)
                    ) {
                        if (promoteStandby(contactId, candidate, "after stable direct check")) {
                            return@launch
                        }
                    }
                    if (age > DirectPathPolicy.STABILITY_MS +
                        DirectPathPolicy.MAX_BACKOFF_MS + 15_000L
                    ) {
                        return@launch
                    }
                    delay(DirectPathPolicy.REVIEW_POLL_MS)
                }
            } finally {
                coroutineContext[Job]?.let { standbyReviewJobs.remove(contactId, it) }
            }
        }
        standbyReviewJobs[contactId] = job
    }

    private fun promoteStandby(
        contactId: String,
        candidate: PeerConnection,
        reason: String,
    ): Boolean {
        var previous: PeerConnection? = null
        var promoted: PeerConnection? = null
        synchronized(sessionsLock) {
            val current = sessions[contactId]?.takeIf { it.isAlive() } ?: return false
            if (candidate === current || !candidate.isAlive()) return false
            val map = standbys[contactId] ?: return false
            if (map[candidate.transport] !== candidate) return false
            if (!isBetterTransport(candidate.transport, current.transport, contactId)) {
                return false
            }
            if (DirectPathPolicy.isDirect(candidate.transport) &&
                directPath.isBlocked(contactId)
            ) {
                return false
            }
            val now = System.currentTimeMillis()
            if (DirectPathPolicy.shouldDeferPromotion(
                    candidate = candidate.transport,
                    candidateAgeMs = candidate.ageMs(now),
                    candidateLastInboundAgeMs = candidate.lastInboundAgeMs(now),
                    current = current.transport,
                    streamsActive = hasActiveStreams(contactId),
                )
            ) {
                return false
            }
            map.remove(candidate.transport)
            map[current.transport] = current
            sessions[contactId] = candidate
            previous = current
            promoted = candidate
        }
        val from = previous ?: return false
        val to = promoted ?: return false
        if (DirectPathPolicy.isDirect(to.transport)) directPath.recordStable(contactId)
        metrics.notePathChange(contactId, from.transport, to.transport)
        host.onLog(
            "session: $contactId moved to ${to.transport.label} $reason",
        )
        host.onActiveConnectionChanged(contactId, from, to)
        maintainPaths(contactId)
        maybeUpgrade(to)
        return true
    }

    /** Clears direct-path failure history once an active link stays healthy. */
    private fun scheduleDirectStabilityMark(session: PeerConnection) {
        val contactId = session.contactId
        scope.launch(Dispatchers.IO) {
            while (session.isAlive()) {
                val known = synchronized(sessionsLock) {
                    sessions[contactId] === session ||
                        standbys[contactId]?.values?.any { it === session } == true
                }
                if (!known) return@launch
                val now = System.currentTimeMillis()
                val age = session.ageMs(now)
                if (age >= DirectPathPolicy.STABILITY_MS &&
                    session.hasRecentInbound(DirectPathPolicy.RECENT_INBOUND_MS, now)
                ) {
                    directPath.recordStable(contactId)
                    return@launch
                }
                if (age > DirectPathPolicy.STABILITY_MS + 15_000L) return@launch
                delay(DirectPathPolicy.REVIEW_POLL_MS)
            }
        }
    }

    /**
     * A Bluetooth connection is enough to start, but a shared LAN is faster
     * and cheaper. Both sides look for the same device on the local network
     * and dial it, because only one side may be able to reach the other
     * across routers. Simultaneous dials are harmless: [adopt] keeps the
     * connection initiated by the lower ContactID and closes the duplicate.
     */
    private fun maybeUpgrade(connection: PeerConnection) {
        // Wi-Fi is the best local path. Bluetooth, Wi-Fi Direct, iroh and
        // relay can all be improved, even while an app is streaming: the
        // stream layer rebinds across the switch and replays by offset.
        if (connection.transport == PeerTransport.WI_FI) return
        if (!upgrades.add(connection.contactId)) return
        scope.launch(Dispatchers.IO) {
            try {
                upgradePath(connection)
            } finally {
                upgrades.remove(connection.contactId)
            }
        }
    }

    /**
     * Local paths always beat internet paths. Between two local paths the
     * higher rank wins (Wi-Fi over Wi-Fi Direct over Bluetooth); between two
     * internet paths the lower rank wins (direct iroh over relay).
     *
     * Bluetooth Low Energy is a fine path for messages, but it cannot carry a
     * live call or a large transfer. While an application stream is open, an
     * internet path is allowed to supersede Bluetooth, so the stream moves off
     * the constrained link as soon as a routed path is available.
     */
    private fun isBetterTransport(
        candidate: PeerTransport,
        current: PeerTransport,
        contactId: String? = null,
    ): Boolean = shouldPreferTransport(
        candidate = candidate,
        current = current,
        streamsActive = contactId != null && hasActiveStreams(contactId),
    )

    private suspend fun upgradePath(initial: PeerConnection) = coroutineScope {
        val contactId = initial.contactId
        // Wi-Fi Aware setup takes seconds, so let it form in parallel with the
        // mDNS probes instead of making the LAN upgrade wait for it.
        val aware = launch { awareUpgrade(contactId) }
        try {
            lanUpgrade(initial)
        } finally {
            aware.cancel()
        }
    }

    private suspend fun lanUpgrade(initial: PeerConnection) {
        val contactId = initial.contactId
        var current = initial
        var waitMs = 750L
        var probes = 0
        while (true) {
            // Sleep in short steps so a network that just came up is probed
            // within a second or two instead of after the full backoff.
            val epoch = networkEpoch
            var remaining = waitMs
            while (remaining > 0) {
                val step = minOf(remaining, 500L)
                delay(step)
                remaining -= step
                if (networkEpoch != epoch) {
                    waitMs = 750L
                    probes = 0
                    break
                }
            }
            // The path may have been replaced while this loop slept or dialed.
            // Follow the session that is actually current instead of giving up
            // and leaving the device stuck on a slower path.
            val active = sessions[contactId]?.takeIf { it.isAlive() }
            if (active == null) {
                if (stopped || devices.get(contactId) == null) return
                // A failover can briefly empty the map between removing the
                // dead link and promoting a warm backup. Keep watching.
                waitMs = 500L
                continue
            }
            if (active.transport == PeerTransport.WI_FI) return
            if (active !== current) {
                current = active
                waitMs = 750L
                probes = 0
            }
            waitMs = (waitMs * 2).coerceAtMost(
                if (isInteractive()) 15_000L else 5 * 60_000L,
            )
            val device = devices.get(contactId) ?: return

            // The probe returns at the first answer. Keep every address heard
            // for this device (both families, shared LAN and P2P) so a stale
            // or link-local address cannot hide the usable one.
            runCatching { discovery.probe(2_000, contactId) }
            val endpoints = LinkedHashMap<String, Endpoint>()
            discovery.known()
                .filter {
                    it.contactId == contactId && it.endpoint.port > 0 &&
                        endpointAllowed(it.endpoint)
                }
                .forEach { endpoints[it.endpoint.label()] = it.endpoint }
            discovery.returnEndpoints(contactId)
                .filter(::endpointAllowed)
                .forEach { endpoints[it.label()] = it }
            probes++

            for (endpoint in endpoints.values.sortedWith(endpointOrder())) {
                if (!current.isAlive() || sessions[contactId] !== current) break
                val foundKind = if (WifiP2pTransport.isP2pRemote(endpoint.host)) {
                    PeerTransport.WIFI_DIRECT
                } else {
                    PeerTransport.WI_FI
                }
                if (!isBetterTransport(foundKind, current.transport, contactId)) continue
                devices.updateEndpoint(contactId, endpoint)
                host.onLog(
                    "upgrade: ${device.displayName} found on " +
                        "${foundKind.label} at ${endpoint.host}",
                )
                try {
                    val upgraded = dialAndHandshake(device, endpoint)
                    if (isBetterTransport(upgraded.transport, current.transport, contactId) &&
                        sessions[contactId] === upgraded
                    ) {
                        host.onLog(
                            "upgrade: ${device.displayName} switched to " +
                                upgraded.transport.label,
                        )
                        return
                    }
                } catch (rejected: HandshakeRejected) {
                    handleHandshakeRejection(device, rejected)
                    return
                } catch (error: Exception) {
                    host.onLog(
                        "upgrade: ${device.displayName} ${foundKind.label} attempt failed: " +
                            error.message,
                    )
                }
            }

            if (probes == 1) {
                host.onLog("upgrade: ${device.displayName} not on Wi-Fi yet; will keep checking")
            }

            // No shared LAN answered. A Bluetooth link proves the peer is
            // nearby, so Wi-Fi Direct can still give a faster path. Both
            // sides must have the P2P interface up: the old code started it
            // only on the dialing side, so the other phone was invisible and
            // every attempt failed. The cooldown keeps a rejected system
            // prompt from turning into a dialog every second.
            val now = System.currentTimeMillis()
            // Any internet or Bluetooth link can be upgraded to a nearby
            // P2P Wi-Fi path, not just one that already saw the peer over
            // Bluetooth. A relay or direct Iroh peer that happens to be in
            // the same room should still move onto Wi-Fi Direct.
            // Only a peer with a nearby signal should trigger Wi-Fi Direct.
            // Treating every internet session as nearby made an away peer
            // start P2P discovery and show system prompts on every tick.
            val nearby = current.transport == PeerTransport.BLUETOOTH ||
                ble.freshest(
                    BleTransport.tagFor(device.publicKey),
                    BLE_FRESHNESS_MS,
                ) != null
            if (nearby && options().wifi && options().wifiDirect &&
                isBetterTransport(PeerTransport.WIFI_DIRECT, current.transport, contactId) &&
                isInteractive() && discoverable()
            ) {
                ensureWifiDirectStarted(device.displayName)
                if (now >= (p2pCooldownUntil[contactId] ?: 0L)) {
                    host.onLog("upgrade: ${device.displayName} trying Wi-Fi Direct")
                    val direct = try {
                        dialWifiDirect(device)
                    } catch (rejected: HandshakeRejected) {
                        handleHandshakeRejection(device, rejected)
                        return
                    } catch (_: Exception) {
                        null
                    }
                    if (direct != null) {
                        p2pCooldownUntil.remove(contactId)
                        if (direct.isAlive() && sessions[contactId] === direct &&
                            isBetterTransport(direct.transport, current.transport, contactId)
                        ) {
                            host.onLog(
                                "upgrade: ${device.displayName} switched to " +
                                    direct.transport.label,
                            )
                            // Keep looking: a shared Wi-Fi network still
                            // outranks Wi-Fi Direct, so this session is not
                            // final. Reset the probe backoff and continue.
                            waitMs = 750L
                            probes = 0
                            continue
                        }
                    } else {
                        p2pCooldownUntil[contactId] =
                            System.currentTimeMillis() + P2P_UPGRADE_RETRY_COOLDOWN_MS
                    }
                }
            }
        }
    }

    /**
     * Wi-Fi Aware is silent on both phones, so it is safe to look for it
     * while a slower path carries the session. It beats Bluetooth and any
     * internet path, and is tried before Wi-Fi Direct, whose system
     * invitation we only want to show when nothing else works.
     */
    private suspend fun awareUpgrade(contactId: String) {
        // Wi-Fi Direct is the preferred nearby path when it is enabled; the
        // two radios cannot stay up together on these phones.
        if (options().wifiDirect && wifiDirect.supported()) return
        if (!wifiAware.supported()) return
        var backoffMs = AWARE_BACKOFF_MIN_MS
        var failures = 0
        while (true) {
            val active = sessions[contactId]?.takeIf { it.isAlive() }
            if (active == null) {
                if (stopped || devices.get(contactId) == null) return
                // Failover can briefly leave no active session; wait for the
                // replacement instead of abandoning the Wi-Fi Aware probe.
                delay(2_000L)
                continue
            }
            if (active.transport != PeerTransport.BLUETOOTH && !active.transport.internet) {
                return
            }
            if (!options().wifi || !options().wifiAware) return
            if (!isInteractive()) {
                // NAN setup is radio-heavy; there is no one waiting on a
                // screen-off upgrade. Resume within a minute of waking.
                delay(60_000L)
                continue
            }
            val device = devices.get(contactId) ?: return
            val aware = try {
                dialWifiAware(device)
            } catch (rejected: HandshakeRejected) {
                handleHandshakeRejection(device, rejected)
                return
            } catch (_: Exception) {
                null
            }
            if (aware != null) {
                host.onLog("upgrade: ${device.displayName} found on Wi-Fi Aware")
                return
            }
            failures++
            if (failures == 1) {
                host.onLog(
                    "upgrade: ${device.displayName} not on Wi-Fi Aware; will keep checking",
                )
            }
            delay(backoffMs)
            backoffMs = (backoffMs * 2).coerceAtMost(AWARE_BACKOFF_MAX_MS)
        }
    }

    override fun onIncomingStream(
        connection: PeerConnection,
        remoteStreamId: Int,
        appId: String,
        port: Int,
        token: Long,
    ): Boolean {
        val device = devices.get(connection.contactId)
        if (device == null || !device.approved || device.blocked) {
            host.onLog("stream: rejected ${connection.contactId}/$appId:$port (not approved)")
            return false
        }
        return host.onIncomingStream(connection, remoteStreamId, appId, port, token)
    }

    override fun onStreamData(
        connection: PeerConnection,
        remoteStreamId: Int,
        offset: Long,
        data: ByteArray,
    ) = host.onStreamData(connection, remoteStreamId, offset, data)

    override fun onStreamAck(
        connection: PeerConnection,
        remoteStreamId: Int,
        offset: Long,
    ) = host.onStreamAck(connection, remoteStreamId, offset)

    override fun onStreamFin(connection: PeerConnection, remoteStreamId: Int) =
        host.onStreamFin(connection, remoteStreamId)

    override fun onStreamReset(connection: PeerConnection, remoteStreamId: Int, reason: String?) =
        host.onStreamReset(connection, remoteStreamId, reason)

    override fun onAvailability(contactId: String, apps: List<String>) {
        val device = devices.get(contactId)
        if (device == null || !device.approved || device.blocked) return
        host.onAvailability(contactId, apps)
    }

    override fun onContactChallenge(connection: PeerConnection, payload: ByteArray) {
        val device = devices.get(connection.contactId)
        if (device == null || device.approved || !device.pendingOutgoing) return
        val now = System.currentTimeMillis()
        if (now - connection.lastChallengeSolvedAtEpochMs < CHALLENGE_COOLDOWN_MS) return
        connection.lastChallengeSolvedAtEpochMs = now
        if (payload.size < 1 + ProofOfWork.NONCE_SIZE) {
            connection.close("malformed challenge")
            return
        }
        val difficulty = payload[0].toInt() and 0xff
        if (difficulty !in 1..ProofOfWork.MAX_DIFFICULTY) {
            connection.close("unsupported challenge")
            return
        }
        val nonce = payload.copyOfRange(1, payload.size)
        val counter = ProofOfWork.solve(nonce, difficulty)
        if (counter == null) {
            connection.close("could not solve challenge")
            return
        }
        val drop = connection.contactId in dropOffers
        connection.sendContactRequest(
            if (drop) localDropName() else localDisplayName(),
            counter,
            localDeviceKind(),
            attempt = device.requestAttempt,
            drop = drop,
        )
        host.onLog("device: solved proof for ${connection.contactId}")
    }

    override fun onContactRequest(connection: PeerConnection, payload: ByteArray) {
        if (payload.size > MAX_REQUEST_BYTES) {
            connection.close("request too large")
            return
        }
        val json = runCatching { JSONObject(payload.toString(Charsets.UTF_8)) }.getOrNull()
        if (json == null) {
            connection.close("malformed request")
            return
        }
        val name = json.optString("name").trim().take(64).ifBlank { "Mithaq peer" }
        val deviceKind = json.optString("kind").trim().take(24)
        val attempt = json.optLong("attempt", 0L)
        val counter = if (json.has("counter")) json.optLong("counter") else null
        val dropOffer = json.has("drop")
        // MithaqDrop consent lives on the receiving side: an offer is only
        // admitted while this device has MithaqDrop on. A normal request is
        // unaffected.
        if (dropOffer && !dropEnabled()) {
            host.onLog("device: ignored MithaqDrop offer from ${connection.contactId}")
            connection.close("MithaqDrop is off")
            return
        }
        // The proof-of-work answer is a second request on the same connection,
        // so the per-connection cooldown applies only to fresh requests.
        if (counter == null) {
            val now = System.currentTimeMillis()
            if (now - connection.lastContactRequestAtEpochMs < REQUEST_COOLDOWN_MS) return
            connection.lastContactRequestAtEpochMs = now
        }
        val contactId = connection.contactId
        val existing = devices.get(contactId)
        if (deviceKind.isNotBlank()) devices.setDeviceKind(contactId, deviceKind)

        val declined = recentDeclines[contactId]
        if (declined != null &&
            System.currentTimeMillis() - declined.atEpochMs < DECLINE_GRACE_MS &&
            attempt <= declined.attempt
        ) {
            // Retries of the attempt the user just declined must not turn into
            // a fresh pending request. A newer attempt (Request again) gets a
            // new popup instead.
            connection.sendContactResponse(
                approved = false,
                pending = false,
                attempt = attempt,
            )
            host.onLog("device: repeated request from $contactId right after a decline")
            scheduleClose(connection, "request declined")
            return
        }
        declined?.let { recentDeclines.remove(contactId, it) }

        if (existing?.pendingIncoming == true) {
            // The peer may have started a newer attempt while this request was
            // still pending. Remember it so a later decline matches the
            // attempt the sender currently holds.
            if (attempt > existing.requestAttempt) {
                devices.noteRequestAttempt(contactId, attempt)
            }
            connection.sendContactResponse(
                approved = false,
                pending = true,
                attempt = attempt,
            )
            host.onLog("device: ${existing.displayName} is already waiting for approval")
            scheduleClose(connection, "request pending approval")
            return
        }
        if (existing?.blocked == true) {
            connection.sendContactResponse(approved = false, pending = false, attempt = attempt)
            host.onLog("device: denied blocked request from $contactId")
            scheduleClose(connection, "request blocked")
            return
        }
        // The peer removed us earlier, so this identity is already saved and
        // was already trusted. Adding us back does not need a second approval.
        if (existing?.removedByPeer == true) {
            pendingIroh.remove(contactId)?.let { devices.setIroh(contactId, it) }
            recentDeclines.remove(contactId)
            devices.approve(contactId)
            host.onContactDecision(contactId, true)
            connection.sendContactResponse(approved = true, pending = false, attempt = attempt)
            runCatching { connection.sendAvailability(localApps()) }
            host.onLog(
                "device: ${existing.displayName} added us again; " +
                    "already saved, approved without asking",
            )
            return
        }
        if (existing?.approved == true) {
            pendingIroh.remove(contactId)?.let { devices.setIroh(contactId, it) }
            connection.sendContactResponse(approved = true, pending = false, attempt = attempt)
            host.onLog("device: ${existing.displayName} is already approved")
            return
        }

        val pending = pendingIncomingCount()
        if (existing == null) {
            if (counter == null) {
                // A removed peer may ask again immediately instead of waiting
                // out a cooldown set by the attempt that was silently dropped.
                // Only check here: the budget is consumed once the proof
                // arrives, so a connection that dies mid-challenge does not
                // lock the requester out.
                val ignoreCooldown = devices.isRemoved(contactId)
                when (val decision = requestGuard.check(
                    contactId,
                    connection.endpoint.host,
                    pending,
                    ignoreCooldown,
                )) {
                    RequestGuard.Decision.ACCEPT -> {
                        val nonce = ProofOfWork.newNonce()
                        connection.challengeNonce = nonce
                        connection.challengeDifficulty = ProofOfWork.DEFAULT_DIFFICULTY
                        connection.challengeIssuedAtEpochMs = System.currentTimeMillis()
                        connection.sendContactChallenge(nonce, ProofOfWork.DEFAULT_DIFFICULTY)
                        host.onLog("device: challenge issued to $contactId")
                    }
                    else -> {
                        host.onLog("device: request from $contactId rejected ($decision)")
                        connection.close("request refused")
                    }
                }
                return
            }
            val nonce = connection.challengeNonce
            val difficulty = connection.challengeDifficulty
            val issued = connection.challengeIssuedAtEpochMs
            if (nonce == null || issued <= 0L ||
                System.currentTimeMillis() - issued > CONTACT_CHALLENGE_TIMEOUT_MS ||
                !ProofOfWork.verify(nonce, difficulty, counter)
            ) {
                host.onLog("device: invalid proof from $contactId")
                connection.close("invalid proof")
                return
            }
            connection.challengeNonce = null
            connection.challengeIssuedAtEpochMs = 0L
            // The proof is in, so this is a real request: charge it to the
            // identity and host budgets now.
            when (val decision = requestGuard.admit(
                contactId,
                connection.endpoint.host,
                pendingIncomingCount(),
                devices.isRemoved(contactId),
            )) {
                RequestGuard.Decision.ACCEPT -> Unit
                else -> {
                    host.onLog("device: request from $contactId rejected ($decision)")
                    connection.close("request refused")
                    return
                }
            }
        } else {
            // A saved peer may ask again right after a decline. Its identity
            // is already authenticated, so the identity cooldown would only
            // silently swallow the retry the user asked for.
            when (val decision = requestGuard.admit(
                contactId,
                connection.endpoint.host,
                pending,
                ignoreCooldown = true,
            )) {
                RequestGuard.Decision.ACCEPT -> Unit
                else -> {
                    host.onLog("device: request from $contactId rejected ($decision)")
                    connection.close("request refused")
                    return
                }
            }
        }

        if (pendingIncomingCount() >= requestGuard.pendingLimit()) {
            host.onLog("device: pending request queue is full; dropped $contactId")
            connection.close("request queue full")
            return
        }
        // Remember the offer before the pending device, so the first
        // snapshot that the request popup sees already knows it is a drop.
        if (dropOffer) host.onDropOffer(contactId)
        val added = devices.addPendingIncoming(
            contactId = contactId,
            displayName = name,
            publicKey = connection.remotePublicKey,
            endpoint = connection.endpoint,
            transport = connection.transport.label,
            deviceKind = deviceKind,
            attempt = attempt,
            signingKey = connection.remoteSigningKey,
        )
        if (added == null) {
            host.onLog("device: could not store request from $contactId")
            connection.close("invalid request")
            return
        }
        pendingIroh.remove(contactId)?.let { devices.setIroh(contactId, it) }
        if (added.approved) {
            connection.sendContactResponse(approved = true, pending = false, attempt = attempt)
            return
        }
        host.onContactRequested(added.contactId, added.displayName, dropOffer)
        connection.sendContactResponse(approved = false, pending = true, attempt = attempt)
        host.onLog("device: request from ${added.displayName} awaiting approval")
        scheduleClose(connection, "request pending approval")
    }

    override fun onContactRemoved(contactId: String) {
        host.onContactRemoved(contactId)
    }

    override fun onContactResponse(connection: PeerConnection, payload: ByteArray) {
        if (payload.size > MAX_REQUEST_BYTES) return
        val json = runCatching { JSONObject(payload.toString(Charsets.UTF_8)) }.getOrNull() ?: return
        val approved = json.optBoolean("approved", false)
        val pending = json.optBoolean("pending", false)
        val attempt = json.optLong("attempt", 0L)
        val device = devices.get(connection.contactId) ?: return
        // A response to an attempt we already replaced (the user tapped
        // "Request again" meanwhile) must not undo the newer state.
        if (attempt > 0L && attempt < device.requestAttempt) return
        when {
            pending -> {
                devices.markPendingOutgoing(connection.contactId)
                host.onLog("device: ${device.displayName} has not answered the request yet")
            }
            approved -> {
                dropOffers.remove(connection.contactId)
                if (device.blocked) return
                if (device.approved) return
                pendingIroh.remove(connection.contactId)?.let {
                    devices.setIroh(connection.contactId, it)
                }
                devices.approve(connection.contactId)
                devices.markConnected(connection.contactId)
                host.onContactDecision(connection.contactId, true)
                host.onLog("device: ${device.displayName} allowed the connection")
                connection.sendAvailability(localApps())
            }
            else -> {
                // A decline is not a block: keep the device saved and let the
                // user request again without unblocking anything.
                dropOffers.remove(connection.contactId)
                devices.markRejected(connection.contactId)
                host.onContactDecision(connection.contactId, false)
                host.onLog("device: ${device.displayName} declined the connection")
                scheduleClose(connection, "request declined")
            }
        }
    }

    override fun onEndpointInfo(connection: PeerConnection, payload: ByteArray) {
        if (payload.size > MAX_ENDPOINT_BYTES) return
        val ticket = payload.toString(Charsets.UTF_8).trim()
        if (!ticket.startsWith("{")) return
        val device = devices.get(connection.contactId)
        if (device == null) {
            pendingIroh[connection.contactId] = ticket
        } else {
            val changed = device.irohTicket != ticket
            devices.setIroh(connection.contactId, ticket)
            if (changed) {
                val tcp = com.iamfaizankhalid.mithaq.core.net.TcpFallback.endpoints(ticket)
                if (tcp.isNotEmpty()) {
                    host.onLog(
                        "endpoint: ${device.displayName} offers ${tcp.size} public TCP " +
                            if (tcp.size == 1) "address" else "addresses",
                    )
                }
            }
            // A relay session is often established before the peer's fresh
            // direct addresses are known. Now that they are, try a direct
            // iroh link and promote it over the relay if it succeeds.
            wakeMaintenance(connection.contactId)
        }
    }

    /**
     * Tells the peer that this device was removed locally. The peer keeps the
     * record as "not added" and stops sharing apps, so both sides agree
     * without either side dropping the identity from its book.
     */
    fun sendContactRemoved(contactId: String) {
        val device = devices.get(contactId) ?: return
        // A live link can look open locally while the peer has already gone,
        // and the removal is about to close every link. A fresh dial gives the
        // notice its own path instead of racing the teardown.
        scope.launch(Dispatchers.IO) {
            runCatching { connect(device) }
                .onSuccess { session ->
                    val sent = runCatching { session.sendContactRemoved() }.getOrDefault(false)
                    host.onLog(
                        if (sent) "device: told ${device.displayName} about removal"
                        else "device: removal notice to ${device.displayName} was not delivered",
                    )
                    // Let the peer read the frame before this short-lived
                    // connection is closed.
                    kotlinx.coroutines.delay(500)
                    session.close("removal notice sent")
                }
                .onFailure {
                    host.onLog("device: could not tell ${device.displayName} about removal: ${it.message}")
                }
        }
    }

    /** Called when the user allows, rejects, or blocks a pending request. */
    fun sendContactDecision(contactId: String, approved: Boolean) {
        val attempt = devices.get(contactId)?.requestAttempt ?: 0L
        if (approved) {
            recentDeclines.remove(contactId)
        } else {
            recentDeclines[contactId] = Decline(attempt, System.currentTimeMillis())
        }
        scope.launch(Dispatchers.IO) {
            val session = sessions[contactId]?.takeIf { it.isAlive() }
            if (session != null) {
                session.sendContactResponse(approved, pending = false, attempt = attempt)
                if (approved) {
                    devices.markConnected(contactId)
                    session.sendAvailability(localApps())
                } else {
                    scheduleClose(session, "request denied")
                }
                return@launch
            }
            if (approved) {
                runCatching { ensureConnection(contactId, force = true) }
                    .onSuccess { it.sendContactResponse(true, pending = false, attempt = attempt) }
                    .onFailure {
                        host.onLog("device: approval stored; $contactId is offline: ${it.message}")
                    }
            } else {
                // Tell the requester even though the device may be blocked.
                runCatching {
                    ensureConnection(
                        contactId,
                        allowUnapproved = true,
                        ignoreBlocked = true,
                        force = true,
                    )
                }.onSuccess {
                    it.sendContactResponse(false, pending = false, attempt = attempt)
                    scheduleClose(it, "request denied")
                }.onFailure {
                    host.onLog("device: could not deliver denial to $contactId: ${it.message}")
                }
            }
        }
    }

    private fun pendingIncomingCount(): Int = devices.all().count { it.pendingIncoming }

    private fun scheduleClose(connection: PeerConnection, reason: String) {
        scope.launch {
            delay(300)
            // The user may have approved the request in the meantime; keep the
            // session instead of closing a connection that is now allowed.
            if (devices.get(connection.contactId)?.approved != true) {
                connection.close(reason)
            }
        }
    }

    override fun onConnectionClosed(connection: PeerConnection, reason: String) {
        var wasActive = false
        var promoted: PeerConnection? = null
        synchronized(sessionsLock) {
            if (sessions[connection.contactId] === connection) {
                sessions.remove(connection.contactId)
                wasActive = true
                // A failed direct path with live streams hands them to the
                // warm Relay link instead of another unproven direct link.
                // Relay is slower but keeps the stream alive while direct
                // retries cool down and prove themselves as standby.
                val preferRelay = DirectPathPolicy.shouldPromoteRelayAfterFailure(
                    failedTransport = connection.transport,
                    reason = reason,
                    streamsActive = hasActiveStreams(connection.contactId),
                )
                // A warm backup is already authenticated, so failover does not
                // wait for discovery, a handshake, or a new relay dial.
                promoted = takeBestStandbyLocked(connection.contactId, preferRelay)
                if (promoted != null) {
                    sessions[connection.contactId] = promoted
                }
            } else {
                standbys[connection.contactId]?.let { map ->
                    map.entries
                        .filter { it.value === connection }
                        .map { it.key }
                        .forEach { map.remove(it) }
                    if (map.isEmpty()) standbys.remove(connection.contactId)
                }
            }
        }
        if (DirectPathPolicy.isDirect(connection.transport) &&
            DirectPathPolicy.isFailureReason(reason)
        ) {
            val backoff = directPath.recordFailure(connection.contactId)
            host.onLog(
                "path: ${connection.transport.label} failed for " +
                    "${connection.contactId} ($reason); direct retry in " +
                    "${(backoff / 1_000L).coerceAtLeast(1L)}s",
            )
        }
        // The stream layer only detaches streams attached to this exact link.
        // A backup that carried no streams is a no-op; a promoted link is
        // found immediately by the rebind loop.
        host.onConnectionClosed(connection, reason)
        if (connection.transport == PeerTransport.WIFI_DIRECT) {
            // A P2P group outlives its client: when the link dies the phone
            // stays group owner and the framework then rejects a new group
            // ("group did not form"). Release it once no P2P link is left.
            val p2pAlive = allSessions().any {
                it.transport == PeerTransport.WIFI_DIRECT && it.isAlive()
            }
            if (!p2pAlive) wifiDirect.releaseGroup("P2P link closed")
        }
        if (wasActive) {
            val replacement = promoted
            if (replacement != null) {
                metrics.noteFailover(
                    connection.contactId,
                    connection.transport,
                    replacement.transport,
                )
                host.onLog(
                    "session: ${connection.contactId} failed over to " +
                        replacement.transport.label,
                )
                setReachability(connection.contactId, Reachability.REACHABLE)
                maintainPaths(connection.contactId)
                maybeUpgrade(replacement)
            } else if (!stopped) {
                // Both the active link and every backup are gone. This happens
                // when Wi-Fi disappears while the only standby was a direct
                // iroh path over that same Wi-Fi. Keep redialling in the
                // background so the device recovers over mobile data/relay
                // without an app having to ask again.
                val device = devices.get(connection.contactId)
                if (device != null && device.approved && !device.blocked &&
                    !device.keyMismatch
                ) {
                    scheduleReconnect(connection.contactId)
                } else if (device != null && !device.approved) {
                    // A request link closes right after the handshake; it does
                    // not mean the device is still connected.
                    setReachability(connection.contactId, Reachability.UNREACHABLE)
                }
            }
        }
        host.onLog("session: ${connection.contactId} closed ($reason)")
    }

    /**
     * Retries a dropped device for a short window. New networks often need a
     * moment to become the default route, so the first attempt is immediate
     * and the rest back off. Manual disconnects never reach this path because
     * they remove the session before closing it.
     */
    private fun scheduleReconnect(contactId: String) {
        if (stopped) return
        if (reconnectJobs[contactId]?.isActive == true) return
        val job = scope.launch(Dispatchers.IO) {
            var waitMs = 1_000L
            try {
                repeat(7) {
                    if (stopped) return@launch
                    val device = devices.get(contactId) ?: return@launch
                    if (!device.approved || device.blocked || device.keyMismatch) {
                        return@launch
                    }
                    if (sessions[contactId]?.isAlive() == true) return@launch
                    val connected = runCatching {
                        ensureConnection(contactId, force = true)
                    }.isSuccess
                    if (connected) return@launch
                    delay(waitMs)
                    waitMs = (waitMs * 2).coerceAtMost(30_000L)
                }
            } finally {
                val self = coroutineContext[Job]
                reconnectJobs.computeIfPresent(contactId) { _, running ->
                    if (running === self) null else running
                }
            }
        }
        reconnectJobs[contactId] = job
    }

    /** A radio that a path depends on went away; drop those paths now. */
    fun onWifiLost() {
        closeSessionsOn { it.transport == PeerTransport.WI_FI || it.transport == PeerTransport.WIFI_DIRECT }
        // The P2P channel dies with the radio. Clear it now so turning Wi-Fi
        // back on starts a fresh channel instead of reusing a dead one.
        wifiDirect.stop()
        // A failure from before the radio restarted says nothing about the
        // new link, so let the next upgrade attempt run immediately.
        p2pCooldownUntil.clear()
    }

    fun onBluetoothLost() {
        closeSessionsOn { it.transport == PeerTransport.BLUETOOTH }
    }

    /**
     * The device has no usable internet route (mobile data and Wi-Fi are both
     * gone, or the default network lost its internet capability). Iroh and
     * relay sessions cannot recover from that; close them now so a live call
     * fails over to a local path or the app can reconnect, instead of waiting
     * for the keepalive timeout.
     */
    fun onInternetLost() {
        closeSessionsOn { it.transport.internet }
    }

    @Volatile
    private var networkEpoch = 0L

    /**
     * Drops failure pacing and in-flight dials from the previous network.
     * Their errors say nothing about the network that just came up.
     */
    private fun resetNetworkHealth() {
        p2pCooldownUntil.clear()
        directPath.clear()
        reachabilityBackoff.resetAll()
        synchronized(reachabilityLock) {
            val jobs = reachabilityJobs.values.toList()
            reachabilityJobs.clear()
            jobs.forEach { it.cancel() }
        }
        val attempts = synchronized(sessionsLock) {
            val current = connecting.values.toList()
            connecting.clear()
            current
        }
        attempts.forEach { it.cancel() }
        val reconnects = reconnectJobs.values.toList()
        reconnectJobs.clear()
        reconnects.forEach { it.cancel() }
        networkEpoch++
        // mDNS sockets join the interfaces that existed at startup. Join the
        // one that just came up so discovery works without a restart.
        runCatching { discovery.refreshInterfaces() }
    }

    override fun onNetworkAvailable() {
        resetNetworkHealth()
        host.onNetworkAvailable()
        // Look for a better path now instead of waiting for the periodic
        // upgrade tick, and fill any missing relay/Bluetooth backup.
        sessions.values.filter { it.isAlive() }.forEach { maybeUpgrade(it) }
        sessions.keys.toList().forEach { wakeMaintenance(it) }
    }

    /**
     * Releases internet sessions before the iroh endpoint is torn down.
     * Connections still holding the old endpoint prevent its UDP socket from
     * being released, which would force the rebound endpoint onto a random
     * port and make every peer's stored ticket stale.
     */
    fun prepareForIrohRebind() {
        if (stopped) return
        resetNetworkHealth()
        closeSessionsOn { it.transport.internet }
    }

    /**
     * Called after the iroh endpoint has been recreated for a new default
     * network. Connections held by the old endpoint can no longer carry data,
     * so close them now and let the stream/request layer redial immediately.
     */
    fun onIrohRebound() {
        if (stopped) return
        resetNetworkHealth()
        closeSessionsOn { it.transport.internet }
        host.onNetworkAvailable()
        sessions.values.filter { it.isAlive() }.forEach { maybeUpgrade(it) }
        sessions.keys.toList().forEach { wakeMaintenance(it) }
        broadcastEndpointInfo()
    }

    private fun closeSessionsOn(predicate: (PeerConnection) -> Boolean) {
        val targets = mutableListOf<PeerConnection>()
        allSessions().filterTo(targets, predicate)
        standbys.values.forEach { map -> map.values.filterTo(targets, predicate) }
        targets.distinct().forEach { it.close("transport unavailable") }
    }

    override fun onReachability(contactId: String, code: Int) = host.onReachability(contactId, code)
    override fun onLog(message: String) = host.onLog(message)
    override fun isStreamActive(contactId: String): Boolean = hasActiveStreams(contactId)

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

    companion object {
        private val MAC = Regex("^([0-9A-Fa-f]{2}:){5}[0-9A-Fa-f]{2}$")
        private val BT_MAGIC = "MTHQ-BT1".toByteArray(Charsets.US_ASCII)
        private const val MAX_ENDPOINT_BYTES = 4 * 1024
        private const val TCP_FALLBACK_DELAY_MS = 2_500L
        private const val MAX_INBOUND_HANDSHAKES = 6
        private const val MAX_INBOUND_PER_HOST = 3
        private const val CONTACT_REQUEST_TIMEOUT_MS = 12_000L
        private const val CONTACT_CHALLENGE_TIMEOUT_MS = 10_000L
        private const val CHALLENGE_COOLDOWN_MS = 10_000L
        private const val REQUEST_COOLDOWN_MS = 1_000L
        private const val DECLINE_GRACE_MS = 20_000L
        private const val MAX_REQUEST_BYTES = 4 * 1024
        private const val BLE_DISCOVERY_WAIT_MS = 9_000L
        // Long enough for one full multi-path attempt to finish (LAN + BLE +
        // two iroh dials) before another may start. Apps may poll as fast as
        // they like; this is the floor Mithaq enforces itself.
        // Hard cap for one full dial. Without it a stalled transport can hold
        // the device in "Connecting…" far longer than a caller waits.
        private const val CONNECT_ATTEMPT_TIMEOUT_MS = 45_000L
        private const val IROH_DIAL_BACKOFF_MS = 1_500L
        private const val IROH_DIAL_TIMEOUT_MS = 12_000L
        private const val IROH_DIRECT_UPGRADE_WAIT_MS = 12_000L
        private const val IROH_FALLBACK_RELAY_TIMEOUT_MS = 8_000L
        private const val IROH_TICKET_BUDGET_MS = 30_000L
        private const val FRESH_RECORD_BUDGET_MS = 26_000L
        private const val DIRECT_UPGRADE_MAX_BACKOFF_MS = 5 * 60_000L
        private const val MIN_FALLBACK_RELAY_MS = 2_000L
        private const val ENDPOINT_REFRESH_DELAY_MS = 1_500L
        private const val TCP_REFRESH_WAIT_MS = 8_000L
        private const val LOCAL_PREFERENCE_MS = 1_500L
        private const val REALTIME_STREAM_MS = 1_500L
        private const val BLE_FRESHNESS_MS = 15_000L
        private const val P2P_PASSIVE_WAIT_MS = 5_000L
        private const val P2P_RETRY_COOLDOWN_MS = 5 * 60_000L
        // An upgrade that finds no peer retries sooner than a rejected system
        // prompt, but never on every loop tick. The transport itself backs off
        // after a refusal, so this only needs to stop rapid re-dials.
        private const val P2P_UPGRADE_RETRY_COOLDOWN_MS = 30_000L
        // The two phones start their upgrade loops at slightly different
        // times, and the first pass may include the one-time system approval
        // dialog. A short window made them miss each other by a second.
        private const val P2P_DISCOVER_WAIT_MS = 30_000L
        private const val P2P_GROUP_WAIT_MS = 20_000L
        private const val P2P_INBOUND_WAIT_MS = 8_000L
        private const val NAN_DISCOVERY_WAIT_MS = 7_000L
        private const val NAN_PASSIVE_WAIT_MS = 4_000L
        private const val NAN_DIAL_WAIT_MS = 12_000L
        private const val AWARE_BACKOFF_MIN_MS = 60_000L
        private const val AWARE_BACKOFF_MAX_MS = 10 * 60_000L
    }
}

/**
 * Chooses between two live paths for the same device by speed and capacity,
 * not just by local-versus-internet:
 *
 *   Wi-Fi > Wi-Fi Aware > Wi-Fi Direct > Iroh P2P > TCP > Relay/Bluetooth
 *
 * Bluetooth is a fine path for messages, but it cannot carry a live call or
 * a large transfer. A direct Iroh path always outranks Bluetooth. Relay and
 * Bluetooth trade places with traffic: when no application stream is active,
 * the local Bluetooth link is preferred over spending relay bandwidth; while
 * a stream is open, a routed path supersedes Bluetooth and Bluetooth must
 * never supersede an active internet path. Every LAN path outranks every
 * internet path, so a call on Iroh or Relay keeps looking for Wi-Fi, Wi-Fi
 * Direct or Wi-Fi Aware.
 */
internal fun shouldPreferTransport(
    candidate: PeerTransport,
    current: PeerTransport,
    streamsActive: Boolean,
): Boolean = transportWeight(candidate, streamsActive) >
    transportWeight(current, streamsActive)

private fun transportWeight(transport: PeerTransport, streamsActive: Boolean): Int =
    when (transport) {
        PeerTransport.WI_FI -> 70
        PeerTransport.WIFI_AWARE -> 60
        PeerTransport.WIFI_DIRECT -> 50
        PeerTransport.IROH -> 40
        PeerTransport.TCP -> 30
        PeerTransport.RELAY -> if (streamsActive) 25 else 10
        PeerTransport.BLUETOOTH -> if (streamsActive) 15 else 20
    }
