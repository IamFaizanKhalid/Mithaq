package com.iamfaizankhalid.mithaq.core.identity

import android.util.Base64
import org.json.JSONObject
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * Portable identity backup. The plain format is an X25519 key pair; the
 * protected format wraps the same data in AES-GCM using a PBKDF2 password.
 */
object IdentityBackup {
    data class Backup(val identity: Identity, val displayName: String)

    private const val PREFIX_V1 = "mithaq-key:v1:"
    private const val PREFIX_V2 = "mithaq-key:v2:"
    private const val ITERATIONS = 150_000
    private const val KEY_BITS = 256
    private const val SALT_BYTES = 16
    private const val IV_BYTES = 12
    private const val TAG_BITS = 128

    fun isEncrypted(code: String): Boolean = code.trim().startsWith(PREFIX_V2)

    fun looksLikeBackup(code: String): Boolean {
        val trimmed = code.trim()
        return trimmed.startsWith(PREFIX_V1) || trimmed.startsWith(PREFIX_V2)
    }

    fun encode(identity: Identity, displayName: String, password: String = ""): String {
        val payload = JSONObject()
            .put("v", 1)
            .put("sk", b64(identity.privateKey))
            .put("pk", b64(identity.publicKey))
            .put("name", displayName)
        val body = payload.toString().toByteArray(Charsets.UTF_8)
        if (password.isBlank()) return PREFIX_V1 + b64(body)

        val salt = ByteArray(SALT_BYTES).also { SecureRandom().nextBytes(it) }
        val iv = ByteArray(IV_BYTES).also { SecureRandom().nextBytes(it) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(
            Cipher.ENCRYPT_MODE,
            deriveKey(password, salt),
            GCMParameterSpec(TAG_BITS, iv),
        )
        val sealed = cipher.doFinal(body)
        val envelope = JSONObject()
            .put("v", 2)
            .put("salt", b64(salt))
            .put("iv", b64(iv))
            .put("data", b64(sealed))
        return PREFIX_V2 + b64(envelope.toString().toByteArray(Charsets.UTF_8))
    }

    fun decode(code: String, password: String = ""): Result<Backup> = runCatching {
        val trimmed = code.trim().replace("\\s".toRegex(), "")
        val body = when {
            trimmed.startsWith(PREFIX_V1) -> unb64(trimmed.removePrefix(PREFIX_V1))
            trimmed.startsWith(PREFIX_V2) -> {
                if (password.isBlank()) throw IllegalArgumentException("This backup needs a password")
                val envelope = JSONObject(String(unb64(trimmed.removePrefix(PREFIX_V2)), Charsets.UTF_8))
                val salt = unb64(envelope.getString("salt"))
                val iv = unb64(envelope.getString("iv"))
                val sealed = unb64(envelope.getString("data"))
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(
                    Cipher.DECRYPT_MODE,
                    deriveKey(password, salt),
                    GCMParameterSpec(TAG_BITS, iv),
                )
                cipher.doFinal(sealed)
            }
            else -> throw IllegalArgumentException("That is not a Mithaq identity backup")
        }
        val json = JSONObject(String(body, Charsets.UTF_8))
        val privateKey = unb64(json.getString("sk"))
        val publicKey = unb64(json.getString("pk"))
        val identity = Identity.fromPrivateKey(privateKey)
        if (!identity.publicKey.contentEquals(publicKey)) {
            throw IllegalArgumentException("The backup's key pair is inconsistent")
        }
        Backup(identity, json.optString("name"))
    }

    private fun deriveKey(password: String, salt: ByteArray): SecretKeySpec {
        val spec = PBEKeySpec(password.toCharArray(), salt, ITERATIONS, KEY_BITS)
        val key = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
            .generateSecret(spec)
            .encoded
        spec.clearPassword()
        return SecretKeySpec(key, "AES")
    }

    private fun b64(bytes: ByteArray): String =
        Base64.encodeToString(bytes, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)

    private fun unb64(value: String): ByteArray =
        Base64.decode(value, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
}
