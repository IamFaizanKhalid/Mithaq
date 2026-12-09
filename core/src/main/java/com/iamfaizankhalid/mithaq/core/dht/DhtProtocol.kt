package com.iamfaizankhalid.mithaq.core.dht

import com.iamfaizankhalid.mithaq.core.contacts.Endpoint
import com.iamfaizankhalid.mithaq.core.identity.ContactId
import com.iamfaizankhalid.mithaq.core.util.secureEquals
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.InetAddress

/**
 * Compact wire format for the Mithaq discovery DHT.
 *
 * Every datagram carries the sender's node ID. Address records carry only a
 * public identity key, transport endpoints, an optional Iroh ticket and an
 * expiry. No names, contact lists, messages or application data are encoded.
 */
object DhtCodec {
    const val VERSION: Byte = 1
    const val MAX_DATAGRAM = 1_400

    const val PING = 1
    const val PONG = 2
    const val FIND_NODE = 3
    const val NODES = 4
    const val STORE = 5
    const val STORED = 6
    const val GET = 7
    const val VALUE = 8
    const val ERROR = 9

    private val MAGIC = byteArrayOf(0x4D, 0x54, 0x48, 0x51) // "MTHQ"

    fun isResponse(type: Int): Boolean =
        type == PONG || type == NODES || type == STORED || type == VALUE || type == ERROR

    fun encode(packet: DhtPacket): ByteArray {
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use { out ->
            out.write(MAGIC)
            out.writeByte(VERSION.toInt())
            out.writeByte(packet.type)
            out.writeShort(packet.transaction and 0xffff)
            out.write(packet.sender.bytes)
            when (packet.type) {
                PING, PONG -> Unit
                FIND_NODE, GET -> out.write((packet.target ?: NodeId.ZERO).bytes)
                NODES -> {
                    val nodes = packet.nodes.take(MAX_NODES)
                    out.writeByte(nodes.size)
                    nodes.forEach { node ->
                        out.write(node.id.bytes)
                        writeEndpoint(out, node.endpoint)
                    }
                }
                STORE -> {
                    val record = packet.record?.encode() ?: ByteArray(0)
                    out.writeShort(record.size)
                    out.write(record)
                }
                STORED -> out.writeByte(packet.status)
                VALUE -> {
                    val record = packet.record?.encode() ?: ByteArray(0)
                    out.writeByte(packet.status)
                    out.writeShort(record.size)
                    out.write(record)
                }
                ERROR -> {
                    out.writeByte(packet.status)
                    val text = (packet.error ?: "").toByteArray(Charsets.UTF_8)
                    out.writeShort(text.size.coerceAtMost(MAX_ERROR))
                    out.write(text, 0, text.size.coerceAtMost(MAX_ERROR))
                }
                else -> throw IllegalArgumentException("unknown DHT message type")
            }
        }
        return bytes.toByteArray()
    }

    fun decode(data: ByteArray): DhtPacket? = runCatching {
        if (data.size < MAGIC.size + 1 + 1 + 2 + NodeId.SIZE) return null
        DataInputStream(ByteArrayInputStream(data)).use { input ->
            val magic = ByteArray(MAGIC.size)
            input.readFully(magic)
            if (!magic.contentEquals(MAGIC)) return null
            if (input.readUnsignedByte().toByte() != VERSION) return null
            val type = input.readUnsignedByte()
            val transaction = input.readUnsignedShort()
            val senderBytes = ByteArray(NodeId.SIZE)
            input.readFully(senderBytes)
            val sender = NodeId.fromBytes(senderBytes)
            var target: NodeId? = null
            var nodes: List<DhtNodeInfo> = emptyList()
            var record: DhtRecord? = null
            var status = 0
            var error: String? = null
            when (type) {
                PING, PONG -> Unit
                FIND_NODE, GET -> {
                    val targetBytes = ByteArray(NodeId.SIZE)
                    input.readFully(targetBytes)
                    target = NodeId.fromBytes(targetBytes)
                }
                NODES -> {
                    val count = input.readUnsignedByte().coerceAtMost(MAX_NODES)
                    val list = ArrayList<DhtNodeInfo>(count)
                    repeat(count) {
                        val idBytes = ByteArray(NodeId.SIZE)
                        input.readFully(idBytes)
                        val endpoint = readEndpoint(input) ?: return null
                        list += DhtNodeInfo(NodeId.fromBytes(idBytes), endpoint)
                    }
                    nodes = list
                }
                STORE -> {
                    val size = input.readUnsignedShort()
                    if (size <= 0 || size > MAX_RECORD) return null
                    val recordBytes = ByteArray(size)
                    input.readFully(recordBytes)
                    record = DhtRecord.decode(recordBytes) ?: return null
                }
                STORED -> status = input.readUnsignedByte()
                VALUE -> {
                    status = input.readUnsignedByte()
                    val size = input.readUnsignedShort()
                    if (size > 0) {
                        if (size > MAX_RECORD) return null
                        val recordBytes = ByteArray(size)
                        input.readFully(recordBytes)
                        record = DhtRecord.decode(recordBytes) ?: return null
                    }
                }
                ERROR -> {
                    status = input.readUnsignedByte()
                    val size = input.readUnsignedShort()
                    if (size > MAX_ERROR) return null
                    val text = ByteArray(size)
                    input.readFully(text)
                    error = String(text, Charsets.UTF_8)
                }
                else -> return null
            }
            if (input.available() != 0) return null
            DhtPacket(
                type = type,
                transaction = transaction,
                sender = sender,
                target = target,
                nodes = nodes,
                record = record,
                status = status,
                error = error,
            )
        }
    }.getOrNull()

