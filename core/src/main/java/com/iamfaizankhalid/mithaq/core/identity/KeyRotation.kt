package com.iamfaizankhalid.mithaq.core.identity

import com.iamfaizankhalid.mithaq.core.util.B64 as Base64
import com.iamfaizankhalid.mithaq.core.util.Base32
import org.json.JSONObject
import java.nio.ByteBuffer

/**
 * Signed proof that an identity moved from the old key pair to a new one.
 *
 * The record is signed with the old Ed25519 signing key, so a contact that
 * only stored the old X25519 + Ed25519 public keys can verify it without any
 * server. Each move bumps [seq] by one; the old key is retained by contacts as
 * a tombstone and is never deleted.
 */
data class KeyRotation(
    val from: String,
    val to: String,
    val toPublicKey: ByteArray,
    val toSigningKey: ByteArray,
    val seq: Long,
    val issuedAt: Long,
    val signature: ByteArray,
) {
    fun verifyWith(oldSigningKey: ByteArray): Boolean {
        if (oldSigningKey.size != 32) return false
        if (!ContactId.isWellFormed(from) || !ContactId.isWellFormed(to)) return false
        if (toPublicKey.size != 32 || toSigningKey.size != 32) return false
        if (ContactId.fromPublicKey(toPublicKey) != to) return false
        if (seq <= 0L) return false
        return runCatching { Ed25519.verify(oldSigningKey, signingInput(), signature) }
            .getOrDefault(false)
    }

    fun encode(): ByteArray {
        val buffer = ByteBuffer.allocate(SIZE)
        buffer.put(VERSION)
        buffer.put(Base32.decode(from))
        buffer.put(Base32.decode(to))
        buffer.put(toPublicKey)
        buffer.put(toSigningKey)
        buffer.putLong(seq)
        buffer.putLong(issuedAt)
        buffer.put(signature)
        return buffer.array()
    }

    private fun signingInput(): ByteArray {
        val buffer = ByteBuffer.allocate(DOMAIN.size + SIGNED_SIZE)
        buffer.put(DOMAIN)
        buffer.put(Base32.decode(from))
        buffer.put(Base32.decode(to))
        buffer.put(toPublicKey)
        buffer.put(toSigningKey)
        buffer.putLong(seq)
        buffer.putLong(issuedAt)
        return buffer.array()
    }

    override fun equals(other: Any?): Boolean {
        if (other !is KeyRotation) return false
        return from == other.from &&
            to == other.to &&
            toPublicKey.contentEquals(other.toPublicKey) &&
            toSigningKey.contentEquals(other.toSigningKey) &&
            seq == other.seq &&
            issuedAt == other.issuedAt &&
            signature.contentEquals(other.signature)
    }

    override fun hashCode(): Int {
        var result = from.hashCode()
        result = 31 * result + to.hashCode()
        result = 31 * result + toPublicKey.contentHashCode()
        result = 31 * result + toSigningKey.contentHashCode()
        result = 31 * result + seq.hashCode()
        result = 31 * result + issuedAt.hashCode()
        result = 31 * result + signature.contentHashCode()
        return result
    }

    companion object {
        private const val VERSION: Byte = 1
        private val DOMAIN = "MTHQ-ROT1".toByteArray(Charsets.US_ASCII)
        private const val SIGNED_SIZE = 16 + 16 + 32 + 32 + 8 + 8
        const val SIZE = 1 + SIGNED_SIZE + 64
        const val MAX_CHAIN = 8

        fun create(old: Identity, next: Identity, issuedAt: Long = System.currentTimeMillis()): KeyRotation {
            require(next.seq == old.seq + 1) { "rotation must advance the sequence by one" }
            val unsigned = KeyRotation(
                from = old.contactId,
                to = next.contactId,
                toPublicKey = next.publicKey,
                toSigningKey = next.signingPublicKey,
                seq = next.seq,
                issuedAt = issuedAt,
                signature = ByteArray(64),
            )
            val signature = Ed25519.sign(old.signingPrivateKey, unsigned.signingInput())
            return unsigned.copy(signature = signature)
        }

        fun fromJson(json: JSONObject): KeyRotation? = runCatching {
            val rotation = KeyRotation(
                from = json.getString("from"),
                to = json.getString("to"),
                toPublicKey = Base64.decode(json.getString("toPublicKey"), Base64.NO_WRAP),
                toSigningKey = Base64.decode(json.getString("toSigningKey"), Base64.NO_WRAP),
                seq = json.getLong("seq"),
                issuedAt = json.getLong("issuedAt"),
                signature = Base64.decode(json.getString("signature"), Base64.NO_WRAP),
            )
            if (!ContactId.isWellFormed(rotation.from) || !ContactId.isWellFormed(rotation.to)) {
                null
            } else if (rotation.toPublicKey.size != 32 || rotation.toSigningKey.size != 32) {
                null
            } else if (rotation.signature.size != 64) {
                null
            } else if (ContactId.fromPublicKey(rotation.toPublicKey) != rotation.to) {
                null
            } else {
                rotation
            }
        }.getOrNull()

        fun decode(bytes: ByteArray): KeyRotation? {
            if (bytes.size != SIZE || bytes[0] != VERSION) return null
            val buffer = ByteBuffer.wrap(bytes, 1, bytes.size - 1)
            val fromRaw = ByteArray(16).also { buffer.get(it) }
            val toRaw = ByteArray(16).also { buffer.get(it) }
            val toPublicKey = ByteArray(32).also { buffer.get(it) }
            val toSigningKey = ByteArray(32).also { buffer.get(it) }
            val seq = buffer.long
            val issuedAt = buffer.long
            val signature = ByteArray(64).also { buffer.get(it) }
            val from = Base32.encode(fromRaw)
            val to = Base32.encode(toRaw)
            if (!ContactId.isWellFormed(from) || !ContactId.isWellFormed(to)) return null
            if (ContactId.fromPublicKey(toPublicKey) != to) return null
            return KeyRotation(
                from = from,
                to = to,
                toPublicKey = toPublicKey,
                toSigningKey = toSigningKey,
                seq = seq,
                issuedAt = issuedAt,
                signature = signature,
            )
        }

        /** Encodes up to [MAX_CHAIN] records for a Noise handshake payload. */
        fun encodeChain(chain: List<KeyRotation>): ByteArray {
            if (chain.isEmpty()) return ByteArray(0)
            val records = chain.takeLast(MAX_CHAIN)
            val buffer = ByteBuffer.allocate(2 + records.size * SIZE)
            buffer.put(1)
            buffer.put(records.size.toByte())
            records.forEach { buffer.put(it.encode()) }
            return buffer.array()
        }

        fun decodeChain(bytes: ByteArray): List<KeyRotation>? {
            if (bytes.isEmpty()) return emptyList()
            if (bytes.size < 2 || bytes[0] != 1.toByte()) return null
            val count = bytes[1].toInt() and 0xff
            if (count == 0 || count > MAX_CHAIN) return null
            if (bytes.size != 2 + count * SIZE) return null
            val result = ArrayList<KeyRotation>(count)
            for (index in 0 until count) {
                val start = 2 + index * SIZE
                val record = decode(bytes.copyOfRange(start, start + SIZE)) ?: return null
                result += record
            }
            return result
        }

        /**
         * True when [chain] contains a valid move away from [ownContactId].
         * Used by an old device to lock itself once it meets a contact that has
         * already learned about its successor.
         */
        fun provesSuperseded(
            chain: List<KeyRotation>,
            ownContactId: String,
            ownSigningKey: ByteArray,
        ): Boolean {
            val index = chain.indexOfFirst { it.from == ownContactId }
            if (index < 0) return false
            if (!chain[index].verifyWith(ownSigningKey)) return false
            return chain[index].to != ownContactId
        }
    }
}

