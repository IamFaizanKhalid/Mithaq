package com.iamfaizankhalid.mithaq.core.session

import java.util.concurrent.ConcurrentHashMap

/**
 * Per-contact retry pacing for reachability dials. Background callers may poll
 * as often as they like; this keeps one failed dial from being repeated until
 * its cooldown expires, and lets a network change or explicit send reset the
 * slate immediately.
 */
internal class ReachabilityBackoff(
    private val retryCooldownMs: Long = 30_000L,
    // Mithaq owns the dial pace: an offline contact is retried with
    // exponential backoff regardless of how often an app asks for a stream.
    private val maxCooldownMs: Long = 10 * 60_000L,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val failedAt = ConcurrentHashMap<String, Long>()
    private val failureCounts = ConcurrentHashMap<String, Int>()

    fun resetAll() {
        failedAt.clear()
        failureCounts.clear()
    }

    fun reset(contactId: String) {
        failedAt.remove(contactId)
        failureCounts.remove(contactId)
    }

    fun cooldownMs(contactId: String): Long {
        val failures = failureCounts[contactId] ?: 0
        var cooldown = retryCooldownMs
        repeat((failures - 1).coerceIn(0, 16)) {
            cooldown = (cooldown * 2).coerceAtMost(maxCooldownMs)
        }
        return cooldown.coerceAtMost(maxCooldownMs)
    }

    fun inCooldown(contactId: String): Boolean =
        cooldownRemainingMs(contactId) > 0L

    /** Milliseconds left in the current cooldown, or 0 when not cooling. */
    fun cooldownRemainingMs(contactId: String): Long {
        val failed = failedAt[contactId] ?: return 0L
        return (cooldownMs(contactId) - (clock() - failed)).coerceAtLeast(0L)
    }

    /** Records a failed attempt and returns the new consecutive failure count. */
    fun noteFailure(contactId: String): Int {
        failedAt[contactId] = clock()
        return failureCounts.merge(contactId, 1) { old, new -> old + new } ?: 1
    }

    fun noteSuccess(contactId: String) {
        reset(contactId)
    }
}
