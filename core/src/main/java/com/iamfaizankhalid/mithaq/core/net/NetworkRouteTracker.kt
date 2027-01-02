package com.iamfaizankhalid.mithaq.core.net

/**
 * Decides whether a network callback describes a real route handover.
 *
 * Android emits bursts of callbacks for the same route and also reports losses
 * while another network stays usable. Rebuilding the iroh endpoint for those
 * events tears down working sessions and stalls pending streams. Only a
 * different online route signature needs a rebind; the same route merely wakes
 * pending work, and an offline event never rebinds by itself.
 */
class NetworkRouteTracker {
    enum class Decision { OFFLINE, UNCHANGED, HANDOVER }

    private var boundSignature: String? = null

    @Synchronized
    fun prime(signature: String?) {
        boundSignature = signature
    }

    @Synchronized
    fun decide(signature: String?): Decision = when {
        signature == null -> Decision.OFFLINE
        signature == boundSignature -> Decision.UNCHANGED
        else -> Decision.HANDOVER
    }

    @Synchronized
    fun commit(signature: String?) {
        boundSignature = signature
    }

    @Synchronized
    fun reset() {
        boundSignature = null
    }
}
