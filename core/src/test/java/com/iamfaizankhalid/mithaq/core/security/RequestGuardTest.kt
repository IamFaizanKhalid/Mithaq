package com.iamfaizankhalid.mithaq.core.security

import org.junit.Assert.assertEquals
import org.junit.Test

class RequestGuardTest {
    @Test
    fun checkingChallengeDoesNotConsumeIdentityCooldown() {
        var now = 1_000L
        val guard = RequestGuard(clock = { now })

        // Issuing a challenge must not record the identity, so a connection
        // that dies before the proof arrives can retry right away.
        assertEquals(RequestGuard.Decision.ACCEPT, guard.check("peer", "host", 0))
        assertEquals(RequestGuard.Decision.ACCEPT, guard.check("peer", "host", 0))

        // Only a completed request consumes the budget.
        assertEquals(RequestGuard.Decision.ACCEPT, guard.admit("peer", "host", 0))
        assertEquals(RequestGuard.Decision.COOLDOWN, guard.check("peer", "host", 0))
        assertEquals(RequestGuard.Decision.COOLDOWN, guard.admit("peer", "host", 0))

        now += RequestGuard.IDENTITY_COOLDOWN_MS
        assertEquals(RequestGuard.Decision.ACCEPT, guard.admit("peer", "host", 0))
    }

    @Test
    fun checkStillHonorsHostAndGlobalBudgets() {
        val guard = RequestGuard(clock = { 1_000L })
        repeat(RequestGuard.HOST_LIMIT) { i ->
            assertEquals(RequestGuard.Decision.ACCEPT, guard.admit("peer$i", "host", 0))
        }
        assertEquals(RequestGuard.Decision.HOST_LIMITED, guard.check("fresh", "host", 0))
        assertEquals(RequestGuard.Decision.ACCEPT, guard.check("fresh", "other", 0))
    }
}
