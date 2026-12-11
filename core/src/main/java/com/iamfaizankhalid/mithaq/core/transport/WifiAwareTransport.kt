package com.iamfaizankhalid.mithaq.core.transport

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.LocationManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.aware.AttachCallback
import android.net.wifi.aware.DiscoverySession
import android.net.wifi.aware.DiscoverySessionCallback
import android.net.wifi.aware.PeerHandle
import android.net.wifi.aware.PublishConfig
import android.net.wifi.aware.PublishDiscoverySession
import android.net.wifi.aware.SubscribeConfig
import android.net.wifi.aware.SubscribeDiscoverySession
import android.net.wifi.aware.WifiAwareManager
import android.net.wifi.aware.WifiAwareNetworkInfo
import android.net.wifi.aware.WifiAwareNetworkSpecifier
import android.net.wifi.aware.WifiAwareSession
import android.os.Build
import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.net.InetSocketAddress
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.resume

/**
 * Wi-Fi Aware (NAN) nearby transport.
 *
 * NAN needs no shared access point and no Wi-Fi Direct group, and it does not
 * show a system invitation. Peers publish their ContactID and TCP port, then
 * create a NAN data path with a passphrase both sides derive from the two
 * contact ids. Once the path exists it is an ordinary IPv6 TCP connection, so
 * the Noise handshake and stream layer stay unchanged.
 *
 * NAN is optional: if the chip, permission or Wi-Fi radio is missing the
 * transport simply reports not running and the engine keeps using LAN,
 * Bluetooth, Wi-Fi Direct and Iroh.
 */
