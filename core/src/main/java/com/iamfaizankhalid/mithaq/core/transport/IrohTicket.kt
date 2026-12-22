package com.iamfaizankhalid.mithaq.core.transport

import org.json.JSONArray
import org.json.JSONObject

/**
 * Reads and updates the relay fields shared by Iroh tickets and signed
 * endpoint records.
 *
 * A ticket may carry the current home relay in `relay` and additional selected
 * relays in `relays`. Older tickets only have `relay`; endpoint records may
 * have `relays` without `relay` when they were published just before the
 * endpoint attached to a home relay. Both layouts name real dial candidates.
 */
internal object IrohTicket {
    /** Relays in preference order: `relay` first, then the `relays` array. */
    fun relays(ticket: String?): List<String> {
        if (ticket.isNullOrBlank()) return emptyList()
        val json = runCatching { JSONObject(ticket.trim()) }.getOrNull() ?: return emptyList()
        return relays(json)
    }

    fun relays(json: JSONObject): List<String> {
        val result = LinkedHashSet<String>()
        json.optString("relay").trim().takeIf { it.isNotEmpty() }?.let { result += it }
        val array = json.optJSONArray("relays") ?: return result.toList()
        for (index in 0 until array.length()) {
            val value = array.optString(index).trim()
            if (value.isNotEmpty()) result += value
        }
        return result.toList()
    }

    fun primaryRelay(ticket: String?): String? = relays(ticket).firstOrNull()

    /**
     * Keeps the previous ticket's relays when a freshly saved ticket has none.
     *
     * A newly started or rebound endpoint can publish a signed record before it
     * has attached to any relay. Replacing the saved ticket with that record
     * would erase every relay address and leave only direct paths, so carry
     * the previous relays forward until a record carries fresh ones.
     */
    fun preserveRelays(ticket: String, previousTicket: String?): String {
        val json = runCatching { JSONObject(ticket.trim()) }.getOrNull() ?: return ticket
        if (relays(json).isNotEmpty()) return ticket
        val previous = relays(previousTicket)
        if (previous.isEmpty()) return ticket
        val array = JSONArray()
        previous.forEach { array.put(it) }
        return json.put("relays", array).toString()
    }

    /**
     * Keeps only relays in [selected] on a stored ticket. A peer's ticket or
     * an older saved ticket may name relays this device has since unchecked;
     * those must not stay in the contact book where a fallback could pick
     * them up.
     */
    fun retainRelays(ticket: String, selected: List<String>): String {
        val json = runCatching { JSONObject(ticket.trim()) }.getOrNull() ?: return ticket
        val current = relays(json)
        val allowed = RelayPolicy.filterSelected(current, selected)
        if (allowed == current) return ticket
        json.remove("relay")
        json.remove("relays")
        if (allowed.isNotEmpty()) {
            json.put("relay", allowed.first())
            if (allowed.size > 1) {
                val array = JSONArray()
                allowed.drop(1).forEach { array.put(it) }
                json.put("relays", array)
            }
        }
        return json.toString()
    }
}
