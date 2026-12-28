package com.iamfaizankhalid.mithaq.core

import android.content.Context
import android.os.PowerManager
import android.content.Intent
import android.os.Build
import android.provider.Settings
import com.iamfaizankhalid.mithaq.core.util.B64 as Base64
import com.iamfaizankhalid.mithaq.core.contacts.AddContactResult
import com.iamfaizankhalid.mithaq.core.contacts.AddDeviceResult
import com.iamfaizankhalid.mithaq.core.contacts.Contact
import com.iamfaizankhalid.mithaq.core.contacts.ContactAddOutcome
import com.iamfaizankhalid.mithaq.core.contacts.ContactStore
import com.iamfaizankhalid.mithaq.core.contacts.Endpoint
import com.iamfaizankhalid.mithaq.core.contacts.InviteCode
import com.iamfaizankhalid.mithaq.core.contacts.Person
import com.iamfaizankhalid.mithaq.core.contacts.PersonStore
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
import com.iamfaizankhalid.mithaq.core.net.StunServer
import com.iamfaizankhalid.mithaq.core.net.StunStore
import com.iamfaizankhalid.mithaq.core.net.TcpFallback
import com.iamfaizankhalid.mithaq.core.session.ClosedStreamRetention
import com.iamfaizankhalid.mithaq.core.session.ConnectionManager
import com.iamfaizankhalid.mithaq.core.session.PeerConnection
import com.iamfaizankhalid.mithaq.core.session.PeerConnectionHost
import com.iamfaizankhalid.mithaq.core.session.PeerTransport
import com.iamfaizankhalid.mithaq.core.session.Reachability
import com.iamfaizankhalid.mithaq.core.session.StreamBuffer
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
import kotlinx.coroutines.CoroutineScope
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
 * there is exactly one identity, one contact book, one transport listener and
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
    val contacts = ContactStore(appContext) {
        refresh()
        rotationSyncWake.trySend(Unit)
        pruneRetiredLocalKeys()
    }
    private val persons = PersonStore(appContext) { refresh() }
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
     * publish endpoints, dial or accept app streams. Identity, contacts and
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
    private var pendingGrouping: String? = null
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
        it.setLocalNameProvider { displayName() }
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
        contacts = contacts,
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
        contacts = contacts,
        discoverable = ::isVisible,
        onDiscovered = { refresh() },
        externalPort = { nat.externalPort() },
        externalHost = { nat.externalHost() ?: stunPublicAddress() },
        log = ::log,
    )
    private val connections = ConnectionManager(
        identity = identity,
        contacts = contacts,
        transport = transport,
        discovery = discovery,
        ble = ble,
        wifiDirect = wifiDirect,
        wifiAware = wifiAware,
        iroh = iroh,
        localIrohTicket = { localIrohTicket() },
        resolveEndpointRecord = { contact -> endpointDirectory.lookup(contact) },
        pairingOpen = ::pairingOpen,
        dropEnabled = { mithaqDrop },
        localCard = { inviteCode() },
        discoverable = ::isVisible,
        scope = scope,
        localApps = ::registeredAppIds,
        localDisplayName = ::displayName,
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
    /** Last path value each contact reported to apps, to emit only changes. */
    private val appConnectionTypes = ConcurrentHashMap<String, Int>()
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
    // Peer-closed streams stay readable briefly so an ACK that arrived just
    // before CLOSE is still handed to the app.
    private val drainingStreams = ClosedStreamRetention<StreamHandle>(STREAM_DRAIN_RETENTION_MS)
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
     * device. Move that state to the local person that owns the device, then
     * make sure a blocked person blocks every one of their devices.
     */
    private fun migratePersons() {
        val devices = contacts.all()
        devices.forEach { contact ->
            ensurePerson(contact)
            // The person store is authoritative from now on. Leaving legacy
            // copies on devices would let an unlink or a move reappear later.
            contacts.clearPersonalMetadata(contact.contactId)
        }
        persons.all().forEach { person ->
            if (!person.blocked) return@forEach
            devices.filter {
                it.personId.ifBlank { it.contactId } == person.personId && !it.blocked
            }.forEach { contacts.setBlocked(it.contactId, true) }
        }
    }

    private fun ensurePerson(contact: Contact): Person = persons.ensure(
        personId = contact.personId.ifBlank { contact.contactId },
        name = contact.personName.ifBlank {
            contact.phoneContactName.ifBlank {
                contact.alias.ifBlank { contact.displayName }
            }
        },
        phoneContactId = contact.phoneContactId,
        phoneContactName = contact.phoneContactName,
        avatarPath = contact.avatarPath,
        avatarOrigin = contact.avatarOrigin,
        avatarSyncedHash = contact.avatarSyncedHash,
        avatarPhoneHash = contact.avatarPhoneHash,
        phonePhotoSetByUs = contact.phonePhotoSetByUs,
        blocked = contact.blocked,
        createdAtEpochMs = contact.addedAtEpochMs,
    )

    private fun devicesOf(personId: String): List<Contact> =
        contacts.all().filter { it.personId.ifBlank { it.contactId } == personId }

    private val _state = MutableStateFlow(emptySnapshot())
    val state: StateFlow<EngineSnapshot> = _state.asStateFlow()

    init {
        migratePersons()
    }

    @Volatile
    private var started = false
    private var defaultNetworkCallback: android.net.ConnectivityManager.NetworkCallback? = null
    private var physicalNetworkCallback: android.net.ConnectivityManager.NetworkCallback? = null
    private var bluetoothReceiver: android.content.BroadcastReceiver? = null
    private var networkRecoveryJob: Job? = null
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
        val protocolVersion: Int,
        val discoverable: Boolean,
        val callback: MithaqAppCallback,
    )

    private data class RemoteStreamKey(val connection: PeerConnection, val streamId: Int)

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
        val streamName: String,
        val token: Long,
        val incoming: Boolean,
    ) {
        val openedAtEpochMs: Long = System.currentTimeMillis()
        val buffer = StreamBuffer()
        @Volatile var connection: PeerConnection? = null
        @Volatile var remoteStreamId: Int = -1
        @Volatile var unboundSinceEpochMs: Long = 0L

        /** Bytes already delivered to the receiving app, across path changes. */
        var receivedBytes: Long = 0L
        var lastAckBytes: Long = 0L

        class Chunk(val offset: Long, val data: ByteArray)

        private val writes = ArrayDeque<Chunk>()
        private var writeBytes = 0
        private var writtenBytes = 0L

        /** Returns the absolute stream offset at which this chunk starts. */
        fun recordWrite(chunk: ByteArray): Long = synchronized(writes) {
            val start = writtenBytes
            while (writeBytes + chunk.size > MAX_REPLAY_BYTES && writes.isNotEmpty()) {
                writeBytes -= writes.removeFirst().data.size
            }
            writes.addLast(Chunk(start, chunk))
            writeBytes += chunk.size
            writtenBytes += chunk.size
            start
        }

        fun replayWrites(): List<Chunk> = synchronized(writes) { writes.toList() }

        fun sentBytes(): Long = synchronized(writes) { writtenBytes }

        /** Drops replay data the peer has confirmed it buffered. */
        fun acknowledge(offset: Long) = synchronized(writes) {
            while (writes.isNotEmpty() &&
                writes.first().offset + writes.first().data.size <= offset
            ) {
                writeBytes -= writes.removeFirst().data.size
            }
        }

        fun clearWrites() = synchronized(writes) {
            writes.clear()
            writeBytes = 0
            writtenBytes = 0
            receivedBytes = 0
            lastAckBytes = 0
        }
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
        contacts.expirePendingIncoming(PENDING_REQUEST_TTL_MS)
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
        pendingGrouping = null
        connections.stop(reason)
    }

    fun stop() {
        stopConnectionRuntime()
        started = false
    }

    /**
     * Universal shutdown switch. Turning it on immediately closes app streams
     * and peer sessions, then stops every connection operation until the user
     * turns it back off. Identity, contacts and saved settings are preserved.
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
        streams.values.toList().forEach { closeStreamHandle(it, reason) }
        drainingStreams.clear()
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
     * Deletes old local identity key pairs that no unsynced contact needs
     * anymore. Runs after every contact change so the key is removed as soon
     * as the last contact that knew it has synced or was removed.
     */
    private fun pruneRetiredLocalKeys() {
        if (restoringBackup) return
        synchronized(identityPruneLock) { pruneRetiredLocalKeysLocked(identity) }
    }

    private fun pruneRetiredLocalKeysLocked(target: Identity) {
        val lastRetired = target.previousKeys.lastOrNull()?.contactId
        val needed = contacts.neededLocalKeyIds(legacyAwaitingKeyId = lastRetired)
        val removed = target.retainPreviousKeys(needed)
        if (removed <= 0) return
        Identity.persist(appContext, target)
        log("identity: deleted $removed old key pair(s) no longer needed")
    }

    /**
     * Keeps telling every contact about the identity restored on this device.
     * The first attempt is immediate; failed contacts wait on the persisted
     * [RotationSync] schedule and stay marked until a handshake confirms they
     * learned the new key.
     */
    private fun startRotationSync() {
        rotationSyncJob?.cancel()
        rotationSyncJob = scope.launch(Dispatchers.IO) {
            while (started && !identityLocked && !connectionsSuspended) {
                val now = System.currentTimeMillis()
                val pending = contacts.all().filter(RotationSync::isPending)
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
                val jobs = due.mapNotNull { contact ->
                    val id = contact.contactId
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
        val contact = contacts.get(contactId) ?: return
        if (!RotationSync.isDue(contact, System.currentTimeMillis())) return
        val connected = runCatching {
            connections.ensureConnection(contactId, force = true)
        }.isSuccess
        if (connected && contacts.get(contactId)?.awaitingMyRotation != true) {
            log("identity sync: ${contact.displayName} learned the new identity")
            return
        }
        val updated = contacts.markMyRotationAttemptFailed(contactId) ?: return
        val waitSeconds = RotationSync.retryDelayMs(updated.myRotationAttempts) / 1_000
        log(
            "identity sync: ${contact.displayName} " +
                (if (connected) "not confirmed" else "unavailable") +
                "; retry #${updated.myRotationAttempts} in ${waitSeconds}s",
        )
    }

    /**
     * Android's own network monitor is authoritative for which interface is
     * the default route. iroh's native monitor cannot see Android handovers,
     * so wait for the burst of callbacks to settle, rebuild the endpoint on
     * the new route, and only then let the connection layer redial.
     */
    private fun scheduleNetworkRecovery(reason: String) {
        if (connectionsSuspended || identityLocked) return
        scheduleNatAuto("network")
        networkRecoveryJob?.cancel()
        networkRecoveryJob = scope.launch {
            delay(700)
            // A VPN default network keeps reporting internet while its
            // underlying Wi-Fi is gone. Wait for a real physical network
            // before rebinding, or a Wi-Fi handoff tears down and recreates
            // the endpoint once on loss and again on association.
            val online = hasDefaultInternet() && hasPhysicalInternet()
            if (connectionsSuspended || identityLocked || !started) return@launch
            log("reachability: network changed ($reason), online=$online")
            var rebound = false
            if (started && options.iroh && online) {
                connections.prepareForIrohRebind()
                try {
                    rebound = iroh.rebind(reason)
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    throw cancelled
                } catch (error: Throwable) {
                    log("iroh: rebind failed: ${error.message}")
                }
            }
            if (rebound) {
                connections.onIrohRebound()
            } else {
                connections.onNetworkAvailable()
            }
            if (online) {
                // A new interface can produce several addresses over the first
                // few seconds. Keep advertising the fresh ticket so the peer
                // stops dialling addresses that belonged to the old network.
                connections.broadcastEndpointInfo()
                delay(2_000)
                if (connectionsSuspended || identityLocked || !started) return@launch
                connections.broadcastEndpointInfo()
                delay(4_000)
                if (connectionsSuspended || identityLocked || !started) return@launch
                connections.broadcastEndpointInfo()
                publishEndpointRecords()
            }
        }
    }

    override fun onNetworkAvailable() {
        if (connectionsSuspended || identityLocked) return
        rotationSyncWake.trySend(Unit)
        val waiting = streams.values
            .filter { it.connection == null }
            .mapTo(HashSet()) { it.contactId }
        log("reachability: network available, waiting=$waiting")
        waiting.forEach { contactId ->
            // A network really did appear, so bypass the cooldown — but still
            // go through the single-flight gate so this cannot stack another
            // dial on top of one that is already running.
            connections.requestReachability(contactId, force = true)
        }
    }

    // ---- Identity and contacts -------------------------------------------------

    fun displayName(): String = profile.displayName.ifBlank { deviceName() }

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

    fun setContactAlias(contactId: String, alias: String) {
        contacts.setAlias(contactId, alias)
        refresh()
    }

    /**
     * Renames a local contact. A device that is its own contact may not have a
     * person row yet, so ensure one before renaming it.
     */
    fun renamePerson(personId: String, name: String) {
        val cleaned = name.trim().take(40)
        if (cleaned.isEmpty()) return
        persons.ensure(personId, cleaned)
        persons.rename(personId, cleaned)
        refresh()
    }

    fun moveDeviceToPerson(contactId: String, personId: String) {
        val device = contacts.get(contactId) ?: return
        val previousPerson = device.personId.ifBlank { device.contactId }
        val target = persons.get(personId) ?: return
        contacts.assignPerson(contactId, personId, target.name)
        contacts.clearPersonalMetadata(contactId)
        if (target.blocked != device.blocked) contacts.setBlocked(contactId, target.blocked)
        if (previousPerson != personId && devicesOf(previousPerson).isEmpty()) {
            persons.remove(previousPerson)
        }
        refresh()
    }

    /**
     * Folds one contact into another. Every device of [sourceId] is moved to
     * [targetId], then the source contact is removed. The target keeps its
     * own name and photo, but adopts the source photo or phone link when it
     * has none, and blocking is merged conservatively.
     */
    fun mergePersons(sourceId: String, targetId: String) {
        if (sourceId == targetId) return
        val source = persons.get(sourceId) ?: return
        val target = persons.get(targetId) ?: return
        val blocked = target.blocked || source.blocked
        // Move the devices first: removing the source person while it still
        // owns devices would make the next snapshot recreate it.
        devicesOf(sourceId).forEach { device ->
            contacts.assignPerson(device.contactId, targetId, target.name)
            contacts.clearPersonalMetadata(device.contactId)
            if (device.blocked != blocked) contacts.setBlocked(device.contactId, blocked)
        }
        persons.merge(sourceId, targetId)
        log("contact: merged $sourceId into $targetId")
        refresh()
    }

    fun personIdOf(contactId: String): String? =
        contacts.get(contactId)?.let { it.personId.ifBlank { it.contactId } }

    /**
     * Offers the optional grouping step for a device that still sits in its
     * own default contact. The device exists and its request is already sent,
     * so this only changes how it is filed; dismissing keeps it separate.
     */
    fun offerGrouping(contactId: String) {
        if (!uiVisible) return
        val contact = contacts.get(contactId) ?: return
        if (contact.blocked) return
        if (personIdOf(contactId) != contactId) return
        val hasOtherPeople = contacts.all()
            .groupBy { it.personId.ifBlank { it.contactId } }
            .any { (personId, devices) ->
                personId != contactId &&
                    !(persons.get(personId)?.blocked ?: devices.all { it.blocked })
            }
        if (!hasOtherPeople) return
        pendingGrouping = contactId
        refresh()
    }

    /** Leaves the just-added device as its own contact, as it was before. */
    fun dismissGrouping() {
        if (pendingGrouping == null) return
        pendingGrouping = null
        refresh()
    }

    /** Splits one device out into its own local contact. */
    fun detachDevice(contactId: String) {
        val device = contacts.get(contactId) ?: return
        val previousPerson = device.personId.ifBlank { contactId }
        persons.ensure(
            personId = contactId,
            name = device.alias.ifBlank { device.displayName },
            blocked = persons.get(previousPerson)?.blocked == true,
            createdAtEpochMs = device.addedAtEpochMs,
        )
        contacts.assignPerson(contactId, contactId, device.alias.ifBlank { device.displayName })
        contacts.clearPersonalMetadata(contactId)
        if (previousPerson != contactId && devicesOf(previousPerson).isEmpty()) {
            persons.remove(previousPerson)
        }
        refresh()
    }

    fun setPersonAvatar(personId: String, path: String) {
        persons.setAvatar(personId, path)
        refresh()
    }

    fun clearPersonAvatar(personId: String, phoneHash: String) {
        persons.clearAvatar(personId, phoneHash)
        refresh()
    }

    fun applyPersonPhotoSync(
        personId: String,
        path: String,
        origin: String,
        syncedHash: String,
        phoneHash: String,
        setByUs: Boolean,
    ) {
        persons.applyPhotoSync(personId, path, origin, syncedHash, phoneHash, setByUs)
        refresh()
    }

    fun linkPersonPhoneContact(personId: String, phoneContactId: Long, phoneContactName: String) {
        persons.setPhoneContact(personId, phoneContactId, phoneContactName)
        refresh()
    }

    fun unlinkPersonPhoneContact(personId: String) {
        persons.clearPhoneContact(personId)
        refresh()
    }

    // Device-scoped wrappers keep older call sites working while the UI moves
    // to person-level photos and phone links.
    fun setContactAvatar(contactId: String, path: String) {
        personIdOf(contactId)?.let { setPersonAvatar(it, path) }
    }

    fun clearContactAvatar(contactId: String, phoneHash: String) {
        personIdOf(contactId)?.let { clearPersonAvatar(it, phoneHash) }
    }

    fun applyContactPhotoSync(
        contactId: String,
        path: String,
        origin: String,
        syncedHash: String,
        phoneHash: String,
        setByUs: Boolean,
    ) {
        personIdOf(contactId)?.let {
            applyPersonPhotoSync(it, path, origin, syncedHash, phoneHash, setByUs)
        }
    }

    fun linkPhoneContact(contactId: String, phoneContactId: Long, phoneContactName: String) {
        personIdOf(contactId)?.let { linkPersonPhoneContact(it, phoneContactId, phoneContactName) }
    }

    fun contactPublicKeyBase64(contactId: String): String? =
        contacts.get(contactId)?.publicKey
            ?.let { Base64.encodeToString(it, Base64.NO_WRAP) }

    /**
     * Imports an identity that was saved into one of the user's phone contacts.
     * The key is validated against the ContactID before anything is stored.
     */
    fun importContact(
        contactId: String,
        displayName: String,
        publicKey: ByteArray,
    ): AddContactResult {
        if (contactId == identity.contactId) return AddContactResult.Invalid("that is this device")
        if (!canImportPhonebookContact(contactId)) {
            return AddContactResult.Invalid("not in the restored contact book")
        }
        contacts.resolve(contactId)?.takeIf { it.contactId != contactId }?.let { moved ->
            return AddContactResult.AlreadyExists(moved)
        }
        val result = contacts.add(
            contactId = contactId,
            displayName = displayName,
            publicKey = publicKey,
            endpoint = null,
            approved = true,
        )
        if (result is AddContactResult.Added) {
            log("contact: imported ${result.contact.displayName} from the phonebook")
        }
        refresh()
        return result
    }

    /**
     * After a restore, the restored contact book is authoritative. Phonebook
     * identities that were not part of it are only linked when they already
     * exist, never added as new contacts automatically.
     */
    fun canImportPhonebookContact(contactId: String): Boolean {
        if (!phonebookPrefs.getBoolean(KEY_PHONEBOOK_RESTORE_ONLY, false)) return true
        return contacts.resolve(contactId) != null
    }

    fun exportIdentity(password: String): String {
        pruneRetiredLocalKeys()
        return IdentityBackup.encode(identity, displayName(), password)
    }

    /** Full backup: identity, contacts, settings and app settings together. */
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
        val contactsJson = JSONArray().apply { contacts.all().forEach { put(it.toBackupJson()) } }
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
     * full replacement for the selected sections: previous contacts, removal
     * records, people and settings are cleared before backup data is applied.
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
            throw IllegalArgumentException("This backup has no contacts")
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
                streams.values.toList().forEach { closeStreamHandle(it, "restored from backup") }
                drainingStreams.clear()
                remoteApps.clear()
                appLinkContacts.clear()
                appConnectionTypes.clear()
                contactBytesSent.clear()
                contactBytesReceived.clear()
                contacts.clearAll()
                persons.clearAll()
                clearAvatarFiles()
            }
            if (selection.settings) clearSettingsState()

            var identityRestored = false
            var restoredIdentity: Identity? = null
            if (selection.identity) {
                // Restoring never makes the backed-up key active again: a
                // fresh key pair becomes current. Old key pairs are kept only
                // for contacts that still know them and pruned below.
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
                contacts.restoreFromBackup(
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
                // Any contact that was already on this device also still knows an
                // old key and must learn the new one on its next handshake, even
                // when the contacts section was not selected.
                contacts.markAllAwaitingMyRotation(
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
            // Delete every old local key pair that no restored contact still
            // needs. This both trims what was persisted above and removes
            // leftovers when only contacts were replaced.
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
                closeStreamsFor(appId, "access restored")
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

    fun inviteCode(): String {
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
            displayName = displayName(),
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

    fun addContact(code: String): AddContactResult {
        if (connectionsSuspended) return AddContactResult.Invalid("Connections are suspended")
        val parsed = runCatching { InviteCode.parse(code) }
            .getOrElse { return AddContactResult.Invalid(it.message ?: "invalid invite code") }
        if (parsed.contactId == identity.contactId) {
            return AddContactResult.Invalid("that is this device's own invite code")
        }
        return contacts.addFromInvite(parsed)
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
        val result = contacts.add(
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
            is AddContactResult.Added -> {
                log("contact: added ${result.contact.displayName} from nearby; request pending")
                // Storing a pending outgoing contact is not enough: keep
                // dialling the peer until the approval request gets through.
                requestConnection(contactId)
                "ADDED"
            }
            is AddContactResult.AlreadyExists -> {
                contacts.updateEndpoint(contactId, peer.endpoint)
                requestConnection(contactId)
                "EXISTS"
            }
            is AddContactResult.Invalid -> "INVALID"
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
     * approved contact under that pair's DHT target. There is no timer and no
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

    /** One publish attempt; confirmed only when every eligible contact is stored or already current. */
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
            log("endpoint refresh: ${result.failed} contact(s) unconfirmed ($reason)")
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
     * the peer's identity, so the usual contact request and approval flow runs
     * unchanged and no manual address entry is needed.
     */
    suspend fun joinWithCode(code: String): Result<ContactAddOutcome> =
        joinWithPairingCode(code, expected = null)

    /**
     * Handles a compact Share QR/code. When it carries a pairing code, claim it
     * over the internet and verify that the claimed ticket matches the public
     * key pinned in the shared code. If the code is unavailable (expired or
     * offline), fall back to adding the pinned public key so other channels
     * such as the same Wi-Fi can still connect.
     */
    suspend fun joinShareCode(code: String): Result<ContactAddOutcome> = runCatching {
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
        when (val result = contacts.addFromInvite(parsed)) {
            is AddContactResult.Added -> ContactAddOutcome(result.contact, true)
            is AddContactResult.AlreadyExists -> ContactAddOutcome(result.contact, false)
            is AddContactResult.Invalid -> throw java.io.IOException(result.reason)
        }
    }

    private suspend fun joinWithPairingCode(
        code: String,
        expected: InviteCode.Parsed?,
    ): Result<ContactAddOutcome> = runCatching {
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
        val result = contacts.add(
            ticket.contactId,
            displayName,
            ticket.publicKey,
            null,
            approved = false,
            pendingOutgoing = true,
            deviceKind = deviceKind,
            signingKey = signingKey,
        )
        val contact = when (result) {
            is AddContactResult.Added -> result.contact
            is AddContactResult.AlreadyExists -> result.contact
            is AddContactResult.Invalid -> throw java.io.IOException(result.reason)
        }
        val added = result is AddContactResult.Added
        contacts.setIroh(ticket.contactId, raw)
        log("pairing: claimed code for ${contact.displayName}")
        runCatching {
            connections.ensureConnection(
                ticket.contactId,
                allowUnapproved = true,
                force = true,
                announce = true,
            )
        }.onFailure { log("pairing: connect failed: ${it.message}") }
        ContactAddOutcome(contact, added)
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
     * sends the usual contact request. The process stays on the hotspot network
     * long enough for the TCP dial to open.
     */
    suspend fun joinHotspot(code: String): Result<ContactAddOutcome> = runCatching {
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
        val result = contacts.add(
            invite.contactId,
            invite.displayName,
            invite.publicKey,
            null,
            approved = false,
            pendingOutgoing = true,
            deviceKind = invite.deviceKind,
            signingKey = invite.signingKey,
        )
        val contact = when (result) {
            is AddContactResult.Added -> result.contact
            is AddContactResult.AlreadyExists -> result.contact
            is AddContactResult.Invalid -> throw IOException(result.reason)
        }
        val added = result is AddContactResult.Added
        if (invite.host.isNotBlank() && invite.port in 1..65535) {
            contacts.updateEndpoint(contact.contactId, Endpoint(invite.host, invite.port))
        }
        log("hotspot: joined ${invite.ssid}, asking ${contact.displayName}")
        runCatching {
            connections.ensureConnection(
                contact.contactId,
                allowUnapproved = true,
                force = true,
                announce = true,
            )
        }.onFailure { log("hotspot: connect failed: ${it.message}") }
        ContactAddOutcome(contact, added)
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
            val remote = links.mapNotNull { contacts.get(it.contactId)?.irohTicket }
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
            val approved = contacts.all().filter { it.approved }
            if (approved.isEmpty()) {
                add("Activity", "Reachability state", DiagStatus.SKIP, "No approved contacts")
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
                // A contact can hold an active link plus a warm standby; show it
                // once with its link count instead of repeating the name.
                val perContact = links.groupingBy { it.contactId }.eachCount()
                val names = perContact.entries.take(3).joinToString(" · ") { (id, count) ->
                    val name = contacts.get(id)?.displayName ?: id.take(6)
                    if (count > 1) "$name ×$count" else name
                }
                "${links.size} live · $names" + if (perContact.size > 3) " …" else ""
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
            "Contacts",
            DiagStatus.PASS,
            "${contacts.all().count { it.approved }} approved of ${contacts.all().size}",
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

    /** Every physical route to a contact, active first. */
    fun pathsFor(contactId: String): List<PathView> {
        val contact = contacts.get(contactId)
        val relayUrl = contact?.irohTicket?.let { raw ->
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
        contacts.expirePendingIncoming(PENDING_REQUEST_TTL_MS)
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
    suspend fun addBluetoothPeer(tag: String): AddDeviceResult {
        if (connectionsSuspended) return AddDeviceResult("Connections are suspended")
        val alreadyKnown = contacts.all().map { it.contactId }.toSet()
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
                    AddDeviceResult(
                        message = "$name is already a contact",
                        contactId = contactId,
                        displayName = name,
                    )
                } else {
                    AddDeviceResult(
                        message = "Added $name, connection request sent",
                        contactId = contactId,
                        displayName = name,
                        added = true,
                    )
                }
            }
            lastError = name
            kotlinx.coroutines.delay(400)
        }
        return AddDeviceResult(lastError)
    }

    /** Adds a contact by dialing a LAN address directly (no invite code). */
    suspend fun addByHost(host: String): AddDeviceResult {
        if (connectionsSuspended) return AddDeviceResult("Connections are suspended")
        val peer = discovery.probeHost(host) ?: return AddDeviceResult(
            "No Mithaq device answered at $host",
        )
        if (peer.contactId == identity.contactId) {
            return AddDeviceResult("That is this device")
        }
        return when (addNearby(peer.contactId)) {
            "ADDED" -> {
                connections.requestReachability(peer.contactId)
                AddDeviceResult(
                    message = "Added ${peer.displayName}",
                    contactId = peer.contactId,
                    displayName = peer.displayName,
                    added = true,
                )
            }
            "EXISTS" -> {
                connections.requestReachability(peer.contactId)
                AddDeviceResult(
                    message = "${peer.displayName} is already a contact",
                    contactId = peer.contactId,
                    displayName = peer.displayName,
                )
            }
            "SELF" -> AddDeviceResult("That is this device")
            else -> AddDeviceResult("Could not add the device at $host")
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
     * Dismisses the key-change notice and deletes the contact's old key from
     * this device.
     */
    fun dismissRotationNotice(contactId: String) {
        contacts.dismissRotationNotice(contactId)
        refresh()
    }

    /** Marks the Android device-change notification as posted for this notice. */
    fun markRotationAlerted(contactId: String) {
        contacts.markRotationAlerted(contactId)
    }

    /** Shows the persistent "Device changed" pill after the alert is dismissed. */
    fun showRotationPill(contactId: String) {
        contacts.showRotationPill(contactId)
    }

    /**
     * The user says the new identity was not really their contact. The moved
     * contact is removed so they would have to pair again from scratch.
     */
    fun rejectRotation(contactId: String) {
        removeContact(contactId)
        log("identity: user rejected key change for $contactId; contact removed")
    }

    fun removeContact(contactId: String) {
        val personId = personIdOf(contactId)
        // Tell the peer before the local record disappears. The other side
        // keeps the identity but marks it as no longer a contact.
        connections.sendContactRemoved(contactId)
        forgetPeerLinks(contactId)
        connections.disconnect(contactId, "contact removed")
        contacts.remove(contactId)
        if (personId != null && devicesOf(personId).isEmpty()) persons.remove(personId)
        refresh()
    }

    /** Blocks or unblocks a whole contact, covering every device they own. */
    fun setPersonBlocked(personId: String, blocked: Boolean) {
        persons.setBlocked(personId, blocked)
        devicesOf(personId).forEach { device ->
            val pending = device.pendingIncoming || device.pendingOutgoing
            if (blocked && pending) {
                contacts.deny(device.contactId)
                incomingDropOffers.remove(device.contactId)
                notifier.cancel(device.contactId)
                connections.sendContactDecision(device.contactId, approved = false)
            } else {
                contacts.setBlocked(device.contactId, blocked)
            }
        }
        if (blocked) {
            devicesOf(personId).forEach {
                connections.disconnect(it.contactId, "contact blocked")
            }
        }
        refresh()
    }

    fun setBlocked(contactId: String, blocked: Boolean) {
        personIdOf(contactId)?.let { setPersonBlocked(it, blocked) }
    }

    /** The user allows this contact, covering every device they own. */
    fun approvePerson(personId: String) {
        // Approve the devices first: a pending request is stored as blocked,
        // and the snapshot's person sync would otherwise copy that back onto
        // the person after the person was already unblocked.
        val approvedDevices = devicesOf(personId)
        val wasRequest = approvedDevices.any { it.pendingIncoming || it.blocked }
        approvedDevices.forEach { device ->
            contacts.approve(device.contactId)
            incomingDropOffers.remove(device.contactId)
            notifier.cancel(device.contactId)
            connections.sendContactDecision(device.contactId, approved = true)
        }
        persons.setBlocked(personId, false)
        log("contact: approved $personId")
        refresh()
        // Allowing a single new device is also an add: offer to file it under
        // an existing contact. Multi-device contacts are already organised.
        if (wasRequest && approvedDevices.size == 1) {
            offerGrouping(approvedDevices.first().contactId)
        }
    }

    /** The user denies or blocks this contact, covering every device. */
    fun denyPerson(personId: String) {
        persons.setBlocked(personId, true)
        devicesOf(personId).forEach { device ->
            contacts.deny(device.contactId)
            incomingDropOffers.remove(device.contactId)
            notifier.cancel(device.contactId)
            connections.sendContactDecision(device.contactId, approved = false)
        }
        log("contact: blocked $personId")
        refresh()
    }

    /**
     * The user declines a pending request without blocking. The contact stays
     * saved, the sender sees "Request rejected", and either side can ask again.
     */
    fun rejectPerson(personId: String) {
        devicesOf(personId).forEach { device ->
            contacts.reject(device.contactId)
            incomingDropOffers.remove(device.contactId)
            notifier.cancel(device.contactId)
            connections.sendContactDecision(device.contactId, approved = false)
        }
        // Rejecting a request is not a block; leaving the person blocked would
        // keep showing "Blocked" after the user only declined this attempt.
        persons.setBlocked(personId, false)
        log("contact: rejected $personId")
        refresh()
    }

    fun approveContact(contactId: String) {
        personIdOf(contactId)?.let { approvePerson(it) }
    }

    fun denyContact(contactId: String) {
        personIdOf(contactId)?.let { denyPerson(it) }
    }

    fun rejectContact(contactId: String) {
        personIdOf(contactId)?.let { rejectPerson(it) }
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
        contacts.all().forEach { contact ->
            val activeEndpoint = connections.activeEndpoint(contact.contactId)
            // The person name can change after the device was linked, so read
            // the current value from the person store instead of the snapshot
            // saved on the contact.
            val personId = contact.personId.ifBlank { contact.contactId }
            val personName = persons.get(personId)?.name
                ?.ifBlank { contact.personName }
                ?: contact.personName.ifBlank { contact.displayName }
            array.put(
                JSONObject()
                    .put("contactId", contact.contactId)
                    .put("displayName", contact.displayName)
                    // The peer's own device name, kept separate from any local
                    // person-level name the user has linked to this device.
                    .put("personId", contact.personId)
                    .put("personName", personName)
                    .put("deviceKind", contact.deviceKind)
                    .put("removedByPeer", contact.removedByPeer)
                    .put("keyMismatch", contact.keyMismatch)
                    .put("reachability", reachability(contact.contactId))
                    .put("connectionType", connectionType(contact.contactId))
                    .put("endpoint", (activeEndpoint ?: contact.lastEndpoint)?.label() ?: JSONObject.NULL)
                    .put("nearby", contact.contactId in discoveredIds)
                    .put("blocked", contact.blocked)
                    .put("approved", contact.approved)
                    .put("pendingIncoming", contact.pendingIncoming)
                    .put("pendingOutgoing", contact.pendingOutgoing)
                    .put("requestedAt", contact.requestedAtEpochMs)
                    .put(
                        "apps",
                        JSONArray(remoteApps[contact.contactId] ?: emptyList<String>()),
                    ),
            )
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
                    .put("known", contacts.get(it.contactId) != null),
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
        // Do not offer a phone that is already a contact, already has a request
        // in flight, or is blocked. A rejected or peer-removed record is not an
        // active relationship, so a deliberate close-range share can ask again.
        val knownTags = contacts.all()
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
        val known = contacts.all().firstOrNull { BleTransport.tagFor(it.publicKey) == tag }
        if (known?.approved == true) return "${known.displayName} is already a contact"
        val (contactId, name) = connections.addBluetooth(peer, drop = true)
        if (contactId.isEmpty()) {
            return "Could not share with ${peer.name}. Check that MithaqDrop is on there " +
                "and the phone is still close."
        }
        if (contactId == "!") return "That contact already exists with a different key"
        // Both phones showed their own prompt. If the other person offered
        // first, this tap is the confirmation of that offer, not a second one.
        if (contacts.get(contactId)?.pendingIncoming == true) {
            approveContact(contactId)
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
        offerGrouping(contactId)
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
     * Sends a fresh connection request for a contact that is not approved yet.
     * The request is queued and retried over every path until it reaches the
     * peer, so it works even if the peer is offline when the user taps.
     */
    fun requestConnection(contactId: String, drop: Boolean = false) {
        if (connectionsSuspended || identityLocked) return
        val contact = contacts.get(contactId) ?: return
        if (contact.blocked || contact.keyMismatch) return
        if (contact.approved) {
            connections.requestReachability(contactId, force = true, announce = true)
            return
        }
        log("contact: queued a new request for ${contact.displayName}")
        contacts.queueRequest(contactId)
        connections.requestAgain(contactId, drop)
    }

    /** Queues a fresh request for every device in a contact. */
    fun requestPerson(personId: String) {
        devicesOf(personId).forEach { requestConnection(it.contactId) }
        refresh()
    }

    fun reachability(contactId: String): Int = ConnectionSuspensionPolicy.reachability(
        suspended = connectionsSuspended,
        current = connections.currentReachability(contactId),
        unreachable = Reachability.UNREACHABLE,
    )

    // ---- Application registry --------------------------------------------------

    fun registerApplication(
        appId: String,
        protocolVersion: Int,
        discoverable: Boolean,
        callback: MithaqAppCallback,
    ) {
        require(appId.isNotBlank()) { "appId must not be blank" }
        callbacks[appId] = RegisteredApp(appId, protocolVersion, discoverable, callback)
        appLastActive[appId] = System.currentTimeMillis()
        when {
            revokedApps.contains(appId) -> {
                log("app: denied revoked $appId")
                callback.onServiceState(STATE_UNAVAILABLE)
            }
            !isApplicationApproved(appId) -> {
                log("app: $appId is waiting for approval")
                callback.onServiceState(STATE_PENDING)
            }
            connectionsSuspended -> {
                log("app: registered $appId v$protocolVersion (connections suspended)")
                callback.onServiceState(STATE_UNAVAILABLE)
            }
            else -> {
                log("app: registered $appId v$protocolVersion")
                callback.onServiceState(STATE_REGISTERED)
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
        }
        if (!connectionsSuspended) ensurePathWatcher()
        refresh()
    }

    fun unregisterApplication(appId: String) {
        callbacks.remove(appId)
        log("app: unregistered $appId")
        connections.broadcastAvailability()
        refresh()
    }

    fun registeredAppIds(): List<String> = callbacks.keys.filter { isApplicationApproved(it) }.sorted()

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
        closeStreamsFor(appId, "access revoked")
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

    private fun closeStreamsFor(appId: String, reason: String) {
        streams.values.filter { it.appId == appId }.forEach { handle ->
            handle.connection?.let { connection ->
                streamsByRemote.remove(RemoteStreamKey(connection, handle.remoteStreamId))
                connection.closeRemoteStream(handle.remoteStreamId)
            }
            streams.remove(handle.globalId)
            handle.clearWrites()
            handle.buffer.close(reason)
            callbacks[handle.appId]?.callback?.onStreamClosed(handle.globalId, reason)
        }
        drainingStreams.removeWhere { it.appId == appId }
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
                protocolVersion = app?.protocolVersion ?: 0,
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
                displayName = contacts.get(handle.contactId)?.displayName ?: handle.contactId.take(10),
                streamName = handle.streamName,
                incoming = handle.incoming,
                transport = connection?.transport?.label ?: "Waiting",
                openForMs = (now - handle.openedAtEpochMs).coerceAtLeast(0),
                bytes = handle.sentBytes() + handle.receivedBytes,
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
                val contact = contacts.get(contactId)
                rows += AppConnectionView(
                    streamId = -1,
                    appId = appId,
                    contactId = contactId,
                    displayName = contact?.alias?.ifBlank { contact.displayName } ?: contactId.take(10),
                    streamName = "link",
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

    // ---- Virtual streams -------------------------------------------------------

    /**
     * A stream that has stayed open for more than a moment is a call, a file
     * transfer or another live session; a one-shot message send opens and
     * closes too quickly to count. Only those long-lived streams are worth
     * moving off a low-capacity local link.
     */
    private fun hasOpenStreams(contactId: String): Boolean {
        val now = System.currentTimeMillis()
        return streams.values.any {
            it.contactId == contactId && now - it.openedAtEpochMs >= REALTIME_STREAM_MS
        }
    }

    suspend fun openStream(appId: String, contactId: String, streamName: String): Int {
        if (connectionsSuspended) throw IOException("Connections are suspended")
        if (!isApplicationApproved(appId)) throw IOException("app access is not approved")
        val contact = contacts.get(contactId) ?: throw IOException("unknown contact")
        if (contact.blocked) throw IOException("contact is blocked")
        if (!contact.approved) throw IOException("contact has not approved the connection")
        if (streams.values.count { it.contactId == contactId } >= MAX_STREAMS_PER_CONTACT) {
            throw IOException("too many open streams")
        }
        // Mithaq owns the retry pace for an offline contact. Apps may ask to
        // open a stream as often as they like; a dial that just failed holds
        // off the next full multi-transport attempt instead of repeating it.
        val cooling = connections.inReachabilityCooldown(contactId) &&
            connections.find(contactId)?.isAlive() != true
        if (!cooling) {
            log("stream: open request app=$appId contact=$contactId")
            publishEndpointRecords("stream", ENDPOINT_REFRESH_MIN_INTERVAL_MS)
        }
        var connection = connections.ensureConnection(contactId)
        if (connectionsSuspended) throw IOException("Connections are suspended")
        if (!connection.isAlive()) {
            // A duplicate-session resolution or a failover can retire the
            // chosen link between the handshake and the first open. Dial the
            // replacement instead of failing the app's stream open.
            connection = connections.ensureConnection(contactId)
            if (connectionsSuspended) throw IOException("Connections are suspended")
        }
        val globalId = nextStreamId.getAndIncrement()
        val token = newStreamToken()
        val remoteId = try {
            connection.openRemoteStream(appId, streamName, token)
        } catch (error: Exception) {
            if (connection.isAlive()) throw error
            val replacement = connections.ensureConnection(contactId)
            replacement.openRemoteStream(appId, streamName, token)
        }
        if (connectionsSuspended) {
            runCatching { connection.closeRemoteStream(remoteId) }
            throw IOException("Connections are suspended")
        }
        val registered = registerOutgoing(
            connection,
            remoteId,
            appId,
            contactId,
            streamName,
            globalId,
            token,
        )
        // A live stream needs capacity now; move it off Bluetooth if a routed
        // path is already warm, or start looking for one immediately.
        connections.reviewStreamPaths(contactId)
        return registered
    }

    private fun newStreamToken(): Long {
        var token = java.util.concurrent.ThreadLocalRandom.current().nextLong()
        if (token == 0L) token = 1L
        return token
    }

    fun writeStream(streamId: Int, data: ByteArray): Int {
        val handle = streams[streamId] ?: return STREAM_UNKNOWN
        // Keep the bytes so they can be replayed if the path changes before
        // the peer receives them. Each chunk carries its absolute offset, so
        // the peer can discard a prefix it already consumed and never sees a
        // duplicate or a hole.
        val start = handle.recordWrite(data)
        countBytes(appBytesSent, handle.appId, data.size)
        countBytes(contactBytesSent, handle.contactId, data.size)
        synchronized(handle) {
            val connection = handle.connection?.takeIf { it.isAlive() }
            if (connection != null && handle.remoteStreamId > 0) {
                sendChunks(connection, handle.remoteStreamId, data, start)
            }
        }
        touchApp(handle.appId)
        return data.size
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

    fun readStream(streamId: Int, maxBytes: Int, timeoutMs: Long): ByteArray? {
        val handle = streams[streamId] ?: drainingStreams.get(streamId) ?: return null
        val clamped = maxBytes.coerceIn(1, MAX_CHUNK)
        return handle.buffer.read(clamped, timeoutMs).also {
            if (it != null) touchApp(handle.appId)
        }
    }

    fun closeStream(streamId: Int) {
        val handle = streams.remove(streamId)
        if (handle == null) {
            // A peer-closed stream is kept drainable for a short window; the
            // app closing it just ends that window. Its close callback was
            // already delivered when the peer closed.
            drainingStreams.remove(streamId)
            return
        }
        handle.connection?.let { connection ->
            streamsByRemote.remove(RemoteStreamKey(connection, handle.remoteStreamId))
            connection.closeRemoteStream(handle.remoteStreamId)
        }
        handle.clearWrites()
        handle.buffer.close("closed locally")
        callbacks[handle.appId]?.callback?.onStreamClosed(streamId, "closed locally")
        log("stream: #$streamId closed (closed locally)")
        refresh()
        notifyAppConnectionType(handle.contactId)
    }

    fun closeAllStreamsFor(connection: PeerConnection, reason: String) {
        val affected = streams.values.filter { it.connection === connection }
        affected.forEach {
            streams.remove(it.globalId)
            streamsByRemote.remove(RemoteStreamKey(it.connection ?: connection, it.remoteStreamId))
            it.buffer.close(reason)
            callbacks[it.appId]?.callback?.onStreamClosed(it.globalId, reason)
        }
    }

    private fun touchApp(appId: String) {
        appLastActive[appId] = System.currentTimeMillis()
    }

    private fun noteAppLink(appId: String, contactId: String) {
        appLinkContacts.computeIfAbsent(appId) { ConcurrentHashMap() }[contactId] =
            System.currentTimeMillis()
    }

    private fun countBytes(map: ConcurrentHashMap<String, java.util.concurrent.atomic.AtomicLong>, appId: String, bytes: Int) {
        if (bytes <= 0) return
        map.computeIfAbsent(appId) { java.util.concurrent.atomic.AtomicLong() }.addAndGet(bytes.toLong())
    }

    private fun registerOutgoing(
        connection: PeerConnection,
        remoteId: Int,
        appId: String,
        contactId: String,
        streamName: String,
        globalId: Int,
        token: Long,
    ): Int {
        if (connectionsSuspended) {
            runCatching { connection.closeRemoteStream(remoteId) }
            throw IOException("Connections are suspended")
        }
        val handle = StreamHandle(
            globalId = globalId,
            appId = appId,
            contactId = contactId,
            streamName = streamName,
            token = token,
            incoming = false,
        )
        handle.connection = connection
        handle.remoteStreamId = remoteId
        streams[globalId] = handle
        streamsByRemote[RemoteStreamKey(connection, remoteId)] = handle
        appStreamsOpened.computeIfAbsent(appId) { AtomicInteger() }.incrementAndGet()
        noteAppLink(appId, contactId)
        touchApp(appId)
        refresh()
        return globalId
    }

    // ---- PeerConnectionHost ----------------------------------------------------

    override fun onIncomingStream(
        connection: PeerConnection,
        remoteStreamId: Int,
        appId: String,
        streamName: String,
        token: Long,
    ): Boolean {
        if (connectionsSuspended) {
            log("stream: rejected ${connection.contactId}/$appId (connections suspended)")
            return false
        }
        if (streams.values.count { it.connection === connection } >= MAX_STREAMS_PER_CONTACT) {
            log("stream: rejected ${connection.contactId}/$appId (too many streams)")
            return false
        }
        val app = callbacks[appId]?.takeIf { isApplicationApproved(appId) } ?: run {
            // The peer asked for an app that is not running on this phone.
            // This is not a path problem, so say so instead of implying the
            // contact or the connection was rejected.
            log("stream: rejected ${connection.contactId}/$appId (app not running)")
            return false
        }
        // The peer may be reopening a stream it had before the previous path
        // died. The token identifies the same virtual stream even if two
        // streams with the same app and name exist at once.
        val resumed = synchronized(streamResumeLock) {
            streams.values.firstOrNull {
                it.incoming &&
                    it.contactId == connection.contactId &&
                    it.token == token &&
                    it.appId == appId &&
                    it.streamName == streamName
            }?.also { handle ->
                synchronized(handle) {
                    handle.connection?.let { old ->
                        streamsByRemote.remove(RemoteStreamKey(old, handle.remoteStreamId))
                    }
                    handle.connection = connection
                    handle.remoteStreamId = remoteStreamId
                    handle.unboundSinceEpochMs = 0L
                    streamsByRemote[RemoteStreamKey(connection, remoteStreamId)] = handle
                    // The app may have written while the path was down; send
                    // those bytes before letting new writes through, otherwise
                    // the peer would see a higher offset first and call a gap.
                    handle.replayWrites().forEach { chunk ->
                        if (connection.isAlive()) {
                            sendChunks(connection, remoteStreamId, chunk.data, chunk.offset)
                        }
                    }
                }
            }
        }
        if (resumed != null) {
            touchApp(appId)
            log("stream: #${resumed.globalId} resumed ${connection.contactId}/$appId/$streamName")
            connections.setReachability(connection.contactId, Reachability.REACHABLE)
            notifyAppConnectionType(connection.contactId)
            refresh()
            return true
        }
        val globalId = nextStreamId.getAndIncrement()
        val handle = StreamHandle(
            globalId = globalId,
            appId = appId,
            contactId = connection.contactId,
            streamName = streamName,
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
        log("stream: incoming #$globalId ${connection.contactId}/$appId/$streamName")
        refresh()
        notifyAppConnectionType(connection.contactId)
        app.callback.onIncomingStream(globalId, appId, connection.contactId, streamName)
        connections.reviewStreamPaths(connection.contactId)
        return true
    }

    override fun onStreamData(
        connection: PeerConnection,
        remoteStreamId: Int,
        offset: Long,
        data: ByteArray,
    ) {
        val handle = streamsByRemote[RemoteStreamKey(connection, remoteStreamId)] ?: return
        var gap = false
        val deliver = synchronized(handle) {
            val expected = handle.receivedBytes
            if (offset > expected) {
                // The sender discarded bytes we never saw (replay buffer
                // overflow). Continuing would hand the app a corrupt stream.
                gap = true
                null
            } else {
                val skip = expected - offset
                if (skip >= data.size) {
                    null // duplicate prefix already delivered
                } else {
                    val bytes = if (skip > 0) data.copyOfRange(skip.toInt(), data.size) else data
                    handle.receivedBytes = expected + bytes.size
                    countBytes(appBytesReceived, handle.appId, bytes.size)
                    countBytes(contactBytesReceived, handle.contactId, bytes.size)
                    bytes
                }
            }
        }
        if (gap) {
            log(
                "stream: #${handle.globalId} data gap at ${handle.receivedBytes} -> " +
                    "$offset (incoming=${handle.incoming} token=${handle.token})",
            )
            closeStreamHandle(handle, "stream data gap")
            return
        }
        if (deliver == null) return
        handle.buffer.push(deliver)
        if (handle.buffer.isDropped) {
            log("stream: #${handle.globalId} overflowed; closing")
            closeStream(handle.globalId)
            return
        }
        val ack = synchronized(handle) {
            if (handle.receivedBytes - handle.lastAckBytes >= ACK_INTERVAL_BYTES) {
                handle.lastAckBytes = handle.receivedBytes
                handle.receivedBytes
            } else {
                null
            }
        }
        if (ack != null) connection.sendAck(remoteStreamId, ack)
    }

    override fun onStreamAck(connection: PeerConnection, remoteStreamId: Int, offset: Long) {
        streamsByRemote[RemoteStreamKey(connection, remoteStreamId)]?.acknowledge(offset)
    }

    override fun onStreamClosed(connection: PeerConnection, remoteStreamId: Int, reason: String?) {
        val handle = streamsByRemote.remove(RemoteStreamKey(connection, remoteStreamId)) ?: return
        // A stream that already moved to a newer path keeps running; this is
        // just the old path saying goodbye.
        if (handle.connection !== connection || handle.remoteStreamId != remoteStreamId) {
            return
        }
        streams.remove(handle.globalId, handle)
        handle.connection = null
        handle.remoteStreamId = -1
        handle.buffer.close(reason ?: "peer closed the stream")
        handle.clearWrites()
        // The CLOSE frame can be read right behind a final DATA frame. Keep
        // the handle addressable so the app can drain bytes that were already
        // buffered before it gets the close callback.
        drainingStreams.retain(handle.globalId, handle)
        callbacks[handle.appId]?.callback?.onStreamClosed(handle.globalId, reason)
        log("stream: #${handle.globalId} closed (${reason ?: "peer"})")
        scope.launch {
            delay(STREAM_DRAIN_RETENTION_MS)
            drainingStreams.remove(handle.globalId, handle)
        }
        refresh()
        notifyAppConnectionType(handle.contactId)
    }

    override fun onAvailability(contactId: String, apps: List<String>) {
        remoteApps[contactId] = apps
        contacts.setRemoteApps(contactId, apps)
        refresh()
        // A queued send may have been waiting for the peer application to
        // start. Tell local apps as soon as the peer app list changes so they
        // can retry immediately instead of on the next periodic sweep.
        val reachability = connections.currentReachability(contactId)
        approvedCallbacks().forEach { app ->
            runCatching { app.callback.onContactChanged(contactId, reachability) }
        }
    }

    override fun onDropOffer(contactId: String) {
        incomingDropOffers.add(contactId)
    }

    override fun onContactRequested(contactId: String, displayName: String, dropOffer: Boolean) {
        if (dropOffer) incomingDropOffers.add(contactId)
        notifier.notifyRequest(contactId, displayName)
        log("contact: request from $displayName")
        refresh()
    }

    override fun onContactDecision(contactId: String, approved: Boolean) {
        incomingDropOffers.remove(contactId)
        notifier.cancel(contactId)
        if (approved) {
            personIdOf(contactId)?.let { persons.setBlocked(it, false) }
            // A newly approved contact is a new pair target. Publish now so a
            // cold connection later does not have to wait for an app restart.
            publishEndpointRecords()
        }
        log("contact: ${if (approved) "allowed" else "denied"} $contactId")
        refresh()
    }

    override fun onContactRemoved(contactId: String) {
        log("contact: peer $contactId removed this device")
        val contact = contacts.markRemovedByPeer(contactId) ?: return
        notifier.cancel(contactId)
        forgetPeerLinks(contactId)
        connections.disconnect(contactId, "removed by peer")
        log("contact: ${contact.displayName} removed this device")
        refresh()
    }

    override fun onContactNotAContact(contactId: String, reason: String) {
        val current = contacts.get(contactId) ?: return
        if (current.keyMismatch) return
        log("contact: ${current.displayName} rejected connection: $reason")
        val contact = contacts.markKeyMismatch(contactId) ?: return
        notifier.cancel(contactId)
        forgetPeerLinks(contactId)
        connections.cancelContactRetries(contactId)
        connections.disconnect(contactId, "not a contact: $reason")
        log("contact: ${contact.displayName} is not a contact anymore ($reason)")
        refresh()
    }

    /**
     * Stops everything a former contact was using: its advertised apps, the
     * app links shown to the user, and every open stream.
     */
    private fun forgetPeerLinks(contactId: String) {
        remoteApps.remove(contactId)
        appLinkContacts.values.forEach { it.remove(contactId) }
        streams.values
            .filter { it.contactId == contactId }
            .toList()
            .forEach { closeStreamHandle(it, "contact removed") }
    }

    override fun onActiveConnectionChanged(
        contactId: String,
        previous: PeerConnection,
        current: PeerConnection,
    ) {
        if (connectionsSuspended) return
        // The previous link is still alive as a backup. Keep every stream on
        // it while the new path is prepared, then replay from the last
        // acknowledged offset under the handle lock. Nothing is detached and
        // no write is lost while the switch is in flight.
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
        incoming.forEach {
            it.connection = null
            it.remoteStreamId = -1
            it.unboundSinceEpochMs = System.currentTimeMillis()
        }
        outgoing.forEach {
            it.connection = null
            it.remoteStreamId = -1
        }
        if (incoming.isNotEmpty()) scheduleInboundExpiry(contactId)
        if (outgoing.isNotEmpty()) scheduleRebind(contactId)
        refresh()
        notifyAppConnectionType(contactId)
    }

    /**
     * Moves this device's outgoing streams to [current] one at a time. Until
     * each open is accepted the stream keeps writing on [previous], so a live
     * call keeps its audio; once accepted the replay buffer covers the gap and
     * late frames from the old path are de-duplicated by offset.
     */
    private suspend fun moveOutgoingStreams(
        contactId: String,
        previous: PeerConnection,
        current: PeerConnection,
    ) {
        val outgoing = streams.values.filter {
            it.contactId == contactId && !it.incoming && it.connection === previous
        }
        for (handle in outgoing) {
            if (connectionsSuspended || !current.isAlive()) return
            var allocated = -1
            val remote = runCatching {
                current.openRemoteStream(handle.appId, handle.streamName, handle.token) { id ->
                    allocated = id
                    // Map before the peer can replay so early frames are not
                    // mistaken for a gap on the new path.
                    streamsByRemote[RemoteStreamKey(current, id)] = handle
                }
            }.getOrNull()
            if (remote == null) {
                if (allocated > 0) {
                    streamsByRemote.remove(RemoteStreamKey(current, allocated))
                    current.closeRemoteStream(allocated)
                }
                continue
            }
            var switched = false
            synchronized(handle) {
                if (handle.connection === previous) {
                    handle.connection = current
                    handle.remoteStreamId = remote
                    streamsByRemote[RemoteStreamKey(current, remote)] = handle
                    switched = true
                    handle.replayWrites().forEach { chunk ->
                        if (current.isAlive()) {
                            sendChunks(current, remote, chunk.data, chunk.offset)
                        }
                    }
                }
            }
            if (!switched) {
                // Another path already took this stream over.
                streamsByRemote.remove(RemoteStreamKey(current, remote))
                current.closeRemoteStream(remote)
                continue
            }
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

        val contactStreams = streams.values.filter {
            it.contactId == contactId && it.connection === connection
        }
        val incoming = contactStreams.filter { it.incoming }
        val outgoing = contactStreams.filter { !it.incoming }
        // Keep inbound streams open too: if the peer reconnects it reopens the
        // same stream and the app's reader continues without a close event.
        incoming.forEach {
            it.connection = null
            it.remoteStreamId = -1
            it.unboundSinceEpochMs = System.currentTimeMillis()
        }
        outgoing.forEach {
            it.connection = null
            it.remoteStreamId = -1
        }

        if (connectionsSuspended) {
            // The shutdown switch closed the session on purpose; never queue
            // a reconnect or expiry job while connections are suspended.
            (incoming + outgoing).forEach { closeStreamHandle(it, "connections suspended") }
            connections.setReachability(contactId, Reachability.UNREACHABLE)
            refresh()
            notifyAppConnectionType(contactId)
            return
        }
        if (incoming.isNotEmpty()) scheduleInboundExpiry(contactId)
        if (outgoing.isNotEmpty()) scheduleRebind(contactId)
        if (incoming.isNotEmpty() || outgoing.isNotEmpty()) {
            // The virtual streams still exist, but there is no physical path
            // right now. Report that honestly instead of claiming reachable.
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
     * Inbound streams wait for the peer to reopen them on a new path. If no
     * path is found, they close after the same grace period as outbound ones.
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
                        .forEach { closeStreamHandle(it, "contact unreachable") }
                    if (streams.values.none { it.contactId == contactId }) {
                        if (connections.find(contactId) == null) {
                            connections.disconnect(contactId, "contact unreachable")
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
     * Reattaches every outbound virtual stream to a fresh physical session and
     * replays bytes that were written while the path was down. Applications
     * keep the same stream ID and reader throughout.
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
                                it.contactId == contactId && !it.incoming && it.connection == null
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
                                        handle.streamName,
                                        handle.token,
                                    ) { id ->
                                        // Map the new stream before the peer
                                        // accepts it: the peer replays its
                                        // unacknowledged bytes immediately,
                                        // and those frames arrive before this
                                        // call returns. Without the mapping
                                        // they would be dropped and the first
                                        // delivered frame would look like a
                                        // hole, closing a live call.
                                        allocated = id
                                        streamsByRemote[RemoteStreamKey(connection, id)] = handle
                                    }
                                }
                                val remote = opened.getOrNull()
                                if (remote == null) {
                                    if (allocated > 0) {
                                        streamsByRemote.remove(
                                            RemoteStreamKey(connection, allocated),
                                        )
                                    }
                                    continue
                                }
                                // Bind and replay under the handle lock so a
                                // concurrent app write cannot jump ahead of
                                // the replay and look like a gap.
                                synchronized(handle) {
                                    handle.connection = connection
                                    handle.remoteStreamId = remote
                                    streamsByRemote[RemoteStreamKey(connection, remote)] = handle
                                    handle.replayWrites().forEach { chunk ->
                                        if (connection.isAlive()) {
                                            sendChunks(
                                                connection,
                                                remote,
                                                chunk.data,
                                                chunk.offset,
                                            )
                                        }
                                    }
                                }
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
                    // see the stream close, exactly as a socket would.
                    streams.values
                        .filter { it.contactId == contactId && !it.incoming }
                        .forEach { closeStreamHandle(it, "contact unreachable") }
                    if (streams.values.none { it.contactId == contactId }) {
                        connections.disconnect(contactId, "contact unreachable")
                    }
                    connections.setReachability(contactId, Reachability.UNREACHABLE)
                } finally {
                    reconnectJobs.remove(contactId)
                    refresh()
                }
            }
        }
    }

    private fun closeStreamHandle(handle: StreamHandle, reason: String) {
        streams.remove(handle.globalId)
        handle.connection?.let { connection ->
            streamsByRemote.remove(RemoteStreamKey(connection, handle.remoteStreamId))
            // Tell the peer while the link is still there, so a stream that
            // fails locally (data gap, overflow, removal) does not leave the
            // other app believing the stream is alive.
            if (connection.isAlive()) {
                runCatching { connection.closeRemoteStream(handle.remoteStreamId) }
            }
        }
        handle.clearWrites()
        handle.buffer.close(reason)
        callbacks[handle.appId]?.callback?.onStreamClosed(handle.globalId, reason)
        log("stream: #${handle.globalId} closed ($reason)")
        notifyAppConnectionType(handle.contactId)
    }

    override fun onReachability(contactId: String, code: Int) {
        if (connectionsSuspended) {
            notifyAppConnectionType(contactId)
            approvedCallbacks().forEach { app ->
                runCatching {
                    app.callback.onContactChanged(contactId, Reachability.UNREACHABLE)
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
            runCatching { app.callback.onContactChanged(contactId, code) }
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
    }

    private fun buildSnapshot(): EngineSnapshot {
        val apps = callbacks.keys.sorted()
        val discoveredIds = discovery.known().mapTo(HashSet()) { it.contactId }
        val allDevices = contacts.all()
        val nearbyBluetoothIds = ble.peers()
            .mapNotNull { peer ->
                allDevices.firstOrNull {
                    BleTransport.tagFor(it.publicKey) == peer.tag
                }?.contactId
            }
            .toSet()
        // Person creation is silent and idempotent, so it is safe to run while
        // building a snapshot. Migrated device fields are cleared once at
        // startup by migratePersons(), never inside refresh().
        allDevices.forEach { ensurePerson(it) }
        val personViews = persons.all().associateBy { it.personId }
        val contactViews = allDevices.map { contact ->
            val activeEndpoint = connections.activeEndpoint(contact.contactId)
            val activePath = connections.activePath(contact.contactId)
            val personId = contact.personId.ifBlank { contact.contactId }
            val person = personViews[personId]
            ContactView(
                contactId = contact.contactId,
                displayName = contact.alias.ifBlank { contact.displayName },
                peerDisplayName = contact.displayName,
                reachability = connections.currentReachability(contact.contactId),
                remoteApps = remoteApps[contact.contactId] ?: contact.remoteApps,
                endpoint = (activeEndpoint ?: contact.lastEndpoint)?.label(),
                transport = connections.activeTransport(contact.contactId)?.label,
                pathKind = activePath?.kind,
                pathAddress = activePath?.address,
                blocked = contact.blocked,
                addedAtEpochMs = contact.addedAtEpochMs,
                lastConnectedAtEpochMs = contact.lastConnectedAtEpochMs,
                nearby = !contact.unpaired && (
                    contact.contactId in discoveredIds ||
                        contact.contactId in nearbyBluetoothIds
                    ),
                approved = contact.approved,
                pendingIncoming = contact.pendingIncoming,
                pendingOutgoing = contact.pendingOutgoing,
                requestQueued = contact.requestQueued,
                rejected = contact.rejected,
                removedByPeer = contact.removedByPeer,
                keyMismatch = contact.keyMismatch,
                unpaired = contact.unpaired,
                rotationNotice = contact.rotationNotice,
                rotationAlerted = contact.rotationAlerted,
                rotationPill = contact.rotationPill,
                awaitingMyRotation = contact.awaitingMyRotation,
                requestedAtEpochMs = contact.requestedAtEpochMs,
                paths = pathsFor(contact.contactId),
                phoneContactId = person?.phoneContactId ?: 0L,
                phoneContactName = person?.phoneContactName.orEmpty(),
                avatarPath = person?.avatarPath.orEmpty(),
                avatarOrigin = person?.avatarOrigin.orEmpty(),
                avatarSyncedHash = person?.avatarSyncedHash.orEmpty(),
                avatarPhoneHash = person?.avatarPhoneHash.orEmpty(),
                phonePhotoSetByUs = person?.phonePhotoSetByUs ?: false,
                deviceKind = DeviceKind.from(contact.deviceKind, contact.displayName),
                personId = personId,
                personName = person?.name?.ifBlank { contact.personName }
                    ?: contact.personName.ifBlank { contact.displayName },
                dropOffer = contact.contactId in incomingDropOffers,
                bytesSent = contactBytesSent[contact.contactId]?.get() ?: 0L,
                bytesReceived = contactBytesReceived[contact.contactId]?.get() ?: 0L,
            )
        }
        val contactGroups = contactViews
            .groupBy { view -> view.personId.ifBlank { view.contactId } }
            .map { (personId, devices) ->
                val person = personViews[personId]
                val first = devices.first()
                ContactGroupView(
                    groupId = personId,
                    displayName = person?.name?.ifBlank {
                        devices.firstOrNull { it.personName.isNotBlank() }?.personName
                            ?: first.displayName
                    } ?: first.personName.ifBlank { first.displayName },
                    phoneContactId = person?.phoneContactId ?: 0L,
                    phoneContactName = person?.phoneContactName.orEmpty(),
                    avatarPath = person?.avatarPath.orEmpty(),
                    avatarOrigin = person?.avatarOrigin.orEmpty(),
                    avatarSyncedHash = person?.avatarSyncedHash.orEmpty(),
                    avatarPhoneHash = person?.avatarPhoneHash.orEmpty(),
                    phonePhotoSetByUs = person?.phonePhotoSetByUs ?: false,
                    devices = devices,
                    reachability = devices.maxOf { it.reachability },
                    approved = devices.all { it.approved },
                    blocked = person?.blocked ?: devices.all { it.blocked },
                    pendingIncoming = devices.any { it.pendingIncoming },
                    pendingOutgoing = devices.any { it.pendingOutgoing },
                    requestQueued = devices.any { it.requestQueued },
                    rejected = devices.all { it.rejected },
                    removedByPeer = devices.all { it.removedByPeer },
                    keyMismatch = devices.all { it.keyMismatch },
                    unpaired = devices.all { it.unpaired },
                    awaitingMyRotation = devices.any { it.awaitingMyRotation },
                    nearby = devices.any { it.nearby },
                    addedAtEpochMs = devices
                        .map { it.addedAtEpochMs }
                        .filter { it > 0L }
                        .minOrNull() ?: 0L,
                    lastConnectedAtEpochMs = devices.maxOf { it.lastConnectedAtEpochMs },
                    commonApps = devices
                        .flatMap { it.remoteApps }
                        .distinct()
                        .sorted(),
                    dropOffer = devices.any { it.dropOffer },
                )
            }
        return EngineSnapshot(
            contactId = identity.contactId,
            displayName = displayName(),
            inviteCode = inviteCode(),
            tcpPort = transport.port,
            contacts = contactViews,
            contactGroups = contactGroups,
            discovered = if (connectionsSuspended) emptyList() else discovery.known(),
            nearbyVisible = discoverable,
            registeredApps = apps,
            apps = appViews(),
            bluetoothPeers = if (connectionsSuspended) emptyList() else run {
                val known = contacts.all().associateBy { BleTransport.tagFor(it.publicKey) }
                ble.peers()
                    .sortedByDescending { it.lastSeenEpochMs }
                    .distinctBy { it.tag }
                    .map {
                        val contact = known[it.tag]
                        BluetoothPeerView(
                            mac = it.mac,
                            displayName = contact?.alias?.ifBlank { contact.displayName } ?: it.name,
                            psm = it.psm,
                            tag = it.tag,
                            kind = it.kind,
                            knownContactId = contact?.contactId,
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
            pendingGrouping = pendingGrouping,
            identityLocked = identityLocked,
            connectionsSuspended = connectionsSuspended,
        )
    }

    private fun emptySnapshot(): EngineSnapshot = EngineSnapshot(
        contactId = "",
        displayName = "",
        inviteCode = "",
        tcpPort = 0,
        contacts = emptyList(),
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
        pendingGrouping = pendingGrouping,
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
        private const val APP_LINK_TTL_MS = 30L * 60_000
        private const val MAX_STREAMS_PER_CONTACT = 64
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
