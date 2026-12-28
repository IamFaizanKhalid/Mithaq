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

    private fun std(bytes: ByteArray): String =
        java.util.Base64.getEncoder().withoutPadding().encodeToString(bytes)

    @Test
    fun fullBundleRoundTripsKeyPairsAndKnownLocalKeyId() {
        val old = Identity.generate()
        val current = Identity.successorOf(old)
        val bundle = IdentityBackup.Bundle(
            identity = current,
            displayName = "Faizan",
            contacts = JSONArray().put(
                JSONObject()
                    .put("contactId", "X")
                    .put("knownLocalKeyId", old.contactId),
            ),
            settings = JSONObject().put("theme", "dark"),
            appSettings = JSONObject().put("photos", JSONObject().put("limit", 5)),
        )
        val code = IdentityBackup.encode(bundle, "secret")
        assertTrue(IdentityBackup.looksLikeBackup(code))
        assertTrue(IdentityBackup.isEncrypted(code))
        assertTrue(code.startsWith("mithaq-key:v1e:"))
        val decoded = IdentityBackup.decode(code, "secret").getOrThrow()
        val identity = decoded.identity
        assertNotNull(identity)
        assertEquals(current.contactId, identity!!.contactId)
        assertArrayEquals(current.signingPrivateKey, identity.signingPrivateKey)
        assertArrayEquals(current.signingPublicKey, identity.signingPublicKey)
        assertEquals(1, identity.previousKeys.size)
        val previous = identity.previousKeys.single()
        assertEquals(old.contactId, previous.contactId)
        assertArrayEquals(old.privateKey, previous.privateKey)
        assertArrayEquals(old.publicKey, previous.publicKey)
        assertArrayEquals(old.signingPrivateKey, previous.signingPrivateKey)
        assertArrayEquals(old.signingPublicKey, previous.signingPublicKey)
        assertEquals("Faizan", decoded.displayName)
        assertEquals(
            old.contactId,
            decoded.contacts!!.getJSONObject(0).getString("knownLocalKeyId"),
        )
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
    fun backupOfRestoredIdentityKeepsAllPreviousKeyPairsAcrossAnotherRestore() {
        val original = Identity.generate()
        val firstRestore = Identity.successorOf(original)
        val code = IdentityBackup.encode(
            IdentityBackup.Bundle(identity = firstRestore, displayName = "A"),
            "secret",
        )
        val decoded = IdentityBackup.decode(code, "secret").getOrThrow()
        val secondRestore = Identity.successorOf(decoded.identity!!)
        assertEquals(2, secondRestore.previousKeys.size)
        assertArrayEquals(original.publicKey, secondRestore.previousKeys[0].publicKey)
        assertArrayEquals(original.signingPublicKey, secondRestore.previousKeys[0].signingPublicKey)
        assertArrayEquals(firstRestore.publicKey, secondRestore.previousKeys[1].publicKey)
        assertArrayEquals(firstRestore.signingPrivateKey, secondRestore.previousKeys[1].signingPrivateKey)
    }

    @Test
    fun backupOmitsPrunedOldKeyPairs() {
        val original = Identity.generate()
        val restored = Identity.successorOf(original)
        assertEquals(1, restored.previousKeys.size)
        // The old pair is kept only while a contact still needs it.
        assertEquals(0, restored.retainPreviousKeys(setOf(original.contactId)))
        assertEquals(1, restored.previousKeys.size)
        assertEquals(1, restored.retainPreviousKeys(setOf(restored.contactId)))
        assertTrue(restored.previousKeys.isEmpty())

        val code = IdentityBackup.encode(
            IdentityBackup.Bundle(identity = restored, displayName = "A"),
            "secret",
        )
        val decoded = IdentityBackup.decode(code, "secret").getOrThrow().identity!!
        assertEquals(restored.contactId, decoded.contactId)
        assertTrue(decoded.previousKeys.isEmpty())
    }

    @Test
    fun alreadyRestoredBackupIsRejectedWithSamePasswordOnly() {
        val identity = Identity.generate()
        val original = IdentityBackup.encode(identity, "A", "right")
        val marked = IdentityBackup.markRestored(original, "right")
        assertTrue(IdentityBackup.isEncrypted(marked))
        assertTrue(IdentityBackup.isAlreadyRestored(marked, "right"))
        assertFalse(IdentityBackup.isAlreadyRestored(original, "right"))

        val rejected = IdentityBackup.decode(marked, "right")
        assertTrue(rejected.isFailure)
        assertTrue(rejected.exceptionOrNull() is IdentityBackup.AlreadyRestoredException)
        val wrong = IdentityBackup.decode(marked, "wrong")
        assertTrue(wrong.isFailure)
        assertTrue(wrong.exceptionOrNull() is IdentityBackup.WrongPasswordException)
    }

    @Test
    fun legacyBackupWithPreviousPrivateKeysLoadsAsRetiredPairs() {
        val current = Identity.generate()
        val old = Identity.generate()
        val payload = JSONObject()
            .put("v", 1)
            .put("name", "Old")
            .put("sk", b64(current.privateKey))
            .put("pk", b64(current.publicKey))
            .put("ssk", b64(current.signingPrivateKey))
            .put("spk", b64(current.signingPublicKey))
            .put("previousPrivateKeys", JSONArray().put(b64(old.privateKey)))
        val code = "mithaq-key:v1:" + b64(payload.toString().toByteArray(Charsets.UTF_8))
        val decoded = IdentityBackup.decode(code).getOrThrow()
        assertEquals(current.contactId, decoded.identity!!.contactId)
        assertEquals(1, decoded.identity!!.previousKeys.size)
        assertArrayEquals(old.privateKey, decoded.identity!!.previousKeys.single().privateKey)
        assertArrayEquals(old.publicKey, decoded.identity!!.previousKeys.single().publicKey)
    }

    @Test
    fun legacyIdentityFileLoadsPreviousNoiseKey() {
        val current = Identity.generate()
        val old = Identity.generate()
        val json = JSONObject()
            .put("version", 1)
            .put("privateKey", std(current.privateKey))
            .put("publicKey", std(current.publicKey))
            .put("signingPrivateKey", std(current.signingPrivateKey))
            .put("signingPublicKey", std(current.signingPublicKey))
            .put("seq", 1L)
            .put("previousPrivateKeys", JSONArray().put(std(old.privateKey)))
        val loaded = Identity.fromJson(json)
        assertEquals(current.contactId, loaded.contactId)
        assertEquals(1, loaded.previousKeys.size)
        val previous = loaded.previousKeys.single()
        assertEquals(old.contactId, previous.contactId)
        assertArrayEquals(old.publicKey, previous.publicKey)
        assertEquals(old.contactId, loaded.previousHandshakeIdentity()!!.contactId)
        assertArrayEquals(old.publicKey, loaded.identityForKey(old.contactId)!!.publicKey)
    }

    @Test
    fun tamperedCiphertextIsRejected() {
        val identity = Identity.generate()
        val code = IdentityBackup.encode(identity, "A", "secret")
        val bodyStart = "mithaq-key:v1e:".length
        val index = bodyStart + (code.length - bodyStart) / 2
        val replacement = if (code[index] == 'A') "B" else "A"
        val tampered = code.substring(0, index) + replacement + code.substring(index + 1)
        val result = IdentityBackup.decode(tampered, "secret")
        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull() is IdentityBackup.WrongPasswordException)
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
