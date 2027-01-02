package com.iamfaizankhalid.mithaq.core.session

data class PeerLivenessTiming(
    val pingAfterMs: Long,
    val timeoutMs: Long,
)

/**
 * Chooses keepalive timing per path. A direct internet path carrying an active
 * stream is the one most likely to go silently dead while the socket still
 * looks open, so it is probed and failed over faster. Relay, local links and
 * idle paths keep the forgiving timing that tolerates slow mobile networks.
 */
object PeerLivenessPolicy {
    const val CHECK_INTERVAL_MS = 1_000L

    const val DEFAULT_PING_AFTER_MS = 3_000L
    const val DEFAULT_TIMEOUT_MS = 6_000L

    const val ACTIVE_DIRECT_PING_AFTER_MS = 1_000L
    const val ACTIVE_DIRECT_TIMEOUT_MS = 3_000L

    const val MIN_REPLY_WINDOW_MS = 1_000L

    enum class Action { NONE, PING, CLOSE }

    fun timing(transport: PeerTransport, streamActive: Boolean): PeerLivenessTiming {
        val activeDirect = streamActive && DirectPathPolicy.isDirect(transport)
        return if (activeDirect) {
            PeerLivenessTiming(
                pingAfterMs = ACTIVE_DIRECT_PING_AFTER_MS,
                timeoutMs = ACTIVE_DIRECT_TIMEOUT_MS,
            )
        } else {
            PeerLivenessTiming(
                pingAfterMs = DEFAULT_PING_AFTER_MS,
                timeoutMs = DEFAULT_TIMEOUT_MS,
            )
        }
    }

    /**
     * Decides one keepalive step. A timeout never closes the link until the
     * outstanding ping has been given a full reply window. This matters when
     * fast active-stream timing takes over from forgiving idle timing: a ping
     * already sent under the old timing may still be in flight, and a healthy
     * but slow mobile path must not be dropped because the deadline moved.
     */
    fun action(
        nowMs: Long,
        timing: PeerLivenessTiming,
        lastInboundAtMs: Long,
        lastPingAtMs: Long?,
    ): Action {
        val idleMs = (nowMs - lastInboundAtMs).coerceAtLeast(0L)
        if (idleMs < timing.pingAfterMs) return Action.NONE
        val pingAt = lastPingAtMs?.takeIf { it > lastInboundAtMs }
            ?: return Action.PING
        val replyWindow = (timing.timeoutMs - timing.pingAfterMs)
            .coerceAtLeast(MIN_REPLY_WINDOW_MS)
        val waited = (nowMs - pingAt).coerceAtLeast(0L)
        return if (waited >= replyWindow) Action.CLOSE else Action.NONE
    }
}
