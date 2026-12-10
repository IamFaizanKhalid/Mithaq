package com.iamfaizankhalid.mithaq.core.transport

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NanCodecTest {
    @Test
    fun advertiseRoundTrips() {
        val info = NanPeerInfo("A".repeat(52), 47821, "Faizan's A35")
        val parsed = NanCodec.parseAdvertise(NanCodec.advertise(info))
        assertEquals(info, parsed)
    }

    @Test
    fun longNameStillFitsInOneServiceRecord() {
        val info = NanPeerInfo("B".repeat(52), 47821, "N".repeat(400))
        val bytes = NanCodec.advertise(info)
        assertTrue(bytes.size <= 255)
        assertEquals("B".repeat(52), NanCodec.parseAdvertise(bytes)!!.contactId)
    }

    @Test
    fun dialMessageRoundTrips() {
        val parsed = NanCodec.parseDialMessage(
            NanCodec.dialMessage("A".repeat(52), 47821),
        )
        assertEquals("A".repeat(52), parsed!!.contactId)
        assertEquals(47821, parsed.port)
    }

    @Test
    fun junkIsRejected() {
        assertNull(NanCodec.parseAdvertise("hello".toByteArray()))
        assertNull(NanCodec.parseAdvertise("M1|id|0|name".toByteArray()))
        assertNull(NanCodec.parseAdvertise("M1|id|70000|name".toByteArray()))
        assertNull(NanCodec.parseDialMessage(null))
        assertFalse(NanCodec.isMithaq("nope".toByteArray()))
        assertTrue(NanCodec.isMithaq(NanCodec.dialMessage("id", 1)))
    }

    @Test
    fun pskIsOrderIndependentAndLongEnough() {
        val first = NanPsk.derive("alpha", "beta")
        val second = NanPsk.derive("beta", "alpha")
        assertEquals(first, second)
        assertTrue(first.length in 8..63)
        assertNotEquals(first, NanPsk.derive("alpha", "gamma"))
    }

    @Test(expected = IllegalArgumentException::class)
    fun pskNeedsTwoDifferentIds() {
        NanPsk.derive("same", "same")
    }
}
