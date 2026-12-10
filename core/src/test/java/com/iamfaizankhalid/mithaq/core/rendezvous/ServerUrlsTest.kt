package com.iamfaizankhalid.mithaq.core.rendezvous

import org.junit.Assert.assertEquals
import org.junit.Test

class ServerUrlsTest {

    @Test
    fun relayAcceptsHttpsAndDropsTrailingSlash() {
        assertEquals("https://relay.example.com", ServerUrls.relay(" https://relay.example.com/ "))
        assertEquals("https://relay.example.com:8443", ServerUrls.relay("HTTPS://relay.example.com:8443/"))
    }

    @Test
    fun relayRejectsPlainHttpAndExtraParts() {
        assertEquals("", ServerUrls.relay("http://relay.example.com"))
        assertEquals("", ServerUrls.relay("relay.example.com"))
        assertEquals("", ServerUrls.relay(""))
        assertEquals("", ServerUrls.relay("https://user:pass@relay.example.com"))
        assertEquals("", ServerUrls.relay("https://relay.example.com/v1"))
        assertEquals("", ServerUrls.relay("https://relay.example.com?token=abc"))
        assertEquals("", ServerUrls.relay("https://relay.example.com#frag"))
    }

    @Test
    fun serverAllowsPathButNotQuery() {
        assertEquals(
            "https://rendezvous.example.com/prefix",
            ServerUrls.server("https://rendezvous.example.com/prefix/"),
        )
        assertEquals("", ServerUrls.server("http://rendezvous.example.com"))
        assertEquals("", ServerUrls.server("https://rendezvous.example.com?x=1"))
    }

    @Test
    fun hostStripsTrailingDot() {
        assertEquals("aps1-1.relay.n0.iroh.link", ServerUrls.host("https://aps1-1.relay.n0.iroh.link./"))
        assertEquals("", ServerUrls.host("not a url"))
    }
}
