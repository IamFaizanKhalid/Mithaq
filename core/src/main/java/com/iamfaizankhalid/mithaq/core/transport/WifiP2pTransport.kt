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
    private var discoverFailureLogged = false

    @Volatile
    private var published = false

    @Volatile
    private var publishing = false

    private val groupLock = Mutex()
    private val discovered = ConcurrentHashMap<String, PeerService>()
    private val names = ConcurrentHashMap<String, String>()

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

    fun isRunning(): Boolean = running

    /** MAC of the peer in the current group, when one is formed. */
    fun peerMac(): String? = groupPeerMac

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
    fun start() {
        if (running) return
        if (!supported()) {
            log("wifi direct: not supported")
            return
        }
        if (!enabled()) {
            log("wifi direct: Wi-Fi is off")
            return
        }
        if (!permitted()) {
            log("wifi direct: permission or location services missing")
            return
        }
        if (!discoverable()) {
            log("wifi direct: hidden")
            return
        }
        val m = manager ?: return
        val ch = runCatching {
            m.initialize(context, Looper.getMainLooper()) {
                log("wifi direct: channel disconnected")
            }
        }.onFailure {
            log("wifi direct: channel failed (${it.javaClass.simpleName}: ${it.message})")
        }.getOrNull() ?: run {
            log("wifi direct: could not open channel")
            return
        }
        channel = ch
        groupInfo = null
        groupPeer = null
        groupPeerMac = null
        registerReceiver(m, ch)
        installServiceListeners(m, ch)
        running = true
        publishService(m, ch)
        log("wifi direct: ready")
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
                            log("wifi direct: add local service failed ($reason)")
                        }
                    }
                },
            )
        }.onFailure {
            publishing = false
            log("wifi direct: add local service failed (${it.message})")
        }
    }

    fun stop() {
        if (!running && channel == null) return
        running = false
        published = false
        publishing = false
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
            cachedDevice(contactId)?.let { return@withContext it }
            log("wifi direct: searching for $contactId")
            discoverFailureLogged = false
            val peers = java.util.concurrent.atomic.AtomicReference<WifiP2pDeviceList?>()
            m.discoverPeers(ch, action("discover peers"))
            val deadline = System.currentTimeMillis() + timeoutMs
            var nextDiscoverAt = 0L
            while (running && System.currentTimeMillis() < deadline) {
                val now = System.currentTimeMillis()
                if (now >= nextDiscoverAt) {
                    // addLocalService can answer BUSY while P2P is still
                    // starting; retry it instead of staying invisible.
                    publishService(m, ch)
                    requestDiscovery(m, ch)
                    m.requestPeers(ch) { peers.set(it) }
                    nextDiscoverAt = now + 1_000
                }
                delay(250)
                cachedDevice(contactId)?.let { return@withContext it }
                // Samsung's DNS-SD service discovery often never answers,
                // but peer discovery does. The P2P device name is the phone
                // name, so use it as a hint; Noise still proves the identity.
                peers.get()?.deviceList?.firstOrNull { device ->
                    val name = device.deviceName ?: return@firstOrNull false
                    name.contains(contactId) ||
                        (expectedName != null && name.equals(expectedName, ignoreCase = true))
                }?.deviceAddress?.let { return@withContext it }
            }
            null
        }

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
                override fun onSuccess() {
                    discoverFailureLogged = false
                }

                override fun onFailure(reason: Int) {
                    // Some Samsung builds always answer ERROR here. Peer
                    // discovery still works, so report it once, not every
                    // retry of the search loop.
                    if (!discoverFailureLogged) {
                        discoverFailureLogged = true
                        log("wifi direct: service discovery failed ($reason)")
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
            if (reason != WifiP2pManager.BUSY) log("wifi direct: $label failed ($reason)")
        }
    }

    companion object {
        private const val SERVICE_TYPE = "_mithaq._tcp"
        private const val SERVICE_TTL_MS = 3 * 60 * 1_000L

        /**
         * Android normally gives the P2P interface an address in this subnet.
         * The interface check below also catches OEMs that use another range.
         */
        fun isP2pRemote(host: String): Boolean {
            if (host.startsWith("192.168.49.")) return true
            val target = runCatching { InetAddress.getByName(host) }.getOrNull()
                ?: return false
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
