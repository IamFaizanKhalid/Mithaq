package com.iamfaizankhalid.mithaq.core.rendezvous

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Client for the small rendezvous API. The server only swaps
 * opaque tickets between two devices; it never carries Mithaq traffic.
 *
 *   POST /v1/pairs                 {"ticket": "..."} -> {"code", "expires_at"}
 *   POST /v1/pairs/{code}/claim    -> {"ticket": "..."}
 *   GET  /v1/pairs/{code}/status   -> {"status": "open"} or 404
 */
class RendezvousClient(baseUrl: String) {
    private val base = ServerUrls.server(baseUrl).ifEmpty { DEFAULT_SERVER }

    data class Offer(val code: String, val expiresAt: String)

    suspend fun register(ticket: String): Offer = withContext(Dispatchers.IO) {
        val body = JSONObject().put("ticket", seal(ticket)).toString()
        val json = request("POST", "/v1/pairs", body)
        Offer(
            code = json.getString("code"),
            expiresAt = json.optString("expires_at"),
        )
    }

    suspend fun claim(code: String): String = withContext(Dispatchers.IO) {
        val normalized = normalizeCode(code)
        val json = request("POST", "/v1/pairs/$normalized/claim", null)
        val payload = json.getString("ticket")
        // A current client sends a sealed blob. Anything else is an older
        // client that uploaded the ticket as plain text.
        open(payload) ?: payload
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
            return runCatching { JSONObject(text) }.getOrNull()
                ?: throw IOException("rendezvous server returned an invalid response")
        } finally {
            connection.disconnect()
        }
    }

    class NotFound : IOException("pairing code not found")

    /**
     * Hides the ticket from the rendezvous server. This is a fixed key that
     * ships in the app, so it is obfuscation, not secrecy: anyone with the
     * APK can recover it. It only stops the server from reading the ticket by
     * eye or in its logs.
     */
    private fun seal(ticket: String): String {
        val iv = ByteArray(12).also { RANDOM.nextBytes(it) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(
            Cipher.ENCRYPT_MODE,
            SecretKeySpec(sealKey(), "AES"),
            GCMParameterSpec(128, iv),
        )
        val body = cipher.doFinal(ticket.toByteArray(Charsets.UTF_8))
        return SEAL_PREFIX + java.util.Base64.getEncoder().encodeToString(iv + body)
    }

    /** Returns null for a legacy plain ticket or a blob we cannot open. */
    private fun open(payload: String): String? = runCatching {
        if (!payload.startsWith(SEAL_PREFIX)) return null
        val packed = java.util.Base64.getDecoder().decode(payload.removePrefix(SEAL_PREFIX))
        if (packed.size <= 12) return null
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(
            Cipher.DECRYPT_MODE,
            SecretKeySpec(sealKey(), "AES"),
            GCMParameterSpec(128, packed.copyOfRange(0, 12)),
        )
        String(cipher.doFinal(packed.copyOfRange(12, packed.size)), Charsets.UTF_8)
    }.getOrNull()

    private fun sealKey(): ByteArray =
        MessageDigest.getInstance("SHA-256").digest(SEAL_SECRET.toByteArray(Charsets.UTF_8))

    companion object {
        const val DEFAULT_SERVER = "https://rendezvous.wisp.mooo.com"
        private const val SEAL_PREFIX = "MTHQ2."
        private const val SEAL_SECRET = "IamFaizanKhalid"
        private const val ALPHABET = "23456789ABCDEFGHJKLMNPQRSTUVWXYZ"
        private val RANDOM = SecureRandom()

        fun normalizeCode(code: String): String {
            val normalized = code.trim().uppercase()
            require(normalized.length == 6 && normalized.all { it in ALPHABET }) {
                "Enter the 6-character code"
            }
            return normalized
        }
    }
}
