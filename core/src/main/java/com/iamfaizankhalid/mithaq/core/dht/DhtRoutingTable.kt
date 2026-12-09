package com.iamfaizankhalid.mithaq.core.dht

import com.iamfaizankhalid.mithaq.core.contacts.Endpoint

data class DhtContact(
    val id: NodeId,
    val endpoint: Endpoint,
    var lastSeenEpochMs: Long,
    var failures: Int = 0,
    /** A bootstrap endpoint whose real node ID is not known yet. */
    val synthetic: Boolean = false,
)

/**
 * One k-bucket per bit of the 160-bit identifier space. Buckets keep the most
 * recently seen nodes. A full bucket only accepts a new node when an existing
 * entry has failed repeatedly or has gone stale, which keeps the table stable
 * without letting one busy host flush everyone else out.
 */
class DhtRoutingTable(
    private val self: NodeId,
    private val k: Int = 16,
) {
    private val buckets = Array(NodeId.BITS) { LinkedHashMap<NodeId, DhtContact>() }
    private val lock = Any()

    fun add(id: NodeId, endpoint: Endpoint, nowEpochMs: Long): Boolean {
        if (id == self) return false
        val index = self.bucketIndex(id)
        if (index !in 0 until NodeId.BITS) return false
        synchronized(lock) {
            val bucket = buckets[index]
            val existing = bucket.remove(id)
            if (existing != null) {
                bucket[id] = existing.copy(
                    endpoint = endpoint,
                    lastSeenEpochMs = nowEpochMs,
                    failures = 0,
                )
                return true
            }
            if (bucket.size < k) {
                bucket[id] = DhtContact(id, endpoint, nowEpochMs)
                return true
            }
            val stale = bucket.values.firstOrNull {
                it.failures >= 2 || nowEpochMs - it.lastSeenEpochMs > STALE_MS
            }
            if (stale != null) {
                bucket.remove(stale.id)
                bucket[id] = DhtContact(id, endpoint, nowEpochMs)
                return true
            }
            return false
        }
    }

    fun markFailure(id: NodeId) {
        val index = self.bucketIndex(id)
        if (index !in 0 until NodeId.BITS) return
        synchronized(lock) {
            val bucket = buckets[index]
            val contact = bucket[id] ?: return
            contact.failures += 1
            // Keep the failed node at the newest position so it gets a final
            // chance before a replacement evicts it.
            bucket.remove(id)
            bucket[id] = contact
        }
    }

    fun remove(id: NodeId) {
        val index = self.bucketIndex(id)
        if (index !in 0 until NodeId.BITS) return
        synchronized(lock) {
            buckets[index].remove(id)
        }
    }

    fun closest(target: NodeId, count: Int): List<DhtContact> = synchronized(lock) {
        buckets.asSequence()
            .flatMap { it.values.asSequence() }
            .sortedWith { a, b -> NodeId.compareDistance(a.id, b.id, target) }
            .take(count)
            .toList()
    }

    fun all(): List<DhtContact> = synchronized(lock) {
        buckets.flatMap { it.values }
    }

    fun size(): Int = synchronized(lock) { buckets.sumOf { it.size } }

    fun clear() = synchronized(lock) {
        buckets.forEach { it.clear() }
    }

    companion object {
        const val STALE_MS = 15 * 60_000L
    }
}
