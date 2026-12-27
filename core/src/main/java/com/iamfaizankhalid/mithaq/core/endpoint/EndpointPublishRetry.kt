package com.iamfaizankhalid.mithaq.core.endpoint

/**
 * Bounded retry schedule for an endpoint-record publish that was not
 * confirmed. Mirrors the relay-list retry policy in bitchat-android: wait
 * longer after each failure, reset on confirmation, and cancel with the
 * publish job that owns it.
 *
 * The attempt count is capped so a DHT outage cannot turn an event-triggered
 * publish into a permanent background timer. A fresh publish trigger starts
 * a new schedule.
 */
internal class EndpointPublishRetry(
    initialDelayMs: Long = DEFAULT_INITIAL_DELAY_MS,
    private val maxDelayMs: Long = DEFAULT_MAX_DELAY_MS,
    private val maxRetries: Int = DEFAULT_MAX_RETRIES,
) {
    private val initialDelayMs = initialDelayMs.coerceAtMost(maxDelayMs)
    private var retries = 0

    /** Delay before the next retry, or null when no retries remain. */
    fun nextDelayMs(): Long? {
        if (retries >= maxRetries) return null
        val delay = (initialDelayMs shl retries.coerceAtMost(30)).coerceAtMost(maxDelayMs)
        retries++
        return delay
    }

    fun reset() {
        retries = 0
    }

    companion object {
        const val DEFAULT_INITIAL_DELAY_MS = 30_000L
        const val DEFAULT_MAX_DELAY_MS = 240_000L
        const val DEFAULT_MAX_RETRIES = 3
    }
}
