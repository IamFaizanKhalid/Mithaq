package com.iamfaizankhalid.mithaq.core.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.nio.ByteBuffer

class StunCodecTest {
    private fun response(
        transactionId: ByteArray,
        attributes: List<Pair<Int, ByteArray>>,
        type: Int = StunCodec.TYPE_BINDING_SUCCESS,
    ): ByteArray {
        val body = attributes.fold(ByteArray(0)) { acc, (attrType, value) ->
            acc + attribute(attrType, value)
        }
        val header = ByteArray(20)
        putU16(header, 0, type)
        putU16(header, 2, body.size)
        putU32(header, 4, MAGIC)
        transactionId.copyInto(header, 8, 0, 12)
        return header + body
    }

    private fun attribute(type: Int, value: ByteArray): ByteArray {
        val padded = (value.size + 3) and -4
        val out = ByteArray(4 + padded)
        putU16(out, 0, type)
        putU16(out, 2, value.size)
        value.copyInto(out, 4)
        return out
    }

    private fun xorAddress(host: String, port: Int, transactionId: ByteArray): ByteArray {
        val address = InetAddress.getByName(host).address
        val family = if (address.size == 4) 0x01 else 0x02
        val value = ByteArray(4 + address.size)
        value[1] = family.toByte()
        putU16(value, 2, port xor (MAGIC ushr 16))
        val mask = ByteArray(20)
        putU32(mask, 0, MAGIC)
        transactionId.copyInto(mask, 4, 0, 12)
        for (index in address.indices) {
            value[4 + index] = (address[index].toInt() xor mask[index].toInt()).toByte()
        }
        return value
    }

    private fun mappedAddress(host: String, port: Int): ByteArray {
        val address = InetAddress.getByName(host).address
        val value = ByteArray(4 + address.size)
        value[1] = (if (address.size == 4) 0x01 else 0x02).toByte()
        putU16(value, 2, port)
        address.copyInto(value, 4)
        return value
    }

    @Test
    fun bindingRequestHasHeaderAndTransaction() {
        val transaction = StunCodec.transactionId()
        val bytes = StunCodec.bindingRequest(transaction)
        assertEquals(20, bytes.size)
        assertEquals(StunCodec.TYPE_BINDING_REQUEST, readU16(bytes, 0))
        assertEquals(0, readU16(bytes, 2))
        assertEquals(MAGIC, readU32(bytes, 4))
        assertTrue(bytes.copyOfRange(8, 20).contentEquals(transaction))
    }

    @Test
    fun changeRequestFlagsAreEncoded() {
        val bytes = StunCodec.bindingRequest(changeIp = true, changePort = true)
        val message = StunCodec.parse(bytes)
        assertEquals(4, message!!.attributes[StunCodec.ATTR_CHANGE_REQUEST]!!.size)
        assertEquals(0x06, message.attributes[StunCodec.ATTR_CHANGE_REQUEST]!![3].toInt())
    }

    @Test
    fun xorMappedIpv4IsDecoded() {
        val transaction = StunCodec.transactionId()
        val message = StunCodec.parse(
            response(
                transaction,
                listOf(StunCodec.ATTR_XOR_MAPPED_ADDRESS to xorAddress("203.0.113.9", 54321, transaction)),
            ),
        )!!
        assertEquals(StunAddress("203.0.113.9", 54321), message.xorMapped(transaction))
    }

    @Test
    fun xorMappedIpv6IsDecoded() {
        val transaction = StunCodec.transactionId()
        val message = StunCodec.parse(
            response(
                transaction,
                listOf(
                    StunCodec.ATTR_XOR_MAPPED_ADDRESS to
                        xorAddress("2001:db8::5", 4242, transaction),
                ),
            ),
        )!!
        assertEquals("2001:db8:0:0:0:0:0:5", message.xorMapped(transaction)?.host)
        assertEquals(4242, message.xorMapped(transaction)?.port)
    }

    @Test
    fun mappedAddressFallbackIsDecoded() {
        val transaction = StunCodec.transactionId()
        val message = StunCodec.parse(
            response(
                transaction,
                listOf(StunCodec.ATTR_MAPPED_ADDRESS to mappedAddress("198.51.100.7", 1234)),
            ),
        )!!
        assertEquals(StunAddress("198.51.100.7", 1234), message.mapped)
    }

    @Test
    fun otherAddressIsDecoded() {
        val transaction = StunCodec.transactionId()
        val message = StunCodec.parse(
            response(
                transaction,
                listOf(StunCodec.ATTR_OTHER_ADDRESS to mappedAddress("198.51.100.8", 443)),
            ),
        )!!
        assertEquals(StunAddress("198.51.100.8", 443), message.otherAddress)
    }

    @Test
    fun errorCodeIsDecoded() {
        val transaction = StunCodec.transactionId()
        val value = byteArrayOf(0, 0, 0x04, 0x14) + "Bad Request".toByteArray()
        val message = StunCodec.parse(
            response(
                transaction,
                listOf(StunCodec.ATTR_ERROR_CODE to value),
                StunCodec.TYPE_BINDING_ERROR,
            ),
        )!!
        assertTrue(message.isError)
        assertEquals("STUN error 420: Bad Request", message.errorText)
    }

    @Test
    fun malformedMessagesAreRejected() {
        assertNull(StunCodec.parse(ByteArray(19)))
        val valid = StunCodec.bindingRequest()
        val wrongCookie = valid.copyOf()
        wrongCookie[4] = 0
        assertNull(StunCodec.parse(wrongCookie))
        val truncated = valid.copyOf(valid.size - 4)
        assertNull(StunCodec.parse(truncated))
    }

    @Test
    fun serverParserAcceptsCommonForms() {
        assertEquals("stun.example.com", StunServer.parse("stun.example.com")?.host)
        assertEquals(3478, StunServer.parse("stun.example.com")?.port)
        assertEquals(19302, StunServer.parse("stun.example.com:19302")?.port)
        assertEquals("2001:db8::1", StunServer.parse("[2001:db8::1]:3478")?.host)
        assertEquals("2001:db8::1", StunServer.parse("stun:2001:db8::1")?.host)
        assertNull(StunServer.parse("http://stun.example.com"))
        assertNull(StunServer.parse("stun.example.com:notaport"))
        assertNull(StunServer.parse(""))
    }

    @Test
    fun builtInServersAreNotMithaqInfrastructure() {
        assertTrue(StunServer.BUILT_IN.isNotEmpty())
        assertEquals("stunserver2025.stunprotocol.org", StunServer.BUILT_IN.first().host)
        assertTrue(StunServer.BUILT_IN.all { !it.host.contains("mithaq", ignoreCase = true) })
        assertTrue(StunServer.BUILT_IN.none { it.host.contains("google", ignoreCase = true) })
    }

    private companion object {
        const val MAGIC = 0x2112A442

        fun readU16(bytes: ByteArray, offset: Int): Int =
            ((bytes[offset].toInt() and 0xff) shl 8) or (bytes[offset + 1].toInt() and 0xff)

        fun readU32(bytes: ByteArray, offset: Int): Int =
            ByteBuffer.wrap(bytes, offset, 4).int

        fun putU16(bytes: ByteArray, offset: Int, value: Int) {
            bytes[offset] = (value ushr 8).toByte()
            bytes[offset + 1] = value.toByte()
        }

        fun putU32(bytes: ByteArray, offset: Int, value: Int) {
            bytes[offset] = (value ushr 24).toByte()
            bytes[offset + 1] = (value ushr 16).toByte()
            bytes[offset + 2] = (value ushr 8).toByte()
            bytes[offset + 3] = value.toByte()
        }
    }
}
