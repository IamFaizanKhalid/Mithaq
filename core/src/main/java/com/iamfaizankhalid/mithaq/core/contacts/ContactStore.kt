package com.iamfaizankhalid.mithaq.core.contacts

import android.content.Context
import android.util.Base64
import com.iamfaizankhalid.mithaq.core.identity.ContactId
import com.iamfaizankhalid.mithaq.core.net.isGlobalIpv6Host
import com.iamfaizankhalid.mithaq.core.util.sha256
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

data class Endpoint(val host: String, val port: Int) {
    fun label(): String = if (host.contains(':')) "[$host]:$port" else "$host:$port"
}

data class Contact(
    val contactId: String,
    val displayName: String,
    val publicKey: ByteArray,
    val addedAtEpochMs: Long,
    val lastEndpoint: Endpoint? = null,
    val blocked: Boolean = false,
    val lastConnectedAtEpochMs: Long = 0L,
    val approved: Boolean = true,
    val pendingIncoming: Boolean = false,
    val pendingOutgoing: Boolean = false,
    /** The peer declined our request; ask again later without a block. */
    val rejected: Boolean = false,
    /**
     * The user asked to connect again and the request has not reached the
     * peer yet. Retried over whichever path becomes available.
     */
    val requestQueued: Boolean = false,
    /** True after the peer removed this device from its own contact book. */
    val removedByPeer: Boolean = false,
    val requestEndpoint: Endpoint? = null,
    val requestTransport: String? = null,
    val requestedAtEpochMs: Long = 0L,
    /**
     * Which attempt at an outgoing request this is. A fresh "Request again"
     * bumps it so the peer can tell the new request apart from retries of the
     * attempt it already declined.
     */
    val requestAttempt: Long = 0L,
    val irohTicket: String? = null,
    val remoteApps: List<String> = emptyList(),
    val alias: String = "",
    val phoneContactId: Long = 0L,
    val phoneContactName: String = "",
    val avatarPath: String = "",
    /** "app" when set inside Mithaq, "phone" when imported from Contacts. */
    val avatarOrigin: String = "",
    /** Hash of the Mithaq image at the last successful phone sync. */
    val avatarSyncedHash: String = "",
    /** Hash of the phone photo at the last successful phone sync. */
    val avatarPhoneHash: String = "",
    /** True only while the phone photo is one Mithaq wrote. */
    val phonePhotoSetByUs: Boolean = false,
    /** Coarse device class advertised by the peer: phone, tablet, TV, ... */
    val deviceKind: String = "",
    /** Local person this device belongs to. Never shared with the peer. */
    val personId: String = "",
    /** Local person name shown in the contacts list. */
    val personName: String = "",
) {
    fun toJson(): JSONObject = JSONObject()
        .put("contactId", contactId)
        .put("displayName", displayName)
        .put("publicKey", Base64.encodeToString(publicKey, Base64.NO_WRAP))
        .put("addedAt", addedAtEpochMs)
        .put("blocked", blocked)
        .put("lastConnectedAt", lastConnectedAtEpochMs)
        .put("approved", approved)
        .put("pendingIncoming", pendingIncoming)
        .put("pendingOutgoing", pendingOutgoing)
        .put("rejected", rejected)
        .put("requestQueued", requestQueued)
        .put("removedByPeer", removedByPeer)
        .put("requestedAt", requestedAtEpochMs)
        .put("requestAttempt", requestAttempt)
        .put("remoteApps", JSONArray(remoteApps))
        .put("alias", alias)
        .put("phoneContactId", phoneContactId)
        .put("phoneContactName", phoneContactName)
        .put("avatarPath", avatarPath)
        .put("avatarOrigin", avatarOrigin)
        .put("avatarSyncedHash", avatarSyncedHash)
        .put("avatarPhoneHash", avatarPhoneHash)
        .put("phonePhotoSetByUs", phonePhotoSetByUs)
        .put("deviceKind", deviceKind)
        .put("personId", personId)
        .put("personName", personName)
        .apply {
            irohTicket?.let { put("iroh", it) }
            lastEndpoint?.let {
                put("endpointHost", it.host)
                put("endpointPort", it.port)
            }
            requestEndpoint?.let {
                put("requestHost", it.host)
                put("requestPort", it.port)
            }
            requestTransport?.let { put("requestTransport", it) }
        }

    companion object {
        fun fromJson(json: JSONObject): Contact {
            val host = json.optString("endpointHost").takeIf { it.isNotEmpty() }
            val port = json.optInt("endpointPort", 0)
            val requestHost = json.optString("requestHost").takeIf { it.isNotEmpty() }
            val requestPort = json.optInt("requestPort", 0)
            return Contact(
                contactId = json.getString("contactId"),
                displayName = json.optString("displayName", "").ifEmpty { json.getString("contactId") },
                publicKey = Base64.decode(json.getString("publicKey"), Base64.NO_WRAP),
                addedAtEpochMs = json.optLong("addedAt", 0L),
                lastEndpoint = if (host != null && port > 0) Endpoint(host, port) else null,
                blocked = json.optBoolean("blocked", false),
                lastConnectedAtEpochMs = json.optLong("lastConnectedAt", 0L),
                approved = json.optBoolean("approved", true),
                pendingIncoming = json.optBoolean("pendingIncoming", false),
                pendingOutgoing = json.optBoolean("pendingOutgoing", false),
                rejected = json.optBoolean("rejected", false),
                requestQueued = json.optBoolean("requestQueued", false),
                removedByPeer = json.optBoolean("removedByPeer", false),
                requestEndpoint = if (requestHost != null && requestPort > 0) {
                    Endpoint(requestHost, requestPort)
                } else {
                    null
                },
                requestTransport = json.optString("requestTransport").takeIf { it.isNotEmpty() },
                requestedAtEpochMs = json.optLong("requestedAt", 0L),
                requestAttempt = json.optLong("requestAttempt", 0L),
                irohTicket = json.optString("iroh").takeIf { it.isNotEmpty() },
                remoteApps = runCatching {
                    val array = json.optJSONArray("remoteApps") ?: JSONArray()
                    (0 until array.length()).mapNotNull { array.optString(it).takeIf(String::isNotEmpty) }
                }.getOrDefault(emptyList()),
                alias = json.optString("alias"),
                phoneContactId = json.optLong("phoneContactId", 0L),
                phoneContactName = json.optString("phoneContactName"),
                avatarPath = json.optString("avatarPath"),
                avatarOrigin = json.optString("avatarOrigin"),
                avatarSyncedHash = json.optString("avatarSyncedHash"),
                avatarPhoneHash = json.optString("avatarPhoneHash"),
                phonePhotoSetByUs = json.optBoolean("phonePhotoSetByUs", false),
                deviceKind = json.optString("deviceKind"),
                personId = json.optString("personId"),
                personName = json.optString("personName"),
            )
        }
    }
}

