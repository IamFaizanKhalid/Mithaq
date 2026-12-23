package com.iamfaizankhalid.mithaq.core

import org.json.JSONArray
import org.json.JSONObject

/**
 * Portable per-app access policy stored in Mithaq settings backups: which
 * apps are allowed to use Mithaq, which are blocked, and when each allowed
 * app was approved. Runtime-only values such as the last-active time and
 * open streams are intentionally not part of the backup.
 */
internal data class AppAccessPolicy(
    val approved: Set<String> = emptySet(),
    val revoked: Set<String> = emptySet(),
    val approvedAt: Map<String, Long> = emptyMap(),
) {
    fun toJson(): JSONObject {
        val allowed = approved - revoked
        val times = JSONObject()
        allowed.sorted().forEach { appId ->
            approvedAt[appId]?.takeIf { it > 0L }?.let { times.put(appId, it) }
        }
        return JSONObject()
            .put("approved", JSONArray(allowed.sorted()))
            .put("revoked", JSONArray(revoked.sorted()))
            .put("approvedAt", times)
    }

    companion object {
        fun fromJson(json: JSONObject): AppAccessPolicy {
            val approved = readIds(json.optJSONArray("approved"))
            val revoked = readIds(json.optJSONArray("revoked"))
            val allowed = approved - revoked
            val times = HashMap<String, Long>()
            json.optJSONObject("approvedAt")?.let { rawTimes ->
                rawTimes.keys().forEach { appId ->
                    if (appId !in allowed) return@forEach
                    val approvedAt = rawTimes.optLong(appId, 0L)
                    if (approvedAt > 0L) times[appId] = approvedAt
                }
            }
            return AppAccessPolicy(
                approved = allowed,
                revoked = revoked,
                approvedAt = times,
            )
        }

        private fun readIds(array: JSONArray?): Set<String> {
            if (array == null) return emptySet()
            val ids = LinkedHashSet<String>()
            for (index in 0 until array.length()) {
                val appId = array.optString(index)
                if (appId.isNotBlank()) ids += appId
            }
            return ids
        }
    }
}
