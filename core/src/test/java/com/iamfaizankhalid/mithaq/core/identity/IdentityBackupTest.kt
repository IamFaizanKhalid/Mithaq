package com.iamfaizankhalid.mithaq.core.identity

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class IdentityBackupTest {
    private fun b64(bytes: ByteArray): String =
        java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)

    @Test
    fun fullBundleRoundTripsIncludingSigningKeysAndChain() {
        val old = Identity.generate()
        val current = Identity.successorOf(old)
        val bundle = IdentityBackup.Bundle(
            identity = current,
            displayName = "Faizan",
            contacts = JSONArray().put(JSONObject().put("contactId", "X")),
            settings = JSONObject().put("theme", "dark"),
            appSettings = JSONObject().put("photos", JSONObject().put("limit", 5)),
        )
        val code = IdentityBackup.encode(bundle, "secret")
        assertTrue(IdentityBackup.looksLikeBackup(code))
        assertTrue(IdentityBackup.isEncrypted(code))
        assertTrue(code.startsWith("mithaq-key:v1e:"))
        val decoded = IdentityBackup.decode(code, "secret").getOrThrow()
        assertNotNull(decoded.identity)
        assertEquals(current.contactId, decoded.identity!!.contactId)
        assertEquals(current.seq, decoded.identity!!.seq)
        assertArrayEquals(current.signingPrivateKey, decoded.identity!!.signingPrivateKey)
        assertArrayEquals(current.signingPublicKey, decoded.identity!!.signingPublicKey)
        assertEquals(current.rotationChain, decoded.identity!!.rotationChain)
        assertEquals(1, decoded.identity!!.previousPrivateKeys.size)
        assertArrayEquals(old.privateKey, decoded.identity!!.previousPrivateKeys.single())
        assertEquals("Faizan", decoded.displayName)
        assertEquals("X", decoded.contacts!!.getJSONObject(0).getString("contactId"))
        assertEquals("dark", decoded.settings!!.getString("theme"))
        assertEquals(5, decoded.appSettings!!.getJSONObject("photos").getInt("limit"))
    }

    @Test
    fun identityRequiresPasswordButContactsOnlyDoesNot() {
        val identity = Identity.generate()
        val failed = runCatching {
            IdentityBackup.encode(IdentityBackup.Bundle(identity = identity, displayName = "A"), "")
        }
        assertTrue(failed.isFailure)
        val contactsOnly = IdentityBackup.Bundle(
            identity = null,
            displayName = "A",
            contacts = JSONArray(),
        )
        val plain = IdentityBackup.encode(contactsOnly, "")
        assertTrue(plain.startsWith("mithaq-key:v1:"))
        val decoded = IdentityBackup.decode(plain).getOrThrow()
        assertFalse(decoded.hasIdentity)
        assertTrue(decoded.hasContacts)
        assertNull(decoded.identity)
    }

    @Test
    fun backupOfRestoredIdentityKeepsAllRetiredKeysAcrossAnotherRestore() {
        val original = Identity.generate()
        val firstRestore = Identity.successorOf(original)
        val code = IdentityBackup.encode(
            IdentityBackup.Bundle(identity = firstRestore, displayName = "A"),
            "secret",
        )
        val decoded = IdentityBackup.decode(code, "secret").getOrThrow()
        val secondRestore = Identity.successorOf(decoded.identity!!)
        assertEquals(2, secondRestore.previousPrivateKeys.size)
        assertArrayEquals(original.privateKey, secondRestore.previousPrivateKeys[0])
        assertArrayEquals(firstRestore.privateKey, secondRestore.previousPrivateKeys[1])
    }

    @Test
    fun wrongPasswordIsRejected() {
        val identity = Identity.generate()
        val code = IdentityBackup.encode(identity, "right", "right")
        val result = IdentityBackup.decode(code, "wrong")
        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull() is IdentityBackup.WrongPasswordException)
        val missing = IdentityBackup.decode(code, "")
        assertTrue(missing.isFailure)
    }

    @Test
    fun identityBackupWithoutSigningKeysIsRejected() {
        val identity = Identity.generate()
        val payload = JSONObject()
            .put("v", 1)
            .put("name", "Old")
            .put("sk", b64(identity.privateKey))
            .put("pk", b64(identity.publicKey))
        val code = "mithaq-key:v1:" + b64(payload.toString().toByteArray(Charsets.UTF_8))
        val decoded = IdentityBackup.decode(code)
        assertTrue(decoded.isFailure)
        assertTrue(decoded.exceptionOrNull() is IllegalArgumentException)
    }
}
