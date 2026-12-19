package com.iamfaizankhalid.mithaq.core.net

import org.junit.Assert.assertEquals
import org.junit.Test

class LocalAddressesTest {
    private val snapshot = LocalAddressSnapshot(
        physicalHosts = setOf("192.168.0.10", "10.127.240.36"),
        virtualHosts = setOf("10.111.222.1"),
        localSubnets = listOf(
            LocalSubnet(byteArrayOf(192.toByte(), 168.toByte(), 0, 0), 24),
            LocalSubnet(byteArrayOf(10, 127, 240.toByte(), 0), 24),
        ),
    )

    @Test
    fun extractsHostFromIpv4AndBracketedIpv6Labels() {
        assertEquals("10.111.222.1", addressHost("10.111.222.1:47822"))
        assertEquals("2402:ad80::1", addressHost("[2402:ad80::1]:60317"))
        assertEquals("fe80::1", addressHost("[fe80::1%wlan0]:60317"))
    }

    @Test
    fun ticketKeepsCurrentAndPublicAddressesButDropsTunnelAndStaleLan() {
        val ticketAddrs = listOf(
            "10.111.222.1:47822",
            "10.127.240.36:47822",
            "192.168.0.10:47822",
            "192.168.1.64:47822",
            "223.123.20.143:2609",
            "[2402:ad80:1a7:d68:1:0:f427:ef0]:60317",
        )
        val sanitized = sanitizeTicketAddresses(ticketAddrs, snapshot = snapshot)
        assertEquals(
            listOf(
                "10.127.240.36:47822",
                "192.168.0.10:47822",
                "223.123.20.143:2609",
                "[2402:ad80:1a7:d68:1:0:f427:ef0]:60317",
            ),
            sanitized,
        )
    }

    @Test
    fun ticketDropsStaleLanWhenWifiAddressDisappears() {
        val withoutWifi = snapshot.copy(
            physicalHosts = setOf("10.127.240.36"),
            localSubnets = listOf(LocalSubnet(byteArrayOf(10, 127, 240.toByte(), 0), 24)),
        )
        val sanitized = sanitizeTicketAddresses(
            listOf("10.127.240.36:47822", "192.168.0.10:47822", "10.111.222.1:47822"),
            snapshot = withoutWifi,
        )
        assertEquals(listOf("10.127.240.36:47822"), sanitized)
    }

    @Test
    fun ticketKeepsExplicitPrivateExternalMapping() {
        val sanitized = sanitizeTicketAddresses(
            listOf("10.111.222.1:47822", "10.0.0.9:47822"),
            externalHosts = setOf("10.0.0.9"),
            snapshot = snapshot,
        )
        assertEquals(listOf("10.0.0.9:47822"), sanitized)
    }

    @Test
    fun dialKeepsSameSubnetAndPublicButDropsOwnTunnelAndOtherSubnets() {
        val peerAddrs = listOf(
            "10.111.222.1:47822",
            "192.168.0.10:47822",
            "192.168.0.12:47822",
            "10.135.51.25:47822",
            "223.123.20.143:2609",
            "[2402:ad80:1a7:d68:1:0:f427:ef0]:60317",
            "[fe80::1]:60317",
        )
        val sanitized = sanitizeDialAddresses(peerAddrs, snapshot = snapshot)
        assertEquals(
            listOf(
                "192.168.0.12:47822",
                "223.123.20.143:2609",
                "[2402:ad80:1a7:d68:1:0:f427:ef0]:60317",
            ),
            sanitized,
        )
    }
}
