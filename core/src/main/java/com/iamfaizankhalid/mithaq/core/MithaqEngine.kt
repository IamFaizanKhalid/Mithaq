package com.iamfaizankhalid.mithaq.core

import android.content.Context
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
        val incoming: Boolean,
    ) {
        val buffer = StreamBuffer()
        @Volatile var connection: PeerConnection? = null
        @Volatile var remoteStreamId: Int = -1
        @Volatile var unboundSinceEpochMs: Long = 0L

        private val writes = ArrayDeque<ByteArray>()
        private var writeBytes = 0

        fun recordWrite(chunk: ByteArray) {
            synchronized(writes) {
                if (writeBytes + chunk.size > MAX_REPLAY_BYTES) {
                    writes.removeFirstOrNull()?.let { writeBytes -= it.size }
                }
                writes.addLast(chunk)
                writeBytes += chunk.size
            }
        }

        fun replayWrites(): List<ByteArray> = synchronized(writes) { writes.toList() }

        fun clearWrites() = synchronized(writes) {
            writes.clear()
            writeBytes = 0
        }
    }

    fun start() {
        if (started) return
        started = true
        contacts.expirePendingIncoming(PENDING_REQUEST_TTL_MS)
        connections.start()
        nat.start(transport.port)
        log("engine: identity ${identity.contactId}, tcp ${transport.port}")
        scope.launch {
            if (iroh.awaitReady(30_000)) connections.broadcastEndpointInfo()
        }
        refresh()
    }

    fun stop() {
        nat.stop()
        connections.stop()
        started = false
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
        val remoteId = connection.openRemoteStream(appId, streamName)
        return registerOutgoing(connection, remoteId, appId, contactId, streamName)
    }

    fun writeStream(streamId: Int, data: ByteArray): Int {
        val handle = streams[streamId] ?: return STREAM_UNKNOWN
        // Keep the bytes so they can be replayed if the path changes before
        // the peer receives them. The application sees a successful write and
        // simply keeps reading the same virtual stream.
        handle.recordWrite(data)
        val connection = handle.connection?.takeIf { it.isAlive() }
        if (connection != null && handle.remoteStreamId > 0) {
            var offset = 0
            while (offset < data.size) {
                val length = minOf(MAX_CHUNK, data.size - offset)
                connection.sendData(handle.remoteStreamId, data.copyOfRange(offset, offset + length))
                offset += length
            }
        }
        touchApp(handle.appId)
        return data.size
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
    ): Int {
        val globalId = nextStreamId.getAndIncrement()
        val handle = StreamHandle(
            globalId = globalId,
            appId = appId,
            contactId = contactId,
            streamName = streamName,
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
    ): Boolean {
        if (streams.values.count { it.connection === connection } >= MAX_STREAMS_PER_CONTACT) {
            log("stream: rejected ${connection.contactId}/$appId (too many streams)")
            return false
        }
        val app = callbacks[appId]?.takeIf { isApplicationApproved(appId) } ?: run {
            log("stream: rejected ${connection.contactId}/$appId (not approved)")
            return false
        }
        // The peer may be reopening a stream it had before the previous path
        // died. Reuse the app's existing stream instead of surfacing close/open.
        val resumed = synchronized(streamResumeLock) {
            streams.values.firstOrNull {
                it.incoming &&
                    it.contactId == connection.contactId &&
                    it.appId == appId &&
                    it.streamName == streamName &&
                    it.connection == null &&
                    it.unboundSinceEpochMs > 0L
            }?.also {
                it.connection = connection
                it.remoteStreamId = remoteStreamId
                it.unboundSinceEpochMs = 0L
                streamsByRemote[RemoteStreamKey(connection, remoteStreamId)] = it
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

    override fun onStreamData(connection: PeerConnection, remoteStreamId: Int, data: ByteArray) {
        val handle = streamsByRemote[RemoteStreamKey(connection, remoteStreamId)] ?: return
        handle.buffer.push(data)
        if (handle.buffer.isDropped) {
            log("stream: #${handle.globalId} overflowed; closing")
            closeStream(handle.globalId)
        }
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

    override fun onConnectionClosed(connection: PeerConnection, reason: String) {
        val contactId = connection.contactId
        // Drop mappings that belong to the physical session that just died.
        streamsByRemote.keys
            .filter { it.connection === connection }
            .forEach { streamsByRemote.remove(it) }

        val contactStreams = streams.values.filter { it.contactId == contactId }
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
        if (outgoing.isNotEmpty()) {
            // The virtual connection still exists while Mithaq finds a path.
            connections.setReachability(contactId, Reachability.REACHABLE)
            scheduleRebind(contactId)
        } else if (incoming.isEmpty()) {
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
                                    connection.openRemoteStream(handle.appId, handle.streamName)
                                }.getOrNull() ?: continue
                                handle.connection = connection
                                handle.remoteStreamId = remote
                                streamsByRemote[RemoteStreamKey(connection, remote)] = handle
                                handle.replayWrites().forEach { chunk ->
                                    if (connection.isAlive()) {
                                        connection.sendData(remote, chunk)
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
