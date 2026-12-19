package com.iamfaizankhalid.mithaq.core.rendezvous

import com.iamfaizankhalid.mithaq.core.util.B64 as Base64
import com.iamfaizankhalid.mithaq.core.identity.ContactId
import org.json.JSONObject

/**
 * A rendezvous ticket carries two things: iroh's dial address for the device
 * and the Mithaq identity that will be proven by the Noise handshake. The
 * rendezvous server only ever sees an opaque string.
 */
data class PairingTicket(
    val raw: String,
    val contactId: String,
    val publicKey: ByteArray,
    val displayName: String,
    val deviceKind: String = "",
    /** Ed25519 key that verifies signed identity moves from this contact. */
    val signingKey: ByteArray? = null,
) {
    companion object {
        fun parse(raw: String): PairingTicket? {
            val json = runCatching { JSONObject(raw.trim()) }.getOrNull() ?: return null
            val contactId = json.optString("cid").takeIf { it.isNotEmpty() } ?: return null
            val encodedKey = json.optString("pk").takeIf { it.isNotEmpty() } ?: return null
            val key = runCatching { Base64.decode(encodedKey, Base64.NO_WRAP) }.getOrNull()
                ?: return null
            if (key.size != 32) return null
            if (ContactId.fromPublicKey(key) != contactId) return null
            val signingKey = json.optString("sign")
                .takeIf { it.isNotEmpty() }
                ?.let { runCatching { Base64.decode(it, Base64.NO_WRAP) }.getOrNull() }
                ?.takeIf { it.size == 32 }
            val name = json.optString("name").trim().take(64).ifBlank { "Mithaq peer" }
            return PairingTicket(
                raw.trim(),
                contactId,
                key,
                name,
                json.optString("kind"),
                signingKey,
            )
        }
    }
}
