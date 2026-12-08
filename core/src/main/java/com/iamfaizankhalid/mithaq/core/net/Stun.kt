package com.iamfaizankhalid.mithaq.core.net

import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.SocketTimeoutException
import java.security.SecureRandom

/** A STUN endpoint. No Mithaq-owned server is ever included here. */
data class StunServer(
    val host: String,
    val port: Int = 3478,
    val builtIn: Boolean = false,
) {
    fun label(): String = if (host.contains(':')) "[$host]:$port" else "$host:$port"

    override fun toString(): String = label()

    companion object {
        /**
         * Optional, widely used public STUN servers. They are offered only as
         * pickable presets; nothing contacts them unless the user enables STUN
         * and explicitly runs a diagnostic.
         */
        val BUILT_IN: List<StunServer> = listOf(
            StunServer("stunserver2025.stunprotocol.org", 3478, true),
            StunServer("stun.cloudflare.com", 3478, true),
            StunServer("stun.nextcloud.com", 3478, true),
        )

        /** Accepts host, host:port, [ipv6]:port and the stun: scheme. */
        fun parse(value: String): StunServer? {
            var text = value.trim()
            if (text.isEmpty()) return null
            if (text.startsWith("stun:", ignoreCase = true)) text = text.substring(5).trim()
            if (text.contains("://")) return null
            var host: String
            var port = 3478
            if (text.startsWith("[")) {
                val end = text.indexOf(']')
                if (end <= 1) return null
                host = text.substring(1, end)
                val rest = text.substring(end + 1)
                if (rest.isNotEmpty()) {
                    if (!rest.startsWith(":")) return null
                    port = rest.substring(1).toIntOrNull() ?: return null
                }
            } else if (text.count { it == ':' } == 1) {
                host = text.substringBefore(':')
                port = text.substringAfter(':').toIntOrNull() ?: return null
            } else {
                // A bare IPv6 literal, or a hostname without a port.
                host = text
            }
            if (host.isBlank() || port !in 1..65535) return null
            if (host.any { it.isWhitespace() || it == '/' }) return null
            return StunServer(host, port, false)
        }
    }
}

data class StunAddress(val host: String, val port: Int) {
    fun label(): String = if (host.contains(':')) "[$host]:$port" else "$host:$port"

    override fun toString(): String = label()
}

/**
 * One result of a Binding request. [mapped] is what the STUN server observed;
 * [local] is the socket address on this device. A failed test keeps [mapped]
 * null and puts a short reason in [error].
 */
data class StunBinding(
    val server: StunServer,
    val local: StunAddress?,
    val mapped: StunAddress?,
    val otherAddress: StunAddress?,
    val responseOrigin: StunAddress?,
    val rttMs: Long,
    val error: String? = null,
    /** Actual source of the datagram, which may differ after CHANGE-REQUEST. */
    val receivedFrom: StunAddress? = null,
) {
    val success: Boolean get() = mapped != null && error == null
}

/** RFC 5780 observations. Strings are intentional: confidence travels with them. */
data class StunBehavior(
    val mapping: String,
    val mappingConfidence: NatConfidence,
    val filtering: String,
    val filteringConfidence: NatConfidence,
    val hairpinning: String,
    val hairpinConfidence: NatConfidence,
    val notes: List<String> = emptyList(),
)

/** RFC 5389 message codec, kept free of Android so it can be unit tested. */
object StunCodec {
    const val TYPE_BINDING_REQUEST = 0x0001
    const val TYPE_BINDING_SUCCESS = 0x0101
    const val TYPE_BINDING_ERROR = 0x0111
    const val ATTR_MAPPED_ADDRESS = 0x0001
    const val ATTR_CHANGE_REQUEST = 0x0003
    const val ATTR_SOURCE_ADDRESS = 0x0004
    const val ATTR_CHANGED_ADDRESS = 0x0005
    const val ATTR_ERROR_CODE = 0x0009
    const val ATTR_XOR_MAPPED_ADDRESS = 0x0020
    const val ATTR_RESPONSE_ORIGIN = 0x802b
    const val ATTR_OTHER_ADDRESS = 0x802c

    private const val MAGIC_COOKIE = 0x2112A442
    private val random = SecureRandom()

