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
}
