package com.iamfaizankhalid.mithaq.core.transport

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.location.LocationManager
import android.net.MacAddress
import android.net.NetworkInfo
import android.net.wifi.WifiManager
import android.net.wifi.p2p.WifiP2pConfig
import android.net.wifi.p2p.WifiP2pDevice
import android.net.wifi.p2p.WifiP2pDeviceList
import android.net.wifi.p2p.WifiP2pInfo
import android.net.wifi.p2p.WifiP2pManager
import android.net.wifi.p2p.nsd.WifiP2pDnsSdServiceInfo
import android.net.wifi.p2p.nsd.WifiP2pDnsSdServiceRequest
import android.os.Build
import android.os.Looper
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.net.InetAddress
import java.net.NetworkInterface
import java.util.concurrent.ConcurrentHashMap

/**
 * Wi-Fi Direct (peer-to-peer Wi-Fi) discovery and group formation.
 *
 * The data path itself is an ordinary TCP connection: the group owner listens
 * on the same Mithaq port as a normal LAN peer and the client dials the group
 * owner. That keeps the Noise handshake, framing and stream multiplexing
 * identical to a shared-network connection. Only group setup lives here.
 *
 * The Mithaq ContactID is published as a DNS-SD TXT record, so a discovered
 * P2P device can be matched to a contact without trusting its device name.
 */