    fun transactionId(): ByteArray = ByteArray(12).also(random::nextBytes)

    fun bindingRequest(
        transactionId: ByteArray = transactionId(),
        changeIp: Boolean = false,
        changePort: Boolean = false,
    ): ByteArray {
        val attributes = if (changeIp || changePort) {
            var flags = 0
            if (changeIp) flags = flags or 0x04
            if (changePort) flags = flags or 0x02
            val value = byteArrayOf(0, 0, 0, flags.toByte())
            attribute(ATTR_CHANGE_REQUEST, value)
        } else {
            ByteArray(0)
        }
        val length = attributes.size
        val message = ByteArray(20 + length)
        putU16(message, 0, TYPE_BINDING_REQUEST)
        putU16(message, 2, length)
        putU32(message, 4, MAGIC_COOKIE)
        transactionId.copyInto(message, 8, 0, 12)
        attributes.copyInto(message, 20)
        return message
    }

    data class StunMessage(
        val type: Int,
        val transactionId: ByteArray,
        val attributes: Map<Int, ByteArray>,
    ) {
        val isSuccess: Boolean get() = type == TYPE_BINDING_SUCCESS
        val isError: Boolean get() = type == TYPE_BINDING_ERROR

        val mapped: StunAddress?
            get() = attributes[ATTR_MAPPED_ADDRESS]?.let { decodeAddress(it, null) }

        fun xorMapped(transactionId: ByteArray): StunAddress? =
            attributes[ATTR_XOR_MAPPED_ADDRESS]?.let { decodeAddress(it, transactionId) }

        val otherAddress: StunAddress?
            get() = (attributes[ATTR_OTHER_ADDRESS] ?: attributes[ATTR_CHANGED_ADDRESS])
                ?.let { decodeAddress(it, null) }

        val responseOrigin: StunAddress?
            get() = (attributes[ATTR_RESPONSE_ORIGIN] ?: attributes[ATTR_SOURCE_ADDRESS])
                ?.let { decodeAddress(it, null) }

        val errorText: String?
            get() {
                val value = attributes[ATTR_ERROR_CODE] ?: return null
                if (value.size < 4) return "STUN error"
                val code = (value[2].toInt() and 0x07) * 100 + (value[3].toInt() and 0xff)
                val reason = value.copyOfRange(4, value.size)
                    .toString(Charsets.UTF_8)
                    .trim { it <= ' ' || it == '\u0000' }
                return if (reason.isEmpty()) "STUN error $code" else "STUN error $code: $reason"
            }
    }

    fun parse(data: ByteArray): StunMessage? {
        if (data.size < 20) return null
        val type = readU16(data, 0)
        val length = readU16(data, 2)
        if (length < 0 || data.size < 20 + length) return null
        if (readU32(data, 4) != MAGIC_COOKIE) return null
        val transactionId = data.copyOfRange(8, 20)
        val attributes = LinkedHashMap<Int, ByteArray>()
        var offset = 20
        val end = 20 + length
        while (offset + 4 <= end) {
            val attrType = readU16(data, offset)
            val attrLength = readU16(data, offset + 2)
            val valueStart = offset + 4
            if (attrLength < 0 || valueStart + attrLength > end) return null
            attributes[attrType] = data.copyOfRange(valueStart, valueStart + attrLength)
            offset = valueStart + ((attrLength + 3) and -4)
        }
        return StunMessage(type, transactionId, attributes)
    }

    private fun attribute(type: Int, value: ByteArray): ByteArray {
        val padded = (value.size + 3) and -4
        val out = ByteArray(4 + padded)
        putU16(out, 0, type)
        putU16(out, 2, value.size)
        value.copyInto(out, 4)
        return out
    }