/** Durable contact book. Contacts are keyed by the 16-byte Mithaq ContactID. */
class ContactStore(context: Context, private val onChange: () -> Unit = {}) {
    private val file = File(context.filesDir, "contacts.json")
    private val removedFile = File(context.filesDir, "removed.json")
    private val lock = Any()
    private val contacts = LinkedHashMap<String, Contact>()

    /**
     * Contacts the user removed locally. A fresh request from one of them is
     * still shown, so the peer can ask to connect again instead of being
     * silently dropped; answering the request replaces the removal.
     */
    private val removed = LinkedHashSet<String>()

    init {
        load()
    }

    private fun load() {
        if (!file.exists()) return
        var migrated = false
        runCatching {
            val array = JSONArray(file.readText())
            for (i in 0 until array.length()) {
                val stored = Contact.fromJson(array.getJSONObject(i))
                val contact = normalizePerson(stored)
                if (contact != stored) migrated = true
                contacts[contact.contactId] = contact
            }
        }
        if (migrated) runCatching { persist() }
        runCatching {
            if (!removedFile.exists()) return@runCatching
            val array = JSONArray(removedFile.readText())
            for (i in 0 until array.length()) {
                removed += array.getString(i)
            }
        }
    }

    /**
     * Every device belongs to a local person. Older installs had no person
     * layer, so each device becomes its own person until the user merges them.
     */
    private fun normalizePerson(contact: Contact): Contact {
        val linked = contact.phoneContactId != 0L
        val fallbackName = contact.phoneContactName.ifBlank {
            contact.alias.ifBlank { contact.displayName }
        }
        val legacyName = contact.personName.isBlank() ||
            (contact.personId.isBlank() || contact.personId == contact.contactId) &&
            (contact.personName == contact.displayName || contact.personName == contact.alias)
        val personId = if (linked) {
            "phone:${contact.phoneContactId}"
        } else {
            contact.personId.ifBlank { contact.contactId }
        }
        val name = if (legacyName) fallbackName else contact.personName
        if (personId == contact.personId && name == contact.personName) return contact
        return contact.copy(personId = personId, personName = name)
    }

