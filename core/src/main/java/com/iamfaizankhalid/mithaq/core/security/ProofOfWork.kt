package com.iamfaizankhalid.mithaq.core.security

import java.security.MessageDigest
import java.security.SecureRandom

/**
 * Small proof-of-work challenge used before an unknown peer may create a
 * contact request.
 *
 * A single genuine request costs a fraction of a second on a phone. A script
 * that cycles fresh identities must pay that cost for every request, while the
 * responder can verify a solution with one hash. The difficulty is deliberately
 * modest so a legitimate add stays fast on low-end hardware.
 */
object ProofOfWork {
    const val DEFAULT_DIFFICULTY = 18
    const val MAX_DIFFICULTY = 20
    const val NONCE_SIZE = 16
    private const val MAX_ITERATIONS = 4_000_000L

    private val random = SecureRandom()

    fun newNonce(): ByteArray = ByteArray(NONCE_SIZE).also(random::nextBytes)

    /** Finds a counter whose hash has [difficulty] leading zero bits. */
    fun solve(nonce: ByteArray, difficulty: Int): Long? {
        if (difficulty <= 0) return 0L
        if (difficulty > MAX_DIFFICULTY) return null
        val digest = MessageDigest.getInstance("SHA-256")
        val counterBytes = ByteArray(8)
        var counter = 0L
        while (counter < MAX_ITERATIONS) {
            putCounter(counterBytes, counter)
            digest.reset()
            digest.update(nonce)
            digest.update(counterBytes)
            if (leadingZeroBits(digest.digest()) >= difficulty) return counter
            counter++
        }
        return null
    }

    fun verify(nonce: ByteArray, difficulty: Int, counter: Long): Boolean {
        if (difficulty !in 1..MAX_DIFFICULTY || counter < 0) return false
        val digest = MessageDigest.getInstance("SHA-256")
        val counterBytes = ByteArray(8)
        putCounter(counterBytes, counter)
        digest.update(nonce)
        digest.update(counterBytes)
        return leadingZeroBits(digest.digest()) >= difficulty
    }

    private fun putCounter(bytes: ByteArray, counter: Long) {
        bytes[0] = (counter ushr 56).toByte()
        bytes[1] = (counter ushr 48).toByte()
        bytes[2] = (counter ushr 40).toByte()
        bytes[3] = (counter ushr 32).toByte()
        bytes[4] = (counter ushr 24).toByte()
        bytes[5] = (counter ushr 16).toByte()
        bytes[6] = (counter ushr 8).toByte()
        bytes[7] = counter.toByte()
    }

    private fun leadingZeroBits(bytes: ByteArray): Int {
        var bits = 0
        for (byte in bytes) {
            var value = byte.toInt() and 0xff
            if (value == 0) {
                bits += 8
                continue
            }
            while (value and 0x80 == 0) {
                bits++
                value = value shl 1
            }
            break
        }
        return bits
    }
}
