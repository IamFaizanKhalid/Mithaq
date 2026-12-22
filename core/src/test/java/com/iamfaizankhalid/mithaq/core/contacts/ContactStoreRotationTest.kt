package com.iamfaizankhalid.mithaq.core.contacts

import com.iamfaizankhalid.mithaq.core.identity.Identity
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class ContactStoreRotationTest {
    private fun store(): ContactStore {
        val dir = Files.createTempDirectory("mithaq-contacts-test").toFile()
        return ContactStore(dir)
    }

    private fun addPeer(
        store: ContactStore,
        identity: Identity,
        name: String = "Peer",
    ): Contact {
        val result = store.add(
            identity.contactId,
            name,
            identity.publicKey,
            null,
            approved = true,
            signingKey = identity.signingPublicKey,
        )
        assertTrue(result is AddContactResult.Added)
        return (result as AddContactResult.Added).contact
    }

    @Test
    fun validMoveRekeysContactKeepsTombstoneAndShowsNotice() {
        val store = store()
        val a0 = Identity.generate()
        val a1 = Identity.successorOf(a0)
        addPeer(store, a0)
        val updated = store.applyRotationChain(a0.contactId, a1.publicKey, a1.rotationChain)
        assertNotNull(updated)
        assertEquals(a1.contactId, updated!!.contactId)
        assertEquals(1L, updated.rotationSeq)
        assertTrue(updated.publicKey.contentEquals(a1.publicKey))
        assertTrue(updated.signingKey!!.contentEquals(a1.signingPublicKey))
        assertEquals(listOf(a0.contactId), updated.previousKeys.map { it.contactId })
        assertTrue(updated.previousKeys.single().publicKey.contentEquals(a0.publicKey))
        assertNotNull(updated.rotationNotice)
        assertEquals(a0.contactId, updated.rotationNotice!!.oldContactId)
        assertEquals(a1.contactId, updated.rotationNotice!!.newContactId)
        assertTrue(updated.rotationNotice!!.oldFingerprint.isNotBlank())
        assertTrue(updated.rotationNotice!!.newFingerprint.isNotBlank())
        assertNull(store.get(a0.contactId))
        assertEquals(a1.contactId, store.resolve(a0.contactId)?.contactId)
        assertTrue(store.resolvedRetiredKey(a0.contactId, a0.publicKey) != null)
    }

    @Test
    fun sameSuccessorAgainIsIdempotentAndCompetingOneFlagsConflict() {
        val store = store()
        val a0 = Identity.generate()
        val first = Identity.successorOf(a0)
        val second = Identity.successorOf(a0)
        addPeer(store, a0)
        assertNotNull(store.applyRotationChain(a0.contactId, first.publicKey, first.rotationChain))
        val again = store.applyRotationChain(a0.contactId, first.publicKey, first.rotationChain)
        assertEquals(first.contactId, again?.contactId)
        assertNull(store.applyRotationChain(a0.contactId, second.publicKey, second.rotationChain))
        val stored = store.get(first.contactId)
        assertNotNull(stored)
        assertEquals(first.contactId, stored!!.contactId)
        assertTrue(stored.rotationConflict)
        assertTrue(stored.publicKey.contentEquals(first.publicKey))
        assertEquals(1L, stored.rotationSeq)
    }

    @Test
    fun forgedOrMissingProofIsRejected() {
        val store = store()
        val a0 = Identity.generate()
        val a1 = Identity.successorOf(a0)
        val stranger = Identity.generate()
        addPeer(store, a0)
        assertNull(store.applyRotationChain(a0.contactId, a1.publicKey, emptyList()))
        val forged = a1.rotationChain.single().copy(issuedAt = 999L)
        assertNull(store.applyRotationChain(a0.contactId, a1.publicKey, listOf(forged)))
        assertNull(
            store.applyRotationChain(
                a0.contactId,
                a1.publicKey,
                listOf(
                    a1.rotationChain.single().copy(
                        signature = stranger.signingPrivateKey + ByteArray(32),
                    ),
                ),
            ),
        )
        assertEquals(a0.contactId, store.get(a0.contactId)?.contactId)
        assertFalse(store.get(a0.contactId)!!.rotationConflict)
    }

    @Test
    fun contactsWithoutIdentityRestoreUnpairedUntilPairedAgain() {
        val source = store()
        val peer = Identity.generate()
        val original = addPeer(source, peer)
        val backup = JSONArray().put(original.toBackupJson())

        val target = store()
        assertEquals(1, target.restoreFromBackup(backup, unpaired = true))
        val unpaired = target.get(peer.contactId)!!
        assertTrue(unpaired.unpaired)
        assertFalse(unpaired.approved)
        assertNull(unpaired.signingKey)
        assertTrue(unpaired.previousKeys.isEmpty())
        assertTrue(unpaired.rotationChain.isEmpty())

        val paired = store()
        assertEquals(
            1,
            paired.restoreFromBackup(backup, unpaired = false, awaitingMyRotation = true),
        )
        val active = paired.get(peer.contactId)!!
        assertFalse(active.unpaired)
        assertTrue(active.approved)
        assertTrue(active.awaitingMyRotation)
        assertTrue(active.signingKey!!.contentEquals(peer.signingPublicKey))
    }

    @Test
    fun awaitingMarkerClearsOnlyAfterPeerProvesItLearnedNewIdentity() {
        val store = store()
        val a0 = Identity.generate()
        val a1 = Identity.successorOf(a0)
        addPeer(store, a0)
        val backup = JSONArray().put(store.get(a0.contactId)!!.toBackupJson())
        val restored = store()
        restored.restoreFromBackup(backup, unpaired = false, awaitingMyRotation = true)
        restored.markAllAwaitingMyRotation()
        assertTrue(restored.get(a0.contactId)!!.awaitingMyRotation)
        restored.markMyRotationDelivered(a0.contactId)
        assertFalse(restored.get(a0.contactId)!!.awaitingMyRotation)
    }

    @Test
    fun signingKeyIsPinnedOnceLearned() {
        val store = store()
        val peer = Identity.generate()
        val contact = addPeer(store, peer)
        val replacement = Identity.generate()
        assertTrue(store.setSigningKey(contact.contactId, peer.signingPublicKey))
        assertFalse(store.setSigningKey(contact.contactId, replacement.signingPublicKey))
        assertTrue(store.get(contact.contactId)!!.signingKey!!.contentEquals(peer.signingPublicKey))
    }

    @Test
    fun multiStepChainAppliesFromAnAlreadyRotatedContact() {
        val store = store()
        val a0 = Identity.generate()
        val a1 = Identity.successorOf(a0)
        val a2 = Identity.successorOf(a1)
        addPeer(store, a0)
        val first = store.applyRotationChain(a0.contactId, a1.publicKey, a1.rotationChain)
        assertNotNull(first)
        assertEquals(a1.contactId, first!!.contactId)
        val second = store.applyRotationChain(a1.contactId, a2.publicKey, a2.rotationChain)
        assertNotNull(second)
        assertEquals(a2.contactId, second!!.contactId)
        assertEquals(2L, second.rotationSeq)
        assertEquals(listOf(a0.contactId, a1.contactId), second.previousKeys.map { it.contactId })
    }

    @Test
    fun fullChainWithKnownHistoryStillAppliesNextMove() {
        val store = store()
        val a0 = Identity.generate()
        val a1 = Identity.successorOf(a0)
        val a2 = Identity.successorOf(a1)
        val a3 = Identity.successorOf(a2)
        addPeer(store, a0)
        assertNotNull(
            store.applyRotationChain(a0.contactId, a1.publicKey, a1.rotationChain),
        )
        assertNotNull(
            store.applyRotationChain(a1.contactId, a2.publicKey, a2.rotationChain),
        )
        val third = store.applyRotationChain(a2.contactId, a3.publicKey, a3.rotationChain)
        assertNotNull(third)
        assertEquals(a3.contactId, third!!.contactId)
        assertEquals(3L, third.rotationSeq)
        assertEquals(
            listOf(a0.contactId, a1.contactId, a2.contactId),
            third.previousKeys.map { it.contactId },
        )
    }

    @Test
    fun chainIsFoundWhenPrefixIsNotYetInContactBook() {
        val store = store()
        val a0 = Identity.generate()
        val a1 = Identity.successorOf(a0)
        val a2 = Identity.successorOf(a1)
        addPeer(store, a0)
        // A restored device sends its immediate predecessor (a1) as the
        // routing prefix, but this contact still only knows a0.
        assertNull(store.resolve(a1.contactId))
        val updated = store.applyRotationChain(a2.publicKey, a2.rotationChain)
        assertNotNull(updated)
        assertEquals(a2.contactId, updated!!.contactId)
        assertEquals(2L, updated.rotationSeq)
        assertEquals(listOf(a0.contactId, a1.contactId), updated.previousKeys.map { it.contactId })
        assertNull(store.get(a0.contactId))
        assertEquals(a2.contactId, store.resolve(a0.contactId)?.contactId)
        assertEquals(a2.contactId, store.resolve(a1.contactId)?.contactId)
    }

    @Test
    fun rotationClearsStaleEndpointsAndAcceptsFreshOnes() {
        val store = store()
        val a0 = Identity.generate()
        val a1 = Identity.successorOf(a0)
        addPeer(store, a0)
        store.updateEndpoint(a0.contactId, Endpoint("192.168.1.5", 47821))
        store.setIroh(a0.contactId, "{\"id\":\"old\"}")
        val rotated = store.applyRotationChain(a0.contactId, a1.publicKey, a1.rotationChain)
        assertNotNull(rotated)
        assertNull(rotated!!.lastEndpoint)
        assertNull(rotated.irohTicket)
        store.updateEndpoint(a1.contactId, Endpoint("192.168.1.9", 47821))
        store.setIroh(a1.contactId, "{\"id\":\"new\"}")
        val refreshed = store.get(a1.contactId)!!
        assertEquals(Endpoint("192.168.1.9", 47821), refreshed.lastEndpoint)
        assertEquals("{\"id\":\"new\"}", refreshed.irohTicket)
    }

    @Test
    fun dismissesNotice() {
        val store = store()
        val a0 = Identity.generate()
        val a1 = Identity.successorOf(a0)
        addPeer(store, a0)
        store.applyRotationChain(a0.contactId, a1.publicKey, a1.rotationChain)
        assertNotNull(store.get(a1.contactId)!!.rotationNotice)
        store.dismissRotationNotice(a1.contactId)
        assertNull(store.get(a1.contactId)!!.rotationNotice)
        assertEquals(listOf(a0.contactId), store.get(a1.contactId)!!.previousKeys.map { it.contactId })
    }

    @Test
    fun alertAndPillLifecyclePersistsUntilAcknowledged() {
        val dir = Files.createTempDirectory("mithaq-contacts-test").toFile()
        val store = ContactStore(dir)
        val a0 = Identity.generate()
        val a1 = Identity.successorOf(a0)
        addPeer(store, a0)
        val rotated = store.applyRotationChain(a0.contactId, a1.publicKey, a1.rotationChain)!!
        assertFalse(rotated.rotationAlerted)
        assertFalse(rotated.rotationPill)

        store.markRotationAlerted(a1.contactId)
        assertTrue(ContactStore(dir).get(a1.contactId)!!.rotationAlerted)
        store.showRotationPill(a1.contactId)
        val reopened = ContactStore(dir).get(a1.contactId)!!
        assertTrue(reopened.rotationAlerted)
        assertTrue(reopened.rotationPill)
        assertNotNull(reopened.rotationNotice)

        store.dismissRotationNotice(a1.contactId)
        val acknowledged = ContactStore(dir).get(a1.contactId)!!
        assertNull(acknowledged.rotationNotice)
        assertFalse(acknowledged.rotationAlerted)
        assertFalse(acknowledged.rotationPill)
    }

    @Test
    fun portableBackupAndRestoreDropTransientAlertState() {
        val source = store()
        val a0 = Identity.generate()
        val a1 = Identity.successorOf(a0)
        addPeer(source, a0)
        source.applyRotationChain(a0.contactId, a1.publicKey, a1.rotationChain)
        source.markRotationAlerted(a1.contactId)
        source.showRotationPill(a1.contactId)
        val portable = source.get(a1.contactId)!!.toBackupJson()
        assertFalse(portable.optBoolean("rotationAlerted", false))
        assertFalse(portable.optBoolean("rotationPill", false))

        val stored = source.get(a1.contactId)!!.toJson()
        stored.put("rotationAlerted", true).put("rotationPill", true)
        val target = store()
        assertEquals(
            1,
            target.restoreFromBackup(JSONArray().put(stored), unpaired = false),
        )
        val restored = target.get(a1.contactId)!!
        assertFalse(restored.rotationAlerted)
        assertFalse(restored.rotationPill)
        assertNull(restored.rotationNotice)
    }

    @Test
    fun restoredDialWithPreviousKeyAdvancesKnownAncestorToCurrentKey() {
        val store = store()
        val original = Identity.generate()
        val firstRestore = Identity.successorOf(original)
        val secondRestore = Identity.successorOf(firstRestore)
        addPeer(store, original)
        // The restored phone dials with the key it had before the last
        // restore; this contact only knows the original ancestor.
        val previous = secondRestore.previousHandshakeIdentity()
        assertNotNull(previous)
        val updated = store.applyRotationChain(
            previous!!.publicKey,
            secondRestore.rotationChain,
        )
        assertNotNull(updated)
        assertEquals(secondRestore.contactId, updated!!.contactId)
        assertTrue(updated.signingKey!!.contentEquals(secondRestore.signingPublicKey))
        assertNull(store.get(original.contactId))
    }

    @Test
    fun competingMoveReAlertsAfterDismissal() {
        val store = store()
        val a0 = Identity.generate()
        val first = Identity.successorOf(a0)
        val second = Identity.successorOf(a0)
        addPeer(store, a0)
        store.applyRotationChain(a0.contactId, first.publicKey, first.rotationChain)
        store.markRotationAlerted(first.contactId)
        store.showRotationPill(first.contactId)
        assertNull(store.applyRotationChain(first.contactId, second.publicKey, second.rotationChain))
        val conflicted = store.get(first.contactId)!!
        assertTrue(conflicted.rotationConflict)
        assertFalse(conflicted.rotationAlerted)
        assertFalse(conflicted.rotationPill)
    }

    @Test
    fun competingChainIsFoundWhenPrefixIsNotYetInContactBook() {
        val store = store()
        val original = Identity.generate()
        val accepted = Identity.successorOf(original)
        val competing = Identity.successorOf(original)
        addPeer(store, original)
        assertNotNull(
            store.applyRotationChain(original.contactId, accepted.publicKey, accepted.rotationChain),
        )
        // The competing restore dials with its fresh key, which the contact
        // book has never seen. It must still be matched to the stored contact
        // and flagged instead of being treated as an unrelated peer.
        assertNull(store.resolve(competing.contactId))
        assertNull(store.applyRotationChain(competing.publicKey, competing.rotationChain))
        val stored = store.get(accepted.contactId)!!
        assertTrue(stored.rotationConflict)
        assertTrue(stored.publicKey.contentEquals(accepted.publicKey))
        assertFalse(store.get(competing.contactId) != null)
    }
}
