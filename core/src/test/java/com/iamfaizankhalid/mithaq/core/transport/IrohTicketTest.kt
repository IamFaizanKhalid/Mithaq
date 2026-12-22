package com.iamfaizankhalid.mithaq.core.transport

import com.iamfaizankhalid.mithaq.core.endpoint.EndpointRecord
import com.iamfaizankhalid.mithaq.core.endpoint.LocalEndpoint
import com.iamfaizankhalid.mithaq.core.identity.Identity
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class IrohTicketTest {
    @Test
    fun relayListIsUsedWhenSingularRelayIsMissing() {
        val ticket = JSONObject()
            .put("id", "endpoint")
            .put(
                "relays",
                JSONArray(listOf("https://aps1.relay.example/", "https://euc1.relay.example/")),
            )
            .toString()

        assertEquals("https://aps1.relay.example/", IrohTicket.primaryRelay(ticket))
        assertEquals(
            listOf("https://aps1.relay.example/", "https://euc1.relay.example/"),
            IrohTicket.relays(ticket),
        )
    }

    @Test
    fun singularRelayStaysFirstAndDuplicatesCollapse() {
        val ticket = JSONObject()
            .put("relay", "https://aps1.relay.example/")
            .put(
                "relays",
                JSONArray(
                    listOf(
                        "https://aps1.relay.example/",
                        "https://euc1.relay.example/",
                        "",
                        "https://euc1.relay.example/",
                    ),
                ),
            )
            .toString()

        assertEquals(
            listOf("https://aps1.relay.example/", "https://euc1.relay.example/"),
            IrohTicket.relays(ticket),
        )
    }

    @Test
    fun recordTicketWithoutHomeRelayStillExposesSelectedRelays() {
        val identity = Identity.generate()
        val record = EndpointRecord.create(
            identity = identity,
            local = LocalEndpoint(
                endpointId = "ef".repeat(32),
                relay = null,
                relays = listOf("https://aps1.relay.example/", "https://euc1.relay.example/"),
                directAddresses = listOf("203.0.113.10:47822"),
                tcpAddresses = emptyList(),
            ),
            issuedAt = 1_700_000_000_000L,
            ttlMs = 60_000L,
        )

        val ticket = record.toTicket()
        assertEquals("https://aps1.relay.example/", IrohTicket.primaryRelay(ticket))
        assertEquals(
            listOf("https://aps1.relay.example/", "https://euc1.relay.example/"),
            IrohTicket.relays(ticket),
        )
    }

    @Test
    fun preservingRelaysCarriesPreviousCandidatesOnlyWhenNewTicketHasNone() {
        val previous = JSONObject()
            .put("id", "endpoint")
            .put("relay", "https://aps1.relay.example/")
            .put("relays", JSONArray(listOf("https://euc1.relay.example/")))
            .put("addrs", JSONArray(listOf("203.0.113.5:47822")))
            .toString()
        val relayless = JSONObject()
            .put("id", "endpoint")
            .put("addrs", JSONArray(listOf("203.0.113.9:47822")))
            .toString()

        val merged = IrohTicket.preserveRelays(relayless, previous)
        assertEquals(
            listOf("https://aps1.relay.example/", "https://euc1.relay.example/"),
            IrohTicket.relays(merged),
        )
        assertEquals(
            listOf("203.0.113.9:47822"),
            JSONObject(merged).getJSONArray("addrs").let { array ->
                (0 until array.length()).map { array.getString(it) }
            },
        )

        val fresh = JSONObject()
            .put("id", "endpoint")
            .put("relay", "https://usw1.relay.example/")
            .toString()
        assertEquals(fresh, IrohTicket.preserveRelays(fresh, previous))
        assertEquals(relayless, IrohTicket.preserveRelays(relayless, null))
    }

    @Test
    fun retainRelaysDropsUnselectedRelaysAndKeepsAddresses() {
        val ticket = JSONObject()
            .put("id", "endpoint")
            .put("relay", "https://usw1.relay.example/")
            .put(
                "relays",
                JSONArray(
                    listOf(
                        "https://aps1.relay.example/",
                        "https://euc1.relay.example/",
                    ),
                ),
            )
            .put("addrs", JSONArray(listOf("203.0.113.5:47822")))
            .toString()

        val filtered = IrohTicket.retainRelays(
            ticket,
            listOf("https://aps1.relay.example", "https://use1.relay.example"),
        )
        assertEquals(listOf("https://aps1.relay.example/"), IrohTicket.relays(filtered))
        assertEquals(
            listOf("203.0.113.5:47822"),
            JSONObject(filtered).getJSONArray("addrs").let { array ->
                (0 until array.length()).map { array.getString(it) }
            },
        )

        val onlyUsw1 = IrohTicket.retainRelays(ticket, listOf("https://usw1.relay.example"))
        assertEquals(listOf("https://usw1.relay.example/"), IrohTicket.relays(onlyUsw1))

        val none = IrohTicket.retainRelays(ticket, emptyList())
        assertEquals(emptyList<String>(), IrohTicket.relays(none))
        assertEquals("endpoint", JSONObject(none).getString("id"))

        assertEquals(
            ticket,
            IrohTicket.retainRelays(
                ticket,
                listOf(
                    "https://usw1.relay.example",
                    "https://aps1.relay.example",
                    "https://euc1.relay.example",
                ),
            ),
        )
    }

    @Test
    fun missingOrMalformedTicketsHaveNoRelays() {
        assertNull(IrohTicket.primaryRelay(null))
        assertNull(IrohTicket.primaryRelay(""))
        assertEquals(emptyList<String>(), IrohTicket.relays("not json"))
        assertEquals(emptyList<String>(), IrohTicket.relays("{}"))
    }
}
