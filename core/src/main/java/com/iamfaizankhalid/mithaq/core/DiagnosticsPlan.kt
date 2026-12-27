package com.iamfaizankhalid.mithaq.core

import java.net.HttpURLConnection
import java.net.URI
import java.net.URL

/**
 * Every check the connection test reports, in the order it runs them.
 * Keeping the list separate lets the screen draw all rows before the slower
 * checks (STUN, HTTP probe) finish.
 *
 * Sections follow the Wisp connection test, with plain names: Network, Pairing,
 * Nearby, Direct connections (which absorbs Iroh), then the Mithaq-only
 * Reachability section, an Activity section of existing counters, and this
 * device last. Wisp's Permissions section is absent because Android has
 * nothing separate to report.
 */
internal val DIAGNOSTIC_PLAN: List<Pair<String, String>> = listOf(
    "Network" to "Internet access",
    "Network" to "Routes",
    "Network" to "Wi-Fi radio",
    "Network" to "IPv6",
    "Network" to "IPv6 inbound",
    "Network" to "Bluetooth radio",
    "Pairing" to "Pairing server",
    "Nearby" to "Discovery listener",
    "Nearby" to "TCP listener",
    "Nearby" to "Nearby visibility",
    "Direct connections" to "Wi-Fi Direct",
    "Direct connections" to "Wi-Fi Aware",
    "Direct connections" to "Bluetooth",
    "Direct connections" to "Active links",
    "Direct connections" to "Iroh endpoint",
    "Direct connections" to "Relay paths",
    "Direct connections" to "Why relayed",
    // Read-only counters and state already gathered by the engine; these add
    // no probes, timers or network traffic.
    "Activity" to "Connection counters",
    "Activity" to "Transport bytes",
    "Activity" to "Path changes",
    "Activity" to "Reachability state",
    "Activity" to "Active paths",
    "Activity" to "Endpoint publish",
    // Slow or network-dependent checks come last.
    "Reachability" to "STUN",
    "Reachability" to "Public address",
    "Reachability" to "Network type",
    "Reachability" to "UDP reachability",
    "Reachability" to "Router behaviour",
    "This device" to "Identity",
    "This device" to "Contacts",
)

/** Round-trip time to the rendezvous endpoint, or null when it failed. */
internal fun probe(url: String): Long? = runCatching {
    val connection = (URL(url).openConnection() as HttpURLConnection).apply {
        connectTimeout = 4_000
        readTimeout = 4_000
        requestMethod = "GET"
    }
    try {
        val started = System.currentTimeMillis()
        if (connection.responseCode in 200..499) {
            System.currentTimeMillis() - started
        } else {
            null
        }
    } finally {
        connection.disconnect()
    }
}.getOrNull()

/** Host part of a URL, without the scheme or a trailing slash. */
internal fun shortHost(url: String): String =
    runCatching { URI(url).host }.getOrNull() ?: url

/** Relay host without scheme or trailing slash, short enough for one line. */
internal fun shortRelay(url: String?): String? = url
    ?.substringAfter("://")
    ?.substringBefore('/')
    ?.trimEnd('.')
    ?.takeIf { it.isNotBlank() }
