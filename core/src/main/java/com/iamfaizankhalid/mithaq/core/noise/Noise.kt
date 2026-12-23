package com.iamfaizankhalid.mithaq.core.noise

import com.iamfaizankhalid.mithaq.core.identity.ContactId
import com.iamfaizankhalid.mithaq.core.identity.Identity
import com.iamfaizankhalid.mithaq.core.util.Base32
import com.iamfaizankhalid.mithaq.core.util.secureEquals
import com.southernstorm.noise.protocol.CipherState
import com.southernstorm.noise.protocol.HandshakeState
import java.io.EOFException
import java.io.InputStream
import java.io.OutputStream

/**
 * Noise IK over an ordered byte channel.
 *
 * Suite: Noise_IK_25519_ChaChaPoly_BLAKE2s. The static key is the Mithaq
 * identity key; the remote static is pinned from the contact book. The handshake
 * payload carries the sender's current public keys so a restored device can
 * announce its new key over a connection authenticated with the key the contact
 * already knew. No custom handshake, key derivation or cipher is introduced here.
 */
object Noise {
    const val PROTOCOL = "Noise_IK_25519_ChaChaPoly_BLAKE2s"
    const val PROLOGUE_MAGIC = "MTHQ"
    const val VERSION: Byte = 1
    private const val MAX_HANDSHAKE_MESSAGE = 4096

    fun prologue(initiatorContactId: String, responderContactId: String): ByteArray {
        val initiator = Base32.decode(initiatorContactId)
        val responder = Base32.decode(responderContactId)
        require(initiator.size == ContactId.BYTE_LENGTH)
        require(responder.size == ContactId.BYTE_LENGTH)
        return PROLOGUE_MAGIC.toByteArray(Charsets.US_ASCII) +
            byteArrayOf(VERSION, VERSION) +
            initiator +
            responder
    }

    class Result(
        val handshakeHash: ByteArray,
        val remoteStatic: ByteArray,
        val channel: NoiseChannel,
        /** Payload carried in the peer's handshake message, if any. */
        val remotePayload: ByteArray = ByteArray(0),
    )

    fun initiate(
        local: Identity,
        remotePublicKey: ByteArray,
        initiatorContactId: String,
        responderContactId: String,
        input: InputStream,
        output: OutputStream,
        payload: ByteArray = ByteArray(0),
    ): Result {
        require(payload.size <= MAX_HANDSHAKE_MESSAGE - 256) { "handshake payload too large" }
        val state = HandshakeState(PROTOCOL, HandshakeState.INITIATOR)
        try {
            state.localKeyPair.setPrivateKey(local.privateKey, 0)
            state.remotePublicKey.setPublicKey(remotePublicKey, 0)
            val prologue = prologue(initiatorContactId, responderContactId)
            state.setPrologue(prologue, 0, prologue.size)
            state.start()

            val message = ByteArray(MAX_HANDSHAKE_MESSAGE)
            val messageLength = state.writeMessage(message, 0, payload, 0, payload.size)
            writeHandshakeMessage(output, message, messageLength)

            val response = readHandshakeMessage(input, MAX_HANDSHAKE_MESSAGE)
            val remotePayloadBuffer = ByteArray(MAX_HANDSHAKE_MESSAGE)
            val remoteLength = state.readMessage(
                response,
                0,
                response.size,
                remotePayloadBuffer,
                0,
            )

            val remote = ByteArray(32)
            state.remotePublicKey.getPublicKey(remote, 0)
            check(secureEquals(remote, remotePublicKey)) { "remote static key changed during handshake" }

            val handshakeHash = state.handshakeHash
            val pair = state.split()
            return Result(
                handshakeHash = handshakeHash,
                remoteStatic = remote,
                channel = NoiseChannel(pair.sender, pair.receiver),
                remotePayload = remotePayloadBuffer.copyOf(remoteLength),
            )
        } finally {
            state.destroy()
        }
    }

