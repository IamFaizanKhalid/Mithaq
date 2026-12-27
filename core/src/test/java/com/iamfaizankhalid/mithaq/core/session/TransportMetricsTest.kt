package com.iamfaizankhalid.mithaq.core.session

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TransportMetricsTest {
    @Test
    fun countsDialOutcomesAndReclassifiesProvisionalPath() {
        val metrics = TransportMetrics(clock = { 1_000L })
        metrics.noteAttempt(PeerTransport.WI_FI)
        metrics.noteAttempt(PeerTransport.WI_FI)
        metrics.noteSuccess(PeerTransport.WI_FI)
        metrics.noteFailure(PeerTransport.WI_FI)

        metrics.noteAttempt(PeerTransport.IROH)
        metrics.reclassifyAttempt(PeerTransport.IROH, PeerTransport.RELAY)
        metrics.noteSuccess(PeerTransport.RELAY)

        val byTransport = metrics.snapshots().associateBy { it.transport }
        assertEquals(2L, byTransport.getValue(PeerTransport.WI_FI).attempts)
        assertEquals(1L, byTransport.getValue(PeerTransport.WI_FI).successes)
        assertEquals(1L, byTransport.getValue(PeerTransport.WI_FI).failures)
        assertEquals(0L, byTransport.getValue(PeerTransport.IROH).attempts)
        assertEquals(1L, byTransport.getValue(PeerTransport.RELAY).attempts)
        assertEquals(1L, byTransport.getValue(PeerTransport.RELAY).successes)
    }

    @Test
    fun countsTransportBytesAndPathChanges() {
        var now = 1_000L
        val metrics = TransportMetrics(clock = { now })
        metrics.noteBytesSent(PeerTransport.BLUETOOTH, 100L)
        metrics.noteBytesReceived(PeerTransport.BLUETOOTH, 40L)
        metrics.noteBytesSent(PeerTransport.BLUETOOTH, 0L)
        metrics.notePathChange("alice", PeerTransport.WI_FI, PeerTransport.BLUETOOTH)
        now = 2_000L
        metrics.noteFailover("bob", PeerTransport.RELAY, PeerTransport.IROH)

        val byTransport = metrics.snapshots().associateBy { it.transport }
        assertEquals(100L, byTransport.getValue(PeerTransport.BLUETOOTH).bytesSent)
        assertEquals(40L, byTransport.getValue(PeerTransport.BLUETOOTH).bytesReceived)
        assertEquals(2L, metrics.pathChanges())
        assertEquals(1L, metrics.failovers())
        val last = metrics.lastPathChange()!!
        assertEquals("bob", last.contactId)
        assertEquals(PeerTransport.RELAY, last.from)
        assertEquals(PeerTransport.IROH, last.to)
        assertEquals(true, last.failover)
        assertEquals(2_000L, last.atEpochMs)
        assertNull(TransportMetrics().lastPathChange())
    }

    @Test
    fun countingStreamsAttributeBytesToCurrentTransport() {
        val metrics = TransportMetrics()
        val transport = AtomicReference(PeerTransport.WI_FI)
        val input = CountingInputStream(
            ByteArrayInputStream(byteArrayOf(1, 2, 3)),
            metrics,
        ) { transport.get() }
        assertEquals(1, input.read())
        transport.set(PeerTransport.RELAY)
        val received = ByteArray(2)
        assertEquals(2, input.read(received, 0, 2))
        assertEquals(-1, input.read())

        val sink = ByteArrayOutputStream()
        val output = CountingOutputStream(sink, metrics) { transport.get() }
        output.write(byteArrayOf(4, 5))
        transport.set(PeerTransport.WI_FI)
        output.write(6)
        output.flush()

        val byTransport = metrics.snapshots().associateBy { it.transport }
        assertEquals(1L, byTransport.getValue(PeerTransport.WI_FI).bytesReceived)
        assertEquals(2L, byTransport.getValue(PeerTransport.RELAY).bytesReceived)
        assertEquals(2L, byTransport.getValue(PeerTransport.RELAY).bytesSent)
        assertEquals(1L, byTransport.getValue(PeerTransport.WI_FI).bytesSent)
        assertArrayEquals(byteArrayOf(4, 5, 6), sink.toByteArray())
    }

    @Test
    fun formatsCountersBytesDurationAndPathChanges() {
        val metrics = TransportMetrics()
        metrics.noteAttempt(PeerTransport.WI_FI)
        metrics.noteAttempt(PeerTransport.WI_FI)
        metrics.noteAttempt(PeerTransport.WI_FI)
        metrics.noteSuccess(PeerTransport.WI_FI)
        metrics.noteSuccess(PeerTransport.WI_FI)
        metrics.noteFailure(PeerTransport.WI_FI)
        metrics.noteBytesSent(PeerTransport.WI_FI, 2_048L)
        metrics.noteBytesReceived(PeerTransport.WI_FI, 512L)

        val snapshots = metrics.snapshots()
        assertEquals(
            "Wi-Fi 2 ok, 1 failed, 3 tries",
            TransportMetricsFormat.connectionCounts(snapshots),
        )
        assertEquals(
            "Wi-Fi sent 2.0 KB, received 512 B",
            TransportMetricsFormat.byteCounts(snapshots),
        )
        assertEquals("0 B", TransportMetricsFormat.bytes(0L))
        assertEquals("1023 B", TransportMetricsFormat.bytes(1_023L))
        assertEquals("1.0 KB", TransportMetricsFormat.bytes(1_024L))
        assertEquals("1.0 MB", TransportMetricsFormat.bytes(1_024L * 1_024L))
        assertEquals("0s", TransportMetricsFormat.duration(0L))
        assertEquals("1s", TransportMetricsFormat.duration(1_000L))
        assertEquals("2s", TransportMetricsFormat.duration(1_500L))
        assertEquals("1m", TransportMetricsFormat.duration(60_000L))
        assertEquals("1m 5s", TransportMetricsFormat.duration(65_000L))
        assertEquals("1h", TransportMetricsFormat.duration(3_600_000L))
        assertEquals("1h 5m", TransportMetricsFormat.duration(3_900_000L))

        assertEquals(
            "No path changes yet",
            TransportMetricsFormat.pathChanges(0L, 0L, null),
        )
        metrics.notePathChange("alice", PeerTransport.WI_FI, PeerTransport.RELAY)
        assertEquals(
            "1 change · last Wi-Fi → Relay",
            TransportMetricsFormat.pathChanges(
                1L,
                0L,
                metrics.lastPathChange(),
            ),
        )
        metrics.noteFailover("alice", PeerTransport.WI_FI, PeerTransport.BLUETOOTH)
        assertEquals(
            "2 changes · 1 failover · last Wi-Fi → Bluetooth (failover)",
            TransportMetricsFormat.pathChanges(
                2L,
                1L,
                metrics.lastPathChange(),
            ),
        )
    }
}
