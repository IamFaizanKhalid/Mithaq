package com.iamfaizankhalid.mithaq.core.identity

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class IdentityRotationTest {
    @Test
    fun successorIsFreshAndSignedByOldKey() {
        val old = Identity.generate()
        val next = Identity.successorOf(old, issuedAt = 1234L)
        assertNotEquals(old.contactId, next.contactId)
        assertFalse(old.publicKey.contentEquals(next.publicKey))
        assertFalse(old.signingPrivateKey.contentEquals(next.signingPrivateKey))
        assertEquals(1L, next.seq)
        assertEquals(1, next.rotationChain.size)
        val record = next.rotationChain.single()
        assertEquals(old.contactId, record.from)
        assertEquals(next.contactId, record.to)
        assertArrayEquals(next.publicKey, record.toPublicKey)
        assertArrayEquals(next.signingPublicKey, record.toSigningKey)
        assertTrue(record.verifyWith(old.signingPublicKey))
        assertFalse(record.verifyWith(next.signingPublicKey))
        assertTrue(KeyRotation.provesSuperseded(next.rotationChain, old.contactId, old.signingPublicKey))
        assertFalse(KeyRotation.provesSuperseded(next.rotationChain, next.contactId, next.signingPublicKey))
    }

    @Test
    fun restoringSameBackupTwiceCreatesCompetingSuccessors() {
        val old = Identity.generate()
        val first = Identity.successorOf(old)
        val second = Identity.successorOf(old)
        assertNotEquals(first.contactId, second.contactId)
        assertEquals(first.seq, second.seq)
        assertTrue(first.rotationChain.single().verifyWith(old.signingPublicKey))
        assertTrue(second.rotationChain.single().verifyWith(old.signingPublicKey))
        assertNotNull(
            verifyRotationChain(
                first.rotationChain,
                old.contactId,
                old.signingPublicKey,
                0L,
            ),
        )
        assertNotNull(
            verifyRotationChain(
                second.rotationChain,
                old.contactId,
                old.signingPublicKey,
                0L,
            ),
        )
    }

    @Test
    fun chainVerificationWalksMultipleMovesAndRejectsGapsOrTampering() {
        val a0 = Identity.generate()
        val a1 = Identity.successorOf(a0)
        val a2 = Identity.successorOf(a1)
        val chain = a2.rotationChain
        assertEquals(2, chain.size)
        val accepted = verifyRotationChain(chain, a0.contactId, a0.signingPublicKey, 0L)
        assertNotNull(accepted)
        assertEquals(listOf(a1.contactId, a2.contactId), accepted!!.map { it.to })
        assertNull(verifyRotationChain(chain.takeLast(1), a0.contactId, a0.signingPublicKey, 0L))
        assertNull(verifyRotationChain(chain, a1.contactId, a1.signingPublicKey, 2L))
        val tampered = chain.toMutableList().also { list ->
            list[1] = list[1].copy(issuedAt = list[1].issuedAt + 1)
        }
        assertNull(verifyRotationChain(tampered, a0.contactId, a0.signingPublicKey, 0L))
    }

    @Test
    fun wireEncodingRoundTripsAndRejectsCorruption() {
        val a0 = Identity.generate()
        val a1 = Identity.successorOf(a0)
        val a2 = Identity.successorOf(a1)
        val encoded = KeyRotation.encodeChain(a2.rotationChain)
        val decoded = KeyRotation.decodeChain(encoded)
        assertNotNull(decoded)
        assertEquals(a2.rotationChain, decoded)
        val corrupted = KeyRotation.decodeChain(
            encoded.copyOf().also { it[it.lastIndex] = (it[it.lastIndex].toInt() xor 1).toByte() },
        )
        assertNotNull(corrupted)
        assertFalse(corrupted!!.last().verifyWith(a1.signingPublicKey))
        assertNull(KeyRotation.decodeChain(encoded.copyOf(encoded.size - 1)))
        val single = KeyRotation.decode(a1.rotationChain.single().encode())
        assertEquals(a1.rotationChain.single(), single)
        assertNull(KeyRotation.decode(ByteArray(KeyRotation.SIZE)))
    }

    @Test
    fun handshakeEnvelopeCarriesSigningKeyAndChain() {
        val a0 = Identity.generate()
        val a1 = Identity.successorOf(a0)
        val encoded = IdentityHandshake.encode(a1.signingPublicKey, a1.rotationChain)
        val decoded = IdentityHandshake.decode(encoded)
        assertNotNull(decoded)
        assertArrayEquals(a1.signingPublicKey, decoded!!.signingKey)
        assertEquals(a1.rotationChain, decoded.chain)
        assertTrue(IdentityHandshake.encode(null, emptyList()).isEmpty())
        assertNotNull(IdentityHandshake.decode(ByteArray(0)))
        val onlyKey = IdentityHandshake.decode(IdentityHandshake.encode(a1.signingPublicKey, emptyList()))
        assertArrayEquals(a1.signingPublicKey, onlyKey!!.signingKey)
        assertTrue(onlyKey.chain.isEmpty())
        assertNull(IdentityHandshake.decode(byteArrayOf(9, 1)))
        assertNull(IdentityHandshake.decode(encoded.copyOf(encoded.size - 1)))
    }

    @Test
    fun identityJsonRoundTripsSigningKeysAndChain() {
        val a0 = Identity.generate()
        val a1 = Identity.successorOf(a0)
        val restored = Identity.fromJson(a1.toJson())
        assertEquals(a1.contactId, restored.contactId)
        assertEquals(a1.seq, restored.seq)
        assertArrayEquals(a1.signingPrivateKey, restored.signingPrivateKey)
        assertArrayEquals(a1.signingPublicKey, restored.signingPublicKey)
        assertEquals(a1.rotationChain, restored.rotationChain)
        assertEquals(1, a1.toJson().getInt("version"))
        val missingSigningKey = a1.toJson().apply { remove("signingPrivateKey") }
        assertTrue(runCatching { Identity.fromJson(missingSigningKey) }.isFailure)
        val oldVersion = a1.toJson().put("version", 2)
        assertTrue(runCatching { Identity.fromJson(oldVersion) }.isFailure)
    }
}
