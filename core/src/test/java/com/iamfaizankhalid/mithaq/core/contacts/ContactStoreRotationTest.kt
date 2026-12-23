package com.iamfaizankhalid.mithaq.core.contacts

import com.iamfaizankhalid.mithaq.core.identity.Identity
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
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
    fun keyChangeRekeysContactKeepsOldKeyUntilDismissedThenDeletesIt() {
        val store = store()
        val a0 = Identity.generate()
        val a1 = Identity.successorOf(a0)
        addPeer(store, a0)
        val updated = store.applyKeyChange(a0.contactId, a1.publicKey, a1.signingPublicKey)
        assertNotNull(updated)
        assertEquals(a1.contactId, updated!!.contactId)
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
        assertNull(store.resolve(a0.contactId))
        assertEquals(a1.contactId, store.findRetiredContactId(a0.contactId)?.contactId)
        assertEquals(a1.contactId, store.findRetiredKey(a0.publicKey)?.contactId)

        // Dismissing the key-change notice deletes the old key.
        store.dismissRotationNotice(a1.contactId)
        val acknowledged = store.get(a1.contactId)!!
        assertNull(acknowledged.rotationNotice)
        assertTrue(acknowledged.previousKeys.isEmpty())
        assertNull(store.findRetiredKey(a0.publicKey))
    }

    @Test
    fun keyChangeRejectsMissingSigningKeyRollbackAndCollisions() {
        val store = store()
        val a0 = Identity.generate()
        val a1 = Identity.successorOf(a0)
        val stranger = Identity.generate()
        addPeer(store, a0)

        assertNull(store.applyKeyChange(a0.contactId, a1.publicKey, null))
        assertNull(store.applyKeyChange(a0.contactId, a1.publicKey, ByteArray(31)))
        assertNotNull(store.applyKeyChange(a0.contactId, a1.publicKey, a1.signingPublicKey))
        // A retired key can never be adopted again.
        assertNull(store.applyKeyChange(a1.contactId, a0.publicKey, a0.signingPublicKey))
        // A key that belongs to another contact cannot be adopted.
        addPeer(store, stranger, "Stranger")
        val another = Identity.generate()
        assertNull(store.applyKeyChange(a1.contactId, stranger.publicKey, stranger.signingPublicKey))
        assertTrue(store.get(a1.contactId)!!.publicKey.contentEquals(a1.publicKey))
        assertTrue(store.get(stranger.contactId)!!.publicKey.contentEquals(stranger.publicKey))
        assertNotNull(store.applyKeyChange(a1.contactId, another.publicKey, another.signingPublicKey))
        assertEquals(another.contactId, store.get(another.contactId)?.contactId)
        assertNotNull(store.get(another.contactId)!!.rotationNotice)
        assertTrue(
            store.get(another.contactId)!!.previousKeys.any {
                it.contactId == a1.contactId
            },
        )
        // A key retired by any contact can never be adopted again.
        assertNull(store.applyKeyChange(another.contactId, a1.publicKey, a1.signingPublicKey))
        assertEquals(another.contactId, store.get(another.contactId)?.contactId)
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
        assertNull(unpaired.knownLocalKeyId)

        val paired = store()
        assertEquals(
            1,
            paired.restoreFromBackup(
                backup,
                unpaired = false,
                awaitingMyRotation = true,
                defaultKnownLocalKeyId = "OLDLOCALKEY",
            ),
        )
        val active = paired.get(peer.contactId)!!
        assertFalse(active.unpaired)
        assertTrue(active.approved)
        assertTrue(active.awaitingMyRotation)
        assertEquals("OLDLOCALKEY", active.knownLocalKeyId)
        assertTrue(active.signingKey!!.contentEquals(peer.signingPublicKey))
    }

    @Test
    fun awaitingMarkerAndKnownLocalKeyClearOnlyAfterDelivery() {
        val store = store()
        val oldLocal = Identity.generate()
        val newLocal = Identity.successorOf(oldLocal)
        val a0 = Identity.generate()
        addPeer(store, a0)
        val backup = JSONArray().put(store.get(a0.contactId)!!.toBackupJson())
        val restored = store()
        restored.restoreFromBackup(
            backup,
            unpaired = false,
            awaitingMyRotation = true,
            defaultKnownLocalKeyId = oldLocal.contactId,
        )
        restored.markAllAwaitingMyRotation(defaultKnownLocalKeyId = newLocal.contactId)
        assertEquals(oldLocal.contactId, restored.get(a0.contactId)!!.knownLocalKeyId)
        assertTrue(restored.get(a0.contactId)!!.awaitingMyRotation)
        restored.markMyRotationDelivered(a0.contactId, newLocal.contactId)
        assertFalse(restored.get(a0.contactId)!!.awaitingMyRotation)
        assertEquals(newLocal.contactId, restored.get(a0.contactId)!!.knownLocalKeyId)
    }

    @Test
    fun backupStoresKnownLocalKeyForUnsyncedContactAndRestorePreservesIt() {
        val source = store()
        val peer = Identity.generate()
        val oldLocal = Identity.generate()
        addPeer(source, peer)
        source.markAllAwaitingMyRotation(defaultKnownLocalKeyId = oldLocal.contactId)
        assertTrue(source.get(peer.contactId)!!.awaitingMyRotation)
        assertEquals(oldLocal.contactId, source.get(peer.contactId)!!.knownLocalKeyId)

        val portable = source.get(peer.contactId)!!.toBackupJson()
        assertEquals(oldLocal.contactId, portable.getString("knownLocalKeyId"))
        assertTrue(portable.optBoolean("awaitingMyRotation"))

        val target = store()
        val newLocal = Identity.successorOf(oldLocal)
        target.restoreFromBackup(
            JSONArray().put(portable),
            unpaired = false,
            awaitingMyRotation = true,
            defaultKnownLocalKeyId = newLocal.contactId,
        )
        val restored = target.get(peer.contactId)!!
        assertEquals(oldLocal.contactId, restored.knownLocalKeyId)
        assertTrue(restored.awaitingMyRotation)
    }

    @Test
    fun legacyAwaitingContactWithoutKnownKeyUsesAwaitingFallback() {
        val source = store()
        val peer = Identity.generate()
        val oldLocal = Identity.generate()
        val currentLocal = Identity.successorOf(oldLocal)
        addPeer(source, peer)
        val portable = source.get(peer.contactId)!!.toBackupJson()
        portable.put("awaitingMyRotation", true).remove("knownLocalKeyId")

        val target = store()
        target.restoreFromBackup(
            JSONArray().put(portable),
            unpaired = false,
            awaitingMyRotation = true,
            defaultKnownLocalKeyId = currentLocal.contactId,
            legacyAwaitingKnownLocalKeyId = oldLocal.contactId,
        )
        assertEquals(oldLocal.contactId, target.get(peer.contactId)!!.knownLocalKeyId)
    }


    @Test
    fun oldLocalKeyIsNeededOnlyUntilItsLastUnsyncedContactSyncs() {
        val local0 = Identity.generate()
        val local1 = Identity.successorOf(local0)
        val local2 = Identity.successorOf(local1)
        assertEquals(
            listOf(local0.contactId, local1.contactId),
            local2.previousKeys.map { it.contactId },
        )

        val source = store()
        val a = Identity.generate()
        val b = Identity.generate()
        val contactA = addPeer(source, a, "A")
        val contactB = addPeer(source, b, "B")

        val restored = store()
        restored.restoreFromBackup(
            JSONArray().put(contactA.toBackupJson()),
            unpaired = false,
            awaitingMyRotation = true,
            defaultKnownLocalKeyId = local0.contactId,
        )
        restored.restoreFromBackup(
            JSONArray().put(contactB.toBackupJson()),
            unpaired = false,
            awaitingMyRotation = true,
            defaultKnownLocalKeyId = local1.contactId,
        )
        assertEquals(
            setOf(local0.contactId, local1.contactId),
            restored.neededLocalKeyIds(local2.previousKeys.lastOrNull()?.contactId),
        )
        assertEquals(
            0,
            local2.retainPreviousKeys(
                restored.neededLocalKeyIds(local2.previousKeys.lastOrNull()?.contactId),
            ),
        )
        assertEquals(2, local2.previousKeys.size)

        restored.markMyRotationDelivered(a.contactId, local2.contactId)
        assertEquals(
            setOf(local1.contactId, local2.contactId),
            restored.neededLocalKeyIds(local2.previousKeys.lastOrNull()?.contactId),
        )
        assertEquals(
            1,
            local2.retainPreviousKeys(
                restored.neededLocalKeyIds(local2.previousKeys.lastOrNull()?.contactId),
            ),
        )
        assertEquals(listOf(local1.contactId), local2.previousKeys.map { it.contactId })
        assertNull(local2.identityForKey(local0.contactId))
        assertNotNull(local2.identityForKey(local1.contactId))

        restored.markMyRotationDelivered(b.contactId, local2.contactId)
        assertEquals(
            setOf(local2.contactId),
            restored.neededLocalKeyIds(local2.previousKeys.lastOrNull()?.contactId),
        )
        assertEquals(
            1,
            local2.retainPreviousKeys(
                restored.neededLocalKeyIds(local2.previousKeys.lastOrNull()?.contactId),
            ),
        )
        assertTrue(local2.previousKeys.isEmpty())
        assertNull(local2.identityForKey(local1.contactId))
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
    fun keyChangeClearsStaleEndpointsAndAcceptsFreshOnes() {
        val store = store()
        val a0 = Identity.generate()
        val a1 = Identity.successorOf(a0)
        addPeer(store, a0)
        store.updateEndpoint(a0.contactId, Endpoint("192.168.1.5", 47821))
        store.setIroh(a0.contactId, "{\"id\":\"old\"}")
        val changed = store.applyKeyChange(a0.contactId, a1.publicKey, a1.signingPublicKey)
        assertNotNull(changed)
        assertNull(changed!!.lastEndpoint)
        assertNull(changed.irohTicket)
        store.updateEndpoint(a1.contactId, Endpoint("192.168.1.9", 47821))
        store.setIroh(a1.contactId, "{\"id\":\"new\"}")
        val refreshed = store.get(a1.contactId)!!
        assertEquals(Endpoint("192.168.1.9", 47821), refreshed.lastEndpoint)
        assertEquals("{\"id\":\"new\"}", refreshed.irohTicket)
    }

    @Test
    fun alertAndPillLifecyclePersistsUntilAcknowledged() {
        val dir = Files.createTempDirectory("mithaq-contacts-test").toFile()
        val store = ContactStore(dir)
        val a0 = Identity.generate()
        val a1 = Identity.successorOf(a0)
        addPeer(store, a0)
        val changed = store.applyKeyChange(a0.contactId, a1.publicKey, a1.signingPublicKey)!!
        assertFalse(changed.rotationAlerted)
        assertFalse(changed.rotationPill)

        store.markRotationAlerted(a1.contactId)
        assertTrue(ContactStore(dir).get(a1.contactId)!!.rotationAlerted)
        store.showRotationPill(a1.contactId)
        val reopened = ContactStore(dir).get(a1.contactId)!!
        assertTrue(reopened.rotationAlerted)
        assertTrue(reopened.rotationPill)
        assertNotNull(reopened.rotationNotice)
        assertEquals(1, reopened.previousKeys.size)

        store.dismissRotationNotice(a1.contactId)
        val acknowledged = ContactStore(dir).get(a1.contactId)!!
        assertNull(acknowledged.rotationNotice)
        assertFalse(acknowledged.rotationAlerted)
        assertFalse(acknowledged.rotationPill)
        assertTrue(acknowledged.previousKeys.isEmpty())
    }

    @Test
    fun portableBackupAndRestoreDropTransientAlertStateAndOldKeys() {
        val source = store()
        val a0 = Identity.generate()
        val a1 = Identity.successorOf(a0)
        addPeer(source, a0)
        source.applyKeyChange(a0.contactId, a1.publicKey, a1.signingPublicKey)
        source.markRotationAlerted(a1.contactId)
        source.showRotationPill(a1.contactId)
        val portable = source.get(a1.contactId)!!.toBackupJson()
        assertFalse(portable.optBoolean("rotationAlerted", false))
        assertFalse(portable.optBoolean("rotationPill", false))
        assertFalse(portable.has("previousKeys") && portable.getJSONArray("previousKeys").length() > 0)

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
        assertTrue(restored.previousKeys.isEmpty())
    }

    @Test
    fun keyMismatchPersistsAndClearsOnFreshPairing() {
        val dir = Files.createTempDirectory("mithaq-contacts-mismatch").toFile()
        val peer = Identity.generate()
        val localOld = Identity.generate()
        val store = ContactStore(dir)
        val result = store.add(
            peer.contactId,
            "Peer",
            peer.publicKey,
            null,
            approved = true,
            signingKey = peer.signingPublicKey,
        )
        assertTrue(result is AddContactResult.Added)
        store.markAllAwaitingMyRotation(defaultKnownLocalKeyId = localOld.contactId)
        assertTrue(localOld.contactId in store.neededLocalKeyIds())

        val marked = store.markKeyMismatch(peer.contactId)
        assertNotNull(marked)
        assertTrue(marked!!.keyMismatch)
        assertFalse(marked.approved)
        assertFalse(marked.awaitingMyRotation)
        assertFalse(marked.removedByPeer)
        assertTrue(store.neededLocalKeyIds().isEmpty())

        // Reload from disk to verify the state is persisted.
        val reloaded = ContactStore(dir)
        assertTrue(reloaded.get(peer.contactId)!!.keyMismatch)
        assertFalse(reloaded.get(peer.contactId)!!.approved)

        // Re-adding the same key (nearby Add / invite) clears the mismatch so
        // the fresh request can be sent.
        val readded = reloaded.add(
            peer.contactId,
            "Peer",
            peer.publicKey,
            null,
            approved = false,
            pendingOutgoing = true,
        )
        assertTrue(readded is AddContactResult.AlreadyExists)
        assertFalse(reloaded.get(peer.contactId)!!.keyMismatch)
        assertTrue(reloaded.get(peer.contactId)!!.requestQueued)
    }

    @Test
    fun backupRestoreDoesNotCarryKeyMismatchState() {
        val source = store()
        val peer = Identity.generate()
        addPeer(source, peer)
        source.markKeyMismatch(peer.contactId)
        val backup = JSONArray().put(source.get(peer.contactId)!!.toBackupJson())
        val target = store()
        assertEquals(1, target.restoreFromBackup(backup, unpaired = false))
        val restored = target.get(peer.contactId)!!
        assertFalse(restored.keyMismatch)
        assertTrue(restored.approved)
    }
}
