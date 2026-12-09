package com.iamfaizankhalid.mithaq.core.dht

import android.content.Context
import com.iamfaizankhalid.mithaq.core.contacts.Endpoint
import org.json.JSONArray
import java.io.File

/**
 * User-configured bootstrap endpoints. Mithaq does not ship or operate a
 * public bootstrap node, so the list starts empty and is only ever filled by
 * the user (or by whoever runs a compatible node).
 */
class DhtStore(context: Context) {
    private val file = File(context.filesDir, "dht-bootstrap.json")

    fun bootstrap(): List<Endpoint> = runCatching {
        if (!file.exists()) return emptyList()
        val array = JSONArray(file.readText())
        buildList {
            for (i in 0 until array.length()) {
                DhtAddresses.parse(array.optString(i))?.let(::add)
            }
        }.distinctBy { it.label() }
    }.getOrDefault(emptyList())

    fun save(nodes: List<Endpoint>) {
        val array = JSONArray()
        nodes.distinctBy { it.label() }.forEach { array.put(it.label()) }
        runCatching {
            val tmp = File(file.parentFile, "${file.name}.tmp")
            tmp.writeText(array.toString())
            if (!tmp.renameTo(file)) {
                file.delete()
                tmp.renameTo(file)
            }
        }
    }

    fun add(endpoint: Endpoint): Boolean {
        if (!DhtAddresses.isValidEndpoint(endpoint)) return false
        val current = bootstrap()
        if (current.any { it.label() == endpoint.label() }) return false
        save(current + endpoint)
        return true
    }

    fun remove(endpoint: Endpoint): Boolean {
        val current = bootstrap()
        val next = current.filterNot { it.label() == endpoint.label() }
        if (next.size == current.size) return false
        save(next)
        return true
    }
}
