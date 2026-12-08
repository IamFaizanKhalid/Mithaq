package com.iamfaizankhalid.mithaq.core.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.Closeable
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.nio.ByteBuffer
import kotlin.concurrent.thread

class StunClientTest {
    @Test
    fun bindingAgainstLocalServerReturnsObservedAddress() {
        LocalStunServer().use { server ->
            val result = StunClient().bind(
                StunServer("127.0.0.1", server.port),
                1_500,
            )
            assertTrue(result.error, result.success)
            assertEquals("127.0.0.1", result.mapped?.host)
            assertEquals(result.local?.port, result.mapped?.port)
            assertTrue(result.rttMs >= 0)
        }
    }

    @Test
    fun busyOrSilentServerReportsFailureInsteadOfFakeSuccess() {
        val port = runCatching {
            DatagramSocket(0, InetAddress.getByName("127.0.0.1")).use { it.localPort }
        }.getOrThrow()
        val result = StunClient().bind(StunServer("127.0.0.1", port), 250)
        assertFalse(result.success)
        assertNotNull(result.error)
    }

    @Test
    fun unresolvableServerReportsFailure() {
        val result = StunClient().bind(StunServer("invalid.invalid", 3478), 200)
        assertFalse(result.success)
        assertNotNull(result.error)
    }

    @Test
    fun rfc5780ProbesReuseSocketAndDetectFiltering() {
        Rfc5780Server().use { server ->
            val behavior = StunClient().behavior(
                StunServer("127.0.0.1", server.port),
                800,
            )
            // A fresh socket would change the source port and look like
            // port-dependent mapping, so this also guards the same-socket rule.
            assertEquals("Endpoint-independent mapping", behavior.mapping)
            assertEquals(NatConfidence.CONFIRMED, behavior.mappingConfidence)
            assertEquals("Endpoint-independent filtering", behavior.filtering)
            assertEquals(NatConfidence.CONFIRMED, behavior.filteringConfidence)
            assertEquals("Hairpinning observed", behavior.hairpinning)
        }
    }

    @Test
    fun ignoredChangeRequestIsNotReportedAsFiltering() {
        Rfc5780Server(honorChangeRequest = false).use { server ->
            val behavior = StunClient().behavior(
                StunServer("127.0.0.1", server.port),
                800,
            )
            assertEquals("Endpoint-independent mapping", behavior.mapping)
            assertEquals("Not determined", behavior.filtering)
            assertEquals(NatConfidence.UNKNOWN, behavior.filteringConfidence)
            assertTrue(behavior.notes.any { it.contains("probably ignored") })
        }
    }

    private class LocalStunServer : Closeable {
        private val socket = DatagramSocket(0, InetAddress.getByName("127.0.0.1"))
        private val running = java.util.concurrent.atomic.AtomicBoolean(true)
        private val worker = thread(start = true, isDaemon = true) {
            while (running.get()) {
                val buffer = ByteArray(2048)
                val packet = DatagramPacket(buffer, buffer.size)
                val received = runCatching { socket.receive(packet); true }.getOrDefault(false)
                if (!received) break
                val request = StunCodec.parse(buffer.copyOf(packet.length)) ?: continue
                if (request.type != StunCodec.TYPE_BINDING_REQUEST) continue
                val response = success(
                    request.transactionId,
                    packet.address.hostAddress!!,
                    packet.port,
                )
                runCatching {
                    socket.send(
                        DatagramPacket(response, response.size, packet.address, packet.port),
                    )
                }
            }
        }

        val port: Int get() = socket.localPort

        override fun close() {
            running.set(false)
            runCatching { socket.close() }
            worker.join(1_000)
        }

        private fun success(
            transactionId: ByteArray,
            host: String,
            port: Int,
        ): ByteArray {
            val address = InetAddress.getByName(host).address
            val value = ByteArray(4 + address.size)
            value[1] = 0x01.toByte()
            val xPort = port xor (MAGIC ushr 16)
            value[2] = (xPort ushr 8).toByte()
            value[3] = xPort.toByte()
            val mask = ByteArray(20)
            putU32(mask, 0, MAGIC)
            transactionId.copyInto(mask, 4, 0, 12)
            for (index in address.indices) {
                value[4 + index] = (address[index].toInt() xor mask[index].toInt()).toByte()
            }
            val attribute = ByteArray(4 + value.size)
            putU16(attribute, 0, StunCodec.ATTR_XOR_MAPPED_ADDRESS)
            putU16(attribute, 2, value.size)
            value.copyInto(attribute, 4)
            val header = ByteArray(20)
            putU16(header, 0, StunCodec.TYPE_BINDING_SUCCESS)
            putU16(header, 2, attribute.size)
            putU32(header, 4, MAGIC)
            transactionId.copyInto(header, 8, 0, 12)
            return header + attribute
        }
    }