    private fun writeEndpoint(out: DataOutputStream, endpoint: Endpoint) {
        val raw = DhtAddresses.rawAddress(endpoint.host)?.address
            ?: throw IllegalArgumentException("an endpoint must be a literal IP address")
        out.writeByte(if (raw.size == 4) 4 else 6)
        out.write(raw)
        out.writeShort(endpoint.port)
    }

    private fun readEndpoint(input: DataInputStream): Endpoint? = runCatching {
        val family = input.readUnsignedByte()
        val size = when (family) {
            4 -> 4
            6 -> 16
            else -> return null
        }
        val raw = ByteArray(size)
        input.readFully(raw)
        val port = input.readUnsignedShort()
        if (port !in 1..65535) return null
        Endpoint(InetAddress.getByAddress(raw).hostAddress ?: return null, port)
    }.getOrNull()

    private const val MAX_NODES = 16
    private const val MAX_RECORD = 1_200
    private const val MAX_ERROR = 200
}

data class DhtNodeInfo(
    val id: NodeId,
    val endpoint: Endpoint,
)

data class DhtPacket(
    val type: Int,
    val transaction: Int,
    val sender: NodeId,
    val target: NodeId? = null,
    val nodes: List<DhtNodeInfo> = emptyList(),
    val record: DhtRecord? = null,
    val status: Int = 0,
    val error: String? = null,
)

/**
 * The only thing Mithaq stores in the DHT: an address record filed under the
 * hash of the identity key it carries. Lookups reject a record whose key does
 * not match the requested contact, and the record is never trusted as proof
 * of identity: only the Noise handshake can prove possession of the key.
 */