    private fun decodeAddress(value: ByteArray, xorTransactionId: ByteArray?): StunAddress? {
        if (value.size < 4) return null
        val family = value[1].toInt() and 0xff
        var port = readU16(value, 2)
        val addressBytes: ByteArray
        when (family) {
            0x01 -> {
                if (value.size < 8) return null
                addressBytes = value.copyOfRange(4, 8)
            }
            0x02 -> {
                if (value.size < 20) return null
                addressBytes = value.copyOfRange(4, 20)
            }
            else -> return null
        }
        if (xorTransactionId != null) {
            val mask = ByteArray(20)
            putU32(mask, 0, MAGIC_COOKIE)
            xorTransactionId.copyInto(mask, 4, 0, 12)
            port = port xor (MAGIC_COOKIE ushr 16)
            for (index in addressBytes.indices) {
                addressBytes[index] = (addressBytes[index].toInt() xor mask[index].toInt()).toByte()
            }
        }
        val host = runCatching { InetAddress.getByAddress(addressBytes).hostAddress }.getOrNull()
            ?: return null
        return StunAddress(host.substringBefore('%'), port)
    }

    private fun readU16(bytes: ByteArray, offset: Int): Int =
        ((bytes[offset].toInt() and 0xff) shl 8) or (bytes[offset + 1].toInt() and 0xff)

    private fun readU32(bytes: ByteArray, offset: Int): Int =
        ((bytes[offset].toInt() and 0xff) shl 24) or
            ((bytes[offset + 1].toInt() and 0xff) shl 16) or
            ((bytes[offset + 2].toInt() and 0xff) shl 8) or
            (bytes[offset + 3].toInt() and 0xff)

    private fun putU16(bytes: ByteArray, offset: Int, value: Int) {
        bytes[offset] = (value ushr 8).toByte()
        bytes[offset + 1] = value.toByte()
    }

    private fun putU32(bytes: ByteArray, offset: Int, value: Int) {
        bytes[offset] = (value ushr 24).toByte()
        bytes[offset + 1] = (value ushr 16).toByte()
        bytes[offset + 2] = (value ushr 8).toByte()
        bytes[offset + 3] = value.toByte()
    }
}

/** Transport seam so policy and cancellation can be tested without a network. */
interface StunProbe {
    fun bind(server: StunServer, timeoutMs: Long): StunBinding
    fun behavior(server: StunServer, timeoutMs: Long): StunBehavior
}

/**
 * Standards-based STUN client. It only sends RFC 5389 Binding requests and,
 * when the server advertises an alternate address, the RFC 5780 probes needed
 * to describe mapping and filtering behaviour. It does not publish anything
 * and does not run in the background.
 */
class StunClient : StunProbe {
    override fun bind(server: StunServer, timeoutMs: Long): StunBinding =
        DatagramSocket().use { socket ->
            bindOn(socket, server, timeoutMs)
        }

    override fun behavior(server: StunServer, timeoutMs: Long): StunBehavior {
        val notes = mutableListOf<String>()
        // RFC 5780 mapping probes must reuse the same local socket, otherwise
        // the local port changes and the mappings are not comparable.
        return DatagramSocket().use { socket ->
            val primary = runCatching { bindOn(socket, server, timeoutMs) }.getOrElse { error ->
                return@use StunBehavior(
                    mapping = "Not determined",
                    mappingConfidence = NatConfidence.UNKNOWN,
                    filtering = "Not determined",
                    filteringConfidence = NatConfidence.UNKNOWN,
                    hairpinning = "Not tested",
                    hairpinConfidence = NatConfidence.UNKNOWN,
                    notes = listOf(error.message ?: "STUN probe failed"),
                )
            }
            if (!primary.success) {
                return@use StunBehavior(
                    mapping = "Not determined",
                    mappingConfidence = NatConfidence.UNKNOWN,
                    filtering = "Not determined",
                    filteringConfidence = NatConfidence.UNKNOWN,
                    hairpinning = "Not tested",
                    hairpinConfidence = NatConfidence.UNKNOWN,
                    notes = listOf(primary.error ?: "No STUN response"),
                )
            }
            val other = primary.otherAddress
            val mapping = if (other != null) {
                testMapping(socket, server, other, primary.mapped, timeoutMs, notes)
            } else {
                notes += "The server did not advertise an alternate address; mapping behaviour was not tested."
                StunBehavior(
                    mapping = "Not determined",
                    mappingConfidence = NatConfidence.UNKNOWN,
                    filtering = "Not determined",
                    filteringConfidence = NatConfidence.UNKNOWN,
                    hairpinning = "Not tested",
                    hairpinConfidence = NatConfidence.UNKNOWN,
                )
            }
            // CHANGE-REQUEST does not require OTHER-ADDRESS, so filtering can
            // still be measured on a server that only changes its reply source.
            val filtering = testFiltering(primary, server, timeoutMs, notes)
            val hairpin = testHairpinning(server, timeoutMs, notes)
            mapping.copy(
                filtering = filtering.first,
                filteringConfidence = filtering.second,
                hairpinning = hairpin.first,
                hairpinConfidence = hairpin.second,
                notes = notes,
            )
        }
    }

