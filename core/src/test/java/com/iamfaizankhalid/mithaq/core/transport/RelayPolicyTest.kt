package com.iamfaizankhalid.mithaq.core.transport

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RelayPolicyTest {
    private val aps1 = "https://aps1-1.relay.n0.iroh.link./"
    private val euc1 = "https://euc1-1.relay.n0.iroh.link./"
    private val use1 = "https://use1-1.relay.n0.iroh.link./"
    private val usw1 = "https://usw1-1.relay.n0.iroh.link./"
    private val custom = "https://relay.example.com/"

    @Test
    fun aps1IsPreferredWhenSelected() {
        val selected = listOf(euc1, use1, aps1)
        assertEquals(aps1, RelayPolicy.preferred(selected))
        assertTrue(RelayPolicy.isPreferred(aps1))
        assertFalse(RelayPolicy.isPreferred(euc1))
    }

    @Test
    fun bootstrapOffersOnlyAps1WhenSelected() {
        assertEquals(listOf(aps1), RelayPolicy.bootstrap(listOf(euc1, aps1, custom)))
        assertEquals(listOf(euc1, use1), RelayPolicy.bootstrap(listOf(euc1, use1)))
    }

    @Test
    fun fallbacksOnlyIncludeOtherSelectedRelays() {
        assertEquals(
            listOf(euc1, use1, custom),
            RelayPolicy.fallbacks(listOf(euc1, aps1, use1, custom)),
        )
        assertEquals(emptyList<String>(), RelayPolicy.fallbacks(listOf(euc1, use1)))
        assertEquals(emptyList<String>(), RelayPolicy.fallbacks(listOf(aps1)))
    }

    @Test
    fun ticketRelaysPreferConnectedFallbackOverUnreachableConfiguredRelay() {
        val selected = listOf(aps1, euc1)
        assertEquals(
            listOf(euc1, aps1),
            RelayPolicy.ticketRelays(
                configured = aps1,
                selected = selected,
                connected = listOf(euc1),
            ),
        )
        assertEquals(
            listOf(aps1, euc1),
            RelayPolicy.ticketRelays(
                configured = aps1,
                selected = selected,
                connected = emptyList(),
            ),
        )
        assertEquals(
            listOf(aps1, euc1),
            RelayPolicy.ticketRelays(
                configured = aps1,
                selected = selected,
                connected = listOf(usw1),
            ),
        )
    }

    @Test
    fun aps1AbsentMeansNoPreferredRelay() {
        assertNull(RelayPolicy.preferred(listOf(euc1, use1, custom)))
        assertNull(RelayPolicy.preferred(emptyList()))
    }

    @Test
    fun fallbacksAreOnlyAddedWhenTheEndpointIsNotOnline() {
        val selected = listOf(euc1, aps1, use1)
        assertEquals(emptyList<String>(), RelayPolicy.fallbacksWhenOffline(selected, online = true))
        assertEquals(
            listOf(euc1, use1),
            RelayPolicy.fallbacksWhenOffline(selected, online = false),
        )
        assertEquals(
            emptyList<String>(),
            RelayPolicy.fallbacksWhenOffline(listOf(euc1, use1), online = false),
        )
    }

    @Test
    fun relayKeysIgnoreTrailingSlashDotAndCase() {
        assertEquals(
            RelayPolicy.key("https://aps1-1.relay.n0.iroh.link"),
            RelayPolicy.key("  https://APS1-1.RELAY.N0.IROH.LINK./ "),
        )
        assertEquals("", RelayPolicy.key(" / "))
    }

    @Test
    fun onlyLocalSelectedRelaysSurviveTicketFiltering() {
        val selected = listOf(
            "https://aps1-1.relay.n0.iroh.link",
            "https://euc1-1.relay.n0.iroh.link",
        )
        val peerTicketRelays = listOf(
            "https://usw1-1.relay.n0.iroh.link./",
            "https://aps1-1.relay.n0.iroh.link./",
            "https://aps1-1.relay.n0.iroh.link",
            "https://euc1-1.relay.n0.iroh.link.",
        )
        assertEquals(
            listOf(
                "https://aps1-1.relay.n0.iroh.link./",
                "https://euc1-1.relay.n0.iroh.link.",
            ),
            RelayPolicy.filterSelected(peerTicketRelays, selected),
        )
        assertFalse(
            RelayPolicy.isSelected("https://usw1-1.relay.n0.iroh.link./", selected),
        )
        assertTrue(
            RelayPolicy.isSelected("https://aps1-1.relay.n0.iroh.link./", selected),
        )
    }

    @Test
    fun noSelectedRelaysMeansNoRelayIsEverUsed() {
        val peerTicketRelays = listOf(
            "https://aps1-1.relay.n0.iroh.link./",
            "https://usw1-1.relay.n0.iroh.link./",
        )
        assertEquals(emptyList<String>(), RelayPolicy.filterSelected(peerTicketRelays, emptyList()))
        assertFalse(
            RelayPolicy.isSelected("https://usw1-1.relay.n0.iroh.link./", emptyList()),
        )
    }

    @Test
    fun customRelayDisabledBySelectionIsFilteredOut() {
        val selected = listOf("https://relay.example.com")
        assertEquals(
            listOf("https://relay.example.com/"),
            RelayPolicy.filterSelected(listOf(custom), selected),
        )
        assertEquals(
            emptyList<String>(),
            RelayPolicy.filterSelected(listOf("https://other.example.com/"), selected),
        )
    }

    @Test
    fun pathsOverUnselectedRelaysAreRejected() {
        val selected = listOf(aps1, euc1)
        assertTrue(RelayPolicy.pathAllowed(aps1, isRelay = true, selected))
        assertTrue(RelayPolicy.pathAllowed(euc1, isRelay = true, selected))
        assertFalse(RelayPolicy.pathAllowed(usw1, isRelay = true, selected))
        assertFalse(RelayPolicy.pathAllowed(usw1, isRelay = true, emptyList()))
        assertTrue(RelayPolicy.pathAllowed("203.0.113.5:47822", isRelay = false, emptyList()))
    }

    @Test
    fun bootstrapAndFallbacksCollapseNormalizedDuplicates() {
        val duplicates = listOf(
            "https://euc1-1.relay.n0.iroh.link./",
            "https://euc1-1.relay.n0.iroh.link",
            aps1,
            "https://APS1-1.relay.n0.iroh.link",
        )
        assertEquals(listOf(aps1), RelayPolicy.bootstrap(duplicates))
        assertEquals(
            listOf("https://euc1-1.relay.n0.iroh.link./"),
            RelayPolicy.fallbacks(duplicates),
        )
    }

    @Test
    fun fallbackRelaysAreRemovableOncePreferredIsAttachedAndUnused() {
        val selected = listOf(aps1, euc1, use1)
        assertEquals(
            listOf(euc1, use1),
            RelayPolicy.removableFallbacks(
                selected = selected,
                fallbackUrls = listOf(euc1, use1),
                attached = listOf(aps1),
                inUseKeys = emptySet(),
            ),
        )
        // An active stream still using a fallback keeps it alive.
        assertEquals(
            listOf(use1),
            RelayPolicy.removableFallbacks(
                selected = selected,
                fallbackUrls = listOf(euc1, use1),
                attached = listOf(aps1, euc1),
                inUseKeys = setOf(RelayPolicy.key(euc1)),
            ),
        )
        // Nothing is removed while the preferred relay is not attached.
        assertEquals(
            emptyList<String>(),
            RelayPolicy.removableFallbacks(
                selected = selected,
                fallbackUrls = listOf(euc1, use1),
                attached = listOf(euc1),
                inUseKeys = emptySet(),
            ),
        )
        assertEquals(
            emptyList<String>(),
            RelayPolicy.removableFallbacks(
                selected = listOf(euc1, use1),
                fallbackUrls = listOf(euc1, use1),
                attached = listOf(euc1, use1),
                inUseKeys = emptySet(),
            ),
        )
    }

    @Test
    fun distinctByKeyCollapsesNormalizedDuplicates() {
        assertEquals(
            listOf(aps1, euc1),
            RelayPolicy.distinctByKey(
                listOf(aps1, "https://APS1-1.relay.n0.iroh.link", euc1, euc1, "  "),
            ),
        )
    }
}
