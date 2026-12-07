package com.iamfaizankhalid.mithaq.core.security

/**
 * Admission control for new contact requests.
 *
 * The Noise handshake already proves that a requester owns the key behind its
 * ContactID. This guard bounds the remaining damage from a script that creates
 * many fresh identities: one request per identity per cooldown, a small number
 * of requests per source host, a global hourly budget, and a hard cap on how
 * many pending requests the user can be asked to review.
 */
class RequestGuard(
    private val clock: () -> Long = System::currentTimeMillis,
    private val identityCooldownMs: Long = IDENTITY_COOLDOWN_MS,
    private val hostWindowMs: Long = HOST_WINDOW_MS,
    private val hostLimit: Int = HOST_LIMIT,
    private val globalWindowMs: Long = GLOBAL_WINDOW_MS,
    private val globalLimit: Int = GLOBAL_LIMIT,
    private val maxPending: Int = MAX_PENDING,
) {
    enum class Decision { ACCEPT, COOLDOWN, HOST_LIMITED, GLOBAL_LIMITED, PENDING_FULL }

    private val lock = Any()
    private val lastByIdentity = HashMap<String, Long>()
    private val hostEvents = HashMap<String, ArrayDeque<Long>>()
    private val globalEvents = ArrayDeque<Long>()

    fun admit(
        contactId: String,
        host: String,
        pending: Int,
        ignoreCooldown: Boolean = false,
    ): Decision = synchronized(lock) {
        val now = clock()
        prune(now)
        if (pending >= maxPending) return Decision.PENDING_FULL
        // A peer the user removed is allowed to ask again right away: its
        // earlier attempt was dropped without the user seeing it.
        if (!ignoreCooldown) {
            lastByIdentity[contactId]?.let {
                if (now - it < identityCooldownMs) return Decision.COOLDOWN
            }
        }
        val events = hostEvents.getOrPut(host) { ArrayDeque() }
        if (events.size >= hostLimit) return Decision.HOST_LIMITED
        if (globalEvents.size >= globalLimit) return Decision.GLOBAL_LIMITED

        lastByIdentity[contactId] = now
        events.addLast(now)
        globalEvents.addLast(now)
        trimMaps()
        Decision.ACCEPT
    }

    fun pendingLimit(): Int = maxPending

    private fun prune(now: Long) {
        while (globalEvents.isNotEmpty() && now - globalEvents.first() >= globalWindowMs) {
            globalEvents.removeFirst()
        }
        hostEvents.values.forEach { events ->
            while (events.isNotEmpty() && now - events.first() >= hostWindowMs) {
                events.removeFirst()
            }
        }
        hostEvents.entries.removeAll { it.value.isEmpty() }
        lastByIdentity.entries.removeAll { now - it.value >= identityCooldownMs }
    }

    /** Keeps the maps bounded even under a long-running identity flood. */
    private fun trimMaps() {
        if (lastByIdentity.size > MAX_IDENTITIES) {
            lastByIdentity.entries.minByOrNull { it.value }?.let { lastByIdentity.remove(it.key) }
        }
        if (hostEvents.size > MAX_HOSTS) {
            hostEvents.entries
                .minByOrNull { it.value.firstOrNull() ?: Long.MAX_VALUE }
                ?.let { hostEvents.remove(it.key) }
        }
    }

    companion object {
        const val IDENTITY_COOLDOWN_MS = 10L * 60 * 1000
        const val HOST_WINDOW_MS = 10L * 60 * 1000
        const val HOST_LIMIT = 3
        const val GLOBAL_WINDOW_MS = 60L * 60 * 1000
        const val GLOBAL_LIMIT = 20
        const val MAX_PENDING = 8
        private const val MAX_IDENTITIES = 512
        private const val MAX_HOSTS = 128
    }
}
