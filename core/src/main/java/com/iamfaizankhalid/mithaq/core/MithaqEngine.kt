package com.iamfaizankhalid.mithaq.core

import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import android.util.Base64
import com.iamfaizankhalid.mithaq.core.contacts.AddContactResult
import com.iamfaizankhalid.mithaq.core.contacts.Contact
import com.iamfaizankhalid.mithaq.core.contacts.ContactStore
import com.iamfaizankhalid.mithaq.core.contacts.Endpoint
import com.iamfaizankhalid.mithaq.core.contacts.InviteCode
import com.iamfaizankhalid.mithaq.core.contacts.Person
import com.iamfaizankhalid.mithaq.core.contacts.PersonStore
import com.iamfaizankhalid.mithaq.core.contacts.ProfileStore
import com.iamfaizankhalid.mithaq.core.contacts.RequestNotifier
import com.iamfaizankhalid.mithaq.core.device.DeviceKind
import com.iamfaizankhalid.mithaq.core.dht.DhtAddresses
import com.iamfaizankhalid.mithaq.core.dht.DhtPeer
import com.iamfaizankhalid.mithaq.core.dht.DhtStatus
import com.iamfaizankhalid.mithaq.core.dht.DhtStore
import com.iamfaizankhalid.mithaq.core.dht.KademliaDht
import com.iamfaizankhalid.mithaq.core.discovery.DiscoveredPeer
import com.iamfaizankhalid.mithaq.core.discovery.LanDiscovery
import com.iamfaizankhalid.mithaq.core.identity.ContactId
import com.iamfaizankhalid.mithaq.core.identity.Identity
import com.iamfaizankhalid.mithaq.core.identity.IdentityBackup
import com.iamfaizankhalid.mithaq.core.net.NatConfidence
import com.iamfaizankhalid.mithaq.core.net.NatDiagnostics
import com.iamfaizankhalid.mithaq.core.net.NatDiagnosticsService
import com.iamfaizankhalid.mithaq.core.net.NatTraversal
import com.iamfaizankhalid.mithaq.core.net.NetworkPreview
import com.iamfaizankhalid.mithaq.core.net.StunServer
import com.iamfaizankhalid.mithaq.core.net.StunStore
import com.iamfaizankhalid.mithaq.core.session.ConnectionManager
import com.iamfaizankhalid.mithaq.core.session.PeerConnection
import com.iamfaizankhalid.mithaq.core.session.PeerConnectionHost
import com.iamfaizankhalid.mithaq.core.session.Reachability
import com.iamfaizankhalid.mithaq.core.session.StreamBuffer
import com.iamfaizankhalid.mithaq.core.rendezvous.PairingTicket
import com.iamfaizankhalid.mithaq.core.rendezvous.RendezvousClient
import com.iamfaizankhalid.mithaq.core.rendezvous.RelayStore
import com.iamfaizankhalid.mithaq.core.rendezvous.ServerStore
import com.iamfaizankhalid.mithaq.core.transport.BleTransport
import com.iamfaizankhalid.mithaq.core.transport.IrohTransport
import com.iamfaizankhalid.mithaq.core.transport.TcpTransport
import com.iamfaizankhalid.mithaq.core.transport.WifiP2pTransport
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.NetworkInterface
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/** Application-facing events from the Mithaq engine. */
interface MithaqAppCallback {
    fun onServiceState(state: Int)
    fun onIncomingStream(streamId: Int, appId: String, contactId: String, streamName: String)
    fun onStreamClosed(streamId: Int, reason: String?)
    fun onContactChanged(contactId: String, reachability: Int)
}

data class ContactView(
    val contactId: String,
    val displayName: String,
    val peerDisplayName: String,
    val reachability: Int,
    val remoteApps: List<String>,
    val endpoint: String?,
    val transport: String?,
    val pathKind: String?,
    val pathAddress: String?,
    val blocked: Boolean,
    val addedAtEpochMs: Long,
    val lastConnectedAtEpochMs: Long,
    val nearby: Boolean = false,
    val approved: Boolean = true,
    val pendingIncoming: Boolean = false,
    val pendingOutgoing: Boolean = false,
    /** A fresh request is being retried until it reaches the peer. */
    val requestQueued: Boolean = false,
    /** The peer declined our request; a fresh request is allowed. */
    val rejected: Boolean = false,
    /** The peer removed this device; it stays visible but is not a contact. */
    val removedByPeer: Boolean = false,
    val requestedAtEpochMs: Long = 0L,
    val paths: List<PathView> = emptyList(),
    val phoneContactId: Long = 0L,
    val phoneContactName: String = "",
    val avatarPath: String = "",
    val avatarOrigin: String = "",
    val avatarSyncedHash: String = "",
    val avatarPhoneHash: String = "",
    val phonePhotoSetByUs: Boolean = false,
    val deviceKind: DeviceKind = DeviceKind.UNKNOWN,
    val personId: String = "",
    val personName: String = "",
)

/**
 * A local contact: one person, with one or more Mithaq devices underneath.
 * Grouping is local to this device. It is derived from the phonebook link when
 * one exists, and otherwise a device is its own contact.
 */
data class ContactGroupView(
    val groupId: String,
    val displayName: String,
    val phoneContactId: Long,
    val phoneContactName: String,
    val avatarPath: String,
    val avatarOrigin: String = "",
    val avatarSyncedHash: String = "",
    val avatarPhoneHash: String = "",
    val phonePhotoSetByUs: Boolean = false,
    val devices: List<ContactView>,
    val reachability: Int,
    val approved: Boolean,
    val blocked: Boolean,
    val pendingIncoming: Boolean,
    val pendingOutgoing: Boolean,
    val requestQueued: Boolean = false,
    val rejected: Boolean = false,
    val removedByPeer: Boolean = false,
    val nearby: Boolean,
    val addedAtEpochMs: Long = 0L,
    val lastConnectedAtEpochMs: Long = 0L,
    val commonApps: List<String> = emptyList(),
)

data class BluetoothPeerView(
    val mac: String,
    val displayName: String,
    val psm: Int,
    val tag: String,
    val kind: DeviceKind = DeviceKind.UNKNOWN,
    val knownContactId: String?,
)

data class AppView(
    val appId: String,
    val protocolVersion: Int,
    val lastActiveEpochMs: Long,
    val openStreams: Int,
    val activeContacts: Int,
    val approved: Boolean,
    val revoked: Boolean,
    val approvedAtEpochMs: Long,
    val running: Boolean,
    val streamsOpened: Int = 0,
    val bytesSent: Long = 0L,
    val bytesReceived: Long = 0L,
)

enum class PhotoSyncMode { OFF, PHONE_TO_MITHAQ, MITHAQ_TO_PHONE, BI_DIRECTIONAL }

