package com.iamfaizankhalid.mithaq.core.session

import com.iamfaizankhalid.mithaq.core.contacts.AddContactResult
import com.iamfaizankhalid.mithaq.core.contacts.ContactStore
import com.iamfaizankhalid.mithaq.core.identity.Identity
import com.iamfaizankhalid.mithaq.core.identity.IdentityHandshake
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

class InboundIdentityTest {
    private fun storeWith(identity: Identity): ContactStore {
        val dir = Files.createTempDirectory("mithaq-inbound-identity-test").toFile()
        val store = ContactStore(dir)
        val result = store.add(
            identity.contactId,
            "Peer",
            identity.publicKey,
            null,
            approved = true,
            signingKey = identity.signingPublicKey,
        )
        assertTrue(result is AddContactResult.Added)
        return store
    }

    private fun handshake(identity: Identity) =
        IdentityHandshake.decode(
            IdentityHandshake.encode(identity.publicKey, identity.signingPublicKey),
        )

    @Test
    fun restoredDeviceAnnouncingNewKeyOverKnownKeyIsAdopted() {
        val old = Identity.generate()
        val restored = Identity.successorOf(old)
        val fresh = storeWith(old)
        val contact = fresh.get(old.contactId)!!
        val decision = InboundIdentity.acceptKnownContact(
            contacts = fresh,
            contact = contact,
            initiatorId = old.contactId,
            remoteKey = old.publicKey,
            handshake = handshake(restored),
        )
        assertTrue(decision.accepted)
        assertFalse(decision.retiredKey)
        assertEquals(restored.contactId, decision.contactId)
        assertTrue(decision.signingKey!!.contentEquals(restored.signingPublicKey))
        assertEquals(restored.contactId, fresh.get(restored.contactId)?.contactId)
        assertNull(fresh.get(old.contactId))
        val stored = fresh.get(restored.contactId)!!
        assertTrue(stored.publicKey.contentEquals(restored.publicKey))
        assertTrue(stored.signingKey!!.contentEquals(restored.signingPublicKey))
        assertEquals(listOf(old.contactId), stored.previousKeys.map { it.contactId })
        assertNotNull(stored.rotationNotice)
    }

    @Test
    fun retiredOldKeyIsUnusableUntilNoticeDismissalDeletesIt() {
        val original = Identity.generate()
        val successor = Identity.successorOf(original)
        val store = storeWith(original)
        assertNotNull(
            store.applyKeyChange(
                original.contactId,
                successor.publicKey,
                successor.signingPublicKey,
            ),
        )
        val contact = store.get(successor.contactId)!!
        val logs = mutableListOf<String>()
        val decision = InboundIdentity.acceptKnownContact(
            contacts = store,
            contact = contact,
            initiatorId = original.contactId,
            remoteKey = original.publicKey,
            handshake = handshake(original),
            log = { logs += it },
        )
        assertFalse(decision.accepted)
        assertTrue(decision.retiredKey)
        assertEquals(successor.contactId, decision.contactId)
        assertTrue(decision.signingKey!!.contentEquals(successor.signingPublicKey))
        assertTrue(logs.any { "old key" in it })
        // The old key stays stored, but unusable, until the notice is dismissed.
        assertEquals(listOf(original.contactId), store.get(successor.contactId)!!.previousKeys.map { it.contactId })
        assertNull(store.get(original.contactId))
        assertTrue(store.get(successor.contactId)!!.publicKey.contentEquals(successor.publicKey))

        store.dismissRotationNotice(successor.contactId)
        assertTrue(store.get(successor.contactId)!!.previousKeys.isEmpty())
        assertNull(store.findRetiredKey(original.publicKey))
    }

    @Test
    fun conflictingSigningKeyWithoutNewIdentityIsRejected() {
        val peer = Identity.generate()
        val stranger = Identity.generate()
        val store = storeWith(peer)
        val contact = store.get(peer.contactId)!!
        val offered = IdentityHandshake.decode(
            IdentityHandshake.encode(peer.publicKey, stranger.signingPublicKey),
        )
        val decision = InboundIdentity.acceptKnownContact(
            contacts = store,
            contact = contact,
            initiatorId = peer.contactId,
            remoteKey = peer.publicKey,
            handshake = offered,
        )
        assertFalse(decision.accepted)
        assertTrue(store.get(peer.contactId)!!.signingKey!!.contentEquals(peer.signingPublicKey))
    }

    @Test
    fun responderPayloadCarriesCurrentNoiseAndSigningKeys() {
        val local = Identity.generate()
        val restoredLocal = Identity.successorOf(local)
        val decoded = IdentityHandshake.decode(InboundIdentity.responderPayload(restoredLocal))
        assertNotNull(decoded)
        assertArrayEquals(restoredLocal.publicKey, decoded!!.publicKey)
        assertArrayEquals(restoredLocal.signingPublicKey, decoded.signingKey)

        val plain = IdentityHandshake.decode(InboundIdentity.responderPayload(local))
        assertArrayEquals(local.publicKey, plain!!.publicKey)
        assertArrayEquals(local.signingPublicKey, plain.signingKey)
    }
}
