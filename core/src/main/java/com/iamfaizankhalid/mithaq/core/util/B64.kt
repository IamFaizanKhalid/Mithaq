package com.iamfaizankhalid.mithaq.core.util

import java.util.Base64

/**
 * Base64 helper with the subset of android.util.Base64's API used by the core.
 * It lives on java.util.Base64 (available since API 26, Mithaq's minSdk) so the
 * format code can be exercised by plain JVM unit tests without Android stubs.
 */
object B64 {
    const val DEFAULT = 0
    const val NO_PADDING = 1
    const val NO_WRAP = 2
    const val CRLF = 4
    const val URL_SAFE = 8
    const val NO_CLOSE = 16

    fun encodeToString(input: ByteArray, flags: Int = NO_WRAP): String {
        var encoder = if (flags and URL_SAFE != 0) {
            Base64.getUrlEncoder()
        } else {
            Base64.getEncoder()
        }
        if (flags and NO_PADDING != 0) encoder = encoder.withoutPadding()
        return encoder.encodeToString(input)
    }

    fun decode(str: String, flags: Int = NO_WRAP): ByteArray {
        val cleaned = str.trim()
        return if (flags and URL_SAFE != 0) {
            Base64.getUrlDecoder().decode(cleaned)
        } else {
            runCatching { Base64.getDecoder().decode(cleaned) }
                .getOrElse { Base64.getMimeDecoder().decode(cleaned) }
        }
    }

    fun encode(input: ByteArray, flags: Int = NO_WRAP): ByteArray =
        encodeToString(input, flags).toByteArray(Charsets.US_ASCII)

    fun decode(input: ByteArray, flags: Int = NO_WRAP): ByteArray =
        decode(String(input, Charsets.US_ASCII), flags)
}