class WifiAwareTransport(
    context: Context,
    private val localContactId: String,
    private val localDisplayName: () -> String,
    private val localPort: () -> Int,
    private val discoverable: () -> Boolean,
    private val log: (String) -> Unit,
) {
    private val appContext = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val manager = appContext.getSystemService(Context.WIFI_AWARE_SERVICE) as? WifiAwareManager
    private val connectivity = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager

    @Volatile private var running = false
    @Volatile private var session: WifiAwareSession? = null
    @Volatile private var publishSession: PublishDiscoverySession? = null
    @Volatile private var subscribeSession: SubscribeDiscoverySession? = null

    internal data class NanPeer(
        val info: NanPeerInfo,
        val handle: PeerHandle,
        val session: DiscoverySession,
        val atEpochMs: Long,
    )

    private data class NanPath(
        val network: Network,
        val callback: ConnectivityManager.NetworkCallback,
    )
    private val peers = ConcurrentHashMap<String, NanPeer>()
    private val heldPaths = ConcurrentHashMap<Network, ConnectivityManager.NetworkCallback>()
    private val attachLock = Any()

    fun supported(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
        manager != null &&
        appContext.packageManager.hasSystemFeature(PackageManager.FEATURE_WIFI_AWARE)

    fun enabled(): Boolean = runCatching {
        (appContext.getSystemService(Context.WIFI_SERVICE) as? android.net.wifi.WifiManager)
            ?.isWifiEnabled == true
    }.getOrDefault(false)

    fun permitted(): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            return granted(Manifest.permission.NEARBY_WIFI_DEVICES)
        }
        if (!granted(Manifest.permission.ACCESS_FINE_LOCATION)) return false
        val location = appContext.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
        return runCatching { location?.isLocationEnabled == true }.getOrDefault(true)
    }

    fun isRunning(): Boolean = running

    fun peerCount(): Int = synchronized(peers) {
        val now = System.currentTimeMillis()
        peers.values.count { now - it.atEpochMs <= PEER_TTL_MS }
    }

    @Synchronized
    fun start() {
        if (running) return
        if (!supported()) {
            log("wifi aware: not supported")
            return
        }
        if (!enabled()) {
            log("wifi aware: Wi-Fi is off")
            return
        }
        if (!permitted()) {
            log("wifi aware: nearby Wi-Fi permission missing")
            return
        }
        if (!discoverable()) {
            log("wifi aware: hidden")
            return
        }
        val m = manager ?: return
        running = true
        val callback = object : AttachCallback() {
            override fun onAttached(aware: WifiAwareSession) {
                if (!running) {
                    runCatching { aware.close() }
                    return
                }
                session = aware
                publish(aware)
                subscribe(aware)
                log("wifi aware: ready")
            }

            override fun onAttachFailed() {
                running = false
                session = null
                log("wifi aware: could not attach")
            }
        }
        val attached = runCatching { m.attach(callback, main) }.isSuccess
        if (!attached) {
            running = false
            log("wifi aware: attach is unavailable")
        }
    }

    /** Hiding from nearby devices stops publishing and subscribing. */
    fun setDiscoverable(visible: Boolean) {
        if (!visible) {
            stopDiscovery()
        } else if (!running) {
            start()
        } else {
            val aware = session ?: return
            publish(aware)
            subscribe(aware)
        }
    }

    fun stop() {
        running = false
        stopDiscovery()
        heldPaths.keys.toList().forEach { releasePath(it) }
        runCatching { session?.close() }
        session = null
        peers.clear()
    }

    private fun stopDiscovery() {
        runCatching { publishSession?.close() }
        runCatching { subscribeSession?.close() }
        publishSession = null
        subscribeSession = null
    }

    private fun publish(aware: WifiAwareSession) {
        if (publishSession != null) return
        val bytes = NanCodec.advertise(
            NanPeerInfo(localContactId, localPort().takeIf { it in 1..65535 } ?: 0, localDisplayName()),
        )
        val config = PublishConfig.Builder()
            .setServiceName(SERVICE_NAME)
            .setServiceSpecificInfo(bytes)
            .build()
        val listener = object : DiscoverySessionCallback() {
            override fun onPublishStarted(started: PublishDiscoverySession) {
                publishSession = started
                log("wifi aware: publishing")
            }

            override fun onSessionConfigFailed() {
                publishSession = null
                log("wifi aware: publish failed")
            }

            override fun onServiceDiscovered(
                peerHandle: PeerHandle,
                serviceSpecificInfo: ByteArray?,
                matchFilter: List<ByteArray>?,
            ) {
                remember(peerHandle, serviceSpecificInfo, publishSession)
            }

            override fun onMessageReceived(peerHandle: PeerHandle, message: ByteArray?) {
                respond(message, publishSession)
            }
        }
        runCatching { aware.publish(config, listener, main) }
            .onFailure { log("wifi aware: publish unavailable (${it.message})") }
    }

    private fun subscribe(aware: WifiAwareSession) {
        if (subscribeSession != null) return
        val config = SubscribeConfig.Builder()
            .setServiceName(SERVICE_NAME)
            .build()
        val listener = object : DiscoverySessionCallback() {
            override fun onSubscribeStarted(started: SubscribeDiscoverySession) {
                subscribeSession = started
                log("wifi aware: searching")
            }

            override fun onSessionConfigFailed() {
                subscribeSession = null
                log("wifi aware: search failed")
            }

            override fun onServiceDiscovered(
                peerHandle: PeerHandle,
                serviceSpecificInfo: ByteArray?,
                matchFilter: List<ByteArray>?,
            ) {
                remember(peerHandle, serviceSpecificInfo, subscribeSession)
            }

            override fun onMessageReceived(peerHandle: PeerHandle, message: ByteArray?) {
                respond(message, subscribeSession)
            }
        }
        runCatching { aware.subscribe(config, listener, main) }
            .onFailure { log("wifi aware: search unavailable (${it.message})") }
    }

    private fun remember(handle: PeerHandle, bytes: ByteArray?, active: DiscoverySession?) {
        val info = NanCodec.parseAdvertise(bytes) ?: return
        if (info.contactId == localContactId) return
        val discovery = active ?: return
        val previous = peers.put(
            info.contactId,
            NanPeer(info, handle, discovery, System.currentTimeMillis()),
        )
        if (previous == null) log("wifi aware: saw ${info.name}")
    }

    /**
     * The dialing side asks the other side to create the responder half of the
     * data path. Its own requestNetwork below would otherwise wait for a path
     * nobody accepted.
     */
    private fun respond(bytes: ByteArray?, active: DiscoverySession?) {
        val request = NanCodec.parseDialMessage(bytes) ?: return
        if (request.contactId == localContactId) return
        // A data path is accepted by the publisher. The subscriber that sent
        // the dial message is the initiator and dials our TCP port next.
        val publish = active as? PublishDiscoverySession ?: return
        val psk = runCatching {
            NanPsk.derive(localContactId, request.contactId)
        }.getOrNull() ?: return
        scope.launch {
            runCatching {
                val path = requestResponderPath(
                    publish,
                    psk,
                    RESPONDER_WAIT_MS,
                ) ?: return@runCatching
                hold(path, RESPONDER_HOLD_MS)
                log("wifi aware: accepted data path for ${request.contactId.take(6)}")
            }.onFailure {
                log("wifi aware: responder path failed (${it.message})")
            }
        }
    }

    /** Waits briefly for a fresh sighting of [contactId]. */
    internal suspend fun discover(
        contactId: String,
        expectedName: String?,
        timeoutMs: Long,
    ): NanPeer? = withContext(Dispatchers.IO) {
        if (!running) return@withContext null
        val deadline = System.currentTimeMillis() + timeoutMs
        while (running && System.currentTimeMillis() < deadline) {
            val now = System.currentTimeMillis()
            val peer = peers[contactId]?.takeIf { now - it.atEpochMs <= PEER_TTL_MS }
            if (peer != null) return@withContext peer
            delay(250)
        }
        null
    }

    /**
     * Creates the initiator half of the data path and dials the peer's TCP
     * port over the NAN network. Returns null rather than throwing so the
     * engine can move on to Wi-Fi Direct or Bluetooth.
     */
    internal suspend fun dial(peer: NanPeer, timeoutMs: Long): DuplexChannel? = withContext(Dispatchers.IO) {
        val psk = runCatching {
            NanPsk.derive(localContactId, peer.info.contactId)
        }.getOrNull() ?: return@withContext null
        runCatching {
            peer.session.sendMessage(peer.handle, MESSAGE_ID, NanCodec.dialMessage(
                localContactId,
                localPort().coerceIn(1, 65535),
            ))
        }
        val path = requestInitiatorPath(
            peer.session,
            peer.handle,
            psk,
            timeoutMs,
        ) ?: return@withContext null
        val address = runCatching { peerAddress(path.network) }.getOrNull()
        if (address == null) {
            releasePath(path.network)
            return@withContext null
        }
        val socket = runCatching {
            val socket = path.network.socketFactory.createSocket()
            socket.tcpNoDelay = true
            socket.soTimeout = HANDSHAKE_TIMEOUT_MS
            socket.connect(InetSocketAddress(address, peer.info.port), DIAL_TIMEOUT_MS)
            socket
        }.getOrNull()
        if (socket == null) {
            releasePath(path.network)
            return@withContext null
        }
        hold(path, PATH_HOLD_MS)
        log("wifi aware: connected to ${peer.info.name}")
        TcpChannel(socket)
    }

    /** The subscriber's half of the data path, keyed by the discovered peer. */
    private suspend fun requestInitiatorPath(
        discovery: DiscoverySession,
        handle: PeerHandle,
        psk: String,
        timeoutMs: Long,
    ): NanPath? = withTimeoutOrNull(timeoutMs) {
        val specifier = WifiAwareNetworkSpecifier.Builder(discovery, handle)
            .setPskPassphrase(psk)
            .build()
        requestNetwork(specifier)
    }

    /**
     * The publisher's half. The framework matches it with the subscriber's
     * pending request through the shared passphrase, so no peer handle or
     * port is part of this specifier.
     */
    private suspend fun requestResponderPath(
        publish: PublishDiscoverySession,
        psk: String,
        timeoutMs: Long,
    ): NanPath? = withTimeoutOrNull(timeoutMs) {
        val specifier = WifiAwareNetworkSpecifier.Builder(publish)
            .setPskPassphrase(psk)
            .build()
        requestNetwork(specifier)
    }

    private suspend fun requestNetwork(
        specifier: WifiAwareNetworkSpecifier,
    ): NanPath? = suspendCancellableCoroutine { continuation ->
        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI_AWARE)
            .setNetworkSpecifier(specifier)
            .build()
        lateinit var callback: ConnectivityManager.NetworkCallback
        callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                if (continuation.isActive) continuation.resume(NanPath(network, callback))
            }

            override fun onUnavailable() {
                if (continuation.isActive) continuation.resume(null)
            }
        }
        val accepted = runCatching {
            connectivity?.requestNetwork(request, callback, main)
            true
        }.getOrDefault(false)
        if (!accepted) {
            if (continuation.isActive) continuation.resume(null)
            return@suspendCancellableCoroutine
        }
        continuation.invokeOnCancellation {
            runCatching { connectivity?.unregisterNetworkCallback(callback) }
        }
    }

    private fun hold(path: NanPath, keepMs: Long) {
        heldPaths[path.network] = path.callback
        main.postDelayed({ releasePath(path.network) }, keepMs)
    }

    /** The peer's NAN IPv6 address reported by the network capabilities. */
    @Suppress("DEPRECATION")
    private fun peerAddress(network: Network): java.net.Inet6Address? {
        val caps = connectivity?.getNetworkCapabilities(network) ?: return null
        return (caps.transportInfo as? WifiAwareNetworkInfo)?.peerIpv6Addr
    }

    private fun releasePath(network: Network) {
        val callback = heldPaths.remove(network) ?: return
        runCatching { connectivity?.unregisterNetworkCallback(callback) }
    }

    private fun granted(permission: String): Boolean =
        appContext.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

    private companion object {
        const val SERVICE_NAME = "_mithaq._tcp"
        const val MESSAGE_ID = 1
        const val PEER_TTL_MS = 2 * 60 * 1_000L
        const val RESPONDER_WAIT_MS = 8_000L
        const val RESPONDER_HOLD_MS = 2 * 60 * 1_000L
        const val PATH_HOLD_MS = 10 * 60 * 1_000L
        const val DIAL_TIMEOUT_MS = 8_000
        const val HANDSHAKE_TIMEOUT_MS = 10_000
    }
}
