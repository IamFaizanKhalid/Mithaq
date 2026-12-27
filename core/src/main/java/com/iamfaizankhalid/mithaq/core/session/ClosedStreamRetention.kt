package com.iamfaizankhalid.mithaq.core.session

import java.util.concurrent.ConcurrentHashMap

/**
 * Short-lived ownership of stream handles after the peer sends CLOSE.
 *
 * DATA frames that arrived just before CLOSE (for example a final application
 * ACK) are still sitting in the stream buffer. Dropping the handle at CLOSE
 * makes those bytes unreadable, so the stream stays addressable here until
 * the app closes it or the retention window ends.
 */
internal class ClosedStreamRetention<T>(
    private val retentionMs: Long,
) {
    private data class Retained<T>(val value: T, val expiresAtMs: Long)

    private val entries = ConcurrentHashMap<Int, Retained<T>>()

    fun retain(streamId: Int, value: T, nowMs: Long = System.currentTimeMillis()) {
        entries[streamId] = Retained(value, nowMs + retentionMs)
    }

    fun get(streamId: Int, nowMs: Long = System.currentTimeMillis()): T? {
        val entry = entries[streamId] ?: return null
        if (nowMs >= entry.expiresAtMs) {
            entries.remove(streamId, entry)
            return null
        }
        return entry.value
    }

    fun remove(streamId: Int): T? = entries.remove(streamId)?.value

    fun remove(streamId: Int, value: T): Boolean {
        val entry = entries[streamId] ?: return false
        if (entry.value !== value) return false
        return entries.remove(streamId, entry)
    }

    fun removeWhere(predicate: (T) -> Boolean) {
        entries.entries.removeIf { predicate(it.value.value) }
    }

    fun prune(nowMs: Long = System.currentTimeMillis()) {
        entries.entries.removeIf { nowMs >= it.value.expiresAtMs }
    }

    fun clear() = entries.clear()

    fun size(): Int = entries.size
}