    private fun testMapping(
        socket: DatagramSocket,
        server: StunServer,
        other: StunAddress,
        primaryMapped: StunAddress?,
        timeoutMs: Long,
        notes: MutableList<String>,
    ): StunBehavior {
        if (primaryMapped == null) {
            return StunBehavior(
                "Not determined",
                NatConfidence.UNKNOWN,
                "Not determined",
                NatConfidence.UNKNOWN,
                "Not tested",
                NatConfidence.UNKNOWN,
            )
        }
        // Test II: same socket, different destination address and port.
        val alternate = runCatching { bindTo(socket, other, timeoutMs) }.getOrNull()
        if (alternate?.success != true) {
            notes += "The alternate mapping did not answer; mapping behaviour is unknown."
            return StunBehavior(
                "Not determined",
                NatConfidence.UNKNOWN,
                "Not determined",
                NatConfidence.UNKNOWN,
                "Not tested",
                NatConfidence.UNKNOWN,
            )
        }
        if (alternate.mapped == primaryMapped) {
            return StunBehavior(
                "Endpoint-independent mapping",
                NatConfidence.CONFIRMED,
                "Not determined",
                NatConfidence.UNKNOWN,
                "Not tested",
                NatConfidence.UNKNOWN,
            )
        }
        val sameHost = resolve(server)?.hostAddress?.substringBefore('%') ?: server.host
        if (other.host == sameHost) {
            // Only the destination port changed, so this shows port sensitivity
            // but cannot separate address-dependence from port-dependence.
            notes += "The server's alternate endpoint only changes the port, so address " +
                "dependence was not tested."
            return StunBehavior(
                "Destination-port-dependent mapping",
                NatConfidence.ESTIMATED,
                "Not determined",
                NatConfidence.UNKNOWN,
                "Not tested",
                NatConfidence.UNKNOWN,
            )
        }
        // Test III: alternate address, primary port, still the same socket.
        val tertiary = runCatching {
            bindTo(socket, StunAddress(other.host, server.port), timeoutMs)
        }.getOrNull()
        return when {
            tertiary?.success == true && tertiary.mapped == primaryMapped ->
                StunBehavior(
                    "Address-dependent mapping",
                    NatConfidence.ESTIMATED,
                    "Not determined",
                    NatConfidence.UNKNOWN,
                    "Not tested",
                    NatConfidence.UNKNOWN,
                )
            tertiary?.success == true ->
                StunBehavior(
                    "Address-and-port-dependent mapping",
                    NatConfidence.ESTIMATED,
                    "Not determined",
                    NatConfidence.UNKNOWN,
                    "Not tested",
                    NatConfidence.UNKNOWN,
                )
            else -> {
                notes += "Mapping changed, but the third mapping probe did not answer."
                StunBehavior(
                    "Mapping changes with destination",
                    NatConfidence.ESTIMATED,
                    "Not determined",
                    NatConfidence.UNKNOWN,
                    "Not tested",
                    NatConfidence.UNKNOWN,
                )
            }
        }
    }

