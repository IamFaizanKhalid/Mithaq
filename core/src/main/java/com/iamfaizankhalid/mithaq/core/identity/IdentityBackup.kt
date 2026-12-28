package com.iamfaizankhalid.mithaq.core.identity

import com.iamfaizankhalid.mithaq.core.util.B64 as Base64
import org.json.JSONArray
import org.json.JSONObject
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * Portable Mithaq backup. A bundle holds any combination of:
 *
 *  - identity key pairs (the current X25519/Ed25519 pair plus any earlier
 *    pair still needed by an unsynced contact) and display name,
 *  - contacts (portable address-book entries with their public keys and, for
 *    contacts not synced yet, the local identity key they last connected with),
 *  - settings (Mithaq-owned settings plus the per-app access policy: approved
 *    and revoked apps with approval times),
 *  - dependent app settings (opaque, namespaced blobs owned by the app).
 *
 * The format is `v1`. A password is required when identity keys are included
 * and remains optional for contacts/settings-only bundles.
 */
object IdentityBackup {
    data class Selection(
        val identity: Boolean = true,
        val contacts: Boolean = true,
        val settings: Boolean = true,
        val appSettings: Boolean = true,
    ) {
        val any: Boolean get() = identity || contacts || settings || appSettings
    }

    /**
     * Decoded backup. [identity] is the identity that was active when the
     * backup was created; restoring it never makes it active again, it only
     * provides the old key pairs used to reconnect with contacts.
     */
    data class Bundle(
        val identity: Identity?,
        val displayName: String,
        val contacts: JSONArray? = null,
        val settings: JSONObject? = null,
        val appSettings: JSONObject? = null,
        val createdAtEpochMs: Long = System.currentTimeMillis(),
    ) {
        val hasIdentity: Boolean get() = identity != null
        val hasContacts: Boolean get() = contacts != null
        val hasSettings: Boolean get() = settings != null
        val hasAppSettings: Boolean get() = appSettings != null
    }

    /** The password did not decrypt the AES-GCM blob (tag mismatch). */
    class WrongPasswordException : Exception("Incorrect password")

    /** The backup file already has the encrypted restored marker. */
    class AlreadyRestoredException :
        Exception("This backup has already been restored and can't be used again")

    private const val PREFIX = "mithaq-key:v1:"
    private const val PREFIX_ENCRYPTED = "mithaq-key:v1e:"
    private const val ITERATIONS = 150_000
    private const val KEY_BITS = 256
    private const val SALT_BYTES = 16
    private const val IV_BYTES = 12
    private const val TAG_BYTES = 16
    private const val TAG_BITS = TAG_BYTES * 8
    private const val RESTORED_FLAG = "restored"
    private const val RESTORED_AT = "restoredAt"

    fun isEncrypted(code: String): Boolean = code.trim().startsWith(PREFIX_ENCRYPTED)

    fun looksLikeBackup(code: String): Boolean {
        val trimmed = code.trim()
        return trimmed.startsWith(PREFIX) || trimmed.startsWith(PREFIX_ENCRYPTED)
    }

    /**
     * Encodes [bundle]. Identity keys always require a password; contacts and
     * settings may be saved without one, matching the existing backup flow.
     */
    fun encode(bundle: Bundle, password: String = ""): String {
        require(bundle.hasIdentity || bundle.hasContacts || bundle.hasSettings || bundle.hasAppSettings) {
            "Nothing to back up"
        }
        if (bundle.hasIdentity && password.isBlank()) {
            throw IllegalArgumentException("A backup with identity keys needs a password")
        }
        val payload = JSONObject()
            .put("v", 1)
            .put("name", bundle.displayName)
            .put("createdAt", bundle.createdAtEpochMs)
        bundle.identity?.let { identity ->
            payload.put("sk", b64(identity.privateKey))
            payload.put("pk", b64(identity.publicKey))
            payload.put("ssk", b64(identity.signingPrivateKey))
            payload.put("spk", b64(identity.signingPublicKey))
            if (identity.previousKeys.isNotEmpty()) {
                payload.put(
                    "previousKeys",
                    JSONArray().apply {
                        identity.previousKeys.forEach { pair ->
                            put(
                                JSONObject()
                                    .put("sk", b64(pair.privateKey))
                                    .put("pk", b64(pair.publicKey))
                                    .put("ssk", b64(pair.signingPrivateKey))
                                    .put("spk", b64(pair.signingPublicKey)),
                            )
                        }
                    },
                )
            }
        }
        bundle.contacts?.let { payload.put("contacts", it) }
        bundle.settings?.let { payload.put("settings", it) }
        bundle.appSettings?.let { payload.put("appSettings", it) }
        return seal(payload, password)
    }

