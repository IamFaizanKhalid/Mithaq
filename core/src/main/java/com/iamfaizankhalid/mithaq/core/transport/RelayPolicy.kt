package com.iamfaizankhalid.mithaq.core.transport

/**
 * Ordering and default selection for Iroh relays.
 *
 * Built-in n0 relays are ranked nearest to Pakistan first: Singapore (aps1),
 * Europe, then the US. Iroh picks the lowest-latency relay in the set it is
 * given, so aps1 is staged by itself first and the other selected relays are
 * only added if aps1 does not become the home relay.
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

    /** Whether this URL is the preferred Singapore (aps1) relay. */
    fun isPreferred(url: String): Boolean = "aps1" in url.lowercase()

    /** The preferred relay in [urls], or null when it is not selected. */
    fun preferred(urls: List<String>): String? = ordered(urls).firstOrNull(::isPreferred)

    /**
     * Relays configured at bind time. When aps1 is selected it is the only
     * relay offered to Iroh, so Iroh cannot home on a lower-latency fallback
     * while aps1 is reachable.
     */
    fun bootstrap(urls: List<String>): List<String> {
        val preferred = preferred(urls) ?: return urls.distinct()
        return listOf(preferred)
    }

    /** Other selected relays, added only when the preferred relay is unreachable. */
    fun fallbacks(urls: List<String>): List<String> {
        val preferred = preferred(urls) ?: return emptyList()
        val preferredKey = key(preferred)
        return urls.filterNot { key(it) == preferredKey }.distinct()
    }

    /**
     * Fallback relays to add after the preferred relay's grace period.
     * `online` is the endpoint's actual home-relay state, not a configured
     * URL: iroh can report the preferred relay in its address before it has
     * connected to it, so only `online()` is authoritative.
     */
    fun fallbacksWhenOffline(urls: List<String>, online: Boolean): List<String> =
        if (online) emptyList() else fallbacks(urls)

    /** The first [count] servers in nearest-first order, as selection keys. */
    fun defaultKeys(urls: List<String>, count: Int = 2): Set<String> =
        urls.take(count).map(::key).toSet()
}
