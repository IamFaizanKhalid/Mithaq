package com.iamfaizankhalid.mithaq.core.rendezvous

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PairingCodeTest {
    private val ticket = """{"v":1,"cid":"I4WSKOAVEUN5PGTHCXPNYV72MI","name":"Faizan"}"""

    @Test
    fun splitKeepsLegacySixCharacterCodes() {
        val (server, secret) = RendezvousClient.split("ab23cd")
        assertEquals("AB23CD", server)
        assertNull(secret)
    }

    @Test
    fun splitRemovesSeparatorsAndReturnsBothHalves() {
        val secret = RendezvousClient.newSecret()
        val (server, extra) = RendezvousClient.split("AB23CD-$secret".lowercase())
        assertEquals("AB23CD", server)
        assertEquals(secret, extra)
        assertEquals(RendezvousClient.SECRET_LENGTH, extra!!.length)
    }

    @Test
    fun sealedTicketRoundTrips() {
        val secret = RendezvousClient.newSecret()
        val sealed = RendezvousClient.seal(ticket, secret)
        assertEquals(ticket, RendezvousClient.open(sealed, secret))
    }

    @Test
    fun sealedPayloadHidesTheTicket() {
        val secret = RendezvousClient.newSecret()
        val sealed = RendezvousClient.seal(ticket, secret)
        assertFalse(sealed.contains("Faizan"))
        assertFalse(sealed.contains("I4WSKOAVEUN5PGTHCXPNYV72MI"))
    }

    @Test
    fun wrongSecretCannotOpen() {
        val sealed = RendezvousClient.seal(ticket, RendezvousClient.newSecret())
        assertNull(RendezvousClient.open(sealed, RendezvousClient.newSecret()))
    }

    @Test
    fun secretsAreRandomAndInTheAlphabet() {
        val first = RendezvousClient.newSecret()
        val second = RendezvousClient.newSecret()
        assertEquals(RendezvousClient.SECRET_LENGTH, first.length)
        assertTrue(first.all { it in "23456789ABCDEFGHJKLMNPQRSTUVWXYZ" })
        assertTrue(first != second)
    }
}