    /** A loopback STUN server with a second address that answers CHANGE-REQUEST. */
    private class Rfc5780Server(
        private val honorChangeRequest: Boolean = true,
    ) : Closeable {
        private val loopback = InetAddress.getByName("127.0.0.1")
        private val primary = DatagramSocket(0, loopback)
        private val alternate = DatagramSocket(0, loopback)
        private val running = java.util.concurrent.atomic.AtomicBoolean(true)
        private val workers = listOf(primary, alternate).map { socket ->
            thread(start = true, isDaemon = true, name = "stun-${socket.localPort}") {
                while (running.get()) {
                    val buffer = ByteArray(2048)
                    val packet = DatagramPacket(buffer, buffer.size)
                    val received = runCatching { socket.receive(packet); true }.getOrDefault(false)
                    if (!received) break
                    val request = StunCodec.parse(buffer.copyOf(packet.length)) ?: continue
                    if (request.type != StunCodec.TYPE_BINDING_REQUEST) continue
                    val flags = request.attributes[StunCodec.ATTR_CHANGE_REQUEST]
                        ?.takeIf { it.size >= 4 }
                        ?.let { it[3].toInt() and 0x06 }
                        ?: 0
                    val sender = if (flags != 0 && honorChangeRequest) alternate else socket
                    val response = success(
                        request.transactionId,
                        packet.address.hostAddress!!,
                        packet.port,
                        StunAddress("127.0.0.1", alternate.localPort),
                    )
                    runCatching {
                        sender.send(
                            DatagramPacket(response, response.size, packet.address, packet.port),
                        )
                    }
                }
            }
        }

        val port: Int get() = primary.localPort

        override fun close() {
            running.set(false)
            runCatching { primary.close() }
            runCatching { alternate.close() }
            workers.forEach { it.join(1_000) }
        }

        private fun success(
            transactionId: ByteArray,
            mappedHost: String,
            mappedPort: Int,
            other: StunAddress,
        ): ByteArray {
            val attributes = listOf(
                StunCodec.ATTR_XOR_MAPPED_ADDRESS to xorAddress(
                    mappedHost,
                    mappedPort,
                    transactionId,
                ),
                StunCodec.ATTR_OTHER_ADDRESS to plainAddress(other.host, other.port),
            ).fold(ByteArray(0)) { acc, (type, value) ->
                acc + attribute(type, value)
            }
            val header = ByteArray(20)
            putU16(header, 0, StunCodec.TYPE_BINDING_SUCCESS)
            putU16(header, 2, attributes.size)
            putU32(header, 4, MAGIC)
            transactionId.copyInto(header, 8, 0, 12)
            return header + attributes
        }

        private fun xorAddress(host: String, port: Int, transactionId: ByteArray): ByteArray {
            val address = InetAddress.getByName(host).address
            val value = ByteArray(4 + address.size)
            value[1] = 0x01.toByte()
            val xPort = port xor (MAGIC ushr 16)
            value[2] = (xPort ushr 8).toByte()
            value[3] = xPort.toByte()
            val mask = ByteArray(20)
            putU32(mask, 0, MAGIC)
            transactionId.copyInto(mask, 4, 0, 12)
            for (index in address.indices) {
                value[4 + index] = (address[index].toInt() xor mask[index].toInt()).toByte()
            }
            return value
        }

        private fun plainAddress(host: String, port: Int): ByteArray {
            val address = InetAddress.getByName(host).address
            val value = ByteArray(4 + address.size)
            value[1] = 0x01.toByte()
            value[2] = (port ushr 8).toByte()
            value[3] = port.toByte()
            address.copyInto(value, 4)
            return value
        }

        private fun attribute(type: Int, value: ByteArray): ByteArray {
            val padded = (value.size + 3) and -4
            val out = ByteArray(4 + padded)
            putU16(out, 0, type)
            putU16(out, 2, value.size)
            value.copyInto(out, 4)
            return out
        }
    }

    private companion object {
        const val MAGIC = 0x2112A442

        fun putU16(bytes: ByteArray, offset: Int, value: Int) {
            bytes[offset] = (value ushr 8).toByte()
            bytes[offset + 1] = value.toByte()
        }

        fun putU32(bytes: ByteArray, offset: Int, value: Int) {
            ByteBuffer.wrap(bytes, offset, 4).putInt(value)
        }
    }
}
