package com.iamfaizankhalid.mithaq.core.rendezvous

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** Saved rendezvous servers, with the public one always available. */
class ServerStore(context: Context) {
    private val prefs = context.getSharedPreferences("mithaq_servers", Context.MODE_PRIVATE)

    fun servers(): List<String> {
        val raw = prefs.getString(KEY_SERVERS, null)
        val saved = if (raw == null) {
            emptyList()
        } else {
            runCatching {
                val array = JSONArray(raw)
                buildList { for (i in 0 until array.length()) add(array.optString(i)) }
            }.getOrDefault(emptyList())
        }
        return (saved + RendezvousClient.DEFAULT_SERVER)
            .map(::normalize)
            .filter { it.isNotEmpty() }
            .distinct()
    }

    fun selected(): String {
        val saved = prefs.getString(KEY_SELECTED, null)?.let(::normalize)
        return saved?.takeIf { it in servers() } ?: RendezvousClient.DEFAULT_SERVER
    }

    fun select(url: String) {
        val normalized = normalize(url)
        if (normalized.isEmpty()) return
        if (normalized !in servers()) add(normalized)
        prefs.edit().putString(KEY_SELECTED, normalized).apply()
    }

    fun add(url: String): Boolean {
        val normalized = normalize(url)
        if (normalized.isEmpty()) return false
        val current = servers()
        if (normalized in current) return false
        val updated = current + normalized
        prefs.edit().putString(KEY_SERVERS, JSONArray(updated).toString()).apply()
        return true
    }

    fun remove(url: String): Boolean {
        val normalized = normalize(url)
        if (normalized == RendezvousClient.DEFAULT_SERVER) return false
        val updated = servers().filterNot { it == normalized }
        prefs.edit().putString(KEY_SERVERS, JSONArray(updated).toString()).apply()
        if (selected() == normalized) {
            prefs.edit().putString(KEY_SELECTED, RendezvousClient.DEFAULT_SERVER).apply()
        }
        return true
    }

    /** Portable rendezvous settings for a settings backup. */
    fun exportState(): JSONObject = JSONObject()
        .put("servers", JSONArray(servers().filterNot { it == RendezvousClient.DEFAULT_SERVER }))
        .put("selected", selected())

    fun importState(state: JSONObject) {
        val servers = strings(state.optJSONArray("servers"))
            .map(::normalize)
            .filter { it.isNotEmpty() && it != RendezvousClient.DEFAULT_SERVER }
            .distinct()
        val selected = normalize(state.optString("selected"))
        val edit = prefs.edit()
            .putString(KEY_SERVERS, JSONArray(servers).toString())
        if (selected.isNotEmpty() && (selected == RendezvousClient.DEFAULT_SERVER || selected in servers)) {
            edit.putString(KEY_SELECTED, selected)
        } else {
            edit.remove(KEY_SELECTED)
        }
        edit.commit()
    }

    private fun strings(array: JSONArray?): List<String> {
        if (array == null) return emptyList()
        return (0 until array.length()).mapNotNull { array.optString(it).takeIf(String::isNotEmpty) }
    }

    private fun normalize(url: String): String = ServerUrls.server(url)

    private companion object {
        const val KEY_SERVERS = "servers"
        const val KEY_SELECTED = "selected"
    }
}
