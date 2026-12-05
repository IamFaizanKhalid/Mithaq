package com.iamfaizankhalid.mithaq.core

import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import android.util.Base64
import com.iamfaizankhalid.mithaq.core.contacts.AddContactResult
import com.iamfaizankhalid.mithaq.core.contacts.Contact
import com.iamfaizankhalid.mithaq.core.contacts.ContactStore
import com.iamfaizankhalid.mithaq.core.contacts.InviteCode
import com.iamfaizankhalid.mithaq.core.contacts.ProfileStore
import com.iamfaizankhalid.mithaq.core.contacts.RequestNotifier
import com.iamfaizankhalid.mithaq.core.discovery.DiscoveredPeer
import com.iamfaizankhalid.mithaq.core.discovery.LanDiscovery
import com.iamfaizankhalid.mithaq.core.identity.ContactId
import com.iamfaizankhalid.mithaq.core.identity.Identity
import com.iamfaizankhalid.mithaq.core.net.NatTraversal
import com.iamfaizankhalid.mithaq.core.session.ConnectionManager
import com.iamfaizankhalid.mithaq.core.session.PeerConnection
import com.iamfaizankhalid.mithaq.core.session.PeerConnectionHost
import com.iamfaizankhalid.mithaq.core.session.Reachability
import com.iamfaizankhalid.mithaq.core.session.StreamBuffer
import com.iamfaizankhalid.mithaq.core.rendezvous.PairingTicket
import com.iamfaizankhalid.mithaq.core.rendezvous.RendezvousClient
import com.iamfaizankhalid.mithaq.core.rendezvous.ServerStore
import com.iamfaizankhalid.mithaq.core.transport.BleTransport
import com.iamfaizankhalid.mithaq.core.transport.IrohTransport
import com.iamfaizankhalid.mithaq.core.transport.TcpTransport
import com.iamfaizankhalid.mithaq.core.transport.WifiP2pTransport
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.Inet4Address
import java.net.NetworkInterface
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
    val requestedAtEpochMs: Long = 0L,
)

data class BluetoothPeerView(
    val mac: String,
    val displayName: String,
    val psm: Int,
    val tag: String,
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
)

