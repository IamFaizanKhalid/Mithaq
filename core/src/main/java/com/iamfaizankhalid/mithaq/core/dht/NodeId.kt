package com.iamfaizankhalid.mithaq.core.dht

import com.iamfaizankhalid.mithaq.core.util.Base32
import com.iamfaizankhalid.mithaq.core.util.randomBytes
import com.iamfaizankhalid.mithaq.core.util.sha256
import java.util.Arrays

/**
 * A 160-bit Kademlia identifier.
 *
 * Node IDs and peer record keys are both derived from a Mithaq identity key
 * with a domain separator. A lookup can therefore reject any record whose key
 * does not match the identity it carries; proof of possession still comes from
 * the Noise handshake, never from the DHT.
 */
class NodeId private constructor(private val raw: ByteArray) {
    init {
        require(raw.size == SIZE) { "a node id is $SIZE bytes" }
    }

    val bytes: ByteArray get() = raw.copyOf()

    fun distanceTo(other: NodeId): ByteArray =
        ByteArray(SIZE) { (raw[it].toInt() xor other.raw[it].toInt()).toByte() }

    /**
     * Index of the first bit that differs, counted from the most significant
     * bit (0). Returns -1 for the same identifier.
     */
    fun bucketIndex(other: NodeId): Int {
        for (i in 0 until SIZE) {
            val difference = (raw[i].toInt() xor other.raw[i].toInt()) and 0xff
            if (difference != 0) {
                return i * 8 + Integer.numberOfLeadingZeros(difference) - 24
            }
        }
        return -1
    }

    fun toBase32(): String = Base32.encode(raw)

    override fun equals(other: Any?): Boolean =
        other is NodeId && Arrays.equals(raw, other.raw)

    override fun hashCode(): Int = Arrays.hashCode(raw)

    override fun toString(): String = toBase32()

    companion object {
        const val SIZE = 20
        const val BITS = SIZE * 8

        private val NODE_DOMAIN = "mithaq/dht/node/v1".toByteArray(Charsets.US_ASCII)
        private val PEER_DOMAIN = "mithaq/dht/peer/v1".toByteArray(Charsets.US_ASCII)

        val ZERO = NodeId(ByteArray(SIZE))

        fun fromBytes(bytes: ByteArray): NodeId {
            require(bytes.size == SIZE) { "a node id is $SIZE bytes" }
            return NodeId(bytes.copyOf())
        }

        /**
         * Random per-process routing ID. It is deliberately not derived from
         * the identity key, so a DHT neighbour cannot link the routing layer
         * to the contact identity. Records still use [forPeer] and stay
         * findable by the identity that owns them.
         */
        fun random(): NodeId = fromBytes(randomBytes(SIZE))

        /**
         * ID derived from an identity key. Kept for tools and tests; the live
         * node uses [random] so the routing layer is unlinkable.
         */
        fun forNode(publicKey: ByteArray): NodeId {
            require(publicKey.size == 32) { "an identity key is 32 bytes" }
            return fromBytes(sha256(NODE_DOMAIN, publicKey).copyOf(SIZE))
        }

        /** Key under which a peer's address record is stored and found. */
        fun forPeer(publicKey: ByteArray): NodeId {
            require(publicKey.size == 32) { "an identity key is 32 bytes" }
            return fromBytes(sha256(PEER_DOMAIN, publicKey).copyOf(SIZE))
        }

        /** Compares two distances to [target]; smaller means closer. */
        fun compareDistance(a: NodeId, b: NodeId, target: NodeId): Int {
            val left = a.distanceTo(target)
            val right = b.distanceTo(target)
            for (i in 0 until SIZE) {
                val l = left[i].toInt() and 0xff
                val r = right[i].toInt() and 0xff
                if (l != r) return l.compareTo(r)
            }
            return 0
        }
    }
}
