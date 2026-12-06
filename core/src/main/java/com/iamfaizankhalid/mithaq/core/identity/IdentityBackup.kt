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
 *
 * The version stays `v1` while the app is in development. Password protection
 * is signalled by the `v1e` prefix, matching Wisp: the encrypted key is a
 * `salt | iv | tag | cipher` blob rather than the plain JSON payload, so it
 * always reads as a password-protected key.
 */
object IdentityBackup {
    data class Backup(val identity: Identity, val displayName: String)

    /** The password did not decrypt the AES-GCM blob (tag mismatch). */
    class WrongPasswordException : Exception("Incorrect password")

    private const val PREFIX = "mithaq-key:v1:"
    private const val PREFIX_ENCRYPTED = "mithaq-key:v1e:"
    private const val ITERATIONS = 150_000
    private const val KEY_BITS = 256
    private const val SALT_BYTES = 16
    private const val IV_BYTES = 12
    private const val TAG_BYTES = 16
    private const val TAG_BITS = TAG_BYTES * 8

    fun isEncrypted(code: String): Boolean = code.trim().startsWith(PREFIX_ENCRYPTED)

    fun looksLikeBackup(code: String): Boolean {
        val trimmed = code.trim()
        return trimmed.startsWith(PREFIX) || trimmed.startsWith(PREFIX_ENCRYPTED)
    }

    fun encode(identity: Identity, displayName: String, password: String = ""): String {
        val payload = JSONObject()
            .put("v", 1)
            .put("sk", b64(identity.privateKey))
            .put("pk", b64(identity.publicKey))
            .put("name", displayName)
        val body = payload.toString().toByteArray(Charsets.UTF_8)
        if (password.isBlank()) return PREFIX + b64(body)

        val salt = ByteArray(SALT_BYTES).also { SecureRandom().nextBytes(it) }
        val iv = ByteArray(IV_BYTES).also { SecureRandom().nextBytes(it) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(
            Cipher.ENCRYPT_MODE,
            deriveKey(password, salt),
            GCMParameterSpec(TAG_BITS, iv),
        )
        val sealed = cipher.doFinal(body)
        val tag = sealed.copyOfRange(sealed.size - TAG_BYTES, sealed.size)
        val encrypted = sealed.copyOfRange(0, sealed.size - TAG_BYTES)
        return PREFIX_ENCRYPTED + b64(salt + iv + tag + encrypted)
    }

    fun decode(code: String, password: String = ""): Result<Backup> = runCatching {
        val trimmed = code.trim().replace("\\s".toRegex(), "")
        val body = when {
            trimmed.startsWith(PREFIX_ENCRYPTED) -> {
                if (password.isBlank()) throw IllegalArgumentException("This backup needs a password")
                val blob = unb64(trimmed.removePrefix(PREFIX_ENCRYPTED))
                val header = SALT_BYTES + IV_BYTES + TAG_BYTES
                if (blob.size <= header) throw IllegalArgumentException("This backup is damaged")
                val salt = blob.copyOfRange(0, SALT_BYTES)
                val iv = blob.copyOfRange(SALT_BYTES, SALT_BYTES + IV_BYTES)
                val tag = blob.copyOfRange(SALT_BYTES + IV_BYTES, header)
                val sealed = blob.copyOfRange(header, blob.size) + tag
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(
                    Cipher.DECRYPT_MODE,
                    deriveKey(password, salt),
                    GCMParameterSpec(TAG_BITS, iv),
                )
                try {
                    cipher.doFinal(sealed)
                } catch (e: java.security.GeneralSecurityException) {
                    throw WrongPasswordException()
                }
            }
            trimmed.startsWith(PREFIX) -> unb64(trimmed.removePrefix(PREFIX))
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