/**
 * Envelope carried in the Noise handshake payload. It always binds the
 * sender's Ed25519 public key to the Noise-authenticated X25519 static key, and
 * optionally carries signed move records when the sender rotated or needs to
 * tell an old device it was superseded.
 */
data class IdentityHandshake(
    val signingKey: ByteArray?,
    val chain: List<KeyRotation>,
) {
    fun encode(): ByteArray {
        if (signingKey == null && chain.isEmpty()) return ByteArray(0)
        val chainBytes = if (chain.isEmpty()) ByteArray(0) else KeyRotation.encodeChain(chain)
        val buffer = ByteBuffer.allocate(2 + (signingKey?.size ?: 0) + chainBytes.size)
        buffer.put(VERSION)
        var flags = 0
        if (signingKey != null) flags = flags or 1
        if (chain.isNotEmpty()) flags = flags or 2
        buffer.put(flags.toByte())
        signingKey?.let { buffer.put(it) }
        buffer.put(chainBytes)
        return buffer.array()
    }

    override fun equals(other: Any?): Boolean {
        if (other !is IdentityHandshake) return false
        val sameKey = if (signingKey == null) other.signingKey == null
        else other.signingKey != null && signingKey.contentEquals(other.signingKey)
        return sameKey && chain == other.chain
    }

    override fun hashCode(): Int =
        31 * (signingKey?.contentHashCode() ?: 0) + chain.hashCode()

    companion object {
        private const val VERSION: Byte = 1

        fun encode(signingKey: ByteArray?, chain: List<KeyRotation>): ByteArray {
            val key = signingKey?.takeIf { it.size == 32 }
            return IdentityHandshake(key, chain).encode()
        }

        fun decode(bytes: ByteArray): IdentityHandshake? {
            if (bytes.isEmpty()) return IdentityHandshake(null, emptyList())
            if (bytes.size < 2 || bytes[0] != VERSION) return null
            val flags = bytes[1].toInt() and 0xff
            if (flags == 0 || flags and 3.inv() != 0) return null
            var offset = 2
            val signingKey = if (flags and 1 != 0) {
                if (bytes.size < offset + 32) return null
                bytes.copyOfRange(offset, offset + 32).also { offset += 32 }
            } else {
                null
            }
            val chain = if (flags and 2 != 0) {
                KeyRotation.decodeChain(bytes.copyOfRange(offset, bytes.size)) ?: return null
            } else {
                if (offset != bytes.size) return null
                emptyList()
            }
            return IdentityHandshake(signingKey, chain)
        }
    }
}

/**
 * Validates a chain presented by a peer that starts at [knownContactId] and
 * whose old signing key is [knownSigningKey]. Returns the peer's current
 * contact after applying every contiguous rotation, or null if the chain does
 * not prove a move from the known identity.
 */
fun verifyRotationChain(
    chain: List<KeyRotation>,
    knownContactId: String,
    knownSigningKey: ByteArray,
    knownSeq: Long,
): List<KeyRotation>? {
    val start = chain.indexOfFirst { it.from == knownContactId }
    if (start < 0) return null
    var signingKey = knownSigningKey
    var contactId = knownContactId
    var seq = knownSeq
    val accepted = ArrayList<KeyRotation>()
    for (index in start until chain.size) {
        val record = chain[index]
        if (record.from != contactId) return null
        if (record.seq != seq + 1) return null
        if (!record.verifyWith(signingKey)) return null
        accepted += record
        signingKey = record.toSigningKey
        contactId = record.to
        seq = record.seq
    }
    return accepted
}
