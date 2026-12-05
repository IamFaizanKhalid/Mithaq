package com.iamfaizankhalid.mithaq.core.rendezvous

import android.content.Context
import org.json.JSONArray

/** Custom relays added by the user. n0 relays stay available as the default. */
class RelayStore(context: Context) {
    private val prefs = context.getSharedPreferences("mithaq_relays", Context.MODE_PRIVATE)

    fun servers(): List<String> = runCatching {
        val array = JSONArray(prefs.getString(KEY_SERVERS, "[]") ?: "[]")
        (0 until array.length()).mapNotNull { normalize(array.optString(it)).takeIf(String::isNotEmpty) }
    }.getOrDefault(emptyList()).distinct()

    fun add(url: String): Boolean {
        val normalized = normalize(url)
        if (normalized.isEmpty()) return false
        val current = servers()
        if (normalized in current) return false
        prefs.edit().putString(KEY_SERVERS, JSONArray(current + normalized).toString()).apply()
        return true
    }

    fun remove(url: String): Boolean {
        val normalized = normalize(url)
        val current = servers()
        if (normalized !in current) return false
        prefs.edit().putString(KEY_SERVERS, JSONArray(current - normalized).toString()).apply()
        return true
    }

    private fun normalize(url: String): String {
        val trimmed = url.trim().trimEnd('/')
        if (!trimmed.startsWith("https://") && !trimmed.startsWith("http://")) return ""
        return trimmed
    }

    private companion object {
        const val KEY_SERVERS = "servers"
    }
}
