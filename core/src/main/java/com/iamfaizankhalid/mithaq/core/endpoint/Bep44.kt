package com.iamfaizankhalid.mithaq.core.endpoint

import com.iamfaizankhalid.mithaq.core.identity.Ed25519
import java.io.ByteArrayOutputStream

/**
 * BEP 44 mutable item signing helpers.
 *
 * The signed buffer is the bencoded dictionary-ish sequence
 * `salt? + seq + v` described by the specification, not a bencoded outer
 * dictionary. Keeping it in one place makes the wire format testable without
 * a live DHT node.
 */
internal object Bep44 {
    const val MAX_VALUE_BYTES = 1_000
    const val MAX_SALT_BYTES = 64

    fun signingInput(salt: ByteArray, seq: Long, value: ByteArray): ByteArray {
        require(salt.size <= MAX_SALT_BYTES) { "BEP 44 salt is too long" }
        val out = ByteArrayOutputStream()
        if (salt.isNotEmpty()) {
            out.write(Bencode.encode("salt"))
            out.write(Bencode.encode(salt))
        }
        out.write(Bencode.encode("seq"))
        out.write(Bencode.encode(seq))
        out.write(Bencode.encode("v"))
        out.write(Bencode.encode(value))
        return out.toByteArray()
    }

    fun sign(
        signingPrivateKey: ByteArray,
        salt: ByteArray,
        seq: Long,
        value: ByteArray,
    ): ByteArray = Ed25519.sign(
        signingPrivateKey,
        signingInput(salt, seq, value),
    )

    fun verify(
        signingPublicKey: ByteArray,
        salt: ByteArray,
        seq: Long,
        value: ByteArray,
        signature: ByteArray,
    ): Boolean {
        if (salt.size > MAX_SALT_BYTES) return false
        if (Bencode.encode(value).size > MAX_VALUE_BYTES) return false
        if (seq < 0L) return false
        if (signingPublicKey.size != 32 || signature.size != 64) return false
        return runCatching {
            Ed25519.verify(
                signingPublicKey,
                signingInput(salt, seq, value),
                signature,
            )
        }.getOrDefault(false)
    }
}
