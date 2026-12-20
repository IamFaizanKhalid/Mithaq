package com.iamfaizankhalid.mithaq.core

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ConnectionOptionsTest {
    @Test
    fun discoveryDefaultsToDhtOnAndRelayDiscoveryOff() {
        val options = ConnectionOptions()
        assertTrue("Fresh addresses (DHT) should be on by default", options.endpointRefresh)
        assertFalse("relay discovery should be opt-in", options.signaling)
    }
}
