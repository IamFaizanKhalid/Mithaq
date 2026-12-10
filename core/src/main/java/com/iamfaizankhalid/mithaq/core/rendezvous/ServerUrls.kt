package com.iamfaizankhalid.mithaq.core.rendezvous

/**
 * Validation shared by relay and rendezvous server stores.
 *
 * Only HTTPS is accepted. A URL must carry a host, and it may not carry
 * credentials, a query or a fragment: the stores keep the plain origin so the
 * same address always maps to the same saved entry.
 */
internal object ServerUrls {

    /** A relay origin: `https://host[:port]`, nothing after the host. */
    fun relay(raw: String): String {
        val normalized = https(raw) ?: return ""
        val uri = runCatching { java.net.URI(normalized) }.getOrNull() ?: return ""
        val path = uri.path.orEmpty()
        if (path.isNotEmpty() && path != "/") return ""
        return normalized
    }

    /** A rendezvous base URL: `https://host[:port][/path]`. */
    fun server(raw: String): String = https(raw) ?: return ""

    private fun https(raw: String): String? {
        val trimmed = raw.trim()
        if (!trimmed.startsWith("https://", ignoreCase = true)) return null
        // Keep the scheme canonical so the same address is stored once.
        val candidate = "https://" + trimmed.substring("https://".length)
        val cleaned = candidate.trimEnd('/')
        val uri = runCatching { java.net.URI(cleaned) }.getOrNull() ?: return null
        val host = uri.host?.trim().orEmpty()
        if (host.isEmpty() || host.any(Char::isWhitespace)) return null
        if (uri.userInfo != null || uri.rawQuery != null || uri.rawFragment != null) return null
        if (uri.port !in -1..65535) return null
        return cleaned
    }

    /** Host part of a URL, or empty when it cannot be parsed. */
    fun host(url: String): String =
        runCatching { java.net.URI(url).host }.getOrNull()?.trim()?.trimEnd('.').orEmpty()
}
