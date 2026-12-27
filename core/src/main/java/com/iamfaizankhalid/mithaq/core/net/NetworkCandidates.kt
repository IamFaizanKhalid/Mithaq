package com.iamfaizankhalid.mithaq.core.net

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import javax.net.SocketFactory

/**
 * The physical networks this device can dial from right now.
 *
 * Android keeps Wi-Fi and mobile data up at the same time on most phones. A
 * peer's global IPv6 address may be reachable over only one of them, so a
 * public candidate is tried once per network instead of assuming the default
 * network is the right one. VPN interfaces are skipped: they hide the real
 * physical path and binding to one would make the attempt meaningless.
 */
class NetworkCandidates(
    context: Context,
) {
    private val appContext = context.applicationContext

    data class Candidate(val kind: String, val factory: SocketFactory)

    fun current(): List<Candidate> {
        val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return emptyList()
        val networks = runCatching { cm.allNetworks }.getOrDefault(emptyArray())
        val result = LinkedHashMap<String, Candidate>()
        for (network in networks) {
            val caps = runCatching { cm.getNetworkCapabilities(network) }.getOrNull() ?: continue
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) continue
            val kind = kindOf(caps) ?: continue
            // A cellular network can be validated and still lack INTERNET
            // (an IMS-only PDN, or mobile data behind an always-on VPN). It
            // still has a default IPv6 route, so keep it as a dial option;
            // the attempt fails fast when the carrier does not route it.
            if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) && kind != "cellular") {
                continue
            }
            // One candidate per physical network. Two cellular PDNs can both
            // be up (one IMS-only, one carrying data), and only the data one
            // has a usable default route.
            result.putIfAbsent("$kind-${network.networkHandle}", Candidate(kind, network.socketFactory))
        }
        return result.values.toList()
    }

    /**
     * Route kinds carrying the default network right now, including a VPN
     * layer when one is active. Read-only; no request or callback is made.
     */
    fun activeRouteKinds(): List<String> {
        val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return emptyList()
        val network = runCatching { cm.activeNetwork }.getOrNull() ?: return emptyList()
        val caps = runCatching { cm.getNetworkCapabilities(network) }.getOrNull()
            ?: return emptyList()
        return buildList {
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) add("wifi")
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) add("cellular")
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) add("ethernet")
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_BLUETOOTH)) add("bluetooth")
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) add("vpn")
        }
    }

    companion object {
        fun routeLabel(kind: String): String = when (kind) {
            "wifi" -> "Wi-Fi"
            "cellular" -> "Mobile data"
            "ethernet" -> "Ethernet"
            "bluetooth" -> "Bluetooth"
            "vpn" -> "VPN"
            else -> kind.replaceFirstChar { it.uppercase() }
        }
    }

    private fun kindOf(caps: NetworkCapabilities): String? = when {
        caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "wifi"
        caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "cellular"
        caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "ethernet"
        else -> null
    }
}
