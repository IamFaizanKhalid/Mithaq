package com.iamfaizankhalid.mithaq.core.contacts

import android.content.Context
import android.util.Base64
import com.iamfaizankhalid.mithaq.core.identity.ContactId
import com.iamfaizankhalid.mithaq.core.util.sha256
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

data class Endpoint(val host: String, val port: Int) {
    fun label(): String = "$host:$port"
}

data class Contact(
    val contactId: String,
    val displayName: String,
    val publicKey: ByteArray,
    val addedAtEpochMs: Long,
    val lastEndpoint: Endpoint? = null,
    val blocked: Boolean = false,
    val lastConnectedAtEpochMs: Long = 0L,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("contactId", contactId)
        .put("displayName", displayName)
        .put("publicKey", Base64.encodeToString(publicKey, Base64.NO_WRAP))
        .put("addedAt", addedAtEpochMs)
        .put("blocked", blocked)
        .put("lastConnectedAt", lastConnectedAtEpochMs)
        .apply {
            lastEndpoint?.let {
                put("endpointHost", it.host)
                put("endpointPort", it.port)
            }
        }

    companion object {
        fun fromJson(json: JSONObject): Contact {
            val host = json.optString("endpointHost").takeIf { it.isNotEmpty() }
            val port = json.optInt("endpointPort", 0)
            return Contact(
                contactId = json.getString("contactId"),
                displayName = json.optString("displayName", "").ifEmpty { json.getString("contactId") },
                publicKey = Base64.decode(json.getString("publicKey"), Base64.NO_WRAP),
                addedAtEpochMs = json.optLong("addedAt", 0L),
                lastEndpoint = if (host != null && port > 0) Endpoint(host, port) else null,
                blocked = json.optBoolean("blocked", false),
                lastConnectedAtEpochMs = json.optLong("lastConnectedAt", 0L),
            )
        }
    }
}

/** Durable contact book. Contacts are keyed by the 16-byte Mithaq ContactID. */
class ContactStore(context: Context, private val onChange: () -> Unit = {}) {
    private val file = File(context.filesDir, "contacts.json")
    private val lock = Any()
    private val contacts = LinkedHashMap<String, Contact>()

    init {
        load()
    }

    private fun load() {
        if (!file.exists()) return
        runCatching {
            val array = JSONArray(file.readText())
            for (i in 0 until array.length()) {
                val contact = Contact.fromJson(array.getJSONObject(i))
                contacts[contact.contactId] = contact
            }
        }
    }

    fun all(): List<Contact> = synchronized(lock) { contacts.values.toList() }

    fun get(contactId: String): Contact? = synchronized(lock) { contacts[contactId] }

    fun upsert(contact: Contact) {
        synchronized(lock) {
            contacts[contact.contactId] = contact
            persist()
        }
        onChange()
    }

    fun remove(contactId: String) {
        synchronized(lock) {
            contacts.remove(contactId)
            persist()
        }
        onChange()
    }

    fun updateEndpoint(contactId: String, endpoint: Endpoint) {
        synchronized(lock) {
            val existing = contacts[contactId] ?: return
            if (existing.lastEndpoint == endpoint) return
            contacts[contactId] = existing.copy(lastEndpoint = endpoint)
            persist()
        }
        onChange()
    }

    fun markConnected(contactId: String) {
        synchronized(lock) {
            val existing = contacts[contactId] ?: return
            contacts[contactId] = existing.copy(lastConnectedAtEpochMs = System.currentTimeMillis())
            persist()
        }
        onChange()
    }

    fun setBlocked(contactId: String, blocked: Boolean) {
        synchronized(lock) {
            val existing = contacts[contactId] ?: return
            contacts[contactId] = existing.copy(blocked = blocked)
            persist()
        }
        onChange()
    }

