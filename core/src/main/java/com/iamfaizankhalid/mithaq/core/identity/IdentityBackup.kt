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
 *  - identity keys (X25519 pair and display name),
 *  - contacts (portable address-book entries, never runtime endpoint state),
 *  - settings (Mithaq-owned settings and per-app policy),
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
     * signs the move to a fresh successor identity.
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
            payload.put("seq", identity.seq)
            payload.put(
                "rotationChain",
                JSONArray().apply { identity.rotationChain.forEach { put(it.toJson()) } },
            )
            if (identity.previousPrivateKeys.isNotEmpty()) {
                payload.put(
                    "previousPrivateKeys",
                    JSONArray().apply {
                        identity.previousPrivateKeys.forEach {
                            put(b64(it))
                        }
                    },
                )
            }
        }
        bundle.contacts?.let { payload.put("contacts", it) }
        bundle.settings?.let { payload.put("settings", it) }
        bundle.appSettings?.let { payload.put("appSettings", it) }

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

    fun decode(code: String, password: String = ""): Result<Bundle> = runCatching {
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
        val json = JSONObject(String(body, Charsets.UTF_8))

        val identityKeys = listOf("sk", "pk", "ssk", "spk")
        val identity = if (identityKeys.any { json.has(it) }) {
            if (identityKeys.any { json.optString(it).isEmpty() }) {
                throw IllegalArgumentException("This backup's identity is incomplete")
            }
            val privateKey = unb64(json.getString("sk"))
            val publicKey = unb64(json.getString("pk"))
            val signingPrivate = unb64(json.getString("ssk"))
            val signingPublic = unb64(json.getString("spk"))
            val retiredJson = JSONArray()
            json.optJSONArray("previousPrivateKeys")?.let { array ->
                for (index in 0 until array.length()) {
                    retiredJson.put(
                        Base64.encodeToString(unb64(array.getString(index)), Base64.NO_WRAP),
                    )
                }
            }
            // Identity JSON stores keys with standard Base64; the backup
            // envelope uses URL-safe unpadded Base64, so re-encode here.
            val restored = Identity.fromJson(
                JSONObject()
                    .put("version", 1)
                    .put("privateKey", Base64.encodeToString(privateKey, Base64.NO_WRAP))
                    .put("publicKey", Base64.encodeToString(publicKey, Base64.NO_WRAP))
                    .put(
                        "signingPrivateKey",
                        Base64.encodeToString(signingPrivate, Base64.NO_WRAP),
                    )
                    .put(
                        "signingPublicKey",
                        Base64.encodeToString(signingPublic, Base64.NO_WRAP),
                    )
                    .put("seq", json.optLong("seq", 0L))
                    .put(
                        "rotationChain",
                        json.optJSONArray("rotationChain") ?: JSONArray(),
                    )
                    .put("previousPrivateKeys", retiredJson),
            )
            if (!restored.publicKey.contentEquals(publicKey)) {
                throw IllegalArgumentException("The backup's key pair is inconsistent")
            }
            restored
        } else {
            null
        }

        Bundle(
            identity = identity,
            displayName = json.optString("name"),
            contacts = json.optJSONArray("contacts"),
            settings = json.optJSONObject("settings"),
            appSettings = json.optJSONObject("appSettings"),
            createdAtEpochMs = json.optLong("createdAt", 0L),
        )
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
