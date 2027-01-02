package com.iamfaizankhalid.mithaq.core

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.ApplicationInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import com.iamfaizankhalid.mithaq.core.util.B64 as Base64
import com.iamfaizankhalid.mithaq.core.contacts.AddDeviceResult
import com.iamfaizankhalid.mithaq.core.contacts.AddNearbyDeviceResult
import com.iamfaizankhalid.mithaq.core.contacts.Device
import com.iamfaizankhalid.mithaq.core.contacts.DeviceAddOutcome
import com.iamfaizankhalid.mithaq.core.contacts.DeviceStore
import com.iamfaizankhalid.mithaq.core.contacts.Endpoint
import com.iamfaizankhalid.mithaq.core.contacts.InviteCode
import com.iamfaizankhalid.mithaq.core.contacts.Contact
import com.iamfaizankhalid.mithaq.core.contacts.ContactStore
import com.iamfaizankhalid.mithaq.core.contacts.ProfileStore
import com.iamfaizankhalid.mithaq.core.contacts.RequestNotifier
import com.iamfaizankhalid.mithaq.core.contacts.RotationSync
import com.iamfaizankhalid.mithaq.core.device.DeviceKind
import com.iamfaizankhalid.mithaq.core.discovery.DiscoveredPeer
import com.iamfaizankhalid.mithaq.core.discovery.LanDiscovery
import com.iamfaizankhalid.mithaq.core.endpoint.DhtClient
import com.iamfaizankhalid.mithaq.core.endpoint.DhtNode
import com.iamfaizankhalid.mithaq.core.endpoint.DhtNodeStore
import com.iamfaizankhalid.mithaq.core.endpoint.EndpointDirectory
import com.iamfaizankhalid.mithaq.core.endpoint.EndpointPublishRetry
import com.iamfaizankhalid.mithaq.core.endpoint.LocalEndpoint
import com.iamfaizankhalid.mithaq.core.identity.ContactId
import com.iamfaizankhalid.mithaq.core.identity.Identity
import com.iamfaizankhalid.mithaq.core.identity.IdentityBackup
import com.iamfaizankhalid.mithaq.core.net.HotspotCode
import com.iamfaizankhalid.mithaq.core.net.HotspotInvite
import com.iamfaizankhalid.mithaq.core.net.isGlobalIpv6Host
import com.iamfaizankhalid.mithaq.core.net.isPublicHost
import com.iamfaizankhalid.mithaq.core.net.LocalHotspot
import com.iamfaizankhalid.mithaq.core.net.NatConfidence
import com.iamfaizankhalid.mithaq.core.net.NatDiagnostics
import com.iamfaizankhalid.mithaq.core.net.NatDiagnosticsService
import com.iamfaizankhalid.mithaq.core.net.NatTraversal
import com.iamfaizankhalid.mithaq.core.net.NetworkRouteTracker
import com.iamfaizankhalid.mithaq.core.net.StunServer
import com.iamfaizankhalid.mithaq.core.net.StunStore
import com.iamfaizankhalid.mithaq.core.net.TcpFallback
import com.iamfaizankhalid.mithaq.core.session.ConnectionIo
import com.iamfaizankhalid.mithaq.core.session.ConnectionManager
import com.iamfaizankhalid.mithaq.core.session.ConnectionState
import com.iamfaizankhalid.mithaq.core.session.PeerConnection
import com.iamfaizankhalid.mithaq.core.session.PeerConnectionHost
import com.iamfaizankhalid.mithaq.core.session.PeerTransport
import com.iamfaizankhalid.mithaq.core.session.Reachability
import com.iamfaizankhalid.mithaq.core.session.TransportMetrics
import com.iamfaizankhalid.mithaq.core.session.TransportMetricsFormat
import com.iamfaizankhalid.mithaq.core.rendezvous.PairingTicket
import com.iamfaizankhalid.mithaq.core.rendezvous.RendezvousClient
import com.iamfaizankhalid.mithaq.core.rendezvous.RelayStore
import com.iamfaizankhalid.mithaq.core.rendezvous.ServerStore
import com.iamfaizankhalid.mithaq.core.rendezvous.ServerUrls
import com.iamfaizankhalid.mithaq.core.transport.BleTransport
import com.iamfaizankhalid.mithaq.core.transport.IrohTransport
import com.iamfaizankhalid.mithaq.core.transport.RelayPolicy
import com.iamfaizankhalid.mithaq.core.transport.TcpTransport
import com.iamfaizankhalid.mithaq.core.transport.WifiP2pTransport
import com.iamfaizankhalid.mithaq.core.wake.AppWakeManifest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.NetworkInterface
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * Process-wide Mithaq engine. It is shared by the UI and the exported service;
 * there is exactly one identity, one device book, one transport listener and
 * one set of sessions per device.
 */
class MithaqEngine private constructor(context: Context) : PeerConnectionHost {

    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    val identity: Identity = Identity.loadOrCreate(appContext)
    val profile = ProfileStore(appContext)
    val localDeviceKind: DeviceKind by lazy { DeviceKind.detect(appContext) }
    private val rotationSyncWake = Channel<Unit>(Channel.CONFLATED)
    @Volatile
    private var restoringBackup = false
    private val identityPruneLock = Any()
    val devices = DeviceStore(appContext) {
        refresh()
        rotationSyncWake.trySend(Unit)
        pruneRetiredLocalKeys()
    }
    private val contacts = ContactStore(appContext) { refresh() }
    private val notifier = RequestNotifier(appContext)
    private val prefs = appContext.getSharedPreferences("mithaq", Context.MODE_PRIVATE)
    private val phonebookPrefs = appContext.getSharedPreferences(
        "mithaq_phonebook",
        Context.MODE_PRIVATE,
    )

    @Volatile
    private var discoverable: Boolean = prefs.getBoolean(KEY_DISCOVERABLE, true)

    @Volatile
    private var identityLocked: Boolean = prefs.getBoolean(KEY_IDENTITY_LOCKED, false)

    /**
     * Universal shutdown switch. While true Mithaq does not listen, discover,
     * publish endpoints, dial or accept app streams. Identity, devices and
     * saved settings stay untouched, and the state persists across restarts.
     */
    @Volatile
    private var connectionsSuspended: Boolean = prefs.getBoolean(KEY_CONNECTIONS_SUSPENDED, false)

    /**
     * MithaqDrop: while the app is open, scan continuously and offer to share
     * when another phone is held close. Off by default because it means a
     * continuous Bluetooth scan. Enabling it also turns Bluetooth on.
     */
    @Volatile
    private var mithaqDrop: Boolean = prefs.getBoolean(KEY_MITHAQ_DROP, false)

    @Volatile
    private var uiVisible = false

    @Volatile
    private var dropCandidate: DropCandidateView? = null
    /** A just-added device that may still be filed under an existing contact. */
    @Volatile
    private var pendingContactOffer: String? = null
    private var dropTag = ""
    private var dropSinceEpochMs = 0L
    /** A tag the user just declined; do not ask again for a while. */
    private val dropDismissedUntil = ConcurrentHashMap<String, Long>()
    /** Inbound MithaqDrop offers waiting for approval. */
    private val incomingDropOffers = ConcurrentHashMap.newKeySet<String>()

    @Volatile
    private var options: ConnectionOptions = ConnectionOptions(
        bluetooth = prefs.getBoolean(KEY_USE_BLUETOOTH, true),
        autoBluetooth = prefs.getBoolean(KEY_AUTO_BLUETOOTH, false),
        bluetoothHighPower = prefs.getBoolean(KEY_BLUETOOTH_HIGH_POWER, false),
        wifi = prefs.getBoolean(KEY_USE_WIFI, true),
        autoWifi = prefs.getBoolean(KEY_AUTO_WIFI, false),
        wifiDirect = prefs.getBoolean(KEY_USE_WIFI_DIRECT, true),
        rendezvous = prefs.getBoolean(KEY_USE_RENDEZVOUS, true),
        iroh = prefs.getBoolean(KEY_USE_IROH, true),
        relay = prefs.getBoolean(KEY_USE_RELAY, true),
        signaling = prefs.getBoolean(KEY_USE_SIGNALING, true),
        wifiAware = prefs.getBoolean(KEY_USE_WIFI_AWARE, true),
        tcpFallback = prefs.getBoolean(KEY_USE_TCP_FALLBACK, true),
        endpointRefresh = prefs.getBoolean(KEY_USE_ENDPOINT_REFRESH, true),
        irohDiscovery = prefs.getBoolean(KEY_USE_IROH_DISCOVERY, false),
        stun = prefs.getBoolean(KEY_USE_STUN, true),
    )

    @Volatile
    private var photoSync: PhotoSyncMode = runCatching {
        PhotoSyncMode.valueOf(prefs.getString(KEY_PHOTO_SYNC, null) ?: PhotoSyncMode.OFF.name)
    }.getOrDefault(PhotoSyncMode.OFF)

    private val transport = TcpTransport()
    private val ble = BleTransport(appContext, ::log).also {
        it.setLocalNameProvider { dropLabel(displayName()) }
        it.setLocalTagProvider { BleTransport.tagFor(identity.publicKey) }
        it.setLocalKindProvider { localDeviceKind }
        it.setHighPowerDiscovery(options.bluetoothHighPower)
    }
    private val wifiDirect = WifiP2pTransport(
        appContext,
        identity.contactId,
        { displayName() },
        ::isVisible,
        ::log,
    )
    private val wifiAware = com.iamfaizankhalid.mithaq.core.transport.WifiAwareTransport(
        appContext,
        identity.contactId,
        { displayName() },
        { transport.port },
        ::isVisible,
        ::log,
    )
    private val nat = NatTraversal(appContext, ::log)
    private val pathHealth = com.iamfaizankhalid.mithaq.core.net.PathHealth()
    private val networkCandidates =
        com.iamfaizankhalid.mithaq.core.net.NetworkCandidates(appContext)
    private val hotspot = LocalHotspot(appContext, ::log).also { local ->
        local.releaseWifiDirect = { wifiDirect.releaseGroupAndWait("local hotspot") }
    }
    @Volatile
    private var hotspotSharing = false
    private val stunStore = StunStore(appContext)
    private val dhtNodeStore = DhtNodeStore(appContext)
    private val natDiagnostics = NatDiagnosticsService()
    private val natRun = AtomicInteger(0)
    private var natAutoJob: kotlinx.coroutines.Job? = null
    @Volatile
    private var lastNat: NatDiagnostics? = null

    /** Public IP last measured by STUN, kept only while it is fresh. */
    @Volatile
    private var stunPublic: String? = null

    @Volatile
    private var stunPublicAtEpochMs = 0L
    private val iroh = IrohTransport(appContext, scope, ::log)
    private val endpointDht = DhtClient(
        bootstrap = configuredDhtBootstrap(),
        log = { message -> log(message) },
    )
    private val endpointDirectory = EndpointDirectory(
        identity = identity,
        devices = devices,
        dht = endpointDht,
        log = ::log,
        selectedRelays = { iroh.selectedRelayUrls() },
    )
    private var endpointPublishJob: Job? = null
    private val endpointPublishLock = Any()
    @Volatile
    private var lastEndpointPublishStartedAt = 0L
    @Volatile
    private var lastEndpointPublish: EndpointPublishStatus? = null
    private val transportMetrics = TransportMetrics()
    private val relayStore = RelayStore(appContext)
    private val builtInRelays: List<String> by lazy { iroh.defaultRelayServers() }
    /** Closest two regions, Asia Pacific and Europe, on until chosen. */
    private val defaultRelayKeys: Set<String> by lazy {
        RelayPolicy.defaultKeys(builtInRelays)
    }
    private val servers = ServerStore(appContext)
    @Volatile
    private var pairingWindowUntil = 0L
    private var shareScreenOpen = false
    @Volatile
    private var activePairing: PairingOffer? = null
    private val discovery = LanDiscovery(
        context = appContext,
        identity = identity,
        localDisplayName = { displayName() },
        localDeviceKind = { localDeviceKind.id },
        tcpPort = { transport.port },
        devices = devices,
        discoverable = ::isVisible,
        onDiscovered = { refresh() },
        externalPort = { nat.externalPort() },
        externalHost = { nat.externalHost() ?: stunPublicAddress() },
        log = ::log,
    )
    private val connections = ConnectionManager(
        identity = identity,
        devices = devices,
        transport = transport,
        discovery = discovery,
        ble = ble,
        wifiDirect = wifiDirect,
        wifiAware = wifiAware,
        iroh = iroh,
        localIrohTicket = { localIrohTicket() },
        resolveEndpointRecord = { device -> endpointDirectory.lookup(device) },
        pairingOpen = ::pairingOpen,
        dropEnabled = { mithaqDrop },
        localCard = { inviteCode(dropLabel(displayName())) },
        discoverable = ::isVisible,
        scope = scope,
        localApps = ::registeredAppIds,
        localDisplayName = ::displayName,
        localDropName = { dropLabel(displayName()) },
        localDeviceKind = { localDeviceKind.id },
        host = this,
        hasActiveStreams = ::hasOpenStreams,
        options = { options },
        bluetoothEnabled = {
            appContext.getSystemService(android.bluetooth.BluetoothManager::class.java)
                ?.adapter?.isEnabled == true
        },
        localHotspotActive = { hotspot.isSharing() },
        networkCandidates = { networkCandidates.current() },
        pathHealth = pathHealth,
        isInteractive = {
            (appContext.getSystemService(Context.POWER_SERVICE) as? PowerManager)
                ?.isInteractive ?: true
        },
        isSuspended = { connectionsSuspended },
        metrics = transportMetrics,
    )

    private val callbacks = ConcurrentHashMap<String, RegisteredApp>()
    private val wakeLock = Any()
    private val pendingWakes = ConcurrentHashMap<String, PendingWake>()
    private val pendingWakeByStream = ConcurrentHashMap<Int, PendingWake>()
    private val pendingWakeJobs = ConcurrentHashMap<Int, Job>()
    private val wakeBindings = ConcurrentHashMap<String, WakeBinding>()
    private val lastWakeAttemptAt = ConcurrentHashMap<String, Long>()
    /** Last path value each device reported to apps, to emit only changes. */
    private val appConnectionTypes = ConcurrentHashMap<String, Int>()
    /** Last public contact book seen by apps, used to emit contact changes. */
    private var publicContactFingerprints: Map<String, String>? = null
    private var pathWatchJob: Job? = null
    /** Wakes the path watcher when a session appears, instead of polling blind. */
    private val pathWatchSignal = Channel<Unit>(Channel.CONFLATED)
    private val appLastActive = ConcurrentHashMap<String, Long>()
    private val appStreamsOpened = ConcurrentHashMap<String, AtomicInteger>()
    private val appBytesSent = ConcurrentHashMap<String, java.util.concurrent.atomic.AtomicLong>()
    private val appBytesReceived = ConcurrentHashMap<String, java.util.concurrent.atomic.AtomicLong>()
    private val contactBytesSent = ConcurrentHashMap<String, java.util.concurrent.atomic.AtomicLong>()
    private val contactBytesReceived = ConcurrentHashMap<String, java.util.concurrent.atomic.AtomicLong>()
    private val appLinkContacts = ConcurrentHashMap<String, MutableMap<String, Long>>()
    private val appApprovedAt = ConcurrentHashMap<String, Long>()
    private val revokedApps: MutableSet<String> =
        java.util.Collections.synchronizedSet(
            prefs.getStringSet(KEY_REVOKED_APPS, emptySet())!!.toMutableSet(),
        )
    private val approvedApps: MutableSet<String> =
        java.util.Collections.synchronizedSet(
            prefs.getStringSet(KEY_APPROVED_APPS, emptySet())!!.toMutableSet(),
        )
    private val streams = ConcurrentHashMap<Int, StreamHandle>()
    private val streamsByRemote = ConcurrentHashMap<RemoteStreamKey, StreamHandle>()
    // A graceful local close sends FIN and keeps a short-lived marker so late
    // DATA from the peer is answered with RST instead of being silently lost.
    private val closedRemoteStreams = ConcurrentHashMap<RemoteStreamKey, GracefulCloseMarker>()

    /** Tracks bytes still arriving after our FIN so they are acknowledged, not reset. */
    private class GracefulCloseMarker(startOffset: Long) {
        private var nextOffset: Long = startOffset
        @Synchronized
        fun receive(offset: Long, size: Int): Long? {
            if (offset > nextOffset) return null
            val end = offset + size
            if (end > nextOffset) nextOffset = end
            return nextOffset
        }
    }
    private val reconnectJobs = ConcurrentHashMap<String, kotlinx.coroutines.Job>()
    private val inboundExpiryJobs = ConcurrentHashMap<String, kotlinx.coroutines.Job>()
    private val streamResumeLock = Any()
    private val nextStreamId = AtomicInteger(1)
    private val remoteApps = ConcurrentHashMap<String, List<String>>()
    private val logLines = ArrayDeque<String>()
    private val logLock = Any()
    @Volatile
    private var tcpEndpointsCache: Triple<Long, Int, List<String>>? = null
    @Volatile
    private var lastTicketTcp: List<String> = emptyList()

    init {
        // App identity is now the caller's package. Approvals stored under the
        // old self-declared IDs cannot be transferred safely, so ask once more.
        if (prefs.getInt(KEY_APP_ACCESS_SCHEMA, 1) < 2) {
            synchronized(approvedApps) { approvedApps.clear() }
            synchronized(revokedApps) { revokedApps.clear() }
            appLastActive.clear()
            appApprovedAt.clear()
            prefs.edit()
                .putInt(KEY_APP_ACCESS_SCHEMA, 2)
                .putStringSet(KEY_APPROVED_APPS, emptySet())
                .putStringSet(KEY_REVOKED_APPS, emptySet())
                .apply()
            prefs.all.keys
                .filter { it.startsWith(KEY_APP_APPROVED_AT_PREFIX) }
                .forEach { prefs.edit().remove(it).apply() }
        }
        prefs.all.forEach { (key, value) ->
            if (key.startsWith(KEY_APP_APPROVED_AT_PREFIX) && value is Long) {
                appApprovedAt[key.removePrefix(KEY_APP_APPROVED_AT_PREFIX)] = value
            }
        }
    }

    /**
     * Older builds stored the phone link, photo and blocked flag on each
     * device. Move that state to the local contact that owns the device, then
     * make sure a blocked contact blocks every one of its devices.
     */
    private fun migrateContacts() {
        val allDevices = devices.all()
        allDevices.forEach { device ->
            ensureContact(device)
            // The contact store is authoritative from now on. Leaving legacy
            // copies on devices would let an unlink or a move reappear later.
            devices.clearContactMetadata(device.contactId)
        }
        contacts.all().forEach { contact ->
            if (!contact.blocked) return@forEach
            allDevices.filter {
                it.localContactId.ifBlank { it.contactId } == contact.localContactId && !it.blocked
            }.forEach { devices.setBlocked(it.contactId, true) }
        }
    }

    private fun ensureContact(device: Device): Contact = contacts.ensure(
        localContactId = device.localContactId.ifBlank { device.contactId },
        name = device.localContactName.ifBlank {
            device.phoneContactName.ifBlank {
                device.alias.ifBlank { device.displayName }
            }
        },
        phoneContactId = device.phoneContactId,
        phoneContactName = device.phoneContactName,
        avatarPath = device.avatarPath,
        avatarOrigin = device.avatarOrigin,
        avatarSyncedHash = device.avatarSyncedHash,
        avatarPhoneHash = device.avatarPhoneHash,
        phonePhotoSetByUs = device.phonePhotoSetByUs,
        blocked = device.blocked,
        createdAtEpochMs = device.addedAtEpochMs,
    )

    private fun devicesOf(localContactId: String): List<Device> =
        devices.all().filter { it.localContactId.ifBlank { it.contactId } == localContactId }

    private val _state = MutableStateFlow(emptySnapshot())
    val state: StateFlow<EngineSnapshot> = _state.asStateFlow()

    init {
        migrateContacts()
    }

    @Volatile
    private var started = false
    private var defaultNetworkCallback: android.net.ConnectivityManager.NetworkCallback? = null
    private var physicalNetworkCallback: android.net.ConnectivityManager.NetworkCallback? = null
    private var bluetoothReceiver: android.content.BroadcastReceiver? = null
    private var networkRecoveryJob: Job? = null
    private val networkRecoveryMutex = Mutex()
    private val networkRoutes = NetworkRouteTracker()
    private var rotationSyncJob: Job? = null
    private val rotationSyncAttempts = ConcurrentHashMap<String, Job>()
    private val monitoredNetworks = HashMap<android.net.Network, String>()
    private val networkLock = Any()
    @Volatile
    private var currentDefaultNetwork: android.net.Network? = null
    @Volatile
    private var currentNetworkHasInternet = false

    private data class RegisteredApp(
        val appId: String,
        val callback: MithaqAppCallback,
        /** Open ports; closing a port stops only new arrivals, never live connections. */
        val ports: Set<Int> = emptySet(),
    )

    private data class RemoteStreamKey(val connection: PeerConnection, val streamId: Int)

    /**
     * One accepted stream waiting for its application to register and open
     * the target port after an explicit wake bind. At most one exists per
     * application and contact; additional arrivals are rejected as busy.
     */
    private class PendingWake(
        val key: String,
        val appId: String,
        val contactId: String,
        val port: Int,
        val globalId: Int,
        val handle: StreamHandle,
    )

    private inner class WakeBinding(
        val appId: String,
        val component: ComponentName,
    ) : ServiceConnection {
        @Volatile
        var bound = false

        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            val verified = service != null && runCatching {
                val data = android.os.Parcel.obtain()
                val reply = android.os.Parcel.obtain()
                try {
                    service.transact(AppWakeManifest.VERIFY_TRANSACTION, data, reply, 0)
                } finally {
                    data.recycle()
                    reply.recycle()
                }
            }.getOrDefault(false)
            if (verified) {
                log("wake: $appId service connected")
            } else {
                log("wake: $appId service rejected caller")
                failWakeBinding(this, "wake service rejected caller")
            }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            // The binding is still registered; the system may reconnect it.
            // The pending-stream timeout bounds a wake that never returns.
            log("wake: $appId service disconnected")
        }

        override fun onBindingDied(name: ComponentName?) {
            log("wake: $appId binding died")
            failWakeBinding(this, "wake binding died")
        }

        override fun onNullBinding(name: ComponentName?) {
            log("wake: $appId returned a null binding")
            failWakeBinding(this, "wake service refused binding")
        }

