package com.iamfaizankhalid.mithaq.core.endpoint

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * DHT bootstrap nodes and their selection. All nodes are treated the same;
 * one or more are always selected, with router.bittorrent.com selected by
 * default.
 */
class DhtNodeStore(context: Context) {
    private val prefs = context.getSharedPreferences("mithaq_dht", Context.MODE_PRIVATE)

    @Synchronized
    fun nodes(): List<DhtNode> {
        if (!prefs.contains(KEY_NODES)) return DhtNode.PRESETS
        val saved = parseNodes(readArray(KEY_NODES))
        return saved.ifEmpty { DhtNode.PRESETS }
    }

    /** Always returns at least one node. */
    @Synchronized
    fun selected(): List<DhtNode> {
        val all = nodes()
        val saved = readArray(KEY_SELECTED)
            .mapNotNull { DhtNode.parse(it)?.label() }
            .toSet()
        val picked = all.filter { it.label() in saved }
        if (picked.isNotEmpty()) return picked
        return listOf(
            all.firstOrNull { it.label() == DhtNode.DEFAULT.label() } ?: all.first(),
        )
    }

    @Synchronized
    fun setSelected(node: DhtNode, selected: Boolean): Boolean {
        val all = nodes()
        val normalized = DhtNode.parse(node.label()) ?: return false
        val label = normalized.label()
        if (all.none { it.label() == label }) return false
        val current = selected().map { it.label() }.toSet()
        if (selected) {
            if (label in current) return false
            val labels = current + label
            writeSelected(all.filter { it.label() in labels })
            return true
        }
        if (label !in current || current.size <= 1) return false
        val labels = current - label
        writeSelected(all.filter { it.label() in labels })
        return true
    }

    @Synchronized
    fun add(node: DhtNode): Boolean {
        val normalized = DhtNode.parse(node.label()) ?: return false
        val current = nodes()
        if (current.any { it.label() == normalized.label() }) return false
        prefs.edit()
            .putString(KEY_NODES, labels(current + normalized))
            .apply()
        return true
    }

    @Synchronized
    fun remove(node: DhtNode): Boolean {
        val normalized = DhtNode.parse(node.label()) ?: return false
        val label = normalized.label()
        val all = nodes()
        if (all.none { it.label() == label }) return false
        val active = selected()
        if (active.any { it.label() == label } && active.size <= 1) return false
        val remaining = all.filterNot { it.label() == label }
        if (remaining.isEmpty()) return false
        prefs.edit()
            .putString(KEY_NODES, labels(remaining))
            .putString(KEY_SELECTED, labels(active.filterNot { it.label() == label }))
            .apply()
        return true
    }

    @Synchronized
    fun exportState(): JSONObject = JSONObject()
        .put("nodes", JSONArray(nodes().map { it.label() }))
        .put("selected", JSONArray(selected().map { it.label() }))

    @Synchronized
    fun importState(state: JSONObject) {
        val all = parseNodes(state.optJSONArray("nodes"))
            .ifEmpty { DhtNode.PRESETS }
        val requested = strings(state.optJSONArray("selected"))
            .mapNotNull { DhtNode.parse(it)?.label() }
            .toSet()
        val active = all.filter { it.label() in requested }.ifEmpty {
            listOf(all.firstOrNull { it.label() == DhtNode.DEFAULT.label() } ?: all.first())
        }
        prefs.edit()
            .putString(KEY_NODES, labels(all))
            .putString(KEY_SELECTED, labels(active))
            .commit()
    }

    private fun writeSelected(selected: List<DhtNode>) {
        prefs.edit()
            .putString(KEY_SELECTED, labels(selected))
            .apply()
    }

    private fun readArray(key: String): List<String> = runCatching {
        strings(JSONArray(prefs.getString(key, "[]") ?: "[]"))
    }.getOrDefault(emptyList())

    private fun parseNodes(array: JSONArray?): List<DhtNode> =
        strings(array).mapNotNull(DhtNode::parse).distinctBy { it.label() }

    private fun parseNodes(values: List<String>): List<DhtNode> =
        values.mapNotNull(DhtNode::parse).distinctBy { it.label() }

    private fun strings(array: JSONArray?): List<String> {
        if (array == null) return emptyList()
        return (0 until array.length()).mapNotNull {
            array.optString(it).takeIf(String::isNotEmpty)
        }
    }

    private fun labels(nodes: List<DhtNode>): String =
        JSONArray(nodes.map { it.label() }).toString()

    private companion object {
        const val KEY_NODES = "nodes"
        const val KEY_SELECTED = "selected"
    }
}
