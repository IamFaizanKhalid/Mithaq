package com.iamfaizankhalid.mithaq.core.session

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PeerLivenessPolicyTest {
    @Test
    fun directPathWithActiveStreamFailsFast() {
        listOf(PeerTransport.IROH, PeerTransport.TCP).forEach { transport ->
            val timing = PeerLivenessPolicy.timing(transport, streamActive = true)
            assertEquals(PeerLivenessPolicy.ACTIVE_DIRECT_PING_AFTER_MS, timing.pingAfterMs)
            assertEquals(PeerLivenessPolicy.ACTIVE_DIRECT_TIMEOUT_MS, timing.timeoutMs)
            assertTrue(timing.timeoutMs > timing.pingAfterMs)
        }
    }

    @Test
    fun idleDirectPathKeepsForgivingTiming() {
        listOf(PeerTransport.IROH, PeerTransport.TCP).forEach { transport ->
            val timing = PeerLivenessPolicy.timing(transport, streamActive = false)
            assertEquals(PeerLivenessPolicy.DEFAULT_PING_AFTER_MS, timing.pingAfterMs)
            assertEquals(PeerLivenessPolicy.DEFAULT_TIMEOUT_MS, timing.timeoutMs)
        }
    }

    @Test
    fun relayAndLocalPathsKeepDefaultTimingEvenDuringStreams() {
        listOf(
            PeerTransport.RELAY,
            PeerTransport.WI_FI,
            PeerTransport.WIFI_AWARE,
            PeerTransport.WIFI_DIRECT,
            PeerTransport.BLUETOOTH,
        ).forEach { transport ->
            listOf(true, false).forEach { active ->
                val timing = PeerLivenessPolicy.timing(transport, streamActive = active)
                assertEquals(PeerLivenessPolicy.DEFAULT_PING_AFTER_MS, timing.pingAfterMs)
                assertEquals(PeerLivenessPolicy.DEFAULT_TIMEOUT_MS, timing.timeoutMs)
            }
        }
    }

    @Test
    fun fastDetectionRemovesTheOldSixSecondSilentPathWindow() {
        val fast = PeerLivenessPolicy.timing(PeerTransport.IROH, streamActive = true)
        assertTrue(fast.timeoutMs <= 3_000L)
        assertTrue(fast.timeoutMs < PeerLivenessPolicy.DEFAULT_TIMEOUT_MS)
    }

    @Test
    fun keepaliveSendsPingOnlyAfterIdleThreshold() {
        val timing = PeerLivenessPolicy.timing(PeerTransport.IROH, streamActive = true)
        assertEquals(
            PeerLivenessPolicy.Action.NONE,
            PeerLivenessPolicy.action(
                nowMs = 10_500L,
                timing = timing,
                lastInboundAtMs = 10_000L,
                lastPingAtMs = null,
            ),
        )
        assertEquals(
            PeerLivenessPolicy.Action.PING,
            PeerLivenessPolicy.action(
                nowMs = 11_000L,
                timing = timing,
                lastInboundAtMs = 10_000L,
                lastPingAtMs = null,
            ),
        )
    }

    @Test
    fun keepaliveWaitsForFullReplyWindowAfterPing() {
        val timing = PeerLivenessPolicy.timing(PeerTransport.IROH, streamActive = true)
        // Ping sent at idle=1s. Close is allowed when idle reaches 3s, i.e.
        // after the 2s reply window, not on the next check.
        assertEquals(
            PeerLivenessPolicy.Action.NONE,
            PeerLivenessPolicy.action(
                nowMs = 12_500L,
                timing = timing,
                lastInboundAtMs = 10_000L,
                lastPingAtMs = 11_000L,
            ),
        )
        assertEquals(
            PeerLivenessPolicy.Action.CLOSE,
            PeerLivenessPolicy.action(
                nowMs = 13_000L,
                timing = timing,
                lastInboundAtMs = 10_000L,
                lastPingAtMs = 11_000L,
            ),
        )
    }

    @Test
    fun inboundReplyAfterPingClearsTheOutstandingProbe() {
        val timing = PeerLivenessPolicy.timing(PeerTransport.IROH, streamActive = true)
        // PONG arrived after the ping, at t=11.5s; state is healthy again.
        assertEquals(
            PeerLivenessPolicy.Action.NONE,
            PeerLivenessPolicy.action(
                nowMs = 12_000L,
                timing = timing,
                lastInboundAtMs = 11_500L,
                lastPingAtMs = 11_000L,
            ),
        )
        // Idle directly to 13s needs a fresh ping; the old reply must not be
        // mistaken for a second outstanding probe or an immediate close.
        assertEquals(
            PeerLivenessPolicy.Action.PING,
            PeerLivenessPolicy.action(
                nowMs = 12_500L,
                timing = timing,
                lastInboundAtMs = 11_500L,
                lastPingAtMs = 11_000L,
            ),
        )
    }

    @Test
    fun switchingToFastTimingGivesAnInflightSlowPingItsReplyWindow() {
        val fast = PeerLivenessPolicy.timing(PeerTransport.IROH, streamActive = true)
        // Idle timing sent a PING at idle=3s. A stream opens 0.5s later and
        // switches to fast timing: idle is already past 3s, but the probe was
        // sent only 0.5s ago and must be allowed its reply.
        assertEquals(
            PeerLivenessPolicy.Action.NONE,
            PeerLivenessPolicy.action(
                nowMs = 13_500L,
                timing = fast,
                lastInboundAtMs = 10_000L,
                lastPingAtMs = 13_000L,
            ),
        )
        assertEquals(
            PeerLivenessPolicy.Action.CLOSE,
            PeerLivenessPolicy.action(
                nowMs = 15_000L,
                timing = fast,
                lastInboundAtMs = 10_000L,
                lastPingAtMs = 13_000L,
            ),
        )
    }

    @Test
    fun missingProbeAfterAStallSendsPingBeforeClosing() {
        val fast = PeerLivenessPolicy.timing(PeerTransport.IROH, streamActive = true)
        assertEquals(
            PeerLivenessPolicy.Action.PING,
            PeerLivenessPolicy.action(
                nowMs = 20_000L,
                timing = fast,
                lastInboundAtMs = 10_000L,
                lastPingAtMs = null,
            ),
        )
    }
}
