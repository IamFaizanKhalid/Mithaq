package com.iamfaizankhalid.mithaq.core.contacts

import com.iamfaizankhalid.mithaq.core.identity.Identity
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

class RotationSyncTest {
    private fun dir() = Files.createTempDirectory("mithaq-rotation-sync-test").toFile()

    private fun addPeer(store: ContactStore, identity: Identity): Contact {
        val result = store.add(
            identity.contactId,
            "Peer",
            identity.publicKey,
            null,
            approved = true,
            signingKey = identity.signingPublicKey,
        )
        assertTrue(result is AddContactResult.Added)
        return (result as AddContactResult.Added).contact
    }

    @Test
    fun retryScheduleMatchesRequestedBackoffAndRepeatsDaily() {
        val minute = 60_000L
        val expected = listOf(
            5 * minute,
            15 * minute,
            30 * minute,
            60 * minute,
            120 * minute,
            360 * minute,
            720 * minute,
            1_440 * minute,
            1_440 * minute,
            1_440 * minute,
            1_440 * minute,
        )
        assertEquals(expected, (1..expected.size).map { RotationSync.retryDelayMs(it) })
    }

    @Test
    fun failedAttemptsPersistAndDeliveredClearsMetadata() {
        val source = ContactStore(dir())
        val peer = Identity.generate()
        val backup = addPeer(source, peer).toBackupJson()
        val directory = dir()
        val store = ContactStore(directory)
        store.restoreFromBackup(
            JSONArray().put(backup),
            unpaired = false,
            awaitingMyRotation = true,
        )

        val initial = store.get(peer.contactId)!!
        assertTrue(initial.awaitingMyRotation)
        assertEquals(0, initial.myRotationAttempts)
        assertEquals(0L, initial.myRotationNextAttemptAtEpochMs)
        assertTrue(RotationSync.isDue(initial, 1_000L))

        var now = 1_000L
        val delays = mutableListOf<Long>()
        repeat(10) { index ->
            val updated = store.markMyRotationAttemptFailed(peer.contactId, now)!!
            assertEquals(index + 1, updated.myRotationAttempts)
            val delay = updated.myRotationNextAttemptAtEpochMs - now
            delays += delay
            assertFalse(RotationSync.isDue(updated, now))
            assertFalse(RotationSync.isDue(updated, updated.myRotationNextAttemptAtEpochMs - 1))
            assertTrue(RotationSync.isDue(updated, updated.myRotationNextAttemptAtEpochMs))
            now = updated.myRotationNextAttemptAtEpochMs
        }
        val minute = 60_000L
        assertEquals(
            listOf(
                5 * minute,
                15 * minute,
                30 * minute,
                60 * minute,
                120 * minute,
                360 * minute,
                720 * minute,
                1_440 * minute,
                1_440 * minute,
                1_440 * minute,
            ),
            delays,
        )

        val reloaded = ContactStore(directory).get(peer.contactId)!!
        assertEquals(10, reloaded.myRotationAttempts)
        assertEquals(now, reloaded.myRotationNextAttemptAtEpochMs)
        assertTrue(reloaded.awaitingMyRotation)

        store.markMyRotationDelivered(peer.contactId)
        val delivered = ContactStore(directory).get(peer.contactId)!!
        assertFalse(delivered.awaitingMyRotation)
        assertEquals(0, delivered.myRotationAttempts)
        assertEquals(0L, delivered.myRotationNextAttemptAtEpochMs)
    }

    @Test
    fun backupDropsRetryScheduleAndRestoreStartsImmediately() {
        val source = ContactStore(dir())
        val peer = Identity.generate()
        addPeer(source, peer)
        source.markAllAwaitingMyRotation()
        source.markMyRotationAttemptFailed(peer.contactId, 50_000L)
        val portable = source.get(peer.contactId)!!.toBackupJson()
        assertEquals(0, portable.optInt("myRotationAttempts", -1))
        assertEquals(0L, portable.optLong("myRotationNextAttemptAt", -1L))

        val target = ContactStore(dir())
        target.restoreFromBackup(JSONArray().put(portable), unpaired = false, awaitingMyRotation = true)
        val restored = target.get(peer.contactId)!!
        assertTrue(restored.awaitingMyRotation)
        assertEquals(0, restored.myRotationAttempts)
        assertEquals(0L, restored.myRotationNextAttemptAtEpochMs)
        assertTrue(RotationSync.isDue(restored, 1L))
    }

