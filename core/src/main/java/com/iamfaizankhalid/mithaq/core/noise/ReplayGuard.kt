package com.iamfaizankhalid.mithaq.core.noise

import com.iamfaizankhalid.mithaq.core.util.sha256

/**
 * Admission control for inbound Noise handshakes.
 *
 * Two independent protections are applied before any handshake work:
 *
 *  - a replay cache of raw msg1 hashes that keeps the full ten-minute window
 *    (no early eviction) and refuses new entries instead of dropping unexpired
 *    ones ([Decision.CACHE_FULL]);
 *  - token buckets per contact (5/min) and globally (30/min).
 *
 * A Noise handshake cannot be *completed* from replayed bytes because the
 * initiator's ephemeral private key is never on the wire, but replaying msg1
 * still costs a responder an ephemeral key and a DH. The cache makes those
 * attempts cheap to reject and the rate limit bounds the damage.
 */
class ReplayGuard(
    private val windowMs: Long = WINDOW_MS,
    private val capacity: Int = CAPACITY,
    private val perContactPerMinute: Int = PER_CONTACT_PER_MINUTE,
    private val globalPerMinute: Int = GLOBAL_PER_MINUTE,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    enum class Decision { ACCEPT, REPLAY, RATE_LIMITED, CACHE_FULL }

    private class Bucket(var tokens: Double, var lastRefill: Long)

    private val lock = Any()
    private val seen = LinkedHashMap<String, Long>() // msg1 hash -> expiry
    private val contactBuckets = HashMap<String, Bucket>()
    private val globalBucket = Bucket(globalPerMinute.toDouble(), clock())

    /** Checks the rate limit only; call before reading msg1. */
    fun admit(contactId: String): Decision = synchronized(lock) {
        val now = clock()
        if (!takeToken(globalBucket, globalPerMinute, now)) return Decision.RATE_LIMITED
        val bucket = contactBuckets.getOrPut(contactId) {
            Bucket(perContactPerMinute.toDouble(), now)
        }
        if (!takeToken(bucket, perContactPerMinute, now)) return Decision.RATE_LIMITED
        Decision.ACCEPT
    }

    /** Records msg1; rejects exact replays and a full unexpired window. */
    fun record(msg1: ByteArray): Decision = synchronized(lock) {
        val now = clock()
        prune(now)
        val key = sha256(msg1).joinToString("") { "%02x".format(it) }
        if (seen.containsKey(key)) return Decision.REPLAY
        if (seen.size >= capacity) return Decision.CACHE_FULL
        seen[key] = now + windowMs
        Decision.ACCEPT
    }

    fun size(): Int = synchronized(lock) { prune(clock()); seen.size }

    private fun takeToken(bucket: Bucket, perMinute: Int, now: Long): Boolean {
        val elapsed = (now - bucket.lastRefill).coerceAtLeast(0)
        bucket.lastRefill = now
        bucket.tokens = (bucket.tokens + elapsed * perMinute / 60_000.0)
            .coerceAtMost(perMinute.toDouble())
        if (bucket.tokens < 1.0) return false
        bucket.tokens -= 1.0
        return true
    }

    private fun prune(now: Long) {
        val iterator = seen.entries.iterator()
        while (iterator.hasNext()) {
            if (iterator.next().value <= now) iterator.remove() else break
        }
    }

    companion object {
        const val WINDOW_MS = 10L * 60 * 1000
        const val CAPACITY = 1_024
        const val PER_CONTACT_PER_MINUTE = 5
        const val GLOBAL_PER_MINUTE = 30
    }
}
