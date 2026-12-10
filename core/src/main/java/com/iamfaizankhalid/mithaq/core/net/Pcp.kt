package com.iamfaizankhalid.mithaq.core.net

import java.net.InetAddress
import java.util.concurrent.ThreadLocalRandom

/** A successful PCP MAP answer. */
data class PcpMapping(
    val externalPort: Int,
    val externalAddress: String?,
    val lifetimeSeconds: Long,
    val nonce: ByteArray,
)

/**
 * Minimal PCP (RFC 6887) MAP client. PCP is the successor to NAT-PMP and is
 * supported by more routers than the older protocol, including IGDv2 devices.
 * Only the MAP opcode is needed: create a mapping, then delete it by sending
 * the same nonce with a zero lifetime.
 */
object Pcp {
    const val VERSION = 2
    const val OPCODE_MAP = 1

    private const val HEADER = 24
    private const val MAP_DATA = 36
    private const val REQUEST_SIZE = HEADER + MAP_DATA

    fun request(
        localIpv4: String,
        protocol: String,
        internalPort: Int,
        suggestedExternalPort: Int = internalPort,
        lifetimeSeconds: Long,
        nonce: ByteArray = randomNonce(),
    ): ByteArray {
        require(nonce.size == 12) { "PCP nonce must be 12 bytes" }
        val out = ByteArray(REQUEST_SIZE)
        out[0] = VERSION.toByte()
        out[1] = OPCODE_MAP.toByte()
        putUInt32(out, 4, lifetimeSeconds)
        ipv4Mapped(localIpv4)?.copyInto(out, 8)
            ?: throw IllegalArgumentException("Not an IPv4 address: $localIpv4")
        nonce.copyInto(out, 24)
        out[36] = if (protocol == "UDP") 17 else 6
        putUInt16(out, 40, internalPort)
        putUInt16(out, 42, suggestedExternalPort)
        // Suggested external IP stays all zero, meaning "any".
        return out
    }

    /** Sends lifetime zero with the original nonce and internal port. */
    fun delete(
        localIpv4: String,
        protocol: String,
        internalPort: Int,
        nonce: ByteArray,
    ): ByteArray = request(
        localIpv4 = localIpv4,
        protocol = protocol,
        internalPort = internalPort,
        suggestedExternalPort = 0,
        lifetimeSeconds = 0,
        nonce = nonce,
    )

    fun parseResponse(bytes: ByteArray, expectedNonce: ByteArray): PcpMapping? {
        if (bytes.size < HEADER + MAP_DATA) return null
        if (bytes[0].toInt() and 0xff != VERSION) return null
        val opcode = bytes[1].toInt() and 0xff
        // The response bit must be set and it must answer MAP.
        if (opcode and 0x80 == 0) return null
        if (opcode and 0x7f != OPCODE_MAP) return null
        val result = bytes[3].toInt() and 0xff
        if (result != 0) return null
        val nonce = bytes.copyOfRange(24, 36)
        if (!nonce.contentEquals(expectedNonce)) return null
        val lifetime = uint32(bytes, 4)
        val internalPort = uint16(bytes, 40)
        val externalPort = uint16(bytes, 42)
        if (internalPort == 0 || externalPort == 0) return null
        val externalAddress = addressAt(bytes, 44)
        return PcpMapping(
            externalPort = externalPort,
            externalAddress = externalAddress,
            lifetimeSeconds = lifetime,
            nonce = nonce,
        )
    }

    fun randomNonce(): ByteArray = ByteArray(12).also {
        ThreadLocalRandom.current().nextBytes(it)
    }

    /** IPv4-mapped IPv6 form used by PCP for an IPv4 client. */
    fun ipv4Mapped(address: String): ByteArray? {
        val parsed = runCatching { InetAddress.getByName(address) }.getOrNull() ?: return null
        val bytes = parsed.address
        if (bytes.size == 4) {
            return ByteArray(16).also {
                it[10] = 0xff.toByte()
                it[11] = 0xff.toByte()
                bytes.copyInto(it, 12)
            }
        }
        if (bytes.size == 16) return bytes
        return null
    }

    private fun addressAt(bytes: ByteArray, offset: Int): String? {
        val raw = bytes.copyOfRange(offset, offset + 16)
        if (raw.all { it.toInt() == 0 }) return null
        // An IPv4-mapped address is the common case on a home router.
        val mapped = raw.take(10).all { it.toInt() == 0 } &&
            raw[10].toInt() and 0xff == 0xff &&
            raw[11].toInt() and 0xff == 0xff
        val address = runCatching { InetAddress.getByAddress(raw) }.getOrNull() ?: return null
        if (mapped) {
            return (address as? java.net.Inet4Address)?.hostAddress
        }
        val host = address.hostAddress ?: return null
        return if (host.contains(':')) host.substringBefore('%') else host
    }

    private fun putUInt16(bytes: ByteArray, offset: Int, value: Int) {
        bytes[offset] = (value ushr 8).toByte()
        bytes[offset + 1] = value.toByte()
    }

    private fun putUInt32(bytes: ByteArray, offset: Int, value: Long) {
        bytes[offset] = (value ushr 24).toByte()
        bytes[offset + 1] = (value ushr 16).toByte()
        bytes[offset + 2] = (value ushr 8).toByte()
        bytes[offset + 3] = value.toByte()
    }

    private fun uint16(bytes: ByteArray, offset: Int): Int =
        ((bytes[offset].toInt() and 0xff) shl 8) or (bytes[offset + 1].toInt() and 0xff)

    private fun uint32(bytes: ByteArray, offset: Int): Long =
        ((bytes[offset].toLong() and 0xff) shl 24) or
            ((bytes[offset + 1].toLong() and 0xff) shl 16) or
            ((bytes[offset + 2].toLong() and 0xff) shl 8) or
            (bytes[offset + 3].toLong() and 0xff)
}
