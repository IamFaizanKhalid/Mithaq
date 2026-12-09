package com.iamfaizankhalid.mithaq.core.dht

import com.iamfaizankhalid.mithaq.core.contacts.Endpoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DhtRoutingTableTest {
    private val self = NodeId.fromBytes(ByteArray(NodeId.SIZE) { (it + 1).toByte() })

    /**
     * Builds an ID whose first differing bit from [self] is [index]. [tail]
     * varies only the bits below [index], so two calls share one bucket.
     */
    private fun idInBucket(index: Int, tail: Int = 0): NodeId {
        val prefix = self.bytes
        val out = ByteArray(NodeId.SIZE)
        for (i in 0 until index) {
            val bit = (prefix[i / 8].toInt() shr (7 - i % 8)) and 1
            if (bit == 1) out[i / 8] = (out[i / 8].toInt() or (1 shl (7 - i % 8))).toByte()
        }
        out[index / 8] = (out[index / 8].toInt() xor (1 shl (7 - index % 8))).toByte()
        for (i in index + 1 until NodeId.BITS) {
            val bit = (tail ushr (NodeId.BITS - 1 - i)) and 1
            if (bit == 1) out[i / 8] = (out[i / 8].toInt() or (1 shl (7 - i % 8))).toByte()
        }
        return NodeId.fromBytes(out)
    }

    @Test
    fun closestReturnsNodesOrderedByDistance() {
        val table = DhtRoutingTable(self, k = 16)
        val nodes = (0..9).map { tail ->
            idInBucket(100, tail) to Endpoint("203.0.113.${tail + 10}", 9000)
        }
        nodes.forEach { (id, endpoint) -> assertTrue(table.add(id, endpoint, 1_000)) }
        assertEquals(nodes.size, table.size())

        val closest = table.closest(nodes.last().first, count = 2)
        assertEquals(2, closest.size)
        assertEquals(nodes.last().first, closest.first().id)
    }

    @Test
    fun selfIsNeverAdded() {
        val table = DhtRoutingTable(self)
        assertFalse(table.add(self, Endpoint("203.0.113.8", 9000), 1_000))
        assertTrue(table.add(NodeId.ZERO, Endpoint("203.0.113.9", 9000), 1_000))
    }

    @Test
    fun aFullBucketOnlyAcceptsAReplacementAfterAFailure() {
        val table = DhtRoutingTable(self, k = 1)
        val first = idInBucket(158, tail = 0)
        val second = idInBucket(158, tail = 1)
        assertTrue(table.add(first, Endpoint("203.0.113.10", 9000), 1_000))
        assertFalse(table.add(second, Endpoint("203.0.113.11", 9000), 1_000))

        table.markFailure(first)
        table.markFailure(first)
        assertTrue(table.add(second, Endpoint("203.0.113.11", 9000), 2_000))
        assertEquals(listOf(second), table.all().map { it.id })
    }

    @Test
    fun updatingAnExistingNodeRefreshesItsEndpoint() {
        val table = DhtRoutingTable(self)
        val id = idInBucket(158)
        table.add(id, Endpoint("203.0.113.10", 9000), 1_000)
        table.add(id, Endpoint("203.0.113.11", 9001), 2_000)
        val contact = table.all().single()
        assertEquals(9001, contact.endpoint.port)
        assertEquals(2_000, contact.lastSeenEpochMs)
        assertEquals(0, contact.failures)
    }
}
