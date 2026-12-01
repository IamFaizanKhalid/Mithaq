package com.iamfaizankhalid.mithaq.core.util

import java.security.MessageDigest
import java.security.SecureRandom

private val secureRandom = SecureRandom()

fun randomBytes(size: Int): ByteArray = ByteArray(size).also(secureRandom::nextBytes)

fun sha256(data: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(data)

fun sha256(vararg parts: ByteArray): ByteArray {
    val digest = MessageDigest.getInstance("SHA-256")
    parts.forEach(digest::update)
    return digest.digest()
}

fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }

fun ByteArray.startsWithBytes(other: ByteArray): Boolean {
    if (other.size > size) return false
    for (i in other.indices) {
        if (this[i] != other[i]) return false
    }
    return true
}

fun ByteArray.copyOfRangeSafe(start: Int, end: Int): ByteArray =
    copyOfRange(start, end.coerceAtMost(size))

fun ByteArray.destroy() {
    fill(0)
}

fun secureEquals(a: ByteArray, b: ByteArray): Boolean {
    if (a.size != b.size) return false
    var diff = 0
    for (i in a.indices) diff = diff or (a[i].toInt() xor b[i].toInt())
    return diff == 0
}
