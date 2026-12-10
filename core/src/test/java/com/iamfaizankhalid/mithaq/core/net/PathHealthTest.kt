package com.iamfaizankhalid.mithaq.core.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PathHealthTest {
    private var clock = 1_000_000L
    private val health = PathHealth { clock }

    @Test
    fun untrackedAddressIsUnknownAndNeutral() {
        assertEquals(PathHealth.State.UNKNOWN, health.state("2a01:4f8::1"))
        assertEquals(1, health.rank("2a01:4f8::1"))
    }

    @Test
    fun successVerifiesAndSortsFirst() {
        health.recordSuccess("2a01:4f8::1")
        assertEquals(PathHealth.State.VERIFIED, health.state("2a01:4f8::1"))
        assertEquals(0, health.rank("2a01:4f8::1"))
    }

    @Test
    fun inboundSuccessIsReportedSeparately() {
        health.recordSuccess("2a01:4f8::1", inbound = true)
        assertTrue(health.inboundVerified("2a01:4f8::1"))
        assertFalse(health.inboundVerified("2a01:4f8::2"))
    }

    @Test
    fun repeatedFailuresMoveAnAddressBehindOthers() {
        health.recordFailure("2a01:4f8::1")
        assertEquals(PathHealth.State.UNKNOWN, health.state("2a01:4f8::1"))
        health.recordFailure("2a01:4f8::1")
        assertEquals(PathHealth.State.BLOCKED, health.state("2a01:4f8::1"))
        assertEquals(2, health.rank("2a01:4f8::1"))
    }

    @Test
    fun aNewSuccessClearsFailures() {
        repeat(2) { health.recordFailure("2a01:4f8::1") }
        clock += 1_000
        health.recordSuccess("2a01:4f8::1")
        assertEquals(PathHealth.State.VERIFIED, health.state("2a01:4f8::1"))
    }

    @Test
    fun aFailureAfterSuccessBreaksVerification() {
        health.recordSuccess("2a01:4f8::1")
        clock += 1_000
        health.recordFailure("2a01:4f8::1")
        assertEquals(PathHealth.State.UNKNOWN, health.state("2a01:4f8::1"))
    }

    @Test
    fun verificationExpires() {
        health.recordSuccess("2a01:4f8::1")
        clock += PathHealth.VERIFIED_TTL_MS + 1
        assertEquals(PathHealth.State.UNKNOWN, health.state("2a01:4f8::1"))
    }

    @Test
    fun blockedStateExpires() {
        repeat(PathHealth.BLOCK_AFTER_FAILURES) { health.recordFailure("2a01:4f8::1") }
        clock += PathHealth.BLOCKED_TTL_MS + 1
        assertEquals(PathHealth.State.UNKNOWN, health.state("2a01:4f8::1"))
    }

    @Test
    fun privateHostsAreIgnored() {
        health.recordFailure("192.168.1.5")
        health.recordFailure("192.168.1.5")
        assertEquals(PathHealth.State.UNKNOWN, health.state("192.168.1.5"))
        assertNull(health.describe("192.168.1.5"))
    }

    @Test
    fun hostIsNormalisedBeforeLookup() {
        health.recordSuccess("[2A01:4F8::1]")
        assertEquals(PathHealth.State.VERIFIED, health.state("2a01:4f8::1"))
        assertTrue(health.describe("2a01:4f8::1")!!.contains("Verified"))
    }
}