class DhtRecord(
    val publicKey: ByteArray,
    val sequence: Long,
    val expiresAtEpochMs: Long,
    val endpoints: List<Endpoint>,
    val irohTicket: String? = null,
) {
    init {
        require(publicKey.size == 32) { "an identity key is 32 bytes" }
    }

    val key: NodeId get() = NodeId.forPeer(publicKey)
    val contactId: String get() = ContactId.fromPublicKey(publicKey)

    fun encode(): ByteArray {
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use { out ->
            out.writeByte(FORMAT_VERSION.toInt())
            out.write(publicKey)
            out.writeLong(sequence)
            out.writeLong(expiresAtEpochMs)
            val addresses = endpoints
                .mapNotNull { endpoint ->
                    DhtAddresses.rawAddress(endpoint.host)?.let { address -> address to endpoint.port }
                }
                .take(MAX_ENDPOINTS)
            out.writeByte(addresses.size)
            addresses.forEach { (address, port) ->
                val raw = address.address
                out.writeByte(if (raw.size == 4) 4 else 6)
                out.write(raw)
                out.writeShort(port)
            }
            val ticket = irohTicket?.toByteArray(Charsets.UTF_8)
            if (ticket == null || ticket.size > MAX_TICKET) {
                out.writeShort(0)
            } else {
                out.writeShort(ticket.size)
                out.write(ticket)
            }
        }
        return bytes.toByteArray()
    }

    fun isExpired(nowEpochMs: Long, skewMs: Long = 0L): Boolean =
        expiresAtEpochMs + skewMs < nowEpochMs

    fun hasUsableAddress(allowPrivate: Boolean): Boolean =
        endpoints.any { DhtAddresses.isUsable(it, allowPrivate) }

    override fun equals(other: Any?): Boolean =
        other is DhtRecord &&
            secureEquals(publicKey, other.publicKey) &&
            sequence == other.sequence &&
            expiresAtEpochMs == other.expiresAtEpochMs &&
            sameEndpoints(endpoints, other.endpoints) &&
            irohTicket == other.irohTicket

    /** Host text is normalised by the IP codec, so compare resolved bytes. */
    private fun sameEndpoints(a: List<Endpoint>, b: List<Endpoint>): Boolean {
        if (a.size != b.size) return false
        return a.indices.all { i ->
            if (a[i].port != b[i].port) return@all false
            val left = DhtAddresses.rawAddress(a[i].host)
            val right = DhtAddresses.rawAddress(b[i].host)
            left != null && right != null && left == right
        }
    }

    override fun hashCode(): Int {
        var result = publicKey.contentHashCode()
        result = 31 * result + sequence.hashCode()
        result = 31 * result + expiresAtEpochMs.hashCode()
        endpoints.forEach { endpoint ->
            val address = DhtAddresses.rawAddress(endpoint.host)
            result = 31 * result + (address?.hashCode() ?: endpoint.host.hashCode())
            result = 31 * result + endpoint.port
        }
        result = 31 * result + (irohTicket?.hashCode() ?: 0)
        return result
    }

    companion object {
        const val FORMAT_VERSION: Byte = 1
        const val MAX_ENDPOINTS = 6
        const val MAX_TICKET = 900
        const val MAX_BYTES = 1_200

        fun decode(bytes: ByteArray): DhtRecord? = runCatching {
            if (bytes.size < 1 + 32 + 8 + 8 + 1 || bytes.size > MAX_BYTES) return null
            DataInputStream(ByteArrayInputStream(bytes)).use { input ->
                if (input.readUnsignedByte().toByte() != FORMAT_VERSION) return null
                val publicKey = ByteArray(32)
                input.readFully(publicKey)
                val sequence = input.readLong()
                val expiresAt = input.readLong()
                if (sequence <= 0 || expiresAt <= 0) return null
                val count = input.readUnsignedByte()
                if (count > MAX_ENDPOINTS) return null
                val endpoints = ArrayList<Endpoint>(count)
                repeat(count) {
                    val family = input.readUnsignedByte()
                    val size = when (family) {
                        4 -> 4
                        6 -> 16
                        else -> return null
                    }
                    val raw = ByteArray(size)
                    input.readFully(raw)
                    val port = input.readUnsignedShort()
                    if (port !in 1..65535) return null
                    endpoints += Endpoint(InetAddress.getByAddress(raw).hostAddress ?: return null, port)
                }
                val ticketSize = input.readUnsignedShort()
                if (ticketSize > MAX_TICKET) return null
                val ticket = if (ticketSize == 0) {
                    null
                } else {
                    val raw = ByteArray(ticketSize)
                    input.readFully(raw)
                    String(raw, Charsets.UTF_8)
                }
                if (input.available() != 0) return null
                DhtRecord(publicKey, sequence, expiresAt, endpoints, ticket)
            }
        }.getOrNull()

        /**
         * Checks everything that can be checked without a signature: the
         * record matches the requested identity, is current, its sequence is
         * not from the far future, and its endpoints are literal IP addresses.
         * Possession of the identity is only proven by the Noise handshake.
         */
        fun verify(
            record: DhtRecord,
            expectedPublicKey: ByteArray? = null,
            nowEpochMs: Long,
            maxTtlMs: Long,
            clockSkewMs: Long = 60_000L,
            allowPrivateAddresses: Boolean = false,
        ): Boolean {
            if (record.publicKey.size != 32) return false
            if (expectedPublicKey != null && !secureEquals(record.publicKey, expectedPublicKey)) {
                return false
            }
            if (record.sequence <= 0) return false
            // Today sequence is an epoch-millisecond stamp, so a value far in
            // the future can only be an attempt to win the update race.
            if (record.sequence > nowEpochMs + clockSkewMs) return false
            if (record.expiresAtEpochMs <= nowEpochMs - clockSkewMs) return false
            if (record.expiresAtEpochMs > nowEpochMs + maxTtlMs + clockSkewMs) return false
            if (record.endpoints.size > MAX_ENDPOINTS) return false
            if (record.irohTicket != null && record.irohTicket.length > MAX_TICKET) return false
            if (record.endpoints.isEmpty() && record.irohTicket == null) return false
            // A record may only carry addresses this deployment is willing to
            // dial. Public mode never accepts loopback, link-local or private
            // endpoints from the network, even if another peer published them.
            return record.endpoints.all {
                DhtAddresses.isUsable(it, allowPrivateAddresses)
            }
        }
    }
}

