package com.iamfaizankhalid.mithaq.core.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PcpTest {
    private val nonce = ByteArray(12) { it.toByte() }

    @Test
    fun requestCarriesVersionOpcodeAndMappedClientAddress() {
        val request = Pcp.request(
            localIpv4 = "192.168.1.7",
            protocol = "TCP",
            internalPort = 47821,
            lifetimeSeconds = 3600,
            nonce = nonce,
        )
        assertEquals(60, request.size)
        assertEquals(2, request[0].toInt())
        assertEquals(Pcp.OPCODE_MAP, request[1].toInt())
        assertEquals(0x0e, request[6].toInt() and 0xff)
        assertEquals(0x10, request[7].toInt() and 0xff)
        // IPv4-mapped IPv6: ten zero bytes, then ff ff, then the address.
        assertTrue(request.copyOfRange(8, 18).all { it.toInt() == 0 })
        assertEquals(0xff, request[18].toInt() and 0xff)
        assertEquals(0xff, request[19].toInt() and 0xff)
        assertEquals(192.toByte(), request[20])
        assertEquals(168.toByte(), request[21])
        assertEquals(1.toByte(), request[22])
        assertEquals(7.toByte(), request[23])
        assertEquals(6, request[36].toInt()) // TCP
        assertEquals(0xba, request[40].toInt() and 0xff)
        assertEquals(0xcd, request[41].toInt() and 0xff)
    }

    @Test
    fun udpRequestUsesProtocol17() {
        val request = Pcp.request("10.0.0.2", "UDP", 47820, lifetimeSeconds = 60, nonce = nonce)
        assertEquals(17, request[36].toInt())
    }

    @Test
    fun responseIsParsedWithExternalAddress() {
        val response = response(externalIp = byteArrayOf(203.toByte(), 0, 113.toByte(), 9))
        val mapping = Pcp.parseResponse(response, nonce)
        assertNotNull(mapping)
        assertEquals(47821, mapping!!.externalPort)
        assertEquals("203.0.113.9", mapping.externalAddress)
        assertEquals(3600L, mapping.lifetimeSeconds)
    }

    @Test
    fun responseWithWrongNonceIsIgnored() {
        val response = response()
        assertNull(Pcp.parseResponse(response, ByteArray(12)))
    }

    @Test
    fun errorResponseIsIgnored() {
        val response = response()
        response[3] = 2 // NOT_AUTHORIZED
        assertNull(Pcp.parseResponse(response, nonce))
    }

    @Test
    fun allZeroExternalAddressMeansUnknown() {
        val response = response(externalIp = ByteArray(4))
        assertNull(Pcp.parseResponse(response, nonce)!!.externalAddress)
    }

    @Test
    fun malformedRejected() {
        assertNull(Pcp.parseResponse(ByteArray(40), nonce))
        val notAResponse = response()
        notAResponse[1] = Pcp.OPCODE_MAP.toByte()
        assertNull(Pcp.parseResponse(notAResponse, nonce))
    }

    private fun response(externalIp: ByteArray = byteArrayOf(203.toByte(), 0, 113.toByte(), 9)): ByteArray {
        val bytes = ByteArray(60)
        bytes[0] = Pcp.VERSION.toByte()
        bytes[1] = (0x80 or Pcp.OPCODE_MAP).toByte()
        bytes[3] = 0
        bytes[4] = 0
        bytes[5] = 0
        bytes[6] = 0x0e
        bytes[7] = 0x10
        nonce.copyInto(bytes, 24)
        bytes[36] = 6
        bytes[40] = 0xba.toByte()
        bytes[41] = 0xcd.toByte()
        bytes[42] = 0xba.toByte()
        bytes[43] = 0xcd.toByte()
        if (externalIp.any { it.toInt() != 0 }) {
            bytes[44 + 10] = 0xff.toByte()
            bytes[44 + 11] = 0xff.toByte()
            externalIp.copyInto(bytes, 44 + 12)
        }
        return bytes
    }
}
