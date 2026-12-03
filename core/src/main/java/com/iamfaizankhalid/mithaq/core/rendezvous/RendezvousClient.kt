package com.iamfaizankhalid.mithaq.core.rendezvous

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * Client for the small Wisp-compatible rendezvous API. The server only swaps
 * opaque tickets between two devices; it never carries Mithaq traffic.
 *
 *   POST /v1/pairs                 {"ticket": "..."} -> {"code", "expires_at"}
 *   POST /v1/pairs/{code}/claim    -> {"ticket": "..."}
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
        private const val ALPHABET = "23456789ABCDEFGHJKLMNPQRSTUVWXYZ"

        fun normalizeCode(code: String): String {
            val normalized = code.trim().uppercase()
            require(normalized.length == 6 && normalized.all { it in ALPHABET }) {
                "Enter the 6-character code"
            }
            return normalized
        }
    }
}
