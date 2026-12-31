package com.iamfaizankhalid.mithaq.core.session

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReachabilityBackoffTest {
    @Test
    fun failureCooldownBacksOffAndCaps() {
        var now = 1_000L
        val backoff = ReachabilityBackoff(
            retryCooldownMs = 30_000L,
            maxCooldownMs = 60_000L,
            clock = { now },
        )
        assertEquals(1, backoff.noteFailure("alice"))
        assertEquals(30_000L, backoff.cooldownMs("alice"))
        assertTrue(backoff.inCooldown("alice"))

        now += 12_000L
        assertEquals(18_000L, backoff.cooldownRemainingMs("alice"))
        now += 18_000L
        assertFalse(backoff.inCooldown("alice"))
        assertEquals(0L, backoff.cooldownRemainingMs("alice"))

        assertEquals(2, backoff.noteFailure("alice"))
        assertEquals(60_000L, backoff.cooldownMs("alice"))
        assertEquals(3, backoff.noteFailure("alice"))
        assertEquals(60_000L, backoff.cooldownMs("alice"))
        assertTrue(backoff.inCooldown("alice"))
    }

    @Test
    fun defaultBackoffReachesTenMinuteCap() {
        var now = 1_000L
        val backoff = ReachabilityBackoff(clock = { now })
        val expected = listOf(
            5_000L, 10_000L, 20_000L, 40_000L, 80_000L, 160_000L, 320_000L,
            600_000L, 600_000L,
        )
        expected.forEachIndexed { index, cooldown ->
            assertEquals(index + 1, backoff.noteFailure("offline"))
            assertEquals(cooldown, backoff.cooldownMs("offline"))
            assertTrue(backoff.inCooldown("offline"))
            now += cooldown
            assertFalse(backoff.inCooldown("offline"))
        }
    }

    @Test
    fun resetClearsCooldownImmediatelyAndSuccessResetsFailureCount() {
        var now = 5_000L
        val backoff = ReachabilityBackoff(clock = { now })
        backoff.noteFailure("alice")
        backoff.noteFailure("bob")
        assertTrue(backoff.inCooldown("alice"))

        backoff.reset("alice")
        assertFalse(backoff.inCooldown("alice"))
        assertEquals(5_000L, backoff.cooldownMs("alice"))
        assertTrue(backoff.inCooldown("bob"))

        backoff.noteFailure("bob")
        backoff.noteSuccess("bob")
        assertEquals(5_000L, backoff.cooldownMs("bob"))
        assertFalse(backoff.inCooldown("bob"))

        backoff.noteFailure("alice")
        backoff.resetAll()
        assertFalse(backoff.inCooldown("alice"))
        assertFalse(backoff.inCooldown("bob"))
        now += 1_000_000L
        assertFalse(backoff.inCooldown("alice"))
    }
}