data class ConnectionOptions(
    val bluetooth: Boolean = true,
    val autoBluetooth: Boolean = false,
    val wifi: Boolean = true,
    val autoWifi: Boolean = false,
    val wifiDirect: Boolean = true,
    /** Optional short-code introduction. Off until the user asks for it. */
    val rendezvous: Boolean = false,
    val iroh: Boolean = false,
    /**
     * Public relays are off by default. With relays off Iroh only uses direct
     * paths (LAN, global IPv6 or a mapped port), so no third party is chosen
     * on the user's behalf.
     */
    val relay: Boolean = false,
    /** STUN is off by default and never probes without explicit consent. */
    val stun: Boolean = false,
    /**
     * Decentralized peer discovery. Off by default and not a transport: it
     * only supplies addresses, so NAT traversal and connectivity are
     * unchanged.
     */
    val dht: Boolean = false,
)

/** One physical route to a contact, for the contact details list. */
data class PathView(
    val transport: String,
    val address: String,
    val active: Boolean,
    val standby: Boolean,
    val mac: String? = null,
    val ip: String? = null,
    val relay: String? = null,
    val note: String? = null,
)

data class AppConnectionView(
    val streamId: Int,
    val appId: String,
    val contactId: String,
    val displayName: String,
    val streamName: String,
    val incoming: Boolean,
    val transport: String,
    val openForMs: Long,
    val bytes: Long,
    val streamOpen: Boolean = true,
    val activeLink: Boolean = true,
)

data class AppAnalytics(
    val streamsOpened: Int,
    val bytesSent: Long,
    val bytesReceived: Long,
)

data class DiagCheck(
    val group: String,
    val label: String,
    val status: Int,
    val detail: String,
)

object DiagStatus {
    const val PASS = 0
    const val WARN = 1
    const val FAIL = 2
    const val SKIP = 3

    /** The check has not reported yet; the UI shows a spinner. */
    const val RUNNING = 4
}

