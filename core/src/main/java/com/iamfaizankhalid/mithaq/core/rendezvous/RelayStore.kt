package com.iamfaizankhalid.mithaq.core.rendezvous

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * Relay selections. Custom relays and built-in n0 relays are tracked
 * separately; a null default set means the user has never chosen, so the
 * caller can fall back to the closest n0 region.
 */
class RelayStore(context: Context) {
    private val prefs = context.getSharedPreferences("mithaq_relays", Context.MODE_PRIVATE)

    /** Every custom relay the user has added, enabled or not. */
    fun servers(): List<String> = runCatching {
        val array = JSONArray(prefs.getString(KEY_SERVERS, "[]") ?: "[]")
        (0 until array.length()).mapNotNull { normalize(array.optString(it)).takeIf(String::isNotEmpty) }
    }.getOrDefault(emptyList()).distinct()

    /** Selected built-in relays, or null when the user has never chosen. */
    fun enabledDefaults(): Set<String>? = runCatching {
        prefs.getString(KEY_ENABLED_DEFAULTS, null)?.let { raw ->
            val array = JSONArray(raw)
            (0 until array.length())
                .mapNotNull { normalize(array.optString(it)).takeIf(String::isNotEmpty) }
                .toSet()
        }
    }.getOrNull()

    fun setEnabledDefaults(urls: Set<String>) {
        prefs.edit()
            .putString(KEY_ENABLED_DEFAULTS, JSONArray(urls.toList()).toString())
            .apply()
    }

    /** Whether one custom relay is selected. */
    fun isEnabled(url: String): Boolean {
        val normalized = normalize(url)
        return normalized.isNotEmpty() && normalized !in disabled()
    }

    fun setEnabled(url: String, enabled: Boolean): Boolean {
        val normalized = normalize(url)
        if (normalized.isEmpty() || normalized !in servers()) return false
        val current = disabled()
        val next = if (enabled) current - normalized else current + normalized
        if (next == current) return false
        saveDisabled(next)
        return true
    }

    /** Custom relays that are currently selected. */
    fun enabledServers(): List<String> = servers().filter { it !in disabled() }


    fun add(url: String): Boolean {
        val normalized = normalize(url)
        if (normalized.isEmpty()) return false
        val current = servers()
        if (normalized in current) return false
        prefs.edit().putString(KEY_SERVERS, JSONArray(current + normalized).toString()).apply()
        // A newly added relay is selected, even if an older copy was disabled.
        saveDisabled(disabled() - normalized)
        return true
    }

    fun remove(url: String): Boolean {
        val normalized = normalize(url)
        val current = servers()
        if (normalized !in current) return false
        prefs.edit().putString(KEY_SERVERS, JSONArray(current - normalized).toString()).apply()
        saveDisabled(disabled() - normalized)
        return true
    }

    private fun disabled(): Set<String> = runCatching {
        val array = JSONArray(prefs.getString(KEY_DISABLED, "[]") ?: "[]")
        (0 until array.length()).mapNotNull { normalize(array.optString(it)).takeIf(String::isNotEmpty) }
    }.getOrDefault(emptySet()).toSet()

    private fun saveDisabled(values: Set<String>) {
        prefs.edit().putString(KEY_DISABLED, JSONArray(values.toList()).toString()).apply()
    }

    /** Portable relay settings for a settings backup. */
    fun exportState(): JSONObject = JSONObject()
        .put("servers", JSONArray(servers()))
        .put("disabled", JSONArray(disabled().toList()))
        .apply {
            enabledDefaults()?.let { put("selectedDefaults", JSONArray(it.toList())) }
        }

    fun importState(state: JSONObject) {
        val servers = strings(state.optJSONArray("servers")).map(::normalize).filter(String::isNotEmpty)
        val disabled = strings(state.optJSONArray("disabled")).map(::normalize).filter(String::isNotEmpty)
        val edit = prefs.edit()
            .putString(KEY_SERVERS, JSONArray(servers.distinct()).toString())
            .putString(KEY_DISABLED, JSONArray(disabled.toSet().toList()).toString())
        val defaults = state.optJSONArray("selectedDefaults")
        if (defaults == null) {
            edit.remove(KEY_ENABLED_DEFAULTS)
        } else {
            val keys = strings(defaults).map(::normalize).filter(String::isNotEmpty).toSet()
            edit.putString(KEY_ENABLED_DEFAULTS, JSONArray(keys.toList()).toString())
        }
        edit.commit()
    }

    private fun strings(array: JSONArray?): List<String> {
        if (array == null) return emptyList()
        return (0 until array.length()).mapNotNull { array.optString(it).takeIf(String::isNotEmpty) }
    }

    private fun normalize(url: String): String = ServerUrls.relay(url)

    private companion object {
        const val KEY_SERVERS = "servers"
        const val KEY_DISABLED = "disabled"
        const val KEY_ENABLED_DEFAULTS = "selectedDefaults"
    }
}
