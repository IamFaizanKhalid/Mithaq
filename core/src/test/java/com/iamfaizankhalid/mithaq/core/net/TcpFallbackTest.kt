package com.iamfaizankhalid.mithaq.core.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TcpFallbackTest {
    @Test
    fun parsesIpv4AndBracketedIpv6() {
        val v4 = TcpFallback.parse("203.0.113.9:51234")!!
        assertEquals("203.0.113.9", v4.host)
        assertEquals(51234, v4.port)

        val v6 = TcpFallback.parse("[2402:ad80::1]:4000")!!
        assertEquals("2402:ad80::1", v6.host)
        assertEquals(4000, v6.port)
    }

    @Test
    fun rejectsAmbiguousOrInvalidPorts() {
        assertNull(TcpFallback.parse("example.com"))
        assertNull(TcpFallback.parse("1.2.3.4:0"))
        assertNull(TcpFallback.parse("1.2.3.4:70000"))
        assertNull(TcpFallback.parse("a:b:c"))
        assertNull(TcpFallback.parse(":4000"))
    }

    @Test
    fun extractsOnlyPublicEndpointsFromATicket() {
        val ticket = """
            {"id":"abc","addrs":["1.2.3.4:9"],
             "tcp":["203.0.113.9:51234","192.168.1.5:51234","[2402:ad80::1]:4000"]}
        """.trimIndent()
        val endpoints = TcpFallback.endpoints(ticket)
        assertEquals(2, endpoints.size)
        assertEquals("203.0.113.9", endpoints[0].host)
        assertEquals("2402:ad80::1", endpoints[1].host)
    }

    @Test
    fun olderTicketsHaveNoFallback() {
        assertTrue(TcpFallback.endpoints("""{"id":"abc","addrs":[]}""").isEmpty())
        assertTrue(TcpFallback.endpoints(null).isEmpty())
        assertTrue(TcpFallback.endpoints("not json").isEmpty())
    }

    @Test
    fun attachingKeepsTheRestOfTheTicket() {
        val base = """{"id":"abc","addrs":["1.2.3.4:9"],"name":"Phone"}"""
        val attached = TcpFallback.attach(base, listOf("203.0.113.9:51234"))
        assertTrue(attached.contains("\"id\":\"abc\""))
        assertTrue(attached.contains("\"name\":\"Phone\""))
        assertEquals(1, TcpFallback.endpoints(attached).size)
    }

    @Test
    fun attachingAnEmptyListRemovesTheKey() {
        val base = """{"id":"abc","tcp":["203.0.113.9:51234"]}"""
        val cleared = TcpFallback.attach(base, emptyList())
        assertTrue(TcpFallback.endpoints(cleared).isEmpty())
    }
}