    /** Identity-only convenience used by the existing export path. */
    fun encode(identity: Identity, displayName: String, password: String = ""): String =
        encode(
            Bundle(
                identity = identity,
                displayName = displayName,
                createdAtEpochMs = System.currentTimeMillis(),
            ),
            password,
        )

    /**
     * Decodes a backup. A backup that was already restored is rejected with
     * [AlreadyRestoredException] before any of its data can be applied.
     */
    fun decode(code: String, password: String = ""): Result<Bundle> = runCatching {
        val json = decryptJson(code, password)
        if (json.optBoolean(RESTORED_FLAG, false)) {
            throw AlreadyRestoredException()
        }
        parseBundle(json)
    }

    /**
     * Marks a backup as already restored and returns the re-encrypted file
     * contents. The marker lives inside the password-protected payload and is
     * sealed with the same password as the original backup.
     */
    fun markRestored(code: String, password: String = ""): String {
        val payload = decryptJson(code, password)
        payload.put(RESTORED_FLAG, true)
        payload.put(RESTORED_AT, System.currentTimeMillis())
        return seal(payload, password)
    }

    @Suppress("unused")
    fun isAlreadyRestored(code: String, password: String = ""): Boolean = runCatching {
        decryptJson(code, password).optBoolean(RESTORED_FLAG, false)
    }.getOrDefault(false)

    private fun parseBundle(json: JSONObject): Bundle {
        val identityKeys = listOf("sk", "pk", "ssk", "spk")
        val identity = if (identityKeys.any { json.has(it) }) {
            if (identityKeys.any { json.optString(it).isEmpty() }) {
                throw IllegalArgumentException("This backup's identity is incomplete")
            }
            val privateKey = unb64(json.getString("sk"))
            val publicKey = unb64(json.getString("pk"))
            val signingPrivate = unb64(json.getString("ssk"))
            val signingPublic = unb64(json.getString("spk"))
            val identityJson = JSONObject()
                .put("version", 1)
                .put("privateKey", Base64.encodeToString(privateKey, Base64.NO_WRAP))
                .put("publicKey", Base64.encodeToString(publicKey, Base64.NO_WRAP))
                .put("signingPrivateKey", Base64.encodeToString(signingPrivate, Base64.NO_WRAP))
                .put("signingPublicKey", Base64.encodeToString(signingPublic, Base64.NO_WRAP))
            val previousArray = json.optJSONArray("previousKeys")
            if (previousArray != null) {
                val full = JSONArray()
                for (index in 0 until previousArray.length()) {
                    val item = previousArray.getJSONObject(index)
                    full.put(
                        JSONObject()
                            .put("privateKey", std(unb64(item.getString("sk"))))
                            .put("publicKey", std(unb64(item.getString("pk"))))
                            .put(
                                "signingPrivateKey",
                                std(unb64(item.getString("ssk"))),
                            )
                            .put(
                                "signingPublicKey",
                                std(unb64(item.getString("spk"))),
                            ),
                    )
                }
                identityJson.put("previousKeys", full)
            } else {
                // Older backups kept only retired Noise private keys.
                val legacy = json.optJSONArray("previousPrivateKeys")
                if (legacy != null) {
                    val converted = JSONArray()
                    for (index in 0 until legacy.length()) {
                        converted.put(std(unb64(legacy.getString(index))))
                    }
                    identityJson.put("previousPrivateKeys", converted)
                }
            }
            val restored = Identity.fromJson(identityJson)
            if (!restored.publicKey.contentEquals(publicKey)) {
                throw IllegalArgumentException("The backup's key pair is inconsistent")
            }
            restored
        } else {
            null
        }
        return Bundle(
            identity = identity,
            displayName = json.optString("name"),
            contacts = json.optJSONArray("contacts"),
            settings = json.optJSONObject("settings"),
            appSettings = json.optJSONObject("appSettings"),
            createdAtEpochMs = json.optLong("createdAt", 0L),
        )
    }

    private fun seal(payload: JSONObject, password: String): String {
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

    private fun decryptJson(code: String, password: String): JSONObject {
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
            else -> throw IllegalArgumentException("That is not a Mithaq backup")
        }
        return runCatching { JSONObject(String(body, Charsets.UTF_8)) }.getOrElse {
            throw IllegalArgumentException("This backup is damaged or incomplete", it)
        }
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

    private fun std(bytes: ByteArray): String =
        Base64.encodeToString(bytes, Base64.NO_WRAP)
}
