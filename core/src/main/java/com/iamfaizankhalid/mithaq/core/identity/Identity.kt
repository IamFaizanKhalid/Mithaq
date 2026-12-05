package com.iamfaizankhalid.mithaq.core.identity

import android.content.Context
import android.util.Base64
import com.iamfaizankhalid.mithaq.core.util.Base32
import com.iamfaizankhalid.mithaq.core.util.randomBytes
import com.iamfaizankhalid.mithaq.core.util.sha256
import com.southernstorm.noise.crypto.Curve25519
import org.json.JSONObject
import java.io.File

/** Stable Mithaq identity: one long-lived X25519 key pair per installation. */
class Identity private constructor(
    val privateKey: ByteArray,
    val publicKey: ByteArray,
) {
    val contactId: String = ContactId.fromPublicKey(publicKey)

    fun identityKeyBase64(): String = Base64.encodeToString(publicKey, Base64.NO_WRAP)

    fun destroy() {
        privateKey.fill(0)
    }

    companion object {
        private const val FILE_NAME = "identity.json"

        fun loadOrCreate(context: Context): Identity {
            val file = File(context.filesDir, FILE_NAME)
            if (file.exists()) {
                runCatching { return read(file) }
                // A corrupt identity file is fatal for a stable identity. Move it
                // aside so it can be inspected rather than silently overwriting it.
                file.renameTo(File(file.parentFile, "identity.corrupt.${System.currentTimeMillis()}.json"))
            }
            return generate().also { write(file, it) }
        }

        private fun generate(): Identity {
            val privateKey = randomBytes(32)
            val publicKey = ByteArray(32)
            Curve25519.eval(publicKey, 0, privateKey, null)
            return Identity(privateKey, publicKey)
        }

        /** Replaces the on-disk identity. The running engine must be restarted. */
        fun persist(context: Context, identity: Identity) {
            write(File(context.filesDir, FILE_NAME), identity)
        }

        fun fromPrivateKey(privateKey: ByteArray): Identity {
            require(privateKey.size == 32) { "X25519 private key must be 32 bytes" }
            val publicKey = ByteArray(32)
            Curve25519.eval(publicKey, 0, privateKey, null)
            return Identity(privateKey.copyOf(), publicKey)
        }

        private fun read(file: File): Identity {
            val json = JSONObject(file.readText())
            val privateKey = Base64.decode(json.getString("privateKey"), Base64.NO_WRAP)
            val publicKey = Base64.decode(json.getString("publicKey"), Base64.NO_WRAP)
            require(privateKey.size == 32) { "identity private key is not 32 bytes" }
            require(publicKey.size == 32) { "identity public key is not 32 bytes" }
            val derived = fromPrivateKey(privateKey)
            check(derived.publicKey.contentEquals(publicKey)) { "identity key pair is inconsistent" }
            return Identity(privateKey, publicKey)
        }

        private fun write(file: File, identity: Identity) {
            val json = JSONObject()
                .put("version", 1)
                .put("privateKey", Base64.encodeToString(identity.privateKey, Base64.NO_WRAP))
                .put("publicKey", Base64.encodeToString(identity.publicKey, Base64.NO_WRAP))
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
