package com.iamfaizankhalid.mithaq.core.identity

import android.content.Context
import com.iamfaizankhalid.mithaq.core.util.B64 as Base64
import com.iamfaizankhalid.mithaq.core.util.Base32
import com.iamfaizankhalid.mithaq.core.util.randomBytes
import com.iamfaizankhalid.mithaq.core.util.sha256
import com.southernstorm.noise.crypto.Curve25519
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * One complete identity key pair: X25519 for Noise and Ed25519 for signing.
 */
data class IdentityKeyPair(
    val privateKey: ByteArray,
    val publicKey: ByteArray,
    val signingPrivateKey: ByteArray,
    val signingPublicKey: ByteArray,
) {
    val contactId: String = ContactId.fromPublicKey(publicKey)

    fun copyOf(): IdentityKeyPair = IdentityKeyPair(
        privateKey = privateKey.copyOf(),
        publicKey = publicKey.copyOf(),
        signingPrivateKey = signingPrivateKey.copyOf(),
        signingPublicKey = signingPublicKey.copyOf(),
    )

    fun destroy() {
        privateKey.fill(0)
        signingPrivateKey.fill(0)
    }

    fun toJson(): JSONObject = JSONObject()
        .put("privateKey", Base64.encodeToString(privateKey, Base64.NO_WRAP))
        .put("publicKey", Base64.encodeToString(publicKey, Base64.NO_WRAP))
        .put("signingPrivateKey", Base64.encodeToString(signingPrivateKey, Base64.NO_WRAP))
        .put("signingPublicKey", Base64.encodeToString(signingPublicKey, Base64.NO_WRAP))

    companion object {
        fun fromJson(json: JSONObject): IdentityKeyPair {
            val privateKey = Base64.decode(json.getString("privateKey"), Base64.NO_WRAP)
            require(privateKey.size == 32) { "identity private key is not 32 bytes" }
            val publicKey = Base64.decode(json.getString("publicKey"), Base64.NO_WRAP)
            require(publicKey.size == 32) { "identity public key is not 32 bytes" }
            val signingPrivateKey = Base64.decode(
                json.getString("signingPrivateKey"),
                Base64.NO_WRAP,
            )
            require(signingPrivateKey.size == 32) { "identity signing key is not 32 bytes" }
            val signingPublicKey = Base64.decode(
                json.getString("signingPublicKey"),
                Base64.NO_WRAP,
            )
            require(signingPublicKey.size == 32) { "identity signing public key is not 32 bytes" }
            val derivedPublic = ByteArray(32)
            Curve25519.eval(derivedPublic, 0, privateKey, null)
            check(derivedPublic.contentEquals(publicKey)) { "identity key pair is inconsistent" }
            val derivedSigning = Ed25519.publicKey(signingPrivateKey)
            check(derivedSigning.contentEquals(signingPublicKey)) {
                "identity signing key pair is inconsistent"
            }
            return IdentityKeyPair(
                privateKey = privateKey,
                publicKey = publicKey,
                signingPrivateKey = signingPrivateKey,
                signingPublicKey = signingPublicKey,
            )
        }
    }
}

/**
 * Stable Mithaq identity: one X25519 key pair for Noise and one Ed25519 key
 * pair for signing. Only one device is active per identity at a time;
 * restoring a backup creates a fresh key pair and keeps the backed-up key
 * pairs so contacts that have not learned the new key yet can still be
 * reached with the key they already know.
 */
