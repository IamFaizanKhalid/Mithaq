package com.iamfaizankhalid.mithaq.core.endpoint

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class EndpointPublishRetryTest {
    @Test
    fun retriesBackOffExponentiallyThenStop() {
        val retry = EndpointPublishRetry()
        assertEquals(30_000L, retry.nextDelayMs())
        assertEquals(60_000L, retry.nextDelayMs())
        assertEquals(120_000L, retry.nextDelayMs())
        assertNull(retry.nextDelayMs())
    }

    @Test
    fun resetStartsTheScheduleAgain() {
        val retry = EndpointPublishRetry()
        assertEquals(30_000L, retry.nextDelayMs())
        assertEquals(60_000L, retry.nextDelayMs())
        retry.reset()
        assertEquals(30_000L, retry.nextDelayMs())
        assertEquals(60_000L, retry.nextDelayMs())
    }

    @Test
    fun delayNeverExceedsTheCap() {
        val retry = EndpointPublishRetry(
            initialDelayMs = 10_000L,
            maxDelayMs = 15_000L,
            maxRetries = 4,
        )
        assertEquals(10_000L, retry.nextDelayMs())
        assertEquals(15_000L, retry.nextDelayMs())
        assertEquals(15_000L, retry.nextDelayMs())
        assertEquals(15_000L, retry.nextDelayMs())
        assertNull(retry.nextDelayMs())
    }
}
