package com.iamfaizankhalid.mithaq.core.net

/** What the current link is doing, in the terms the connection test shows. */
enum class RelayOutcome { OFF, UNKNOWN, DIRECT, RELAYED }

/**
 * Facts the relay explanation is built from. Keeping them explicit makes the
 * wording testable and stops the diagnostic from guessing at internals.
 */
data class RelayFacts(
    val irohEnabled: Boolean,
    val relayEnabled: Boolean,
    val signalingEnabled: Boolean,
    val liveLinks: Int,
    val relayedLinks: Int,
    val localHasPublicAddress: Boolean,
    val localDirectAddresses: Int,
    val remoteHasPublicAddress: Boolean,
    val remoteAddresses: Int,
    val ipv6Available: Boolean,
)

/** One plain-language sentence about why a link is direct or relayed. */
data class RelayReason(val outcome: RelayOutcome, val summary: String)

/**
 * Explains a relayed link honestly. Mithaq cannot open a direct path through
 * symmetric carrier NAT without a mapping or IPv6, so the wording says that
 * instead of blaming a transport.
 */
fun explainRelay(facts: RelayFacts): RelayReason {
    if (!facts.irohEnabled) {
        return RelayReason(RelayOutcome.OFF, "Iroh is off")
    }
    if (facts.liveLinks <= 0) {
        return RelayReason(RelayOutcome.UNKNOWN, "No live link yet")
    }
    if (facts.relayedLinks <= 0) {
        return RelayReason(RelayOutcome.DIRECT, "Direct — no relay in use")
    }
    if (!facts.relayEnabled) {
        return RelayReason(RelayOutcome.OFF, "Relay traffic is off")
    }
    val noLocalPath = !facts.localHasPublicAddress && !facts.ipv6Available
    val noRemotePath = !facts.remoteHasPublicAddress
    return when {
        noLocalPath && noRemotePath ->
            RelayReason(
                RelayOutcome.RELAYED,
                "Both devices are behind carrier NAT; only a relay can reach across",
            )
        noRemotePath && facts.remoteAddresses == 0 ->
            RelayReason(
                RelayOutcome.RELAYED,
                "The other device has no public address, so a relay is the only way in",
            )
        noLocalPath ->
            RelayReason(
                RelayOutcome.RELAYED,
                "This network gives no public address (carrier NAT), so the relay carries the link",
            )
        else ->
            RelayReason(
                RelayOutcome.RELAYED,
                "Both devices offered addresses, but the network blocked a direct path " +
                    "(router or firewall)",
            )
    }
}
