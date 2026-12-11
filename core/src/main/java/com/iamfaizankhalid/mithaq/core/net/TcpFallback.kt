package com.iamfaizankhalid.mithaq.core.net

import com.iamfaizankhalid.mithaq.core.contacts.Endpoint
import org.json.JSONArray
import org.json.JSONObject

/**
 * The public TCP addresses a device can be dialled on, carried alongside the
 * Iroh ticket. Iroh only dials UDP/QUIC; when a carrier blocks that, the plain
 * Mithaq TCP listener is still reachable at the mapped port or a global IPv6
 * address. The list is optional, so older tickets simply have no fallback.
 */
object TcpFallback {
    const val KEY = "tcp"

    /** Public TCP endpoints advertised inside a ticket, in order. */
    fun endpoints(ticket: String?): List<Endpoint> {
        if (ticket.isNullOrBlank()) return emptyList()
        val json = runCatching { JSONObject(ticket) }.getOrNull() ?: return emptyList()
        val array = json.optJSONArray(KEY) ?: return emptyList()
        val result = LinkedHashSet<Endpoint>()
        for (index in 0 until array.length()) {
            val value = array.optString(index)
            val endpoint = parse(value) ?: continue
            if (isPublicHost(endpoint.host)) result += endpoint
        }
        return result.toList()
    }

    /** Adds or clears the TCP list without disturbing the rest of the ticket. */
    fun attach(ticket: String, addresses: List<String>): String = runCatching {
        val json = JSONObject(ticket)
        val cleaned = addresses.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        if (cleaned.isEmpty()) json.remove(KEY) else json.put(KEY, JSONArray(cleaned))
        json.toString()
    }.getOrDefault(ticket)

    /** Parses `host:port` or `[ipv6]:port`, rejecting anything ambiguous. */
    fun parse(label: String): Endpoint? {
        val trimmed = label.trim()
        if (trimmed.isEmpty()) return null
        val host: String
        val portText: String
        if (trimmed.startsWith("[")) {
            host = trimmed.substringAfter('[').substringBefore(']')
            portText = trimmed.substringAfter("]:", "")
        } else {
            if (trimmed.count { it == ':' } != 1) return null
            host = trimmed.substringBeforeLast(':')
            portText = trimmed.substringAfterLast(':')
        }
        val port = portText.toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
        if (host.isBlank()) return null
        return Endpoint(host, port)
    }

    /** `host:port` formatted the way the rest of the app labels endpoints. */
    fun label(host: String, port: Int): String =
        if (host.contains(':')) "[$host]:$port" else "$host:$port"
}
