package com.iamfaizankhalid.mithaq.core.transport

import com.iamfaizankhalid.mithaq.core.ConnectionOptions
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class IrohDialPolicyTest {
    @Test
    fun relayOffWithSignalingStillTriesDirectPathsThroughDhtAndHolePunching() {
        val options = ConnectionOptions(relay = false, signaling = true)
        assertFalse(IrohDialPolicy.directOnly(options))
        assertTrue(IrohDialPolicy.requireDirect(options))
        assertTrue(IrohDialPolicy.usesRelays(options))
    }

    @Test
    fun relayAndSignalingOffDialDirectAddressesOnly() {
        val options = ConnectionOptions(relay = false, signaling = false)
        assertTrue(IrohDialPolicy.directOnly(options))
        assertTrue(IrohDialPolicy.requireDirect(options))
        assertFalse(IrohDialPolicy.usesRelays(options))
    }

    @Test
    fun relayOnAllowsRelayTrafficAndFallback() {
        val options = ConnectionOptions(relay = true, signaling = false)
        assertFalse(IrohDialPolicy.directOnly(options))
        assertFalse(IrohDialPolicy.requireDirect(options))
        assertTrue(IrohDialPolicy.usesRelays(options))
    }
}
