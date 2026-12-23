package com.iamfaizankhalid.mithaq.core

/**
 * Pure rules for Mithaq's universal shutdown switch. The switch lives above
 * the individual transport options: when it is on, nothing may dial, listen,
 * discover, publish endpoints or open app streams, regardless of the saved
 * per-transport switches.
 */
internal object ConnectionSuspensionPolicy {
    fun connectionsAllowed(
        started: Boolean,
        identityLocked: Boolean,
        suspended: Boolean,
    ): Boolean = started && !identityLocked && !suspended

    fun applicationState(
        suspended: Boolean,
        revoked: Boolean,
        approved: Boolean,
        registered: Int,
        unavailable: Int,
        pending: Int,
        suspendedState: Int,
    ): Int = when {
        revoked -> unavailable
        !approved -> pending
        suspended -> suspendedState
        else -> registered
    }

    fun reachability(suspended: Boolean, current: Int, unreachable: Int): Int =
        if (suspended) unreachable else current
}
