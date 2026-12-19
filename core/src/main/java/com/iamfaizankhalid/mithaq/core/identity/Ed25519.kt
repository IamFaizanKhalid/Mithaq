package com.iamfaizankhalid.mithaq.core.identity

import java.math.BigInteger
import java.security.MessageDigest

/**
 * Minimal Ed25519 (RFC 8032) used to sign identity moves.
 *
 * Distinct from the X25519 key that Noise uses for key exchange: X25519 alone
 * cannot sign, and a rotation record must be verifiable by contacts that only
 * stored the old public key. Implemented with BigInteger for clarity; signing
 * and verification happen only when an identity moves, never per message.
 */
object Ed25519 {
    private val P: BigInteger = BigInteger.ONE.shiftLeft(255).subtract(BigInteger.valueOf(19))
    private val L: BigInteger = BigInteger.ONE.shiftLeft(252)
        .add(BigInteger("27742317777372353535851937790883648493"))
    private val D: BigInteger = P.subtract(BigInteger.valueOf(121665))
        .multiply(BigInteger.valueOf(121666).modInverse(P))
        .mod(P)
    private val I: BigInteger = BigInteger.valueOf(2)
        .modPow(P.subtract(BigInteger.ONE).shiftRight(2), P)
    private val SQRT_M1: BigInteger = I

    data class Point(val x: BigInteger, val y: BigInteger)

    private val IDENTITY = Point(BigInteger.ZERO, BigInteger.ONE)
    private val BASE = Point(
        x = BigInteger("15112221349535400772501151409588531511454012693041857206046113283949847762202"),
        y = BigInteger("46316835694926478169428394003475163141307993866256225615783033603165251855960"),
    )

    fun publicKey(seed: ByteArray): ByteArray {
        require(seed.size == 32) { "Ed25519 seed must be 32 bytes" }
        return encode(scalarMultBase(clampedScalar(seed)))
    }

    fun sign(seed: ByteArray, message: ByteArray): ByteArray {
        require(seed.size == 32) { "Ed25519 seed must be 32 bytes" }
        val expanded = sha512(seed)
        val a = clamp(expanded.copyOfRange(0, 32))
        val prefix = expanded.copyOfRange(32, 64)
        val publicKey = encode(scalarMultBase(a))
        val r = littleEndian(sha512(prefix + message)).mod(L)
        val rEncoded = encode(scalarMultBase(r))
        val k = littleEndian(sha512(rEncoded + publicKey + message)).mod(L)
        val s = r.add(k.multiply(a)).mod(L)
        return rEncoded + littleEndian(s)
    }

    fun verify(publicKey: ByteArray, message: ByteArray, signature: ByteArray): Boolean {
        if (publicKey.size != 32 || signature.size != 64) return false
        val a = decode(publicKey) ?: return false
        val rEncoded = signature.copyOfRange(0, 32)
        val r = decode(rEncoded) ?: return false
        val s = littleEndian(signature.copyOfRange(32, 64))
        if (s >= L) return false
        val k = littleEndian(sha512(rEncoded + publicKey + message)).mod(L)
        val lhs = scalarMultBase(s)
        val rhs = add(r, scalarMult(a, k))
        return lhs == rhs
    }

    private fun clampedScalar(seed: ByteArray): BigInteger {
        val expanded = sha512(seed)
        return clamp(expanded.copyOfRange(0, 32))
    }

    private fun clamp(bytes: ByteArray): BigInteger {
        bytes[0] = (bytes[0].toInt() and 248).toByte()
        bytes[31] = ((bytes[31].toInt() and 127) or 64).toByte()
        return littleEndian(bytes)
    }

    private fun scalarMultBase(scalar: BigInteger): Point = scalarMult(BASE, scalar)

    private fun scalarMult(point: Point, scalar: BigInteger): Point {
        var result = IDENTITY
        var addend = point
        var k = scalar
        while (k.signum() > 0) {
            if (k.testBit(0)) result = add(result, addend)
            addend = add(addend, addend)
            k = k.shiftRight(1)
        }
        return result
    }

    private fun add(a: Point, b: Point): Point {
        val x1y2 = a.x.multiply(b.y).mod(P)
        val y1x2 = a.y.multiply(b.x).mod(P)
        val y1y2 = a.y.multiply(b.y).mod(P)
        val x1x2 = a.x.multiply(b.x).mod(P)
        val dxxyy = D.multiply(x1x2).multiply(y1y2).mod(P)
        val x3 = x1y2.add(y1x2)
            .multiply(denominator(BigInteger.ONE.add(dxxyy))).mod(P)
        val y3 = y1y2.add(x1x2)
            .multiply(denominator(BigInteger.ONE.subtract(dxxyy))).mod(P)
        return Point(x3, y3)
    }

    private fun denominator(value: BigInteger): BigInteger = value.mod(P).modInverse(P)

    private fun encode(point: Point): ByteArray {
        val out = littleEndian(point.y)
        if (point.x.testBit(0)) {
            out[31] = (out[31].toInt() or 0x80).toByte()
        }
        return out
    }

    private fun decode(encoded: ByteArray): Point? {
        if (encoded.size != 32) return null
        val copy = encoded.copyOf()
        val sign = copy[31].toInt() and 0x80 != 0
        copy[31] = (copy[31].toInt() and 0x7f).toByte()
        val y = littleEndian(copy)
        if (y >= P) return null
        val y2 = y.multiply(y).mod(P)
        val numerator = y2.subtract(BigInteger.ONE).mod(P)
        val denominator = D.multiply(y2).add(BigInteger.ONE).mod(P)
        if (denominator.signum() == 0) return null
        val x2 = numerator.multiply(denominator.modInverse(P)).mod(P)
        if (x2.signum() == 0) {
            if (sign) return null
            return Point(BigInteger.ZERO, y)
        }
        var x = x2.modPow(P.add(BigInteger.valueOf(3)).shiftRight(3), P)
        if (x.multiply(x).subtract(x2).mod(P).signum() != 0) {
            x = x.multiply(SQRT_M1).mod(P)
        }
        if (x.multiply(x).subtract(x2).mod(P).signum() != 0) return null
        if (x.testBit(0) != sign) x = P.subtract(x)
        return Point(x, y)
    }

    private fun littleEndian(bytes: ByteArray): BigInteger =
        BigInteger(1, bytes.reversedArray())

    private fun littleEndian(value: BigInteger): ByteArray {
        val raw = value.toByteArray() // big-endian, possibly signed and longer than 32
        val out = ByteArray(32)
        var source = raw.size - 1
        var target = 0
        while (target < 32 && source >= 0) {
            out[target++] = raw[source--]
        }
        return out
    }

    private fun sha512(data: ByteArray): ByteArray =
        MessageDigest.getInstance("SHA-512").digest(data)
}
