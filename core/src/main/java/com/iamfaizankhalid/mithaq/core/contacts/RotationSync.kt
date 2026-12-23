package com.iamfaizankhalid.mithaq.core.contacts

/**
 * Draining schedule for telling contacts about a restored identity.
 *
 * The first attempt runs immediately when the restored device starts. If a
 * contact cannot be reached, later attempts wait 5m, 15m, 30m, 1h, 2h, 6h and
 * 12h after the preceding failure, then once per day for as long as needed.
 */
object RotationSync {
    private const val MINUTE_MS = 60_000L
    private const val HOUR_MS = 60 * MINUTE_MS
    private const val DAY_MS = 24 * HOUR_MS

    /** Delay after each failed attempt, in order. The final delay repeats. */
    val RETRY_DELAYS_MS: List<Long> = listOf(
        5 * MINUTE_MS,
        15 * MINUTE_MS,
        30 * MINUTE_MS,
        HOUR_MS,
        2 * HOUR_MS,
        6 * HOUR_MS,
        12 * HOUR_MS,
        DAY_MS,
    )

    /**
     * Delay before the next attempt after [failedAttempts] consecutive failures.
     * A non-positive count is treated as the first failure so callers can never
     * schedule a busy loop.
     */
    fun retryDelayMs(failedAttempts: Int): Long {
        val index = (failedAttempts - 1).coerceIn(0, RETRY_DELAYS_MS.lastIndex)
        return RETRY_DELAYS_MS[index]
    }

    /** Timestamp at which the next attempt becomes due after a failure. */
    fun nextAttemptAt(nowEpochMs: Long, failedAttempts: Int): Long =
        nowEpochMs + retryDelayMs(failedAttempts)

    /** Whether this contact still needs to learn our restored identity. */
    fun isPending(contact: Contact): Boolean =
        contact.awaitingMyRotation &&
            contact.approved &&
            !contact.blocked &&
            !contact.unpaired &&
            !contact.removedByPeer &&
            !contact.keyMismatch

    /** Whether a pending contact's next scheduled attempt is due. */
    fun isDue(contact: Contact, nowEpochMs: Long): Boolean =
        isPending(contact) &&
            (contact.myRotationNextAttemptAtEpochMs <= 0L ||
                contact.myRotationNextAttemptAtEpochMs <= nowEpochMs)
}