    fun isRemoved(contactId: String): Boolean = synchronized(lock) { contactId in removed }

    private fun rememberRemoved(contactId: String) {
        removed += contactId
        runCatching { removedFile.writeText(JSONArray(removed.toList()).toString()) }
    }

    private fun forgetRemoved(contactId: String) {
        if (removed.remove(contactId)) {
            runCatching { removedFile.writeText(JSONArray(removed.toList()).toString()) }
        }
    }

    fun all(): List<Contact> = synchronized(lock) { contacts.values.toList() }

    fun get(contactId: String): Contact? = synchronized(lock) { contacts[contactId] }

    fun upsert(contact: Contact) {
        val normalized = normalizePerson(contact)
        synchronized(lock) {
            contacts[normalized.contactId] = normalized
            persist()
        }
        onChange()
    }

    fun remove(contactId: String) {
        synchronized(lock) {
            contacts.remove(contactId)
            rememberRemoved(contactId)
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

    fun setAlias(contactId: String, alias: String) {
        synchronized(lock) {
            val existing = contacts[contactId] ?: return
            val cleaned = alias.trim().take(40)
            if (existing.alias == cleaned) return
            contacts[contactId] = existing.copy(alias = cleaned)
            persist()
        }
        onChange()
    }

    /** Records the device class a peer advertised, once it is known. */
    fun setDeviceKind(contactId: String, deviceKind: String) {
        val kind = deviceKind.trim()
        if (kind.isEmpty()) return
        synchronized(lock) {
            val existing = contacts[contactId] ?: return
            if (existing.deviceKind == kind) return
            contacts[contactId] = existing.copy(deviceKind = kind)
            persist()
        }
        onChange()
    }

    /** Renames a local person and every device that belongs to them. */
    fun setPersonName(personId: String, name: String) {
        val cleaned = name.trim().take(40)
        if (cleaned.isEmpty()) return
        var changed = false
        synchronized(lock) {
            contacts.entries.forEach { (contactId, contact) ->
                if (contact.personId == personId && contact.personName != cleaned) {
                    contacts[contactId] = contact.copy(personName = cleaned)
                    changed = true
                }
            }
            if (changed) persist()
        }
        if (changed) onChange()
    }

    /** Moves one device under another local person. */
    fun assignPerson(contactId: String, personId: String, personName: String = "") {
        val targetId = personId.trim()
        if (targetId.isEmpty()) return
        var changed = false
        synchronized(lock) {
            val existing = contacts[contactId] ?: return
            val targetName = personName.trim().ifBlank {
                contacts.values.firstOrNull { it.personId == targetId }?.personName.orEmpty()
            }.ifBlank { existing.personName }
            if (existing.personId == targetId && existing.personName == targetName) return
            contacts[contactId] = existing.copy(
                personId = targetId,
                personName = targetName,
            )
            changed = true
            persist()
        }
        if (changed) onChange()
    }

    fun setPhoneContact(contactId: String, phoneContactId: Long, phoneContactName: String) {
        synchronized(lock) {
            val existing = contacts[contactId] ?: return
            val name = phoneContactName.trim()
            if (existing.phoneContactId == phoneContactId && existing.phoneContactName == name) return
            // A phone contact is the local person. Every device that is linked
            // to the same phone contact collapses into that person.
            val personId = if (phoneContactId != 0L) "phone:$phoneContactId" else existing.personId
            val personName = name.ifBlank { existing.personName }
            contacts[contactId] = existing.copy(
                phoneContactId = phoneContactId,
                phoneContactName = name,
                personId = personId,
                personName = personName,
            )
            if (phoneContactId != 0L) {
                contacts.entries.forEach { (id, contact) ->
                    if (id != contactId && contact.phoneContactId == phoneContactId) {
                        contacts[id] = contact.copy(personId = personId, personName = personName)
                    }
                }
            }
            persist()
        }
        onChange()
    }

    /**
     * Person-owned data lives in [PersonStore]. When a device moves to a
     * different person, drop any legacy per-device copy so it cannot leak into
     * the new person.
     */
    fun clearPersonalMetadata(contactId: String) {
        synchronized(lock) {
            val existing = contacts[contactId] ?: return
            val cleared = existing.copy(
                phoneContactId = 0L,
                phoneContactName = "",
                avatarPath = "",
                avatarOrigin = "",
                avatarSyncedHash = "",
                avatarPhoneHash = "",
                phonePhotoSetByUs = false,
            )
            if (cleared == existing) return
            contacts[contactId] = cleared
            persist()
        }
        onChange()
    }

    fun setAvatar(contactId: String, path: String) {
        synchronized(lock) {
            val existing = contacts[contactId] ?: return
            if (existing.avatarPath == path && existing.avatarOrigin == "app") return
            contacts[contactId] = existing.copy(avatarPath = path, avatarOrigin = "app")
            persist()
        }
        onChange()
    }

    /** Clears the Mithaq avatar and stops the phone photo being re-imported. */
    fun clearAvatar(contactId: String, phoneHash: String) {
        synchronized(lock) {
            val existing = contacts[contactId] ?: return
            contacts[contactId] = existing.copy(
                avatarPath = "",
                avatarOrigin = "removed",
                avatarSyncedHash = "",
                avatarPhoneHash = phoneHash,
                phonePhotoSetByUs = false,
            )
            persist()
        }
        onChange()
    }

    fun applyPhotoSync(
        contactId: String,
        path: String,
        origin: String,
        syncedHash: String,
        phoneHash: String,
        setByUs: Boolean,
    ) {
        synchronized(lock) {
            val existing = contacts[contactId] ?: return
            val updated = existing.copy(
                avatarPath = path,
                avatarOrigin = origin,
                avatarSyncedHash = syncedHash,
                avatarPhoneHash = phoneHash,
                phonePhotoSetByUs = setByUs,
            )
            if (updated == existing) return
            contacts[contactId] = updated
            persist()
        }
        onChange()
    }

    fun setRemoteApps(contactId: String, apps: List<String>) {
        synchronized(lock) {
            val existing = contacts[contactId] ?: return
            if (existing.remoteApps == apps) return
            contacts[contactId] = existing.copy(remoteApps = apps)
            persist()
        }
        onChange()
    }

    fun setIroh(contactId: String, ticket: String?) {
        if (ticket.isNullOrBlank()) return
        synchronized(lock) {
            val existing = contacts[contactId] ?: return
            if (existing.irohTicket == ticket) return
            contacts[contactId] = existing.copy(irohTicket = ticket)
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

    /** Marks an outgoing request as waiting for the peer's decision. */
    fun markPendingOutgoing(contactId: String) {
        synchronized(lock) {
            val existing = contacts[contactId] ?: return
            if (existing.approved) return
            contacts[contactId] = existing.copy(
                pendingOutgoing = true,
                rejected = false,
                requestQueued = false,
                removedByPeer = false,
            )
            persist()
        }
        onChange()
    }

    /**
     * Queues a fresh outgoing request. The connection manager keeps trying
     * every path until the request reaches the peer or the user changes state.
     */
    fun queueRequest(contactId: String) {
        synchronized(lock) {
            val existing = contacts[contactId] ?: return
            if (existing.approved || existing.blocked) return
            contacts[contactId] = existing.copy(
                pendingOutgoing = true,
                pendingIncoming = false,
                rejected = false,
                requestQueued = true,
                requestAttempt = maxOf(System.currentTimeMillis(), existing.requestAttempt + 1),
                removedByPeer = false,
            )
            persist()
        }
        onChange()
    }

    /** Remembers the newest attempt seen for a pending request. */
    fun noteRequestAttempt(contactId: String, attempt: Long) {
        if (attempt <= 0L) return
        synchronized(lock) {
            val existing = contacts[contactId] ?: return
            if (attempt <= existing.requestAttempt) return
            contacts[contactId] = existing.copy(requestAttempt = attempt)
            persist()
        }
        onChange()
    }

    /** Arrived: stop retrying; the peer has the request now. */
    fun markRequestDelivered(contactId: String) {
        synchronized(lock) {
            val existing = contacts[contactId] ?: return
            if (!existing.requestQueued) return
            contacts[contactId] = existing.copy(requestQueued = false)
            persist()
        }
        onChange()
    }

    /** The peer removed this device; keep the record but stop sharing with it. */
    fun markRemovedByPeer(contactId: String): Contact? {
        val result = synchronized(lock) {
            val existing = contacts[contactId] ?: return null
            val updated = existing.copy(
                approved = false,
                // Keep an explicit local block, but a pending request is
                // stored as blocked only until the user answers it.
                blocked = existing.blocked && !existing.pendingIncoming,
                pendingIncoming = false,
                pendingOutgoing = false,
                rejected = false,
                requestQueued = false,
                removedByPeer = true,
                remoteApps = emptyList(),
            )
            contacts[contactId] = updated
            persist()
            updated
        }
        onChange()
        return result
    }

    /**
     * Stores an authenticated inbound request. The contact stays blocked and
     * unapproved until the user explicitly allows it.
     */
    fun addPendingIncoming(
        contactId: String,
        displayName: String,
        publicKey: ByteArray,
        endpoint: Endpoint?,
        transport: String,
        deviceKind: String = "",
        attempt: Long = 0L,
    ): Contact? {
        if (ContactId.fromPublicKey(publicKey) != contactId) return null
        val now = System.currentTimeMillis()
        val result = synchronized(lock) {
            // A request replaces a previous local removal: the user is being
            // asked again, so they can allow or block instead of the request
            // disappearing without a trace.
            forgetRemoved(contactId)
            val existing = contacts[contactId]
            if (existing != null) {
                if (!existing.publicKey.contentEquals(publicKey)) return null
                if (existing.approved) return existing
                val updated = existing.copy(
                    displayName = displayName.ifBlank { existing.displayName },
                    pendingIncoming = true,
                    pendingOutgoing = false,
                    rejected = false,
                    requestQueued = false,
                    blocked = true,
                    removedByPeer = false,
                    requestEndpoint = endpoint,
                    requestTransport = transport,
                    requestedAtEpochMs = now,
                    requestAttempt = if (attempt > 0L) {
                        maxOf(attempt, existing.requestAttempt)
                    } else {
                        existing.requestAttempt
                    },
                    deviceKind = deviceKind.ifBlank { existing.deviceKind },
                )
                contacts[contactId] = updated
                persist()
                updated
            } else {
                val contact = Contact(
                    contactId = contactId,
                    displayName = displayName.ifBlank { contactId },
                    publicKey = publicKey,
                    addedAtEpochMs = now,
                    lastEndpoint = endpoint,
                    blocked = true,
                    approved = false,
                    pendingIncoming = true,
                    rejected = false,
                    requestQueued = false,
                    removedByPeer = false,
                    requestEndpoint = endpoint,
                    requestTransport = transport,
                    requestedAtEpochMs = now,
                    requestAttempt = if (attempt > 0L) attempt else now,
                    deviceKind = deviceKind,
                    personId = contactId,
                    personName = displayName.ifBlank { contactId },
                )
                contacts[contactId] = contact
                persist()
                contact
            }
        }
        onChange()
        return result
    }

    /** Allows a pending contact to connect. */
    fun approve(contactId: String) {
        synchronized(lock) {
            val existing = contacts[contactId] ?: return
            contacts[contactId] = existing.copy(
                approved = true,
                blocked = false,
                pendingIncoming = false,
                pendingOutgoing = false,
                rejected = false,
                requestQueued = false,
                removedByPeer = false,
            )
            persist()
        }
        onChange()
    }

    /**
     * Declines a request without blocking the peer. The identity stays saved,
     * so the peer may ask again and the user can still allow it later.
     */
    fun reject(contactId: String) {
        synchronized(lock) {
            val existing = contacts[contactId] ?: return
            contacts[contactId] = existing.copy(
                approved = false,
                blocked = false,
                pendingIncoming = false,
                pendingOutgoing = false,
                rejected = false,
                requestQueued = false,
            )
            persist()
        }
        onChange()
    }

    /** The peer declined our request; keep the record and offer a retry. */
    fun markRejected(contactId: String) {
        synchronized(lock) {
            val existing = contacts[contactId] ?: return
            contacts[contactId] = existing.copy(
                approved = false,
                pendingIncoming = false,
                pendingOutgoing = false,
                rejected = true,
                requestQueued = false,
            )
            persist()
        }
        onChange()
    }

    /** Denies a pending request and keeps the identity blocked. */
    fun deny(contactId: String) {
        synchronized(lock) {
            val existing = contacts[contactId] ?: return
            contacts[contactId] = existing.copy(
                approved = false,
                blocked = true,
                pendingIncoming = false,
                pendingOutgoing = false,
                rejected = false,
                requestQueued = false,
            )
            persist()
        }
        onChange()
    }

    /**
     * Drops stale requests so a script cannot fill the small pending queue
     * forever. Only requests that were never approved are removed.
     */
    fun expirePendingIncoming(maxAgeMs: Long) {
        val now = System.currentTimeMillis()
        var changed = false
        synchronized(lock) {
            val expired = contacts.values.filter {
                it.pendingIncoming && !it.pendingOutgoing && !it.approved &&
                    it.requestedAtEpochMs > 0 && now - it.requestedAtEpochMs > maxAgeMs
            }
            if (expired.isEmpty()) return
            expired.forEach { contacts.remove(it.contactId) }
            persist()
            changed = true
        }
        if (changed) onChange()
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
    fun addFromInvite(invite: InviteCode.Parsed): AddContactResult {
        // Prefer a globally routable IPv6 endpoint: an invite usually travels
        // over the internet, where that is the only address without NAT. A
        // ULA or link-local address is not portable, so it stays a fallback.
        val endpoint = invite.endpoints.firstOrNull { isGlobalIpv6Host(it.host) }
            ?: invite.endpoints.firstOrNull()
        val result = add(
            invite.contactId,
            invite.displayName,
            invite.publicKey,
            endpoint,
            approved = false,
            pendingOutgoing = true,
            deviceKind = invite.deviceKind,
        )
        if (result is AddContactResult.Added || result is AddContactResult.AlreadyExists) {
            invite.irohTicket?.let { setIroh(invite.contactId, it) }
        }
        return result
    }

    /**
     * Adds (or updates) a contact whose key was learned from a nearby discovery
     * card. The caller must have validated the key against the contact ID.
     *
     * A user-initiated add starts unapproved: the peer is asked to allow the
     * connection and no application stream can open until it does.
     */
    fun add(
        contactId: String,
        displayName: String,
        publicKey: ByteArray,
        endpoint: Endpoint?,
        approved: Boolean = true,
        pendingOutgoing: Boolean = false,
        deviceKind: String = "",
    ): AddContactResult {
        val derived = ContactId.fromPublicKey(publicKey)
        if (derived != contactId) return AddContactResult.Invalid("contact id does not match key")
        val result = synchronized(lock) {
            forgetRemoved(contactId)
            val existing = contacts[contactId]
            if (existing != null) {
                if (!existing.publicKey.contentEquals(publicKey)) {
                    AddContactResult.Invalid("contact id already exists with a different key")
                } else {
                    val updated = existing.copy(
                        displayName = displayName.ifBlank { existing.displayName },
                        lastEndpoint = endpoint ?: existing.lastEndpoint,
                        approved = existing.approved || approved,
                        pendingOutgoing = if (existing.approved || approved) {
                            false
                        } else {
                            existing.pendingOutgoing || pendingOutgoing
                        },
                        rejected = if (existing.approved || approved) {
                            false
                        } else {
                            existing.rejected
                        },
                        requestQueued = if (existing.approved || approved) {
                            false
                        } else {
                            existing.requestQueued || pendingOutgoing
                        },
                        requestAttempt = if (existing.approved || approved) {
                            existing.requestAttempt
                        } else if (existing.requestAttempt == 0L && pendingOutgoing) {
                            System.currentTimeMillis()
                        } else {
                            existing.requestAttempt
                        },
                        removedByPeer = false,
                        deviceKind = deviceKind.ifBlank { existing.deviceKind },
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
                    approved = approved,
                    pendingOutgoing = pendingOutgoing,
                    requestQueued = !approved && pendingOutgoing,
                    requestAttempt = if (!approved && pendingOutgoing) {
                        System.currentTimeMillis()
                    } else {
                        0L
                    },
                    deviceKind = deviceKind,
                    personId = contactId,
                    personName = displayName.ifBlank { contactId },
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

/**
 * Outcome of adding a device found by address or Bluetooth. [added] is false
 * when the device was already a contact, so the UI does not ask where to file
 * an existing device again.
 */
data class AddDeviceResult(
    val message: String,
    val contactId: String = "",
    val displayName: String = "",
    val added: Boolean = false,
)

/** A contact returned with a pairing code, plus whether it was new. */
data class ContactAddOutcome(
    val contact: Contact,
    val added: Boolean,
)

object InviteCode {
    private const val PREFIX = "MTHQ1."

    data class Parsed(
        val contactId: String,
        val displayName: String,
        val publicKey: ByteArray,
        val endpoints: List<Endpoint> = emptyList(),
        val irohTicket: String? = null,
        val deviceKind: String = "",
    )

    fun create(
        contactId: String,
        displayName: String,
        publicKey: ByteArray,
        endpoints: List<Endpoint> = emptyList(),
        irohTicket: String? = null,
        deviceKind: String = "",
    ): String {
        val json = JSONObject()
            .put("v", 1)
            .put("id", contactId)
            .put("name", displayName)
            .put("key", Base64.encodeToString(publicKey, Base64.NO_WRAP))
        deviceKind.takeIf { it.isNotBlank() }?.let { json.put("kind", it) }
        if (endpoints.isNotEmpty()) {
            json.put("ep", JSONArray().apply {
                endpoints.forEach { endpoint ->
                    put(JSONObject().put("h", endpoint.host).put("p", endpoint.port))
                }
            })
        }
        if (!irohTicket.isNullOrBlank()) json.put("iroh", irohTicket)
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
        val endpoints = runCatching {
            val array = json.optJSONArray("ep") ?: JSONArray()
            (0 until array.length()).mapNotNull { index ->
                val item = array.optJSONObject(index) ?: return@mapNotNull null
                val host = item.optString("h").takeIf { it.isNotEmpty() } ?: return@mapNotNull null
                val port = item.optInt("p", 0)
                if (port in 1..65535) Endpoint(host, port) else null
            }
        }.getOrDefault(emptyList())
        return Parsed(
            contactId = contactId,
            displayName = json.optString("name", ""),
            publicKey = publicKey,
            endpoints = endpoints,
            irohTicket = json.optString("iroh").takeIf { it.isNotEmpty() },
            deviceKind = json.optString("kind"),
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
