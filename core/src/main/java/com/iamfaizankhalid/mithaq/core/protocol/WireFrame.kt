package com.iamfaizankhalid.mithaq.core.protocol

import java.io.EOFException
import java.io.InputStream
import java.io.OutputStream

/**
 * Mithaq connection control frames. Application payloads are opaque DATA.
 * Nothing above this layer interprets application bytes.
 */
object FrameType {
    const val HELLO = 1
    const val OPEN = 2
    const val OPEN_ACK = 3
    const val OPEN_REJECT = 4
    const val DATA = 5
    // 6 was the old one-way CLOSE frame. Each direction now has FIN, and RST aborts.
    const val AVAILABILITY = 7
    const val ERROR = 8
    const val CONTACT_REQUEST = 9
    const val CONTACT_RESPONSE = 10
    const val CONTACT_CHALLENGE = 11
    const val PING = 12
    const val PONG = 13
    const val ENDPOINT_INFO = 14
    const val ACK = 15
    const val CONTACT_REMOVED = 16

    /** Half-close: the sender will not write any more bytes on this stream. */
    const val FIN = 17

    /** Abort: the connection fails and buffered bytes are discarded. */
    const val RST = 18
}

/**
 * One control or data frame. [offset] is the absolute byte position of the
 * payload inside its stream, so a stream can resume on a new physical path
 * without duplicating or reordering bytes the peer already consumed.
 */
data class WireFrame(
    val type: Int,
    val streamId: Int,
    val payload: ByteArray,
    val offset: Long = 0L,
) {
    fun encode(): ByteArray {
        val out = ByteArray(HEADER + payload.size)
        out[0] = type.toByte()
        out[1] = (streamId ushr 24).toByte()
        out[2] = (streamId ushr 16).toByte()
        out[3] = (streamId ushr 8).toByte()
        out[4] = streamId.toByte()
        for (i in 0 until 8) {
            out[5 + i] = (offset ushr (56 - i * 8)).toByte()
        }
        payload.copyInto(out, HEADER)
        return out
    }

    companion object {
        const val MAX_PAYLOAD = 512 * 1024
        private const val HEADER = 13

        fun decode(bytes: ByteArray): WireFrame {
            require(bytes.size >= HEADER) { "short frame" }
            val type = bytes[0].toInt() and 0xff
            val streamId = ((bytes[1].toInt() and 0xff) shl 24) or
                ((bytes[2].toInt() and 0xff) shl 16) or
                ((bytes[3].toInt() and 0xff) shl 8) or
                (bytes[4].toInt() and 0xff)
            var offset = 0L
            for (i in 0 until 8) {
                offset = (offset shl 8) or (bytes[5 + i].toLong() and 0xff)
            }
            require(bytes.size - HEADER <= MAX_PAYLOAD) { "frame too large" }
            return WireFrame(type, streamId, bytes.copyOfRange(HEADER, bytes.size), offset)
        }
    }
}

class EncryptedFrameCodec(
    private val channel: com.iamfaizankhalid.mithaq.core.noise.NoiseChannel,
) {
    fun write(output: OutputStream, frame: WireFrame) {
        val sealed = channel.seal(frame.encode())
        val header = ByteArray(4)
        header[0] = (sealed.size ushr 24).toByte()
        header[1] = (sealed.size ushr 16).toByte()
        header[2] = (sealed.size ushr 8).toByte()
        header[3] = sealed.size.toByte()
        output.write(header)
        output.write(sealed)
        output.flush()
    }

    fun read(input: InputStream): WireFrame {
        val header = readFully(input, 4)
        val length = ((header[0].toInt() and 0xff) shl 24) or
            ((header[1].toInt() and 0xff) shl 16) or
            ((header[2].toInt() and 0xff) shl 8) or
            (header[3].toInt() and 0xff)
        require(length in 1..(WireFrame.MAX_PAYLOAD + 64)) { "invalid record length" }
        return WireFrame.decode(channel.open(readFully(input, length)))
    }

    private fun readFully(input: InputStream, size: Int): ByteArray {
        val buffer = ByteArray(size)
        var offset = 0
        while (offset < size) {
            val count = input.read(buffer, offset, size - offset)
            if (count < 0) throw EOFException("connection closed")
            offset += count
        }
        return buffer
    }
}