        fun unbind() {
            if (!bound) return
            bound = false
            runCatching { appContext.unbindService(this) }
        }
    }

    /** Outcome of one endpoint-record publish attempt, for the connection test. */
    private data class EndpointPublishAttempt(
        val confirmed: Boolean,
        val stored: Int = 0,
        val skipped: Int = 0,
        val failed: Int = 0,
        val stage: String = "",
    )

    /** Last publish attempt plus whether its bounded retry is waiting. */
    private data class EndpointPublishStatus(
        val atEpochMs: Long,
        val reason: String,
        val confirmed: Boolean,
        val stored: Int,
        val skipped: Int,
        val failed: Int,
        val stage: String,
        val retrying: Boolean = false,
        val retryAtEpochMs: Long? = null,
        val exhausted: Boolean = false,
    )

    /**
     * One application-visible stream. Its physical connection can change while
     * the stream stays open, so an app never loses a conversation just because
     * Mithaq moved from Wi-Fi to Bluetooth.
     */
    private class StreamHandle(
        val globalId: Int,
        val appId: String,
        val contactId: String,
        /** Destination port on the peer; routing metadata only. */
        val port: Int,
        val token: Long,
        val incoming: Boolean,
    ) {
        val openedAtEpochMs: Long = System.currentTimeMillis()
        val state = ConnectionState()
        /** Serializes DATA/FIN/RST frames for this connection across path switches. */
        val sendLock = Any()
        /** Serializes calls to writeConnection so chunk offsets match call order. */
        val writeMutex = Any()
        @Volatile var connection: PeerConnection? = null
        @Volatile var remoteStreamId: Int = -1
        @Volatile var unboundSinceEpochMs: Long = 0L
        val ackedToPeer = java.util.concurrent.atomic.AtomicLong(0L)
        val sentBytes = java.util.concurrent.atomic.AtomicLong(0L)
        val receivedBytes = java.util.concurrent.atomic.AtomicLong(0L)
    }

    fun start() {
        if (started) return
        started = true
        if (identityLocked || connectionsSuspended) {
            if (connectionsSuspended && !identityLocked) {
                log("engine: connections suspended; not starting transports")
            }
            refresh()
            return
        }
        pruneRetiredLocalKeys()
        devices.expirePendingIncoming(PENDING_REQUEST_TTL_MS)
        ensureRelaySelection()
        // A mapped UDP port turns a relayed iroh session into a direct one.
        // The mapping is requested for the exact port iroh binds, and the
        // external address is published in the ticket so peers can dial it.
        nat.onUdpMapping = { mapping ->
            val host = mapping?.externalAddress
            if (host != null && mapping.externalPort in 1..65535) {
                log("nat: udp mapping $host:${mapping.externalPort} via ${mapping.method}")
                iroh.setExternalAddress(host, mapping.externalPort)
            } else {
                iroh.clearExternalAddress()
            }
        }
        iroh.onBound = { port ->
            log("iroh: udp bind port $port")
            nat.startUdp(port)
            nat.udpEndpoint()?.let { endpoint ->
                iroh.setExternalAddress(endpoint.host, endpoint.port)
            }
        }
        syncRelays()
        // A saved MithaqDrop state must not outlive the Bluetooth switch it
        // depends on. This also repairs installs where Drop was on before
        // turning Bluetooth off started turning Drop off.
        if (mithaqDrop && !options.bluetooth) {
            mithaqDrop = false
            prefs.edit().putBoolean(KEY_MITHAQ_DROP, false).apply()
            log("mithaqdrop: off (Bluetooth is disabled)")
        }
        connections.start()
        ble.setUiVisible(uiVisible)
        ble.setDropMode(mithaqDrop && uiVisible)
        startRotationSync()
        startTransportMonitor()
        nat.start(transport.port)
        log("engine: identity ${identity.contactId}, tcp ${transport.port}")
        if (options.iroh) {
            scope.launch {
                if (iroh.awaitReady(30_000) && started && !identityLocked && !connectionsSuspended) {
                    connections.broadcastEndpointInfo()
                    publishEndpointRecords()
                }
            }
        }
        refresh()
        scheduleNatAuto("start")
        if (callbacks.isNotEmpty()) ensurePathWatcher()
    }

    /** Stops every background transport, listener, relay and discovery job. */
    private fun stopConnectionRuntime(reason: String = "service stopped") {
        rotationSyncJob?.cancel()
        rotationSyncJob = null
        rotationSyncAttempts.values.forEach { it.cancel() }
        rotationSyncAttempts.clear()
        endpointPublishJob?.cancel()
        endpointPublishJob = null
        clearEndpointPublishRetry()
        pathWatchJob?.cancel()
        pathWatchJob = null
        stopTransportMonitor()
        cancelNatAuto()
        discardNatResult()
        hotspot.stop()
        hotspotSharing = false
        shareScreenOpen = false
        activePairing = null
        pairingWindowUntil = 0L
        nat.stop()
        ble.setDropMode(false)
        clearDropCandidate()
        pendingContactOffer = null
        connections.stop(reason)
        releaseAllWakeBindings()
    }

    fun stop() {
        stopConnectionRuntime()
        started = false
    }

    /**
     * Universal shutdown switch. Turning it on immediately closes app streams
     * and peer sessions, then stops every connection operation until the user
     * turns it back off. Identity, devices and saved settings are preserved.
     */
    fun setConnectionsSuspended(suspended: Boolean) {
        if (connectionsSuspended == suspended) return
        connectionsSuspended = suspended
        prefs.edit().putBoolean(KEY_CONNECTIONS_SUSPENDED, suspended).apply()
        if (suspended) {
            closeAllStreamHandles("connections suspended")
            inboundExpiryJobs.values.forEach { it.cancel() }
            inboundExpiryJobs.clear()
            reconnectJobs.values.forEach { it.cancel() }
            reconnectJobs.clear()
            stopConnectionRuntime("connections suspended")
            log("connections: suspended by shutdown switch")
            notifyAppServiceStates()
        } else {
            log("connections: resumed by shutdown switch")
            if (started && !identityLocked) {
                started = false
                start()
            }
            notifyAppServiceStates()
        }
        refresh()
    }

    fun isConnectionsSuspended(): Boolean = connectionsSuspended

    private fun closeAllStreamHandles(reason: String) {
        streams.values.toList().forEach { resetStreamHandle(it, reason) }
        closedRemoteStreams.clear()
        streamsByRemote.clear()
    }

    private fun notifyAppServiceStates() {
        callbacks.forEach { (appId, app) ->
            runCatching { app.callback.onServiceState(applicationState(appId)) }
        }
    }

    /**
     * Watches the radios so a path that can no longer work is dropped at the
     * moment Wi-Fi or Bluetooth goes away, instead of waiting for a timeout.
     */
    private fun startTransportMonitor() {
        if (defaultNetworkCallback != null) return
        val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE)
            as? android.net.ConnectivityManager ?: return

        currentDefaultNetwork = cm.activeNetwork
        currentNetworkHasInternet = currentDefaultNetwork?.let { network ->
            cm.getNetworkCapabilities(network)?.hasCapability(
                android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET,
            ) == true
        } == true
        primeMonitoredNetworks(cm)
        // The endpoint starts on the route that is already active. The first
        // callback for that same route must not look like a handover.
        networkRoutes.prime(currentRouteSignature(cm))

        // The default network callback follows the VPN when one is active.
        // Android keeps the same VPN network object while its underlying
        // Wi-Fi/cellular route changes, so a separate callback below watches
        // the physical networks that actually carry the packets.
        val defaultCallback = object : android.net.ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: android.net.Network) {
                val changed = currentDefaultNetwork != network
                currentDefaultNetwork = network
                currentNetworkHasInternet = false
                if (changed) scheduleNetworkRecovery("default added")
            }

            override fun onLost(network: android.net.Network) {
                if (currentDefaultNetwork == network) {
                    currentDefaultNetwork = null
                    currentNetworkHasInternet = false
                }
                scope.launch { checkWifi() }
                scope.launch {
                    delay(1_500)
                    checkInternet()
                }
                scheduleNetworkRecovery("default lost")
            }

            override fun onCapabilitiesChanged(
                network: android.net.Network,
                capabilities: android.net.NetworkCapabilities,
            ) {
                val hasInternet = capabilities.hasCapability(
                    android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET,
                )
                val gained = hasInternet && !currentNetworkHasInternet
                if (currentDefaultNetwork == network) {
                    currentNetworkHasInternet = hasInternet
                }
                scope.launch { checkWifi() }
                if (!hasInternet) {
                    scope.launch {
                        delay(1_500)
                        checkInternet()
                    }
                } else if (gained && currentDefaultNetwork == network) {
                    scheduleNetworkRecovery("internet")
                }
            }
        }
        if (runCatching { cm.registerDefaultNetworkCallback(defaultCallback) }.isSuccess) {
            defaultNetworkCallback = defaultCallback
        }

        val physicalCallback = object : android.net.ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: android.net.Network) {
                onPhysicalNetworkChanged(cm, network, "available")
            }

            override fun onLost(network: android.net.Network) {
                onPhysicalNetworkChanged(cm, network, "lost", removed = true)
                scope.launch { checkWifi() }
                scope.launch {
                    delay(1_500)
                    checkInternet()
                }
            }

            override fun onCapabilitiesChanged(
                network: android.net.Network,
                capabilities: android.net.NetworkCapabilities,
            ) {
                onPhysicalNetworkChanged(cm, network, "capabilities")
            }

            override fun onLinkPropertiesChanged(
                network: android.net.Network,
                linkProperties: android.net.LinkProperties,
            ) {
                onPhysicalNetworkChanged(cm, network, "addresses")
            }
        }
        val request = android.net.NetworkRequest.Builder()
            .addCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .addCapability(android.net.NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
            .build()
        if (runCatching { cm.registerNetworkCallback(request, physicalCallback) }.isSuccess) {
            physicalNetworkCallback = physicalCallback
        }

        val receiver = object : android.content.BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                if (intent?.action != android.bluetooth.BluetoothAdapter.ACTION_STATE_CHANGED) return
                when (intent.getIntExtra(
                    android.bluetooth.BluetoothAdapter.EXTRA_STATE,
                    android.bluetooth.BluetoothAdapter.ERROR,
                )) {
                    android.bluetooth.BluetoothAdapter.STATE_OFF ->
                        connections.onBluetoothLost()
                    android.bluetooth.BluetoothAdapter.STATE_ON ->
                        connections.restartBluetooth()
                }
            }
        }
        val filter = android.content.IntentFilter(
            android.bluetooth.BluetoothAdapter.ACTION_STATE_CHANGED,
        )
        runCatching {
            if (Build.VERSION.SDK_INT >= 33) {
                appContext.registerReceiver(
                    receiver,
                    filter,
                    Context.RECEIVER_NOT_EXPORTED,
                )
            } else {
                appContext.registerReceiver(receiver, filter)
            }
            bluetoothReceiver = receiver
        }
    }

    @Suppress("DEPRECATION")
    private fun primeMonitoredNetworks(cm: android.net.ConnectivityManager) {
        val networks = runCatching { cm.allNetworks }.getOrDefault(emptyArray())
        synchronized(networkLock) {
            monitoredNetworks.clear()
            for (network in networks) {
                val capabilities = cm.getNetworkCapabilities(network) ?: continue
                if (!capabilities.hasCapability(
                        android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET,
                    ) ||
                    !capabilities.hasCapability(
                        android.net.NetworkCapabilities.NET_CAPABILITY_NOT_VPN,
                    )
                ) {
                    continue
                }
                monitoredNetworks[network] = physicalNetworkSignature(cm, network)
            }
        }
    }

    private fun physicalNetworkSignature(
        cm: android.net.ConnectivityManager,
        network: android.net.Network,
    ): String {
        val capabilities = runCatching { cm.getNetworkCapabilities(network) }.getOrNull()
            ?: return ""
        val properties = runCatching { cm.getLinkProperties(network) }.getOrNull()
        val transports = buildList {
            if (capabilities.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI)) add("wifi")
            if (capabilities.hasTransport(android.net.NetworkCapabilities.TRANSPORT_CELLULAR)) add("cellular")
            if (capabilities.hasTransport(android.net.NetworkCapabilities.TRANSPORT_ETHERNET)) add("ethernet")
            if (capabilities.hasTransport(android.net.NetworkCapabilities.TRANSPORT_BLUETOOTH)) add("bluetooth")
            if (capabilities.hasTransport(android.net.NetworkCapabilities.TRANSPORT_VPN)) add("vpn")
        }.joinToString(",")
        val iface = properties?.interfaceName.orEmpty()
        val addresses = properties?.linkAddresses
            ?.map { "${it.address.hostAddress}/${it.prefixLength}" }
            ?.sorted()
            ?.joinToString(",")
            .orEmpty()
        return "$transports|$iface|$addresses"
    }

    /**
     * Identifies the route iroh is actually using: the default network plus
     * the physical networks underneath it (important while a VPN is default).
     * Null means there is no usable internet route right now.
     */
    private fun currentRouteSignature(
        cm: android.net.ConnectivityManager? = appContext.getSystemService(
            Context.CONNECTIVITY_SERVICE,
        ) as? android.net.ConnectivityManager,
    ): String? {
        if (cm == null || !hasDefaultInternet() || !hasPhysicalInternet()) return null
        val defaultNetwork = runCatching { cm.activeNetwork }.getOrNull() ?: return null
        val default = physicalNetworkSignature(cm, defaultNetwork)
        if (default.isEmpty()) return null
        // A normal default network's own signature is the route. When a VPN
        // is the default, its tun interface stays the same while the physical
        // network underneath changes, so include the physical set as well.
        // Secondary physical networks do not otherwise matter: losing unused
        // mobile data while Wi-Fi stays default must not rebuild iroh.
        val vpn = runCatching {
            cm.getNetworkCapabilities(defaultNetwork)?.hasTransport(
                android.net.NetworkCapabilities.TRANSPORT_VPN,
            ) == true
        }.getOrDefault(false)
        val physical = if (vpn) {
            synchronized(networkLock) {
                monitoredNetworks.values
                    .filter { it.isNotEmpty() }
                    .sorted()
                    .joinToString(";")
            }
        } else {
            ""
        }
        if (vpn && physical.isEmpty()) return null
        return "default=$default|physical=$physical"
    }

    private fun onPhysicalNetworkChanged(
        cm: android.net.ConnectivityManager,
        network: android.net.Network,
        reason: String,
        removed: Boolean = false,
    ) {
        if (removed) {
            val existed = synchronized(networkLock) {
                monitoredNetworks.remove(network) != null
            }
            if (existed) scheduleNetworkRecovery(reason)
            return
        }
        val capabilities = runCatching { cm.getNetworkCapabilities(network) }.getOrNull()
            ?: return
        if (!capabilities.hasCapability(
                android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET,
            ) ||
            !capabilities.hasCapability(
                android.net.NetworkCapabilities.NET_CAPABILITY_NOT_VPN,
            )
        ) {
            return
        }
        val signature = physicalNetworkSignature(cm, network)
        val changed = synchronized(networkLock) {
            val previous = monitoredNetworks[network]
            monitoredNetworks[network] = signature
            previous != signature
        }
        if (changed) scheduleNetworkRecovery(reason)
    }

    private fun stopTransportMonitor() {
        networkRecoveryJob?.cancel()
        networkRecoveryJob = null
        networkRoutes.reset()
        currentDefaultNetwork = null
        currentNetworkHasInternet = false
        synchronized(networkLock) { monitoredNetworks.clear() }
        val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE)
            as? android.net.ConnectivityManager
        defaultNetworkCallback?.let { callback ->
            runCatching { cm?.unregisterNetworkCallback(callback) }
        }
        defaultNetworkCallback = null
        physicalNetworkCallback?.let { callback ->
            runCatching { cm?.unregisterNetworkCallback(callback) }
        }
        physicalNetworkCallback = null
        bluetoothReceiver?.let { receiver ->
            runCatching { appContext.unregisterReceiver(receiver) }
        }
        bluetoothReceiver = null
    }

    private fun checkWifi() {
        if (connectionsSuspended || identityLocked) return
        // The radio being off is the only reliable signal here: a Wi-Fi
        // network that is merely not the default may still carry a LAN or
        // Wi-Fi Direct session.
        val wifiOn = runCatching {
            (appContext.getSystemService(Context.WIFI_SERVICE) as? android.net.wifi.WifiManager)
                ?.isWifiEnabled == true
        }.getOrDefault(true)
        if (!wifiOn) connections.onWifiLost()
    }

    private fun hasDefaultInternet(): Boolean {
        val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE)
            as? android.net.ConnectivityManager ?: return false
        val capabilities = runCatching {
            cm.activeNetwork?.let { cm.getNetworkCapabilities(it) }
        }.getOrNull()
        return capabilities?.hasCapability(
            android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET,
        ) == true
    }

    /** Whether any tracked non-VPN network currently carries internet. */
    private fun hasPhysicalInternet(): Boolean =
        synchronized(networkLock) { monitoredNetworks.isNotEmpty() }

    /**
     * True when the default network no longer claims internet access, which
     * means an iroh or relay session cannot send anything. The check is
     * delayed by the caller so a normal Wi-Fi/mobile handover is not mistaken
     * for an outage.
     */
    private fun checkInternet() {
        if (connectionsSuspended || identityLocked) return
        if (!hasDefaultInternet()) {
            log("reachability: internet unavailable")
            connections.onInternetLost()
        }
    }

    /**
     * Deletes old local identity key pairs that no unsynced device needs
     * anymore. Runs after every device change so the key is removed as soon
     * as the last device that knew it has synced or was removed.
     */
    private fun pruneRetiredLocalKeys() {
        if (restoringBackup) return
        synchronized(identityPruneLock) { pruneRetiredLocalKeysLocked(identity) }
    }

    private fun pruneRetiredLocalKeysLocked(target: Identity) {
        val lastRetired = target.previousKeys.lastOrNull()?.contactId
        val needed = devices.neededLocalKeyIds(legacyAwaitingKeyId = lastRetired)
        val removed = target.retainPreviousKeys(needed)
        if (removed <= 0) return
        Identity.persist(appContext, target)
        log("identity: deleted $removed old key pair(s) no longer needed")
    }

    /**
     * Keeps telling every device about the identity restored on this device.
     * The first attempt is immediate; failed devices wait on the persisted
     * [RotationSync] schedule and stay marked until a handshake confirms they
     * learned the new key.
     */
    private fun startRotationSync() {
        rotationSyncJob?.cancel()
        rotationSyncJob = scope.launch(Dispatchers.IO) {
            while (started && !identityLocked && !connectionsSuspended) {
                val now = System.currentTimeMillis()
                val pending = devices.all().filter(RotationSync::isPending)
                if (pending.isEmpty()) {
                    rotationSyncWake.receive()
                    continue
                }
                val due = pending.filter { RotationSync.isDue(it, now) }
                if (due.isEmpty()) {
                    val nextAt = pending.minOf { it.myRotationNextAttemptAtEpochMs }
                    val waitMs = (nextAt - now).coerceAtLeast(1L)
                    withTimeoutOrNull(waitMs) { rotationSyncWake.receive() }
                    continue
                }
                val jobs = due.mapNotNull { device ->
                    val id = device.contactId
                    if (rotationSyncAttempts[id]?.isActive == true) {
                        null
                    } else {
                        val job = scope.launch(Dispatchers.IO) {
                            attemptRotationSync(id)
                        }
                        rotationSyncAttempts[id] = job
                        job.invokeOnCompletion {
                            rotationSyncAttempts.remove(id, job)
                            rotationSyncWake.trySend(Unit)
                        }
                        job
                    }
                }
                if (jobs.isEmpty()) {
                    rotationSyncWake.receive()
                } else {
                    jobs.joinAll()
                }
            }
        }
    }

    private suspend fun attemptRotationSync(contactId: String) {
        if (connectionsSuspended) return
        val device = devices.get(contactId) ?: return
        if (!RotationSync.isDue(device, System.currentTimeMillis())) return
        val connected = runCatching {
            connections.ensureConnection(contactId, force = true)
        }.isSuccess
        if (connected && devices.get(contactId)?.awaitingMyRotation != true) {
            log("identity sync: ${device.displayName} learned the new identity")
            return
        }
        val updated = devices.markMyRotationAttemptFailed(contactId) ?: return
        val waitSeconds = RotationSync.retryDelayMs(updated.myRotationAttempts) / 1_000
        log(
            "identity sync: ${device.displayName} " +
                (if (connected) "not confirmed" else "unavailable") +
                "; retry #${updated.myRotationAttempts} in ${waitSeconds}s",
        )
    }

    /**
     * Android's own network monitor is authoritative for which interface is
     * the default route. iroh's native monitor cannot see Android handovers,
     * so wait for the burst of callbacks to settle, rebuild the endpoint only
     * when the online route actually changed, and let the connection layer
     * redial. A loss event or a burst for the same route never rebinds iroh;
     * pending application streams are woken immediately instead.
     */
    private fun scheduleNetworkRecovery(reason: String) {
        if (connectionsSuspended || identityLocked) return
        val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE)
            as? android.net.ConnectivityManager
        scheduleNatAuto("network")
        // Same online route returning after a transient drop: the existing
        // endpoint is still bound to the right interface. Wake waiting app
        // streams now rather than after a debounce or an unnecessary rebuild.
        val immediate = currentRouteSignature(cm)
        if (immediate != null &&
            networkRoutes.decide(immediate) == NetworkRouteTracker.Decision.UNCHANGED
        ) {
            rotationSyncWake.trySend(Unit)
            wakePendingStreams()
        }
        networkRecoveryJob?.cancel()
        networkRecoveryJob = scope.launch {
            delay(700)
            // Keep an already running handover atomic: cancelling midway
            // through endpoint teardown would strand iroh without a socket.
            withContext(NonCancellable) {
                networkRecoveryMutex.withLock {
                    if (connectionsSuspended || identityLocked || !started) {
                        return@withLock
                    }
                    // A VPN default network keeps reporting internet while its
                    // underlying Wi-Fi is gone. Wait for a real physical
                    // network before classifying the route.
                    val signature = currentRouteSignature(cm)
                    when (networkRoutes.decide(signature)) {
                        NetworkRouteTracker.Decision.OFFLINE -> {
                            log("reachability: network offline ($reason)")
                            return@withLock
                        }
                        NetworkRouteTracker.Decision.UNCHANGED -> {
                            return@withLock
                        }
                        NetworkRouteTracker.Decision.HANDOVER -> {
                            log("reachability: network handover ($reason)")
                            var rebound = false
                            if (options.iroh) {
                                connections.prepareForIrohRebind()
                                try {
                                    rebound = iroh.rebind(reason)
                                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                                    throw cancelled
                                } catch (error: Throwable) {
                                    log("iroh: rebind failed: ${error.message}")
                                }
                            }
                            networkRoutes.commit(signature)
                            if (rebound) {
                                connections.onIrohRebound()
                            } else {
                                connections.onNetworkAvailable()
                            }
                            // A new interface can produce several addresses over
                            // the first few seconds. Keep advertising the fresh
                            // ticket so the peer stops dialling old addresses.
                            connections.broadcastEndpointInfo()
                            delay(2_000)
                            if (connectionsSuspended || identityLocked || !started) {
                                return@withLock
                            }
                            connections.broadcastEndpointInfo()
                            delay(4_000)
                            if (connectionsSuspended || identityLocked || !started) {
                                return@withLock
                            }
                            connections.broadcastEndpointInfo()
                            publishEndpointRecords()
                        }
                    }
                }
            }
        }
    }

    private fun wakePendingStreams() {
        val waiting = streams.values
            .filter { it.connection == null }
            .mapTo(HashSet()) { it.contactId }
        if (waiting.isEmpty()) return
        log("reachability: network available, waiting=$waiting")
        waiting.forEach { contactId ->
            // A network really did appear, so bypass the cooldown — but still
            // go through the single-flight gate so this cannot stack another
            // dial on top of one that is already running.
            connections.requestReachability(contactId, force = true)
        }
    }

    override fun onNetworkAvailable() {
        if (connectionsSuspended || identityLocked) return
        rotationSyncWake.trySend(Unit)
        wakePendingStreams()
    }

    // ---- Identity and devices -------------------------------------------------

    fun displayName(): String = profile.displayName.ifBlank { deviceName() }

    /** True for the debug application ID or any debuggable build. */
    private val debugVariant: Boolean by lazy {
        (appContext.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0 ||
            appContext.packageName.endsWith(".debug")
    }

    /** MithaqDrop labels the debug build so it cannot be mistaken for release. */
    private fun dropLabel(name: String): String =
        if (mithaqDrop && debugVariant) "(Debug) $name" else name

    /** Human name of this phone, used until the user picks a name. */
    fun deviceName(): String {
        val configured = runCatching {
            Settings.Global.getString(appContext.contentResolver, Settings.Global.DEVICE_NAME)
        }.getOrNull()
        return configured?.trim()?.takeIf { it.isNotEmpty() }
            ?: Build.MODEL?.trim()?.takeIf { it.isNotEmpty() }
            ?: "This device"
    }

    /** This device's current Wi-Fi IPv4 address, if connected. */
    fun localAddress(): String = localIpv4() ?: "Not on Wi-Fi"

    /**
     * This device's Bluetooth address. Android 12+ hides it from apps, so the
     * adapter reports a placeholder and the row says so instead.
     */
    fun localBluetoothMac(): String {
        val adapter = runCatching {
            (appContext.getSystemService(Context.BLUETOOTH_SERVICE) as? android.bluetooth.BluetoothManager)
                ?.adapter?.address
        }.getOrNull()?.trim()
        return adapter?.takeIf { it.isNotEmpty() && it != "02:00:00:00:00:00" }
            ?: "Hidden by Android"
    }

    /** Non-loopback IPv4 and IPv6 addresses this phone can be reached on locally. */
    fun localAddresses(): List<String> = runCatching {
        val virtualPrefixes = listOf(
            "tun", "ppp", "rmnet", "r_rmnet", "dummy", "ipsec", "clat", "sit", "v4-", "v6-",
        )
        val ipv4 = mutableListOf<String>()
        val ipv6 = mutableListOf<String>()
        val ipv6LinkLocal = mutableListOf<String>()
        java.net.NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
            .sortedBy { network ->
                if (network.name.startsWith("wlan") || network.name.startsWith("swlan")) 0 else 1
            }
            .filter { it.isUp && !it.isLoopback }
            .filter { network -> virtualPrefixes.none { network.name.startsWith(it) } }
            .forEach { network ->
                network.inetAddresses.toList().forEach { address ->
                    if (address.isLoopbackAddress || address.isMulticastAddress) return@forEach
                    val host = address.hostAddress ?: return@forEach
                    when {
                        address is java.net.Inet4Address && !address.isLinkLocalAddress ->
                            ipv4 += host
                        // A link-local IPv6 address only routes with its
                        // interface, so keep the scope id the socket needs.
                        address is java.net.Inet6Address && address.isLinkLocalAddress ->
                            ipv6LinkLocal += "${host.substringBefore('%')}%${network.name}"
                        address is java.net.Inet6Address ->
                            ipv6 += host.substringBefore('%')
                    }
                }
            }
        // IPv4 first: it is the most reliable on mixed networks. Global IPv6
        // then link-local IPv6, which still works without a router.
        (ipv4 + ipv6 + ipv6LinkLocal).distinct()
    }.getOrDefault(emptyList())

    /**
     * Globally routable IPv6 addresses on every interface, including mobile
     * data. The local-address list deliberately hides carrier interfaces, but
     * a global IPv6 path needs no NAT and is worth reporting on its own.
     */
    fun globalIpv6Addresses(): List<String> = runCatching {
        java.net.NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
            .filter { it.isUp && !it.isLoopback }
            .flatMap { it.inetAddresses.toList() }
            .filterIsInstance<java.net.Inet6Address>()
            .mapNotNull { it.hostAddress?.substringBefore('%') }
            .filter(::isGlobalIpv6Host)
            .distinct()
    }.getOrDefault(emptyList())

    /**
     * Addresses a peer on another network can try. iroh reports the public
     * mappings it discovered for this device (IPv4 through NAT and any global
     * IPv6), and the UPnP mapping covers the ordinary TCP transport. Private
     * and link-local addresses stay out; they belong to the local list.
     */
    fun internetAddresses(): List<String> {
        val result = LinkedHashSet<String>()
        nat.externalEndpoint()?.takeIf { isPublicHost(it.host) }?.let {
            result += it.label()
        }
        runCatching {
            val ticket = JSONObject(iroh.ticket() ?: return@runCatching)
            val addrs = ticket.optJSONArray("addrs") ?: JSONArray()
            for (index in 0 until addrs.length()) {
                val label = addrs.optString(index)
                if (isPublicHost(hostOfLabel(label))) result += label
            }
            val relay = ticket.optString("relay")
            if (relay.isNotBlank()) {
                val host = ServerUrls.host(relay).ifEmpty { relay }
                result += "Relay · $host"
            }
        }
        return result.toList()
    }

    private fun hostOfLabel(label: String): String =
        if (label.startsWith("[")) {
            label.substringAfter('[').substringBefore(']')
        } else {
            label.substringBeforeLast(':').ifEmpty { label }
        }

    /** Direct addresses advertised inside an Iroh ticket, in order. */
    private fun ticketAddresses(ticket: String?): List<String> = runCatching {
        val array = JSONObject(ticket ?: return emptyList()).optJSONArray("addrs")
            ?: return emptyList()
        (0 until array.length()).mapNotNull { array.optString(it).takeIf(String::isNotBlank) }
    }.getOrDefault(emptyList())

    fun relayServers(): List<String> = relayStore.servers()

    /** Built-in n0 relays, nearest to Pakistan first. */
    fun defaultRelayServers(): List<String> = builtInRelays

    /** Whether one custom relay is selected. */
    fun relayServerEnabled(url: String): Boolean = relayStore.isEnabled(url)

    /**
     * Whether a built-in relay is selected. Until the user chooses, Asia
     * Pacific and Europe are on so iroh starts with the nearest regions.
     */
    fun relayDefaultEnabled(url: String): Boolean {
        val key = RelayPolicy.key(url)
        val selected = relayStore.enabledDefaults()
        return if (selected == null) key in defaultRelayKeys else key in selected
    }

    fun setRelayDefaultEnabled(url: String, enabled: Boolean): Boolean {
        val key = RelayPolicy.key(url)
        val selected = builtInRelays
            .filter { relayDefaultEnabled(it) }
            .map(RelayPolicy::key)
            .toMutableSet()
        if (enabled == (key in selected)) return false
        // A running relay must keep at least one server selected.
        if (!enabled && (options.relay || options.signaling) && enabledRelayUrls().size <= 1) return false
        if (enabled) selected += key else selected -= key
        relayStore.setEnabledDefaults(selected)
        syncRelays()
        publishEndpointRecords()
        refresh()
        return true
    }


    fun setRelayServerEnabled(url: String, enabled: Boolean): Boolean {
        if (!enabled && (options.relay || options.signaling) && enabledRelayUrls().size <= 1) return false
        if (!relayStore.setEnabled(url, enabled)) return false
        syncRelays()
        publishEndpointRecords()
        refresh()
        return true
    }

    fun addRelayServer(url: String): Boolean {
        val added = relayStore.add(url)
        if (added) {
            syncRelays()
            log("relays: saved $url")
            publishEndpointRecords()
            refresh()
        }
        return added
    }

    fun removeRelayServer(url: String): Boolean {
        val removed = relayStore.remove(url)
        if (removed) {
            ensureRelaySelection()
            syncRelays()
            log("relays: removed $url")
            publishEndpointRecords()
            refresh()
        }
        return removed
    }

    /** Selected relays in the order they are offered. */
    private fun enabledRelayUrls(): List<String> {
        val defaults = builtInRelays.filter { relayDefaultEnabled(it) }
        return RelayPolicy.distinctByKey(defaults + relayStore.enabledServers())
    }

    private fun syncRelays(enabled: Boolean = options.relay || options.signaling) {
        if (connectionsSuspended) return
        iroh.syncConfig(
            relayEnabled = enabled,
            urls = enabledRelayUrls(),
            discovery = options.irohDiscovery,
            relayTrafficEnabled = options.relay,
        )
    }

    /** An enabled relay always has at least one server to use. */
    private fun ensureRelaySelection() {
        if ((!options.relay && !options.signaling) || enabledRelayUrls().isNotEmpty()) return
        relayStore.setEnabledDefaults(defaultRelayKeys)
    }

    /** Relay selected automatically by iroh, or null while iroh is not running. */
    fun relayServer(): String? {
        val ticket = runCatching { iroh.ticket() }.getOrNull() ?: return null
        val relay = runCatching { JSONObject(ticket).optString("relay") }.getOrNull().orEmpty()
        return ServerUrls.host(relay).takeIf { it.isNotBlank() }
    }

    // ---- STUN and NAT diagnostics ----------------------------------------------

    fun stunServers(): List<StunServer> = stunStore.servers()

    fun selectedStunServer(): StunServer = stunStore.selected()

    fun selectStunServer(server: StunServer) {
        stunStore.select(server)
        discardNatResult()
        log("stun: selected ${server.label()}")
        refresh()
    }

    fun addStunServer(value: String): Boolean {
        val parsed = StunServer.parse(value) ?: return false
        val added = stunStore.add(parsed)
        if (added) {
            discardNatResult()
            log("stun: saved ${parsed.label()}")
            refresh()
        }
        return added
    }

    fun removeStunServer(server: StunServer): Boolean {
        val removed = stunStore.remove(server)
        if (removed) {
            discardNatResult()
            log("stun: removed ${server.label()}")
            refresh()
        }
        return removed
    }

    // ---- DHT bootstrap nodes ---------------------------------------------------

    fun dhtNodes(): List<DhtNode> = dhtNodeStore.nodes()

    /** Always contains at least one node. */
    fun selectedDhtNodes(): List<DhtNode> = dhtNodeStore.selected()

    fun setDhtNodeSelected(node: DhtNode, selected: Boolean): Boolean {
        if (!dhtNodeStore.setSelected(node, selected)) return false
        applyDhtNodeSelection(republish = true)
        val action = if (selected) "selected" else "unselected"
        val active = selectedDhtNodes().joinToString(", ") { it.label() }
        log("dht: $action ${node.label()}; active: $active")
        refresh()
        return true
    }

    fun addDhtNode(value: String): Boolean {
        val parsed = DhtNode.parse(value) ?: return false
        if (!dhtNodeStore.add(parsed)) return false
        dhtNodeStore.setSelected(parsed, true)
        applyDhtNodeSelection(republish = true)
        log("dht: saved and selected ${parsed.label()}")
        refresh()
        return true
    }

    fun removeDhtNode(node: DhtNode): Boolean {
        val normalized = DhtNode.parse(node.label()) ?: return false
        val wasSelected = selectedDhtNodes().any { it.label() == normalized.label() }
        if (!dhtNodeStore.remove(normalized)) return false
        if (wasSelected) applyDhtNodeSelection(republish = true)
        log("dht: removed ${normalized.label()}")
        refresh()
        return true
    }

    private fun configuredDhtBootstrap(): List<Pair<String, Int>> =
        selectedDhtNodes().map { it.host to it.port }

    private fun applyDhtNodeSelection(republish: Boolean) {
        endpointDht.setBootstrap(configuredDhtBootstrap())
        if (republish) publishEndpointRecords(reason = "DHT node")
    }

    /** Invalidates an in-flight test and any result it may still produce. */
    private fun discardNatResult() {
        natRun.incrementAndGet()
        natDiagnostics.cancel()
        lastNat = null
        stunPublic = null
        stunPublicAtEpochMs = 0L
    }

    /**
     * The public address STUN last reported, used only for a short time so a
     * stale measurement never leaks into advertised endpoints. STUN itself is
     * opt-in; nothing here runs unless the user enabled it.
     */
    private fun stunPublicAddress(): String? {
        val address = stunPublic ?: return null
        if (System.currentTimeMillis() - stunPublicAtEpochMs > STUN_PUBLIC_TTL_MS) return null
        return address
    }

    private fun cancelNatAuto() {
        natAutoJob?.cancel()
        natAutoJob = null
    }

    /**
     * Automatic refresh. It only runs when the user has enabled STUN, so no
     * probe happens from a default install.
     */
    private fun scheduleNatAuto(reason: String) {
        if (!started || !options.stun || connectionsSuspended || identityLocked) return
        cancelNatAuto()
        natAutoJob = scope.launch {
            // Network callbacks arrive in bursts (Wi-Fi, mobile, VPN); wait for
            // the default route to settle before probing.
            delay(2_000)
            if (!started || !options.stun) return@launch
            log("stun: automatic test ($reason)")
            runCatching { runNatDiagnostics() }
                .onFailure {
                    if (it is kotlinx.coroutines.CancellationException) throw it
                    log("stun: automatic test failed: ${it.message}")
                }
        }
    }

    /**
     * Runs an explicit STUN/NAT test. It never runs on startup and never runs
     * while STUN is disabled; the settings toggle is the only switch.
     *
     * iroh is not replaced here: its endpoint already owns direct-address
     * discovery and NAT traversal for real connections. We only read the
     * addresses it currently advertises so the diagnostic can label their
     * source. No Iroh setting, relay or discovery service is changed.
     */
    suspend fun runNatDiagnostics(): NatDiagnostics {
        if (connectionsSuspended) {
            return NatDiagnostics.disabled(localAddresses())
                .copy(
                    error = "Connections are suspended",
                    notes = listOf("Connections are suspended"),
                )
        }
        val token = natRun.incrementAndGet()
        val local = localAddresses()
        val direct = if (options.iroh) iroh.directAddresses() else emptyList()
        val relay = if (options.iroh) iroh.relayUrl() else null
        val upnp = nat.externalEndpoint()?.label()
        val result = natDiagnostics.run(
            enabled = options.stun,
            servers = stunStore.servers(),
            selected = stunStore.selected(),
            localAddresses = local,
            irohDirect = direct,
            irohRelay = relay,
            upnp = upnp,
        )
        // A settings change or a newer test supersedes this result.
        if (token != natRun.get()) return result
        lastNat = result
        if (result.publicAddress != null) {
            stunPublic = result.publicAddress
            stunPublicAtEpochMs = System.currentTimeMillis()
        } else {
            stunPublic = null
            stunPublicAtEpochMs = 0L
        }
        log(
            "stun: public mapping ${if (result.publicAddress != null) "found at ${result.publicAddress}" else "unavailable"}, " +
                "nat=${result.nat} (${result.natConfidence.label})",
        )
        refresh()
        return result
    }

    fun lastNatDiagnostics(): NatDiagnostics? = lastNat

    fun setDisplayName(value: String) {
        profile.displayName = value
        refresh()
    }

    fun setDeviceAlias(contactId: String, alias: String) {
        devices.setAlias(contactId, alias)
        refresh()
    }

    /**
     * Renames a local contact. A device that is its own contact may not have a
     * contact row yet, so ensure one before renaming it.
     */
    fun renameContact(localContactId: String, name: String) {
        val cleaned = name.trim().take(40)
        if (cleaned.isEmpty()) return
        contacts.ensure(localContactId, cleaned)
        contacts.rename(localContactId, cleaned)
        refresh()
    }

    fun moveDeviceToContact(contactId: String, localContactId: String) {
        val device = devices.get(contactId) ?: return
        val previousContact = device.localContactId.ifBlank { device.contactId }
        val target = contacts.get(localContactId) ?: return
        devices.assignContact(contactId, localContactId, target.name)
        devices.clearContactMetadata(contactId)
        if (target.blocked != device.blocked) devices.setBlocked(contactId, target.blocked)
        if (previousContact != localContactId && devicesOf(previousContact).isEmpty()) {
            contacts.remove(previousContact)
        }
        refresh()
    }

    /**
     * Folds one contact into another. Every device of [sourceId] is moved to
     * [targetId], then the source contact is removed. The target keeps its
     * own name and photo, but adopts the source photo or phone link when it
     * has none, and blocking is merged conservatively.
     */
    fun mergeContacts(sourceId: String, targetId: String) {
        if (sourceId == targetId) return
        val source = contacts.get(sourceId) ?: return
        val target = contacts.get(targetId) ?: return
        val blocked = target.blocked || source.blocked
        // Move the devices first: removing the source contact while it still
        // owns devices would make the next snapshot recreate it.
        devicesOf(sourceId).forEach { device ->
            devices.assignContact(device.contactId, targetId, target.name)
            devices.clearContactMetadata(device.contactId)
            if (device.blocked != blocked) devices.setBlocked(device.contactId, blocked)
        }
        contacts.merge(sourceId, targetId)
        log("contact: merged $sourceId into $targetId")
        refresh()
    }

    fun localContactIdOf(contactId: String): String? =
        devices.get(contactId)?.let { it.localContactId.ifBlank { it.contactId } }

    /**
     * Offers the optional contact step for a device that still sits in its
     * own default contact. The device exists and its request is already sent,
     * so this only changes how it is filed; dismissing keeps it separate.
     */
    fun offerContact(contactId: String) {
        if (!uiVisible) return
        val device = devices.get(contactId) ?: return
        if (device.blocked) return
        if (localContactIdOf(contactId) != contactId) return
        val hasOtherContacts = devices.all()
            .groupBy { it.localContactId.ifBlank { it.contactId } }
            .any { (localContactId, contactDevices) ->
                localContactId != contactId &&
                    !(contacts.get(localContactId)?.blocked ?: contactDevices.all { it.blocked })
            }
        if (!hasOtherContacts) return
        pendingContactOffer = contactId
        refresh()
    }

    /** Leaves the just-added device as its own contact, as it was before. */
    fun dismissContactOffer() {
        if (pendingContactOffer == null) return
        pendingContactOffer = null
        refresh()
    }

    /** Splits one device out into its own local contact. */
    fun detachDevice(contactId: String) {
        val device = devices.get(contactId) ?: return
        val previousContact = device.localContactId.ifBlank { contactId }
        contacts.ensure(
            localContactId = contactId,
            name = device.alias.ifBlank { device.displayName },
            blocked = contacts.get(previousContact)?.blocked == true,
            createdAtEpochMs = device.addedAtEpochMs,
        )
        devices.assignContact(contactId, contactId, device.alias.ifBlank { device.displayName })
        devices.clearContactMetadata(contactId)
        if (previousContact != contactId && devicesOf(previousContact).isEmpty()) {
            contacts.remove(previousContact)
        }
        refresh()
    }

    fun setContactAvatar(localContactId: String, path: String) {
        contacts.setAvatar(localContactId, path)
        refresh()
    }

    fun clearContactAvatar(localContactId: String, phoneHash: String) {
        contacts.clearAvatar(localContactId, phoneHash)
        refresh()
    }

    fun applyContactPhotoSync(
        localContactId: String,
        path: String,
        origin: String,
        syncedHash: String,
        phoneHash: String,
        setByUs: Boolean,
    ) {
        contacts.applyPhotoSync(localContactId, path, origin, syncedHash, phoneHash, setByUs)
        refresh()
    }

    fun linkContactPhoneContact(localContactId: String, phoneContactId: Long, phoneContactName: String) {
        contacts.setPhoneContact(localContactId, phoneContactId, phoneContactName)
        refresh()
    }

    fun unlinkContactPhoneContact(localContactId: String) {
        contacts.clearPhoneContact(localContactId)
        refresh()
    }

    // Device-scoped wrappers keep older call sites working while the UI moves
    // to contact-level photos and phone links.
    fun setDeviceAvatar(contactId: String, path: String) {
        localContactIdOf(contactId)?.let { setContactAvatar(it, path) }
    }

    fun clearDeviceAvatar(contactId: String, phoneHash: String) {
        localContactIdOf(contactId)?.let { clearContactAvatar(it, phoneHash) }
    }

    fun applyDevicePhotoSync(
        contactId: String,
        path: String,
        origin: String,
        syncedHash: String,
        phoneHash: String,
        setByUs: Boolean,
    ) {
        localContactIdOf(contactId)?.let {
            applyContactPhotoSync(it, path, origin, syncedHash, phoneHash, setByUs)
        }
    }

    fun linkDevicePhoneContact(contactId: String, phoneContactId: Long, phoneContactName: String) {
        localContactIdOf(contactId)?.let { linkContactPhoneContact(it, phoneContactId, phoneContactName) }
    }

    fun devicePublicKeyBase64(contactId: String): String? =
        devices.get(contactId)?.publicKey
            ?.let { Base64.encodeToString(it, Base64.NO_WRAP) }

    /**
     * Imports an identity that was saved into one of the user's phone devices.
     * The key is validated against the ContactID before anything is stored.
     */
    fun importDevice(
        contactId: String,
        displayName: String,
        publicKey: ByteArray,
        fromPhoneLink: Boolean = false,
    ): AddDeviceResult {
        if (contactId == identity.contactId) return AddDeviceResult.Invalid("that is this device")
        if (!fromPhoneLink && !canImportPhonebookDevice(contactId)) {
            return AddDeviceResult.Invalid("not in the restored device book")
        }
        devices.resolve(contactId)?.takeIf { it.contactId != contactId }?.let { moved ->
            return AddDeviceResult.AlreadyExists(moved)
        }
        val result = devices.add(
            contactId = contactId,
            displayName = displayName,
            publicKey = publicKey,
            endpoint = null,
            approved = true,
        )
        if (result is AddDeviceResult.Added) {
            log("device: imported ${result.device.displayName} from the phonebook")
        }
        refresh()
        return result
    }

    /**
     * After a restore, the restored device book is authoritative. Phonebook
     * identities that were not part of it are only linked when they already
     * exist, never added as new devices automatically.
     */
    fun canImportPhonebookDevice(contactId: String): Boolean {
        if (!phonebookPrefs.getBoolean(KEY_PHONEBOOK_RESTORE_ONLY, false)) return true
        return devices.resolve(contactId) != null
    }

    fun exportIdentity(password: String): String {
        pruneRetiredLocalKeys()
        return IdentityBackup.encode(identity, displayName(), password)
    }

    /** Full backup: identity, devices, settings and app settings together. */
    fun exportBackup(password: String): String = exportBackup(password, IdentityBackup.Selection())

    /**
     * Builds a backup bundle. Backups always contain every section; the
     * selection parameter is retained only for source compatibility.
     */
    @Suppress("UNUSED_PARAMETER")
    fun exportBackup(password: String, selection: IdentityBackup.Selection): String {
        if (password.isBlank()) {
            throw IllegalArgumentException("A backup needs a password")
        }
        pruneRetiredLocalKeys()
        val contactsJson = JSONArray().apply { devices.all().forEach { put(it.toBackupJson()) } }
        return IdentityBackup.encode(
            IdentityBackup.Bundle(
                identity = identity,
                displayName = displayName(),
                contacts = contactsJson,
                settings = exportSettings(),
                appSettings = exportAppSettings(),
            ),
            password,
        )
    }

    /** Restores every section in the backup. */
    fun restoreBackup(code: String, password: String): Result<RestoreSummary> =
        restoreBackup(code, password, IdentityBackup.Selection())

    /**
     * Restores the selected sections from a backup bundle. A restore is a
     * full replacement for the selected sections: previous devices, removal
     * records, contacts and settings are cleared before backup data is applied.
     *
     * Contacts restored without identity keys become unpaired address-book
     * entries; they must be paired fresh. An identity restore overwrites the
     * local identity, so the caller must restart the process before using the
     * engine again.
     */
    fun restoreBackup(
        code: String,
        password: String,
        selection: IdentityBackup.Selection,
    ): Result<RestoreSummary> = runCatching {
        require(selection.any) { "Choose something to restore" }
        val bundle = IdentityBackup.decode(code, password).getOrThrow()
        if (selection.identity && !bundle.hasIdentity) {
            throw IllegalArgumentException("This backup has no identity")
        }
        if (selection.contacts && !bundle.hasContacts) {
            throw IllegalArgumentException("This backup has no devices")
        }
        if (selection.settings && !bundle.hasSettings) {
            throw IllegalArgumentException("This backup has no settings")
        }
        if (selection.appSettings && !bundle.hasAppSettings) {
            throw IllegalArgumentException("This backup has no app settings")
        }

        restoringBackup = true
        try {
            val wasLocked = identityLocked
            val liveIdentity = identity
            val backupIdentity = bundle.identity
            if (selection.contacts) {
                connections.disconnectAll("restored from backup")
                streams.values.toList().forEach { resetStreamHandle(it, "restored from backup") }
                closedRemoteStreams.clear()
                remoteApps.clear()
                appLinkContacts.clear()
                appConnectionTypes.clear()
                contactBytesSent.clear()
                contactBytesReceived.clear()
                devices.clearAll()
                contacts.clearAll()
                clearAvatarFiles()
            }
            if (selection.settings) clearSettingsState()

            var identityRestored = false
            var restoredIdentity: Identity? = null
            if (selection.identity) {
                // Restoring never makes the backed-up key active again: a
                // fresh key pair becomes current. Old key pairs are kept only
                // for devices that still know them and pruned below.
                val successor = Identity.successorOf(
                    backupIdentity!!,
                    alsoRetired = listOf(liveIdentity),
                )
                Identity.persist(appContext, successor)
                restoredIdentity = successor
                // Restoring identity also clears a moved-identity lock from an
                // older installation, since the user supplied a newer backup.
                identityLocked = false
                prefs.edit().remove(KEY_IDENTITY_LOCKED).apply()
                identityRestored = true
                // The running engine still holds the old identity in memory. Stop
                // all transports and background reconnects now so it cannot
                // connect with the old key or write runtime endpoint state before
                // the user restarts Mithaq.
                stop()
                log(
                    "identity: restored as new device key ${successor.contactId}; " +
                        "restart required",
                )
            }
            val legacyAwaitingKnownKeyId = backupIdentity?.previousKeys?.lastOrNull()?.contactId
            val contactsRestored = if (selection.contacts) {
                devices.restoreFromBackup(
                    bundle.contacts!!,
                    unpaired = !identityRestored,
                    awaitingMyRotation = identityRestored,
                    defaultKnownLocalKeyId = backupIdentity?.contactId,
                    legacyAwaitingKnownLocalKeyId = legacyAwaitingKnownKeyId,
                )
            } else {
                0
            }
            if (selection.contacts) {
                phonebookPrefs.edit()
                    .putBoolean(KEY_PHONEBOOK_RESTORE_ONLY, true)
                    .apply()
            }
            if (identityRestored) {
                // Any device that was already on this device also still knows an
                // old key and must learn the new one on its next handshake, even
                // when the devices section was not selected.
                devices.markAllAwaitingMyRotation(
                    defaultKnownLocalKeyId = liveIdentity.contactId,
                    legacyAwaitingLocalKeyId =
                        liveIdentity.previousKeys.lastOrNull()?.contactId,
                )
            }
            var settingsRestored = false
            if (selection.settings) {
                importSettings(bundle.settings!!)
                settingsRestored = true
            }
            // The old identity lock only survives a restore that kept settings and
            // did not replace the identity.
            if (!identityRestored && wasLocked && selection.settings) {
                identityLocked = true
                prefs.edit().putBoolean(KEY_IDENTITY_LOCKED, true).apply()
            }
            if (selection.identity || selection.settings) {
                profile.displayName = bundle.displayName
            }
            val appSettingsRestored = if (selection.appSettings) {
                importAppSettings(bundle.appSettings!!)
            } else {
                0
            }
            // Delete every old local key pair that no restored device still
            // needs. This both trims what was persisted above and removes
            // leftovers when only devices were replaced.
            synchronized(identityPruneLock) {
                pruneRetiredLocalKeysLocked(restoredIdentity ?: identity)
            }
            refresh()
            RestoreSummary(
                identityRestored = identityRestored,
                contactsRestored = contactsRestored,
                contactsUnpaired = selection.contacts && !identityRestored,
                settingsRestored = settingsRestored,
                appSettingsRestored = appSettingsRestored,
            )
        } finally {
            restoringBackup = false
        }
    }

    private fun clearAvatarFiles() {
        val dir = java.io.File(appContext.filesDir, "avatars")
        runCatching { dir.listFiles()?.forEach { it.delete() } }
    }

    /**
     * Drops all restorable settings and app-access state before applying a
     * settings backup, so values that were not in the backup do not survive.
     */
    private fun clearSettingsState() {
        relayStore.importState(JSONObject())
        servers.importState(JSONObject())
        stunStore.importState(JSONObject())
        val keepSuspended = connectionsSuspended
        prefs.edit()
            .clear()
            .putInt(KEY_APP_ACCESS_SCHEMA, 2)
            .putBoolean(KEY_CONNECTIONS_SUSPENDED, keepSuspended)
            .commit()
        synchronized(approvedApps) { approvedApps.clear() }
        synchronized(revokedApps) { revokedApps.clear() }
        appApprovedAt.clear()
        appLastActive.clear()
        appConnectionTypes.clear()
        appLinkContacts.clear()
        remoteApps.clear()
        contactBytesSent.clear()
        contactBytesReceived.clear()
        discoverable = true
        identityLocked = false
        mithaqDrop = false
        options = ConnectionOptions()
        photoSync = PhotoSyncMode.OFF
    }

    /**
     * Writes a restored identity over the current one. The caller must restart
     * the process so the engine binds the new key before using it.
     */
    fun restoreIdentity(code: String, password: String): Result<Unit> = restoreBackup(
        code,
        password,
        IdentityBackup.Selection(
            identity = true,
            contacts = false,
            settings = false,
            appSettings = false,
        ),
    ).map { }

    private fun exportSettings(): JSONObject {
        val mithaq = JSONObject()
            .put(KEY_DISCOVERABLE, discoverable)
            .put(KEY_MITHAQ_DROP, mithaqDrop)
            .put(KEY_PHOTO_SYNC, photoSync.name)
            .put(KEY_USE_BLUETOOTH, options.bluetooth)
            .put(KEY_AUTO_BLUETOOTH, options.autoBluetooth)
            .put(KEY_BLUETOOTH_HIGH_POWER, options.bluetoothHighPower)
            .put(KEY_USE_WIFI, options.wifi)
            .put(KEY_AUTO_WIFI, options.autoWifi)
            .put(KEY_USE_WIFI_DIRECT, options.wifiDirect)
            .put(KEY_USE_RENDEZVOUS, options.rendezvous)
            .put(KEY_USE_IROH, options.iroh)
            .put(KEY_USE_RELAY, options.relay)
            .put(KEY_USE_SIGNALING, options.signaling)
            .put(KEY_USE_WIFI_AWARE, options.wifiAware)
            .put(KEY_USE_TCP_FALLBACK, options.tcpFallback)
            .put(KEY_USE_ENDPOINT_REFRESH, options.endpointRefresh)
            .put(KEY_USE_IROH_DISCOVERY, options.irohDiscovery)
            .put(KEY_USE_STUN, options.stun)
        return JSONObject()
            .put("mithaq", mithaq)
            .put("relays", relayStore.exportState())
            .put("servers", servers.exportState())
            .put("stun", stunStore.exportState())
            .put("dht", dhtNodeStore.exportState())
            .put("appAccess", exportAppAccess())
    }

    private fun exportAppAccess(): JSONObject = AppAccessPolicy(
        approved = synchronized(approvedApps) { approvedApps.toSet() },
        revoked = synchronized(revokedApps) { revokedApps.toSet() },
        approvedAt = HashMap(appApprovedAt),
    ).toJson()

    private fun importSettings(settings: JSONObject) {
        settings.optJSONObject("relays")?.let { relayStore.importState(it) }
        settings.optJSONObject("servers")?.let { servers.importState(it) }
        settings.optJSONObject("stun")?.let { stunStore.importState(it) }
        settings.optJSONObject("dht")?.let { dhtNodeStore.importState(it) }
        val values = settings.optJSONObject("mithaq")
        if (values != null) {
            val next = ConnectionOptions(
                bluetooth = values.optBoolean(KEY_USE_BLUETOOTH, options.bluetooth),
                autoBluetooth = values.optBoolean(KEY_AUTO_BLUETOOTH, options.autoBluetooth),
                bluetoothHighPower = values.optBoolean(
                    KEY_BLUETOOTH_HIGH_POWER,
                    options.bluetoothHighPower,
                ),
                wifi = values.optBoolean(KEY_USE_WIFI, options.wifi),
                autoWifi = values.optBoolean(KEY_AUTO_WIFI, options.autoWifi),
                wifiDirect = values.optBoolean(KEY_USE_WIFI_DIRECT, options.wifiDirect),
                rendezvous = values.optBoolean(KEY_USE_RENDEZVOUS, options.rendezvous),
                iroh = values.optBoolean(KEY_USE_IROH, options.iroh),
                relay = values.optBoolean(KEY_USE_RELAY, options.relay),
                signaling = values.optBoolean(KEY_USE_SIGNALING, options.signaling),
                wifiAware = values.optBoolean(KEY_USE_WIFI_AWARE, options.wifiAware),
                tcpFallback = values.optBoolean(KEY_USE_TCP_FALLBACK, options.tcpFallback),
                endpointRefresh = values.optBoolean(
                    KEY_USE_ENDPOINT_REFRESH,
                    options.endpointRefresh,
                ),
                irohDiscovery = values.optBoolean(
                    KEY_USE_IROH_DISCOVERY,
                    options.irohDiscovery,
                ),
                stun = values.optBoolean(KEY_USE_STUN, options.stun),
            )
            setConnectionOptions(next)
            val visible = values.optBoolean(KEY_DISCOVERABLE, discoverable)
            setDiscoverable(visible)
            val mode = if (values.has(KEY_PHOTO_SYNC)) {
                runCatching {
                    PhotoSyncMode.valueOf(values.optString(KEY_PHOTO_SYNC, PhotoSyncMode.OFF.name))
                }.getOrDefault(PhotoSyncMode.OFF)
            } else {
                PhotoSyncMode.OFF
            }
            setPhotoSync(mode)
            val drop = values.optBoolean(KEY_MITHAQ_DROP, mithaqDrop)
            setMithaqDrop(drop)
        }
        val appAccess = settings.optJSONObject("appAccess")
            ?.let(AppAccessPolicy::fromJson)
            ?: AppAccessPolicy()
        applyDhtNodeSelection(republish = false)
        applyRestoredAppAccess(appAccess)
        ensureRelaySelection()
        syncRelays()
        refresh()
        log("settings: restored from backup")
    }

    /**
     * Applies the per-app access policy from a settings restore, persists it
     * and tells any running dependent apps how their access changed.
     */
    private fun applyRestoredAppAccess(policy: AppAccessPolicy) {
        synchronized(approvedApps) {
            approvedApps.clear()
            approvedApps.addAll(policy.approved)
        }
        synchronized(revokedApps) {
            revokedApps.clear()
            revokedApps.addAll(policy.revoked)
        }
        appApprovedAt.clear()
        appApprovedAt.putAll(policy.approvedAt)
        val edit = prefs.edit()
            .putStringSet(KEY_APPROVED_APPS, policy.approved)
            .putStringSet(KEY_REVOKED_APPS, policy.revoked)
        prefs.all.keys
            .filter { it.startsWith(KEY_APP_APPROVED_AT_PREFIX) }
            .forEach { edit.remove(it) }
        policy.approvedAt.forEach { (appId, approvedAt) ->
            edit.putLong(KEY_APP_APPROVED_AT_PREFIX + appId, approvedAt)
        }
        // A restore that replaces the identity kills the process to restart
        // with the new key. Commit synchronously so approved apps survive the
        // restart instead of racing the pending async write.
        if (!edit.commit()) {
            log("app: could not persist restored access")
        }

        for ((appId, app) in callbacks) {
            val state = applicationState(appId)
            if (state != STATE_REGISTERED) {
                resetStreamsForApp(appId, "access restored")
            }
            runCatching { app.callback.onServiceState(state) }
            if (state == STATE_REGISTERED) {
                connections.allSessions().forEach { session ->
                    runCatching {
                        app.callback.onConnectionTypeChanged(
                            session.contactId,
                            connectionType(session.contactId),
                        )
                    }
                }
            }
        }
        connections.broadcastAvailability()
        log(
            "app: restored access (${policy.approved.size} approved, " +
                "${policy.revoked.size} revoked)",
        )
    }

    /**
     * Opaque, namespaced settings supplied by dependent apps. Mithaq stores
     * and returns this JSON without interpreting it; app payloads and secrets
     * must never be placed here.
     */
    private fun exportAppSettings(): JSONObject = JSONObject()

    private fun importAppSettings(settings: JSONObject): Int = settings.length()

    fun inviteCode(advertisedName: String = displayName()): String {
        val endpoints = buildList {
            if (transport.port > 0) {
                // Advertise every routable address, including global IPv6: a
                // native IPv6 path needs no NAT and is the best chance of a
                // direct connection across the internet.
                localAddresses()
                    .filterNot { it.startsWith("fe80", ignoreCase = true) }
                    .forEach { add(Endpoint(it, transport.port)) }
            }
        }
        return InviteCode.create(
            contactId = identity.contactId,
            displayName = advertisedName,
            publicKey = identity.publicKey,
            endpoints = endpoints,
            // Carrying the ticket makes an invite work across the internet
            // without any rendezvous server, as long as Iroh is on.
            irohTicket = if (options.iroh) localIrohTicket() else null,
            deviceKind = localDeviceKind.id,
            signingKey = identity.signingPublicKey,
        )
    }

    /**
     * The small QR/paste card shown on the Share screen: public identity keys
     * plus the current pairing code when one is available.
     */
    fun shareCode(pairingCode: String? = null): String = InviteCode.createCompact(
        contactId = identity.contactId,
        displayName = displayName(),
        publicKey = identity.publicKey,
        signingKey = identity.signingPublicKey,
        pairingCode = pairingCode,
        deviceKind = localDeviceKind.id,
    )

    /** Share screen is open, so unknown peers carrying our ID may reach us. */
    fun beginShareWindow() {
        shareScreenOpen = true
    }

    fun endShareWindow() {
        shareScreenOpen = false
    }

    fun addDevice(code: String): AddDeviceResult {
        if (connectionsSuspended) return AddDeviceResult.Invalid("Connections are suspended")
        val parsed = runCatching { InviteCode.parse(code) }
            .getOrElse { return AddDeviceResult.Invalid(it.message ?: "invalid invite code") }
        if (parsed.contactId == identity.contactId) {
            return AddDeviceResult.Invalid("that is this device's own invite code")
        }
        return devices.addFromInvite(parsed)
    }

    /**
     * Adds a peer learned from a nearby discovery card. The card's key is
     * pinned, its ContactID is re-derived from the key, and the observed
     * endpoint is stored so the first connection can start immediately.
     */
    fun addNearby(contactId: String): String {
        if (connectionsSuspended) return "SUSPENDED"
        if (contactId == identity.contactId) return "SELF"
        val peer = discovery.known().firstOrNull { it.contactId == contactId }
            ?: return "UNKNOWN"
        val key = runCatching { Base64.decode(peer.publicKeyBase64, Base64.NO_WRAP) }.getOrNull()
            ?: return "INVALID"
        if (key.size != 32 || ContactId.fromPublicKey(key) != contactId) return "INVALID"
        val signingKey = runCatching { Base64.decode(peer.signingKeyBase64, Base64.NO_WRAP) }
            .getOrNull()
            ?.takeIf { it.size == 32 }
        val result = devices.add(
            contactId,
            peer.displayName,
            key,
            peer.endpoint,
            approved = false,
            pendingOutgoing = true,
            deviceKind = peer.deviceKind,
            signingKey = signingKey,
        )
        return when (result) {
            is AddDeviceResult.Added -> {
                log("device: added ${result.device.displayName} from nearby; request pending")
                // Storing a pending outgoing device is not enough: keep
                // dialling the peer until the approval request gets through.
                requestConnection(contactId)
                "ADDED"
            }
            is AddDeviceResult.AlreadyExists -> {
                devices.updateEndpoint(contactId, peer.endpoint)
                requestConnection(contactId)
                "EXISTS"
            }
            is AddDeviceResult.Invalid -> "INVALID"
        }
    }

    /**
     * True while this device should accept an unknown peer: either the user
     * turned on nearby visibility, or they just created a pairing code and the
     * other side is expected to arrive over the internet.
     */
    private fun isVisible(): Boolean = discoverable || pairingOpen() || hotspotSharing

    private fun pairingOpen(): Boolean =
        shareScreenOpen || pairingWindowUntil > System.currentTimeMillis()

    /**
     * A pairing code is only useful when the other device can dial this phone:
     * either a selected relay carries the ticket, or iroh advertises a public
     * direct address. Creating a code without either just leaves the other side
     * with an address that cannot be reached.
     */
    private fun hasUsablePairingPath(): Boolean {
        if (options.relay && enabledRelayUrls().isNotEmpty()) return true
        return runCatching {
            val ticket = JSONObject(iroh.ticket() ?: return@runCatching false)
            val addrs = ticket.optJSONArray("addrs") ?: return@runCatching false
            (0 until addrs.length()).any { isPublicHost(hostOfLabel(addrs.optString(it))) }
        }.getOrDefault(false)
    }

    /**
     * The full internet ticket: iroh's dial address plus this device's Mithaq
     * identity, so a code can introduce both halves in one step.
     */
    private fun localIrohTicket(): String? {
        val base = iroh.ticket() ?: return null
        return runCatching {
            val tcp = publicTcpEndpoints()
            val withTcp = com.iamfaizankhalid.mithaq.core.net.TcpFallback.attach(base, tcp)
            // Never route this through the engine log: the snapshot contains
            // the invite code, so logging here would rebuild the snapshot and
            // call this function again.
            if (tcp != lastTicketTcp) {
                lastTicketTcp = tcp
                android.util.Log.d("Mithaq", "ticket: tcp=$tcp")
            }
            org.json.JSONObject(withTcp)
                .put("v", 1)
                .put("cid", identity.contactId)
                .put("pk", Base64.encodeToString(identity.publicKey, Base64.NO_WRAP))
                .put("sign", Base64.encodeToString(identity.signingPublicKey, Base64.NO_WRAP))
                .put("name", displayName())
                .put("kind", localDeviceKind.id)
                .toString()
        }.getOrNull()
    }

    /**
     * Publishes this device's signed, short-lived endpoint record for each
     * approved device under that pair's DHT target. There is no timer and no
     * background refresh: it runs on startup, network changes, explicit
     * connection/app events and foreground. Event-triggered refreshes are
     * throttled so frequent stream opens do not flood the DHT, while a record
     * is renewed well before its TTL expires.
     *
     * A publish that is not confirmed gets a few bounded retries with growing
     * delays attached to this trigger. Any new trigger cancels the old job
     * and starts fresh; stopping or suspending connections cancels it too.
     */
    private fun publishEndpointRecords(
        reason: String = "state",
        minIntervalMs: Long = 0L,
    ) {
        if (connectionsSuspended || identityLocked) return
        if (!options.endpointRefresh || !options.iroh) return
        val now = System.currentTimeMillis()
        synchronized(endpointPublishLock) {
            if (minIntervalMs > 0L &&
                (endpointPublishJob?.isActive == true ||
                    now - lastEndpointPublishStartedAt < minIntervalMs)
            ) {
                return
            }
            lastEndpointPublishStartedAt = now
            clearEndpointPublishRetry()
            endpointPublishJob?.cancel()
            endpointPublishJob = scope.launch(Dispatchers.IO) {
                val retry = EndpointPublishRetry()
                while (true) {
                    if (connectionsSuspended || identityLocked ||
                        !options.endpointRefresh || !options.iroh
                    ) {
                        return@launch
                    }
                    log("endpoint refresh: publishing ($reason)")
                    val attempt = publishEndpointRecordOnce(reason)
                    recordEndpointPublish(reason, attempt)
                    if (attempt.confirmed) {
                        retry.reset()
                        return@launch
                    }
                    if (connectionsSuspended || identityLocked ||
                        !options.endpointRefresh || !options.iroh
                    ) {
                        return@launch
                    }
                    val waitMs = retry.nextDelayMs()
                    if (waitMs == null) {
                        recordEndpointPublish(reason, attempt, exhausted = true)
                        log("endpoint refresh: publish remains unconfirmed; retries exhausted ($reason)")
                        return@launch
                    }
                    val retryAt = System.currentTimeMillis() + waitMs
                    lastEndpointPublish = lastEndpointPublish?.copy(
                        retrying = true,
                        retryAtEpochMs = retryAt,
                    )
                    log("endpoint refresh: publish unconfirmed; retrying in ${waitMs / 1_000}s ($reason)")
                    delay(waitMs)
                }
            }
        }
    }

    private fun recordEndpointPublish(
        reason: String,
        attempt: EndpointPublishAttempt,
        exhausted: Boolean = false,
    ) {
        lastEndpointPublish = EndpointPublishStatus(
            atEpochMs = System.currentTimeMillis(),
            reason = reason,
            confirmed = attempt.confirmed,
            stored = attempt.stored,
            skipped = attempt.skipped,
            failed = attempt.failed,
            stage = attempt.stage,
            retrying = false,
            retryAtEpochMs = null,
            exhausted = exhausted,
        )
    }

    private fun clearEndpointPublishRetry() {
        lastEndpointPublish = lastEndpointPublish?.let { status ->
            if (!status.retrying) status else status.copy(retrying = false, retryAtEpochMs = null)
        }
    }

    /** One publish attempt; confirmed only when every eligible device is stored or already current. */
    private suspend fun publishEndpointRecordOnce(reason: String): EndpointPublishAttempt {
        if (!iroh.awaitReady(15_000)) {
            log("endpoint refresh: iroh not ready; publish unconfirmed ($reason)")
            return EndpointPublishAttempt(false, stage = "iroh not ready")
        }
        if (connectionsSuspended) {
            return EndpointPublishAttempt(false, stage = "connections suspended")
        }
        // Never publish a relay-less record while Iroh is still waiting
        // to attach a home relay; peers would overwrite their saved
        // ticket and stop dialling the relay. A device whose preferred
        // relay is unreachable needs time for the staged fallback relay
        // to win home-relay selection, hence the longer bounded wait.
        if (!iroh.awaitPublishReady(ENDPOINT_PUBLISH_READY_MS)) {
            log("endpoint refresh: relay not attached; publish unconfirmed ($reason)")
            return EndpointPublishAttempt(false, stage = "relay not attached")
        }
        if (connectionsSuspended) {
            return EndpointPublishAttempt(false, stage = "connections suspended")
        }
        val ticket = localIrohTicket() ?: run {
            log("endpoint refresh: no local ticket; publish unconfirmed ($reason)")
            return EndpointPublishAttempt(false, stage = "no local ticket")
        }
        val local = localEndpointPublication(ticket) ?: run {
            log("endpoint refresh: could not build local endpoint; publish unconfirmed ($reason)")
            return EndpointPublishAttempt(false, stage = "no local endpoint")
        }
        val result = endpointDirectory.publishAll(local)
        if (!result.confirmed) {
            log("endpoint refresh: ${result.failed} device(s) unconfirmed ($reason)")
            return EndpointPublishAttempt(
                confirmed = false,
                stored = result.stored,
                skipped = result.skipped,
                failed = result.failed,
                stage = "DHT unconfirmed",
            )
        }
        return EndpointPublishAttempt(
            confirmed = true,
            stored = result.stored,
            skipped = result.skipped,
            stage = "confirmed",
        )
    }

    private fun localEndpointPublication(ticket: String): LocalEndpoint? = runCatching {
        val json = JSONObject(ticket)
        val endpointId = json.getString("id")
        val relay = json.optString("relay").takeIf { it.isNotEmpty() }
        val addrs = buildList {
            val array = json.optJSONArray("addrs") ?: JSONArray()
            for (index in 0 until array.length()) {
                add(array.optString(index))
            }
        }
        val tcp = TcpFallback.endpoints(ticket).map { it.label() }
        LocalEndpoint(
            endpointId = endpointId,
            relay = relay,
            relays = if (options.relay || options.signaling) enabledRelayUrls() else emptyList(),
            directAddresses = addrs,
            tcpAddresses = tcp,
        )
    }.onFailure { log("endpoint refresh: could not read local ticket: ${it.message}") }.getOrNull()

    /**
     * Public addresses where the plain Mithaq TCP listener can be dialled:
     * the router's mapped IPv4 port (when PCP, NAT-PMP or UPnP succeeded) and
     * every globally routable IPv6 address, which needs no mapping. These ride
     * inside the ticket so a peer can fall back to TCP when UDP is blocked.
     */
    fun publicTcpEndpoints(): List<String> {
        val port = transport.port
        if (port <= 0) return emptyList()
        val now = System.currentTimeMillis()
        tcpEndpointsCache?.let { (at, cachedPort, cached) ->
            if (cachedPort == port && now - at < TCP_ENDPOINTS_TTL_MS) return cached
        }
        val result = LinkedHashSet<String>()
        nat.externalEndpoint()?.takeIf { isPublicHost(it.host) }?.let {
            result += com.iamfaizankhalid.mithaq.core.net.TcpFallback.label(it.host, port)
        }
        if (transport.listensOnIpv6) {
            globalIpv6Addresses().forEach {
                result += com.iamfaizankhalid.mithaq.core.net.TcpFallback.label(it, port)
            }
        }
        val list = result.toList()
        tcpEndpointsCache = Triple(now, port, list)
        return list
    }

    // ---- Internet pairing ------------------------------------------------------

    data class PairingOffer(val code: String, val expiresAt: String)

    /** The code currently shown on the Share screen, or null once it expires. */
    fun currentPairingCode(): PairingOffer? {
        val offer = activePairing ?: return null
        val expires = runCatching { Instant.parse(offer.expiresAt).toEpochMilli() }.getOrDefault(0L)
        if (expires <= System.currentTimeMillis()) {
            activePairing = null
            return null
        }
        return offer
    }

    /**
     * Publishes this device's ticket under a short, one-time code. The code is
     * valid for a few minutes and can be used by exactly one other device.
     * Reopening Share reuses it until it expires.
     */
    suspend fun createPairingCode(force: Boolean = false): Result<PairingOffer> = runCatching {
        if (connectionsSuspended) throw IOException("Connections are suspended")
        if (!force) currentPairingCode()?.let { return@runCatching it }
        if (!options.rendezvous) throw java.io.IOException("Rendezvous is disabled in settings")
        if (!options.iroh) throw java.io.IOException("Iroh is disabled in settings")
        if (!iroh.awaitReady(25_000)) throw java.io.IOException("Internet connection is not ready")
        if (!hasUsablePairingPath()) {
            throw java.io.IOException(
                "Another device cannot reach this phone yet. Turn on Relay, " +
                    "or connect to a network with a public address.",
            )
        }
        val ticket = localIrohTicket() ?: throw java.io.IOException("Internet connection is not ready")
        val client = RendezvousClient(servers.selected())
        val offer = client.register(ticket)
        pairingWindowUntil = System.currentTimeMillis() + PAIRING_WINDOW_MS
        activePairing = PairingOffer(offer.code, offer.expiresAt)
        log("pairing: code ${offer.code} created")
        activePairing!!
    }.onFailure { log("pairing: could not create a code: ${it.message}") }

    /**
     * Claims a code and connects to the device behind it. The ticket carries
     * the peer's identity, so the usual device request and approval flow runs
     * unchanged and no manual address entry is needed.
     */
    suspend fun joinWithCode(code: String): Result<DeviceAddOutcome> =
        joinWithPairingCode(code, expected = null)

    /**
     * Handles a compact Share QR/code. When it carries a pairing code, claim it
     * over the internet and verify that the claimed ticket matches the public
     * key pinned in the shared code. If the code is unavailable (expired or
     * offline), fall back to adding the pinned public key so other channels
     * such as the same Wi-Fi can still connect.
     */
    suspend fun joinShareCode(code: String): Result<DeviceAddOutcome> = runCatching {
        if (connectionsSuspended) throw IOException("Connections are suspended")
        val parsed = runCatching { InviteCode.parse(code) }.getOrElse {
            throw java.io.IOException(it.message ?: "invalid share code")
        }
        if (parsed.contactId == identity.contactId) {
            throw java.io.IOException("That is this device's own code")
        }
        val pairingCode = parsed.pairingCode
        if (pairingCode != null) {
            val paired = joinWithPairingCode(pairingCode, expected = parsed)
            if (paired.isSuccess) return@runCatching paired.getOrThrow()
            log(
                "pairing: shared code unavailable, using public key only: " +
                    paired.exceptionOrNull()?.message,
            )
        }
        when (val result = devices.addFromInvite(parsed)) {
            is AddDeviceResult.Added -> DeviceAddOutcome(result.device, true)
            is AddDeviceResult.AlreadyExists -> DeviceAddOutcome(result.device, false)
            is AddDeviceResult.Invalid -> throw java.io.IOException(result.reason)
        }
    }

    private suspend fun joinWithPairingCode(
        code: String,
        expected: InviteCode.Parsed?,
    ): Result<DeviceAddOutcome> = runCatching {
        if (connectionsSuspended) throw IOException("Connections are suspended")
        if (!options.rendezvous) throw java.io.IOException("Rendezvous is disabled in settings")
        val normalized = RendezvousClient.normalizeCode(code)
        if (!iroh.awaitReady(25_000)) throw java.io.IOException("Internet connection is not ready")
        val client = RendezvousClient(servers.selected())
        val raw = client.claim(normalized)
        val ticket = PairingTicket.parse(raw)
            ?: throw java.io.IOException("That code is no longer valid")
        if (ticket.contactId == identity.contactId) {
            throw java.io.IOException("That is this device's own code")
        }
        if (ticket.publicKey.size != 32 ||
            ContactId.fromPublicKey(ticket.publicKey) != ticket.contactId
        ) {
            throw java.io.IOException("That code belongs to an incompatible device")
        }
        if (expected != null) {
            if (expected.contactId != ticket.contactId ||
                !expected.publicKey.contentEquals(ticket.publicKey)
            ) {
                throw java.io.IOException("That code belongs to a different device")
            }
            val expectedSigning = expected.signingKey
            if (expectedSigning != null && ticket.signingKey != null &&
                !expectedSigning.contentEquals(ticket.signingKey)
            ) {
                throw java.io.IOException("That code belongs to a different device")
            }
        }
        val displayName = ticket.displayName.ifBlank {
            expected?.displayName.orEmpty()
        }.ifBlank { "Mithaq peer" }
        val deviceKind = ticket.deviceKind.ifBlank { expected?.deviceKind.orEmpty() }
        val signingKey = ticket.signingKey ?: expected?.signingKey
        val result = devices.add(
            ticket.contactId,
            displayName,
            ticket.publicKey,
            null,
            approved = false,
            pendingOutgoing = true,
            deviceKind = deviceKind,
            signingKey = signingKey,
        )
        val device = when (result) {
            is AddDeviceResult.Added -> result.device
            is AddDeviceResult.AlreadyExists -> result.device
            is AddDeviceResult.Invalid -> throw java.io.IOException(result.reason)
        }
        val added = result is AddDeviceResult.Added
        devices.setIroh(ticket.contactId, raw)
        log("pairing: claimed code for ${device.displayName}")
        runCatching {
            connections.ensureConnection(
                ticket.contactId,
                allowUnapproved = true,
                force = true,
                announce = true,
            )
        }.onFailure { log("pairing: connect failed: ${it.message}") }
        DeviceAddOutcome(device, added)
    }.onFailure { log("pairing: ${it.message}") }

    // ---- Local hotspot ---------------------------------------------------------

    fun hotspotSupported(): Boolean = hotspot.supported()

    fun isSharingHotspot(): Boolean = hotspotSharing

    /** Starts a local-only hotspot and returns the code another phone can scan. */
    suspend fun startHotspot(): Result<HotspotShare> = runCatching {
        if (connectionsSuspended) throw IOException("Connections are suspended")
        if (!hotspot.supported()) throw IOException("This phone cannot share a hotspot")
        val stationAddresses = hotspot.stationAddresses()
        val credentials = hotspot.start()
        val host = hotspot.hostAddress(stationAddresses).orEmpty()
        hotspotSharing = true
        val code = HotspotCode.encode(
            HotspotInvite(
                ssid = credentials.ssid,
                password = credentials.password,
                host = host,
                port = transport.port,
                contactId = identity.contactId,
                publicKey = identity.publicKey,
                displayName = displayName(),
                deviceKind = localDeviceKind.id,
                signingKey = identity.signingPublicKey,
            ),
        )
        log(
            "hotspot: sharing ${credentials.ssid}" +
                (if (host.isNotBlank()) " at $host:${transport.port}" else ""),
        )
        HotspotShare(credentials.ssid, credentials.password, code)
    }.onFailure { log("hotspot: could not start: ${it.message}") }

    fun stopHotspot() {
        hotspot.stop()
        hotspotSharing = false
        log("hotspot: stopped sharing")
        refresh()
    }

    /** Rebuilds the share card when the screen is reopened mid-share. */
    fun currentHotspotShare(): HotspotShare? {
        if (!hotspotSharing) return null
        val credentials = hotspot.current ?: return null
        val code = HotspotCode.encode(
            HotspotInvite(
                ssid = credentials.ssid,
                password = credentials.password,
                host = hotspot.hostAddress().orEmpty(),
                port = transport.port,
                contactId = identity.contactId,
                publicKey = identity.publicKey,
                displayName = displayName(),
                deviceKind = localDeviceKind.id,
                signingKey = identity.signingPublicKey,
            ),
        )
        return HotspotShare(credentials.ssid, credentials.password, code)
    }

    /**
     * Joins the hotspot behind a scanned code, pins the host identity and
     * sends the usual device request. The process stays on the hotspot network
     * long enough for the TCP dial to open.
     */
    suspend fun joinHotspot(code: String): Result<DeviceAddOutcome> = runCatching {
        if (connectionsSuspended) throw IOException("Connections are suspended")
        val invite = HotspotCode.parse(code)
            ?: throw IOException("That is not a Mithaq hotspot code")
        if (invite.contactId == identity.contactId) {
            throw IOException("That is this device's own code")
        }
        if (ContactId.fromPublicKey(invite.publicKey) != invite.contactId) {
            throw IOException("That code belongs to an incompatible device")
        }
        if (!hotspot.join(invite.ssid, invite.password)) {
            throw IOException("Could not join that hotspot")
        }
        val result = devices.add(
            invite.contactId,
            invite.displayName,
            invite.publicKey,
            null,
            approved = false,
            pendingOutgoing = true,
            deviceKind = invite.deviceKind,
            signingKey = invite.signingKey,
        )
        val device = when (result) {
            is AddDeviceResult.Added -> result.device
            is AddDeviceResult.AlreadyExists -> result.device
            is AddDeviceResult.Invalid -> throw IOException(result.reason)
        }
        val added = result is AddDeviceResult.Added
        if (invite.host.isNotBlank() && invite.port in 1..65535) {
            devices.updateEndpoint(device.contactId, Endpoint(invite.host, invite.port))
        }
        log("hotspot: joined ${invite.ssid}, asking ${device.displayName}")
        runCatching {
            connections.ensureConnection(
                device.contactId,
                allowUnapproved = true,
                force = true,
                announce = true,
            )
        }.onFailure { log("hotspot: connect failed: ${it.message}") }
        DeviceAddOutcome(device, added)
    }.onFailure { log("hotspot: ${it.message}") }

    // ---- Rendezvous servers ----------------------------------------------------

    fun servers(): List<String> = servers.servers()

    fun selectedServer(): String = servers.selected()

    fun isDefaultServer(url: String): Boolean =
        ServerUrls.server(url) == RendezvousClient.DEFAULT_SERVER

    fun selectServer(url: String) {
        servers.select(url)
        log("servers: using $url")
        refresh()
    }

    fun addServer(url: String): Boolean = servers.add(url).also { added ->
        if (added) log("servers: saved $url")
        refresh()
    }

    fun removeServer(url: String): Boolean = servers.remove(url).also { removed ->
        if (removed) log("servers: removed $url")
        refresh()
    }

    fun isDiscoverable(): Boolean = discoverable

    /**
     * The rows the connection test reports, in display order, all pending.
     * The screen shows this immediately so the list never appears empty.
     */
    fun diagnosticPlan(): List<DiagCheck> = DIAGNOSTIC_PLAN.map { (group, label) ->
        DiagCheck(group, label, DiagStatus.RUNNING, "Checking…")
    }

    /**
     * Runs the connection test: network, pairing, nearby
     * discovery, direct connections, reachability and this device.
     *
     * [onProgress] is called after each check with the full list, so the UI can
     * fill in rows as they finish instead of waiting for the last one.
     */
    suspend fun runDiagnostics(
        onProgress: ((List<DiagCheck>) -> Unit)? = null,
    ): List<DiagCheck> = withContext(Dispatchers.IO) {
        if (connectionsSuspended) {
            return@withContext DIAGNOSTIC_PLAN.map { (group, label) ->
                DiagCheck(
                    group,
                    label,
                    DiagStatus.SKIP,
                    "Connections are suspended",
                )
            }
        }
        val checks = java.util.concurrent.ConcurrentHashMap<String, DiagCheck>()
        val lock = Any()
        fun snapshot(): List<DiagCheck> = DIAGNOSTIC_PLAN.map { (group, label) ->
            checks["$group\u0000$label"]
                ?: DiagCheck(group, label, DiagStatus.RUNNING, "Checking…")
        }
        fun add(group: String, label: String, status: Int, detail: String) {
            // Slow checks run alongside this one, so publish under a lock to
            // keep snapshots in order.
            synchronized(lock) {
                checks["$group\u0000$label"] = DiagCheck(group, label, status, detail)
                onProgress?.invoke(snapshot())
            }
        }
        // Probe the network in the background; each row reports as soon as its
        // own work returns instead of waiting for the slowest check.
        val rendezvousProbe = async {
            if (options.rendezvous) probe(servers.selected()) else null
        }
        val cm = appContext.getSystemService(android.net.ConnectivityManager::class.java)
        val caps = cm?.activeNetwork?.let { cm.getNetworkCapabilities(it) }
        val hasInternet = caps?.hasCapability(
            android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET,
        ) == true
        val validated = caps?.hasCapability(
            android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED,
        ) == true
        add(
            "Network",
            "Internet access",
            when {
                validated -> DiagStatus.PASS
                hasInternet -> DiagStatus.WARN
                else -> DiagStatus.FAIL
            },
            when {
                validated -> "Connected and validated"
                hasInternet -> "Connected, not yet validated"
                else -> "Offline"
            },
        )
        add(
            "Network",
            "Routes",
            if (networkCandidates.current().isEmpty()) DiagStatus.FAIL else DiagStatus.PASS,
            if (networkCandidates.current().isEmpty()) {
                "No usable network"
            } else {
                networkCandidates.current().joinToString(" + ") { route ->
                    when (route.kind) {
                        "wifi" -> "Wi-Fi"
                        "cellular" -> "Mobile data"
                        "ethernet" -> "Ethernet"
                        else -> route.kind.replaceFirstChar { it.uppercase() }
                    }
                } + " · public addresses are tried on each"
            },
        )
        add(
            "Network",
            "Wi-Fi radio",
            if (wifiDirect.enabled()) DiagStatus.PASS else DiagStatus.SKIP,
            if (wifiDirect.enabled()) "On" else "Off",
        )
        val globalIpv6 = globalIpv6Addresses().firstOrNull()
        add(
            "Network",
            "IPv6",
            if (globalIpv6 != null) DiagStatus.PASS else DiagStatus.SKIP,
            globalIpv6 ?: "Not available — IPv4 only",
        )
        val ipv6State = globalIpv6?.let(pathHealth::state)
            ?: com.iamfaizankhalid.mithaq.core.net.PathHealth.State.UNKNOWN
        val ipv6Inbound = globalIpv6 != null && pathHealth.inboundVerified(globalIpv6)
        add(
            "Network",
            "IPv6 inbound",
            when {
                globalIpv6 == null -> DiagStatus.SKIP
                ipv6Inbound -> DiagStatus.PASS
                ipv6State == com.iamfaizankhalid.mithaq.core.net.PathHealth.State.BLOCKED ->
                    DiagStatus.WARN
                ipv6State == com.iamfaizankhalid.mithaq.core.net.PathHealth.State.VERIFIED ->
                    DiagStatus.WARN
                else -> DiagStatus.SKIP
            },
            when {
                globalIpv6 == null -> "Not available"
                ipv6Inbound -> "Verified — a peer reached this address"
                ipv6State == com.iamfaizankhalid.mithaq.core.net.PathHealth.State.BLOCKED ->
                    "Repeated failures — may be filtered by the carrier"
                ipv6State == com.iamfaizankhalid.mithaq.core.net.PathHealth.State.VERIFIED ->
                    "A peer answered, inbound not yet seen"
                else -> "Not verified yet — a real peer connection is needed"
            },
        )
        // The test is itself an explicit user action, so an enabled STUN is
        // measured here. It runs in its own coroutine: the network and
        // transport rows finish and appear while STUN is still probing.
        val natJob = launch {
            if (options.stun) {
                runCatching { runNatDiagnostics() }
            }
            val lastNat = lastNat
            add(
                "Reachability",
                "STUN",
                if (options.stun) DiagStatus.PASS else DiagStatus.SKIP,
                if (options.stun) {
                    "On · ${stunStore.selected().label()}"
                } else {
                    "Off — not measured"
                },
            )
            add(
                "Reachability",
                "Public address",
                when {
                    !options.stun -> DiagStatus.SKIP
                    lastNat == null -> DiagStatus.SKIP
                    lastNat.publicAddress != null -> DiagStatus.PASS
                    lastNat.error != null -> DiagStatus.FAIL
                    else -> DiagStatus.WARN
                },
                when {
                    !options.stun -> "Not measured — STUN is off"
                    lastNat == null -> "Not measured"
                    lastNat.publicAddress != null ->
                        "${lastNat.publicAddress}:${lastNat.publicPort}"
                    lastNat.error != null -> lastNat.error
                    else -> "No mapping observed"
                },
            )
            add(
                "Reachability",
                "Network type",
                when {
                    !options.stun || lastNat == null -> DiagStatus.SKIP
                    lastNat.natConfidence == NatConfidence.CONFIRMED -> DiagStatus.PASS
                    lastNat.natConfidence == NatConfidence.ESTIMATED -> DiagStatus.WARN
                    else -> DiagStatus.SKIP
                },
                when {
                    !options.stun -> "Not tested"
                    lastNat == null -> "Not tested"
                    else -> "${lastNat.nat} · ${lastNat.natConfidence.label}"
                },
            )
            add(
                "Reachability",
                "UDP reachability",
                when {
                    !options.stun || lastNat == null -> DiagStatus.SKIP
                    lastNat.publicAddress != null -> DiagStatus.PASS
                    lastNat.error != null -> DiagStatus.FAIL
                    else -> DiagStatus.WARN
                },
                when {
                    !options.stun -> "Not tested"
                    lastNat == null -> "Not tested"
                    else -> lastNat.udp
                },
            )
            add(
                "Reachability",
                "Router behaviour",
                if (!options.stun || lastNat == null) DiagStatus.SKIP else DiagStatus.PASS,
                when {
                    !options.stun -> "Not tested"
                    lastNat == null -> "Not tested"
                    else -> buildString {
                        append(lastNat.mappingBehavior)
                        append(" · ")
                        append(lastNat.filteringBehavior)
                        append(" · ")
                        append(lastNat.hairpinning)
                    }
                },
            )
        }
        val btAdapter = runCatching {
            (appContext.getSystemService(Context.BLUETOOTH_SERVICE)
                as android.bluetooth.BluetoothManager).adapter
        }.getOrNull()
        add(
            "Network",
            "Bluetooth radio",
            if (btAdapter?.isEnabled == true) DiagStatus.PASS else DiagStatus.SKIP,
            if (btAdapter == null) "Not supported" else if (btAdapter.isEnabled) "On" else "Off",
        )
        add(
            "Direct connections",
            "Iroh endpoint",
            when {
                !options.iroh -> DiagStatus.SKIP
                iroh.isReady -> DiagStatus.PASS
                else -> DiagStatus.WARN
            },
            when {
                !options.iroh -> "Off — Iroh disabled"
                iroh.isReady -> {
                    val id = iroh.endpointId()?.take(8) ?: "unknown"
                    val direct = iroh.directAddresses().size
                    val relay = shortRelay(iroh.relayUrl())
                    "$id… · $direct direct ${if (direct == 1) "address" else "addresses"}" +
                        (if (relay != null) " · relay $relay" else " · no relay")
                }
                else -> "Not bound yet"
            },
        )
        add(
            "Direct connections",
            "Relay paths",
            when {
                !options.iroh -> DiagStatus.SKIP
                options.relay -> DiagStatus.PASS
                options.signaling -> DiagStatus.PASS
                else -> DiagStatus.WARN
            },
            when {
                !options.iroh -> "Off — Iroh is disabled"
                options.relay -> "On — fallback only"
                options.signaling -> "Relay signaling only — no relay traffic"
                else -> "Off — direct only"
            },
        )
        run {
            // Base the explanation on the path that is carrying data. A relay
            // kept warm as a backup does not make the active link relayed.
            val links = connections.activeLinks()
            val remote = links.mapNotNull { devices.get(it.contactId)?.irohTicket }
            val remoteAddrs = remote.flatMap(::ticketAddresses)
            val localAddrs = if (options.iroh) iroh.directAddresses() else emptyList()
            val reason = com.iamfaizankhalid.mithaq.core.net.explainRelay(
                com.iamfaizankhalid.mithaq.core.net.RelayFacts(
                    irohEnabled = options.iroh,
                    relayEnabled = options.relay,
                    signalingEnabled = options.signaling,
                    liveLinks = links.size,
                    relayedLinks = links.count {
                        it.transport == com.iamfaizankhalid.mithaq.core.session.PeerTransport.RELAY
                    },
                    localHasPublicAddress = localAddrs.any { isPublicHost(hostOfLabel(it)) } ||
                        nat.externalEndpoint()?.let { isPublicHost(it.host) } == true,
                    localDirectAddresses = localAddrs.size,
                    remoteHasPublicAddress = remoteAddrs.any { isPublicHost(hostOfLabel(it)) },
                    remoteAddresses = remoteAddrs.size,
                    ipv6Available = globalIpv6Addresses().isNotEmpty(),
                ),
            )
            add(
                "Direct connections",
                "Why relayed",
                when (reason.outcome) {
                    com.iamfaizankhalid.mithaq.core.net.RelayOutcome.OFF -> DiagStatus.SKIP
                    com.iamfaizankhalid.mithaq.core.net.RelayOutcome.UNKNOWN -> DiagStatus.SKIP
                    com.iamfaizankhalid.mithaq.core.net.RelayOutcome.DIRECT -> DiagStatus.PASS
                    com.iamfaizankhalid.mithaq.core.net.RelayOutcome.RELAYED -> DiagStatus.PASS
                },
                reason.summary,
            )
        }
        run {
            val snapshots = transportMetrics.snapshots()
            val attempts = snapshots.sumOf { it.attempts }
            val connectionDetail = TransportMetricsFormat.connectionCounts(snapshots)
            add(
                "Activity",
                "Connection counters",
                if (attempts > 0L) DiagStatus.PASS else DiagStatus.SKIP,
                if (attempts > 0L) connectionDetail else "No connection attempts yet",
            )
            val byteDetail = TransportMetricsFormat.byteCounts(snapshots)
            val anyBytes = snapshots.any { it.bytesSent > 0L || it.bytesReceived > 0L }
            add(
                "Activity",
                "Transport bytes",
                if (anyBytes) DiagStatus.PASS else DiagStatus.SKIP,
                if (anyBytes) byteDetail else "No transport bytes recorded yet",
            )
            val changes = transportMetrics.pathChanges()
            val failovers = transportMetrics.failovers()
            add(
                "Activity",
                "Path changes",
                if (changes > 0L || failovers > 0L) DiagStatus.PASS else DiagStatus.SKIP,
                TransportMetricsFormat.pathChanges(
                    changes,
                    failovers,
                    transportMetrics.lastPathChange(),
                ),
            )
        }
        run {
            val approved = devices.all().filter { it.approved }
            if (approved.isEmpty()) {
                add("Activity", "Reachability state", DiagStatus.SKIP, "No approved devices")
            } else {
                val reachable = approved.count {
                    connections.currentReachability(it.contactId) == Reachability.REACHABLE
                }
                val connecting = approved.count {
                    connections.currentReachability(it.contactId) == Reachability.CONNECTING
                }
                val unreachable = approved.count {
                    connections.currentReachability(it.contactId) == Reachability.UNREACHABLE
                }
                val unknown = approved.size - reachable - connecting - unreachable
                val cooling = approved.map {
                    connections.reachabilityCooldownRemainingMs(it.contactId)
                }.filter { it > 0L }
                val parts = buildList {
                    if (reachable > 0) add("$reachable reachable")
                    if (connecting > 0) add("$connecting connecting")
                    if (unreachable > 0) add("$unreachable unreachable")
                    if (unknown > 0) add("$unknown unknown")
                    if (cooling.isNotEmpty()) {
                        add(
                            "${cooling.size} cooling (next retry in " +
                                "${TransportMetricsFormat.duration(cooling.minOrNull() ?: 0L)})",
                        )
                    }
                }
                add(
                    "Activity",
                    "Reachability state",
                    DiagStatus.PASS,
                    parts.joinToString(" · "),
                )
            }
        }
        run {
            val links = connections.activeLinks()
            if (links.isEmpty()) {
                add("Activity", "Active paths", DiagStatus.SKIP, "No active links")
            } else {
                val labels = LinkedHashMap<String, Int>()
                var relayName: String? = null
                links.forEach { link ->
                    val path = link.connectionPath()
                    val label = if (path.kind == "relay") "Relay" else link.transport.label
                    labels[label] = (labels[label] ?: 0) + 1
                    if (path.kind == "relay" && relayName == null) {
                        relayName = shortRelay(path.address) ?: shortRelay(iroh.relayUrl())
                    }
                }
                val transports = labels.entries.joinToString(", ") { (label, count) ->
                    if (count > 1) "$label ×$count" else label
                }
                val routeKinds = networkCandidates.activeRouteKinds()
                val routeText = routeKinds.takeIf { it.isNotEmpty() }
                    ?.joinToString(" + ") { kind ->
                        com.iamfaizankhalid.mithaq.core.net.NetworkCandidates.routeLabel(kind)
                    }
                    ?: "Unknown route"
                add(
                    "Activity",
                    "Active paths",
                    DiagStatus.PASS,
                    "$transports · route $routeText" +
                        (relayName?.let { " · relay $it" } ?: ""),
                )
            }
        }
        run {
            val publish = lastEndpointPublish
            when {
                !options.iroh ->
                    add("Activity", "Endpoint publish", DiagStatus.SKIP, "Off — Iroh disabled")
                !options.endpointRefresh ->
                    add(
                        "Activity",
                        "Endpoint publish",
                        DiagStatus.SKIP,
                        "Off — endpoint refresh disabled",
                    )
                publish == null ->
                    add(
                        "Activity",
                        "Endpoint publish",
                        DiagStatus.SKIP,
                        "No publish attempt yet",
                    )
                else -> {
                    val counts = "${publish.stored} stored · ${publish.skipped} skipped · " +
                        "${publish.failed} failed"
                    val now = System.currentTimeMillis()
                    val state = when {
                        publish.confirmed -> "Confirmed"
                        publish.retrying && publish.retryAtEpochMs != null -> {
                            val left = (publish.retryAtEpochMs - now).coerceAtLeast(0L)
                            "Unconfirmed (${publish.stage}) · retry in " +
                                TransportMetricsFormat.duration(left)
                        }
                        publish.exhausted ->
                            "Unconfirmed (${publish.stage}) · retries exhausted"
                        else -> "Unconfirmed (${publish.stage})"
                    }
                    add(
                        "Activity",
                        "Endpoint publish",
                        when {
                            publish.confirmed -> DiagStatus.PASS
                            publish.exhausted -> DiagStatus.FAIL
                            else -> DiagStatus.WARN
                        },
                        "$state · $counts · ${publish.reason}",
                    )
                }
            }
        }
        add(
            "Nearby",
            "Discovery listener",
            if (discovery.isRunning()) DiagStatus.PASS else DiagStatus.FAIL,
            if (discovery.isRunning()) {
                "Listening on UDP ${com.iamfaizankhalid.mithaq.core.discovery.LanDiscovery.DISCOVERY_PORT}"
            } else {
                "Not listening"
            },
        )
        add(
            "Nearby",
            "TCP listener",
            if (transport.port > 0) DiagStatus.PASS else DiagStatus.FAIL,
            if (transport.port > 0) "Listening on TCP ${transport.port}" else "Not listening",
        )
        add(
            "Nearby",
            "Nearby visibility",
            if (discoverable) DiagStatus.PASS else DiagStatus.WARN,
            if (discoverable) "Visible to nearby devices" else "Hidden",
        )
        add(
            "Direct connections",
            "Wi-Fi Direct",
            when {
                !options.wifi || !options.wifiDirect -> DiagStatus.SKIP
                !wifiDirect.supported() -> DiagStatus.SKIP
                !wifiDirect.enabled() -> DiagStatus.WARN
                !wifiDirect.permitted() -> DiagStatus.FAIL
                wifiDirect.isRunning() -> DiagStatus.PASS
                else -> DiagStatus.SKIP
            },
            when {
                !options.wifi || !options.wifiDirect -> "Disabled in settings"
                !wifiDirect.supported() -> "Not supported"
                !wifiDirect.enabled() -> "Wi-Fi is off"
                !wifiDirect.permitted() -> "Nearby Wi-Fi permission missing"
                wifiDirect.groupSummary()?.let { true } == true -> wifiDirect.groupSummary()!!
                wifiDirect.isRunning() -> "Ready"
                else -> "Starts when needed"
            },
        )
        add(
            "Direct connections",
            "Wi-Fi Aware",
            when {
                !options.wifi || !options.wifiAware -> DiagStatus.SKIP
                !wifiAware.supported() -> DiagStatus.SKIP
                !wifiAware.enabled() -> DiagStatus.WARN
                !wifiAware.permitted() -> DiagStatus.FAIL
                wifiAware.isRunning() -> DiagStatus.PASS
                else -> DiagStatus.WARN
            },
            when {
                !options.wifi -> "Wi-Fi is off in settings"
                !options.wifiAware -> "Disabled in settings"
                !wifiAware.supported() -> "Not supported"
                !wifiAware.enabled() -> "Wi-Fi is off"
                !wifiAware.permitted() -> "Nearby Wi-Fi permission missing"
                wifiAware.isRunning() -> "Ready · ${wifiAware.peerCount()} nearby"
                else -> "Not started"
            },
        )
        add(
            "Direct connections",
            "Bluetooth",
            when {
                !options.bluetooth -> DiagStatus.SKIP
                !ble.supported() -> DiagStatus.SKIP
                !ble.enabled() -> DiagStatus.WARN
                !blePermitted() -> DiagStatus.FAIL
                ble.isRunning() -> DiagStatus.PASS
                else -> DiagStatus.WARN
            },
            when {
                !options.bluetooth -> "Disabled in settings"
                !ble.supported() -> "Not supported"
                !ble.enabled() -> "Bluetooth is off"
                !blePermitted() -> "Bluetooth permission missing"
                ble.isRunning() && options.bluetoothHighPower -> "Ready · high power discovery"
                ble.isRunning() -> "Ready"
                else -> "Not started"
            },
        )
        add(
            "Direct connections",
            "Active links",
            if (connections.allLinks().isEmpty()) DiagStatus.SKIP else DiagStatus.PASS,
            if (connections.allLinks().isEmpty()) {
                "No live links"
            } else {
                val links = connections.allLinks()
                // A device can hold an active link plus a warm standby; show it
                // once with its link count instead of repeating the name.
                val perDevice = links.groupingBy { it.contactId }.eachCount()
                val names = perDevice.entries.take(3).joinToString(" · ") { (id, count) ->
                    val name = devices.get(id)?.displayName ?: id.take(6)
                    if (count > 1) "$name ×$count" else name
                }
                "${links.size} live · $names" + if (perDevice.size > 3) " …" else ""
            },
        )
        add(
            "This device",
            "Identity",
            if (identity.contactId.isNotBlank()) DiagStatus.PASS else DiagStatus.FAIL,
            identity.contactId,
        )
        add(
            "This device",
            "Devices",
            DiagStatus.PASS,
            "${devices.all().count { it.approved }} approved of ${devices.all().size}",
        )
        // The pairing probe is the slowest local check; await it last so every
        // other row has already reported.
        if (!options.rendezvous) {
            add("Pairing", "Pairing server", DiagStatus.SKIP, "Off — code pairing unavailable")
        } else {
            val url = servers.selected()
            val elapsed = rendezvousProbe.await()
            add(
                "Pairing",
                "Pairing server",
                if (elapsed != null) DiagStatus.PASS else DiagStatus.FAIL,
                if (elapsed != null) {
                    "Reachable in $elapsed ms · ${shortHost(url)}"
                } else {
                    "No response within 4000 ms · ${shortHost(url)}"
                },
            )
        }
        natJob.join()
        snapshot()
    }

    private fun blePermitted(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
            return appContext.checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION) ==
                android.content.pm.PackageManager.PERMISSION_GRANTED
        }
        return appContext.checkSelfPermission(android.Manifest.permission.BLUETOOTH_CONNECT) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED &&
            appContext.checkSelfPermission(android.Manifest.permission.BLUETOOTH_SCAN) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED &&
            appContext.checkSelfPermission(android.Manifest.permission.BLUETOOTH_ADVERTISE) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED
    }

    /** Every physical route to a device, active first. */
    fun pathsFor(contactId: String): List<PathView> {
        val device = devices.get(contactId)
        val relayUrl = device?.irohTicket?.let { raw ->
            runCatching { JSONObject(raw).optString("relay") }
                .getOrNull()?.takeIf { it.isNotBlank() }
        }
        return connections.pathsFor(contactId).map { (connection, active) ->
            val info = connection.connectionPath()
            val transport = connection.transport
            val address = when (transport) {
                com.iamfaizankhalid.mithaq.core.session.PeerTransport.BLUETOOTH ->
                    connection.endpoint.host
                com.iamfaizankhalid.mithaq.core.session.PeerTransport.RELAY ->
                    relayUrl ?: info.address.ifBlank { "relayed" }
                else -> info.address.ifBlank { connection.endpoint.label() }
            }
            val ip = address.substringBeforeLast(':', address)
                .takeIf { IPV4.matches(it) }
            PathView(
                transport = transport.label,
                address = address,
                active = active,
                standby = !active,
                mac = when (transport) {
                    com.iamfaizankhalid.mithaq.core.session.PeerTransport.BLUETOOTH ->
                        connection.endpoint.host
                    com.iamfaizankhalid.mithaq.core.session.PeerTransport.WIFI_DIRECT ->
                        wifiDirect.peerMac()
                    else -> null
                },
                ip = ip,
                relay = if (transport == com.iamfaizankhalid.mithaq.core.session.PeerTransport.RELAY) relayUrl else null,
                note = if (transport == com.iamfaizankhalid.mithaq.core.session.PeerTransport.WIFI_DIRECT) {
                    wifiDirect.groupSummary()
                } else {
                    null
                },
            )
        }
    }

    /** The last path this device connected over, kept for disconnected details. */
    private fun lastPathFor(device: Device): PathView? {
        val kind = device.lastPathKind
        val address = device.lastPathAddress
        val transport = device.lastPathTransport
        if (kind.isNotBlank() || address.isNotBlank()) {
            return PathView(
                transport = transport.ifBlank {
                    when (kind) {
                        "wifi" -> "Wi-Fi"
                        "wifi_direct" -> "Wi-Fi Direct"
                        "bluetooth" -> "Bluetooth"
                        "relay" -> "Relay"
                        "p2p" -> "Iroh"
                        else -> "Network"
                    }
                },
                address = address,
                active = false,
                standby = false,
                mac = address.takeIf { kind == "bluetooth" },
                relay = address.takeIf { kind == "relay" },
                closed = true,
            )
        }
        // Older records only kept the endpoint. Keep its transport name.
        val endpoint = device.lastEndpoint ?: return null
        val isBluetooth = BLUETOOTH_ADDRESS.matches(endpoint.host)
        return PathView(
            transport = if (isBluetooth) "Bluetooth" else "Wi-Fi",
            address = if (isBluetooth) endpoint.host else endpoint.label(),
            active = false,
            standby = false,
            mac = endpoint.host.takeIf { isBluetooth },
            closed = true,
        )
    }

    /**
     * Applies transport switches immediately. New dials honour the choices and
     * any live link on a disabled transport is closed instead of lingering.
     * The "auto" flags make a best-effort radio request; when Android refuses,
     * the user is expected to flip it from Quick Settings.
     */
    @Suppress("DEPRECATION")
    fun setConnectionOptions(next: ConnectionOptions) {
        val previous = options
        options = next
        prefs.edit()
            .putBoolean(KEY_USE_BLUETOOTH, next.bluetooth)
            .putBoolean(KEY_AUTO_BLUETOOTH, next.autoBluetooth)
            .putBoolean(KEY_BLUETOOTH_HIGH_POWER, next.bluetoothHighPower)
            .putBoolean(KEY_USE_WIFI, next.wifi)
            .putBoolean(KEY_AUTO_WIFI, next.autoWifi)
            .putBoolean(KEY_USE_WIFI_DIRECT, next.wifiDirect)
            .putBoolean(KEY_USE_RENDEZVOUS, next.rendezvous)
            .putBoolean(KEY_USE_IROH, next.iroh)
            .putBoolean(KEY_USE_RELAY, next.relay)
            .putBoolean(KEY_USE_SIGNALING, next.signaling)
            .putBoolean(KEY_USE_WIFI_AWARE, next.wifiAware)
            .putBoolean(KEY_USE_TCP_FALLBACK, next.tcpFallback)
            .putBoolean(KEY_USE_ENDPOINT_REFRESH, next.endpointRefresh)
            .putBoolean(KEY_USE_IROH_DISCOVERY, next.irohDiscovery)
            .putBoolean(KEY_USE_STUN, next.stun)
            .apply()
        if (connectionsSuspended) {
            // The shutdown switch outranks every transport option. Save the
            // choice for the next resume without touching radios or network.
            if (!next.stun) {
                cancelNatAuto()
                discardNatResult()
            }
            if (next.bluetoothHighPower != previous.bluetoothHighPower) {
                ble.setHighPowerDiscovery(next.bluetoothHighPower)
            }
            if (!next.bluetooth && mithaqDrop) setMithaqDrop(false)
            logConnectionOptions(next)
            refresh()
            return
        }
        // Switching STUN on starts automatic measuring; switching it off stops
        // any probe that is still running.
        if (!next.stun) {
            cancelNatAuto()
            discardNatResult()
        } else {
            scheduleNatAuto("settings")
        }
        if (next.bluetoothHighPower != previous.bluetoothHighPower) {
            ble.setHighPowerDiscovery(next.bluetoothHighPower)
        }
        if (next.autoBluetooth && next.bluetooth && !ble.enabled()) {
            runCatching {
                val adapter = (appContext.getSystemService(Context.BLUETOOTH_SERVICE)
                    as android.bluetooth.BluetoothManager).adapter
                adapter.enable()
            }.onFailure { log("bluetooth: could not enable automatically: ${it.message}") }
        }
        if (next.autoWifi && next.wifi && !wifiDirect.enabled()) {
            runCatching {
                val wifi = appContext.getSystemService(Context.WIFI_SERVICE)
                    as android.net.wifi.WifiManager
                wifi.isWifiEnabled = true
            }.onFailure { log("wifi: could not enable automatically: ${it.message}") }
        }
        // MithaqDrop is meaningless without Bluetooth, so turning the
        // Bluetooth switch off also turns MithaqDrop off instead of leaving a
        // setting that cannot work.
        if (!next.bluetooth && mithaqDrop) setMithaqDrop(false)
        if (next.bluetooth != previous.bluetooth) {
            connections.setBluetoothEnabled(next.bluetooth)
        }
        connections.allLinks().forEach { link ->
            val allowed = when (link.transport) {
                com.iamfaizankhalid.mithaq.core.session.PeerTransport.BLUETOOTH -> next.bluetooth
                com.iamfaizankhalid.mithaq.core.session.PeerTransport.WIFI_DIRECT ->
                    next.wifi && next.wifiDirect
                com.iamfaizankhalid.mithaq.core.session.PeerTransport.WIFI_AWARE -> next.wifi && next.wifiAware
                com.iamfaizankhalid.mithaq.core.session.PeerTransport.WI_FI -> next.wifi
                com.iamfaizankhalid.mithaq.core.session.PeerTransport.IROH -> next.iroh
                com.iamfaizankhalid.mithaq.core.session.PeerTransport.TCP -> next.iroh
                com.iamfaizankhalid.mithaq.core.session.PeerTransport.RELAY -> next.iroh && next.relay
            }
            if (!allowed) runCatching { link.close("disabled in connection settings") }
        }
        if ((next.relay || next.signaling) && enabledRelayUrls().isEmpty()) {
            // Relay or signaling is on, so at least one server must be
            // selectable. Fall back to the default regions rather than
            // binding with nothing.
            relayStore.setEnabledDefaults(defaultRelayKeys)
        }
        if (next.wifi != previous.wifi || next.wifiAware != previous.wifiAware) {
            connections.setWifiAwareEnabled(next.wifi && next.wifiAware)
        }
        syncRelays(next.relay || next.signaling)
        if (next.iroh != previous.iroh) {
            connections.setIrohEnabled(next.iroh)
            if (next.iroh) {
                scope.launch {
                    if (iroh.awaitReady(30_000) && started && !identityLocked && !connectionsSuspended) {
                        connections.broadcastEndpointInfo()
                    }
                }
            }
        }
        connections.broadcastEndpointInfo()
        if (next.endpointRefresh != previous.endpointRefresh ||
            (next.endpointRefresh && (
                next.iroh != previous.iroh ||
                    next.relay != previous.relay ||
                    next.signaling != previous.signaling
                ))
        ) {
            if (!next.endpointRefresh) {
                endpointPublishJob?.cancel()
                endpointPublishJob = null
                clearEndpointPublishRetry()
            } else {
                publishEndpointRecords()
            }
        }
        logConnectionOptions(next)
        refresh()
    }

    private fun logConnectionOptions(next: ConnectionOptions) {
        log(
            "settings: bluetooth=${next.bluetooth} " +
                "bluetoothHighPower=${next.bluetoothHighPower} wifi=${next.wifi} " +
                "wifiDirect=${next.wifiDirect} wifiAware=${next.wifiAware} " +
                "rendezvous=${next.rendezvous} iroh=${next.iroh} relay=${next.relay} " +
                "signaling=${next.signaling} tcpFallback=${next.tcpFallback} " +
                "endpointRefresh=${next.endpointRefresh} " +
                "irohDiscovery=${next.irohDiscovery} stun=${next.stun}",
        )
    }

    fun setDiscoverable(visible: Boolean) {
        discoverable = visible
        prefs.edit().putBoolean(KEY_DISCOVERABLE, visible).apply()
        log(if (visible) "discovery: visible to nearby devices" else "discovery: hidden from nearby devices")
        if (!connectionsSuspended) connections.setDiscoverable(visible)
        refresh()
    }

    fun setPhotoSync(mode: PhotoSyncMode) {
        photoSync = mode
        prefs.edit().putString(KEY_PHOTO_SYNC, mode.name).apply()
        refresh()
    }

    /** One foreground tick of the nearby list: announce, expire, repaint. */
    fun nearbyTick() {
        if (!ConnectionSuspensionPolicy.connectionsAllowed(started, identityLocked, connectionsSuspended)) return
        connections.restartBluetooth()
        devices.expirePendingIncoming(PENDING_REQUEST_TTL_MS)
        discovery.prune(NEARBY_TTL_MS)
        scanDrop()
        refresh()
        scope.launch {
            if (!connectionsSuspended) discovery.announce()
        }
    }

    /**
     * The faster MithaqDrop loop. It only looks at Bluetooth signal strength,
     * so it can run more often than the nearby list without broadcasting.
     */
    fun mithaqDropTick() {
        if (!ConnectionSuspensionPolicy.connectionsAllowed(started, identityLocked, connectionsSuspended)) return
        scanDrop()
    }

    /** Retries nearby transports after runtime permissions are granted. */
    fun retryBluetooth() {
        if (connectionsSuspended) {
            refresh()
            return
        }
        connections.restartBluetooth()
        refresh()
    }

    /** Connects to a Bluetooth-only peer found by the LE scan. */
    suspend fun addBluetoothPeer(tag: String): AddNearbyDeviceResult {
        if (connectionsSuspended) return AddNearbyDeviceResult("Connections are suspended")
        val alreadyKnown = devices.all().map { it.contactId }.toSet()
        val label = ble.freshest(tag, 60_000)?.name ?: "That device"
        var lastError = "Could not reach $label"
        repeat(60) {
            val peer = ble.freshest(tag) ?: run {
                lastError = "Could not reach $label"
                kotlinx.coroutines.delay(400)
                return@repeat
            }
            val (contactId, name) = connections.addBluetooth(peer)
            if (contactId.isNotEmpty()) {
                requestConnection(contactId)
                refresh()
                return if (contactId in alreadyKnown) {
                    AddNearbyDeviceResult(
                        message = "$name is already added",
                        deviceId = contactId,
                        displayName = name,
                    )
                } else {
                    AddNearbyDeviceResult(
                        message = "Added $name, connection request sent",
                        deviceId = contactId,
                        displayName = name,
                        added = true,
                    )
                }
            }
            lastError = name
            kotlinx.coroutines.delay(400)
        }
        return AddNearbyDeviceResult(lastError)
    }

    /** Adds a device by dialing a LAN address directly (no invite code). */
    suspend fun addByHost(host: String): AddNearbyDeviceResult {
        if (connectionsSuspended) return AddNearbyDeviceResult("Connections are suspended")
        val peer = discovery.probeHost(host) ?: return AddNearbyDeviceResult(
            "No Mithaq device answered at $host",
        )
        if (peer.contactId == identity.contactId) {
            return AddNearbyDeviceResult("That is this device")
        }
        return when (addNearby(peer.contactId)) {
            "ADDED" -> {
                connections.requestReachability(peer.contactId)
                AddNearbyDeviceResult(
                    message = "Added ${peer.displayName}",
                    deviceId = peer.contactId,
                    displayName = peer.displayName,
                    added = true,
                )
            }
            "EXISTS" -> {
                connections.requestReachability(peer.contactId)
                AddNearbyDeviceResult(
                    message = "${peer.displayName} is already added",
                    deviceId = peer.contactId,
                    displayName = peer.displayName,
                )
            }
            "SELF" -> AddNearbyDeviceResult("That is this device")
            else -> AddNearbyDeviceResult("Could not add the device at $host")
        }
    }

    /** The local IPv4 subnet prefix, e.g. "192.168.100.". */
    fun localSubnetPrefix(): String {
        val address = localIpv4() ?: return ""
        val bytes = address.split(".")
        return if (bytes.size == 4) "${bytes[0]}.${bytes[1]}.${bytes[2]}." else ""
    }

    private fun localIpv4(): String? {
        var fallback: String? = null
        runCatching {
            val all = NetworkInterface.getNetworkInterfaces().toList()
            val ordered = all.filter { it.name.startsWith("wlan") || it.name.startsWith("swlan") } + all
            ordered.forEach { network ->
                if (!network.isUp || network.isLoopback) return@forEach
                network.inetAddresses.toList().forEach { address ->
                    if (address is Inet4Address && address.isSiteLocalAddress) {
                        val value = address.hostAddress ?: return@forEach
                        if (network.name.startsWith("wlan")) return value
                        if (fallback == null) fallback = value
                    }
                }
            }
        }
        return fallback
    }

    /**
     * Dismisses the key-change notice and deletes the device's old key from
     * this device.
     */
    fun dismissRotationNotice(contactId: String) {
        devices.dismissRotationNotice(contactId)
        refresh()
    }

    /** Marks the Android device-change notification as posted for this notice. */
    fun markRotationAlerted(contactId: String) {
        devices.markRotationAlerted(contactId)
    }

    /** Shows the persistent "Device changed" pill after the alert is dismissed. */
    fun showRotationPill(contactId: String) {
        devices.showRotationPill(contactId)
    }

    /**
     * The user says the new identity was not really this device. The changed
     * device is removed so they would have to pair again from scratch.
     */
    fun rejectRotation(contactId: String) {
        removeDevice(contactId)
        log("identity: user rejected key change for $contactId; device removed")
    }

    fun removeDevice(contactId: String) {
        val localContactId = localContactIdOf(contactId)
        // Tell the peer before the local record disappears. The other side
        // keeps the identity but marks it as no longer added.
        connections.sendContactRemoved(contactId)
        forgetPeerLinks(contactId)
        connections.disconnect(contactId, "device removed")
        devices.remove(contactId)
        if (localContactId != null && devicesOf(localContactId).isEmpty()) contacts.remove(localContactId)
        refresh()
    }

    /** Blocks or unblocks a whole contact, covering every device it owns. */
    fun setContactBlocked(localContactId: String, blocked: Boolean) {
        contacts.setBlocked(localContactId, blocked)
        devicesOf(localContactId).forEach { device ->
            val pending = device.pendingIncoming || device.pendingOutgoing
            if (blocked && pending) {
                devices.deny(device.contactId)
                incomingDropOffers.remove(device.contactId)
                notifier.cancel(device.contactId)
                connections.sendContactDecision(device.contactId, approved = false)
            } else {
                devices.setBlocked(device.contactId, blocked)
            }
        }
        if (blocked) {
            devicesOf(localContactId).forEach {
                streams.values
                    .filter { handle -> handle.contactId == it.contactId }
                    .toList()
                    .forEach { handle -> resetStreamHandle(handle, "contact blocked") }
                connections.disconnect(it.contactId, "contact blocked")
            }
        }
        refresh()
    }

    fun setDeviceBlocked(contactId: String, blocked: Boolean) {
        localContactIdOf(contactId)?.let { setContactBlocked(it, blocked) }
    }

    /** The user allows this contact, covering every device it owns. */
    fun approveContact(localContactId: String) {
        // Approve the devices first: a pending request is stored as blocked,
        // and the snapshot's contact sync would otherwise copy that back onto
        // the contact after the contact was already unblocked.
        val approvedDevices = devicesOf(localContactId)
        val wasRequest = approvedDevices.any { it.pendingIncoming || it.blocked }
        approvedDevices.forEach { device ->
            devices.approve(device.contactId)
            incomingDropOffers.remove(device.contactId)
            notifier.cancel(device.contactId)
            connections.sendContactDecision(device.contactId, approved = true)
        }
        contacts.setBlocked(localContactId, false)
        log("contact: approved $localContactId")
        refresh()
        // Allowing a single new device is also an add: offer to file it under
        // an existing contact. Multi-device devices are already organised.
        if (wasRequest && approvedDevices.size == 1) {
            offerContact(approvedDevices.first().contactId)
        }
    }

    /** The user denies or blocks this contact, covering every device it owns. */
    fun denyContact(localContactId: String) {
        contacts.setBlocked(localContactId, true)
        devicesOf(localContactId).forEach { device ->
            devices.deny(device.contactId)
            incomingDropOffers.remove(device.contactId)
            notifier.cancel(device.contactId)
            connections.sendContactDecision(device.contactId, approved = false)
        }
        log("contact: blocked $localContactId")
        refresh()
    }

    /**
     * The user declines a pending request without blocking. The contact stays
     * saved, the sender sees "Request rejected", and either side can ask again.
     */
    fun rejectContact(localContactId: String) {
        devicesOf(localContactId).forEach { device ->
            devices.reject(device.contactId)
            incomingDropOffers.remove(device.contactId)
            notifier.cancel(device.contactId)
            connections.sendContactDecision(device.contactId, approved = false)
        }
        // Rejecting a request is not a block; leaving the contact blocked would
        // keep showing "Blocked" after the user only declined this attempt.
        contacts.setBlocked(localContactId, false)
        log("contact: rejected $localContactId")
        refresh()
    }

    fun approveDevice(contactId: String) {
        localContactIdOf(contactId)?.let { approveContact(it) }
    }

    fun denyDevice(contactId: String) {
        localContactIdOf(contactId)?.let { denyContact(it) }
    }

    fun rejectDevice(contactId: String) {
        localContactIdOf(contactId)?.let { rejectContact(it) }
    }

    /** How an app's live session is carried: direct, relayed, or none. */
    fun connectionType(contactId: String): Int {
        if (connectionsSuspended) return AppConnectionType.NONE
        // A live stream waiting to be rebound to a new physical path has no
        // carrier right now, even if a warm backup has already become the
        // active session. Report NONE until the stream is attached again so
        // both sides of a call enter and leave reconnect symmetrically.
        val unbound = streams.values.any {
            it.contactId == contactId && it.connection?.isAlive() != true
        }
        if (unbound) return AppConnectionType.NONE
        val kind = connections.activePath(contactId)?.kind
            ?: return AppConnectionType.NONE
        return if (kind == "relay") AppConnectionType.RELAYED else AppConnectionType.DIRECT
    }

    /** Only apps the user has allowed may receive contact and connection events. */
    private fun approvedCallbacks(): List<RegisteredApp> =
        callbacks.values.filter { isApplicationApproved(it.appId) }

    private fun notifyAppConnectionType(contactId: String) {
        val type = connectionType(contactId)
        val previous = appConnectionTypes.put(contactId, type)
        if (previous == type) return
        approvedCallbacks().forEach { app ->
            runCatching { app.callback.onConnectionTypeChanged(contactId, type) }
        }
    }

    /**
     * Iroh can move from relay to a direct path inside one connection, without
     * closing the session, so session events alone would miss the switch. The
     * loop sleeps while there is no session and polls only while one exists;
     * otherwise an app that stays bound would keep a timer running for nothing.
     */
    private fun ensurePathWatcher() {
        if (connectionsSuspended || identityLocked) return
        if (pathWatchJob?.isActive == true) {
            pathWatchSignal.trySend(Unit)
            return
        }
        pathWatchJob = scope.launch {
            while (callbacks.isNotEmpty()) {
                if (connections.allSessions().isEmpty()) {
                    pathWatchSignal.receive()
                    continue
                }
                delay(5_000L)
                val active = connections.allSessions().mapTo(HashSet()) { it.contactId }
                active.forEach(::notifyAppConnectionType)
                appConnectionTypes.keys.filterNot(active::contains).forEach(::notifyAppConnectionType)
            }
            pathWatchJob = null
        }
    }

    fun contactsJson(): String {
        val array = JSONArray()
        val discoveredIds = if (connectionsSuspended) {
            emptySet()
        } else {
            discovery.known().mapTo(HashSet()) { it.contactId }
        }
        devices.all().forEach { device ->
            val activeEndpoint = connections.activeEndpoint(device.contactId)
            // The contact name can change after the device was linked, so read
            // the current value from the contact store instead of the snapshot
            // saved on the device.
            val localContactId = device.localContactId.ifBlank { device.contactId }
            val localContactName = contacts.get(localContactId)?.name
                ?.ifBlank { device.localContactName }
                ?: device.localContactName.ifBlank { device.displayName }
            array.put(
                JSONObject()
                    .put("contactId", device.contactId)
                    .put("displayName", device.displayName)
                    // The peer's own device name, kept separate from any local
                    // contact-level name the user has linked to this device.
                    .put("localContactId", device.localContactId)
                    .put("localContactName", localContactName)
                    .put("deviceKind", device.deviceKind)
                    .put("removedByPeer", device.removedByPeer)
                    .put("keyMismatch", device.keyMismatch)
                    .put("reachability", reachability(device.contactId))
                    .put("connectionType", connectionType(device.contactId))
                    .put("endpoint", (activeEndpoint ?: device.lastEndpoint)?.label() ?: JSONObject.NULL)
                    .put("nearby", device.contactId in discoveredIds)
                    .put("blocked", device.blocked)
                    .put("approved", device.approved)
                    .put("pendingIncoming", device.pendingIncoming)
                    .put("pendingOutgoing", device.pendingOutgoing)
                    .put("requestedAt", device.requestedAtEpochMs)
                    .put(
                        "apps",
                        JSONArray(remoteApps[device.contactId] ?: emptyList<String>()),
                    ),
            )
        }
        return array.toString()
    }

    /**
     * Application-facing phonebook: approved devices only, grouped into
     * Device -> Device. Pending, blocked, mismatched devices and all internal
     * endpoints/diagnostics stay inside Mithaq.
     */
    fun publicContactsJson(): String {
        val contactBooks = LinkedHashMap<String, JSONObject>()
        val deviceLists = LinkedHashMap<String, JSONArray>()
        devices.all().forEach { storedDevice ->
            if (!storedDevice.approved || storedDevice.blocked || storedDevice.keyMismatch ||
                storedDevice.removedByPeer || storedDevice.unpaired
            ) return@forEach
            val localContactId = storedDevice.localContactId.ifBlank { storedDevice.contactId }
            val localContactName = contacts.get(localContactId)?.name
                ?.ifBlank { storedDevice.localContactName }
                ?: storedDevice.localContactName.ifBlank { storedDevice.displayName }
            val contactBook = contactBooks.getOrPut(localContactId) {
                deviceLists[localContactId] = JSONArray()
                JSONObject()
                    .put("id", localContactId)
                    .put("name", localContactName)
            }
            if ((contactBook.optString("name")).isBlank() && localContactName.isNotBlank()) {
                contactBook.put("name", localContactName)
            }
            val deviceJson = JSONObject()
                .put("id", storedDevice.contactId)
                .put("name", storedDevice.alias.ifBlank { storedDevice.displayName })
            if (storedDevice.deviceKind.isNotBlank()) deviceJson.put("kind", storedDevice.deviceKind)
            deviceLists.getValue(localContactId).put(deviceJson)
        }
        val array = JSONArray()
        contactBooks.values.forEach { contactBook ->
            contactBook.put("devices", deviceLists.getValue(contactBook.getString("id")))
            array.put(contactBook)
        }
        return array.toString()
    }

    fun discoveredJson(): String {
        val array = JSONArray()
        discovery.known().forEach {
            array.put(
                JSONObject()
                    .put("contactId", it.contactId)
                    .put("displayName", it.displayName)
                    .put("endpoint", it.endpoint.label())
                    .put("known", devices.get(it.contactId) != null),
            )
        }
        return array.toString()
    }

    // ---- On-demand discovery and reachability ----------------------------------

    /**
     * The Mithaq window became visible or hidden. Discovery is fast only while
     * somebody can actually see the nearby list; a dial boosts it separately.
     * MithaqDrop also only runs while the app is open.
     */
    fun setUiVisible(visible: Boolean) {
        val wasVisible = uiVisible
        if (wasVisible != visible) log("ui: ${if (visible) "visible" else "hidden"}")
        uiVisible = visible
        ble.setUiVisible(visible)
        if (connectionsSuspended) {
            ble.setDropMode(false)
            clearDropCandidate()
            return
        }
        ble.setDropMode(mithaqDrop && visible)
        if (!visible) {
            clearDropCandidate()
        } else {
            scanDrop()
            if (!wasVisible) {
                publishEndpointRecords("foreground", ENDPOINT_REFRESH_MIN_INTERVAL_MS)
            }
        }
    }

    /**
     * Turns MithaqDrop on or off. On forces Bluetooth and its auto-enable
     * option on, because proximity sharing is meaningless without the radio.
     * Turning it off does not turn Bluetooth back off behind the user's back.
     */
    fun setMithaqDrop(enabled: Boolean) {
        if (mithaqDrop == enabled) return
        mithaqDrop = enabled
        prefs.edit().putBoolean(KEY_MITHAQ_DROP, enabled).apply()
        if (enabled) {
            log("mithaqdrop: on")
            if (!options.bluetooth || !options.autoBluetooth) {
                setConnectionOptions(options.copy(bluetooth = true, autoBluetooth = true))
            }
        } else {
            log("mithaqdrop: off")
            clearDropCandidate()
        }
        ble.setDropMode(enabled && uiVisible && !connectionsSuspended)
        refresh()
    }

    /**
     * One pass of proximity detection. A peer only becomes a candidate after it
     * has stayed the strongest sighting for a short hold, so walking past a
     * phone does not raise a prompt.
     */
    private fun scanDrop() {
        if (!ConnectionSuspensionPolicy.connectionsAllowed(started, identityLocked, connectionsSuspended)) return
        if (!mithaqDrop || !uiVisible) {
            clearDropCandidate()
            return
        }
        val now = System.currentTimeMillis()
        // Do not offer a phone that is already added, already has a request
        // in flight, or is blocked. A rejected or peer-removed record is not an
        // active relationship, so a deliberate close-range share can ask again.
        val knownTags = devices.all()
            .filter {
                it.approved || it.pendingIncoming || it.pendingOutgoing ||
                    it.requestQueued || it.blocked
            }
            .mapTo(HashSet()) { BleTransport.tagFor(it.publicKey) }
        // The transport already reports a smoothed signal, so the threshold can
        // be trusted directly. A peer below the keep threshold is no longer
        // close: hide immediately instead of letting the prompt linger while
        // the phone moves away. A peer that stopped advertising for the whole
        // freshness window is gone as well.
        val peer = ble.strongestPeer(
            maxAgeMs = DROP_STALE_MS,
            minRssi = DROP_KEEP_RSSI,
        )?.takeIf { it.tag !in knownTags }
        if (peer == null) {
            clearDropCandidate()
            return
        }
        if (peer.tag != dropTag) {
            dropTag = peer.tag
            dropSinceEpochMs = now
            log("mithaqdrop: closest ${peer.name} at ${peer.rssi} dBm")
            if (dropCandidate != null) {
                dropCandidate = null
                refresh()
            }
            return
        }
        if (dropCandidate != null) return
        // The prompt appears only after the signal has stayed above the entry
        // threshold for the hold window, so brushing past a phone is ignored
        // while a phone held close is offered quickly.
        if (peer.rssi < DROP_MIN_RSSI) {
            dropSinceEpochMs = now
            return
        }
        if (now - dropSinceEpochMs < DROP_HOLD_MS) return
        if (now < (dropDismissedUntil[peer.tag] ?: 0L)) return
        dropCandidate = DropCandidateView(
            tag = peer.tag,
            displayName = peer.name,
            kind = peer.kind,
        )
        log("mithaqdrop: ${peer.name} is close (${peer.rssi} dBm)")
        refresh()
    }

    private fun clearDropCandidate() {
        val had = dropCandidate != null
        dropCandidate = null
        dropTag = ""
        dropSinceEpochMs = 0L
        if (had) {
            log("mithaqdrop: cleared")
            refresh()
        }
    }

    /** The user declined the closest device; stay quiet for a while. */
    fun dismissDrop(tag: String) {
        val name = dropCandidate?.takeIf { it.tag == tag }?.displayName
        dropDismissedUntil[tag] = System.currentTimeMillis() + DROP_DISMISS_MS
        dropCandidate = null
        dropTag = ""
        dropSinceEpochMs = 0L
        log("mithaqdrop: dismissed ${name ?: "the nearby device"}")
        refresh()
    }

    /**
     * Sends the share offer after the user confirms. The offer carries only a
     * marker: both sides see the same full-screen prompt and no code is shown.
     */
    suspend fun shareDrop(tag: String): String {
        if (connectionsSuspended) return "Connections are suspended"
        val peer = ble.freshest(tag, 15_000)
            ?: return "That device moved away"
        val known = devices.all().firstOrNull { BleTransport.tagFor(it.publicKey) == tag }
        if (known?.approved == true) return "${known.displayName} is already added"
        val (contactId, name) = connections.addBluetooth(peer, drop = true)
        if (contactId.isEmpty()) {
            return "Could not share with ${peer.name}. Check that MithaqDrop is on there " +
                "and the phone is still close."
        }
        if (contactId == "!") return "That device already exists with a different key"
        // Both phones showed their own prompt. If the other device offered
        // first, this tap is the confirmation of that offer, not a second one.
        if (devices.get(contactId)?.pendingIncoming == true) {
            approveDevice(contactId)
            dropCandidate = null
            dropTag = ""
            dropSinceEpochMs = 0L
            dropDismissedUntil[tag] = System.currentTimeMillis() + DROP_DISMISS_MS
            log("mithaqdrop: allowed $name's offer")
            refresh()
            return "Allowed $name to connect"
        }
        requestConnection(contactId, drop = true)
        dropCandidate = null
        dropTag = ""
        dropSinceEpochMs = 0L
        // Do not offer the same phone again while the request is in flight.
        dropDismissedUntil[tag] = System.currentTimeMillis() + DROP_DISMISS_MS
        log("mithaqdrop: offered to $name")
        refresh()
        // A Drop share is an add too: offer to file the new device under an
        // existing contact once the offer is on its way.
        offerContact(contactId)
        return "Asked $name to allow the connection"
    }

    fun scan(timeoutMs: Long) {
        if (connectionsSuspended) return
        scope.launch {
            log("discovery: manual scan for ${timeoutMs}ms")
            val found = runCatching { discovery.probe(timeoutMs) }.getOrDefault(emptyList())
            log("discovery: ${found.size} peer(s) answered")
            refresh()
        }
    }

    fun requestReachability(
        contactId: String,
        force: Boolean = false,
        announce: Boolean = false,
    ) {
        if (connectionsSuspended || identityLocked) return
        if (!force && connections.inReachabilityCooldown(contactId)) {
            // Still let the connection layer record the honest offline state,
            // but skip the log and DHT publish work for a throttled app poll.
            connections.requestReachability(contactId, force, announce)
            return
        }
        log("reachability: request $contactId force=$force announce=$announce")
        publishEndpointRecords("connect", ENDPOINT_REFRESH_MIN_INTERVAL_MS)
        connections.requestReachability(contactId, force, announce)
    }

    /**
     * Sends a fresh connection request for a device that is not approved yet.
     * The request is queued and retried over every path until it reaches the
     * peer, so it works even if the peer is offline when the user taps.
     */
    fun requestConnection(contactId: String, drop: Boolean = false) {
        if (connectionsSuspended || identityLocked) return
        val device = devices.get(contactId) ?: return
        if (device.blocked || device.keyMismatch) return
        if (device.approved) {
            connections.requestReachability(contactId, force = true, announce = true)
            return
        }
        log("device: queued a new request for ${device.displayName}")
        devices.queueRequest(contactId)
        connections.requestAgain(contactId, drop)
    }

    /** Queues a fresh request for every device owned by a contact. */
    fun requestContact(localContactId: String) {
        devicesOf(localContactId).forEach { requestConnection(it.contactId) }
        refresh()
    }

    /** True only for approved, usable devices exposed through the public book. */
    fun isPublicDevice(deviceId: String): Boolean {
        val device = devices.get(deviceId) ?: return false
        return device.approved && !device.blocked && !device.keyMismatch &&
            !device.removedByPeer && !device.unpaired
    }

    fun reachability(contactId: String): Int = ConnectionSuspensionPolicy.reachability(
        suspended = connectionsSuspended,
        current = connections.currentReachability(contactId),
        unreachable = Reachability.UNREACHABLE,
    )

    // ---- Application registry --------------------------------------------------

    fun registerApplication(
        appId: String,
        callback: MithaqAppCallback,
    ) {
        require(appId.isNotBlank()) { "appId must not be blank" }
        // Re-registering a callback keeps the ports this application already
        // opened, so a bind retry never silently closes a listener.
        val ports = callbacks[appId]?.ports ?: emptySet()
        callbacks[appId] = RegisteredApp(appId, callback, ports)
        appLastActive[appId] = System.currentTimeMillis()
        val state = applicationState(appId)
        when {
            revokedApps.contains(appId) -> log("app: denied revoked $appId")
            !isApplicationApproved(appId) -> log("app: $appId is waiting for approval")
            connectionsSuspended -> log("app: registered $appId (connections suspended)")
            else -> log("app: registered $appId")
        }
        callback.onServiceState(state)
        if (state == STATE_REGISTERED) {
            connections.broadcastAvailability()
            // Seed the new app with whatever is already connected.
            connections.allSessions().forEach { session ->
                runCatching {
                    callback.onConnectionTypeChanged(
                        session.contactId,
                        connectionType(session.contactId),
                    )
                }
            }
        }
        if (!connectionsSuspended) ensurePathWatcher()
        resolvePendingWakes(appId)
        refresh()
    }

    /**
     * Opens one numeric port for new incoming connections. Returns true when
     * the application is registered and the port is now listening. Existing
     * connections are unaffected; a port with no listener refuses new arrivals.
     */
    fun listen(appId: String, port: Int): Boolean {
        require(port in 1..65535) { "port must be in 1..65535" }
        val app = callbacks[appId] ?: return false
        if (port in app.ports) return true
        callbacks[appId] = app.copy(ports = app.ports + port)
        log("app: listening $appId port $port")
        connections.broadcastAvailability()
        resolvePendingWakes(appId)
        refresh()
        return true
    }

    /** Stops accepting new connections on one port; existing connections stay. */
    fun closePort(appId: String, port: Int) {
        val app = callbacks[appId] ?: return
        if (port !in app.ports) return
        callbacks[appId] = app.copy(ports = app.ports - port)
        log("app: closed $appId port $port")
        connections.broadcastAvailability()
        refresh()
    }

    fun isApplicationListening(appId: String, port: Int): Boolean =
        callbacks[appId]?.ports?.contains(port) == true && isApplicationApproved(appId)

    fun unregisterApplication(appId: String) {
        resetStreamsForApp(appId, "app unregistered")
        callbacks.remove(appId)
        log("app: unregistered $appId")
        connections.broadcastAvailability()
        refresh()
    }

    fun registeredAppIds(): List<String> =
        callbacks.values
            .filter { it.ports.isNotEmpty() && isApplicationApproved(it.appId) }
            .map { it.appId }
            .distinct()
            .sorted()

    fun applicationState(appId: String): Int = ConnectionSuspensionPolicy.applicationState(
        suspended = connectionsSuspended,
        revoked = revokedApps.contains(appId),
        approved = isApplicationApproved(appId),
        registered = STATE_REGISTERED,
        unavailable = STATE_UNAVAILABLE,
        pending = STATE_PENDING,
        suspendedState = STATE_SUSPENDED,
    )

    fun isApplicationApproved(appId: String): Boolean =
        synchronized(approvedApps) { approvedApps.contains(appId) }

    fun revokeApplication(appId: String) {
        revokedApps.add(appId)
        approvedApps.remove(appId)
        appApprovedAt.remove(appId)
        prefs.edit().remove(KEY_APP_APPROVED_AT_PREFIX + appId).apply()
        persistAppAccess()
        appLastActive[appId] = System.currentTimeMillis()
        resetStreamsForApp(appId, "access revoked")
        callbacks[appId]?.callback?.onServiceState(STATE_UNAVAILABLE)
        log("app: revoked $appId")
        connections.broadcastAvailability()
        refresh()
    }

    fun allowApplication(appId: String) {
        revokedApps.remove(appId)
        approvedApps.add(appId)
        val now = System.currentTimeMillis()
        appApprovedAt[appId] = now
        prefs.edit().putLong(KEY_APP_APPROVED_AT_PREFIX + appId, now).apply()
        persistAppAccess()
        appLastActive[appId] = now
        callbacks[appId]?.callback?.onServiceState(applicationState(appId))
        log("app: allowed $appId")
        connections.broadcastAvailability()
        refresh()
    }

    private fun persistAppAccess() {
        prefs.edit()
            .putStringSet(KEY_REVOKED_APPS, synchronized(revokedApps) { revokedApps.toSet() })
            .putStringSet(KEY_APPROVED_APPS, synchronized(approvedApps) { approvedApps.toSet() })
            .apply()
    }

    private fun resetStreamsForApp(appId: String, reason: String) {
        streams.values
            .filter { it.appId == appId }
            .toList()
            .forEach { handle ->
                resetStreamHandle(handle, reason, notifyApp = !handle.state.isLocalClosed)
            }
    }

    // ---- Explicit app wake -----------------------------------------------------

    private fun wakePermission(): String =
        appContext.packageName + ".permission.ACCESS_SERVICE"

    private fun removePendingWakeLocked(pending: PendingWake): Boolean {
        val removed = pendingWakes.remove(pending.key, pending)
        pendingWakeByStream.remove(pending.globalId, pending)
        pendingWakeJobs.remove(pending.globalId)?.cancel()
        return removed
    }

    private fun takePendingWakeLocked(globalId: Int): PendingWake? {
        val pending = pendingWakeByStream[globalId] ?: return null
        removePendingWakeLocked(pending)
        return pending
    }

    /**
     * Accepts the first stream for an approved application that has no live
     * listener but declares a wake service for the port. The stream is held
     * unread (so no ACK is sent and the sender is backpressured by the receive
     * window) until the application registers and opens the port.
     */
    private fun startWakeStream(
        appId: String,
        port: Int,
        connection: PeerConnection,
        remoteStreamId: Int,
        token: Long,
    ): Boolean {
        val key = "$appId\u0000${connection.contactId}"
        val now = SystemClock.elapsedRealtime()
        var rejection: String? = null
        var wakeBinding: WakeBinding? = null
        var pending: PendingWake? = null
        synchronized(wakeLock) {
            if (pendingWakes.containsKey(key)) {
                rejection = "stream: rejected ${connection.contactId}/$appId:$port (wake busy)"
                return@synchronized
            }
            val declaration = AppWakeManifest.find(
                context = appContext,
                appId = appId,
                port = port,
                requiredPermission = wakePermission(),
            )
            if (declaration == null) {
                rejection = "stream: rejected ${connection.contactId}/$appId:$port (no listener on port)"
                return@synchronized
            }
            if (wakeBindings[appId] == null) {
                val last = lastWakeAttemptAt[appId]
                if (last != null && now - last < WAKE_RATE_LIMIT_MS) {
                    rejection = "stream: rejected ${connection.contactId}/$appId:$port (wake rate limited)"
                    return@synchronized
                }
                val component = ComponentName(appId, declaration.serviceClass)
                val candidate = WakeBinding(appId, component)
                val intent = Intent(AppWakeManifest.ACTION).setComponent(component)
                lastWakeAttemptAt[appId] = now
                val bound = runCatching {
                    appContext.bindService(intent, candidate, Context.BIND_AUTO_CREATE)
                }.getOrDefault(false)
                if (!bound) {
                    rejection = "wake: could not bind $appId (${declaration.serviceClass})"
                    return@synchronized
                }
                candidate.bound = true
                wakeBindings[appId] = candidate
                wakeBinding = candidate
            }
            val globalId = nextStreamId.getAndIncrement()
            val handle = StreamHandle(
                globalId = globalId,
                appId = appId,
                contactId = connection.contactId,
                port = port,
                token = token,
                incoming = true,
            )
            handle.connection = connection
            handle.remoteStreamId = remoteStreamId
            streams[globalId] = handle
            streamsByRemote[RemoteStreamKey(connection, remoteStreamId)] = handle
            appStreamsOpened.computeIfAbsent(appId) { AtomicInteger() }.incrementAndGet()
            noteAppLink(appId, connection.contactId)
            touchApp(appId)
            val waiting = PendingWake(
                key = key,
                appId = appId,
                contactId = connection.contactId,
                port = port,
                globalId = globalId,
                handle = handle,
            )
            pendingWakes[key] = waiting
            pendingWakeByStream[globalId] = waiting
            pending = waiting
        }
        rejection?.let {
            log(it)
            return false
        }
        val waiting = pending ?: return false
        wakeBinding?.let {
            log("wake: requested $appId port $port via ${it.component.flattenToShortString()}")
        }
        val timeout = scope.launch {
            try {
                delay(WAKE_TIMEOUT_MS)
                failPendingWake(waiting.globalId, "wake timed out")
            } finally {
                pendingWakeJobs.remove(waiting.globalId)
            }
        }
        pendingWakeJobs[waiting.globalId] = timeout
        log("stream: incoming #${waiting.globalId} ${waiting.contactId}/${waiting.appId}:${waiting.port} (waking app)")
        refresh()
        notifyAppConnectionType(waiting.contactId)
        connections.reviewStreamPaths(waiting.contactId)
        // The application may have registered while bindService ran.
        resolvePendingWakes(appId)
        return true
    }

    /** Delivers any held streams once the app is registered and listening. */
    private fun resolvePendingWakes(appId: String) {
        val ready = ArrayList<PendingWake>()
        synchronized(wakeLock) {
            pendingWakes.values
                .filter { it.appId == appId }
                .forEach { pending ->
                    val app = callbacks[appId]
                    if (app != null && isApplicationApproved(appId) && pending.port in app.ports) {
                        if (removePendingWakeLocked(pending)) ready += pending
                    }
                }
        }
        if (ready.isEmpty()) return
        for (pending in ready) {
            val app = callbacks[pending.appId]
            if (app != null && isApplicationApproved(pending.appId) &&
                pending.port in app.ports
            ) {
                touchApp(pending.appId)
                log(
                    "stream: #${pending.globalId} released after wake " +
                        "${pending.contactId}/${pending.appId}:${pending.port}",
                )
                refresh()
                notifyAppConnectionType(pending.contactId)
                app.callback.onIncomingConnection(
                    pending.globalId,
                    pending.contactId,
                    pending.port,
                )
            } else {
                resetStreamHandle(
                    pending.handle,
                    "wake listener changed",
                    notifyApp = false,
                )
            }
        }
        releaseWakeBindingIfIdle(appId)
    }

    private fun failPendingWake(globalId: Int, reason: String) {
        val pending = synchronized(wakeLock) { takePendingWakeLocked(globalId) } ?: return
        log("stream: #${pending.globalId} $reason")
        resetStreamHandle(pending.handle, reason, notifyPeer = true, notifyApp = false)
        releaseWakeBindingIfIdle(pending.appId)
    }

    private fun failWakeBinding(binding: WakeBinding, reason: String) {
        val affected = synchronized(wakeLock) {
            val current = wakeBindings[binding.appId] === binding
            if (current) wakeBindings.remove(binding.appId)
            val waiting = if (current) {
                pendingWakes.values.filter { it.appId == binding.appId }
            } else {
                emptyList()
            }
            waiting.forEach { removePendingWakeLocked(it) }
            waiting
        }
        binding.unbind()
        affected.forEach { pending ->
            log("stream: #${pending.globalId} $reason")
            resetStreamHandle(pending.handle, reason, notifyPeer = true, notifyApp = false)
        }
        if (affected.isNotEmpty()) releaseWakeBindingIfIdle(binding.appId)
    }

    /**
     * Keeps the explicit wake binding while any held or live stream needs the
     * application process, then releases it so the process can be cached or
     * reclaimed normally.
     */
    private fun releaseWakeBindingIfIdle(appId: String) {
        val binding = synchronized(wakeLock) {
            if (pendingWakes.values.any { it.appId == appId }) return
            if (streams.values.any {
                    it.appId == appId && !it.state.isLocalClosed && !it.state.isReset
                }
            ) {
                return
            }
            wakeBindings.remove(appId)
        } ?: return
        binding.unbind()
        log("wake: released $appId")
    }

    private fun releaseAllWakeBindings() {
        val (dropped, bindings) = synchronized(wakeLock) {
            val waiting = pendingWakes.values.toList()
            waiting.forEach { removePendingWakeLocked(it) }
            val all = wakeBindings.values.toList()
            wakeBindings.clear()
            waiting to all
        }
        bindings.forEach { it.unbind() }
        dropped.forEach { pending ->
            if (pending.handle.state.isLocalClosed || pending.handle.state.isReset) return@forEach
            log("stream: #${pending.globalId} wake cancelled")
            resetStreamHandle(pending.handle, "wake cancelled", notifyApp = false)
        }
    }

    private fun appViews(): List<AppView> {
        val ids = (
            callbacks.keys +
                synchronized(revokedApps) { revokedApps.toSet() } +
                synchronized(approvedApps) { approvedApps.toSet() } +
                appLastActive.keys
            ).toSortedSet()
        return ids.map { appId ->
            val app = callbacks[appId]
            val appStreams = streams.values.filter { it.appId == appId }
            AppView(
                appId = appId,
                protocolVersion = if (app != null) 1 else 0,
                lastActiveEpochMs = appLastActive[appId] ?: 0L,
                openStreams = appStreams.size,
                activeContacts = appStreams.mapTo(HashSet()) { it.contactId }.size,
                approved = isApplicationApproved(appId),
                revoked = synchronized(revokedApps) { revokedApps.contains(appId) },
                approvedAtEpochMs = appApprovedAt[appId] ?: 0L,
                running = app != null,
                streamsOpened = appStreamsOpened[appId]?.get() ?: 0,
                bytesSent = appBytesSent[appId]?.get() ?: 0L,
                bytesReceived = appBytesReceived[appId]?.get() ?: 0L,
            )
        }
    }

    private fun appConnectionViews(): List<AppConnectionView> {
        val now = System.currentTimeMillis()
        val rows = mutableListOf<AppConnectionView>()
        val openContacts = mutableMapOf<String, MutableSet<String>>()
        streams.values.forEach { handle ->
            val connection = handle.connection
            openContacts.computeIfAbsent(handle.appId) { mutableSetOf() }.add(handle.contactId)
            rows += AppConnectionView(
                streamId = handle.globalId,
                appId = handle.appId,
                contactId = handle.contactId,
                displayName = devices.get(handle.contactId)?.displayName ?: handle.contactId.take(10),
                port = handle.port,
                incoming = handle.incoming,
                transport = connection?.transport?.label ?: "Waiting",
                openForMs = (now - handle.openedAtEpochMs).coerceAtLeast(0),
                bytes = handle.sentBytes.get() + handle.receivedBytes.get(),
                streamOpen = true,
                activeLink = connection?.isAlive() == true,
            )
        }
        appLinkContacts.forEach { (appId, byContact) ->
            byContact.forEach { (contactId, lastUsed) ->
                if (now - lastUsed > APP_LINK_TTL_MS) return@forEach
                if (openContacts[appId]?.contains(contactId) == true) return@forEach
                val paths = connections.pathsFor(contactId)
                if (paths.isEmpty()) return@forEach
                val (connection, active) = paths.firstOrNull { it.second } ?: paths.first()
                val device = devices.get(contactId)
                rows += AppConnectionView(
                    streamId = -1,
                    appId = appId,
                    contactId = contactId,
                    displayName = device?.alias?.ifBlank { device.displayName } ?: contactId.take(10),
                    port = 0,
                    incoming = false,
                    transport = connection.transport.label,
                    openForMs = (now - lastUsed).coerceAtLeast(0),
                    bytes = 0L,
                    streamOpen = false,
                    activeLink = active,
                )
            }
        }
        return rows.sortedWith(
            compareByDescending<AppConnectionView> { it.streamOpen }
                .thenByDescending { it.activeLink }
                .thenByDescending { it.openForMs },
        )
    }

    // ---- Virtual connections ---------------------------------------------------

    /**
     * A connection that has stayed open for more than a moment is a call, a
     * file transfer or another live session; a one-shot message send opens and
     * closes too quickly to count. Only those long-lived connections are worth
     * moving off a low-capacity local link.
     */
    private fun hasOpenStreams(contactId: String): Boolean {
        val now = System.currentTimeMillis()
        return streams.values.any {
            it.contactId == contactId && !it.state.isLocalClosed &&
                now - it.openedAtEpochMs >= REALTIME_STREAM_MS
        }
    }

    /**
     * Opens the app's port on a device. Device IDs are addresses and
     * the calling package is the port; the app never chooses a path or a
     * stream name. Failures use standard socket meanings via [MithaqConnectError].
     */
    suspend fun connect(
        appId: String,
        deviceId: String,
        port: Int,
        timeoutMs: Long,
    ): Int {
        require(port in 1..65535) { "port must be in 1..65535" }
        ensureConnectAllowed(appId, deviceId)
        if (streams.values.count { it.contactId == deviceId } >= MAX_STREAMS_PER_CONTACT) {
            throw MithaqConnectException(MithaqConnectError.REFUSED, "too many connections")
        }
        val deadline = if (timeoutMs > 0L) {
            System.currentTimeMillis() + timeoutMs
        } else {
            Long.MAX_VALUE
        }
        // Mithaq owns the retry pace for an offline device. Apps may ask as
        // often as they like; a dial that just failed holds off the next full
        // multi-transport attempt instead of repeating it.
        val cooling = connections.inReachabilityCooldown(deviceId) &&
            connections.find(deviceId)?.isAlive() != true
        if (!cooling) {
            log("connect: open request app=$appId device=$deviceId")
            publishEndpointRecords("stream", ENDPOINT_REFRESH_MIN_INTERVAL_MS)
        }
        var retriedDeadPath = false
        while (true) {
            ensureConnectAllowed(appId, deviceId)
            val remaining = remainingMs(deadline)
            if (remaining == 0L) {
                throw MithaqConnectException(MithaqConnectError.TIMEOUT, "connect timed out")
            }
            val connection = ensureConnectionForConnect(deviceId, deadline)
            ensureConnectAllowed(appId, deviceId)
            val globalId = nextStreamId.getAndIncrement()
            val token = newStreamToken()
            val handle = StreamHandle(
                globalId = globalId,
                appId = appId,
                contactId = deviceId,
                port = port,
                token = token,
                incoming = false,
            )
            var allocated = -1
            val openTimeout = when {
                remaining == Long.MAX_VALUE -> 8_000L
                else -> minOf(8_000L, remaining)
            }
            try {
                val remoteId = connection.openRemoteStream(appId, port, token, openTimeout) { id ->
                    allocated = id
                    handle.connection = connection
                    handle.remoteStreamId = id
                    streams[globalId] = handle
                    streamsByRemote[RemoteStreamKey(connection, id)] = handle
                }
                if (connectionsSuspended || !isApplicationApproved(appId)) {
                    resetStreamHandle(handle, "access changed while connecting", notifyApp = false)
                    throw MithaqConnectException(MithaqConnectError.SECURITY)
                }
                if (handle.connection !== connection || handle.remoteStreamId != remoteId) {
                    handle.connection = connection
                    handle.remoteStreamId = remoteId
                }
                handle.unboundSinceEpochMs = 0L
                appStreamsOpened.computeIfAbsent(appId) { AtomicInteger() }.incrementAndGet()
                noteAppLink(appId, deviceId)
                touchApp(appId)
                log("connect: app=$appId device=$deviceId port=$port handle=$globalId")
                refresh()
                connections.reviewStreamPaths(deviceId)
                return globalId
            } catch (error: PeerConnection.StreamOpenException) {
                cleanupFailedOpen(connection, handle, allocated, globalId)
                if (error.failure == PeerConnection.OpenFailure.REJECTED) {
                    throw MithaqConnectException(
                        MithaqConnectError.REFUSED,
                        "peer application is not listening",
                        error,
                    )
                }
                if (error.failure == PeerConnection.OpenFailure.DISCONNECTED) {
                    if (!retriedDeadPath && remainingMs(deadline) != 0L) {
                        retriedDeadPath = true
                        continue
                    }
                    throw MithaqConnectException(
                        if (remainingMs(deadline) == 0L) MithaqConnectError.TIMEOUT
                        else MithaqConnectError.NO_ROUTE,
                        "no path to device",
                        error,
                    )
                }
                throw MithaqConnectException(MithaqConnectError.TIMEOUT, "connect timed out", error)
            } catch (error: kotlinx.coroutines.CancellationException) {
                cleanupFailedOpen(connection, handle, allocated, globalId)
                throw error
            } catch (error: Exception) {
                cleanupFailedOpen(connection, handle, allocated, globalId)
                if (error is MithaqConnectException) throw error
                throw MithaqConnectException(
                    MithaqConnectError.NO_ROUTE,
                    "no path to device",
                    error,
                )
            }
        }
    }

    private fun ensureConnectAllowed(appId: String, deviceId: String) {
        if (connectionsSuspended) {
            throw MithaqConnectException(MithaqConnectError.SECURITY, "connections are suspended")
        }
        if (!isApplicationApproved(appId)) {
            throw MithaqConnectException(MithaqConnectError.SECURITY, "app access is not approved")
        }
        val device = devices.get(deviceId)
        if (device == null || device.blocked || device.keyMismatch ||
            !device.approved || device.removedByPeer || device.unpaired
        ) {
            throw MithaqConnectException(MithaqConnectError.UNKNOWN_HOST, "unknown device")
        }
    }

    private fun remainingMs(deadline: Long): Long = when (deadline) {
        Long.MAX_VALUE -> Long.MAX_VALUE
        else -> (deadline - System.currentTimeMillis()).coerceAtLeast(0L)
    }

    private suspend fun ensureConnectionForConnect(
        deviceId: String,
        deadline: Long,
    ): PeerConnection {
        val remaining = remainingMs(deadline)
        if (remaining == 0L) {
            throw MithaqConnectException(MithaqConnectError.TIMEOUT, "connect timed out")
        }
        val connection = try {
            if (remaining == Long.MAX_VALUE) {
                connections.ensureConnection(deviceId)
            } else {
                withTimeoutOrNull(remaining) { connections.ensureConnection(deviceId) }
                    ?: throw MithaqConnectException(MithaqConnectError.TIMEOUT, "connect timed out")
            }
        } catch (error: MithaqConnectException) {
            throw error
        } catch (error: kotlinx.coroutines.TimeoutCancellationException) {
            throw MithaqConnectException(MithaqConnectError.TIMEOUT, "connect timed out", error)
        } catch (error: kotlinx.coroutines.CancellationException) {
            throw error
        } catch (error: Exception) {
            if (connectionsSuspended) {
                throw MithaqConnectException(MithaqConnectError.SECURITY, "connections are suspended", error)
            }
            val device = devices.get(deviceId)
            if (device == null || device.blocked || device.keyMismatch ||
                !device.approved || device.removedByPeer || device.unpaired
            ) {
                throw MithaqConnectException(MithaqConnectError.UNKNOWN_HOST, "unknown device", error)
            }
            throw MithaqConnectException(MithaqConnectError.NO_ROUTE, "no path to device", error)
        }
        if (!connection.isAlive()) {
            throw MithaqConnectException(MithaqConnectError.NO_ROUTE, "no path to device")
        }
        return connection
    }

    private fun cleanupFailedOpen(
        connection: PeerConnection,
        handle: StreamHandle,
        allocated: Int,
        globalId: Int,
    ) {
        streams.remove(globalId, handle)
        if (allocated > 0) {
            streamsByRemote.remove(RemoteStreamKey(connection, allocated), handle)
            if (connection.isAlive()) runCatching { connection.sendReset(allocated) }
        }
    }

    private fun newStreamToken(): Long {
        var token = java.util.concurrent.ThreadLocalRandom.current().nextLong()
        if (token == 0L) token = 1L
        return token
    }

    /**
     * Writes all bytes, blocking while the peer's receive window is full. The
     * bytes are retained for replay after a path switch until the peer's
     * application consumes them; nothing is silently dropped.
     */
    fun writeConnection(handleId: Int, appId: String, data: ByteArray): Int {
        val handle = streams[handleId] ?: return ConnectionIo.UNKNOWN
        if (handle.appId != appId) return ConnectionIo.UNKNOWN
        if (data.isEmpty()) return handle.state.writeStatus()
        synchronized(handle.writeMutex) {
            var offset = 0
            while (offset < data.size) {
                val length = minOf(MAX_CHUNK, data.size - offset)
                val chunk = data.copyOfRange(offset, offset + length)
                val grant = handle.state.writeChunk(chunk)
                if (grant.status != ConnectionIo.OK) return grant.status
                val sent = sendReservedChunk(handle, grant.offset, chunk)
                if (sent != ConnectionIo.OK) return sent
                countBytes(appBytesSent, handle.appId, length)
                countBytes(contactBytesSent, handle.contactId, length)
                handle.sentBytes.addAndGet(length.toLong())
                offset += length
            }
        }
        touchApp(handle.appId)
        return ConnectionIo.OK
    }

    private fun sendReservedChunk(handle: StreamHandle, startOffset: Long, data: ByteArray): Int {
        synchronized(handle.sendLock) {
            // A reserved chunk was accepted before any later close/shutdown, so
            // it must still go out before that FIN. Only RST drops it.
            if (handle.state.isReset) return ConnectionIo.RESET
            val connection = handle.connection ?: return ConnectionIo.OK
            val remote = handle.remoteStreamId
            if (remote <= 0 || !connection.isAlive()) return ConnectionIo.OK
            sendChunks(connection, remote, data, startOffset)
            return ConnectionIo.OK
        }
    }

    private fun sendChunks(
        connection: PeerConnection,
        remoteStreamId: Int,
        data: ByteArray,
        startOffset: Long,
    ) {
        var offset = 0
        while (offset < data.size) {
            val length = minOf(MAX_CHUNK, data.size - offset)
            connection.sendData(
                remoteStreamId,
                startOffset + offset,
                data.copyOfRange(offset, offset + length),
            )
            offset += length
        }
    }

    fun readConnection(
        handleId: Int,
        appId: String,
        maxBytes: Int,
        timeoutMs: Long,
    ): MithaqReadResult {
        val handle = streams[handleId] ?: return MithaqReadResult(ConnectionIo.UNKNOWN)
        if (handle.appId != appId) return MithaqReadResult(ConnectionIo.UNKNOWN)
        val clamped = maxBytes.coerceIn(1, MAX_CHUNK)
        val result = handle.state.read(clamped, timeoutMs.coerceAtLeast(0L))
        if (result.status == ConnectionIo.OK) {
            touchApp(handle.appId)
            sendPendingAck(handle, force = false)
        }
        return MithaqReadResult(result.status, result.data)
    }

    private fun sendPendingAck(handle: StreamHandle, force: Boolean) {
        val offset = handle.state.readOffset
        if (offset <= 0L) return
        val previous = handle.ackedToPeer.get()
        // Never let a small read that emptied the buffer leave the peer's
        // window closed: it may be the only thing blocking the next byte.
        val empty = handle.state.available() == 0
        if (!force && offset - previous < ACK_BATCH_BYTES && !empty) return
        val connection = handle.connection ?: return
        val remote = handle.remoteStreamId
        if (remote <= 0 || !connection.isAlive()) return
        handle.ackedToPeer.set(offset)
        connection.sendAck(remote, offset)
    }

    fun availableConnection(handleId: Int, appId: String): Int {
        val handle = streams[handleId] ?: return -1
        if (handle.appId != appId) return -1
        return handle.state.available()
    }

    /** Half-closes local output after every byte accepted so far. */
    fun shutdownConnectionOutput(handleId: Int, appId: String): Int {
        val handle = streams[handleId] ?: return ConnectionIo.UNKNOWN
        if (handle.appId != appId) return ConnectionIo.UNKNOWN
        // Mark output finished first so a writer blocked on the receive window
        // wakes with broken pipe instead of deadlocking this call.
        val change = handle.state.finishOutput()
        if (change.status != ConnectionIo.OK) return change.status
        if (change.changed) {
            synchronized(handle.writeMutex) {
                synchronized(handle.sendLock) {
                    val connection = handle.connection
                    val remote = handle.remoteStreamId
                    if (connection != null && remote > 0 && connection.isAlive() &&
                        handle.state.isOutputFinished
                    ) {
                        connection.sendFin(remote)
                    }
                }
            }
        }
        touchApp(appId)
        return ConnectionIo.OK
    }

    /** Discards buffered and future inbound bytes; local output stays open. */
    fun shutdownConnectionInput(handleId: Int, appId: String): Int {
        val handle = streams[handleId] ?: return ConnectionIo.UNKNOWN
        if (handle.appId != appId) return ConnectionIo.UNKNOWN
        val result = handle.state.discardInput()
        if (result.status != ConnectionIo.OK) return result.status
        if (result.ackOffset != null) sendPendingAck(handle, force = true)
        touchApp(appId)
        return ConnectionIo.OK
    }

    /**
     * Graceful full close. Already-written bytes are delivered before FIN; if
     * no path is live the handle stays internally until a path returns or the
     * normal failover timeout ends it, while the app still sees a closed socket.
     */
    fun closeConnection(handleId: Int, appId: String) {
        val handle = streams[handleId] ?: return
        if (handle.appId != appId) return
        val outputWasFinished = handle.state.isOutputFinished
        if (handle.state.localClose() != ConnectionIo.OK) return
        var finSent = false
        var connection: PeerConnection? = null
        var remote = -1
        // Wait for a chunk that was already reserved to finish sending so FIN
        // can never overtake accepted bytes. A blocked writer wakes on close.
        synchronized(handle.writeMutex) {
            synchronized(handle.sendLock) {
                connection = handle.connection
                remote = handle.remoteStreamId
                val live = connection
                if (live != null && remote > 0 && live.isAlive()) {
                    // shutdownOutput() already sent FIN on a live path (or a
                    // rebind did); a second FIN is unnecessary.
                    finSent = if (outputWasFinished) true else live.sendFin(remote)
                }
            }
        }
        if (finSent) {
            // Close discards unread inbound bytes; acknowledge them so a peer
            // writer blocked on the receive window is released, then finish.
            sendPendingAck(handle, force = true)
            finalizeGracefulClose(handle, connection, remote)
            return
        }
        // Keep the closed handle only for replay/FIN if the physical path can
        // still be recovered. It is already invisible to the app.
        synchronized(handle.sendLock) {
            if (handle.connection?.isAlive() != true) {
                val old = handle.connection
                val oldRemote = handle.remoteStreamId
                if (old != null && oldRemote > 0) {
                    streamsByRemote.remove(RemoteStreamKey(old, oldRemote), handle)
                }
                handle.connection = null
                handle.remoteStreamId = -1
                handle.unboundSinceEpochMs = System.currentTimeMillis()
            }
        }
        if (handle.incoming) scheduleInboundExpiry(handle.contactId) else scheduleRebind(handle.contactId)
        log("stream: #${handle.globalId} close waiting for a path")
        refresh()
        notifyAppConnectionType(handle.contactId)
    }

    private fun finalizeGracefulClose(
        handle: StreamHandle,
        connection: PeerConnection?,
        remote: Int,
    ) {
        handle.state.finishClose()
        streams.remove(handle.globalId, handle)
        if (connection != null && remote > 0) {
            streamsByRemote.remove(RemoteStreamKey(connection, remote), handle)
            if (connection.isAlive()) {
                closedRemoteStreams[RemoteStreamKey(connection, remote)] =
                    GracefulCloseMarker(handle.state.receivedOffset)
            }
        }
        log("stream: #${handle.globalId} closed (closed locally)")
        releaseWakeBindingIfIdle(handle.appId)
        refresh()
        notifyAppConnectionType(handle.contactId)
    }

    /** Force-closes a connection from Mithaq's own diagnostics UI. */
    fun closeStream(streamId: Int) {
        val handle = streams[streamId] ?: return
        resetStreamHandle(handle, "closed by Mithaq")
    }

    private fun touchApp(appId: String) {
        appLastActive[appId] = System.currentTimeMillis()
    }

    private fun noteAppLink(appId: String, contactId: String) {
        appLinkContacts.computeIfAbsent(appId) { ConcurrentHashMap() }[contactId] =
            System.currentTimeMillis()
    }

    private fun countBytes(
        map: ConcurrentHashMap<String, java.util.concurrent.atomic.AtomicLong>,
        appId: String,
        bytes: Int,
    ) {
        if (bytes <= 0) return
        map.computeIfAbsent(appId) { java.util.concurrent.atomic.AtomicLong() }.addAndGet(bytes.toLong())
    }

    // ---- PeerConnectionHost ----------------------------------------------------

    override fun onIncomingStream(
        connection: PeerConnection,
        remoteStreamId: Int,
        appId: String,
        port: Int,
        token: Long,
    ): Boolean {
        if (connectionsSuspended) {
            log("stream: rejected ${connection.contactId}/$appId (connections suspended)")
            return false
        }
        // Existing connections survive closePort, including their failover
        // resumptions. Only brand-new arrivals need an open listening port.
        val resumed = synchronized(streamResumeLock) {
            streams.values.firstOrNull {
                it.incoming &&
                    it.contactId == connection.contactId &&
                    it.token == token &&
                    it.appId == appId &&
                    it.port == port
            }?.also { handle ->
                bindAndReplay(handle, connection, remoteStreamId)
            }
        }
        if (resumed != null) {
            touchApp(appId)
            log("stream: #${resumed.globalId} resumed ${connection.contactId}/$appId:$port")
            if (!resumed.state.isLocalClosed && !resumed.state.isReset) {
                connections.setReachability(connection.contactId, Reachability.REACHABLE)
                notifyAppConnectionType(connection.contactId)
            }
            refresh()
            return true
        }
        if (streams.values.count { it.connection === connection } >= MAX_STREAMS_PER_CONTACT) {
            log("stream: rejected ${connection.contactId}/$appId:$port (too many connections)")
            return false
        }
        val app = callbacks[appId]?.takeIf {
            port in it.ports && isApplicationApproved(appId)
        }
        if (app == null) {
            if (!isApplicationApproved(appId)) {
                log("stream: rejected ${connection.contactId}/$appId:$port (no listener on port)")
                return false
            }
            return startWakeStream(appId, port, connection, remoteStreamId, token)
        }
        val globalId = nextStreamId.getAndIncrement()
        val handle = StreamHandle(
            globalId = globalId,
            appId = appId,
            contactId = connection.contactId,
            port = port,
            token = token,
            incoming = true,
        )
        handle.connection = connection
        handle.remoteStreamId = remoteStreamId
        streams[globalId] = handle
        streamsByRemote[RemoteStreamKey(connection, remoteStreamId)] = handle
        appStreamsOpened.computeIfAbsent(appId) { AtomicInteger() }.incrementAndGet()
        noteAppLink(appId, connection.contactId)
        touchApp(appId)
        log("stream: incoming #$globalId ${connection.contactId}/$appId:$port")
        refresh()
        notifyAppConnectionType(connection.contactId)
        app.callback.onIncomingConnection(globalId, connection.contactId, port)
        connections.reviewStreamPaths(connection.contactId)
        return true
    }

    override fun onStreamData(
        connection: PeerConnection,
        remoteStreamId: Int,
        offset: Long,
        data: ByteArray,
    ) {
        val key = RemoteStreamKey(connection, remoteStreamId)
        val handle = streamsByRemote[key]
        if (handle == null) {
            val marker = closedRemoteStreams[key] ?: return
            // The peer was still writing when our close sent FIN. Acknowledge
            // and discard, without turning a graceful close into a reset.
            val ack = marker.receive(offset, data.size)
            if (ack == null) {
                closedRemoteStreams.remove(key, marker)
                if (connection.isAlive()) runCatching { connection.sendReset(remoteStreamId) }
            } else if (connection.isAlive()) {
                runCatching { connection.sendAck(remoteStreamId, ack) }
            }
            return
        }
        val result = handle.state.receiveData(offset, data)
        when (result.status) {
            ConnectionIo.OK -> {
                if (result.acceptedBytes > 0) {
                    countBytes(appBytesReceived, handle.appId, result.acceptedBytes)
                    countBytes(contactBytesReceived, handle.contactId, result.acceptedBytes)
                    handle.receivedBytes.addAndGet(result.acceptedBytes.toLong())
                }
                if (result.ackOffset != null) sendPendingAck(handle, force = true)
            }
            ConnectionIo.DUPLICATE -> {
                if (result.ackOffset != null) sendPendingAck(handle, force = true)
            }
            ConnectionIo.DATA_GAP -> {
                log("stream: #${handle.globalId} data gap at offset $offset")
                resetStreamHandle(handle, "stream data gap")
            }
            ConnectionIo.WINDOW_OVERFLOW -> {
                log("stream: #${handle.globalId} exceeded the receive window")
                resetStreamHandle(handle, "stream receive window exceeded")
            }
            ConnectionIo.CLOSED -> {
                // Raced with a local close: behave as if the handle was already
                // gone, acknowledging the bytes so the peer's write completes.
                val ack = offset + data.size
                if (connection.isAlive()) runCatching { connection.sendAck(remoteStreamId, ack) }
            }
        }
    }

    override fun onStreamAck(connection: PeerConnection, remoteStreamId: Int, offset: Long) {
        streamsByRemote[RemoteStreamKey(connection, remoteStreamId)]?.state?.acknowledge(offset)
    }

    override fun onStreamFin(connection: PeerConnection, remoteStreamId: Int) {
        val key = RemoteStreamKey(connection, remoteStreamId)
        closedRemoteStreams.remove(key)
        val handle = streamsByRemote[key] ?: return
        val status = handle.state.receiveFin()
        if (status == ConnectionIo.CLOSED || status == ConnectionIo.RESET) return
    }

    override fun onStreamReset(connection: PeerConnection, remoteStreamId: Int, reason: String?) {
        val key = RemoteStreamKey(connection, remoteStreamId)
        closedRemoteStreams.remove(key)
        val handle = streamsByRemote.remove(key) ?: return
        streams.remove(handle.globalId, handle)
        val pending = synchronized(wakeLock) { takePendingWakeLocked(handle.globalId) }
        val wasLocallyClosed = handle.state.isLocalClosed
        handle.state.receiveReset()
        if (!wasLocallyClosed && pending == null) {
            callbacks[handle.appId]?.callback?.onConnectionReset(handle.globalId)
        }
        log("stream: #${handle.globalId} reset by peer${reason?.let { " ($it)" }.orEmpty()}")
        releaseWakeBindingIfIdle(handle.appId)
        refresh()
        notifyAppConnectionType(handle.contactId)
    }

    override fun onAvailability(contactId: String, apps: List<String>) {
        remoteApps[contactId] = apps
        devices.setRemoteApps(contactId, apps)
        refresh()
        // A queued send may have been waiting for the peer application to
        // start. Tell local apps as soon as the peer app list changes so they
        // can retry immediately instead of on the next periodic sweep.
        val reachability = connections.currentReachability(contactId)
        approvedCallbacks().forEach { app ->
            runCatching { app.callback.onDeviceReachabilityChanged(contactId, reachability) }
        }
    }

    override fun onDropOffer(contactId: String) {
        incomingDropOffers.add(contactId)
    }

    override fun onContactRequested(contactId: String, displayName: String, dropOffer: Boolean) {
        if (dropOffer) incomingDropOffers.add(contactId)
        notifier.notifyRequest(contactId, displayName)
        log("device: request from $displayName")
        refresh()
    }

    override fun onContactDecision(contactId: String, approved: Boolean) {
        incomingDropOffers.remove(contactId)
        notifier.cancel(contactId)
        if (approved) {
            localContactIdOf(contactId)?.let { contacts.setBlocked(it, false) }
            // A newly approved device is a new pair target. Publish now so a
            // cold connection later does not have to wait for an app restart.
            publishEndpointRecords()
        }
        log("device: ${if (approved) "allowed" else "denied"} $contactId")
        refresh()
    }

    override fun onContactRemoved(contactId: String) {
        log("device: peer $contactId removed this device")
        val device = devices.markRemovedByPeer(contactId) ?: return
        notifier.cancel(contactId)
        forgetPeerLinks(contactId)
        connections.disconnect(contactId, "removed by peer")
        log("device: ${device.displayName} removed this device")
        refresh()
    }

    override fun onContactNotAContact(contactId: String, reason: String) {
        val current = devices.get(contactId) ?: return
        if (current.keyMismatch) return
        log("device: ${current.displayName} rejected connection: $reason")
        val device = devices.markKeyMismatch(contactId) ?: return
        notifier.cancel(contactId)
        forgetPeerLinks(contactId)
        connections.cancelContactRetries(contactId)
        connections.disconnect(contactId, "not added: $reason")
        log("device: ${device.displayName} is no longer added ($reason)")
        refresh()
    }

    /**
     * Stops everything a removed device was using: its advertised apps, the
     * app links shown to the user, and every open stream.
     */
    private fun forgetPeerLinks(contactId: String) {
        remoteApps.remove(contactId)
        appLinkContacts.values.forEach { it.remove(contactId) }
        streams.values
            .filter { it.contactId == contactId }
            .toList()
            .forEach { resetStreamHandle(it, "device removed") }
    }

    override fun onActiveConnectionChanged(
        contactId: String,
        previous: PeerConnection,
        current: PeerConnection,
    ) {
        if (connectionsSuspended) return
        // The previous link is still alive as a backup. Keep every connection
        // on it while the new path is prepared, then replay from the last
        // acknowledged offset under the send lock. Nothing is detached and no
        // accepted byte is lost while the switch is in flight.
        if (previous.isAlive() && current.isAlive()) {
            notifyAppConnectionType(contactId)
            refresh()
            scope.launch { moveOutgoingStreams(contactId, previous, current) }
            return
        }
        streamsByRemote.keys
            .filter { it.connection === previous }
            .forEach { streamsByRemote.remove(it) }
        val contactStreams = streams.values.filter {
            it.contactId == contactId && it.connection === previous
        }
        val incoming = contactStreams.filter { it.incoming }
        val outgoing = contactStreams.filter { !it.incoming }
        (incoming + outgoing).forEach {
            unlinkConnection(it, previous)
        }
        if (incoming.isNotEmpty()) scheduleInboundExpiry(contactId)
        if (outgoing.isNotEmpty()) scheduleRebind(contactId)
        refresh()
        notifyAppConnectionType(contactId)
    }

    private fun unlinkConnection(handle: StreamHandle, connection: PeerConnection) {
        synchronized(handle.sendLock) {
            if (handle.connection !== connection) return
            val oldRemote = handle.remoteStreamId
            if (oldRemote > 0) {
                streamsByRemote.remove(RemoteStreamKey(connection, oldRemote), handle)
            }
            handle.connection = null
            handle.remoteStreamId = -1
            handle.unboundSinceEpochMs = System.currentTimeMillis()
            handle.ackedToPeer.set(0L)
        }
    }

    /**
     * Installs a new physical path for [handle], replays every byte the peer
     * has not consumed, and resends a pending FIN. Frames stay ordered by the
     * per-handle send lock, so DATA can never overtake replay or FIN.
     */
    private fun bindAndReplay(
        handle: StreamHandle,
        connection: PeerConnection,
        remoteId: Int,
        expectedOld: PeerConnection? = null,
    ): Boolean {
        var finSent = false
        var abandoned = false
        synchronized(handle.sendLock) {
            if (handle.state.isReset) {
                abandoned = true
            } else if (expectedOld != null && handle.connection !== expectedOld) {
                streamsByRemote.remove(RemoteStreamKey(connection, remoteId), handle)
                abandoned = true
            } else {
                val oldConnection = handle.connection
                val oldRemote = handle.remoteStreamId
                if (oldConnection != null && oldRemote > 0 &&
                    (oldConnection !== connection || oldRemote != remoteId)
                ) {
                    streamsByRemote.remove(RemoteStreamKey(oldConnection, oldRemote), handle)
                }
                handle.connection = connection
                handle.remoteStreamId = remoteId
                handle.unboundSinceEpochMs = 0L
                streamsByRemote[RemoteStreamKey(connection, remoteId)] = handle
                if (connection.isAlive()) {
                    for (chunk in handle.state.replayChunks()) {
                        if (!connection.isAlive() || handle.state.isReset) break
                        sendChunks(connection, remoteId, chunk.data, chunk.offset)
                    }
                    if (connection.isAlive() && !handle.state.isReset && handle.state.isOutputFinished) {
                        finSent = connection.sendFin(remoteId)
                    }
                }
            }
        }
        if (abandoned) {
            if (connection.isAlive()) runCatching { connection.sendReset(remoteId) }
            return false
        }
        sendPendingAck(handle, force = true)
        if (finSent && handle.state.isLocalClosed) {
            finalizeGracefulClose(handle, connection, remoteId)
        }
        return true
    }

    /**
     * Moves this device's outgoing connections to [current] one at a time.
     * Until each open is accepted the connection keeps using [previous], so a
     * live call keeps its audio; once accepted replay covers the gap and late
     * frames from the old path are de-duplicated by offset.
     */
    private suspend fun moveOutgoingStreams(
        contactId: String,
        previous: PeerConnection,
        current: PeerConnection,
    ) {
        val outgoing = streams.values.filter {
            it.contactId == contactId && !it.incoming && it.connection === previous &&
                !it.state.isReset
        }
        for (handle in outgoing) {
            if (connectionsSuspended || !current.isAlive()) return
            var allocated = -1
            val remote = runCatching {
                current.openRemoteStream(handle.appId, handle.port, handle.token) { id ->
                    allocated = id
                    // Map before the peer can replay so early frames are
                    // accepted and de-duplicated by their stream offsets.
                    streamsByRemote[RemoteStreamKey(current, id)] = handle
                }
            }.getOrNull()
            if (remote == null) {
                if (allocated > 0) {
                    streamsByRemote.remove(RemoteStreamKey(current, allocated), handle)
                    if (current.isAlive()) runCatching { current.sendReset(allocated) }
                }
                continue
            }
            if (!bindAndReplay(handle, current, remote, expectedOld = previous)) continue
            log("stream: #${handle.globalId} moved to ${current.transport.label}")
        }
        if (streams.values.none { it.contactId == contactId && it.connection == null }) {
            connections.setReachability(contactId, Reachability.REACHABLE)
            notifyAppConnectionType(contactId)
        }
    }

    override fun onConnectionClosed(connection: PeerConnection, reason: String) {
        val contactId = connection.contactId
        // Drop mappings that belong to the physical session that just died.
        streamsByRemote.keys
            .filter { it.connection === connection }
            .forEach { streamsByRemote.remove(it) }
        closedRemoteStreams.keys
            .filter { it.connection === connection }
            .forEach { closedRemoteStreams.remove(it) }

        val contactStreams = streams.values.filter {
            it.contactId == contactId && it.connection === connection
        }
        contactStreams.forEach { unlinkConnection(it, connection) }
        val incoming = contactStreams.filter { it.incoming }
        val outgoing = contactStreams.filter { !it.incoming }

        if (connectionsSuspended) {
            // The shutdown switch closed the session on purpose; never queue
            // a reconnect or expiry job while connections are suspended.
            contactStreams.forEach {
                resetStreamHandle(it, "connections suspended", notifyApp = !it.state.isLocalClosed)
            }
            connections.setReachability(contactId, Reachability.UNREACHABLE)
            refresh()
            notifyAppConnectionType(contactId)
            return
        }
        if (incoming.isNotEmpty()) scheduleInboundExpiry(contactId)
        if (outgoing.isNotEmpty()) scheduleRebind(contactId)
        if (incoming.isNotEmpty() || outgoing.isNotEmpty()) {
            // The virtual connections still exist, but there is no physical
            // path right now. Report that honestly instead of claiming reachable.
            connections.setReachability(contactId, Reachability.CONNECTING)
        } else {
            val replacement = connections.find(contactId)
            connections.setReachability(
                contactId,
                if (replacement != null) Reachability.REACHABLE else Reachability.UNREACHABLE,
            )
        }
        refresh()
        notifyAppConnectionType(contactId)
    }

    /**
     * Inbound connections wait for the peer to reopen them on a new path. If
     * no path is found, they reset after the same grace period as outbound ones.
     */
    private fun scheduleInboundExpiry(contactId: String) {
        if (connectionsSuspended) return
        inboundExpiryJobs.computeIfAbsent(contactId) {
            scope.launch {
                try {
                    delay(REBIND_TIMEOUT_MS)
                    streams.values
                        .filter {
                            it.contactId == contactId && it.incoming &&
                                it.connection == null &&
                                it.unboundSinceEpochMs > 0L
                        }
                        .forEach {
                            resetStreamHandle(it, "device unreachable", notifyApp = !it.state.isLocalClosed)
                        }
                    if (streams.values.none { it.contactId == contactId }) {
                        if (connections.find(contactId) == null) {
                            connections.disconnect(contactId, "device unreachable")
                        }
                        val replacement = connections.find(contactId)
                        connections.setReachability(
                            contactId,
                            if (replacement != null) Reachability.REACHABLE
                            else Reachability.UNREACHABLE,
                        )
                    }
                } finally {
                    inboundExpiryJobs.remove(contactId)
                    refresh()
                }
            }
        }
    }

    /**
     * Reattaches every outbound virtual connection to a fresh physical session
     * and replays bytes that were written while the path was down. Applications
     * keep the same handle and reader throughout.
     */
    private fun scheduleRebind(contactId: String) {
        if (connectionsSuspended) return
        reconnectJobs.computeIfAbsent(contactId) {
            scope.launch {
                try {
                    val deadline = System.currentTimeMillis() + REBIND_TIMEOUT_MS
                    while (System.currentTimeMillis() < deadline) {
                        val connection = connections.find(contactId)
                            ?: runCatching {
                                connections.ensureConnection(contactId, force = true)
                            }.getOrNull()
                        if (connection != null && connection.isAlive()) {
                            val unbound = streams.values.filter {
                                it.contactId == contactId && !it.incoming &&
                                    it.connection == null && !it.state.isReset
                            }
                            if (unbound.isEmpty()) {
                                connections.setReachability(contactId, Reachability.REACHABLE)
                                notifyAppConnectionType(contactId)
                                return@launch
                            }
                            for (handle in unbound) {
                                var allocated = -1
                                val opened = runCatching {
                                    connection.openRemoteStream(
                                        handle.appId,
                                        handle.port,
                                        handle.token,
                                    ) { id ->
                                        allocated = id
                                        // Map before the peer can replay: early
                                        // frames are accepted and de-duplicated
                                        // by offset before this call returns.
                                        streamsByRemote[RemoteStreamKey(connection, id)] = handle
                                    }
                                }
                                val remote = opened.getOrNull()
                                if (remote == null) {
                                    if (allocated > 0) {
                                        streamsByRemote.remove(
                                            RemoteStreamKey(connection, allocated),
                                            handle,
                                        )
                                        if (connection.isAlive()) {
                                            runCatching { connection.sendReset(allocated) }
                                        }
                                    }
                                    continue
                                }
                                if (!bindAndReplay(handle, connection, remote)) continue
                                log("stream: #${handle.globalId} resumed on ${connection.transport.label}")
                            }
                            if (streams.values.none {
                                    it.contactId == contactId && !it.incoming && it.connection == null
                                }
                            ) {
                                connections.setReachability(contactId, Reachability.REACHABLE)
                                notifyAppConnectionType(contactId)
                                return@launch
                            }
                        }
                        delay(1_000)
                    }
                    // Every path has failed for long enough that the app must
                    // see the connection reset, exactly as a socket would.
                    streams.values
                        .filter {
                            it.contactId == contactId && !it.incoming &&
                                it.connection == null
                        }
                        .forEach {
                            resetStreamHandle(it, "device unreachable", notifyApp = !it.state.isLocalClosed)
                        }
                    if (streams.values.none { it.contactId == contactId }) {
                        connections.disconnect(contactId, "device unreachable")
                    }
                    connections.setReachability(contactId, Reachability.UNREACHABLE)
                } finally {
                    reconnectJobs.remove(contactId)
                    refresh()
                }
            }
        }
    }

    /**
     * Aborts a connection: buffered data is discarded immediately, blocked
     * operations wake, and the peer receives RST so its side fails too.
     */
    private fun resetStreamHandle(
        handle: StreamHandle,
        reason: String,
        notifyPeer: Boolean = true,
        notifyApp: Boolean = true,
    ) {
        val wasLocalClosed = handle.state.isLocalClosed
        val pending = synchronized(wakeLock) { takePendingWakeLocked(handle.globalId) }
        val wasActive = streams.remove(handle.globalId, handle)
        handle.state.receiveReset()
        streamsByRemote.keys.filter { streamsByRemote[it] === handle }.forEach {
            streamsByRemote.remove(it)
        }
        synchronized(handle.sendLock) {
            val connection = handle.connection
            val remote = handle.remoteStreamId
            handle.connection = null
            handle.remoteStreamId = -1
            if (notifyPeer && connection != null && remote > 0 && connection.isAlive()) {
                runCatching { connection.sendReset(remote) }
            }
        }
        if (!wasActive) {
            if (pending != null) releaseWakeBindingIfIdle(handle.appId)
            return
        }
        if (notifyApp && !wasLocalClosed && pending == null) {
            callbacks[handle.appId]?.callback?.onConnectionReset(handle.globalId)
        }
        log("stream: #${handle.globalId} closed ($reason)")
        releaseWakeBindingIfIdle(handle.appId)
        refresh()
        notifyAppConnectionType(handle.contactId)
    }

    override fun onReachability(contactId: String, code: Int) {
        if (connectionsSuspended) {
            notifyAppConnectionType(contactId)
            approvedCallbacks().forEach { app ->
                runCatching {
                    app.callback.onDeviceReachabilityChanged(contactId, Reachability.UNREACHABLE)
                }
            }
            return
        }
        refresh()
        // A new session may have just become active; let a parked watcher wake.
        ensurePathWatcher()
        pathWatchSignal.trySend(Unit)
        notifyAppConnectionType(contactId)
        approvedCallbacks().forEach { app ->
            runCatching { app.callback.onDeviceReachabilityChanged(contactId, code) }
        }
    }

    override fun onIdentitySuperseded() {
        if (identityLocked) return
        identityLocked = true
        prefs.edit().putBoolean(KEY_IDENTITY_LOCKED, true).apply()
        runCatching { connections.stop() }
        log("identity: locked — this identity was moved to another device")
    }

    override fun onLog(message: String) {
        log(message)
    }

    // ---- State -----------------------------------------------------------------

    private fun log(message: String) {
        val line = "${java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US).format(java.util.Date())}  $message"
        android.util.Log.d("Mithaq", message)
        com.iamfaizankhalid.mithaq.core.logging.AppLogStore.append(appContext, message)
        synchronized(logLock) {
            logLines.addFirst(line)
            while (logLines.size > 200) logLines.removeLast()
        }
        refresh()
    }

    private fun refresh() {
        _state.value = buildSnapshot()
        notifyPublicContactChanges()
    }

    private fun publicContactFingerprints(): Map<String, String> {
        val array = runCatching { JSONArray(publicContactsJson()) }.getOrNull() ?: return emptyMap()
        val result = LinkedHashMap<String, String>()
        for (i in 0 until array.length()) {
            val contact = array.optJSONObject(i) ?: continue
            val id = contact.optString("id")
            if (id.isBlank()) continue
            result[id] = contact.toString()
        }
        return result
    }

    private fun notifyPublicContactChanges() {
        val current = publicContactFingerprints()
        val previous = publicContactFingerprints
        publicContactFingerprints = current
        if (previous == null) return
        val changed = (previous.keys + current.keys).filter { previous[it] != current[it] }
        if (changed.isEmpty()) return
        val apps = approvedCallbacks()
        changed.forEach { contactId ->
            apps.forEach { app ->
                runCatching { app.callback.onContactChanged(contactId) }
            }
        }
    }

    private fun buildSnapshot(): EngineSnapshot {
        val apps = callbacks.keys.sorted()
        val discoveredIds = discovery.known().mapTo(HashSet()) { it.contactId }
        val allDevices = devices.all()
        val nearbyBluetoothIds = ble.peers()
            .mapNotNull { peer ->
                allDevices.firstOrNull {
                    BleTransport.tagFor(it.publicKey) == peer.tag
                }?.contactId
            }
            .toSet()
        // Contact row creation is silent and idempotent, so it is safe to run while
        // building a snapshot. Migrated device fields are cleared once at
        // startup by migrateContacts(), never inside refresh().
        allDevices.forEach { ensureContact(it) }
        val contactsById = contacts.all().associateBy { it.localContactId }
        val deviceViews = allDevices.map { device ->
            val activeEndpoint = connections.activeEndpoint(device.contactId)
            val activePath = connections.activePath(device.contactId)
            val activeTransport = connections.activeTransport(device.contactId)
            if (activePath != null) {
                devices.rememberLastPath(
                    device.contactId,
                    activePath.kind,
                    activePath.address,
                    activeTransport?.label.orEmpty(),
                )
            }
            val localContactId = device.localContactId.ifBlank { device.contactId }
            val contactRecord = contactsById[localContactId]
            DeviceView(
                contactId = device.contactId,
                displayName = device.alias.ifBlank { device.displayName },
                peerDisplayName = device.displayName,
                reachability = connections.currentReachability(device.contactId),
                remoteApps = remoteApps[device.contactId] ?: device.remoteApps,
                endpoint = (activeEndpoint ?: device.lastEndpoint)?.label(),
                transport = connections.activeTransport(device.contactId)?.label,
                pathKind = activePath?.kind,
                pathAddress = activePath?.address,
                blocked = device.blocked,
                addedAtEpochMs = device.addedAtEpochMs,
                lastConnectedAtEpochMs = device.lastConnectedAtEpochMs,
                nearby = !device.unpaired && (
                    device.contactId in discoveredIds ||
                        device.contactId in nearbyBluetoothIds
                    ),
                approved = device.approved,
                pendingIncoming = device.pendingIncoming,
                pendingOutgoing = device.pendingOutgoing,
                requestQueued = device.requestQueued,
                rejected = device.rejected,
                removedByPeer = device.removedByPeer,
                keyMismatch = device.keyMismatch,
                unpaired = device.unpaired,
                rotationNotice = device.rotationNotice,
                rotationAlerted = device.rotationAlerted,
                rotationPill = device.rotationPill,
                awaitingMyRotation = device.awaitingMyRotation,
                requestedAtEpochMs = device.requestedAtEpochMs,
                paths = pathsFor(device.contactId),
                lastPath = lastPathFor(device),
                phoneContactId = contactRecord?.phoneContactId ?: 0L,
                phoneContactName = contactRecord?.phoneContactName.orEmpty(),
                avatarPath = contactRecord?.avatarPath.orEmpty(),
                avatarOrigin = contactRecord?.avatarOrigin.orEmpty(),
                avatarSyncedHash = contactRecord?.avatarSyncedHash.orEmpty(),
                avatarPhoneHash = contactRecord?.avatarPhoneHash.orEmpty(),
                phonePhotoSetByUs = contactRecord?.phonePhotoSetByUs ?: false,
                deviceKind = DeviceKind.from(device.deviceKind, device.displayName),
                localContactId = localContactId,
                localContactName = contactRecord?.name?.ifBlank { device.localContactName }
                    ?: device.localContactName.ifBlank { device.displayName },
                dropOffer = device.contactId in incomingDropOffers,
                bytesSent = contactBytesSent[device.contactId]?.get() ?: 0L,
                bytesReceived = contactBytesReceived[device.contactId]?.get() ?: 0L,
            )
        }
        val contactViews = deviceViews
            .groupBy { view -> view.localContactId.ifBlank { view.contactId } }
            .map { (localContactId, contactDevices) ->
                val contactRecord = contactsById[localContactId]
                val first = contactDevices.first()
                ContactView(
                    localContactId = localContactId,
                    displayName = contactRecord?.name?.ifBlank {
                        contactDevices.firstOrNull { it.localContactName.isNotBlank() }?.localContactName
                            ?: first.displayName
                    } ?: first.localContactName.ifBlank { first.displayName },
                    phoneContactId = contactRecord?.phoneContactId ?: 0L,
                    phoneContactName = contactRecord?.phoneContactName.orEmpty(),
                    avatarPath = contactRecord?.avatarPath.orEmpty(),
                    avatarOrigin = contactRecord?.avatarOrigin.orEmpty(),
                    avatarSyncedHash = contactRecord?.avatarSyncedHash.orEmpty(),
                    avatarPhoneHash = contactRecord?.avatarPhoneHash.orEmpty(),
                    phonePhotoSetByUs = contactRecord?.phonePhotoSetByUs ?: false,
                    devices = contactDevices,
                    reachability = contactDevices.maxOf { it.reachability },
                    approved = contactDevices.all { it.approved },
                    blocked = contactRecord?.blocked ?: contactDevices.all { it.blocked },
                    pendingIncoming = contactDevices.any { it.pendingIncoming },
                    pendingOutgoing = contactDevices.any { it.pendingOutgoing },
                    requestQueued = contactDevices.any { it.requestQueued },
                    rejected = contactDevices.all { it.rejected },
                    removedByPeer = contactDevices.all { it.removedByPeer },
                    keyMismatch = contactDevices.all { it.keyMismatch },
                    unpaired = contactDevices.all { it.unpaired },
                    awaitingMyRotation = contactDevices.any { it.awaitingMyRotation },
                    nearby = contactDevices.any { it.nearby },
                    addedAtEpochMs = contactDevices
                        .map { it.addedAtEpochMs }
                        .filter { it > 0L }
                        .minOrNull() ?: 0L,
                    lastConnectedAtEpochMs = contactDevices.maxOf { it.lastConnectedAtEpochMs },
                    commonApps = contactDevices
                        .flatMap { it.remoteApps }
                        .distinct()
                        .sorted(),
                    dropOffer = contactDevices.any { it.dropOffer },
                )
            }
        return EngineSnapshot(
            contactId = identity.contactId,
            displayName = displayName(),
            inviteCode = inviteCode(),
            tcpPort = transport.port,
            devices = deviceViews,
            contacts = contactViews,
            discovered = if (connectionsSuspended) emptyList() else discovery.known(),
            nearbyVisible = discoverable,
            registeredApps = apps,
            apps = appViews(),
            bluetoothPeers = if (connectionsSuspended) emptyList() else run {
                val known = devices.all().associateBy { BleTransport.tagFor(it.publicKey) }
                ble.peers()
                    .sortedByDescending { it.lastSeenEpochMs }
                    .distinctBy { it.tag }
                    .map {
                        val knownDevice = known[it.tag]
                        BluetoothPeerView(
                            mac = it.mac,
                            displayName = knownDevice?.alias?.ifBlank { knownDevice.displayName } ?: it.name,
                            psm = it.psm,
                            tag = it.tag,
                            kind = it.kind,
                            knownContactId = knownDevice?.contactId,
                            rssi = it.rssi,
                        )
                    }
            },
            bluetoothEnabled = ble.enabled(),
            bluetoothSupported = ble.supported(),
            bluetoothReady = ble.isRunning(),
            sessions = connections.allSessions().map { it.contactId },
            log = synchronized(logLock) { logLines.toList() },
            options = options,
            appConnections = appConnectionViews(),
            photoSync = photoSync,
            deviceKind = localDeviceKind,
            nat = lastNat,
            mithaqDrop = mithaqDrop,
            dropCandidate = dropCandidate,
            pendingContactOffer = pendingContactOffer,
            identityLocked = identityLocked,
            connectionsSuspended = connectionsSuspended,
        )
    }

    private fun emptySnapshot(): EngineSnapshot = EngineSnapshot(
        contactId = "",
        displayName = "",
        inviteCode = "",
        tcpPort = 0,
        devices = emptyList(),
        discovered = emptyList(),
        nearbyVisible = true,
        registeredApps = emptyList(),
        apps = emptyList(),
        bluetoothPeers = emptyList(),
        bluetoothEnabled = false,
        bluetoothSupported = false,
        bluetoothReady = false,
        sessions = emptyList(),
        log = emptyList(),
        options = options,
        appConnections = emptyList(),
        photoSync = photoSync,
        deviceKind = localDeviceKind,
        nat = lastNat,
        mithaqDrop = mithaqDrop,
        dropCandidate = dropCandidate,
        pendingContactOffer = pendingContactOffer,
        identityLocked = identityLocked,
        connectionsSuspended = connectionsSuspended,
    )

    companion object {
        /** Event-triggered DHT record refresh floor (record TTL is 12 min). */
        private const val ENDPOINT_REFRESH_MIN_INTERVAL_MS = 3 * 60_000L

        /** Bounded wait for a home relay before publishing a DHT record. */
        private const val ENDPOINT_PUBLISH_READY_MS = 45_000L

        const val STATE_REGISTERED = 0
        const val STATE_UNAVAILABLE = 1
        const val STATE_PENDING = 2
        const val STATE_SUSPENDED = 3

        const val STREAM_UNKNOWN = -1
        const val STREAM_CLOSED = -2
        const val MAX_CHUNK = 128 * 1024

        /**
         * Coalesce application-read ACKs while unread bytes remain buffered so
         * a byte-at-a-time reader cannot exceed the peer's frame-rate limit
         * with one ACK per byte. Draining the buffer, window close, shutdown
         * and failover paths still acknowledge promptly.
         */
        const val ACK_BATCH_BYTES = 32 * 1024
        private const val APP_LINK_TTL_MS = 30L * 60_000
        private const val MAX_STREAMS_PER_CONTACT = 64
        /** Time an approved app has to wake, register and open the target port. */
        private const val WAKE_TIMEOUT_MS = 15_000L
        /** Minimum gap between wake binds for the same app. */
        private const val WAKE_RATE_LIMIT_MS = 3_000L
        private const val MAX_REPLAY_BYTES = 2 * 1024 * 1024
        private const val ACK_INTERVAL_BYTES = 8 * 1024L
        private const val STREAM_DRAIN_RETENTION_MS = 60_000L
        private const val REBIND_TIMEOUT_MS = 26_000L
        private const val REALTIME_STREAM_MS = 1_500L
        private const val NEARBY_TTL_MS = 20_000L
        private const val PENDING_REQUEST_TTL_MS = 24L * 60 * 60 * 1000

        // MithaqDrop follows a hand moving closer or away. -55 dBm enters:
        // touching or almost touching reads around -45, while a phone half a
        // metre away is already in the -50s. Once shown, keep the prompt until
        // -62 dBm. The 600 ms hold rejects a one-off spike while still feeling
        // immediate, and the freshness window covers the slower advertising
        // interval of a phone that does not have Mithaq open.
        private const val DROP_MIN_RSSI = -55
        private const val DROP_KEEP_RSSI = -62
        // A phone that does not have Mithaq open advertises about once a
        // second, and the controller can miss two or three events in a row.
        // Four seconds follows a hand that is moving (the RSSI check hides it
        // sooner) while not blinking off a stationary phone.
        private const val DROP_STALE_MS = 4_000L
        private const val DROP_HOLD_MS = 600L
        private const val DROP_DISMISS_MS = 2L * 60_000

        // A STUN result is reused only briefly; a stale public address must
        // never be advertised as if it were current.
        private const val STUN_PUBLIC_TTL_MS = 10L * 60_000
        // Enumerating interfaces on every snapshot rebuild is wasteful; the
        // ticket only needs a fresh list every so often.
        private const val TCP_ENDPOINTS_TTL_MS = 10_000L
        private const val KEY_DISCOVERABLE = "discoverable"
        private const val KEY_IDENTITY_LOCKED = "identityLocked"
        private const val KEY_CONNECTIONS_SUSPENDED = "connectionsSuspended"
        private const val KEY_MITHAQ_DROP = "mithaqDrop"
        private const val KEY_PHOTO_SYNC = "photo_sync"
        private const val KEY_USE_BLUETOOTH = "useBluetooth"
        private const val KEY_AUTO_BLUETOOTH = "autoBluetooth"
        private const val KEY_BLUETOOTH_HIGH_POWER = "bluetoothHighPower"
        private const val KEY_USE_WIFI = "useWifi"
        private const val KEY_AUTO_WIFI = "autoWifi"
        private const val KEY_USE_WIFI_DIRECT = "useWifiDirect"
        private const val KEY_USE_RENDEZVOUS = "useRendezvous"
        private const val KEY_USE_IROH = "useIroh"
        private const val KEY_USE_RELAY = "useRelay"
        private const val KEY_USE_SIGNALING = "useSignaling"
        private const val KEY_USE_WIFI_AWARE = "useWifiAware"
        private const val KEY_USE_TCP_FALLBACK = "useTcpFallback"
        private const val KEY_USE_ENDPOINT_REFRESH = "useEndpointRefresh"
        private const val KEY_USE_IROH_DISCOVERY = "useIrohDiscovery"
        private const val KEY_USE_STUN = "useStun"
        private val IPV4 = Regex("^[0-9]{1,3}(\\.[0-9]{1,3}){3}$")
        private val BLUETOOTH_ADDRESS = Regex("^([0-9A-Fa-f]{2}:){5}[0-9A-Fa-f]{2}$")
        private const val PAIRING_WINDOW_MS = 6 * 60_000L
        private const val KEY_REVOKED_APPS = "revokedApps"
        private const val KEY_APPROVED_APPS = "approvedApps"
        private const val KEY_APP_APPROVED_AT_PREFIX = "appApprovedAt."
        private const val KEY_APP_ACCESS_SCHEMA = "appAccessSchema"
        private const val KEY_PHONEBOOK_RESTORE_ONLY = "phonebookRestoreOnly"

        @Volatile
        private var instance: MithaqEngine? = null

        fun get(context: Context): MithaqEngine =
            instance ?: synchronized(this) {
                instance ?: MithaqEngine(context).also {
                    instance = it
                    it.start()
                }
            }
    }
}
