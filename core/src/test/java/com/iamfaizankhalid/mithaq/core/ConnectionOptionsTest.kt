package com.iamfaizankhalid.mithaq.core

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ConnectionOptionsTest {
    @Test
    fun discoveryDefaultsToDhtOnAndIrohDiscoveryOff() {
        val options = ConnectionOptions()
        assertTrue("Fresh addresses (DHT) should be on by default", options.endpointRefresh)
        assertFalse("Iroh address discovery should be opt-in", options.irohDiscovery)
        assertTrue("signaling keeps its relay introduction default", options.signaling)
    }
}
