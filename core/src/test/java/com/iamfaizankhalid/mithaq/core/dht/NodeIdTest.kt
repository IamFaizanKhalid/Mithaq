package com.iamfaizankhalid.mithaq.core.dht

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NodeIdTest {
    private val key = ByteArray(32) { (it * 3 + 1).toByte() }

    @Test
    fun idsAreStableAndDistinctPerDomain() {
        assertEquals(NodeId.forNode(key), NodeId.forNode(key.copyOf()))
        assertEquals(NodeId.forPeer(key), NodeId.forPeer(key.copyOf()))
        assertNotEquals(NodeId.forNode(key), NodeId.forPeer(key))
        assertNotEquals(NodeId.ZERO, NodeId.forPeer(key))
        assertEquals(NodeId.SIZE, NodeId.forPeer(key).bytes.size)
    }

    @Test
    fun randomIdsAreUnlinkedFromTheIdentity() {
        val first = NodeId.random()
        val second = NodeId.random()
        assertEquals(NodeId.SIZE, first.bytes.size)
        assertNotEquals(first, second)
        assertNotEquals(NodeId.forNode(key), first)
    }

    @Test
    fun bucketIndexCountsLeadingZeroBits() {
        val base = NodeId.fromBytes(ByteArray(NodeId.SIZE))
        val firstBit = NodeId.fromBytes(ByteArray(NodeId.SIZE).also { it[0] = 0x80.toByte() })
        val lastBit = NodeId.fromBytes(ByteArray(NodeId.SIZE).also { it[19] = 1 })
        assertEquals(0, base.bucketIndex(firstBit))
        assertEquals(159, base.bucketIndex(lastBit))
        assertEquals(-1, base.bucketIndex(base))
    }

    @Test
    fun distanceComparisonIsUnsignedLexicographic() {
        val target = NodeId.ZERO
        val a = NodeId.fromBytes(ByteArray(NodeId.SIZE).also { it[0] = 1 })
        val b = NodeId.fromBytes(ByteArray(NodeId.SIZE).also { it[0] = 2 })
        assertTrue(NodeId.compareDistance(a, b, target) < 0)
        // 0xff must compare as larger than 0x7f, not as a negative byte.
        val c = NodeId.fromBytes(ByteArray(NodeId.SIZE).also { it[0] = 0x7f })
        val d = NodeId.fromBytes(ByteArray(NodeId.SIZE).also { it[0] = 0xff.toByte() })
        assertTrue(NodeId.compareDistance(c, d, target) < 0)
    }

    @Test
    fun base32EncodingIsStable() {
        val id = NodeId.forPeer(key)
        assertEquals(32, id.toBase32().length)
        assertEquals(id.toBase32(), NodeId.fromBytes(id.bytes).toBase32())
    }
}