class Identity private constructor(
    val privateKey: ByteArray,
    val publicKey: ByteArray,
    val signingPrivateKey: ByteArray,
    val signingPublicKey: ByteArray,
    /**
     * Full identity key pairs this identity retired through restores, oldest
     * first. Each entry is used to connect with the contact that last knew
     * that key and to sign endpoint records under that key until the contact
     * has been told about the current key.
     */
    val previousKeys: List<IdentityKeyPair> = emptyList(),
) {
    val contactId: String = ContactId.fromPublicKey(publicKey)

    private fun identityFor(pair: IdentityKeyPair): Identity = Identity(
        privateKey = pair.privateKey.copyOf(),
        publicKey = pair.publicKey.copyOf(),
        signingPrivateKey = pair.signingPrivateKey.copyOf(),
        signingPublicKey = pair.signingPublicKey.copyOf(),
    )

    /** A Noise identity using the key from before the most recent restore. */
    fun previousHandshakeIdentity(): Identity? =
        previousKeys.lastOrNull()?.let(::identityFor)

    /** Returns the key pair whose ContactID is [keyId], or null if unknown. */
    fun identityForKey(keyId: String?): Identity? {
        if (keyId.isNullOrBlank()) return null
        if (keyId == contactId) return this
        return previousKeys.firstOrNull { it.contactId == keyId }?.let(::identityFor)
    }

    /**
     * Picks the key pair a contact knows. New backups record the exact old
     * key per contact; a legacy contact waiting for sync without a recorded
     * key falls back to the immediate predecessor, then the current key.
     */
    fun handshakeIdentity(keyId: String?, awaitingMyRotation: Boolean = false): Identity {
        identityForKey(keyId)?.let { return it }
        if (awaitingMyRotation) return previousHandshakeIdentity() ?: this
        return this
    }

    /**
     * Current identity first, then every retired identity. Used when a peer
     * may still dial any earlier key.
     */
    fun handshakeIdentities(): List<Identity> =
        listOf(this) + previousKeys.asReversed().map(::identityFor)

    fun identityKeyBase64(): String = Base64.encodeToString(publicKey, Base64.NO_WRAP)

    fun signingKeyBase64(): String = Base64.encodeToString(signingPublicKey, Base64.NO_WRAP)

    fun toJson(): JSONObject = JSONObject()
        .put("version", FORMAT_VERSION)
        .put("privateKey", Base64.encodeToString(privateKey, Base64.NO_WRAP))
        .put("publicKey", Base64.encodeToString(publicKey, Base64.NO_WRAP))
        .put("signingPrivateKey", Base64.encodeToString(signingPrivateKey, Base64.NO_WRAP))
        .put("signingPublicKey", Base64.encodeToString(signingPublicKey, Base64.NO_WRAP))
        .put(
            "previousKeys",
            JSONArray().apply {
                previousKeys.forEach { put(it.toJson()) }
            },
        )

    fun destroy() {
        privateKey.fill(0)
        signingPrivateKey.fill(0)
        previousKeys.forEach { it.destroy() }
    }

    companion object {
        private const val FILE_NAME = "identity.json"
        private const val FORMAT_VERSION = 1

        fun loadOrCreate(context: Context): Identity {
            val file = File(context.filesDir, FILE_NAME)
            if (file.exists()) {
                runCatching {
                    val existing = read(file)
                    // Rewrite in the current format so older identity files
                    // are migrated to full previous key pairs.
                    write(file, existing)
                    return existing
                }
                // A corrupt identity file is fatal for a stable identity. Move it
                // aside so it can be inspected rather than silently overwriting it.
                file.renameTo(File(file.parentFile, "identity.corrupt.${System.currentTimeMillis()}.json"))
            }
            return generate().also { write(file, it) }
        }

        fun generate(): Identity {
            val privateKey = randomBytes(32)
            val publicKey = ByteArray(32)
            Curve25519.eval(publicKey, 0, privateKey, null)
            val signingPrivateKey = randomBytes(32)
            val signingPublicKey = Ed25519.publicKey(signingPrivateKey)
            return Identity(
                privateKey = privateKey,
                publicKey = publicKey,
                signingPrivateKey = signingPrivateKey,
                signingPublicKey = signingPublicKey,
            )
        }

        /**
         * Creates the new active identity after restoring [old]'s backup.
         * The new key pair is fresh; every backed-up key pair is kept so
         * contacts that last connected with any of them can be reached once
         * using that old key pair and told the new public key.
         */
        fun successorOf(old: Identity, alsoRetired: List<Identity> = emptyList()): Identity {
            val fresh = generate()
            val retired = ArrayList<IdentityKeyPair>()
            val seen = HashSet<String>()
            fun addPair(pair: IdentityKeyPair) {
                val id = ContactId.fromPublicKey(pair.publicKey)
                if (id == fresh.contactId) return
                if (!seen.add(id)) return
                retired += pair.copyOf()
            }
            old.previousKeys.forEach(::addPair)
            addPair(old.toKeyPair())
            // Contacts kept on the device (not replaced by the backup) may
            // know the live local key or one of its predecessors. Keep those
            // pairs too so they can still be reached once with their key.
            alsoRetired.forEach { other ->
                other.previousKeys.forEach(::addPair)
                addPair(other.toKeyPair())
            }
            return Identity(
                privateKey = fresh.privateKey,
                publicKey = fresh.publicKey,
                signingPrivateKey = fresh.signingPrivateKey,
                signingPublicKey = fresh.signingPublicKey,
                previousKeys = retired,
            )
        }

        private fun Identity.toKeyPair(): IdentityKeyPair = IdentityKeyPair(
            privateKey = privateKey.copyOf(),
            publicKey = publicKey.copyOf(),
            signingPrivateKey = signingPrivateKey.copyOf(),
            signingPublicKey = signingPublicKey.copyOf(),
        )

        /** Replaces the on-disk identity. The running engine must be restarted. */
        fun persist(context: Context, identity: Identity) {
            write(File(context.filesDir, FILE_NAME), identity)
        }

        fun fromPrivateKey(privateKey: ByteArray, signingPrivateKey: ByteArray): Identity {
            require(privateKey.size == 32) { "X25519 private key must be 32 bytes" }
            require(signingPrivateKey.size == 32) { "Ed25519 private key must be 32 bytes" }
            val publicKey = ByteArray(32)
            Curve25519.eval(publicKey, 0, privateKey, null)
            val signing = signingPrivateKey.copyOf(32)
            return Identity(
                privateKey = privateKey.copyOf(),
                publicKey = publicKey,
                signingPrivateKey = signing,
                signingPublicKey = Ed25519.publicKey(signing),
            )
        }

        fun fromKeys(
            privateKey: ByteArray,
            signingPrivateKey: ByteArray,
            previousKeys: List<IdentityKeyPair> = emptyList(),
        ): Identity = fromPrivateKey(privateKey, signingPrivateKey).let { base ->
            Identity(
                privateKey = base.privateKey,
                publicKey = base.publicKey,
                signingPrivateKey = base.signingPrivateKey,
                signingPublicKey = base.signingPublicKey,
                previousKeys = previousKeys.map { it.copyOf() },
            )
        }

        fun fromJson(json: JSONObject): Identity {
            require(json.optInt("version") == FORMAT_VERSION) {
                "unsupported identity format version"
            }
            val privateKey = Base64.decode(json.getString("privateKey"), Base64.NO_WRAP)
            require(privateKey.size == 32) { "identity private key is not 32 bytes" }
            val publicKey = Base64.decode(json.getString("publicKey"), Base64.NO_WRAP)
            require(publicKey.size == 32) { "identity public key is not 32 bytes" }
            val signingPrivateKey = Base64.decode(json.getString("signingPrivateKey"), Base64.NO_WRAP)
            require(signingPrivateKey.size == 32) { "identity signing key is not 32 bytes" }
            val signingPublicKey = Base64.decode(json.getString("signingPublicKey"), Base64.NO_WRAP)
            require(signingPublicKey.size == 32) { "identity signing public key is not 32 bytes" }
            val base = fromPrivateKey(privateKey, signingPrivateKey)
            check(base.publicKey.contentEquals(publicKey)) { "identity key pair is inconsistent" }
            check(base.signingPublicKey.contentEquals(signingPublicKey)) {
                "identity signing key pair is inconsistent"
            }
            val retired = ArrayList<IdentityKeyPair>()
            val fullArray = json.optJSONArray("previousKeys")
            if (fullArray != null) {
                for (index in 0 until fullArray.length()) {
                    retired += IdentityKeyPair.fromJson(fullArray.getJSONObject(index))
                }
            } else {
                // Legacy identity files stored only retired Noise private
                // keys. Pair each one with the current signing key so the
                // Noise handshake still works; future backups store full pairs.
                val retiredArray = json.optJSONArray("previousPrivateKeys")
                val legacyKeys = if (retiredArray != null) {
                    (0 until retiredArray.length()).map { index ->
                        Base64.decode(retiredArray.getString(index), Base64.NO_WRAP)
                    }
                } else {
                    json.optString("previousPrivateKey")
                        .takeIf { it.isNotEmpty() }
                        ?.let { listOf(Base64.decode(it, Base64.NO_WRAP)) }
                        .orEmpty()
                }
                legacyKeys.forEach { key ->
                    require(key.size == 32) { "previous identity key is not 32 bytes" }
                    val previousPublic = ByteArray(32)
                    Curve25519.eval(previousPublic, 0, key, null)
                    retired += IdentityKeyPair(
                        privateKey = key.copyOf(),
                        publicKey = previousPublic,
                        signingPrivateKey = base.signingPrivateKey.copyOf(),
                        signingPublicKey = base.signingPublicKey.copyOf(),
                    )
                }
            }
            val seenRetiredIds = HashSet<String>()
            retired.forEach { pair ->
                check(ContactId.fromPublicKey(pair.publicKey) != base.contactId) {
                    "previous identity key is still the active key"
                }
                check(seenRetiredIds.add(ContactId.fromPublicKey(pair.publicKey))) {
                    "previous identity key is listed twice"
                }
            }
            return Identity(
                privateKey = base.privateKey,
                publicKey = base.publicKey,
                signingPrivateKey = base.signingPrivateKey,
                signingPublicKey = base.signingPublicKey,
                previousKeys = retired.map { it.copyOf() },
            )
        }

        private fun read(file: File): Identity = fromJson(JSONObject(file.readText()))

        private fun write(file: File, identity: Identity) {
            val json = identity.toJson()
            val tmp = File(file.parentFile, "${file.name}.tmp")
            tmp.writeText(json.toString())
            tmp.setReadable(false, false)
            tmp.setReadable(true, true)
            tmp.setWritable(false, false)
            tmp.setWritable(true, true)
            if (!tmp.renameTo(file)) {
                file.delete()
                check(tmp.renameTo(file)) { "could not persist identity" }
            }
        }
    }
}

object ContactId {
    const val BYTE_LENGTH = 16

    fun fromPublicKey(publicKey: ByteArray): String {
        require(publicKey.size == 32) { "X25519 public key must be 32 bytes" }
        return Base32.encode(sha256(publicKey).copyOfRange(0, BYTE_LENGTH))
    }

    fun isWellFormed(value: String): Boolean =
        value.length == 26 && value.all { it in 'A'..'Z' || it in '2'..'7' }
}
