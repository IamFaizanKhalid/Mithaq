package com.iamfaizankhalid.mithaq.core.net

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.SoftApConfiguration
import android.net.wifi.WifiManager
import android.net.wifi.WifiNetworkSpecifier
import android.os.Build
import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.net.Inet4Address
import java.net.NetworkInterface
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** The SSID and optional passphrase of a hotspot this device is sharing. */
data class HotspotCredentials(val ssid: String, val password: String?)

/**
 * A local-only Wi-Fi hotspot used when two devices have no shared network.
 *
 * The host starts Android's local-only hotspot, which never touches the
 * internet. The guest joins it without the system's network picker, the
 * process is bound to that network so the ordinary TCP dial reaches the host,
 * and the normal Mithaq handshake runs unchanged.
 */
class LocalHotspot(
    context: Context,
    private val log: (String) -> Unit,
) {
    private val appContext = context.applicationContext
    private val wifi = appContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
    private val connectivity =
        appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
    private val main = Handler(Looper.getMainLooper())

    @Volatile
    private var reservation: WifiManager.LocalOnlyHotspotReservation? = null

    @Volatile
    private var joinedNetwork: Network? = null
    private var joinCallback: ConnectivityManager.NetworkCallback? = null
    private var releaseJob: Runnable? = null

    @Volatile
    private var sharing = false

    /**
     * Called before starting and once more if Android reports
     * ERROR_INCOMPATIBLE_MODE. An existing Wi-Fi Direct group is the usual
     * reason the radio refuses a hotspot, so the engine releases its own
     * recorded group here and waits for the framework to confirm.
     */
    @Volatile
    var releaseWifiDirect: (suspend () -> Unit)? = null

    private sealed interface Outcome {
        data class Started(val credentials: HotspotCredentials) : Outcome
        data object Conflict : Outcome
        data class Failed(val message: String) : Outcome
    }

    fun supported(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && wifi != null

    /** True when the phone can stay on Wi-Fi while sharing a hotspot. */
    fun staApConcurrencySupported(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
        runCatching { wifi?.isStaApConcurrencySupported == true }.getOrDefault(false)

    fun isSharing(): Boolean = sharing

    /** Starts the hotspot and waits for the credentials Android generated. */
    suspend fun start(timeoutMs: Long = 20_000): HotspotCredentials {
        if (!supported()) throw IllegalStateException("This phone cannot share a hotspot")
        if (wifi?.isWifiEnabled != true) {
            throw IllegalStateException("Turn on Wi-Fi to share a hotspot")
        }
        if (sharing) {
            return current ?: throw IllegalStateException("The hotspot is still starting")
        }
        // Wi-Fi Direct and a local-only hotspot compete for the same radio on
        // phones without AP+STA concurrency. Clear a group before asking.
        releaseWifiDirect?.invoke()
        var started: HotspotCredentials? = null
        withTimeoutOrNull(timeoutMs) {
            var retried = false
            while (true) {
                when (val outcome = startOnce()) {
                    is Outcome.Started -> {
                        started = outcome.credentials
                        return@withTimeoutOrNull
                    }
                    Outcome.Conflict -> {
                        if (retried) {
                            throw IllegalStateException(
                                failureText(
                                    WifiManager.LocalOnlyHotspotCallback.ERROR_INCOMPATIBLE_MODE,
                                ),
                            )
                        }
                        retried = true
                        releaseWifiDirect?.invoke()
                        log("hotspot: Wi-Fi was busy, released Wi-Fi Direct and retrying")
                    }
                    is Outcome.Failed -> throw IllegalStateException(outcome.message)
                }
            }
        }
        val credentials = started ?: throw IllegalStateException("The hotspot did not start in time")
        log("hotspot: sharing ${credentials.ssid}")
        return credentials
    }

    /** One LocalOnlyHotspot request; the caller decides whether to retry a conflict. */
    private suspend fun startOnce(): Outcome = suspendCancellableCoroutine { continuation ->
        val callback = object : WifiManager.LocalOnlyHotspotCallback() {
            override fun onStarted(active: WifiManager.LocalOnlyHotspotReservation) {
                val credentials = credentialsOf(active)
                if (credentials == null) {
                    runCatching { active.close() }
                    sharing = false
                    reservation = null
                    if (continuation.isActive) {
                        continuation.resumeWithException(
                            IllegalStateException("This phone did not report hotspot details"),
                        )
                    }
                    return
                }
                reservation = active
                sharing = true
                if (continuation.isActive) continuation.resume(Outcome.Started(credentials))
            }

            override fun onFailed(reason: Int) {
                sharing = false
                reservation = null
                if (!continuation.isActive) return
                if (reason == WifiManager.LocalOnlyHotspotCallback.ERROR_INCOMPATIBLE_MODE) {
                    continuation.resume(Outcome.Conflict)
                } else {
                    continuation.resume(Outcome.Failed(failureText(reason)))
                }
            }

            override fun onStopped() {
                sharing = false
                reservation = null
            }
        }
        val accepted = runCatching {
            wifi?.startLocalOnlyHotspot(callback, main)
        }.getOrNull()
        if (accepted == null && continuation.isActive) {
            continuation.resume(Outcome.Failed("This phone cannot share a hotspot"))
        }
    }

    /** The most recent credentials, or null while nothing is being shared. */
    val current: HotspotCredentials?
        get() {
            val active = reservation ?: return null
            return credentialsOf(active)
        }

    /** The AP-side IPv4 address the guest can dial, when it can be found. */
    fun hostAddress(exclude: Set<String> = emptySet()): String? = runCatching {
        NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
            .filter { it.isUp && !it.isLoopback }
            .filter { network ->
                val name = network.name.lowercase()
                name.contains("ap") || name.contains("wlan") || name.contains("softap")
            }
            .flatMap { it.inetAddresses.toList() }
            .filterIsInstance<Inet4Address>()
            .filter { it.isSiteLocalAddress && !it.isLoopbackAddress }
            .mapNotNull { it.hostAddress }
            .filterNot { it in exclude }
            .sortedByDescending { it.endsWith(".1") }
            .firstOrNull()
    }.getOrNull()

    /** Local addresses that exist before sharing starts, so the AP one stands out. */
    fun stationAddresses(): Set<String> = runCatching {
        NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
            .filter { it.isUp && !it.isLoopback }
            .flatMap { it.inetAddresses.toList() }
            .filterIsInstance<Inet4Address>()
            .filter { it.isSiteLocalAddress }
            .mapNotNull { it.hostAddress }
            .toSet()
    }.getOrDefault(emptySet())

    /**
     * Joins a hotspot and keeps the process on it long enough for the
     * connection to open. Returns false when Android refuses or times out.
     */
    suspend fun join(ssid: String, password: String?, timeoutMs: Long = 25_000): Boolean =
        withContext(Dispatchers.IO) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return@withContext false
            if (wifi?.isWifiEnabled != true) {
                log("hotspot: Wi-Fi is off")
                return@withContext false
            }
            val manager = connectivity ?: return@withContext false
            releaseJoin()
            val specifier = runCatching {
                WifiNetworkSpecifier.Builder().apply {
                    setSsid(ssid)
                    // With no passphrase the specifier asks for an open
                    // network, which is what a local-only hotspot uses.
                    if (!password.isNullOrEmpty()) setWpa2Passphrase(password)
                }.build()
            }.getOrNull() ?: return@withContext false
            val request = NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .setNetworkSpecifier(specifier)
                .build()
            val available = CompletableDeferred<Network?>()
            val claimed = AtomicBoolean(false)
            val callback = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    if (claimed.compareAndSet(false, true)) available.complete(network)
                }

                override fun onUnavailable() {
                    if (claimed.compareAndSet(false, true)) available.complete(null)
                }

                override fun onLost(network: Network) {
                    if (joinedNetwork == network) joinedNetwork = null
                }
            }
            val requested = runCatching {
                manager.requestNetwork(request, callback, main)
                true
            }.getOrDefault(false)
            if (!requested) {
                runCatching { manager.unregisterNetworkCallback(callback) }
                return@withContext false
            }
            joinCallback = callback
            val network = withTimeoutOrNull(timeoutMs) { available.await() }
            if (network == null) {
                releaseJoin()
                log("hotspot: could not join $ssid")
                return@withContext false
            }
            joinedNetwork = network
            // Sockets (the TCP dial and discovery) must use this network even
            // when a mobile connection is still the system default.
            runCatching { manager.bindProcessToNetwork(network) }
            log("hotspot: joined $ssid")
            // The guest has no internet while this network is bound, so let go
            // after the connection has had time to open.
            releaseJob?.let(main::removeCallbacks)
            val release = Runnable { releaseJoin() }
            releaseJob = release
            main.postDelayed(release, JOIN_KEEP_MS)
            true
        }

    private fun releaseJoin() {
        val manager = connectivity
        joinCallback?.let { callback ->
            runCatching { manager?.unregisterNetworkCallback(callback) }
        }
        joinCallback = null
        joinedNetwork = null
        runCatching { manager?.bindProcessToNetwork(null) }
        releaseJob?.let(main::removeCallbacks)
        releaseJob = null
    }

    fun stop() {
        sharing = false
        val active = reservation
        reservation = null
        runCatching { active?.close() }
        releaseJoin()
    }

    /** LocalOnlyHotspot reason codes translated to plain words. */
    private fun failureText(reason: Int): String = when (reason) {
        WifiManager.LocalOnlyHotspotCallback.ERROR_TETHERING_DISALLOWED ->
            "Hotspot sharing is blocked on this phone"
        WifiManager.LocalOnlyHotspotCallback.ERROR_INCOMPATIBLE_MODE ->
            "Another hotspot or Wi-Fi Direct session is using Wi-Fi. Stop it and try again."
        WifiManager.LocalOnlyHotspotCallback.ERROR_NO_CHANNEL ->
            "No Wi-Fi channel is free right now. Turn Wi-Fi on and try again."
        else -> "The hotspot could not start ($reason)"
    }

    private fun credentialsOf(
        active: WifiManager.LocalOnlyHotspotReservation,
    ): HotspotCredentials? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val config: SoftApConfiguration = runCatching { active.softApConfiguration }
                .getOrNull() ?: return null
            val ssid = config.ssid?.takeIf { it.isNotBlank() } ?: return null
            val password = if (config.securityType == SoftApConfiguration.SECURITY_TYPE_OPEN) {
                null
            } else {
                config.passphrase?.takeIf { it.isNotBlank() }
            }
            return HotspotCredentials(ssid, password)
        }
        @Suppress("DEPRECATION")
        val config = runCatching { active.wifiConfiguration }.getOrNull() ?: return null
        val ssid = config.SSID?.trim('"')?.takeIf { it.isNotBlank() } ?: return null
        val password = config.preSharedKey?.trim('"')?.takeIf { it.isNotBlank() }
        return HotspotCredentials(ssid, password)
    }

    private companion object {
        /** Long enough for the handshake and first streams to settle. */
        const val JOIN_KEEP_MS = 5 * 60 * 1_000L
    }
}
