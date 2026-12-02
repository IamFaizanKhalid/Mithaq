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
import com.iamfaizankhalid.mithaq.core.session.ConnectionManager
import com.iamfaizankhalid.mithaq.core.session.PeerConnection
import com.iamfaizankhalid.mithaq.core.session.PeerConnectionHost
import com.iamfaizankhalid.mithaq.core.session.Reachability
import com.iamfaizankhalid.mithaq.core.session.StreamBuffer
import com.iamfaizankhalid.mithaq.core.transport.BleTransport
import com.iamfaizankhalid.mithaq.core.transport.TcpTransport
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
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
    val approved: Boolean,
    val revoked: Boolean,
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
    private val discovery = LanDiscovery(
        identity = identity,
        localDisplayName = { displayName() },
        tcpPort = { transport.port },
        contacts = contacts,
        discoverable = { discoverable },
        onDiscovered = { refresh() },
        log = ::log,
    )
    private val connections = ConnectionManager(
        identity = identity,
        contacts = contacts,
        transport = transport,
        discovery = discovery,
        ble = ble,
        localCard = { inviteCode() },
        discoverable = { discoverable },
        scope = scope,
        localApps = ::registeredAppIds,
        localDisplayName = ::displayName,
        host = this,
        hasActiveStreams = ::hasOpenStreams,
    )

    private val callbacks = ConcurrentHashMap<String, RegisteredApp>()
    private val appLastActive = ConcurrentHashMap<String, Long>()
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
    private val nextStreamId = AtomicInteger(1)
    private val remoteApps = ConcurrentHashMap<String, List<String>>()
    private val logLines = ArrayDeque<String>()
    private val logLock = Any()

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

    private data class StreamHandle(
        val globalId: Int,
        val connection: PeerConnection,
        val remoteStreamId: Int,
        val appId: String,
        val contactId: String,
        val streamName: String,
        val incoming: Boolean,
        val buffer: StreamBuffer,
    )

    fun start() {
        if (started) return
        started = true
        contacts.expirePendingIncoming(PENDING_REQUEST_TTL_MS)
        connections.start()
        log("engine: identity ${identity.contactId}, tcp ${transport.port}")
        refresh()
    }

    fun stop() {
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

    fun isDiscoverable(): Boolean = discoverable

    fun setDiscoverable(visible: Boolean) {
        discoverable = visible
        prefs.edit().putBoolean(KEY_DISCOVERABLE, visible).apply()
        log(if (visible) "discovery: visible to nearby devices" else "discovery: hidden from nearby devices")
        refresh()
    }

    /** One foreground tick of the nearby list: announce, expire, repaint. */
    fun nearbyTick() {
        contacts.expirePendingIncoming(PENDING_REQUEST_TTL_MS)
        discovery.prune(NEARBY_TTL_MS)
        refresh()
        scope.launch { discovery.announce() }
    }

    /** Retries Bluetooth after runtime permissions are granted. */
    fun retryBluetooth() {
        if (ble.isRunning()) return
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
        persistAppAccess()
        appLastActive[appId] = System.currentTimeMillis()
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
            streams.remove(handle.globalId)
            streamsByRemote.remove(RemoteStreamKey(handle.connection, handle.remoteStreamId))
            handle.connection.closeRemoteStream(handle.remoteStreamId)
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
            AppView(
                appId = appId,
                protocolVersion = app?.protocolVersion ?: 0,
                lastActiveEpochMs = appLastActive[appId] ?: 0L,
                openStreams = streams.values.count { it.appId == appId },
                approved = isApplicationApproved(appId),
                revoked = synchronized(revokedApps) { revokedApps.contains(appId) },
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
        val connection = connections.ensureConnection(contactId)
        val remoteId = connection.openRemoteStream(appId, streamName)
        return registerOutgoing(connection, remoteId, appId, contactId, streamName)
    }

    fun writeStream(streamId: Int, data: ByteArray): Int {
        val handle = streams[streamId] ?: return STREAM_UNKNOWN
        if (!handle.connection.isAlive()) return STREAM_CLOSED
        var offset = 0
        while (offset < data.size) {
            val length = minOf(MAX_CHUNK, data.size - offset)
            handle.connection.sendData(handle.remoteStreamId, data.copyOfRange(offset, offset + length))
            offset += length
        }
        return data.size
    }

    fun readStream(streamId: Int, maxBytes: Int, timeoutMs: Long): ByteArray? {
        val handle = streams[streamId] ?: return null
        val clamped = maxBytes.coerceIn(1, MAX_CHUNK)
        return handle.buffer.read(clamped, timeoutMs)
    }

    fun closeStream(streamId: Int) {
        val handle = streams.remove(streamId) ?: return
        streamsByRemote.remove(RemoteStreamKey(handle.connection, handle.remoteStreamId))
        handle.connection.closeRemoteStream(handle.remoteStreamId)
        handle.buffer.close("closed locally")
        callbacks[handle.appId]?.callback?.onStreamClosed(streamId, "closed locally")
    }

    fun closeAllStreamsFor(connection: PeerConnection, reason: String) {
        val affected = streams.values.filter { it.connection === connection }
        affected.forEach {
            streams.remove(it.globalId)
            streamsByRemote.remove(RemoteStreamKey(it.connection, it.remoteStreamId))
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
            connection = connection,
            remoteStreamId = remoteId,
            appId = appId,
            contactId = contactId,
            streamName = streamName,
            incoming = false,
            buffer = StreamBuffer(),
        )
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
        val globalId = nextStreamId.getAndIncrement()
        val handle = StreamHandle(
            globalId = globalId,
            connection = connection,
            remoteStreamId = remoteStreamId,
            appId = appId,
            contactId = connection.contactId,
            streamName = streamName,
            incoming = true,
            buffer = StreamBuffer(),
        )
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
        closeAllStreamsFor(connection, reason)
        refresh()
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
                ContactView(
                    contactId = contact.contactId,
                    displayName = contact.displayName,
                    reachability = connections.currentReachability(contact.contactId),
                    remoteApps = remoteApps[contact.contactId] ?: emptyList(),
                    endpoint = (activeEndpoint ?: contact.lastEndpoint)?.label(),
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
        private const val NEARBY_TTL_MS = 20_000L
        private const val PENDING_REQUEST_TTL_MS = 24L * 60 * 60 * 1000
        private const val KEY_DISCOVERABLE = "discoverable"
        private const val KEY_REVOKED_APPS = "revokedApps"
        private const val KEY_APPROVED_APPS = "approvedApps"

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
