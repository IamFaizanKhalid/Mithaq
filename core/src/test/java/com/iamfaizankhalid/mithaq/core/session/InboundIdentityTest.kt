package com.iamfaizankhalid.mithaq.core.session

import com.iamfaizankhalid.mithaq.core.contacts.AddContactResult
import com.iamfaizankhalid.mithaq.core.contacts.ContactStore
import com.iamfaizankhalid.mithaq.core.identity.Identity
import com.iamfaizankhalid.mithaq.core.identity.IdentityHandshake
import com.iamfaizankhalid.mithaq.core.identity.KeyRotation
import com.iamfaizankhalid.mithaq.core.identity.verifyRotationChain
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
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

    private fun handshake(identity: Identity, chain: List<com.iamfaizankhalid.mithaq.core.identity.KeyRotation>) =
        IdentityHandshake.decode(
            IdentityHandshake.encode(identity.signingPublicKey, chain),
        )

    @Test
    fun currentKeyRestoreWithValidChainIsAccepted() {
        val old = Identity.generate()
        val restored = Identity.successorOf(old)
        val fresh = ContactStore(Files.createTempDirectory("mithaq-inbound-current").toFile())
        fresh.add(
            old.contactId,
            "Restored",
            old.publicKey,
            null,
            approved = true,
            signingKey = old.signingPublicKey,
        )
        val contact = fresh.get(old.contactId)!!
        val decision = InboundIdentity.acceptKnownContact(
            contacts = fresh,
            contact = contact,
            initiatorId = old.contactId,
            remoteKey = old.publicKey,
            handshake = handshake(restored, restored.rotationChain),
        )
        assertTrue(decision.accepted)
        assertFalse(decision.retiredKey)
        assertFalse(decision.conflict)
        assertEquals(restored.contactId, decision.contactId)
        assertEquals(restored.contactId, fresh.get(restored.contactId)?.contactId)
    }

    @Test
    fun retiredKeyWithoutChainGetsProofOnlyAndNoSession() {
        val store = storeWith(Identity.generate())
        val original = Identity.generate()
        val successor = Identity.successorOf(original)
        val fresh = ContactStore(Files.createTempDirectory("mithaq-inbound-retired").toFile())
        fresh.add(
            original.contactId,
            "Peer",
            original.publicKey,
            null,
            approved = true,
            signingKey = original.signingPublicKey,
        )
        assertNotNull(
            fresh.applyRotationChain(
                original.contactId,
                successor.publicKey,
                successor.rotationChain,
            ),
        )
        val contact = fresh.get(successor.contactId)
        assertNotNull(contact)
        val logs = mutableListOf<String>()
        val decision = InboundIdentity.acceptKnownContact(
            contacts = fresh,
            contact = contact!!,
            initiatorId = original.contactId,
            remoteKey = original.publicKey,
            handshake = handshake(original, emptyList()),
            log = { logs += it },
        )
        assertTrue("old device must still receive msg2 proof", decision.accepted)
        assertTrue(decision.retiredKey)
        assertFalse(decision.conflict)
        assertEquals(successor.contactId, decision.contactId)
        assertTrue(decision.signingKey!!.contentEquals(successor.signingPublicKey))
        assertTrue(logs.any { "move proof only" in it })
        // The retired key was not rolled back or adopted as the current one.
        assertEquals(successor.contactId, fresh.resolve(original.contactId)?.contactId)
        assertTrue(fresh.get(successor.contactId)!!.publicKey.contentEquals(successor.publicKey))
    }

    @Test
    fun competingRestoreFromRetiredKeyIsRejectedAndFlagsConflict() {
        val original = Identity.generate()
        val accepted = Identity.successorOf(original)
        val competing = Identity.successorOf(original)
        val store = ContactStore(Files.createTempDirectory("mithaq-inbound-competing").toFile())
        store.add(
            original.contactId,
            "Peer",
            original.publicKey,
            null,
            approved = true,
            signingKey = original.signingPublicKey,
        )
        assertNotNull(
            store.applyRotationChain(original.contactId, accepted.publicKey, accepted.rotationChain),
        )
        val contact = store.resolve(original.contactId)
        assertNotNull(contact)
        assertEquals(accepted.contactId, contact!!.contactId)
        val logs = mutableListOf<String>()
        val decision = InboundIdentity.acceptKnownContact(
            contacts = store,
            contact = contact,
            initiatorId = original.contactId,
            remoteKey = original.publicKey,
            handshake = handshake(competing, competing.rotationChain),
            log = { logs += it },
        )
        assertFalse(decision.accepted)
        assertFalse(decision.retiredKey)
        assertTrue(decision.conflict)
        assertTrue(logs.any { "competing" in it })
        val stored = store.get(accepted.contactId)!!
        assertTrue(stored.rotationConflict)
        assertTrue(stored.publicKey.contentEquals(accepted.publicKey))
        assertTrue(stored.signingKey!!.contentEquals(accepted.signingPublicKey))
    }

    @Test
    fun responderPayloadCarriesRetiredProofAndOwnMoveChain() {
        val oldPeer = Identity.generate()
        val acceptedPeer = Identity.successorOf(oldPeer)
        val store = storeWith(oldPeer)
        assertNotNull(
            store.applyRotationChain(
                oldPeer.contactId,
                acceptedPeer.publicKey,
                acceptedPeer.rotationChain,
            ),
        )
        val contact = store.get(acceptedPeer.contactId)!!
        val oldLocal = Identity.generate()
        val restoredLocal = Identity.successorOf(oldLocal)

        val payload = InboundIdentity.responderPayload(restoredLocal, contact)
        val decoded = IdentityHandshake.decode(payload)
        assertNotNull(decoded)
        assertTrue(decoded!!.signingKey!!.contentEquals(restoredLocal.signingPublicKey))
        assertEquals(
            contact.rotationChain + restoredLocal.rotationChain,
            decoded.chain,
        )
        assertTrue(
            KeyRotation.provesSuperseded(
                decoded.chain,
                oldPeer.contactId,
                oldPeer.signingPublicKey,
            ),
        )
        val own = verifyRotationChain(
            chain = decoded.chain,
            knownContactId = oldLocal.contactId,
            knownSigningKey = oldLocal.signingPublicKey,
            knownSeq = 0L,
        )
        assertNotNull(own)
        assertEquals(restoredLocal.contactId, own!!.last().to)
    }

    @Test
    fun responderPayloadWithoutRetiredContactCarriesOnlyOwnChain() {
        val local = Identity.generate()
        val restoredLocal = Identity.successorOf(local)
        val payload = InboundIdentity.responderPayload(restoredLocal, null)
        val decoded = IdentityHandshake.decode(payload)
        assertEquals(restoredLocal.rotationChain, decoded?.chain)
    }

    @Test
    fun replayingAcceptedMoveFromRetiredKeyIsProofOnlyNotASession() {
        val original = Identity.generate()
        val accepted = Identity.successorOf(original)
        val store = ContactStore(Files.createTempDirectory("mithaq-inbound-replay").toFile())
        store.add(
            original.contactId,
            "Peer",
            original.publicKey,
            null,
            approved = true,
            signingKey = original.signingPublicKey,
        )
        assertNotNull(
            store.applyRotationChain(original.contactId, accepted.publicKey, accepted.rotationChain),
        )
        val decision = InboundIdentity.acceptKnownContact(
            contacts = store,
            contact = store.get(accepted.contactId)!!,
            initiatorId = original.contactId,
            remoteKey = original.publicKey,
            handshake = handshake(accepted, accepted.rotationChain),
        )
        assertTrue(decision.accepted)
        assertTrue(decision.retiredKey)
        assertFalse(decision.conflict)
        assertFalse(store.get(accepted.contactId)!!.rotationConflict)
    }
}
