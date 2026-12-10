package com.iamfaizankhalid.mithaq.core.net

import java.util.concurrent.ConcurrentHashMap

/**
 * Remembers which internet hosts actually answered a real Mithaq connection.
 *
 * A global IPv6 address proves a phone has an address, not that a peer can
 * reach it: many carriers block unsolicited inbound traffic. This class turns
 * real success and failure into a short-lived opinion, so a verified IPv6
 * path is used first, an untried one is still attempted, and one that keeps
 * failing moves behind the others.
 *
 * Only public hosts are tracked. Local addresses are cheap to probe and change
 * with the network, so they keep the existing ordering.
 */
class PathHealth(
    private val now: () -> Long = System::currentTimeMillis,
) {
    enum class State { UNKNOWN, VERIFIED, BLOCKED }

    private data class Entry(
        var successes: Int = 0,
        var failures: Int = 0,
        var lastSuccessAt: Long = 0,
        var lastFailureAt: Long = 0,
        var inboundSuccess: Boolean = false,
    )

    private val entries = ConcurrentHashMap<String, Entry>()

    /** Records a completed handshake over [host]. */
    fun recordSuccess(host: String, inbound: Boolean = false) {
        val key = keyOf(host) ?: return
        val entry = entries.computeIfAbsent(key) { Entry() }
        synchronized(entry) {
            entry.successes++
            entry.failures = 0
            entry.lastSuccessAt = now()
            if (inbound) entry.inboundSuccess = true
        }
    }

    /** Records a dial that timed out or was refused. */
    fun recordFailure(host: String) {
        val key = keyOf(host) ?: return
        val entry = entries.computeIfAbsent(key) { Entry() }
        synchronized(entry) {
            entry.failures++
            entry.lastFailureAt = now()
        }
    }

    fun state(host: String): State {
        val key = keyOf(host) ?: return State.UNKNOWN
        val entry = entries[key] ?: return State.UNKNOWN
        val current = now()
        synchronized(entry) {
            if (entry.successes > 0 &&
                entry.lastSuccessAt >= entry.lastFailureAt &&
                current - entry.lastSuccessAt <= VERIFIED_TTL_MS
            ) {
                return State.VERIFIED
            }
            if (entry.failures >= BLOCK_AFTER_FAILURES &&
                current - entry.lastFailureAt <= BLOCKED_TTL_MS
            ) {
                return State.BLOCKED
            }
        }
        return State.UNKNOWN
    }

    /** True when a peer has connected to us at this address. */
    fun inboundVerified(host: String): Boolean {
        val key = keyOf(host) ?: return false
        val entry = entries[key] ?: return false
        synchronized(entry) {
            return entry.inboundSuccess && now() - entry.lastSuccessAt <= VERIFIED_TTL_MS
        }
    }

    /** Lower sorts first: verified, untried, then repeatedly failing. */
    fun rank(host: String): Int = when (state(host)) {
        State.VERIFIED -> 0
        State.UNKNOWN -> 1
        State.BLOCKED -> 2
    }

    /** Plain-language detail for a diagnostic row, or null when untracked. */
    fun describe(host: String): String? {
        if (!isPublicHost(host)) return null
        return when (state(host)) {
            State.VERIFIED ->
                if (inboundVerified(host)) "Verified by an incoming connection" else "Verified by an outgoing connection"
            State.BLOCKED -> "Repeated failures — moved behind other paths"
            State.UNKNOWN -> "Not verified yet"
        }
    }

    /** Aggregate detail for the IPv6 row of the connection test. */
    fun ipv6Summary(address: String?): String? {
        val host = address ?: return null
        if (!isGlobalIpv6Host(host)) return null
        return describe(host)
    }

    /** Drops a host after its address or network changed. */
    fun forget(host: String) {
        keyOf(host)?.let(entries::remove)
    }

    fun clear() = entries.clear()

    private fun keyOf(host: String): String? {
        val value = host.substringBefore('%').removePrefix("[").substringBefore(']').trim().lowercase()
        if (value.isEmpty() || !isPublicHost(value)) return null
        return value
    }

    companion object {
        /** How long one success is trusted before the path is retried normally. */
        const val VERIFIED_TTL_MS = 30 * 60 * 1_000L

        /** How long a failed address stays behind other candidates. */
        const val BLOCKED_TTL_MS = 10 * 60 * 1_000L

        /** Two failures in a row are enough to deprioritise an address. */
        const val BLOCK_AFTER_FAILURES = 2
    }
}
