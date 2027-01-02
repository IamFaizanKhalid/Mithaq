package com.iamfaizankhalid.mithaq.core.session

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DirectPathPolicyTest {
    private var clock = 10_000L
    private val policy = DirectPathPolicy { clock }

    @Test
    fun firstFailureBlocksDirectForInitialBackoff() {
        val backoff = policy.recordFailure("alice")
        assertEquals(DirectPathPolicy.INITIAL_BACKOFF_MS, backoff)
        assertTrue(policy.isBlocked("alice"))
        assertEquals(backoff, policy.remainingBlockMs("alice"))
        assertEquals(1, policy.failureCount("alice"))
    }

    @Test
    fun cooldownExpiresAtTheBoundary() {
        policy.recordFailure("alice")
        clock += DirectPathPolicy.INITIAL_BACKOFF_MS - 1
        assertTrue(policy.isBlocked("alice"))
        clock += 1
        assertFalse(policy.isBlocked("alice"))
        assertEquals(0L, policy.remainingBlockMs("alice"))
    }

    @Test
    fun repeatedFailuresGrowBackoffAndCapIt() {
        assertEquals(15_000L, policy.recordFailure("alice"))
        assertEquals(30_000L, policy.recordFailure("alice"))
        assertEquals(60_000L, policy.recordFailure("alice"))
        assertEquals(120_000L, policy.recordFailure("alice"))
        assertEquals(120_000L, policy.recordFailure("alice"))
        assertEquals(5, policy.failureCount("alice"))
        assertEquals(120_000L, policy.remainingBlockMs("alice"))
    }

    @Test
    fun stablePathClearsFailureHistory() {
        repeat(3) { policy.recordFailure("alice") }
        policy.recordStable("alice")
        assertFalse(policy.isBlocked("alice"))
        assertEquals(0, policy.failureCount("alice"))
        assertEquals(DirectPathPolicy.INITIAL_BACKOFF_MS, policy.recordFailure("alice"))
    }

    @Test
    fun onlyRealDirectFailuresTriggerCooldownAndRelayFailover() {
        listOf(
            "keepalive timeout",
            "read failed: broken pipe",
            "write failed: socket closed",
        ).forEach { reason ->
            assertTrue(reason, DirectPathPolicy.isFailureReason(reason))
            assertTrue(
                reason,
                DirectPathPolicy.shouldPromoteRelayAfterFailure(
                    PeerTransport.IROH,
                    reason,
                    streamsActive = true,
                ),
            )
        }
        listOf(
            "peer closed the connection",
            "duplicate connection",
            "idle",
            "transport unavailable",
            "connections suspended",
            "shutdown",
        ).forEach { reason ->
            assertFalse(reason, DirectPathPolicy.isFailureReason(reason))
            assertFalse(
                reason,
                DirectPathPolicy.shouldPromoteRelayAfterFailure(
                    PeerTransport.IROH,
                    reason,
                    streamsActive = true,
                ),
            )
        }
        assertFalse(
            "no streams means normal transport ranking applies",
            DirectPathPolicy.shouldPromoteRelayAfterFailure(
                PeerTransport.IROH,
                "keepalive timeout",
                streamsActive = false,
            ),
        )
        assertFalse(
            "Relay failing does not force Relay",
            DirectPathPolicy.shouldPromoteRelayAfterFailure(
                PeerTransport.RELAY,
                "keepalive timeout",
                streamsActive = true,
            ),
        )
    }

    @Test
    fun repeatedFailuresRequireAFreshEndpointRecord() {
        assertFalse(DirectPathPolicy.needsFreshEndpoint(0))
        assertFalse(DirectPathPolicy.needsFreshEndpoint(1))
        assertTrue(DirectPathPolicy.needsFreshEndpoint(2))
        assertTrue(DirectPathPolicy.needsFreshEndpoint(5))
    }

    @Test
    fun stateIsPerContactAndCanBeCleared() {
        policy.recordFailure("alice")
        assertFalse(policy.isBlocked("bob"))
        policy.clear()
        assertFalse(policy.isBlocked("alice"))
        assertEquals(0, policy.failureCount("alice"))
    }

    @Test
    fun directPathIsDeferredBehindRelayUntilStableWithRecentInbound() {
        assertTrue(
            DirectPathPolicy.shouldDeferPromotion(
                candidate = PeerTransport.IROH,
                candidateAgeMs = 1_000L,
                candidateLastInboundAgeMs = 100L,
                current = PeerTransport.RELAY,
                streamsActive = true,
            ),
        )
        assertTrue(
            DirectPathPolicy.shouldDeferPromotion(
                candidate = PeerTransport.TCP,
                candidateAgeMs = DirectPathPolicy.STABILITY_MS,
                candidateLastInboundAgeMs = DirectPathPolicy.RECENT_INBOUND_MS + 1,
                current = PeerTransport.RELAY,
                streamsActive = true,
            ),
        )
        assertFalse(
            DirectPathPolicy.shouldDeferPromotion(
                candidate = PeerTransport.IROH,
                candidateAgeMs = DirectPathPolicy.STABILITY_MS,
                candidateLastInboundAgeMs = DirectPathPolicy.RECENT_INBOUND_MS,
                current = PeerTransport.RELAY,
                streamsActive = true,
            ),
        )
    }

    @Test
    fun deferralOnlyAppliesToFreshDirectAgainstActiveRelayStreams() {
        assertFalse(
            "idle paths may upgrade immediately",
            DirectPathPolicy.shouldDeferPromotion(
                candidate = PeerTransport.IROH,
                candidateAgeMs = 0L,
                candidateLastInboundAgeMs = 9_999L,
                current = PeerTransport.RELAY,
                streamsActive = false,
            ),
        )
        assertFalse(
            "a direct path can still replace Bluetooth immediately",
            DirectPathPolicy.shouldDeferPromotion(
                candidate = PeerTransport.IROH,
                candidateAgeMs = 0L,
                candidateLastInboundAgeMs = 9_999L,
                current = PeerTransport.BLUETOOTH,
                streamsActive = true,
            ),
        )
        assertFalse(
            "LAN paths are not gated by direct-path stability",
            DirectPathPolicy.shouldDeferPromotion(
                candidate = PeerTransport.WI_FI,
                candidateAgeMs = 0L,
                candidateLastInboundAgeMs = 9_999L,
                current = PeerTransport.RELAY,
                streamsActive = true,
            ),
        )
        assertFalse(
            "Relay cannot displace another internet link through this gate",
            DirectPathPolicy.shouldDeferPromotion(
                candidate = PeerTransport.RELAY,
                candidateAgeMs = 0L,
                candidateLastInboundAgeMs = 9_999L,
                current = PeerTransport.RELAY,
                streamsActive = true,
            ),
        )
    }
}
