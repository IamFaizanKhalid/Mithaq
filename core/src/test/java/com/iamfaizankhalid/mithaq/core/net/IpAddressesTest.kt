package com.iamfaizankhalid.mithaq.core.net

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class IpAddressesTest {
    @Test
    fun globalIpv6IsRecognised() {
        assertTrue(isGlobalIpv6Host("2a01:4f8::1"))
        assertTrue(isGlobalIpv6Host("2001:db8::5"))
        assertTrue(isGlobalIpv6Host("3fff::1"))
        assertFalse(isGlobalIpv6Host("fe80::1"))
        assertFalse(isGlobalIpv6Host("fd00::1"))
        assertFalse(isGlobalIpv6Host("192.168.1.4"))
    }

    @Test
    fun publicHostsExcludePrivateRanges() {
        assertTrue(isPublicHost("8.8.8.8"))
        assertTrue(isPublicHost("2a01:4f8::1"))
        assertFalse(isPublicHost("192.168.1.4"))
        assertFalse(isPublicHost("10.0.0.2"))
        assertFalse(isPublicHost("100.64.1.2"))
        assertFalse(isPublicHost("fe80::1"))
    }
}
