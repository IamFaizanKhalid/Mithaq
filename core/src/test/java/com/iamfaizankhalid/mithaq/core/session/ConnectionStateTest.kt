package com.iamfaizankhalid.mithaq.core.session

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class ConnectionStateTest {

    @Test
    fun halfCloseReadDrainsThenReturnsEofAndStillWrites() {
        val state = ConnectionState()
        state.receiveData(0, "hello".toByteArray())
        state.receiveFin()
        val first = state.read(3, 0)
        assertEquals(ConnectionIo.OK, first.status)
        assertArrayEquals("hel".toByteArray(), first.data)
        val rest = state.read(10, 0)
        assertArrayEquals("lo".toByteArray(), rest.data)
        assertEquals(ConnectionIo.EOF, state.read(10, 0).status)
        // Peer FIN closed only its output; our output is still open.
        val chunk = state.writeChunk("reply".toByteArray())
        assertEquals(ConnectionIo.OK, chunk.status)
        assertEquals(ConnectionIo.OK, state.finishOutput().status)
        assertEquals(ConnectionIo.BROKEN_PIPE, state.writeChunk(byteArrayOf(1)).status)
    }

    @Test
    fun timeoutNeverConsumesData() {
        val state = ConnectionState()
        val timedOut = state.read(8, timeoutMs = 30)
        assertEquals(ConnectionIo.TIMEOUT, timedOut.status)
        assertNull(timedOut.data)
        state.receiveData(0, "abc".toByteArray())
        val read = state.read(8, timeoutMs = 30)
        assertEquals(ConnectionIo.OK, read.status)
        assertArrayEquals("abc".toByteArray(), read.data)
    }

    @Test
    fun duplicateDataIsIgnoredAndGapIsReported() {
        val state = ConnectionState()
        assertEquals(ConnectionIo.OK, state.receiveData(0, "abc".toByteArray()).status)
        assertEquals(ConnectionIo.DUPLICATE, state.receiveData(0, "abc".toByteArray()).status)
        assertEquals(ConnectionIo.DATA_GAP, state.receiveData(4, "x".toByteArray()).status)
        assertEquals(ConnectionIo.OK, state.receiveData(3, "def".toByteArray()).status)
        assertEquals(6, state.available())
        assertEquals(6L, state.receivedOffset)
    }

    @Test
    fun readingSmallPiecesFromOneChunkPreservesOrder() {
        val state = ConnectionState()
        val data = ByteArray(4096) { (it % 251).toByte() }
        state.receiveData(0, data)
        state.receiveFin()
        val out = java.io.ByteArrayOutputStream()
        while (true) {
            val read = state.read(7, 2_000)
            if (read.status != ConnectionIo.OK) break
            out.write(read.data!!)
        }
        assertArrayEquals(data, out.toByteArray())
        assertEquals(data.size.toLong(), state.readOffset)
        assertEquals(0, state.available())
    }

    @Test
    fun peerCannotOverrunTheReceiveWindow() {
        val state = ConnectionState(16)
        assertEquals(ConnectionIo.OK, state.receiveData(0, ByteArray(16)).status)
        // Sender has not been told these bytes were consumed, so more data is
        // a protocol violation rather than an invitation to buffer forever.
        assertEquals(ConnectionIo.WINDOW_OVERFLOW, state.receiveData(16, byteArrayOf(1)).status)
        assertEquals(16, state.available())
        state.read(16, 0)
        // Consuming bytes frees exactly that much window.
        assertEquals(ConnectionIo.OK, state.receiveData(16, byteArrayOf(1)).status)
    }

    @Test
    fun discardInputAcknowledgesBufferedAndFutureBytes() {
        val state = ConnectionState()
        state.receiveData(0, "abc".toByteArray())
        val result = state.discardInput()
        assertEquals(ConnectionIo.OK, result.status)
        assertEquals(3L, result.ackOffset)
        assertEquals(0, state.available())
        assertEquals(ConnectionIo.EOF, state.read(8, 0).status)
        val future = state.receiveData(3, "def".toByteArray())
        assertEquals(ConnectionIo.OK, future.status)
        assertEquals(6L, future.ackOffset)
        // Output stays usable after input is discarded.
        assertEquals(ConnectionIo.OK, state.writeChunk(byteArrayOf(1)).status)
    }

    @Test
    fun receiveWindowBlocksWriterUntilAcknowledged() {
        val state = ConnectionState(ConnectionState.DEFAULT_WINDOW_BYTES)
        val window = ConnectionState.DEFAULT_WINDOW_BYTES
        val first = ByteArray(window)
        assertEquals(ConnectionIo.OK, state.writeChunk(first).status)
        val blockedResult = AtomicInteger(-1)
        val started = CountDownLatch(1)
        val finished = CountDownLatch(1)
        val writer = Thread {
            started.countDown()
            val second = state.writeChunk(byteArrayOf(7))
            blockedResult.set(second.status)
            finished.countDown()
        }
        writer.start()
        assertTrue(started.await(1, TimeUnit.SECONDS))
        assertTrue("writer must wait for window space", !finished.await(150, TimeUnit.MILLISECONDS))

        state.acknowledge(1)
        assertTrue("writer must resume after ACK", finished.await(2, TimeUnit.SECONDS))
        assertEquals(ConnectionIo.OK, blockedResult.get())
        assertEquals(window.toLong(), state.inFlightBytes)
    }

    @Test
    fun localCloseDiscardsUnreadBytesAndReportsThemConsumed() {
        val state = ConnectionState()
        state.receiveData(0, "unread".toByteArray())
        assertEquals(6, state.available())
        assertEquals(ConnectionIo.OK, state.localClose())
        assertEquals(6L, state.readOffset)
        assertEquals(0, state.available())
        assertEquals(ConnectionIo.CLOSED, state.read(8, 0).status)
        // Late peer data is discarded and acknowledged so its window frees.
        val late = state.receiveData(6, "more".toByteArray())
        assertEquals(ConnectionIo.OK, late.status)
        assertEquals(10L, late.ackOffset)
        // Output can never be written after close.
        assertEquals(ConnectionIo.CLOSED, state.writeChunk(byteArrayOf(1)).status)
    }

    @Test
    fun resetWakesBlockedWriterAndDiscardsBytes() {
        val state = ConnectionState()
        state.writeChunk(ByteArray(ConnectionState.DEFAULT_WINDOW_BYTES))
        val status = AtomicInteger(-1)
        val finished = CountDownLatch(1)
        Thread {
            status.set(state.writeChunk(byteArrayOf(1)).status)
            finished.countDown()
        }.start()
        Thread.sleep(80)
        state.receiveReset()
        assertTrue(finished.await(2, TimeUnit.SECONDS))
        assertEquals(ConnectionIo.RESET, status.get())
        assertEquals(ConnectionIo.RESET, state.read(1, 0).status)
        assertTrue(state.replayChunks().isEmpty())
    }
}