data class EngineSnapshot(
    val contactId: String,
    val displayName: String,
    val inviteCode: String,
    val tcpPort: Int,
    val contacts: List<ContactView>,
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
    val contacts = ContactStore(appContext) { refresh() }
    private val notifier = RequestNotifier(appContext)
    private val prefs = appContext.getSharedPreferences("mithaq", Context.MODE_PRIVATE)

    @Volatile
    private var discoverable: Boolean = prefs.getBoolean(KEY_DISCOVERABLE, true)

    private val transport = TcpTransport()
    private val ble = BleTransport(appContext, ::log).also {
        it.setLocalNameProvider { displayName() }
        it.setLocalTagProvider { BleTransport.tagFor(identity.publicKey) }
    }
    private val wifiDirect = WifiP2pTransport(
        appContext,
        identity.contactId,
        { displayName() },
        ::isVisible,
        ::log,
    )
    private val nat = NatTraversal(appContext, ::log)
    private val iroh = IrohTransport(appContext, scope, ::log)
    private val servers = ServerStore(appContext)
    @Volatile
    private var pairingWindowUntil = 0L
    private val discovery = LanDiscovery(
        identity = identity,
        localDisplayName = { displayName() },
        tcpPort = { transport.port },
        contacts = contacts,
        discoverable = ::isVisible,
        onDiscovered = { refresh() },
        externalPort = { nat.externalPort() },
        externalHost = { nat.externalHost() },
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
        pairingOpen = ::pairingOpen,
        localCard = { inviteCode() },
        discoverable = ::isVisible,
        scope = scope,
        localApps = ::registeredAppIds,
        localDisplayName = ::displayName,
        host = this,
        hasActiveStreams = ::hasOpenStreams,
        bluetoothEnabled = {
            appContext.getSystemService(android.bluetooth.BluetoothManager::class.java)
                ?.adapter?.isEnabled == true
        },
    )

    private val callbacks = ConcurrentHashMap<String, RegisteredApp>()
    private val appLastActive = ConcurrentHashMap<String, Long>()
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

    private val _state = MutableStateFlow(emptySnapshot())
    val state: StateFlow<EngineSnapshot> = _state.asStateFlow()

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
        connections.start()
        startTransportMonitor()
        nat.start(transport.port)
        log("engine: identity ${identity.contactId}, tcp ${transport.port}")
        scope.launch {
            if (iroh.awaitReady(30_000)) connections.broadcastEndpointInfo()
        }
        refresh()
    }

    fun stop() {
        stopTransportMonitor()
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
        waiting.forEach { contactId ->
            connections.setReachability(contactId, Reachability.CONNECTING)
            scope.launch { runCatching { connections.ensureConnection(contactId) } }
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

    fun setDisplayName(value: String) {
        profile.displayName = value
        refresh()
    }

    fun inviteCode(): String = InviteCode.create(
        contactId = identity.contactId,
        displayName = displayName(),
        publicKey = identity.publicKey,
    )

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
        )
        return when (result) {
            is AddContactResult.Added -> {
                log("contact: added ${result.contact.displayName} from nearby; request pending")
                "ADDED"
            }
            is AddContactResult.AlreadyExists -> {
                contacts.updateEndpoint(contactId, peer.endpoint)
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
                .toString()
        }.getOrNull()
    }

    // ---- Internet pairing ------------------------------------------------------

    data class PairingOffer(val code: String, val expiresAt: String)

    /**
     * Publishes this device's ticket under a short, one-time code. The code is
     * valid for a few minutes and can be used by exactly one other device.
     */
    suspend fun createPairingCode(): Result<PairingOffer> = runCatching {
        if (!iroh.awaitReady(25_000)) throw java.io.IOException("Internet connection is not ready")
        val ticket = localIrohTicket() ?: throw java.io.IOException("Internet connection is not ready")
        val client = RendezvousClient(servers.selected())
        val offer = client.register(ticket)
        pairingWindowUntil = System.currentTimeMillis() + PAIRING_WINDOW_MS
        log("pairing: code ${offer.code} created")
        PairingOffer(offer.code, offer.expiresAt)
    }.onFailure { log("pairing: could not create a code: ${it.message}") }

    /**
     * Claims a code and connects to the device behind it. The ticket carries
     * the peer's identity, so the usual contact request and approval flow runs
     * unchanged and no manual address entry is needed.
     */
    suspend fun joinWithCode(code: String): Result<Contact> = runCatching {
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
        val result = contacts.add(
            ticket.contactId,
            ticket.displayName,
            ticket.publicKey,
            null,
            approved = false,
            pendingOutgoing = true,
        )
        val contact = when (result) {
            is AddContactResult.Added -> result.contact
            is AddContactResult.AlreadyExists -> result.contact
            is AddContactResult.Invalid -> throw java.io.IOException(result.reason)
        }
        contacts.setIroh(ticket.contactId, raw)
        log("pairing: claimed code for ${contact.displayName}")
        runCatching {
            connections.ensureConnection(ticket.contactId, allowUnapproved = true)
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

    fun setDiscoverable(visible: Boolean) {
        discoverable = visible
        prefs.edit().putBoolean(KEY_DISCOVERABLE, visible).apply()
        log(if (visible) "discovery: visible to nearby devices" else "discovery: hidden from nearby devices")
        connections.setDiscoverable(visible)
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
        connections.disconnect(contactId, "contact removed")
        contacts.remove(contactId)
        refresh()
    }

    fun setBlocked(contactId: String, blocked: Boolean) {
        contacts.setBlocked(contactId, blocked)
        refresh()
    }

    /** The user allows a pending contact request. */
    fun approveContact(contactId: String) {
        contacts.approve(contactId)
        notifier.cancel(contactId)
        connections.sendContactDecision(contactId, approved = true)
        log("contact: approved $contactId")
        refresh()
    }

    /** The user denies a pending contact request. */
    fun denyContact(contactId: String) {
        contacts.deny(contactId)
        notifier.cancel(contactId)
        connections.sendContactDecision(contactId, approved = false)
        log("contact: blocked $contactId")
        refresh()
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

    fun requestReachability(contactId: String) {
        connections.requestReachability(contactId)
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
            )
        }
    }

    // ---- Virtual streams -------------------------------------------------------

    private fun hasOpenStreams(contactId: String): Boolean =
        streams.values.any { it.contactId == contactId }

    suspend fun openStream(appId: String, contactId: String, streamName: String): Int {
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
        touchApp(appId)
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
        touchApp(appId)
        log("stream: incoming #$globalId ${connection.contactId}/$appId/$streamName")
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
    }

    override fun onAvailability(contactId: String, apps: List<String>) {
        remoteApps[contactId] = apps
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
        log("contact: ${if (approved) "allowed" else "denied"} $contactId")
        refresh()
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
                            ?: runCatching { connections.ensureConnection(contactId) }.getOrNull()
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
        return EngineSnapshot(
            contactId = identity.contactId,
            displayName = displayName(),
            inviteCode = inviteCode(),
            tcpPort = transport.port,
            contacts = contacts.all().map { contact ->
                val activeEndpoint = connections.activeEndpoint(contact.contactId)
                val activePath = connections.activePath(contact.contactId)
                ContactView(
                    contactId = contact.contactId,
                    displayName = contact.displayName,
                    reachability = connections.currentReachability(contact.contactId),
                    remoteApps = remoteApps[contact.contactId] ?: emptyList(),
                    endpoint = (activeEndpoint ?: contact.lastEndpoint)?.label(),
                    transport = connections.activeTransport(contact.contactId)?.label,
                    pathKind = activePath?.kind,
                    pathAddress = activePath?.address,
                    blocked = contact.blocked,
                    addedAtEpochMs = contact.addedAtEpochMs,
                    lastConnectedAtEpochMs = contact.lastConnectedAtEpochMs,
                    nearby = contact.contactId in discoveredIds,
                    approved = contact.approved,
                    pendingIncoming = contact.pendingIncoming,
                    pendingOutgoing = contact.pendingOutgoing,
                    requestedAtEpochMs = contact.requestedAtEpochMs,
                )
            },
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
                            displayName = contact?.displayName ?: it.name,
                            psm = it.psm,
                            tag = it.tag,
                            knownContactId = contact?.contactId,
                        )
                    }
            },
            bluetoothEnabled = ble.enabled(),
            bluetoothSupported = ble.supported(),
            bluetoothReady = ble.isRunning(),
            sessions = connections.allSessions().map { it.contactId },
            log = synchronized(logLock) { logLines.toList() },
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
    )

    companion object {
        const val STATE_REGISTERED = 0
        const val STATE_UNAVAILABLE = 1
        const val STATE_PENDING = 2

        const val STREAM_UNKNOWN = -1
        const val STREAM_CLOSED = -2
        const val MAX_CHUNK = 128 * 1024
        private const val MAX_STREAMS_PER_CONTACT = 64
        private const val MAX_REPLAY_BYTES = 2 * 1024 * 1024
        private const val ACK_INTERVAL_BYTES = 8 * 1024L
        private const val REBIND_TIMEOUT_MS = 26_000L
        private const val NEARBY_TTL_MS = 20_000L
        private const val PENDING_REQUEST_TTL_MS = 24L * 60 * 60 * 1000
        private const val KEY_DISCOVERABLE = "discoverable"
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
