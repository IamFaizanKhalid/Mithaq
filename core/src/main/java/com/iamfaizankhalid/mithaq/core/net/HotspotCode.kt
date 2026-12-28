package com.iamfaizankhalid.mithaq.core.net

import com.iamfaizankhalid.mithaq.core.identity.ContactId
import com.iamfaizankhalid.mithaq.core.util.B64 as Base64
import org.json.JSONObject

/**
 * A QR-sized invitation to join this device's local hotspot. It carries the
 * hotspot credentials and the usual identity fields, so scanning it both joins
 * the network and starts the normal contact request.
 */
data class HotspotInvite(
    val ssid: String,
    val password: String?,
    val host: String,
    val port: Int,
    val contactId: String,
    val publicKey: ByteArray,
    val displayName: String,
    val deviceKind: String,
    val signingKey: ByteArray? = null,
)

object HotspotCode {
    const val PREFIX = "MTHQ-HOTSPOT-1:"

    fun encode(invite: HotspotInvite): String = PREFIX + JSONObject()
        .put("ssid", invite.ssid)
        .apply { invite.password?.let { put("pass", it) } }
        .put("host", invite.host)
        .put("port", invite.port)
        .put("cid", invite.contactId)
        .put("pk", Base64.encodeToString(invite.publicKey, Base64.NO_WRAP))
        .apply {
            invite.signingKey?.takeIf { it.size == 32 }?.let {
                put("sign", Base64.encodeToString(it, Base64.NO_WRAP))
            }
        }
        .put("name", invite.displayName)
        .put("kind", invite.deviceKind)
        .toString()

    fun isHotspotCode(text: String): Boolean = text.trim().startsWith(PREFIX)

    fun parse(text: String): HotspotInvite? {
        val trimmed = text.trim()
        if (!trimmed.startsWith(PREFIX)) return null
        val json = runCatching { JSONObject(trimmed.removePrefix(PREFIX)) }.getOrNull()
            ?: return null
        val ssid = json.optString("ssid").takeIf { it.isNotBlank() } ?: return null
        val contactId = json.optString("cid").takeIf { it.isNotBlank() } ?: return null
        val key = runCatching { Base64.decode(json.optString("pk"), Base64.NO_WRAP) }
            .getOrNull() ?: return null
        if (key.size != 32) return null
        if (ContactId.fromPublicKey(key) != contactId) return null
        return HotspotInvite(
            ssid = ssid,
            password = json.optString("pass").takeIf { it.isNotBlank() },
            host = json.optString("host"),
            port = json.optInt("port", 0),
            contactId = contactId,
            publicKey = key,
            displayName = json.optString("name", contactId),
            deviceKind = json.optString("kind"),
            signingKey = json.optString("sign")
                .takeIf { it.isNotEmpty() }
                ?.let { runCatching { Base64.decode(it, Base64.NO_WRAP) }.getOrNull() }
                ?.takeIf { it.size == 32 },
        )
    }
}
