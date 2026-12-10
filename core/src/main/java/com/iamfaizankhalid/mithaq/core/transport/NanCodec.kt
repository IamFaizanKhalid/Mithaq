package com.iamfaizankhalid.mithaq.core.transport

import java.security.MessageDigest

/** What a Wi-Fi Aware peer advertises: who it is and which TCP port it listens on. */
data class NanPeerInfo(val contactId: String, val port: Int, val name: String)

/**
 * Wi-Fi Aware service payloads. A NAN service-specific information field is
 * at most 255 bytes, so the record stays deliberately small and text-based.
 * The contact id is the identity proof; the port only says where to dial after
 * the data path exists.
 */
object NanCodec {
    private const val PREFIX = "M1"
    private const val DISCOVER = "M1|"
    private const val DIAL = "M1D|"
    private const val MAX_INFO = 255

    fun advertise(info: NanPeerInfo): ByteArray {
        val head = "$DISCOVER${info.contactId}|${info.port}|"
        val budget = (MAX_INFO - head.toByteArray(Charsets.UTF_8).size).coerceAtLeast(0)
        val name = truncateUtf8(info.name, budget)
        return (head + name).toByteArray(Charsets.UTF_8)
    }

    fun parseAdvertise(bytes: ByteArray?): NanPeerInfo? {
        val text = bytes?.toString(Charsets.UTF_8) ?: return null
        if (!text.startsWith(DISCOVER)) return null
        val parts = text.removePrefix(DISCOVER).split('|', limit = 3)
        if (parts.size < 2) return null
        val contactId = parts[0].takeIf { it.isNotBlank() } ?: return null
        val port = parts[1].toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
        val name = parts.getOrNull(2).orEmpty().trim()
        return NanPeerInfo(contactId, port, name.ifEmpty { "Nearby device" })
    }

    fun dialMessage(contactId: String, port: Int): ByteArray =
        "$DIAL$contactId|$port".toByteArray(Charsets.UTF_8)

    fun parseDialMessage(bytes: ByteArray?): NanPeerInfo? {
        val text = bytes?.toString(Charsets.UTF_8) ?: return null
        if (!text.startsWith(DIAL)) return null
        val parts = text.removePrefix(DIAL).split('|', limit = 2)
        if (parts.size < 2) return null
        val contactId = parts[0].takeIf { it.isNotBlank() } ?: return null
        val port = parts[1].toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
        return NanPeerInfo(contactId, port, "")
    }

    fun isMithaq(bytes: ByteArray?): Boolean {
        val text = bytes?.toString(Charsets.UTF_8) ?: return false
        return text.startsWith(PREFIX)
    }

    private fun truncateUtf8(value: String, maxBytes: Int): String {
        var used = 0
        val builder = StringBuilder()
        for (char in value) {
            val size = char.toString().toByteArray(Charsets.UTF_8).size
            if (used + size > maxBytes) break
            builder.append(char)
            used += size
        }
        return builder.toString()
    }
}

/**
 * A pre-shared key both sides derive from the two contact ids. Wi-Fi Aware
 * needs a passphrase of 8 to 63 characters; the sorted pair makes the value
 * stable no matter who dials, and the Noise handshake still authenticates the
 * peer afterwards.
 */
object NanPsk {
    fun derive(localContactId: String, remoteContactId: String): String {
        if (localContactId.isBlank() || remoteContactId.isBlank() || localContactId == remoteContactId) {
            throw IllegalArgumentException("Two different contact ids are required")
        }
        val material = listOf(localContactId, remoteContactId).sorted().joinToString("|")
        val digest = MessageDigest.getInstance("SHA-256").digest(material.toByteArray(Charsets.UTF_8))
        return "mithaq-" + digest.copyOf(16).joinToString("") { "%02x".format(it) }
    }
}
