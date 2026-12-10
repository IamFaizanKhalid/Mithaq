package com.iamfaizankhalid.mithaq.core.discovery

import com.iamfaizankhalid.mithaq.core.identity.ContactId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MdnsTest {
    private val contactId = ContactId.fromPublicKey(ByteArray(32) { 7 })

    @Test
    fun answerCarriesIdentityFields() {
        val payload = Mdns.answer(
            "Mithaq-TEST._mithaq._tcp.local",
            mapOf(
                "id" to contactId,
                "name" to "Faizan's A35",
                "port" to "47821",
                "kind" to "phone",
                "pk" to "AAAA",
            ),
        )

        val peer = Mdns.parse(payload, payload.size)

        assertEquals(contactId, peer?.contactId)
        assertEquals("Faizan's A35", peer?.displayName)
        assertEquals(47821, peer?.port)
        assertEquals("phone", peer?.deviceKind)
        assertEquals("AAAA", peer?.publicKeyBase64)
    }

    @Test
    fun queryHasNoTxtRecord() {
        val query = Mdns.query()
        assertNull(Mdns.parse(query, query.size))
    }

    @Test
    fun missingPortIsRejected() {
        val payload = Mdns.answer(
            "Mithaq-TEST._mithaq._tcp.local",
            mapOf("id" to contactId, "pk" to "AAAA"),
        )
        assertNull(Mdns.parse(payload, payload.size))
    }
}
