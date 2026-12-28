package com.iamfaizankhalid.mithaq.core.session

/**
 * Transport-independent state of one virtual connection.
 *
 * The caller owns delivery: [writeChunk] only reserves ordered bytes and
 * enforces the receiver window, while [replayChunks] returns whatever must be
 * sent again after the physical path changes. Inbound bytes are buffered here
 * until the application reads them, and acknowledgements always describe
 * bytes the application has actually consumed (or explicitly discarded).
 */
internal class ConnectionState(
    private val windowBytes: Int = DEFAULT_WINDOW_BYTES,
) {
    data class Chunk(val offset: Long, val data: ByteArray)

    data class ReadResult(val status: Int, val data: ByteArray? = null)

    data class ReceiveResult(
        val status: Int,
        val ackOffset: Long? = null,
        val acceptedBytes: Int = 0,
    )

    private class Inbound(val data: ByteArray, var offset: Int = 0)

    private val lock = Object()
    private val inbound = ArrayDeque<Inbound>()
    private var inboundBytes = 0L
    private val replay = ArrayDeque<Chunk>()
    private var replayBytes = 0L
    private var writtenBytes = 0L
    private var acknowledgedBytes = 0L
    private var nextOffset = 0L
    private var consumedBytes = 0L
    private var peerFinished = false
    private var outputFinished = false
    private var inputDiscarded = false
    private var closed = false
    private var reset = false

    val readOffset: Long
        get() = synchronized(lock) { consumedBytes }

    val isLocalClosed: Boolean
        get() = synchronized(lock) { closed }

    val isOutputFinished: Boolean
        get() = synchronized(lock) { outputFinished }

    val isPeerFinished: Boolean
        get() = synchronized(lock) { peerFinished }

    val isReset: Boolean
        get() = synchronized(lock) { reset }

    /** Offset of the next inbound byte expected from the peer. */
    val receivedOffset: Long
        get() = synchronized(lock) { nextOffset }

    val inFlightBytes: Long
        get() = synchronized(lock) { writtenBytes - acknowledgedBytes }

    /**
     * Waits for room in the peer's receive window and reserves [data] at the
     * next stream offset. The returned offset must be used when sending it.
     */
    fun writeChunk(data: ByteArray): ChunkResult {
        require(data.isNotEmpty()) { "empty write" }
        require(data.size <= windowBytes) { "chunk exceeds receive window" }
        synchronized(lock) {
            while (true) {
                when {
                    reset -> return ChunkResult(ConnectionIo.RESET, -1L)
                    closed -> return ChunkResult(ConnectionIo.CLOSED, -1L)
                    outputFinished -> return ChunkResult(ConnectionIo.BROKEN_PIPE, -1L)
                    writtenBytes - acknowledgedBytes + data.size <= windowBytes -> {
                        val start = writtenBytes
                        replay.addLast(Chunk(start, data))
                        replayBytes += data.size
                        writtenBytes += data.size
                        return ChunkResult(ConnectionIo.OK, start)
                    }
                    else -> lock.wait()
                }
            }
        }
    }

    /** Non-blocking check used by a zero-length write. */
    fun writeStatus(): Int = synchronized(lock) {
        when {
            reset -> ConnectionIo.RESET
            closed -> ConnectionIo.CLOSED
            outputFinished -> ConnectionIo.BROKEN_PIPE
            else -> ConnectionIo.OK
        }
    }

    /** Returns bytes the peer must have consumed, in order, for replay. */
    fun replayChunks(): List<Chunk> = synchronized(lock) { replay.toList() }

    fun acknowledge(offset: Long) {
        synchronized(lock) {
            if (offset <= acknowledgedBytes) return
            val clamped = offset.coerceAtMost(writtenBytes)
            if (clamped <= acknowledgedBytes) return
            acknowledgedBytes = clamped
            while (replay.isNotEmpty()) {
                val first = replay.first()
                val end = first.offset + first.data.size
                if (end <= acknowledgedBytes) {
                    replay.removeFirst()
                    replayBytes -= first.data.size
                } else if (first.offset < acknowledgedBytes) {
                    val skip = (acknowledgedBytes - first.offset).toInt()
                    val tail = first.data.copyOfRange(skip, first.data.size)
                    replay.removeFirst()
                    replay.addFirst(Chunk(acknowledgedBytes, tail))
                    replayBytes -= skip
                    break
                } else {
                    break
                }
            }
            lock.notifyAll()
        }
    }

    /**
     * Blocks until bytes are available, EOF is reached, the read times out, or
     * the connection closes or resets. A timeout never consumes data.
     */
    fun read(maxBytes: Int, timeoutMs: Long): ReadResult {
        require(maxBytes > 0) { "maxBytes must be positive" }
        synchronized(lock) {
            val deadline = if (timeoutMs > 0L) System.currentTimeMillis() + timeoutMs else Long.MAX_VALUE
            while (true) {
                when {
                    reset -> return ReadResult(ConnectionIo.RESET)
                    closed -> return ReadResult(ConnectionIo.CLOSED)
                    inputDiscarded -> return ReadResult(ConnectionIo.EOF)
                    inbound.isNotEmpty() -> {
                        val first = inbound.first()
                        val remaining = first.data.size - first.offset
                        val count = minOf(maxBytes, remaining)
                        val data = when {
                            first.offset == 0 && count == first.data.size -> first.data
                            else -> first.data.copyOfRange(first.offset, first.offset + count)
                        }
                        if (count == remaining) {
                            inbound.removeFirst()
                        } else {
                            first.offset += count
                        }
                        inboundBytes -= count
                        consumedBytes += count
                        return ReadResult(ConnectionIo.OK, data)
                    }
                    peerFinished -> return ReadResult(ConnectionIo.EOF)
                    else -> {
                        if (timeoutMs > 0L) {
                            val remaining = deadline - System.currentTimeMillis()
                            if (remaining <= 0L) return ReadResult(ConnectionIo.TIMEOUT)
                            lock.wait(remaining)
                        } else {
                            lock.wait()
                        }
                    }
                }
            }
        }
    }

    /** Stops local writes. Returns true when this call changed the state. */
    fun finishOutput(): StateChange = synchronized(lock) {
        when {
            reset -> StateChange(ConnectionIo.RESET, false)
            closed -> StateChange(ConnectionIo.CLOSED, false)
            outputFinished -> StateChange(ConnectionIo.OK, false)
            else -> {
                outputFinished = true
                lock.notifyAll()
                StateChange(ConnectionIo.OK, true)
            }
        }
    }

    /** Discards all buffered and future inbound bytes without closing output. */
    fun discardInput(): AckResult = synchronized(lock) {
        when {
            reset -> AckResult(ConnectionIo.RESET, null, false)
            closed -> AckResult(ConnectionIo.CLOSED, null, false)
            inputDiscarded -> AckResult(ConnectionIo.OK, null, false)
            else -> {
                inputDiscarded = true
                val discardedBuffered = inboundBytes
                inbound.clear()
                inboundBytes = 0L
                if (nextOffset > consumedBytes) {
                    consumedBytes = nextOffset
                    AckResult(ConnectionIo.OK, consumedBytes, true)
                } else {
                    AckResult(ConnectionIo.OK, null, discardedBuffered > 0L)
                }
            }
        }
    }

    /**
     * Accepts ordered DATA from the peer. Duplicates are ignored, offsets beyond
     * the contiguous next byte are reported as a gap, and data arriving after
     * [discardInput] is acknowledged and thrown away so the sender never blocks.
     */
    fun receiveData(offset: Long, data: ByteArray): ReceiveResult {
        if (data.isEmpty()) return ReceiveResult(ConnectionIo.OK)
        synchronized(lock) {
            if (reset) return ReceiveResult(ConnectionIo.RESET)
            if (offset > nextOffset) return ReceiveResult(ConnectionIo.DATA_GAP)
            val discarded = inputDiscarded || closed
            val end = offset + data.size
            if (end <= nextOffset) {
                return if (discarded) {
                    ReceiveResult(ConnectionIo.DUPLICATE, ackOffset = consumedBytes)
                } else {
                    ReceiveResult(ConnectionIo.DUPLICATE)
                }
            }
            val skip = (nextOffset - offset).toInt()
            val bytes = if (skip == 0) data else data.copyOfRange(skip, data.size)
            // A compliant sender never has more than one window of bytes
            // beyond what the application consumed. Reject a peer that keeps
            // sending past it instead of buffering without bound.
            if (!discarded && nextOffset + bytes.size - consumedBytes > windowBytes) {
                return ReceiveResult(ConnectionIo.WINDOW_OVERFLOW)
            }
            nextOffset += bytes.size
            if (discarded) {
                consumedBytes = nextOffset
                return ReceiveResult(
                    ConnectionIo.OK,
                    ackOffset = consumedBytes,
                    acceptedBytes = if (closed) 0 else bytes.size,
                )
            }
            inbound.addLast(Inbound(bytes))
            inboundBytes += bytes.size
            lock.notifyAll()
            return ReceiveResult(ConnectionIo.OK, acceptedBytes = bytes.size)
        }
    }

    fun receiveFin(): Int = synchronized(lock) {
        when {
            reset -> ConnectionIo.RESET
            closed -> ConnectionIo.CLOSED
            else -> {
                peerFinished = true
                lock.notifyAll()
                ConnectionIo.OK
            }
        }
    }

    fun receiveReset() = synchronized(lock) {
        reset = true
        discardLocked()
        lock.notifyAll()
    }

    fun localClose(): Int = synchronized(lock) {
        when {
            closed -> ConnectionIo.CLOSED
            else -> {
                closed = true
                outputFinished = true
                inputDiscarded = true
                // Unread inbound bytes are discarded by close; acknowledging
                // them releases the peer's send window instead of leaving a
                // blocked writer waiting for a reader that will never run.
                consumedBytes = nextOffset
                inbound.clear()
                inboundBytes = 0L
                lock.notifyAll()
                ConnectionIo.OK
            }
        }
    }

    /** Drops replay memory once a graceful FIN was handed to the transport. */
    fun finishClose() = synchronized(lock) {
        replay.clear()
        replayBytes = 0L
        inbound.clear()
        inboundBytes = 0L
        lock.notifyAll()
    }

    fun available(): Int = synchronized(lock) {
        when {
            reset || closed || inputDiscarded -> 0
            else -> inboundBytes.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        }
    }

    private fun discardLocked() {
        inbound.clear()
        inboundBytes = 0L
        replay.clear()
        replayBytes = 0L
    }

    data class ChunkResult(val status: Int, val offset: Long)
    data class StateChange(val status: Int, val changed: Boolean)
    data class AckResult(val status: Int, val ackOffset: Long?, val changed: Boolean)

    companion object {
        const val DEFAULT_WINDOW_BYTES = 256 * 1024
    }
}

/** Result codes shared by the engine connection operations. */
internal object ConnectionIo {
    const val OK = 0
    const val EOF = 1
    const val TIMEOUT = 2
    const val CLOSED = 3
    const val RESET = 4
    const val UNKNOWN = 5
    const val BROKEN_PIPE = 6
    const val DATA_GAP = 7
    const val DUPLICATE = 8
    const val WINDOW_OVERFLOW = 9
}
