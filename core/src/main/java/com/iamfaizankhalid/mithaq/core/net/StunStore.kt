package com.iamfaizankhalid.mithaq.core.net

import android.content.Context
import org.json.JSONArray

/**
 * STUN server presets and user additions. Built-in public servers are only
 * labels until the user enables STUN and asks for a test; nothing here opens a
 * socket or contacts a server.
 */
class StunStore(context: Context) {
    private val prefs = context.getSharedPreferences("mithaq_stun", Context.MODE_PRIVATE)

    fun custom(): List<StunServer> = runCatching {
        val array = JSONArray(prefs.getString(KEY_SERVERS, "[]") ?: "[]")
        (0 until array.length()).mapNotNull { index ->
            StunServer.parse(array.optString(index))?.copy(builtIn = false)
        }
    }.getOrDefault(emptyList()).distinctBy { it.label() }

    fun servers(): List<StunServer> =
        (StunServer.BUILT_IN + custom()).distinctBy { it.label() }

    fun selected(): StunServer {
        val saved = prefs.getString(KEY_SELECTED, null)
        return saved?.let(StunServer::parse)
            ?.takeIf { candidate -> servers().any { it.label() == candidate.label() } }
            ?: StunServer.BUILT_IN.first()
    }

    fun select(server: StunServer) {
        if (servers().none { it.label() == server.label() }) add(server)
        prefs.edit().putString(KEY_SELECTED, server.label()).apply()
    }

    fun add(server: StunServer): Boolean {
        val normalized = StunServer.parse(server.label()) ?: return false
        if (servers().any { it.label() == normalized.label() }) return false
        prefs.edit()
            .putString(KEY_SERVERS, JSONArray(custom() + normalized).toString())
            .apply()
        return true
    }

    fun remove(server: StunServer): Boolean {
        if (server.builtIn) return false
        val current = custom()
        if (current.none { it.label() == server.label() }) return false
        val updated = current.filterNot { it.label() == server.label() }
        prefs.edit().putString(KEY_SERVERS, JSONArray(updated).toString()).apply()
        if (selected().label() == server.label()) {
            prefs.edit().putString(KEY_SELECTED, StunServer.BUILT_IN.first().label()).apply()
        }
        return true
    }

    private companion object {
        const val KEY_SERVERS = "servers"
        const val KEY_SELECTED = "selected"
    }
}