class WifiP2pTransport(
    private val context: Context,
    private val localContactId: String,
    private val localDisplayName: () -> String,
    private val discoverable: () -> Boolean,
    private val log: (String) -> Unit,
) {
    private val manager =
        context.getSystemService(Context.WIFI_P2P_SERVICE) as? WifiP2pManager

    @Volatile
    private var channel: WifiP2pManager.Channel? = null

    @Volatile
    private var running = false

    @Volatile
    private var receiver: BroadcastReceiver? = null

    @Volatile
    private var serviceRequest: WifiP2pDnsSdServiceRequest? = null

    @Volatile
    private var groupInfo: WifiP2pInfo? = null

    @Volatile
    private var groupPeer: String? = null

    @Volatile
    private var groupPeerMac: String? = null

    @Volatile
    private var pendingGroup: CompletableDeferred<WifiP2pInfo?>? = null
    private val limitedLogAt = ConcurrentHashMap<String, Long>()

    private fun logLimited(key: String, intervalMs: Long = 60_000L, message: () -> String) {
        val now = System.currentTimeMillis()
        val previous = limitedLogAt[key]
        if (previous != null && now - previous < intervalMs) return
        limitedLogAt[key] = now
        log(message())
    }

    @Volatile
    private var published = false

    @Volatile
    private var publishing = false

    /**
     * When the system refused to create the P2P interface, usually because
     * the user dismissed the "sharing" conflict dialog. Issuing another call
     * reopens that dialog, so automatic retries wait this out.
     */
    @Volatile
    private var setupRetryAt = 0L

    private val groupLock = Mutex()
    private val discovered = ConcurrentHashMap<String, PeerService>()
    private val names = ConcurrentHashMap<String, String>()

    /**
     * Peer P2P addresses learned from earlier groups. The P2P device name is
     * the phone's own name, which need not match the contact alias at all, so
     * remembering the address once a group has formed is the only reliable
     * way to find the same phone again.
     */
    private val knownAddresses = ConcurrentHashMap<String, String>()

    private data class PeerService(val contactId: String, val atEpochMs: Long)

    fun supported(): Boolean = manager != null

    /**
     * Wi-Fi Direct needs the Wi-Fi radio. Mithaq never turns Wi-Fi on by
     * itself, so a Bluetooth-only device simply skips this path.
     */
    fun enabled(): Boolean = runCatching {
        (context.getSystemService(Context.WIFI_SERVICE) as? android.net.wifi.WifiManager)
            ?.isWifiEnabled == true
    }.getOrDefault(false)

    // A channel can die without a callback on some Samsung builds. Until a
    // fresh channel is opened the transport cannot do anything, so do not
    // report it as running.
    fun isRunning(): Boolean = running && channel != null

    /** MAC of the peer in the current group, when one is formed. */
    fun peerMac(): String? = groupPeerMac

    /** Remembers which P2P device belongs to a contact after a group forms. */
    fun rememberPeer(contactId: String, address: String) {
        if (contactId.isNotBlank() && address.isNotBlank()) {
            knownAddresses[contactId] = address
        }
    }

    /** Owner/client role and group owner address, for diagnostics. */
    fun groupSummary(): String? {
        val info = groupInfo?.takeIf { it.groupFormed } ?: return null
        val role = if (info.isGroupOwner) "owner" else "client"
        return "$role · ${info.groupOwnerAddress?.hostAddress ?: "no address"}"
    }

    fun hasGroup(): Boolean = groupInfo?.groupFormed == true

    /**
     * Gives the radio back when another feature needs it. Service discovery
     * and the listener stay running; only the current group is torn down.
     */
    fun releaseGroup(reason: String) {
        val m = manager
        val ch = channel
        val hadGroup = groupInfo?.groupFormed == true || groupPeer != null
        pendingGroup?.complete(null)
        pendingGroup = null
        groupInfo = null
        groupPeer = null
        groupPeerMac = null
        if (m != null && ch != null && hadGroup) {
            runCatching { m.removeGroup(ch, action("release group ($reason)")) }
            log("wifi direct: released group ($reason)")
        }
    }

    /** Phones without AP+STA concurrency cannot share a hotspot and stay online. */
    fun staApConcurrencySupported(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
        runCatching {
            (context.getSystemService(Context.WIFI_SERVICE) as? WifiManager)
                ?.isStaApConcurrencySupported == true
        }.getOrDefault(false)

    fun permitted(): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            return granted(Manifest.permission.NEARBY_WIFI_DEVICES)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            if (!granted(Manifest.permission.ACCESS_FINE_LOCATION)) return false
            val lm = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
            return runCatching { lm?.isLocationEnabled == true }.getOrDefault(true)
        }
        return granted(Manifest.permission.ACCESS_FINE_LOCATION)
    }

    @Synchronized
    fun start(): Boolean {
        // A previous channel can die after the user rejects the system prompt.
        // Treat "running without a channel" as stopped so the next attempt can
        // open a fresh one instead of silently failing forever.
        if (running && channel != null) return true
        if (!supported()) {
            logLimited("start-unsupported") { "wifi direct: not supported" }
            return false
        }
        if (!enabled()) {
            logLimited("start-wifi-off") { "wifi direct: Wi-Fi is off" }
            return false
        }
        if (!permitted()) {
            logLimited("start-permission") { "wifi direct: permission or location services missing" }
            return false
        }
        if (!discoverable()) {
            logLimited("start-hidden") { "wifi direct: hidden" }
            return false
        }
        val m = manager ?: return false
        val ch = runCatching {
            m.initialize(context, Looper.getMainLooper()) {
                logLimited("channel-disconnected", 30_000L) { "wifi direct: channel disconnected" }
                // A dead channel must not look like a running transport: the
                // next dial would reuse it and fail without ever prompting.
                running = false
                published = false
                publishing = false
                setupRetryAt = 0L
                pendingGroup?.complete(null)
                pendingGroup = null
                groupInfo = null
                groupPeer = null
                groupPeerMac = null
                channel = null
            }
        }.onFailure {
            logLimited("channel-failed") {
                "wifi direct: channel failed (${it.javaClass.simpleName}: ${it.message})"
            }
        }.getOrNull() ?: run {
            logLimited("open-channel-failed") { "wifi direct: could not open channel" }
            return false
        }
        channel = ch
        groupInfo = null
        groupPeer = null
        groupPeerMac = null
        registerReceiver(m, ch)
        installServiceListeners(m, ch)
        running = true
        publishService(m, ch)
        logLimited("ready", 30_000L) { "wifi direct: ready" }
        return true
    }

    /** Hiding from nearby devices also stops P2P service discovery. */
    fun setDiscoverable(visible: Boolean) {
        if (visible) {
            if (!running) {
                start()
            } else {
                val m = manager ?: return
                val ch = channel ?: return
                publishService(m, ch)
            }
        } else {
            published = false
            val m = manager ?: return
            val ch = channel ?: return
            runCatching { m.clearLocalServices(ch, action("clear local services")) }
        }
    }

    private fun publishService(m: WifiP2pManager, ch: WifiP2pManager.Channel) {
        if (published || publishing) return
        // One request at a time. Each P2P API call can raise (and thereby
        // dismiss) the system interface-approval dialog, so a burst of calls
        // looks like the user refused and leaves P2P disabled.
        if (System.currentTimeMillis() < setupRetryAt) return
        val service = WifiP2pDnsSdServiceInfo.newInstance(
            localContactId,
            SERVICE_TYPE,
            mapOf("id" to localContactId, "name" to localDisplayName().take(32)),
        )
        publishing = true
        runCatching {
            m.addLocalService(
                ch,
                service,
                object : WifiP2pManager.ActionListener {
                    override fun onSuccess() {
                        publishing = false
                        setupRetryAt = 0L
                        if (discoverable()) {
                            published = true
                        } else {
                            published = false
                            runCatching {
                                m.clearLocalServices(ch, action("clear local services"))
                            }
                        }
                    }

                    override fun onFailure(reason: Int) {
                        publishing = false
                        published = false
                        // BUSY is normal while P2P starts; the search loop
                        // retries this call anyway.
                        if (reason != WifiP2pManager.BUSY) {
                            logLimited("publish-failed-$reason") {
                                "wifi direct: add local service failed ($reason)"
                            }
                            // The system declined to create the interface
                            // (usually a dismissed sharing-conflict dialog).
                            // Asking again immediately just reopens it.
                            setupRetryAt = System.currentTimeMillis() + SETUP_RETRY_MS
                        }
                    }
                },
            )
        }.onFailure {
            publishing = false
            logLimited("publish-threw") { "wifi direct: add local service failed (${it.message})" }
        }
    }

    fun stop() {
        if (!running && channel == null) return
        running = false
        published = false
        publishing = false
        // The radio was released deliberately (Wi-Fi off, settings change),
        // so the next start may ask the system again.
        setupRetryAt = 0L
        pendingGroup?.complete(null)
        pendingGroup = null
        groupInfo = null
        groupPeer = null
        groupPeerMac = null
        val m = manager
        val ch = channel
        if (m != null && ch != null) {
            serviceRequest?.let {
                runCatching { m.removeServiceRequest(ch, it, action("remove service request")) }
            }
            runCatching { m.clearLocalServices(ch, action("clear local services")) }
            runCatching { m.removeGroup(ch, action("remove group")) }
        }
        serviceRequest = null
        receiver?.let { runCatching { context.unregisterReceiver(it) } }
        receiver = null
        runCatching { ch?.close() }
        channel = null
        discovered.clear()
        names.clear()
        knownAddresses.clear()
    }

    /**
     * Looks for a peer that publishes [contactId] in its DNS-SD record. Some
     * builds never deliver DNS-SD answers, so the peer list is checked too:
     * the device name is only a hint and the Noise handshake still proves the
     * identity. The discovery window is deliberately short; callers fall back
     * to Bluetooth.
     */
    suspend fun findDevice(contactId: String, expectedName: String?, timeoutMs: Long): String? =
        withContext(Dispatchers.IO) {
            if (!running) return@withContext null
            val m = manager ?: return@withContext null
            val ch = channel ?: return@withContext null
            knownAddresses[contactId]?.let { return@withContext it }
            cachedDevice(contactId)?.let { return@withContext it }
            val deadline = System.currentTimeMillis() + timeoutMs
            // The first P2P call makes the system ask to create the interface
            // (and, on Samsung, to pause the "sharing" feature). That dialog
            // must be the only pending P2P request, so wait for its answer
            // here without issuing anything else.
            if (!published) {
                // A recent refusal is still cooling down. Do not put another
                // dialog in front of the user on every upgrade tick.
                if (System.currentTimeMillis() < setupRetryAt) return@withContext null
                publishService(m, ch)
                val approveUntil = minOf(deadline, System.currentTimeMillis() + SETUP_WAIT_MS)
                logLimited("waiting-approval", 5 * 60_000L) {
                    "wifi direct: waiting for system approval"
                }
                while (running && channel != null && !published &&
                    System.currentTimeMillis() < approveUntil &&
                    System.currentTimeMillis() >= setupRetryAt
                ) {
                    delay(250)
                }
                if (!published) {
                    if (System.currentTimeMillis() < setupRetryAt) {
                        logLimited("setup-backoff-$contactId", 5 * 60_000L) {
                            "wifi direct: setup not approved; backing off"
                        }
                    }
                    return@withContext null
                }
            }
            logLimited("search-$contactId") { "wifi direct: searching for $contactId" }
            val peers = java.util.concurrent.atomic.AtomicReference<WifiP2pDeviceList?>()
            // One discovery round per search. Peer polling is enough to see
            // the other phone arrive later; re-issuing discovery every second
            // used to recreate the interface and re-prompt.
            requestDiscovery(m, ch)
            // One discoverPeers run lasts for the whole window. Restarting it
            // every few seconds resets the scan, so a phone that appears a
            // moment later was never reported.
            m.discoverPeers(ch, action("discover peers"))
            var nextPeerPollAt = 0L
            val seen = LinkedHashSet<String>()
            while (running && channel != null && System.currentTimeMillis() < deadline) {
                val now = System.currentTimeMillis()
                if (now >= nextPeerPollAt) {
                    m.requestPeers(ch) { peers.set(it) }
                    nextPeerPollAt = now + 1_000
                }
                delay(250)
                cachedDevice(contactId)?.let { return@withContext it }
                // Samsung's DNS-SD service discovery often never answers,
                // but peer discovery does. The P2P device name is the phone
                // name, so use it as a hint; Noise still proves the identity.
                val devices = peers.get()?.deviceList.orEmpty()
                devices.forEach { device ->
                    device.deviceName?.takeIf { it.isNotBlank() }?.let(seen::add)
                }
                exactDevice(devices, contactId, expectedName)?.let { return@withContext it }
                uniqueModelMatch(devices, expectedName)?.let { return@withContext it }
            }
            if (seen.isNotEmpty()) {
                logLimited("nomatch-$contactId", 5 * 60_000L) {
                    "wifi direct: no match for $contactId among ${seen.joinToString(" | ")}"
                }
            }
            null
        }

    /**
     * The P2P device name is the phone's own name, while a contact alias can
     * be the model ("Galaxy A07" versus "Faizan's A07"). Prefer an exact or
     * substring match, then fall back to the model word shared by both.
     */
    private fun exactDevice(
        devices: Collection<WifiP2pDevice>,
        contactId: String,
        expectedName: String?,
    ): String? {
        val expected = expectedName?.trim()?.takeIf { it.isNotEmpty() }
        return devices.firstOrNull { device ->
            val name = device.deviceName?.trim()?.takeIf { it.isNotEmpty() }
                ?: return@firstOrNull false
            name.contains(contactId) ||
                (expected != null && (
                    name.equals(expected, ignoreCase = true) ||
                        name.contains(expected, ignoreCase = true) ||
                        expected.contains(name, ignoreCase = true)
                    ))
        }?.deviceAddress
    }

    /**
     * Two phones of the same model are indistinguishable by name, so only
     * accept the model match when it is unique. Noise still proves identity
     * after the group forms.
     */
    private fun uniqueModelMatch(
        devices: Collection<WifiP2pDevice>,
        expectedName: String?,
    ): String? {
        val model = modelToken(expectedName) ?: return null
        return devices
            .filter { modelToken(it.deviceName) == model }
            .singleOrNull()
            ?.deviceAddress
    }

    private fun modelToken(name: String?): String? = name
        ?.lowercase()
        ?.replace(Regex("[^a-z0-9]+"), " ")
        ?.trim()
        ?.substringAfterLast(' ')
        ?.takeIf { it.isNotEmpty() }

    /**
     * P2P device addresses can be randomised and a stale cached address makes
     * every later attempt fail instantly, so only trust a recent sighting.
     */
    private fun cachedDevice(contactId: String): String? {
        val now = System.currentTimeMillis()
        discovered.forEach { (address, service) ->
            if (now - service.atEpochMs > SERVICE_TTL_MS) {
                discovered.remove(address, service)
            }
        }
        return discovered.entries
            .firstOrNull { it.value.contactId == contactId }
            ?.key
    }

    private fun forgetDevice(contactId: String) {
        knownAddresses.remove(contactId)
        discovered.forEach { (address, service) ->
            if (service.contactId == contactId) discovered.remove(address, service)
        }
    }

    /**
     * Forms (or joins) a group with the discovered device. The returned info
     * tells the caller whether to wait for the peer's TCP connection (group
     * owner) or to dial the group owner.
     */
    suspend fun formGroup(
        contactId: String,
        deviceAddress: String,
        preferGroupOwner: Boolean,
        timeoutMs: Long,
    ): WifiP2pInfo? = withContext(Dispatchers.IO) {
        val m = manager ?: return@withContext null
        val ch = channel ?: return@withContext null
        if (!running) return@withContext null
        groupLock.withLock {
            groupInfo?.takeIf { it.groupFormed && groupPeer == contactId }?.let {
                return@withContext it
            }
            // The other side may already be forming the group. Join it instead
            // of issuing a second connect request that the framework rejects.
            val alreadyFormed = requestGroup(m, ch, 1_500)
            if (alreadyFormed != null && (groupPeer == null || groupPeer == contactId)) {
                groupInfo = alreadyFormed
                groupPeer = contactId
                return@withContext alreadyFormed
            }
            if (groupInfo?.groupFormed == true) {
                // A group for a different peer cannot be shared. Give its
                // owner a moment to finish a stream open, then replace it.
                delay(1_000)
                groupInfo?.takeIf { it.groupFormed && groupPeer == contactId }?.let {
                    return@withContext it
                }
                runCatching { m.removeGroup(ch, action("replace group")) }
                groupInfo = null
                groupPeer = null
                groupPeerMac = null
            }
            val config = groupConfig(deviceAddress, preferGroupOwner)
            val waiter = CompletableDeferred<WifiP2pInfo?>()
            pendingGroup = waiter
            groupPeer = contactId
            log(
                "wifi direct: forming group with $deviceAddress " +
                    "(group owner preferred=$preferGroupOwner)",
            )
            try {
                m.connect(ch, config, object : WifiP2pManager.ActionListener {
                    override fun onSuccess() = Unit

                    override fun onFailure(reason: Int) {
                        if (reason != WifiP2pManager.BUSY) {
                            log("wifi direct: connect failed ($reason)")
                            forgetDevice(contactId)
                            waiter.complete(null)
                        }
                    }
                })
            } catch (error: Exception) {
                log("wifi direct: connect failed (${error.message})")
                waiter.complete(null)
            }
            val info = withTimeoutOrNull(timeoutMs) { waiter.await() }
            pendingGroup = null
            if (info == null) {
                groupPeer = null
                forgetDevice(contactId)
                // Leave the P2P state machine clean. A failed negotiation can
                // otherwise sit in GroupNegotiation for minutes and silently
                // reject every later attempt.
                runCatching { m.cancelConnect(ch, action("cancel connect")) }
                runCatching { m.removeGroup(ch, action("reset group")) }
                log("wifi direct: group did not form")
            } else {
                groupInfo = info
                groupPeerMac = deviceAddress
            }
            info
        }
    }

    /**
     * Prefers a 5 GHz (or 6 GHz when the phone reports it) group so the data
     * path avoids the crowded 2.4 GHz band. Anything older, or a phone without
     * that band, keeps the framework's automatic choice.
     */
    private fun groupConfig(deviceAddress: String, preferGroupOwner: Boolean): WifiP2pConfig {
        val intent = if (preferGroupOwner) 15 else 0
        val wifi = context.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && wifi != null) {
            val band = when {
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA &&
                    runCatching { wifi.is6GHzBandSupported }.getOrDefault(false) ->
                    WifiP2pConfig.GROUP_OWNER_BAND_6GHZ
                runCatching { wifi.is5GHzBandSupported }.getOrDefault(false) ->
                    WifiP2pConfig.GROUP_OWNER_BAND_5GHZ
                else -> WifiP2pConfig.GROUP_OWNER_BAND_AUTO
            }
            if (band != WifiP2pConfig.GROUP_OWNER_BAND_AUTO) {
                runCatching {
                    val config = WifiP2pConfig.Builder()
                        .setDeviceAddress(MacAddress.fromString(deviceAddress))
                        .setGroupOperatingBand(band)
                        .build()
                    config.groupOwnerIntent = intent
                    return config
                }.onFailure {
                    log("wifi direct: band preference ignored (${it.message})")
                }
            }
        }
        return WifiP2pConfig().apply {
            this.deviceAddress = deviceAddress
            groupOwnerIntent = intent
        }
    }

    private suspend fun requestGroup(
        m: WifiP2pManager,
        ch: WifiP2pManager.Channel,
        timeoutMs: Long,
    ): WifiP2pInfo? {
        val result = CompletableDeferred<WifiP2pInfo?>()
        runCatching {
            m.requestConnectionInfo(ch) { info -> result.complete(info) }
        }.onFailure { result.complete(null) }
        return withTimeoutOrNull(timeoutMs) { result.await() }?.takeIf { it.groupFormed }
    }

    private fun installServiceListeners(m: WifiP2pManager, ch: WifiP2pManager.Channel) {
        m.setDnsSdResponseListeners(
            ch,
            { instanceName, registrationType, _ ->
                // The general request only tells us a service exists. Ask for
                // that instance explicitly so the TXT record arrives.
                if (!instanceName.isNullOrEmpty()) {
                    runCatching {
                        val type = registrationType ?: SERVICE_TYPE
                        m.addServiceRequest(
                            ch,
                            WifiP2pDnsSdServiceRequest.newInstance(instanceName, type),
                            action("add instance request"),
                        )
                        m.discoverServices(ch, action("discover services"))
                    }
                }
            },
            { _, txt, srcDevice ->
                val id = txt?.get("id") ?: return@setDnsSdResponseListeners
                if (id == localContactId) return@setDnsSdResponseListeners
                val address = srcDevice?.deviceAddress ?: return@setDnsSdResponseListeners
                val previous = discovered.put(
                    address,
                    PeerService(id, System.currentTimeMillis()),
                )
                if (previous?.contactId != id) {
                    val name = txt["name"] ?: srcDevice.deviceName ?: id
                    names[address] = name
                    log("wifi direct: saw $name")
                }
            },
        )
    }

    private fun requestDiscovery(m: WifiP2pManager, ch: WifiP2pManager.Channel) {
        if (serviceRequest == null) {
            val request = WifiP2pDnsSdServiceRequest.newInstance(SERVICE_TYPE)
            m.addServiceRequest(ch, request, action("add service request"))
            serviceRequest = request
        }
        m.discoverServices(
            ch,
            object : WifiP2pManager.ActionListener {
                override fun onSuccess() = Unit

                override fun onFailure(reason: Int) {
                    // Some Samsung builds always answer ERROR here. Peer
                    // discovery still works, so report it at most every few
                    // minutes instead of on every search loop retry.
                    logLimited("service-discovery-$reason", 5 * 60_000L) {
                        "wifi direct: service discovery failed ($reason)"
                    }
                }
            },
        )
    }

    private fun registerReceiver(m: WifiP2pManager, ch: WifiP2pManager.Channel) {
        val listener = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                when (intent.action) {
                    WifiP2pManager.WIFI_P2P_STATE_CHANGED_ACTION -> {
                        val state = intent.getIntExtra(WifiP2pManager.EXTRA_WIFI_STATE, -1)
                        if (state != WifiP2pManager.WIFI_P2P_STATE_ENABLED) {
                            groupInfo = null
                            groupPeer = null
                            pendingGroup?.complete(null)
                        }
                    }
                    WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION -> {
                        @Suppress("DEPRECATION")
                        val connected = intent
                            .getParcelableExtra<NetworkInfo>(WifiP2pManager.EXTRA_NETWORK_INFO)
                            ?.isConnected == true
                        if (connected) {
                            m.requestConnectionInfo(ch) { info ->
                                if (info != null) {
                                    groupInfo = info
                                    pendingGroup?.complete(info)
                                }
                            }
                            // As group owner there is no connect() call, so the
                            // client's MAC only comes from the group record.
                            m.requestGroupInfo(ch) { group ->
                                group?.clientList?.firstOrNull()?.deviceAddress?.let {
                                    groupPeerMac = it
                                }
                            }
                        } else if (groupInfo != null) {
                            // A disconnect only cancels a wait if a group was
                            // actually up. The framework also broadcasts
                            // "disconnected" just before a new group forms,
                            // which used to abort the wait immediately.
                            groupInfo = null
                            groupPeer = null
                            pendingGroup?.complete(null)
                        }
                    }
                    WifiP2pManager.WIFI_P2P_THIS_DEVICE_CHANGED_ACTION -> Unit
                }
            }
        }
        val filter = IntentFilter().apply {
            addAction(WifiP2pManager.WIFI_P2P_STATE_CHANGED_ACTION)
            addAction(WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION)
            addAction(WifiP2pManager.WIFI_P2P_THIS_DEVICE_CHANGED_ACTION)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.registerReceiver(listener, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("UnspecifiedRegisterReceiverFlag")
            context.registerReceiver(listener, filter)
        }
        receiver = listener
    }

    private fun granted(permission: String): Boolean =
        context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

    private fun action(label: String) = object : WifiP2pManager.ActionListener {
        override fun onSuccess() = Unit

        override fun onFailure(reason: Int) {
            if (reason != WifiP2pManager.BUSY) {
                logLimited("action-$label-$reason") { "wifi direct: $label failed ($reason)" }
            }
        }
    }

    companion object {
        private const val SERVICE_TYPE = "_mithaq._tcp"
        private const val SERVICE_TTL_MS = 3 * 60 * 1_000L
        /** How long a search waits for the user to answer the setup dialog. */
        private const val SETUP_WAIT_MS = 20_000L
        /** Quiet period after the system refuses to create the interface. */
        private const val SETUP_RETRY_MS = 60_000L

        /**
         * Android normally gives the P2P interface an address in this subnet.
         * The interface check below also catches OEMs that use another range.
         */
        fun isP2pRemote(host: String): Boolean {
            if (host.startsWith("192.168.49.")) return true
            // A link-local IPv6 answer carries the interface that received it
            // ("fe80::…%p2p-wlan0-0"). That is a P2P path even though the
            // address family and subnet checks below only understand IPv4.
            if (host.contains("%p2p", ignoreCase = true)) return true
            val target = runCatching { InetAddress.getByName(host) }.getOrNull()
                ?: return false
            if (target is java.net.Inet6Address) {
                val scope = target.scopedInterface ?: target.scopeId
                return when (scope) {
                    is NetworkInterface -> scope.name.startsWith("p2p", ignoreCase = true)
                    is String -> scope.startsWith("p2p", ignoreCase = true)
                    is Int -> runCatching { NetworkInterface.getByIndex(scope) }
                        .getOrNull()
                        ?.name
                        ?.startsWith("p2p", ignoreCase = true) == true
                    else -> false
                }
            }
            val remote = target.address
            if (remote.size != 4) return false
            val interfaces = runCatching {
                NetworkInterface.getNetworkInterfaces().toList()
            }.getOrDefault(emptyList())
            for (network in interfaces) {
                if (!network.isUp) continue
                if (!network.name.startsWith("p2p", ignoreCase = true)) continue
                for (address in network.interfaceAddresses) {
                    val local = address.address.address
                    if (local.size != 4) continue
                    if (sameSubnet(local, remote, address.networkPrefixLength.toInt())) {
                        return true
                    }
                }
            }
            return false
        }

        private fun sameSubnet(local: ByteArray, remote: ByteArray, prefix: Int): Boolean {
            var bits = prefix.coerceIn(0, 32)
            var index = 0
            while (bits >= 8) {
                if (local[index] != remote[index]) return false
                index++
                bits -= 8
            }
            if (bits == 0) return true
            val mask = (0xff shl (8 - bits)) and 0xff
            return (local[index].toInt() and mask) == (remote[index].toInt() and mask)
        }
    }
}
