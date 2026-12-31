package com.iamfaizankhalid.mithaq.core.contacts

import com.iamfaizankhalid.mithaq.core.identity.Identity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

class LastPathPersistenceTest {
    @Test
    fun remembersLastPathAcrossReloadWithoutNotifying() {
        val dir = Files.createTempDirectory("mithaq-last-path").toFile()
        val store = ContactStore(dir)
        val peer = Identity.generate()
        val added = store.add(
            peer.contactId,
            "Peer",
            peer.publicKey,
            null,
            approved = true,
            signingKey = peer.signingPublicKey,
        )
        assertTrue(added is AddContactResult.Added)

        store.rememberLastPath(peer.contactId, "wifi", "10.0.0.5:4321", "Wi-Fi")
        store.rememberLastPath(peer.contactId, "wifi", "10.0.0.5:4321", "Wi-Fi")
        assertEquals("wifi", store.get(peer.contactId)!!.lastPathKind)
        assertEquals("10.0.0.5:4321", store.get(peer.contactId)!!.lastPathAddress)
        assertEquals("Wi-Fi", store.get(peer.contactId)!!.lastPathTransport)

        val reloaded = ContactStore(dir).get(peer.contactId)!!
        assertEquals("wifi", reloaded.lastPathKind)
        assertEquals("10.0.0.5:4321", reloaded.lastPathAddress)
        assertEquals("Wi-Fi", reloaded.lastPathTransport)

        val backup = Contact.fromJson(reloaded.toBackupJson())
        assertTrue(backup.lastPathKind.isEmpty())
        assertTrue(backup.lastPathAddress.isEmpty())
        assertTrue(backup.lastPathTransport.isEmpty())

        store.remove(peer.contactId)
        assertNull(ContactStore(dir).get(peer.contactId))
    }
}
