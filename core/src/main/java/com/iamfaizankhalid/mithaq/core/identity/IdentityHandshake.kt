package com.iamfaizankhalid.mithaq.core.identity

/**
 * Encrypted handshake payload that announces the sender's current identity.
 *
 * When [publicKey] differs from the Noise static key that authenticated this
 * handshake, the sender restored from a backup and connected with the old key
 * the contact already trusted. That authenticated connection is what lets the
 * contact accept the new key; no key-rotation chain or extra signature is
 * needed. [signingKey] is the sender's current Ed25519 public key.
 */
data class IdentityHandshake(
    val publicKey: ByteArray? = null,
    val signingKey: ByteArray? = null,
) {
    fun encode(): ByteArray {
        if (publicKey == null && signingKey == null) return ByteArray(0)
        val keyBytes = publicKey?.takeIf { it.size == 32 }
        val signBytes = signingKey?.takeIf { it.size == 32 }
        if (keyBytes == null && signBytes == null) return ByteArray(0)
        var flags = 0
        if (keyBytes != null) flags = flags or FLAG_PUBLIC_KEY
        if (signBytes != null) flags = flags or FLAG_SIGNING_KEY
        val size = 2 + (keyBytes?.size ?: 0) + (signBytes?.size ?: 0)
        val out = ByteArray(size)
        out[0] = VERSION
        out[1] = flags.toByte()
        var offset = 2
        if (keyBytes != null) {
            keyBytes.copyInto(out, offset)
            offset += keyBytes.size
        }
        if (signBytes != null) {
            signBytes.copyInto(out, offset)
        }
        return out
    }

    override fun equals(other: Any?): Boolean {
        if (other !is IdentityHandshake) return false
        val samePublic = if (publicKey == null) other.publicKey == null
        else other.publicKey != null && publicKey.contentEquals(other.publicKey)
        val sameSigning = if (signingKey == null) other.signingKey == null
        else other.signingKey != null && signingKey.contentEquals(other.signingKey)
        return samePublic && sameSigning
    }

    override fun hashCode(): Int =
        31 * (publicKey?.contentHashCode() ?: 0) + (signingKey?.contentHashCode() ?: 0)

    companion object {
        private const val VERSION: Byte = 2
        private const val FLAG_PUBLIC_KEY = 1
        private const val FLAG_SIGNING_KEY = 2

        fun encode(publicKey: ByteArray?, signingKey: ByteArray?): ByteArray =
            IdentityHandshake(
                publicKey = publicKey?.takeIf { it.size == 32 }?.copyOf(),
                signingKey = signingKey?.takeIf { it.size == 32 }?.copyOf(),
            ).encode()

        fun decode(bytes: ByteArray): IdentityHandshake? {
            if (bytes.isEmpty()) return IdentityHandshake(null, null)
            if (bytes.size < 2 || bytes[0] != VERSION) return null
            val flags = bytes[1].toInt() and 0xff
            if (flags == 0 || flags and 3.inv() != 0) return null
            var offset = 2
            val publicKey = if (flags and FLAG_PUBLIC_KEY != 0) {
                if (bytes.size < offset + 32) return null
                bytes.copyOfRange(offset, offset + 32).also { offset += 32 }
            } else {
                null
            }
            val signingKey = if (flags and FLAG_SIGNING_KEY != 0) {
                if (bytes.size != offset + 32) return null
                bytes.copyOfRange(offset, offset + 32)
            } else {
                if (offset != bytes.size) return null
                null
            }
            return IdentityHandshake(publicKey, signingKey)
        }
    }
}
