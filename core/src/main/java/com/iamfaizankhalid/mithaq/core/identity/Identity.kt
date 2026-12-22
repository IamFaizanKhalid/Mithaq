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
 * Stable Mithaq identity: one X25519 key pair for Noise and one Ed25519 key
 * pair for signing identity moves. Only one device is active per identity at
 * a time; restoring a backup creates a successor key pair and keeps the
 * backed-up key pair solely to sign the move away from it.
 */
class Identity private constructor(
    val privateKey: ByteArray,
    val publicKey: ByteArray,
    val signingPrivateKey: ByteArray,
    val signingPublicKey: ByteArray,
    val seq: Long = 0L,
    /** Moves from earlier keys to this one, oldest first. */
    val rotationChain: List<KeyRotation> = emptyList(),
    /**
     * Noise private keys this identity retired through restores, oldest
     * first. Each entry is used for the first handshake after a restore or
     * for looking up a contact that still saved that older key. Keys are kept
     * across repeated restores so a contact stuck on any ancestor can still
     * reach this device on any network. Never used again after that contact
     * acknowledges the current key.
     */
    val previousPrivateKeys: List<ByteArray> = emptyList(),
) {
    val contactId: String = ContactId.fromPublicKey(publicKey)

    /** The key immediately before the current one, if any. */
    val previousPrivateKey: ByteArray? get() = previousPrivateKeys.lastOrNull()

    /** The contact id contacts knew before this identity replaced it. */
    val previousContactId: String? get() = rotationChain.lastOrNull()?.from

    /** Retired keys this identity moved away from. Never deleted. */
    val previousKeys: List<KeyRotation> get() = rotationChain

    private fun noiseIdentity(privateKey: ByteArray): Identity {
        val public = ByteArray(32)
        Curve25519.eval(public, 0, privateKey, null)
        return Identity(
            privateKey = privateKey.copyOf(),
            publicKey = public,
            signingPrivateKey = signingPrivateKey.copyOf(),
            signingPublicKey = signingPublicKey.copyOf(),
            seq = seq,
            rotationChain = rotationChain,
        )
    }

    /**
     * A Noise identity using the key from before the restore. The signing key
     * stays the current one so the handshake payload carries the signed move.
     */
    fun previousHandshakeIdentity(): Identity? {
        val key = previousPrivateKey ?: return null
        return noiseIdentity(key)
    }

    /**
     * Current identity first, then every retired Noise identity. Used when a
     * contact may still know any earlier key, for example before it has
     * acknowledged our signed move.
     */
    fun handshakeIdentities(): List<Identity> =
        listOf(this) + previousPrivateKeys.asReversed().map(::noiseIdentity)

    fun identityKeyBase64(): String = Base64.encodeToString(publicKey, Base64.NO_WRAP)

    fun signingKeyBase64(): String = Base64.encodeToString(signingPublicKey, Base64.NO_WRAP)

    fun toJson(): JSONObject = JSONObject()
        .put("version", FORMAT_VERSION)
        .put("privateKey", Base64.encodeToString(privateKey, Base64.NO_WRAP))
        .put("publicKey", Base64.encodeToString(publicKey, Base64.NO_WRAP))
        .put("signingPrivateKey", Base64.encodeToString(signingPrivateKey, Base64.NO_WRAP))
        .put("signingPublicKey", Base64.encodeToString(signingPublicKey, Base64.NO_WRAP))
        .put("seq", seq)
        .put("rotationChain", JSONArray().apply { rotationChain.forEach { put(it.toJson()) } })
        .put(
            "previousPrivateKeys",
            JSONArray().apply {
                previousPrivateKeys.forEach { put(Base64.encodeToString(it, Base64.NO_WRAP)) }
            },
        )

    fun destroy() {
        privateKey.fill(0)
        signingPrivateKey.fill(0)
        previousPrivateKeys.forEach { it.fill(0) }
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
                    // without a signing key persist their derived signing key.
                    write(file, existing)
                    return existing
                }
                // A corrupt identity file is fatal for a stable identity. Move it
                // aside so it can be inspected rather than silently overwriting it.
                file.renameTo(File(file.parentFile, "identity.corrupt.${System.currentTimeMillis()}.json"))
            }
            return generate().also { write(file, it) }
        }

        fun generate(
            seq: Long = 0L,
            rotationChain: List<KeyRotation> = emptyList(),
        ): Identity {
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
                seq = seq,
                rotationChain = rotationChain,
            )
        }

        /**
         * Creates the new active identity after restoring [old]'s backup.
         * The new key pair is fresh; the backed-up Noise key is kept only so
         * existing contacts can be reached once with the key they already
         * know, and then learn the signed successor.
         */
        fun successorOf(old: Identity, issuedAt: Long = System.currentTimeMillis()): Identity {
            val fresh = generate(
                seq = old.seq + 1,
                rotationChain = old.rotationChain,
            )
            val record = KeyRotation.create(old, fresh, issuedAt)
            return Identity(
                privateKey = fresh.privateKey,
                publicKey = fresh.publicKey,
                signingPrivateKey = fresh.signingPrivateKey,
                signingPublicKey = fresh.signingPublicKey,
                seq = fresh.seq,
                rotationChain = old.rotationChain + record,
                previousPrivateKeys = old.previousPrivateKeys.map { it.copyOf() } +
                    old.privateKey.copyOf(),
            )
        }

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
            seq: Long = 0L,
            rotationChain: List<KeyRotation> = emptyList(),
        ): Identity = fromPrivateKey(privateKey, signingPrivateKey).let {
            Identity(
                privateKey = it.privateKey,
                publicKey = it.publicKey,
                signingPrivateKey = it.signingPrivateKey,
                signingPublicKey = it.signingPublicKey,
                seq = seq,
                rotationChain = rotationChain,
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
            val array = json.getJSONArray("rotationChain")
            val chain = (0 until array.length()).map { index ->
                val item = array.optJSONObject(index)
                    ?: throw IllegalArgumentException("identity rotation chain is invalid")
                KeyRotation.fromJson(item)
                    ?: throw IllegalArgumentException("identity rotation chain is invalid")
            }
            val seq = json.getLong("seq")
            check(seq == (chain.lastOrNull()?.seq ?: 0L)) { "identity sequence is inconsistent" }
            check(chain.lastOrNull()?.to?.let { it == base.contactId } != false) {
                "identity rotation chain does not end at the active key"
            }
            val retiredIds = (chain.map { it.from } + chain.map { it.to }).toSet()
            val retiredArray = json.optJSONArray("previousPrivateKeys")
            val retiredKeys = if (retiredArray != null) {
                (0 until retiredArray.length()).map { index ->
                    Base64.decode(retiredArray.getString(index), Base64.NO_WRAP)
                }
            } else {
                // Identity files written before multiple retired keys were
                // kept stored only the immediate predecessor key.
                json.optString("previousPrivateKey")
                    .takeIf { it.isNotEmpty() }
                    ?.let { listOf(Base64.decode(it, Base64.NO_WRAP)) }
                    .orEmpty()
            }
            val seenRetiredIds = HashSet<String>()
            retiredKeys.forEach { key ->
                require(key.size == 32) { "previous identity key is not 32 bytes" }
                val previousPublic = ByteArray(32)
                Curve25519.eval(previousPublic, 0, key, null)
                val retiredId = ContactId.fromPublicKey(previousPublic)
                check(retiredId != base.contactId) {
                    "previous identity key is still the active key"
                }
                check(retiredId in retiredIds) {
                    "previous identity key does not match the rotation chain"
                }
                check(seenRetiredIds.add(retiredId)) {
                    "previous identity key is listed twice"
                }
            }
            if (retiredKeys.isNotEmpty()) {
                val lastRetiredPublic = ByteArray(32)
                Curve25519.eval(lastRetiredPublic, 0, retiredKeys.last(), null)
                check(chain.lastOrNull()?.from == ContactId.fromPublicKey(lastRetiredPublic)) {
                    "previous identity key does not match the rotation chain"
                }
            }
            return Identity(
                privateKey = base.privateKey,
                publicKey = base.publicKey,
                signingPrivateKey = base.signingPrivateKey,
                signingPublicKey = base.signingPublicKey,
                seq = seq,
                rotationChain = chain,
                previousPrivateKeys = retiredKeys,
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

internal fun KeyRotation.toJson(): JSONObject = JSONObject()
    .put("from", from)
    .put("to", to)
    .put("toPublicKey", Base64.encodeToString(toPublicKey, Base64.NO_WRAP))
    .put("toSigningKey", Base64.encodeToString(toSigningKey, Base64.NO_WRAP))
    .put("seq", seq)
    .put("issuedAt", issuedAt)
    .put("signature", Base64.encodeToString(signature, Base64.NO_WRAP))

object ContactId {
    const val BYTE_LENGTH = 16

    fun fromPublicKey(publicKey: ByteArray): String {
        require(publicKey.size == 32) { "X25519 public key must be 32 bytes" }
        return Base32.encode(sha256(publicKey).copyOfRange(0, BYTE_LENGTH))
    }

    fun isWellFormed(value: String): Boolean =
        value.length == 26 && value.all { it in 'A'..'Z' || it in '2'..'7' }
}
