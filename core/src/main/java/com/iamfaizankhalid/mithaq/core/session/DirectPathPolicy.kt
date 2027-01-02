package com.iamfaizankhalid.mithaq.core.session

import java.util.concurrent.ConcurrentHashMap

/**
 * Remembers recently failed direct internet paths (Iroh or plain TCP).
 *
 * A dead direct path can make a fresh handshake succeed and then go silent
 * again. Relay is a working fallback in that situation, so direct must cool
 * down before it is redialled or allowed to take streams back. The cooldown
 * grows when the direct path fails again and resets only after the direct
 * path has stayed healthy for a stability window.
 */
class DirectPathPolicy(
    private val now: () -> Long = System::currentTimeMillis,
) {
    private data class Entry(val failures: Int, val blockedUntil: Long)

    private val entries = ConcurrentHashMap<String, Entry>()

    /** Records a failed direct session and returns the cooldown in milliseconds. */
    fun recordFailure(contactId: String): Long {
        val at = now()
        var backoff = INITIAL_BACKOFF_MS
        synchronized(entries) {
            val previous = entries[contactId]
            val failures = (previous?.failures ?: 0) + 1
            backoff = backoffFor(failures)
            entries[contactId] = Entry(failures, at + backoff)
        }
        return backoff
    }

    /** Clears the failure history after the direct path proved stable. */
    fun recordStable(contactId: String) {
        entries.remove(contactId)
    }

    fun remainingBlockMs(contactId: String): Long {
        val entry = entries[contactId] ?: return 0L
        return (entry.blockedUntil - now()).coerceAtLeast(0L)
    }

    fun isBlocked(contactId: String): Boolean = remainingBlockMs(contactId) > 0L

    fun failureCount(contactId: String): Int = entries[contactId]?.failures ?: 0

    fun clear() {
        entries.clear()
    }

    companion object {
        const val INITIAL_BACKOFF_MS = 15_000L
        const val MAX_BACKOFF_MS = 2 * 60_000L
        const val STABILITY_MS = 4_000L
        const val RECENT_INBOUND_MS = 2_500L
        const val REVIEW_POLL_MS = 500L
        const val FRESH_ENDPOINT_AFTER_FAILURES = 2

        fun needsFreshEndpoint(failures: Int): Boolean =
            failures >= FRESH_ENDPOINT_AFTER_FAILURES

        fun backoffFor(failures: Int): Long {
            if (failures <= 1) return INITIAL_BACKOFF_MS
            var value = INITIAL_BACKOFF_MS
            repeat((failures - 1).coerceAtMost(10)) {
                value = (value * 2).coerceAtMost(MAX_BACKOFF_MS)
            }
            return value
        }

        fun isDirect(transport: PeerTransport): Boolean =
            transport == PeerTransport.IROH || transport == PeerTransport.TCP

        /**
         * Intentional closes (network switch, suspended connections, idle
         * standby cleanup, duplicates, shutdown) say nothing about the path's
         * health and must not start a cooldown or a Relay failover.
         */
        fun isFailureReason(reason: String): Boolean =
            reason == "keepalive timeout" ||
                reason.startsWith("read failed") ||
                reason.startsWith("write failed")

        fun shouldPromoteRelayAfterFailure(
            failedTransport: PeerTransport,
            reason: String,
            streamsActive: Boolean,
        ): Boolean = streamsActive && isDirect(failedTransport) && isFailureReason(reason)

        /**
         * While an application stream is active and Relay is already carrying
         * it, a newly dialled direct path must prove it stays alive with recent
         * inbound traffic before it may take the stream back from Relay.
         */
        fun shouldDeferPromotion(
            candidate: PeerTransport,
            candidateAgeMs: Long,
            candidateLastInboundAgeMs: Long,
            current: PeerTransport,
            streamsActive: Boolean,
        ): Boolean {
            if (!isDirect(candidate) || current != PeerTransport.RELAY || !streamsActive) {
                return false
            }
            return candidateAgeMs < STABILITY_MS ||
                candidateLastInboundAgeMs > RECENT_INBOUND_MS
        }
    }
}
