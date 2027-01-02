package com.iamfaizankhalid.mithaq.core.net

import org.junit.Assert.assertEquals
import org.junit.Test

class NetworkRouteTrackerTest {
    private val tracker = NetworkRouteTracker()

    @Test
    fun primedRouteIsUnchangedAndNeverNeedsRebind() {
        tracker.prime("wifi|192.168.1.5")
        assertEquals(
            NetworkRouteTracker.Decision.UNCHANGED,
            tracker.decide("wifi|192.168.1.5"),
        )
    }

    @Test
    fun offlineNeverRebindsAndDoesNotForgetTheBoundRoute() {
        tracker.prime("wifi|192.168.1.5")
        assertEquals(NetworkRouteTracker.Decision.OFFLINE, tracker.decide(null))
        assertEquals(NetworkRouteTracker.Decision.OFFLINE, tracker.decide(null))
        assertEquals(
            NetworkRouteTracker.Decision.UNCHANGED,
            tracker.decide("wifi|192.168.1.5"),
        )
    }

    @Test
    fun returningOnDifferentRouteIsAHandover() {
        tracker.prime("wifi|192.168.1.5")
        assertEquals(NetworkRouteTracker.Decision.OFFLINE, tracker.decide(null))
        assertEquals(
            NetworkRouteTracker.Decision.HANDOVER,
            tracker.decide("cellular|rmnet0"),
        )
    }

    @Test
    fun committingHandoverMakesTheNewRouteUnchanged() {
        tracker.prime("wifi|192.168.1.5")
        val next = "cellular|rmnet0"
        assertEquals(NetworkRouteTracker.Decision.HANDOVER, tracker.decide(next))
        tracker.commit(next)
        assertEquals(NetworkRouteTracker.Decision.UNCHANGED, tracker.decide(next))
        assertEquals(
            NetworkRouteTracker.Decision.HANDOVER,
            tracker.decide("wifi|192.168.1.6"),
        )
    }

    @Test
    fun unprimedTrackerRebindsOnceOnline() {
        assertEquals(
            NetworkRouteTracker.Decision.HANDOVER,
            tracker.decide("wifi|192.168.1.5"),
        )
        tracker.commit("wifi|192.168.1.5")
        assertEquals(
            NetworkRouteTracker.Decision.UNCHANGED,
            tracker.decide("wifi|192.168.1.5"),
        )
    }

    @Test
    fun resetForgetsBoundRoute() {
        tracker.prime("wifi|192.168.1.5")
        tracker.reset()
        assertEquals(
            NetworkRouteTracker.Decision.HANDOVER,
            tracker.decide("wifi|192.168.1.5"),
        )
    }
}