    @Test
    fun markAllAwaitingResetsExistingScheduleAndSkipsInactiveContacts() {
        val store = ContactStore(dir())
        val active = Identity.generate()
        val blocked = Identity.generate()
        val pending = Identity.generate()
        val activeContact = addPeer(store, active)
        val blockedContact = addPeer(store, blocked)
        store.setBlocked(blockedContact.contactId, true)
        val source = ContactStore(dir())
        val pendingBackup = addPeer(source, pending).toBackupJson()

        store.markAllAwaitingMyRotation()
        assertTrue(store.get(activeContact.contactId)!!.awaitingMyRotation)
        assertFalse(RotationSync.isPending(store.get(blockedContact.contactId)!!))
        store.markMyRotationAttemptFailed(activeContact.contactId, 1_000L)
        store.restoreFromBackup(JSONArray().put(pendingBackup), unpaired = true)

        store.markAllAwaitingMyRotation()

        val resetActive = store.get(activeContact.contactId)!!
        assertTrue(resetActive.awaitingMyRotation)
        assertEquals(0, resetActive.myRotationAttempts)
        assertEquals(0L, resetActive.myRotationNextAttemptAtEpochMs)
        assertFalse(RotationSync.isPending(store.get(blockedContact.contactId)!!))
        assertFalse(store.get(pending.contactId)!!.awaitingMyRotation)
    }

    @Test
    fun onlyApprovedUnblockedContactsArePending() {
        val source = ContactStore(dir())
        val peer = Identity.generate()
        val backup = addPeer(source, peer).toBackupJson()
        val store = ContactStore(dir())
        store.restoreFromBackup(
            JSONArray().put(backup),
            unpaired = false,
            awaitingMyRotation = true,
        )
        val waiting = store.get(peer.contactId)!!
        assertTrue(RotationSync.isPending(waiting))
        assertFalse(RotationSync.isPending(waiting.copy(unpaired = true)))
        assertFalse(RotationSync.isPending(waiting.copy(approved = false)))
        assertFalse(RotationSync.isPending(waiting.copy(removedByPeer = true)))
        assertFalse(RotationSync.isPending(waiting.copy(keyMismatch = true)))

        store.setBlocked(peer.contactId, true)
        assertFalse(RotationSync.isPending(store.get(peer.contactId)!!))

        assertNull(store.markMyRotationAttemptFailed("missing", 1_000L))
    }

    @Test
    fun deliveryOnlyClearsMatchingContact() {
        val source = ContactStore(dir())
        val first = Identity.generate()
        val second = Identity.generate()
        val c1 = addPeer(source, first)
        val c2 = addPeer(source, second)
        val store = ContactStore(dir())
        store.restoreFromBackup(
            JSONArray().put(c1.toBackupJson()).put(c2.toBackupJson()),
            unpaired = false,
            awaitingMyRotation = true,
        )
        store.markMyRotationAttemptFailed(c1.contactId, 1_000L)
        store.markMyRotationAttemptFailed(c2.contactId, 1_000L)

        store.markMyRotationDelivered(c1.contactId)
        assertFalse(store.get(c1.contactId)!!.awaitingMyRotation)
        assertTrue(store.get(c2.contactId)!!.awaitingMyRotation)
        assertEquals(1, store.get(c2.contactId)!!.myRotationAttempts)
        assertEquals(1_000L + 5 * 60_000L, store.get(c2.contactId)!!.myRotationNextAttemptAtEpochMs)
    }
}
