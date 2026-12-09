package com.iamfaizankhalid.mithaq.core.rendezvous

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * Client for the small rendezvous API. The server only swaps opaque blobs
 * between two devices; it never carries Mithaq traffic and never sees the
 * ticket itself, because the client seals it before upload.
 *
 *   POST /v1/pairs                 {"ticket": "<sealed>"} -> {"code", "expires_at"}
 *   POST /v1/pairs/{code}/claim    -> {"ticket": "<sealed>"}
 *   GET  /v1/pairs/{code}/status   -> {"status": "open"} or 404
 */
class RendezvousClient(baseUrl: String) {
    private val base = baseUrl.trim().trimEnd('/')

    data class Offer(val code: String, val expiresAt: String)

    suspend fun register(ticket: String): Offer = withContext(Dispatchers.IO) {
        val body = JSONObject().put("ticket", ticket).toString()
        val json = request("POST", "/v1/pairs", body)
        Offer(
            code = json.getString("code"),
            expiresAt = json.optString("expires_at"),
        )
    }

    suspend fun claim(code: String): String = withContext(Dispatchers.IO) {
        val normalized = normalizeCode(code)
        val json = request("POST", "/v1/pairs/$normalized/claim", null)
        json.getString("ticket")
    }

    /** True while the code is still waiting to be claimed. */
    suspend fun isOpen(code: String): Boolean = withContext(Dispatchers.IO) {
        val normalized = normalizeCode(code)
        try {
            request("GET", "/v1/pairs/$normalized/status", null)
            true
        } catch (error: NotFound) {
            false
        }
    }

    private fun request(method: String, path: String, body: String?): JSONObject {
        val connection = (URL("$base$path").openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = 10_000
            readTimeout = 20_000
            setRequestProperty("Accept", "application/json")
            if (body != null) {
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
            }
        }
        try {
            if (body != null) {
                connection.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            }
            val status = connection.responseCode
            val stream = if (status in 200..299) connection.inputStream else connection.errorStream
            val text = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
            if (status == HttpURLConnection.HTTP_NOT_FOUND) throw NotFound()
            if (status !in 200..299) {
                val message = runCatching { JSONObject(text).optString("error") }
                    .getOrNull()
                    ?.takeIf { it.isNotEmpty() }
                throw IOException(message ?: "rendezvous server returned $status")
            }
            return JSONObject(text)
        } finally {
            connection.disconnect()
        }
    }

    class NotFound : IOException("pairing code not found")

    companion object {
        const val DEFAULT_SERVER = "https://rendezvous.wisp.mooo.com"

        /** Characters the server owns; it assigns these. */
        const val SERVER_CODE_LENGTH = 6

        /** Extra characters the server never sees; they are the seal key. */
        const val SECRET_LENGTH = 12

        private const val ALPHABET = "23456789ABCDEFGHJKLMNPQRSTUVWXYZ"
        private const val PBKDF2_ITERATIONS = 200_000
        private const val KDF_SALT = "mithaq-pairing-v1"
        private val RANDOM = SecureRandom()

        /**
         * Splits the code the user typed into the part the server knows and
         * the extra secret that never leaves the two devices. A plain
         * six-character code is a legacy unsealed code.
         */
        fun split(code: String): Pair<String, String?> {
            val normalized = normalizeCode(code)
            if (normalized.length == SERVER_CODE_LENGTH) {
                return normalized to null
            }
            return normalized.take(SERVER_CODE_LENGTH) to
                normalized.substring(SERVER_CODE_LENGTH)
        }

        fun normalizeCode(code: String): String {
            val normalized = code.trim().uppercase().filter { it.isLetterOrDigit() }
            require(
                normalized.length == SERVER_CODE_LENGTH ||
                    normalized.length == SERVER_CODE_LENGTH + SECRET_LENGTH,
            ) { "Enter the pairing code" }
            require(normalized.all { it in ALPHABET }) { "Enter the pairing code" }
            return normalized
        }

        /** A fresh 60-bit secret that is shown to the user but never uploaded. */
        fun newSecret(): String = buildString {
            repeat(SECRET_LENGTH) { append(ALPHABET[RANDOM.nextInt(ALPHABET.length)]) }
        }

        /**
         * Encrypts the ticket with a key derived from the secret. The
         * rendezvous server stores only this ciphertext, so it cannot read the
         * address or identity of either device.
         */
        fun seal(ticket: String, secret: String): String {
            val iv = ByteArray(12).also { RANDOM.nextBytes(it) }
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(
                Cipher.ENCRYPT_MODE,
                SecretKeySpec(deriveKey(secret), "AES"),
                GCMParameterSpec(128, iv),
            )
            val sealed = cipher.doFinal(ticket.toByteArray(Charsets.UTF_8))
            // Plain string building keeps this usable in JVM unit tests; the
            // result is still a JSON object the rendezvous API accepts.
            val encoded = Base64.getEncoder().encodeToString(iv + sealed)
            return """{"v":1,"sealed":"$encoded"}"""
        }

        /** Returns the ticket, or null when the code cannot open the blob. */
        fun open(payload: String, secret: String): String? = runCatching {
            val marker = "\"sealed\":\""
            val start = payload.indexOf(marker)
            if (start < 0) return null
            val from = start + marker.length
            val end = payload.indexOf('"', from)
            if (end < 0) return null
            val packed = Base64.getDecoder().decode(payload.substring(from, end))
            if (packed.size <= 12) return null
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(
                Cipher.DECRYPT_MODE,
                SecretKeySpec(deriveKey(secret), "AES"),
                GCMParameterSpec(128, packed.copyOfRange(0, 12)),
            )
            String(cipher.doFinal(packed.copyOfRange(12, packed.size)), Charsets.UTF_8)
        }.getOrNull()

        private fun deriveKey(secret: String): ByteArray {
            val spec = PBEKeySpec(
                secret.toCharArray(),
                KDF_SALT.toByteArray(Charsets.UTF_8),
                PBKDF2_ITERATIONS,
                256,
            )
            return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
                .generateSecret(spec)
                .encoded
        }
    }
}
