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

    /**
     * Stable identity for a relay URL: no surrounding space, trailing slash
     * or DNS root dot, and case-insensitive. The stores save origins without
     * a trailing slash while iroh reports them with one, so both must match.
     */
    fun key(url: String): String =
        url.trim().trimEnd('/').removeSuffix(".").lowercase()

    /**
     * Relay dial candidates that are actually selected on this device.
     *
     * A ticket or signed record is supplied by a peer and may advertise a
     * relay this device disabled. Only selected relays may be used for
     * signaling, fallback or traffic, so everything else is dropped here
     * before any dial path sees it.
     */
    fun filterSelected(candidates: List<String>, selected: List<String>): List<String> {
        if (candidates.isEmpty() || selected.isEmpty()) return emptyList()
        val allowed = selected.mapTo(HashSet(), ::key)
        val seen = HashSet<String>()
        return candidates.filter { candidate ->
            val candidateKey = key(candidate)
            candidateKey.isNotEmpty() && candidateKey in allowed && seen.add(candidateKey)
        }
    }

    /** Whether [url] is one of the [selected] relays. */
    fun isSelected(url: String, selected: List<String>): Boolean =
        filterSelected(listOf(url), selected).isNotEmpty()

    /**
     * Whether a connection path may carry or introduce traffic. Direct IP
     * paths are always allowed; a relay path is allowed only when its URL is
     * one of the relays currently selected on this device.
     */
    fun pathAllowed(remoteAddr: String, isRelay: Boolean, selected: List<String>): Boolean =
        !isRelay || isSelected(remoteAddr, selected)

    /** Normalized keys of [urls], preserving order and dropping duplicates. */
    fun distinctByKey(urls: List<String>): List<String> {
        val seen = HashSet<String>()
        return urls.filter { url ->
            val key = key(url)
            key.isNotEmpty() && seen.add(key)
        }
    }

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
        val distinct = distinctByKey(urls)
        val preferred = preferred(distinct) ?: return distinct
        return listOf(preferred)
    }

    /** Other selected relays, added only when the preferred relay is unreachable. */
    fun fallbacks(urls: List<String>): List<String> {
        val distinct = distinctByKey(urls)
        val preferred = preferred(distinct) ?: return emptyList()
        val preferredKey = key(preferred)
        return distinct.filterNot { key(it) == preferredKey }
    }

    /**
     * Relays to put in a local ticket, primary first. A relay the endpoint is
     * actually connected to wins over the configured relay reported by
     * `addr().relayUrl()` when the preferred relay is unreachable and a
     * fallback is carrying traffic.
     */
    fun ticketRelays(
        configured: String?,
        selected: List<String>,
        connected: List<String> = emptyList(),
    ): List<String> =
        filterSelected(
            filterSelected(connected, selected) +
                listOfNotNull(configured?.trim()?.takeIf { it.isNotEmpty() }) +
                selected,
            selected,
        )

    /**
     * Fallback relays to add after the preferred relay's grace period.
     * `online` is the endpoint's actual home-relay state, not a configured
     * URL: iroh can report the preferred relay in its address before it has
     * connected to it, so only `online()` is authoritative.
     */
    fun fallbacksWhenOffline(urls: List<String>, online: Boolean): List<String> =
        if (online) emptyList() else fallbacks(urls)

    /**
     * Live-inserted fallback relays that may now be removed because the
     * preferred relay is attached and no active stream is using them.
     */
    fun removableFallbacks(
        selected: List<String>,
        fallbackUrls: Collection<String>,
        attached: Collection<String>,
        inUseKeys: Set<String>,
    ): List<String> {
        val preferred = preferred(selected) ?: return emptyList()
        val preferredKey = key(preferred)
        val attachedKeys = attached.mapTo(HashSet(), ::key)
        if (preferredKey !in attachedKeys) return emptyList()
        return distinctByKey(fallbackUrls.toList())
            .filter { url ->
                val urlKey = key(url)
                urlKey != preferredKey && urlKey !in inUseKeys
            }
    }

    /** The first [count] servers in nearest-first order, as selection keys. */
    fun defaultKeys(urls: List<String>, count: Int = 2): Set<String> =
        urls.take(count).map(::key).toSet()
}