/** Address policy shared by publishing, storing and displaying records. */
object DhtAddresses {
    /**
     * Parses only a literal IP and port: `1.2.3.4:9000` or `[2001:db8::1]:9000`.
     * Hostnames are rejected instead of resolved, so adding a bootstrap node
     * never performs a DNS query and a record can never smuggle one in.
     */
    fun parse(text: String): Endpoint? {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return null
        val host: String
        val portText: String
        if (trimmed.startsWith("[")) {
            val end = trimmed.indexOf(']')
            if (end <= 1 || end + 1 >= trimmed.length || trimmed[end + 1] != ':') return null
            host = trimmed.substring(1, end)
            portText = trimmed.substring(end + 2)
        } else {
            val separator = trimmed.lastIndexOf(':')
            if (separator <= 0) return null
            host = trimmed.substring(0, separator)
            // Unbracketed IPv6 is ambiguous with the port separator.
            if (host.contains(':')) return null
            portText = trimmed.substring(separator + 1)
        }
        val port = portText.toIntOrNull() ?: return null
        val endpoint = Endpoint(host, port)
        return endpoint.takeIf { isValidEndpoint(it) }
    }

    /**
     * Resolves literal IP text without ever consulting DNS. IPv4 needs four
     * dot-separated numeric parts; anything with a colon is handed to the
     * platform parser as IPv6.
     */
    fun rawAddress(host: String): InetAddress? {
        val text = host.trim()
        if (text.isEmpty()) return null
        val looksIpv4 = text.count { it == '.' } == 3 &&
            text.all { it.isDigit() || it == '.' }
        val looksIpv6 = text.contains(':')
        if (!looksIpv4 && !looksIpv6) return null
        return runCatching { InetAddress.getByName(text) }.getOrNull()
    }

    fun isValidEndpoint(endpoint: Endpoint): Boolean {
        if (endpoint.port !in 1..65535) return false
        val address = rawAddress(endpoint.host) ?: return false
        if (address.isAnyLocalAddress || address.isMulticastAddress) return false
        return true
    }

    fun isUsable(endpoint: Endpoint, allowPrivate: Boolean): Boolean {
        val address = rawAddress(endpoint.host) ?: return false
        if (endpoint.port !in 1..65535) return false
        if (address.isAnyLocalAddress || address.isMulticastAddress) return false
        if (address.isLoopbackAddress) return allowPrivate
        if (address.isLinkLocalAddress) return allowPrivate
        if (address is java.net.Inet4Address) {
            return allowPrivate || isPublicIpv4(address.address)
        }
        return allowPrivate || isGlobalIpv6(address.address)
    }

    fun isPublicIpv4(raw: ByteArray): Boolean {
        if (raw.size != 4) return false
        val a = raw[0].toInt() and 0xff
        val b = raw[1].toInt() and 0xff
        if (a == 0 || a == 10 || a == 127) return false
        if (a == 169 && b == 254) return false
        if (a == 172 && b in 16..31) return false
        if (a == 192 && b == 168) return false
        if (a == 100 && b in 64..127) return false // carrier-grade NAT
        if (a == 192 && b == 0) return false
        if (a == 198 && b in 18..19) return false
        if (a >= 224) return false
        return true
    }

    fun isGlobalIpv6(raw: ByteArray): Boolean {
        if (raw.size != 16) return false
        val first = ((raw[0].toInt() and 0xff) shl 8) or (raw[1].toInt() and 0xff)
        return first in 0x2000..0x3fff
    }
}
