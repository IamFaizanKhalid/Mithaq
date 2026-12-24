package com.iamfaizankhalid.mithaq.core.endpoint

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DhtNodeTest {
    @Test
    fun parsesHostsPortsSchemesAndIpv6() {
        val defaultPort = DhtNode.parse("Router.Bittorrent.COM")!!
        assertEquals("router.bittorrent.com", defaultPort.host)
        assertEquals(6881, defaultPort.port)

        assertEquals(6881, DhtNode.parse("dht.example.com:6881")?.port)
        assertEquals(6882, DhtNode.parse("dht://dht.example.com:6882")?.port)
        assertEquals(6881, DhtNode.parse("dht:2001:db8::1")?.port)

        val bracketed = DhtNode.parse("[2001:db8::1]:6884")!!
        assertEquals("2001:db8::1", bracketed.host)
        assertEquals(6884, bracketed.port)
        assertEquals("[2001:db8::1]:6884", bracketed.label())

        val bareIpv6 = DhtNode.parse("2001:db8::1")!!
        assertEquals("2001:db8::1", bareIpv6.host)
        assertEquals(6881, bareIpv6.port)
        assertEquals(6885, DhtNode.parse("dht:[2001:db8::1]:6885")?.port)
    }

    @Test
    fun rejectsInvalidNodeAddresses() {
        assertNull(DhtNode.parse(""))
        assertNull(DhtNode.parse("   "))
        assertNull(DhtNode.parse("https://dht.example.com:6881"))
        assertNull(DhtNode.parse("dht://"))
        assertNull(DhtNode.parse("dht.example.com:0"))
        assertNull(DhtNode.parse("dht.example.com:65536"))
        assertNull(DhtNode.parse("dht.example.com:notaport"))
        assertNull(DhtNode.parse("dht.example.com:6881/path"))
        assertNull(DhtNode.parse("bad host:6881"))
        assertNull(DhtNode.parse("[2001:db8::1"))
        assertNull(DhtNode.parse("[2001:db8::1]extra"))
    }

    @Test
    fun defaultNodeIsBitTorrentAndPresetsMatchPublicRouters() {
        assertEquals("router.bittorrent.com:6881", DhtNode.DEFAULT.label())
        assertEquals(DhtNode.DEFAULT, DhtNode.PRESETS.first())
        assertEquals(
            listOf(
                "router.bittorrent.com:6881",
                "router.utorrent.com:6881",
                "dht.transmissionbt.com:6881",
                "dht.libtorrent.org:25401",
                "router.bitcomet.com:6881",
            ),
            DhtNode.PRESETS.map { it.label() },
        )
    }
}