    /**
     * Reads msg1, derives the initiator static key from it, then writes msg2.
     * [acceptRemote] receives the revealed static key and the msg1 payload;
     * it must verify that the key belongs to the claimed contact before the
     * caller trusts or routes the connection.
     *
     * [admitsFirstMessage] is invoked with the raw msg1 before any DH work. It
     * returns null to proceed or a short rejection reason (replay, cache full,
     * rate limited) to abort the handshake.
     *
     * [alternativeLocals] are older identity key pairs whose ContactIDs a
     * peer may still have saved after a restore. The prologue and static key
     * are part of the Noise transcript, so each pair is tried only when the
     * previous candidates do not authenticate msg1.
     */
    fun respond(
        local: Identity,
        initiatorContactId: String,
        responderContactId: String,
        input: InputStream,
        output: OutputStream,
        acceptRemote: (ByteArray, ByteArray) -> Boolean,
        admitsFirstMessage: ((ByteArray) -> String?)? = null,
        payload: () -> ByteArray = { ByteArray(0) },
        alternativeLocals: List<Identity> = emptyList(),
    ): Result {
        var state: HandshakeState? = null
        try {
            val message = readHandshakeMessage(input, MAX_HANDSHAKE_MESSAGE)
            admitsFirstMessage?.invoke(message)?.let { reason ->
                throw HandshakeRejected(reason)
            }
            var firstPayload: ByteArray? = null
            var lastFailure: Exception? = null
            val candidates = ArrayList<Pair<String, Identity>>()
            candidates += responderContactId to local
            for (alternative in alternativeLocals) {
                if (candidates.any { it.first == alternative.contactId }) continue
                candidates += alternative.contactId to alternative
            }
            for ((candidateId, candidateIdentity) in candidates) {
                val attempt = HandshakeState(PROTOCOL, HandshakeState.RESPONDER)
                try {
                    attempt.localKeyPair.setPrivateKey(candidateIdentity.privateKey, 0)
                    val prologue = prologue(initiatorContactId, candidateId)
                    attempt.setPrologue(prologue, 0, prologue.size)
                    attempt.start()
                    val firstPayloadBuffer = ByteArray(MAX_HANDSHAKE_MESSAGE)
                    val firstLength = attempt.readMessage(
                        message,
                        0,
                        message.size,
                        firstPayloadBuffer,
                        0,
                    )
                    state = attempt
                    firstPayload = firstPayloadBuffer.copyOf(firstLength)
                    break
                } catch (error: Exception) {
                    attempt.destroy()
                    lastFailure = error
                    state = null
                }
            }
            val active = state ?: throw (lastFailure ?: IllegalStateException("handshake failed"))

            val remote = ByteArray(32)
            active.remotePublicKey.getPublicKey(remote, 0)
            check(acceptRemote(remote, firstPayload!!)) { "unknown or unauthenticated initiator" }

            val outgoingPayload = payload()
            require(outgoingPayload.size <= MAX_HANDSHAKE_MESSAGE - 256) {
                "handshake payload too large"
            }
            val response = ByteArray(MAX_HANDSHAKE_MESSAGE)
            val responseLength = active.writeMessage(
                response,
                0,
                outgoingPayload,
                0,
                outgoingPayload.size,
            )
            writeHandshakeMessage(output, response, responseLength)

            val handshakeHash = active.handshakeHash
            val pair = active.split()
            return Result(
                handshakeHash = handshakeHash,
                remoteStatic = remote,
                channel = NoiseChannel(pair.sender, pair.receiver),
                remotePayload = firstPayload,
            )
        } finally {
            state?.destroy()
        }
    }

    private fun writeHandshakeMessage(output: OutputStream, message: ByteArray, length: Int) {
        val header = ByteArray(4)
        header[0] = (length ushr 24).toByte()
        header[1] = (length ushr 16).toByte()
        header[2] = (length ushr 8).toByte()
        header[3] = length.toByte()
        output.write(header)
        output.write(message, 0, length)
        output.flush()
    }

    private fun readHandshakeMessage(input: InputStream, maximum: Int): ByteArray {
        val header = readFully(input, 4)
        val length = ((header[0].toInt() and 0xff) shl 24) or
            ((header[1].toInt() and 0xff) shl 16) or
            ((header[2].toInt() and 0xff) shl 8) or
            (header[3].toInt() and 0xff)
        require(length in 1..maximum) { "invalid handshake message length" }
        return readFully(input, length)
    }

    private fun readFully(input: InputStream, size: Int): ByteArray {
        val buffer = ByteArray(size)
        var offset = 0
        while (offset < size) {
            val count = input.read(buffer, offset, size - offset)
            if (count < 0) throw EOFException("connection closed during handshake")
            offset += count
        }
        return buffer
    }
}

/** Thrown when admission control rejects an inbound handshake before DH work. */
class HandshakeRejected(val reason: String) : Exception(reason)

/** Authenticated, ordered, encrypted record channel after a Noise handshake. */
class NoiseChannel(
    private val sender: CipherState,
    private val receiver: CipherState,
) {
    private val writeLock = Any()
    private val readLock = Any()
    private val associatedData = ByteArray(0)

    fun seal(plaintext: ByteArray): ByteArray {
        synchronized(writeLock) {
            val out = ByteArray(plaintext.size + 16)
            val length = sender.encryptWithAd(associatedData, plaintext, 0, out, 0, plaintext.size)
            return out.copyOf(length)
        }
    }

    fun open(ciphertext: ByteArray): ByteArray {
        synchronized(readLock) {
            require(ciphertext.size >= 16) { "invalid ciphertext" }
            val out = ByteArray(ciphertext.size - 16)
            val length = receiver.decryptWithAd(associatedData, ciphertext, 0, out, 0, ciphertext.size)
            return out.copyOf(length)
        }
    }

    fun destroy() {
        sender.destroy()
        receiver.destroy()
    }
}
