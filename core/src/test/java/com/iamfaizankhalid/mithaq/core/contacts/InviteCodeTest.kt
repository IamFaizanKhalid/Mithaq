package com.iamfaizankhalid.mithaq.core.contacts

import com.iamfaizankhalid.mithaq.core.identity.ContactId
import com.iamfaizankhalid.mithaq.core.identity.Identity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class InviteCodeTest {
    @Test
    fun compactCodeStaysSmallAndRoundTripsWithoutPairing() {
        val identity = Identity.generate()
        val code = InviteCode.createCompact(
            contactId = identity.contactId,
            displayName = "Faizan's phone",
            publicKey = identity.publicKey,
            signingKey = identity.signingPublicKey,
            deviceKind = "phone",
        )
        assertTrue(InviteCode.isCompact(code))
        assertTrue("compact code should fit a readable QR", code.length < 160)
        val parsed = InviteCode.parse(code)
        assertEquals(identity.contactId, parsed.contactId)
        assertEquals("Faizan's phone", parsed.displayName)
        assertEquals("phone", parsed.deviceKind)
        assertTrue(parsed.publicKey.contentEquals(identity.publicKey))
        assertNotNull(parsed.signingKey)
        assertTrue(parsed.signingKey!!.contentEquals(identity.signingPublicKey))
        assertNull(parsed.pairingCode)
        assertTrue(parsed.endpoints.isEmpty())
        assertNull(parsed.irohTicket)
    }

    @Test
    fun compactCodeCarriesPairingCodeWhenAvailable() {
        val identity = Identity.generate()
        val code = InviteCode.createCompact(
            contactId = identity.contactId,
            displayName = "A07",
            publicKey = identity.publicKey,
            signingKey = identity.signingPublicKey,
            pairingCode = "ab23cd",
            deviceKind = "phone",
        )
        val parsed = InviteCode.parse(code)
        assertEquals("AB23CD", parsed.pairingCode)
        assertEquals(identity.contactId, parsed.contactId)
        assertTrue(code.length < 160)
    }

    @Test
    fun compactParserRejectsTamperedOrMalformedCodes() {
        val identity = Identity.generate()
        val code = InviteCode.createCompact(
            contactId = identity.contactId,
            displayName = "A07",
            publicKey = identity.publicKey,
            signingKey = identity.signingPublicKey,
            pairingCode = "AB23CD",
        )
        assertFalse(InviteCode.isCompact("MTHQ1.legacy"))
        assertTrue(runCatching { InviteCode.parse(code.replace("MTHQ2.", "MTHQ2.x")) }.isFailure)
        assertTrue(runCatching { InviteCode.parse("MTHQ2.not.a.code") }.isFailure)
        assertTrue(
            runCatching {
                InviteCode.createCompact(
                    contactId = identity.contactId,
                    displayName = "A07",
                    publicKey = identity.publicKey,
                    pairingCode = "0O1I",
                )
            }.isFailure,
        )
    }

    @Test
    fun compactCodeDerivesContactIdFromPublicKey() {
        val identity = Identity.generate()
        val code = InviteCode.createCompact(
            contactId = identity.contactId,
            displayName = "A07",
            publicKey = identity.publicKey,
        )
        val parsed = InviteCode.parse(code)
        assertEquals(ContactId.fromPublicKey(parsed.publicKey), parsed.contactId)
        assertTrue(runCatching {
            InviteCode.createCompact(
                contactId = "AAAAAAAAAAAAAAAAAAAAAAAAAA",
                displayName = "A07",
                publicKey = identity.publicKey,
            )
        }.isFailure)
    }
}
