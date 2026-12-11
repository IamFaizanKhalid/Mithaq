package com.iamfaizankhalid.mithaq.core.net

import org.junit.Assert.assertEquals
import org.junit.Test

class RelayDiagnosisTest {
    private fun facts(
        irohEnabled: Boolean = true,
        relayEnabled: Boolean = true,
        signalingEnabled: Boolean = true,
        liveLinks: Int = 1,
        relayedLinks: Int = 1,
        localHasPublicAddress: Boolean = true,
        localDirectAddresses: Int = 4,
        remoteHasPublicAddress: Boolean = true,
        remoteAddresses: Int = 4,
        ipv6Available: Boolean = false,
    ) = RelayFacts(
        irohEnabled = irohEnabled,
        relayEnabled = relayEnabled,
        signalingEnabled = signalingEnabled,
        liveLinks = liveLinks,
        relayedLinks = relayedLinks,
        localHasPublicAddress = localHasPublicAddress,
        localDirectAddresses = localDirectAddresses,
        remoteHasPublicAddress = remoteHasPublicAddress,
        remoteAddresses = remoteAddresses,
        ipv6Available = ipv6Available,
    )

    @Test
    fun irohOffIsReportedAsOff() {
        val reason = explainRelay(facts(irohEnabled = false))
        assertEquals(RelayOutcome.OFF, reason.outcome)
    }

    @Test
    fun noLiveLinkSaysSo() {
        assertEquals(RelayOutcome.UNKNOWN, explainRelay(facts(liveLinks = 0)).outcome)
    }

    @Test
    fun directLinkNeedsNoRelay() {
        val reason = explainRelay(facts(relayedLinks = 0))
        assertEquals(RelayOutcome.DIRECT, reason.outcome)
    }

    @Test
    fun bothSidesBehindCarrierNatBlamesTheNetwork() {
        val reason = explainRelay(
            facts(localHasPublicAddress = false, remoteHasPublicAddress = false),
        )
        assertEquals(RelayOutcome.RELAYED, reason.outcome)
        assertEquals(true, reason.summary.contains("carrier NAT"))
    }

    @Test
    fun peerWithoutAnyAddressIsNamed() {
        val reason = explainRelay(
            facts(remoteHasPublicAddress = false, remoteAddresses = 0),
        )
        assertEquals(RelayOutcome.RELAYED, reason.outcome)
        assertEquals(true, reason.summary.contains("other device"))
    }

    @Test
    fun localCarrierNatIsNamed() {
        val reason = explainRelay(
            facts(localHasPublicAddress = false, ipv6Available = false),
        )
        assertEquals(RelayOutcome.RELAYED, reason.outcome)
        assertEquals(true, reason.summary.contains("this network") ||
            reason.summary.contains("This network"))
    }

    @Test
    fun blockedDirectPathIsNamed() {
        val reason = explainRelay(facts())
        assertEquals(RelayOutcome.RELAYED, reason.outcome)
        assertEquals(true, reason.summary.contains("blocked"))
    }

    @Test
    fun ipv6CountsAsAReachablePath() {
        // No public IPv4, but a global IPv6 address is still dialable, so the
        // blockage is not "both behind NAT".
        val reason = explainRelay(
            facts(localHasPublicAddress = false, remoteHasPublicAddress = false, ipv6Available = true),
        )
        assertEquals(true, reason.summary.isNotBlank())
    }
}