    private fun testFiltering(
        primary: StunBinding,
        server: StunServer,
        timeoutMs: Long,
        notes: MutableList<String>,
    ): Pair<String, NatConfidence> {
        val changeBoth = runCatching {
            DatagramSocket().use { socket ->
                bindOn(socket, server, timeoutMs, changeIp = true, changePort = true)
            }
        }.getOrNull()
        if (changeBoth?.success == true && movedSource(changeBoth, primary)) {
            return "Endpoint-independent filtering" to NatConfidence.CONFIRMED
        }
        if (changeBoth?.error?.contains("error", ignoreCase = true) == true) {
            notes += "The server rejected CHANGE-REQUEST; filtering was not tested."
            return "Not determined" to NatConfidence.UNKNOWN
        }
        val changePort = runCatching {
            DatagramSocket().use { socket ->
                bindOn(socket, server, timeoutMs, changePort = true)
            }
        }.getOrNull()
        if (changePort?.success == true && movedSource(changePort, primary)) {
            return "Address-dependent filtering" to NatConfidence.ESTIMATED
        }
        if (changeBoth?.success == true || changePort?.success == true) {
            notes += "The server answered CHANGE-REQUEST from the same address, so the " +
                "request was probably ignored; filtering was not tested."
            return "Not determined" to NatConfidence.UNKNOWN
        }
        if (changePort?.error?.contains("error", ignoreCase = true) == true) {
            notes += "The server rejected CHANGE-REQUEST; filtering was not tested."
            return "Not determined" to NatConfidence.UNKNOWN
        }
        notes += "The server did not answer CHANGE-REQUEST probes; filtering cannot be " +
            "distinguished from a server that does not support them."
        return "Not determined" to NatConfidence.UNKNOWN
    }

    /** True when the reply source differs from the normal server endpoint. */
    private fun movedSource(binding: StunBinding, primary: StunBinding): Boolean {
        val from = binding.receivedFrom ?: return false
        val original = primary.receivedFrom ?: return false
        return from.host != original.host || from.port != original.port
    }

    private fun testHairpinning(
        server: StunServer,
        timeoutMs: Long,
        notes: MutableList<String>,
    ): Pair<String, NatConfidence> {
        val first = DatagramSocket()
        val second = DatagramSocket()
        try {
            val a = bindOn(first, server, timeoutMs)
            val b = bindOn(second, server, timeoutMs)
            if (!a.success || !b.success || a.mapped == null || b.mapped == null) {
                return "Not tested" to NatConfidence.UNKNOWN
            }
            if (a.mapped == b.mapped) {
                notes += "Both sockets received the same public mapping; hairpinning behaviour is ambiguous."
                return "Inconclusive" to NatConfidence.UNKNOWN
            }
            drain(second)
            val transaction = StunCodec.transactionId()
            val request = StunCodec.bindingRequest(transaction)
            val destination = b.mapped!!
            val address = runCatching { InetAddress.getByName(destination.host) }.getOrNull()
                ?: return "Not tested" to NatConfidence.UNKNOWN
            runCatching {
                first.send(DatagramPacket(request, request.size, address, destination.port))
            }.onFailure {
                notes += "The hairpin probe could not be sent."
                return "Not tested" to NatConfidence.UNKNOWN
            }
            val deadline = System.currentTimeMillis() + timeoutMs
            while (System.currentTimeMillis() < deadline) {
                val buffer = ByteArray(1024)
                val packet = DatagramPacket(buffer, buffer.size)
                second.soTimeout = (deadline - System.currentTimeMillis()).toInt().coerceAtLeast(100)
                val received = runCatching { second.receive(packet); true }.getOrDefault(false)
                if (!received) break
                val message = StunCodec.parse(packet.data.copyOf(packet.length)) ?: continue
                if (message.transactionId.contentEquals(transaction)) {
                    return "Hairpinning observed" to NatConfidence.ESTIMATED
                }
            }
            notes += "The router did not loop the probe back; hairpinning may be blocked."
            return "Not observed" to NatConfidence.ESTIMATED
        } finally {
            runCatching { first.close() }
            runCatching { second.close() }
        }
    }