    private fun persist() {
        val array = JSONArray()
        contacts.values.forEach { array.put(it.toJson()) }
        val tmp = File(file.parentFile, "${file.name}.tmp")
        tmp.writeText(array.toString())
        if (!tmp.renameTo(file)) {
            file.delete()
            tmp.renameTo(file)
        }
    }

    /** Adds a contact only if the key matches its claimed ContactID. */
    fun addFromInvite(invite: InviteCode.Parsed): AddContactResult =
        add(invite.contactId, invite.displayName, invite.publicKey, null)

    /**
     * Adds (or updates) a contact whose key was learned from a nearby discovery
     * card. The caller must have validated the key against the contact ID.
     */
    fun add(
        contactId: String,
        displayName: String,
        publicKey: ByteArray,
        endpoint: Endpoint?,
    ): AddContactResult {
        val derived = ContactId.fromPublicKey(publicKey)
        if (derived != contactId) return AddContactResult.Invalid("contact id does not match key")
        val result = synchronized(lock) {
            val existing = contacts[contactId]
            if (existing != null) {
                if (!existing.publicKey.contentEquals(publicKey)) {
                    AddContactResult.Invalid("contact id already exists with a different key")
                } else {
                    val updated = existing.copy(
                        displayName = displayName.ifBlank { existing.displayName },
                        lastEndpoint = endpoint ?: existing.lastEndpoint,
                    )
                    contacts[contactId] = updated
                    persist()
                    AddContactResult.AlreadyExists(updated)
                }
            } else {
                val contact = Contact(
                    contactId = contactId,
                    displayName = displayName.ifBlank { contactId },
                    publicKey = publicKey,
                    addedAtEpochMs = System.currentTimeMillis(),
                    lastEndpoint = endpoint,
                )
                contacts[contact.contactId] = contact
                persist()
                AddContactResult.Added(contact)
            }
        }
        onChange()
        return result
    }

    fun safetyFingerprint(contactId: String): String? {
        val contact = get(contactId) ?: return null
        return sha256(contact.publicKey).take(8).joinToString("") { "%02x".format(it) }
    }
}

sealed interface AddContactResult {
    data class Added(val contact: Contact) : AddContactResult
    data class AlreadyExists(val contact: Contact) : AddContactResult
    data class Invalid(val reason: String) : AddContactResult
}

object InviteCode {
    private const val PREFIX = "MTHQ1."

    data class Parsed(
        val contactId: String,
        val displayName: String,
        val publicKey: ByteArray,
    )

    fun create(contactId: String, displayName: String, publicKey: ByteArray): String {
        val json = JSONObject()
            .put("v", 1)
            .put("id", contactId)
            .put("name", displayName)
            .put("key", Base64.encodeToString(publicKey, Base64.NO_WRAP))
        return PREFIX + Base64.encodeToString(
            json.toString().toByteArray(Charsets.UTF_8),
            Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING,
        )
    }

    fun parse(code: String): Parsed {
        val trimmed = code.trim()
        require(trimmed.startsWith(PREFIX)) { "not a Mithaq invite code" }
        val raw = Base64.decode(
            trimmed.removePrefix(PREFIX),
            Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING,
        )
        val json = JSONObject(raw.toString(Charsets.UTF_8))
        require(json.optInt("v", 0) == 1) { "unsupported invite version" }
        val contactId = json.getString("id")
        require(ContactId.isWellFormed(contactId)) { "invalid contact id" }
        val publicKey = Base64.decode(json.getString("key"), Base64.NO_WRAP)
        require(publicKey.size == 32) { "invalid public key" }
        return Parsed(
            contactId = contactId,
            displayName = json.optString("name", ""),
            publicKey = publicKey,
        )
    }
}

class ProfileStore(context: Context) {
    private val prefs = context.getSharedPreferences("mithaq_profile", Context.MODE_PRIVATE)

    var displayName: String
        get() = prefs.getString("displayName", "") ?: ""
        set(value) {
            prefs.edit().putString("displayName", value.trim().take(40)).apply()
        }
}
