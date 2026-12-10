package com.iamfaizankhalid.mithaq.core.transport

/**
 * Ordering and default selection for Iroh relays.
 *
 * Built-in n0 relays are ranked nearest to Pakistan first: Singapore, Europe,
 * then the US. Iroh probes whatever set it is given and homes on the closest
 * one, so this order only decides which servers start selected.
 */
internal object RelayPolicy {

    /** Stable identity for a relay URL: no surrounding space or trailing slash. */
    fun key(url: String): String = url.trim().trimEnd('/')

    fun rank(url: String): Int {
        val host = url.lowercase()
        return when {
            "aps1" in host -> 0
            "euc1" in host || "euw1" in host -> 1
            "use1" in host -> 2
            "usw1" in host -> 3
            else -> 4
        }
    }

    fun ordered(urls: List<String>): List<String> = urls.sortedBy(::rank)

    /** The first [count] servers in nearest-first order, as selection keys. */
    fun defaultKeys(urls: List<String>, count: Int = 2): Set<String> =
        urls.take(count).map(::key).toSet()
}