    private fun bindOn(
        socket: DatagramSocket,
        server: StunServer,
        timeoutMs: Long,
        changeIp: Boolean = false,
        changePort: Boolean = false,
    ): StunBinding {
        val target = resolve(server)
            ?: return StunBinding(
                server,
                null,
                null,
                null,
                null,
                0,
                "Could not resolve ${server.host}",
            )
        val transaction = StunCodec.transactionId()
        val request = StunCodec.bindingRequest(transaction, changeIp, changePort)
        val started = System.currentTimeMillis()
        val deadline = started + timeoutMs
        val local = localAddress(socket, target, server.port)
        var lastError: String? = null
        repeat(2) {
            if (System.currentTimeMillis() >= deadline) return@repeat
            runCatching {
                socket.send(DatagramPacket(request, request.size, target, server.port))
            }.onFailure {
                lastError = it.message ?: "Could not send the STUN request"
                return@repeat
            }
            while (System.currentTimeMillis() < deadline) {
                val buffer = ByteArray(1024)
                val packet = DatagramPacket(buffer, buffer.size)
                socket.soTimeout = (deadline - System.currentTimeMillis())
                    .toInt()
                    .coerceIn(100, timeoutMs.toInt().coerceAtLeast(100))
                val received = runCatching { socket.receive(packet); true }
                    .getOrElse { error ->
                        if (error !is SocketTimeoutException) {
                            lastError = error.message ?: "STUN receive failed"
                        }
                        false
                    }
                if (!received) break
                val message = StunCodec.parse(packet.data.copyOf(packet.length))
                if (message == null) {
                    lastError = "Malformed STUN response"
                    continue
                }
                if (!message.transactionId.contentEquals(transaction)) continue
                val from = StunAddress(
                    packet.address.hostAddress?.substringBefore('%') ?: "unknown",
                    packet.port,
                )
                if (message.isError) {
                    return StunBinding(
                        server = server,
                        local = local,
                        mapped = null,
                        otherAddress = message.otherAddress,
                        responseOrigin = message.responseOrigin,
                        rttMs = System.currentTimeMillis() - started,
                        error = message.errorText,
                        receivedFrom = from,
                    )
                }
                if (!message.isSuccess) continue
                val mapped = message.xorMapped(transaction) ?: message.mapped
                return StunBinding(
                    server = server,
                    local = local,
                    mapped = mapped,
                    otherAddress = message.otherAddress,
                    responseOrigin = message.responseOrigin,
                    rttMs = System.currentTimeMillis() - started,
                    error = if (mapped == null) "The STUN response had no mapped address" else null,
                    receivedFrom = from,
                )
            }
        }
        return StunBinding(
            server,
            local,
            null,
            null,
            null,
            System.currentTimeMillis() - started,
            lastError ?: "No STUN response from ${server.label()}",
        )
    }

    private fun bindTo(socket: DatagramSocket, address: StunAddress, timeoutMs: Long): StunBinding {
        val target = runCatching { InetAddress.getByName(address.host) }.getOrNull()
            ?: return StunBinding(
                StunServer(address.host, address.port),
                null,
                null,
                null,
                null,
                0,
                "Could not resolve ${address.host}",
            )
        val server = StunServer(address.host, address.port)
        return bindOn(socket, server, timeoutMs)
    }

    private fun localAddress(
        socket: DatagramSocket,
        target: InetAddress,
        port: Int,
    ): StunAddress? {
        val direct = runCatching {
            val value = socket.localAddress
            if (value != null && !value.isAnyLocalAddress) {
                StunAddress(value.hostAddress?.substringBefore('%') ?: return@runCatching null, socket.localPort)
            } else {
                null
            }
        }.getOrNull()
        if (direct != null) return direct
        // An unconnected DatagramSocket reports 0.0.0.0. A short-lived connected
        // socket reveals the source interface without changing the probe socket.
        return runCatching {
            DatagramSocket().use { probe ->
                probe.connect(target, port)
                StunAddress(
                    probe.localAddress.hostAddress?.substringBefore('%') ?: return@runCatching null,
                    socket.localPort,
                )
            }
        }.getOrNull()
    }

    private fun resolve(server: StunServer): InetAddress? = runCatching {
        val all = InetAddress.getAllByName(server.host)
        all.firstOrNull { it is Inet4Address }
            ?: all.firstOrNull { it is Inet6Address }
            ?: all.firstOrNull()
    }.getOrNull()

    private fun drain(socket: DatagramSocket) {
        socket.soTimeout = 80
        repeat(8) {
            val buffer = ByteArray(1024)
            val packet = DatagramPacket(buffer, buffer.size)
            if (!runCatching { socket.receive(packet); true }.getOrDefault(false)) return
        }
    }
}

/** How a claim was reached: measured, inferred, or not available. */
enum class NatConfidence(val label: String) {
    CONFIRMED("Confirmed"),
    ESTIMATED("Estimated"),
    UNKNOWN("Unknown"),
}
