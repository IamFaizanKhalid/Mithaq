package com.iamfaizankhalid.mithaq.core.session

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class ClosedStreamRetentionTest {

    @Test
    fun bufferedAckStaysReadableAfterPeerCloseAndExpiresLater() {
        val buffer = StreamBuffer()
        val ack = "ack:message-id".toByteArray()
        buffer.push(ack)
        buffer.close("peer closed the stream")

        val retention = ClosedStreamRetention<StreamBuffer>(retentionMs = 1_000L)
        retention.retain(7, buffer, nowMs = 10_000L)

        val retained = retention.get(7, nowMs = 10_100L)
        assertSame(buffer, retained)
        assertArrayEquals(ack, retained!!.read(256, timeoutMs = 0L))
        assertNull(retained.read(256, timeoutMs = 0L))

        assertSame(buffer, retention.get(7, nowMs = 10_999L))
        assertNull(retention.get(7, nowMs = 11_000L))
        assertEquals(0, retention.size())
    }

    @Test
    fun removeOnlyMatchesTheRetainedHandle() {
        val first = StreamBuffer()
        val second = StreamBuffer()
        val retention = ClosedStreamRetention<StreamBuffer>(retentionMs = 1_000L)
        retention.retain(3, first, nowMs = 0L)

        assertTrue(!retention.remove(3, second))
        assertSame(first, retention.get(3, nowMs = 1L))
        assertTrue(retention.remove(3, first))
        assertNull(retention.get(3, nowMs = 1L))
    }

    @Test
    fun removeWhereAndPruneDropClosedStreams() {
        val retention = ClosedStreamRetention<String>(retentionMs = 100L)
        retention.retain(1, "app-a", nowMs = 0L)
        retention.retain(2, "app-a", nowMs = 0L)
        retention.retain(3, "app-b", nowMs = 0L)

        retention.removeWhere { it == "app-a" }
        assertEquals(1, retention.size())
        assertEquals("app-b", retention.get(3, nowMs = 50L))

        retention.prune(nowMs = 100L)
        assertEquals(0, retention.size())
        assertNull(retention.get(3, nowMs = 100L))
    }
}