data class EngineSnapshot(
    val contactId: String,
    val displayName: String,
    val inviteCode: String,
    val tcpPort: Int,
    val contacts: List<ContactView>,
    val contactGroups: List<ContactGroupView> = emptyList(),
    val discovered: List<DiscoveredPeer>,
    val nearbyVisible: Boolean,
    val registeredApps: List<String>,
    val apps: List<AppView>,
    val bluetoothPeers: List<BluetoothPeerView>,
    val bluetoothEnabled: Boolean,
    val bluetoothSupported: Boolean,
    val bluetoothReady: Boolean,
    val sessions: List<String>,
    val log: List<String>,
    val options: ConnectionOptions = ConnectionOptions(),
    val appConnections: List<AppConnectionView> = emptyList(),
    val photoSync: PhotoSyncMode = PhotoSyncMode.OFF,
    val deviceKind: DeviceKind = DeviceKind.UNKNOWN,
    /** Last explicit NAT/STUN diagnostic snapshot, if a test was run. */
    val nat: NatDiagnostics? = null,
    /** Optional decentralized discovery state. */
    val dht: DhtStatus = DhtStatus(),
)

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
    val contacts = ContactStore(appContext) { refresh() }
    private val persons = PersonStore(appContext) { refresh() }
    private val notifier = RequestNotifier(appContext)
    private val prefs = appContext.getSharedPreferences("mithaq", Context.MODE_PRIVATE)

    @Volatile
    private var discoverable: Boolean = prefs.getBoolean(KEY_DISCOVERABLE, true)

    @Volatile
    private var options: ConnectionOptions = ConnectionOptions(
        bluetooth = prefs.getBoolean(KEY_USE_BLUETOOTH, true),
        autoBluetooth = prefs.getBoolean(KEY_AUTO_BLUETOOTH, false),
        wifi = prefs.getBoolean(KEY_USE_WIFI, true),
        autoWifi = prefs.getBoolean(KEY_AUTO_WIFI, false),
        wifiDirect = prefs.getBoolean(KEY_USE_WIFI_DIRECT, true),
        rendezvous = prefs.getBoolean(KEY_USE_RENDEZVOUS, false),
        iroh = prefs.getBoolean(KEY_USE_IROH, false),
        relay = prefs.getBoolean(KEY_USE_RELAY, false),
        stun = prefs.getBoolean(KEY_USE_STUN, false),
        dht = prefs.getBoolean(KEY_USE_DHT, false),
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
    }
    private val wifiDirect = WifiP2pTransport(
        appContext,
        identity.contactId,
        { displayName() },
        ::isVisible,
        ::log,
    )
    private val nat = NatTraversal(appContext, ::log)
    private val stunStore = StunStore(appContext)
    private val dhtStore = DhtStore(appContext)
    private val dht = KademliaDht(
        scope = scope,
        selfPublicKey = identity.publicKey,
        addressProvider = ::dhtAddresses,
        irohTicketProvider = { if (options.iroh) localIrohTicket() else null },
        log = ::log,
    )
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
    private val relayStore = RelayStore(appContext)
    private val servers = ServerStore(appContext)
    @Volatile
    private var pairingWindowUntil = 0L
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
        iroh = iroh,
        localIrohTicket = { localIrohTicket() },
        dhtLookup = ::lookupDhtPeer,
        pairingOpen = ::pairingOpen,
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
    )

    private val callbacks = ConcurrentHashMap<String, RegisteredApp>()
    private val appLastActive = ConcurrentHashMap<String, Long>()
    private val appStreamsOpened = ConcurrentHashMap<String, AtomicInteger>()
    private val appBytesSent = ConcurrentHashMap<String, java.util.concurrent.atomic.AtomicLong>()
    private val appBytesReceived = ConcurrentHashMap<String, java.util.concurrent.atomic.AtomicLong>()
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
    private val reconnectJobs = ConcurrentHashMap<String, kotlinx.coroutines.Job>()
    private val inboundExpiryJobs = ConcurrentHashMap<String, kotlinx.coroutines.Job>()
    private val streamResumeLock = Any()
    private val nextStreamId = AtomicInteger(1)
    private val remoteApps = ConcurrentHashMap<String, List<String>>()
    private val logLines = ArrayDeque<String>()
    private val logLock = Any()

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
    private var networkCallback: android.net.ConnectivityManager.NetworkCallback? = null
    private var bluetoothReceiver: android.content.BroadcastReceiver? = null

    private data class RegisteredApp(
        val appId: String,
        val protocolVersion: Int,
        val discoverable: Boolean,
        val callback: MithaqAppCallback,
    )

    private data class RemoteStreamKey(val connection: PeerConnection, val streamId: Int)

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
        contacts.expirePendingIncoming(PENDING_REQUEST_TTL_MS)
        iroh.syncCustomRelays(options.relay, relayStore.servers())
        connections.start()
        startTransportMonitor()
        nat.start(transport.port)
        log("engine: identity ${identity.contactId}, tcp ${transport.port}")
        if (options.iroh) {
            scope.launch {
                if (iroh.awaitReady(30_000)) {
                    connections.broadcastEndpointInfo()
                    if (options.dht) dht.publishSelf()
                }
            }
        }
        if (options.dht) dht.start(dhtStore.bootstrap())
        refresh()
        scheduleNatAuto("start")
    }

    fun stop() {
        stopTransportMonitor()
        cancelNatAuto()
        discardNatResult()
        dht.stop()
        nat.stop()
        connections.stop()
        started = false
    }

    /**
     * Watches the radios so a path that can no longer work is dropped at the
     * moment Wi-Fi or Bluetooth goes away, instead of waiting for a timeout.
     */
    private fun startTransportMonitor() {
        if (networkCallback != null) return
        val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE)
            as? android.net.ConnectivityManager ?: return
        val callback = object : android.net.ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: android.net.Network) {
                scheduleNatAuto("network")
                if (options.dht) dht.onNetworkChanged()
                scope.launch {
                    connections.onNetworkAvailable()
                    // A new interface means new direct addresses. Give it a
                    // moment, then advertise the fresh ticket so the peer can
                    // dial a direct route instead of falling back to relay.
                    delay(2_000)
                    connections.broadcastEndpointInfo()
                    delay(4_000)
                    connections.broadcastEndpointInfo()
                }
            }

            override fun onLost(network: android.net.Network) {
                if (options.dht) dht.onNetworkChanged()
                scope.launch {
                    checkWifi()
                    delay(2_000)
                    connections.broadcastEndpointInfo()
                }
            }

            override fun onCapabilitiesChanged(
                network: android.net.Network,
                capabilities: android.net.NetworkCapabilities,
            ) {
                scope.launch { checkWifi() }
            }
        }
        if (runCatching { cm.registerDefaultNetworkCallback(callback) }.isSuccess) {
            networkCallback = callback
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

    private fun stopTransportMonitor() {
        networkCallback?.let { callback ->
            val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE)
                as? android.net.ConnectivityManager
            runCatching { cm?.unregisterNetworkCallback(callback) }
        }
        networkCallback = null
        bluetoothReceiver?.let { receiver ->
            runCatching { appContext.unregisterReceiver(receiver) }
        }
        bluetoothReceiver = null
    }

    private fun checkWifi() {
        // The radio being off is the only reliable signal here: a Wi-Fi
        // network that is merely not the default may still carry a LAN or
        // Wi-Fi Direct session.
        val wifiOn = runCatching {
            (appContext.getSystemService(Context.WIFI_SERVICE) as? android.net.wifi.WifiManager)
                ?.isWifiEnabled == true
        }.getOrDefault(true)
        if (!wifiOn) connections.onWifiLost()
    }

    override fun onNetworkAvailable() {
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
                val host = runCatching { java.net.URI(relay).host }.getOrNull()
                    ?.trimEnd('.')
                result += "Relay · ${host ?: relay}"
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

    private fun isPublicHost(host: String): Boolean {
        val value = host.substringBefore('%').trim()
        if (value.isEmpty()) return false
        if (value.contains(':')) {
            val first = value.substringBefore(':').take(2).lowercase()
            // Global unicast IPv6 lives in 2000::/3.
            return first.length == 2 && first[0] in "23" && first[1] in "0123456789abcdef"
        }
        val parts = value.split('.')
        if (parts.size != 4) return false
        val octets = parts.map { it.toIntOrNull() ?: return false }
        if (octets.any { it !in 0..255 }) return false
        val a = octets[0]
        val b = octets[1]
        return when {
            a == 0 || a == 10 || a == 127 || a >= 224 -> false
            a == 169 && b == 254 -> false
            a == 172 && b in 16..31 -> false
            a == 192 && b == 168 -> false
            a == 100 && b in 64..127 -> false
            else -> true
        }
    }

    fun relayServers(): List<String> = relayStore.servers()

    fun addRelayServer(url: String): Boolean {
        val added = relayStore.add(url)
        if (added) {
            iroh.syncCustomRelays(options.relay, relayStore.servers())
            log("relays: saved $url")
            refresh()
        }
        return added
    }

    fun removeRelayServer(url: String): Boolean {
        val removed = relayStore.remove(url)
        if (removed) {
            iroh.syncCustomRelays(options.relay, relayStore.servers())
            log("relays: removed $url")
            refresh()
        }
        return removed
    }

    /** Relay selected automatically by iroh, or null while iroh is not running. */
    fun relayServer(): String? {
        val ticket = runCatching { iroh.ticket() }.getOrNull() ?: return null
        val relay = runCatching { JSONObject(ticket).optString("relay") }.getOrNull().orEmpty()
        return relay.takeIf { it.isNotBlank() }
            ?.removePrefix("https://")
            ?.removePrefix("http://")
            ?.trimEnd('/')
            ?.trimEnd('.')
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

    /** Invalidates an in-flight test and any result it may still produce. */
    private fun discardNatResult() {
        natRun.incrementAndGet()
        natDiagnostics.cancel()
        lastNat = null
        stunPublic = null
        stunPublicAtEpochMs = 0L
    }

    /** Local facts available without contacting a STUN server. */
    fun networkPreview(): NetworkPreview = NetworkPreview(
        localAddresses = previewAddresses(),
        upnp = nat.externalEndpoint()?.label(),
        stun = stunPublicAddress(),
        irohDirect = if (options.iroh) iroh.directAddresses() else emptyList(),
        irohRelay = if (options.iroh) iroh.relayUrl() else null,
    )

    /** LAN addresses first; fall back to the cellular interface when there is no LAN. */
    private fun previewAddresses(): List<String> {
        val lan = localAddresses()
        if (lan.isNotEmpty()) return lan
        return runCatching {
            java.net.NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
                .filter { it.isUp && !it.isLoopback }
                .flatMap { network ->
                    network.inetAddresses.toList().mapNotNull { address ->
                        if (address.isLoopbackAddress ||
                            address.isMulticastAddress ||
                            address.isLinkLocalAddress
                        ) {
                            null
                        } else {
                            address.hostAddress?.substringBefore('%')
                        }
                    }
                }
                .distinct()
        }.getOrDefault(emptyList())
    }

    /** Optional DHT lookup for a known contact's current endpoints. */
    suspend fun lookupDhtPeer(contactId: String): DhtPeer? {
        if (!options.dht) return null
        val contact = contacts.get(contactId) ?: return null
        return dht.lookup(contact.publicKey)
    }

    fun dhtStatus(): DhtStatus = dht.status()

    fun dhtBootstrapNodes(): List<Endpoint> = dhtStore.bootstrap()

    fun addDhtBootstrap(text: String): Boolean {
        val endpoint = DhtAddresses.parse(text) ?: return false
        if (!dhtStore.add(endpoint)) return false
        dht.setBootstrapNodes(dhtStore.bootstrap())
        refresh()
        return true
    }

    fun removeDhtBootstrap(text: String): Boolean {
        val endpoint = DhtAddresses.parse(text) ?: return false
        if (!dhtStore.remove(endpoint)) return false
        dht.setBootstrapNodes(dhtStore.bootstrap())
        refresh()
        return true
    }

    suspend fun publishDhtNow(): Int {
        val accepted = runCatching { dht.publishSelf() }.getOrDefault(0)
        refresh()
        return accepted
    }

    suspend fun refreshDhtNow(): Boolean {
        val ok = runCatching { dht.refreshNow() }.getOrDefault(false)
        refresh()
        return ok
    }

    /**
     * Public endpoints to advertise in the DHT. Private LAN addresses are
     * deliberately excluded: they are useless across the internet and would
     * leak local topology. Iroh's own ticket carries whatever it needs.
     */
    private fun dhtAddresses(): List<Endpoint> {
        val port = transport.port
        if (port <= 0) return emptyList()
        val addresses = LinkedHashMap<String, Endpoint>()
        // A router mapping gives the external TCP port; STUN can supply the
        // public address when the router reported the mapping without one.
        val mappedPort = nat.externalPort().takeIf { it in 1..65535 }
        val mappedHost = nat.externalHost() ?: stunPublicAddress()
        if (mappedPort != null && mappedHost != null) {
            val endpoint = Endpoint(mappedHost, mappedPort)
            if (DhtAddresses.isUsable(endpoint, false)) addresses[endpoint.label()] = endpoint
        }
        for (label in localAddresses()) {
            val endpoint = Endpoint(label.substringBefore('%'), port)
            if (DhtAddresses.isUsable(endpoint, false)) addresses[endpoint.label()] = endpoint
        }
        return addresses.values.toList()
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
        if (!started || !options.stun) return
        cancelNatAuto()
        natAutoJob = scope.launch {
            // Network callbacks arrive in bursts (Wi-Fi, mobile, VPN); wait for
            // the default route to settle before probing.
            delay(2_000)
            if (!started || !options.stun) return@launch
            log("stun: automatic test ($reason)")
            runCatching { runNatDiagnostics() }
                .onFailure { log("stun: automatic test failed: ${it.message}") }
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
            "stun: public mapping ${if (result.publicAddress != null) "found" else "unavailable"}, " +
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

    fun renamePerson(personId: String, name: String) {
        persons.rename(personId, name)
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

    fun exportIdentity(password: String): String =
        IdentityBackup.encode(identity, displayName(), password)

    /**
     * Writes a restored identity over the current one. The caller must restart
     * the process so the engine binds the new key before using it.
     */
    fun restoreIdentity(code: String, password: String): Result<Unit> = runCatching {
        val backup = IdentityBackup.decode(code, password).getOrThrow()
        Identity.persist(appContext, backup.identity)
        log("identity: restored from backup")
    }

    fun inviteCode(): String {
        val endpoints = buildList {
            if (transport.port > 0) {
                // Advertise every routable address, including global IPv6: a
                // native IPv6 path needs no NAT and is the best chance of a
                // direct connection across the internet.
                localAddresses()
                    .filterNot { it.startsWith("fe80", ignoreCase = true) }
                    .forEach { add(Endpoint(it, transport.port)) }
                // A router mapping (UPnP/NAT-PMP) plus the public address STUN
                // measured gives a usable IPv4 endpoint from outside. Without a
                // mapping the local port is closed, so the address alone is not
                // advertised.
                val mappedPort = nat.externalPort().takeIf { it in 1..65535 }
                if (mappedPort != null) {
                    val mappedHost = nat.externalHost() ?: stunPublicAddress()
                    if (mappedHost != null && isPublicHost(mappedHost)) {
                        add(Endpoint(mappedHost, mappedPort))
                    }
                }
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
        )
    }

    fun addContact(code: String): AddContactResult {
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
        if (contactId == identity.contactId) return "SELF"
        val peer = discovery.known().firstOrNull { it.contactId == contactId }
            ?: return "UNKNOWN"
        val key = runCatching { Base64.decode(peer.publicKeyBase64, Base64.NO_WRAP) }.getOrNull()
            ?: return "INVALID"
        if (key.size != 32 || ContactId.fromPublicKey(key) != contactId) return "INVALID"
        val result = contacts.add(
            contactId,
            peer.displayName,
            key,
            peer.endpoint,
            approved = false,
            pendingOutgoing = true,
            deviceKind = peer.deviceKind,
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
    private fun isVisible(): Boolean = discoverable || pairingOpen()

    private fun pairingOpen(): Boolean = pairingWindowUntil > System.currentTimeMillis()

    /**
     * The full internet ticket: iroh's dial address plus this device's Mithaq
     * identity, so a code can introduce both halves in one step.
     */
    private fun localIrohTicket(): String? {
        val base = iroh.ticket() ?: return null
        return runCatching {
            org.json.JSONObject(base)
                .put("v", 1)
                .put("cid", identity.contactId)
                .put("pk", Base64.encodeToString(identity.publicKey, Base64.NO_WRAP))
                .put("name", displayName())
                .put("kind", localDeviceKind.id)
                .toString()
        }.getOrNull()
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
     *
     * The ticket is sealed with a secret the server never sees, so the
     * rendezvous operator only stores ciphertext. The full code shown to the
     * user is the six characters the server assigned plus that secret.
     */
    suspend fun createPairingCode(force: Boolean = false): Result<PairingOffer> = runCatching {
        if (!force) currentPairingCode()?.let { return@runCatching it }
        if (!options.rendezvous) throw java.io.IOException("Rendezvous is disabled in settings")
        if (!options.iroh) throw java.io.IOException("Iroh is disabled in settings")
        if (!iroh.awaitReady(25_000)) throw java.io.IOException("Internet connection is not ready")
        val ticket = localIrohTicket() ?: throw java.io.IOException("Internet connection is not ready")
        val secret = RendezvousClient.newSecret()
        val sealed = withContext(Dispatchers.Default) { RendezvousClient.seal(ticket, secret) }
        val client = RendezvousClient(servers.selected())
        val offer = client.register(sealed)
        pairingWindowUntil = System.currentTimeMillis() + PAIRING_WINDOW_MS
        activePairing = PairingOffer(offer.code + secret, offer.expiresAt)
        log("pairing: sealed code created")
        activePairing!!
    }.onFailure { log("pairing: could not create a code: ${it.message}") }

    /**
     * Claims a code and connects to the device behind it. The ticket carries
     * the peer's identity, so the usual contact request and approval flow runs
     * unchanged and no manual address entry is needed.
     */
    suspend fun joinWithCode(code: String): Result<Contact> = runCatching {
        if (!options.rendezvous) throw java.io.IOException("Rendezvous is disabled in settings")
        val (serverCode, secret) = RendezvousClient.split(code)
        if (!iroh.awaitReady(25_000)) throw java.io.IOException("Internet connection is not ready")
        val client = RendezvousClient(servers.selected())
        val payload = client.claim(serverCode)
        // A sealed blob needs the secret half of the code. A plain blob comes
        // from an older client and is used as-is.
        val raw = if (secret == null) {
            payload
        } else {
            withContext(Dispatchers.Default) { RendezvousClient.open(payload, secret) }
                ?: throw java.io.IOException("That code is not valid")
        }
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
        val result = contacts.add(
            ticket.contactId,
            ticket.displayName,
            ticket.publicKey,
            null,
            approved = false,
            pendingOutgoing = true,
            deviceKind = ticket.deviceKind,
        )
        val contact = when (result) {
            is AddContactResult.Added -> result.contact
            is AddContactResult.AlreadyExists -> result.contact
            is AddContactResult.Invalid -> throw java.io.IOException(result.reason)
        }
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
        contact
    }.onFailure { log("pairing: ${it.message}") }

    // ---- Rendezvous servers ----------------------------------------------------

    fun servers(): List<String> = servers.servers()

    fun selectedServer(): String = servers.selected()

    fun isDefaultServer(url: String): Boolean =
        url.trim().trimEnd('/') == RendezvousClient.DEFAULT_SERVER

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
     * Runs the connection test: network, rendezvous, local
     * discovery, P2P transports, permissions and local identity.
     *
     * [onProgress] is called after each check with the full list, so the UI can
     * fill in rows as they finish instead of waiting for the last one.
     */
    suspend fun runDiagnostics(
        onProgress: ((List<DiagCheck>) -> Unit)? = null,
    ): List<DiagCheck> = withContext(Dispatchers.IO) {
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
                validated -> "Default network is validated"
                hasInternet -> "Connected, waiting for validation"
                else -> "No default network"
            },
        )
        add(
            "Network",
            "Wi-Fi radio",
            if (wifiDirect.enabled()) DiagStatus.PASS else DiagStatus.SKIP,
            if (wifiDirect.enabled()) "Enabled" else "Off",
        )
        val globalIpv6 = localAddresses().firstOrNull {
            it.contains(':') && !it.startsWith("fe80", ignoreCase = true)
        }
        add(
            "Network",
            "IPv6",
            if (globalIpv6 != null) DiagStatus.PASS else DiagStatus.SKIP,
            globalIpv6 ?: "No global IPv6 address; direct paths rely on IPv4",
        )
        // The test is itself an explicit user action, so an enabled STUN is
        // measured here. It runs in its own coroutine: the network, DHT and
        // transport rows finish and appear while STUN is still probing.
        val natJob = launch {
            if (options.stun) {
                runCatching { runNatDiagnostics() }
            }
            val lastNat = lastNat
            add(
                "NAT",
                "STUN",
                if (options.stun) DiagStatus.PASS else DiagStatus.SKIP,
                if (options.stun) {
                    "Enabled · ${stunStore.selected().label()}"
                } else {
                    "Disabled in settings; no STUN request has been sent"
                },
            )
            add(
                "NAT",
                "Public address",
                when {
                    !options.stun -> DiagStatus.SKIP
                    lastNat == null -> DiagStatus.SKIP
                    lastNat.publicAddress != null -> DiagStatus.PASS
                    lastNat.error != null -> DiagStatus.FAIL
                    else -> DiagStatus.WARN
                },
                when {
                    !options.stun -> "Not measured"
                    lastNat == null -> "Run the NAT & STUN test to measure it"
                    lastNat.publicAddress != null ->
                        "${lastNat.publicAddress}:${lastNat.publicPort}"
                    lastNat.error != null -> lastNat.error
                    else -> "No public mapping was observed"
                },
            )
            add(
                "NAT",
                "NAT / CGNAT",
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
                "NAT",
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
                "NAT",
                "Mapping / filtering / hairpin",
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
            add(
                "NAT",
                "Sources",
                DiagStatus.SKIP,
                if (lastNat == null) {
                    "Local network inspection"
                } else {
                    lastNat.sources.joinToString(", ")
                },
            )
        }
        val dhtStatus = dht.status()
        add(
            "DHT",
            "Peer discovery",
            when {
                !options.dht -> DiagStatus.SKIP
                dhtStatus.running && dhtStatus.bootstrapped -> DiagStatus.PASS
                dhtStatus.running -> DiagStatus.WARN
                else -> DiagStatus.FAIL
            },
            when {
                !options.dht -> "Disabled in settings; no DHT traffic"
                !dhtStatus.running -> "Not started"
                dhtStatus.bootstrapped -> "Running · ${dhtStatus.nodes} node(s), ${dhtStatus.records} record(s)"
                else -> "Running · not bootstrapped yet"
            },
        )
        val dhtBootstrap = dhtStore.bootstrap()
        add(
            "DHT",
            "Bootstrap nodes",
            if (!options.dht) DiagStatus.SKIP else if (dhtBootstrap.isEmpty()) DiagStatus.WARN else DiagStatus.PASS,
            when {
                !options.dht -> "Not used"
                dhtBootstrap.isEmpty() -> "None configured; DHT cannot leave the local network"
                else -> dhtBootstrap.joinToString(", ") { it.label() }
            },
        )
        val btAdapter = runCatching {
            (appContext.getSystemService(Context.BLUETOOTH_SERVICE)
                as android.bluetooth.BluetoothManager).adapter
        }.getOrNull()
        add(
            "Network",
            "Bluetooth radio",
            if (btAdapter?.isEnabled == true) DiagStatus.PASS else DiagStatus.SKIP,
            if (btAdapter == null) "Not supported" else if (btAdapter.isEnabled) "Enabled" else "Off",
        )
        add(
            "Iroh",
            "Iroh endpoint",
            when {
                !options.iroh -> DiagStatus.SKIP
                iroh.isReady -> DiagStatus.PASS
                else -> DiagStatus.WARN
            },
            when {
                !options.iroh -> "Disabled in settings"
                iroh.isReady -> "Ready"
                else -> "Not bound yet"
            },
        )
        add(
            "Iroh",
            "Relay paths",
            if (!options.iroh) DiagStatus.SKIP else if (options.relay) DiagStatus.PASS else DiagStatus.WARN,
            when {
                !options.iroh -> "Iroh disabled"
                options.relay -> "Allowed as a last resort"
                else -> "Blocked by settings"
            },
        )
        add(
            "Local",
            "Discovery listener",
            if (discovery.isRunning()) DiagStatus.PASS else DiagStatus.FAIL,
            if (discovery.isRunning()) "Announcing to nearby devices" else "Not running",
        )
        add(
            "Local",
            "TCP listener",
            if (transport.port > 0) DiagStatus.PASS else DiagStatus.FAIL,
            if (transport.port > 0) "Listening for nearby devices" else "Not listening",
        )
        add(
            "Local",
            "Nearby visibility",
            if (discoverable) DiagStatus.PASS else DiagStatus.WARN,
            if (discoverable) "Visible to nearby devices" else "Hidden",
        )
        add(
            "P2P",
            "Wi-Fi Direct",
            when {
                !options.wifi || !options.wifiDirect -> DiagStatus.SKIP
                !wifiDirect.supported() -> DiagStatus.SKIP
                !wifiDirect.enabled() -> DiagStatus.WARN
                !wifiDirect.permitted() -> DiagStatus.FAIL
                wifiDirect.isRunning() -> DiagStatus.PASS
                else -> DiagStatus.WARN
            },
            when {
                !options.wifi || !options.wifiDirect -> "Disabled in settings"
                !wifiDirect.supported() -> "Not supported"
                !wifiDirect.enabled() -> "Wi-Fi is off"
                !wifiDirect.permitted() -> "Nearby Wi-Fi permission missing"
                wifiDirect.groupSummary()?.let { true } == true -> wifiDirect.groupSummary()!!
                wifiDirect.isRunning() -> "Ready"
                else -> "Not started"
            },
        )
        add(
            "P2P",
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
                ble.isRunning() -> "Ready"
                else -> "Not started"
            },
        )
        add(
            "P2P",
            "Active links",
            if (connections.allLinks().isEmpty()) DiagStatus.SKIP else DiagStatus.PASS,
            if (connections.allLinks().isEmpty()) "No live contact links" else
                connections.allLinks().joinToString(", ") { link ->
                    "${link.contactId.take(6)} ${link.transport.label}"
                },
        )
        add(
            "Local",
            "Identity",
            if (identity.contactId.isNotBlank()) DiagStatus.PASS else DiagStatus.FAIL,
            identity.contactId,
        )
        add(
            "Local",
            "Contacts",
            DiagStatus.PASS,
            "${contacts.all().count { it.approved }} approved · ${contacts.all().size} total",
        )
        // The pairing probe is the slowest local check; await it last so every
        // other row has already reported.
        if (!options.rendezvous) {
            add("Pairing", "Pairing server", DiagStatus.SKIP, "Disabled in settings")
        } else {
            val url = servers.selected()
            val reachable = rendezvousProbe.await() == true
            add(
                "Pairing",
                "Pairing server",
                if (reachable) DiagStatus.PASS else DiagStatus.FAIL,
                if (reachable) url else "No response from $url",
            )
        }
        natJob.join()
        snapshot()
    }

    private fun probe(url: String): Boolean = runCatching {
        val connection = (java.net.URL(url).openConnection() as java.net.HttpURLConnection).apply {
            connectTimeout = 4_000
            readTimeout = 4_000
            requestMethod = "GET"
        }
        try {
            connection.responseCode in 200..499
        } finally {
            connection.disconnect()
        }
    }.getOrDefault(false)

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
    fun setConnectionOptions(next: ConnectionOptions) {
        val previous = options
        options = next
        prefs.edit()
            .putBoolean(KEY_USE_BLUETOOTH, next.bluetooth)
            .putBoolean(KEY_AUTO_BLUETOOTH, next.autoBluetooth)
            .putBoolean(KEY_USE_WIFI, next.wifi)
            .putBoolean(KEY_AUTO_WIFI, next.autoWifi)
            .putBoolean(KEY_USE_WIFI_DIRECT, next.wifiDirect)
            .putBoolean(KEY_USE_RENDEZVOUS, next.rendezvous)
            .putBoolean(KEY_USE_IROH, next.iroh)
            .putBoolean(KEY_USE_RELAY, next.relay)
            .putBoolean(KEY_USE_STUN, next.stun)
            .putBoolean(KEY_USE_DHT, next.dht)
            .apply()
        if (next.dht != previous.dht) {
            if (next.dht) {
                dht.start(dhtStore.bootstrap())
            } else {
                dht.stop()
            }
        } else if (next.dht && next.iroh != previous.iroh) {
            // An Iroh switch can change whether a ticket is available.
            scope.launch { runCatching { dht.publishSelf() } }
        }
        // Switching STUN on starts automatic measuring; switching it off stops
        // any probe that is still running.
        if (!next.stun) {
            cancelNatAuto()
            discardNatResult()
        } else {
            scheduleNatAuto("settings")
        }
        if (next.autoBluetooth && next.bluetooth && !ble.enabled()) {
            runCatching {
                @Suppress("DEPRECATION")
                val adapter = (appContext.getSystemService(Context.BLUETOOTH_SERVICE)
                    as android.bluetooth.BluetoothManager).adapter
                adapter.enable()
            }.onFailure { log("bluetooth: could not enable automatically: ${it.message}") }
        }
        if (next.autoWifi && next.wifi && !wifiDirect.enabled()) {
            runCatching {
                @Suppress("DEPRECATION")
                val wifi = appContext.getSystemService(Context.WIFI_SERVICE)
                    as android.net.wifi.WifiManager
                wifi.isWifiEnabled = true
            }.onFailure { log("wifi: could not enable automatically: ${it.message}") }
        }
        connections.allLinks().forEach { link ->
            val allowed = when (link.transport) {
                com.iamfaizankhalid.mithaq.core.session.PeerTransport.BLUETOOTH -> next.bluetooth
                com.iamfaizankhalid.mithaq.core.session.PeerTransport.WIFI_DIRECT ->
                    next.wifi && next.wifiDirect
                com.iamfaizankhalid.mithaq.core.session.PeerTransport.WI_FI -> next.wifi
                com.iamfaizankhalid.mithaq.core.session.PeerTransport.IROH -> next.iroh
                com.iamfaizankhalid.mithaq.core.session.PeerTransport.RELAY -> next.iroh && next.relay
            }
            if (!allowed) runCatching { link.close("disabled in connection settings") }
        }
        iroh.syncCustomRelays(next.relay, relayStore.servers())
        if (next.iroh != previous.iroh) {
            connections.setIrohEnabled(next.iroh)
            if (next.iroh) {
                scope.launch {
                    if (iroh.awaitReady(30_000)) {
                        connections.broadcastEndpointInfo()
                        if (options.dht) dht.publishSelf()
                    }
                }
            }
        }
        connections.broadcastEndpointInfo()
        log(
            "settings: bluetooth=${next.bluetooth} wifi=${next.wifi} " +
                "wifiDirect=${next.wifiDirect} rendezvous=${next.rendezvous} " +
                "iroh=${next.iroh} relay=${next.relay} stun=${next.stun} " +
                "dht=${next.dht}",
        )
        refresh()
    }

    fun setDiscoverable(visible: Boolean) {
        discoverable = visible
        prefs.edit().putBoolean(KEY_DISCOVERABLE, visible).apply()
        log(if (visible) "discovery: visible to nearby devices" else "discovery: hidden from nearby devices")
        connections.setDiscoverable(visible)
        refresh()
    }

    fun setPhotoSync(mode: PhotoSyncMode) {
        photoSync = mode
        prefs.edit().putString(KEY_PHOTO_SYNC, mode.name).apply()
        refresh()
    }

    /** One foreground tick of the nearby list: announce, expire, repaint. */
    fun nearbyTick() {
        if (!started) return
        connections.restartBluetooth()
        contacts.expirePendingIncoming(PENDING_REQUEST_TTL_MS)
        discovery.prune(NEARBY_TTL_MS)
        refresh()
        scope.launch { discovery.announce() }
    }

    /** Retries nearby transports after runtime permissions are granted. */
    fun retryBluetooth() {
        connections.restartBluetooth()
        refresh()
    }

    /** Connects to a Bluetooth-only peer found by the LE scan. */
    suspend fun addBluetoothPeer(tag: String): String {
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
                return if (contactId in alreadyKnown) "$name is already a contact"
                else "Added $name, connection request sent"
            }
            lastError = name
            kotlinx.coroutines.delay(400)
        }
        return lastError
    }

    /** Adds a contact by dialing a LAN address directly (no invite code). */
    suspend fun addByHost(host: String): String {
        val peer = discovery.probeHost(host) ?: return "No Mithaq device answered at $host"
        if (peer.contactId == identity.contactId) return "That is this device"
        return when (addNearby(peer.contactId)) {
            "ADDED" -> {
                connections.requestReachability(peer.contactId)
                "Added ${peer.displayName}"
            }
            "EXISTS" -> {
                connections.requestReachability(peer.contactId)
                "${peer.displayName} is already a contact"
            }
            "SELF" -> "That is this device"
            else -> "Could not add the device at $host"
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
        devicesOf(personId).forEach { device ->
            contacts.approve(device.contactId)
            notifier.cancel(device.contactId)
            connections.sendContactDecision(device.contactId, approved = true)
        }
        persons.setBlocked(personId, false)
        log("contact: approved $personId")
        refresh()
    }

    /** The user denies or blocks this contact, covering every device. */
    fun denyPerson(personId: String) {
        persons.setBlocked(personId, true)
        devicesOf(personId).forEach { device ->
            contacts.deny(device.contactId)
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

    fun contactsJson(): String {
        val array = JSONArray()
        val discoveredIds = discovery.known().mapTo(HashSet()) { it.contactId }
        contacts.all().forEach { contact ->
            val activeEndpoint = connections.activeEndpoint(contact.contactId)
            array.put(
                JSONObject()
                    .put("contactId", contact.contactId)
                    .put("displayName", contact.displayName)
                    .put("reachability", connections.currentReachability(contact.contactId))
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

    fun scan(timeoutMs: Long) {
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
        log("reachability: request $contactId force=$force announce=$announce")
        connections.requestReachability(contactId, force, announce)
    }

    /**
     * Sends a fresh connection request for a contact that is not approved yet.
     * The request is queued and retried over every path until it reaches the
     * peer, so it works even if the peer is offline when the user taps.
     */
    fun requestConnection(contactId: String) {
        val contact = contacts.get(contactId) ?: return
        if (contact.blocked) return
        if (contact.approved) {
            connections.requestReachability(contactId, force = true, announce = true)
            return
        }
        log("contact: queued a new request for ${contact.displayName}")
        contacts.queueRequest(contactId)
        connections.requestAgain(contactId)
    }

    /** Queues a fresh request for every device in a contact. */
    fun requestPerson(personId: String) {
        devicesOf(personId).forEach { requestConnection(it.contactId) }
        refresh()
    }

    fun reachability(contactId: String): Int = connections.currentReachability(contactId)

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
            else -> {
                log("app: registered $appId v$protocolVersion")
                callback.onServiceState(STATE_REGISTERED)
                connections.broadcastAvailability()
            }
        }
        refresh()
    }

    fun unregisterApplication(appId: String) {
        callbacks.remove(appId)
        log("app: unregistered $appId")
        connections.broadcastAvailability()
        refresh()
    }

    fun registeredAppIds(): List<String> = callbacks.keys.filter { isApplicationApproved(it) }.sorted()

    fun applicationState(appId: String): Int = when {
        revokedApps.contains(appId) -> STATE_UNAVAILABLE
        isApplicationApproved(appId) -> STATE_REGISTERED
        else -> STATE_PENDING
    }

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
        callbacks[appId]?.callback?.onServiceState(STATE_REGISTERED)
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

    private fun hasOpenStreams(contactId: String): Boolean =
        streams.values.any { it.contactId == contactId }

    suspend fun openStream(appId: String, contactId: String, streamName: String): Int {
        log("stream: open request app=$appId contact=$contactId")
        if (!isApplicationApproved(appId)) throw IOException("app access is not approved")
        val contact = contacts.get(contactId) ?: throw IOException("unknown contact")
        if (contact.blocked) throw IOException("contact is blocked")
        if (!contact.approved) throw IOException("contact has not approved the connection")
        if (streams.values.count { it.contactId == contactId } >= MAX_STREAMS_PER_CONTACT) {
            throw IOException("too many open streams")
        }
        // Waits through a transport change instead of exposing it to the app.
        val connection = connections.ensureConnection(contactId)
        val globalId = nextStreamId.getAndIncrement()
        val token = newStreamToken()
        val remoteId = connection.openRemoteStream(appId, streamName, token)
        return registerOutgoing(connection, remoteId, appId, contactId, streamName, globalId, token)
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
        val handle = streams[streamId] ?: return null
        val clamped = maxBytes.coerceIn(1, MAX_CHUNK)
        return handle.buffer.read(clamped, timeoutMs).also {
            if (it != null) touchApp(handle.appId)
        }
    }

    fun closeStream(streamId: Int) {
        val handle = streams.remove(streamId) ?: return
        handle.connection?.let { connection ->
            streamsByRemote.remove(RemoteStreamKey(connection, handle.remoteStreamId))
            connection.closeRemoteStream(handle.remoteStreamId)
        }
        handle.clearWrites()
        handle.buffer.close("closed locally")
        callbacks[handle.appId]?.callback?.onStreamClosed(streamId, "closed locally")
        log("stream: #$streamId closed (closed locally)")
        refresh()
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
        app.callback.onIncomingStream(globalId, appId, connection.contactId, streamName)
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
                    bytes
                }
            }
        }
        if (gap) {
            log("stream: #${handle.globalId} data gap at ${handle.receivedBytes}")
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
        streams.remove(handle.globalId)
        handle.buffer.close(reason ?: "peer closed the stream")
        callbacks[handle.appId]?.callback?.onStreamClosed(handle.globalId, reason)
        log("stream: #${handle.globalId} closed (${reason ?: "peer"})")
        refresh()
    }

    override fun onAvailability(contactId: String, apps: List<String>) {
        remoteApps[contactId] = apps
        contacts.setRemoteApps(contactId, apps)
        refresh()
        // A queued send may have been waiting for the peer application to
        // start. Tell local apps as soon as the peer app list changes so they
        // can retry immediately instead of on the next periodic sweep.
        val reachability = connections.currentReachability(contactId)
        callbacks.values.forEach { app ->
            runCatching { app.callback.onContactChanged(contactId, reachability) }
        }
    }

    override fun onContactRequested(contactId: String, displayName: String) {
        notifier.notifyRequest(contactId, displayName)
        log("contact: request from $displayName")
        refresh()
    }

    override fun onContactDecision(contactId: String, approved: Boolean) {
        notifier.cancel(contactId)
        if (approved) {
            personIdOf(contactId)?.let { persons.setBlocked(it, false) }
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
        // The previous link is still alive as a backup. Move its streams to the
        // new active path and replay from the last acknowledged offset, so an
        // in-flight message is not stuck on the slower link.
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
    }

    /**
     * Inbound streams wait for the peer to reopen them on a new path. If no
     * path is found, they close after the same grace period as outbound ones.
     */
    private fun scheduleInboundExpiry(contactId: String) {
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
                                return@launch
                            }
                            for (handle in unbound) {
                                val remote = runCatching {
                                    connection.openRemoteStream(
                                        handle.appId,
                                        handle.streamName,
                                        handle.token,
                                    )
                                }.getOrNull() ?: continue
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
        handle.connection?.let {
            streamsByRemote.remove(RemoteStreamKey(it, handle.remoteStreamId))
        }
        handle.clearWrites()
        handle.buffer.close(reason)
        callbacks[handle.appId]?.callback?.onStreamClosed(handle.globalId, reason)
        log("stream: #${handle.globalId} closed ($reason)")
    }

    override fun onReachability(contactId: String, code: Int) {
        refresh()
        callbacks.values.forEach { app ->
            runCatching { app.callback.onContactChanged(contactId, code) }
        }
    }

    override fun onLog(message: String) {
        log(message)
    }

    // ---- State -----------------------------------------------------------------

    private fun log(message: String) {
        val line = "${java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US).format(java.util.Date())}  $message"
        android.util.Log.d("Mithaq", message)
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
                nearby = contact.contactId in discoveredIds ||
                    contact.contactId in nearbyBluetoothIds,
                approved = contact.approved,
                pendingIncoming = contact.pendingIncoming,
                pendingOutgoing = contact.pendingOutgoing,
                requestQueued = contact.requestQueued,
                rejected = contact.rejected,
                removedByPeer = contact.removedByPeer,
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
                )
            }
        return EngineSnapshot(
            contactId = identity.contactId,
            displayName = displayName(),
            inviteCode = inviteCode(),
            tcpPort = transport.port,
            contacts = contactViews,
            contactGroups = contactGroups,
            discovered = discovery.known(),
            nearbyVisible = discoverable,
            registeredApps = apps,
            apps = appViews(),
            bluetoothPeers = run {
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
            dht = dht.status(),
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
        dht = dht.status(),
    )

    companion object {
        const val STATE_REGISTERED = 0
        const val STATE_UNAVAILABLE = 1
        const val STATE_PENDING = 2

        const val STREAM_UNKNOWN = -1
        const val STREAM_CLOSED = -2
        const val MAX_CHUNK = 128 * 1024
        private const val APP_LINK_TTL_MS = 30L * 60_000
        private const val MAX_STREAMS_PER_CONTACT = 64
        private const val MAX_REPLAY_BYTES = 2 * 1024 * 1024
        private const val ACK_INTERVAL_BYTES = 8 * 1024L
        private const val REBIND_TIMEOUT_MS = 26_000L
        private const val NEARBY_TTL_MS = 20_000L
        private const val PENDING_REQUEST_TTL_MS = 24L * 60 * 60 * 1000

        /**
         * Every check the connection test reports, in the order it runs them.
         * Keeping the list separate lets the screen draw all rows before the
         * slower checks (STUN, HTTP probe) finish.
         */
        private val DIAGNOSTIC_PLAN: List<Pair<String, String>> = listOf(
            // Local and direct paths first: they are what a user can act on,
            // and they answer without touching the network.
            "Network" to "Internet access",
            "Network" to "Wi-Fi radio",
            "Network" to "IPv6",
            "Network" to "Bluetooth radio",
            "Local" to "Discovery listener",
            "Local" to "TCP listener",
            "Local" to "Nearby visibility",
            "Local" to "Identity",
            "Local" to "Contacts",
            "P2P" to "Wi-Fi Direct",
            "P2P" to "Bluetooth",
            "P2P" to "Active links",
            "Iroh" to "Iroh endpoint",
            "Iroh" to "Relay paths",
            "DHT" to "Peer discovery",
            "DHT" to "Bootstrap nodes",
            // Slow or network-dependent checks come last.
            "NAT" to "STUN",
            "NAT" to "Public address",
            "NAT" to "NAT / CGNAT",
            "NAT" to "UDP reachability",
            "NAT" to "Mapping / filtering / hairpin",
            "NAT" to "Sources",
            "Pairing" to "Pairing server",
        )
        // A STUN result is reused only briefly; a stale public address must
        // never be advertised as if it were current.
        private const val STUN_PUBLIC_TTL_MS = 10L * 60_000
        private const val KEY_DISCOVERABLE = "discoverable"
        private const val KEY_PHOTO_SYNC = "photo_sync"
        private const val KEY_USE_BLUETOOTH = "useBluetooth"
        private const val KEY_AUTO_BLUETOOTH = "autoBluetooth"
        private const val KEY_USE_WIFI = "useWifi"
        private const val KEY_AUTO_WIFI = "autoWifi"
        private const val KEY_USE_WIFI_DIRECT = "useWifiDirect"
        private const val KEY_USE_RENDEZVOUS = "useRendezvous"
        private const val KEY_USE_IROH = "useIroh"
        private const val KEY_USE_RELAY = "useRelay"
        private const val KEY_USE_STUN = "useStun"
        private const val KEY_USE_DHT = "useDht"
        private val IPV4 = Regex("^[0-9]{1,3}(\\.[0-9]{1,3}){3}$")
        private const val PAIRING_WINDOW_MS = 6 * 60_000L
        private const val KEY_REVOKED_APPS = "revokedApps"
        private const val KEY_APPROVED_APPS = "approvedApps"
        private const val KEY_APP_APPROVED_AT_PREFIX = "appApprovedAt."
        private const val KEY_APP_ACCESS_SCHEMA = "appAccessSchema"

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
