package com.iamfaizankhalid.mithaq.core.net

/**
 * Address classification shared by discovery, invites and diagnostics, so a
 * host is judged the same way wherever it is used.
 */

/** True for a globally routable IPv6 unicast address (2000::/3). */
fun isGlobalIpv6Host(host: String): Boolean {
    val value = host.substringBefore('%').removePrefix("[").substringBefore(']').trim()
    if (!value.contains(':')) return false
    val first = value.substringBefore(':')
    val group = first.toIntOrNull(16) ?: return false
    return group in 0x2000..0x3fff
}

/** True when another network can reach this host without a local mapping. */
fun isPublicHost(host: String): Boolean {
    val value = host.substringBefore('%').removePrefix("[").substringBefore(']').trim()
    if (value.isEmpty()) return false
    if (value.contains(':')) return isGlobalIpv6Host(value)
    val parts = value.split('.')
    if (parts.size != 4) return false
    val octets = parts.map { it.toIntOrNull() ?: return false }
    if (octets.any { it !in 0..255 }) return false
    val a = octets[0]
    val b = octets[1]
    return when {
        a == 0 || a == 10 || a == 127 || a >= 224 -> false
        a == 169 && b == 254 -> false
        a == 172 && b in 16..31 -> false
        a == 192 && b == 168 -> false
        a == 100 && b in 64..127 -> false
        else -> true
    }
}
