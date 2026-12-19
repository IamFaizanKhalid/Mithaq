package com.iamfaizankhalid.mithaq.core.identity

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Ed25519Test {
    private fun hex(value: String): ByteArray =
        value.chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    @Test
    fun matchesRfc8032Vector1() {
        val seed = hex("9d61b19deffd5a60ba844af492ec2cc44449c5697b326919703bac031cae7f60")
        val expectedPublic = hex("d75a980182b10ab7d54bfed3c964073a0ee172f3daa62325af021a68f707511a")
        val expectedSignature = hex(
            "e5564300c360ac729086e2cc806e828a84877f1eb8e5d974d873e065224901555" +
                "fb8821590a33bacc61e39701cf9b46bd25bf5f0595bbe24655141438e7a100b",
        )
        assertArrayEquals(expectedPublic, Ed25519.publicKey(seed))
        val signature = Ed25519.sign(seed, ByteArray(0))
        assertArrayEquals(expectedSignature, signature)
        assertTrue(Ed25519.verify(expectedPublic, ByteArray(0), signature))
    }

    @Test
    fun matchesRfc8032Vector2() {
        val seed = hex("4ccd089b28ff96da9db6c346ec114e0f5b8a319f35aba624da8cf6ed4fb8a6fb")
        val message = byteArrayOf(0x72)
        val expectedPublic = hex("3d4017c3e843895a92b70aa74d1b7ebc9c982ccf2ec4968cc0cd55f12af4660c")
        val expectedSignature = hex(
            "92a009a9f0d4cab8720e820b5f642540a2b27b5416503f8fb3762223ebdb69da" +
                "085ac1e43e15996e458f3613d0f11d8c387b2eaeb4302aeeb00d291612bb0c00",
        )
        assertArrayEquals(expectedPublic, Ed25519.publicKey(seed))
        val signature = Ed25519.sign(seed, message)
        assertArrayEquals(expectedSignature, signature)
        assertTrue(Ed25519.verify(expectedPublic, message, signature))
        assertFalse(Ed25519.verify(expectedPublic, byteArrayOf(0x73), signature))
        val tampered = signature.copyOf().also { it[0] = (it[0].toInt() xor 1).toByte() }
        assertFalse(Ed25519.verify(expectedPublic, message, tampered))
    }
}
