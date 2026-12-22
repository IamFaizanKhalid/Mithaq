package com.iamfaizankhalid.mithaq.core.contacts

import android.content.Context
import com.iamfaizankhalid.mithaq.core.util.B64 as Base64
import com.iamfaizankhalid.mithaq.core.identity.ContactId
import com.iamfaizankhalid.mithaq.core.identity.KeyRotation
import com.iamfaizankhalid.mithaq.core.identity.toJson
import com.iamfaizankhalid.mithaq.core.identity.verifyRotationChain
import com.iamfaizankhalid.mithaq.core.net.isGlobalIpv6Host
import com.iamfaizankhalid.mithaq.core.util.sha256
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

data class Endpoint(val host: String, val port: Int) {
    fun label(): String = if (host.contains(':')) "[$host]:$port" else "$host:$port"
}

/** A key this contact used before a signed rotation. Kept forever. */
data class PreviousKey(
    val contactId: String,
    val publicKey: ByteArray,
    val signingKey: ByteArray? = null,
    val seq: Long = 0L,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("contactId", contactId)
        .put("publicKey", Base64.encodeToString(publicKey, Base64.NO_WRAP))
        .put("seq", seq)
        .apply {
            signingKey?.let { put("signingKey", Base64.encodeToString(it, Base64.NO_WRAP)) }
        }

    companion object {
        fun fromJson(json: JSONObject): PreviousKey? = runCatching {
            val contactId = json.getString("contactId")
            if (!ContactId.isWellFormed(contactId)) return null
            val publicKey = Base64.decode(json.getString("publicKey"), Base64.NO_WRAP)
            if (publicKey.size != 32) return null
            if (ContactId.fromPublicKey(publicKey) != contactId) return null
            val signing = json.optString("signingKey")
                .takeIf { it.isNotEmpty() }
                ?.let { Base64.decode(it, Base64.NO_WRAP) }
                ?.takeIf { it.size == 32 }
            PreviousKey(contactId, publicKey, signing, json.optLong("seq", 0L))
        }.getOrNull()
    }
}

/** Informational notice shown after a signed identity move was applied. */
data class RotationNotice(
    val oldContactId: String,
    val newContactId: String,
    val oldFingerprint: String,
    val newFingerprint: String,
    val atEpochMs: Long,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("oldId", oldContactId)
        .put("newId", newContactId)
        .put("oldFingerprint", oldFingerprint)
        .put("newFingerprint", newFingerprint)
        .put("at", atEpochMs)

    companion object {
        fun fromJson(json: JSONObject): RotationNotice? = runCatching {
            RotationNotice(
                oldContactId = json.getString("oldId"),
                newContactId = json.getString("newId"),
                oldFingerprint = json.optString("oldFingerprint"),
                newFingerprint = json.optString("newFingerprint"),
                atEpochMs = json.optLong("at", 0L),
            )
        }.getOrNull()
    }
}

data class Contact(
    val contactId: String,
    val displayName: String,
    val publicKey: ByteArray,
    /** Ed25519 public key used to verify signed identity moves. */
    val signingKey: ByteArray? = null,
    /** Current rotation sequence of the contact's identity. */
    val rotationSeq: Long = 0L,
    /** Keys the contact retired by signed rotation. Never deleted. */
    val previousKeys: List<PreviousKey> = emptyList(),
    /** Signed moves this device applied to this contact, oldest first. */
    val rotationChain: List<KeyRotation> = emptyList(),
    /** Latest applied move, shown once as an informational notice. */
    val rotationNotice: RotationNotice? = null,
    /** A competing successor was seen for the same sequence. */
    val rotationConflict: Boolean = false,
    /** The device-change notification was already posted for this notice. */
    val rotationAlerted: Boolean = false,
    /** The notification was dismissed or skipped; show a list pill until reviewed. */
    val rotationPill: Boolean = false,
    /**
     * Local marker: this contact knew our previous identity before a restore,
     * so the next handshake carries our signed move and uses the old id in
     * the prologue.
     */
    val awaitingMyRotation: Boolean = false,
    /** Consecutive failed attempts to tell this contact about our new identity. */
    val myRotationAttempts: Int = 0,
    /** Earliest epoch time for the next sync attempt; 0 means due now. */
    val myRotationNextAttemptAtEpochMs: Long = 0L,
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
    /**
     * Restored from a contacts-only backup. The entry is an address-book
     * record, not a trusted contact: it is never dialled, never shown as
     * reachable and must be paired fresh before it can connect.
     */
    val unpaired: Boolean = false,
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
        .put("rotationSeq", rotationSeq)
        .put("rotationConflict", rotationConflict)
        .put("rotationAlerted", rotationAlerted)
        .put("rotationPill", rotationPill)
        .put("awaitingMyRotation", awaitingMyRotation)
        .put("myRotationAttempts", myRotationAttempts)
        .put("myRotationNextAttemptAt", myRotationNextAttemptAtEpochMs)
        .put("previousKeys", JSONArray().apply { previousKeys.forEach { put(it.toJson()) } })
        .put("rotationChain", JSONArray().apply { rotationChain.forEach { put(it.toJson()) } })
        .apply {
            signingKey?.let { put("signingKey", Base64.encodeToString(it, Base64.NO_WRAP)) }
            rotationNotice?.let { put("rotationNotice", it.toJson()) }
        }
        .put("addedAt", addedAtEpochMs)
        .put("blocked", blocked)
        .put("lastConnectedAt", lastConnectedAtEpochMs)
        .put("approved", approved)
        .put("pendingIncoming", pendingIncoming)
        .put("pendingOutgoing", pendingOutgoing)
        .put("rejected", rejected)
        .put("requestQueued", requestQueued)
        .put("removedByPeer", removedByPeer)
        .put("unpaired", unpaired)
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

    /**
     * Portable contact data for a backup: identity keys and labels only.
     * Endpoints, tickets, grants, pending requests and connection history are
     * deliberately left out so a restored entry never inherits stale state.
     */
    fun toBackupJson(): JSONObject = Contact(
        contactId = contactId,
        displayName = displayName,
        publicKey = publicKey,
        signingKey = signingKey,
        rotationSeq = rotationSeq,
        previousKeys = previousKeys,
        rotationChain = rotationChain,
        addedAtEpochMs = addedAtEpochMs,
        blocked = blocked,
        alias = alias,
        phoneContactId = phoneContactId,
        phoneContactName = phoneContactName,
        deviceKind = deviceKind,
        personId = personId,
        personName = personName,
    ).toJson()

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
                signingKey = json.optString("signingKey")
                    .takeIf { it.isNotEmpty() }
                    ?.let { runCatching { Base64.decode(it, Base64.NO_WRAP) }.getOrNull() }
                    ?.takeIf { it.size == 32 },
                rotationSeq = json.optLong("rotationSeq", 0L),
                previousKeys = runCatching {
                    val array = json.optJSONArray("previousKeys") ?: JSONArray()
                    (0 until array.length()).mapNotNull { index ->
                        array.optJSONObject(index)?.let(PreviousKey::fromJson)
                    }
                }.getOrDefault(emptyList()),
                rotationChain = runCatching {
                    val array = json.optJSONArray("rotationChain") ?: JSONArray()
                    (0 until array.length()).mapNotNull { index ->
                        array.optJSONObject(index)?.let(KeyRotation::fromJson)
                    }
                }.getOrDefault(emptyList()),
                rotationNotice = json.optJSONObject("rotationNotice")
                    ?.let(RotationNotice::fromJson),
                rotationConflict = json.optBoolean("rotationConflict", false),
                rotationAlerted = json.optBoolean("rotationAlerted", false),
                rotationPill = json.optBoolean("rotationPill", false),
                awaitingMyRotation = json.optBoolean("awaitingMyRotation", false),
                myRotationAttempts = json.optInt("myRotationAttempts", 0),
                myRotationNextAttemptAtEpochMs = json.optLong("myRotationNextAttemptAt", 0L),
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
                unpaired = json.optBoolean("unpaired", false),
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
class ContactStore private constructor(
    directory: File,
    private val onChange: () -> Unit,
) {
    constructor(context: Context, onChange: () -> Unit = {}) : this(context.filesDir, onChange)

    /** JVM-only entry point used by unit tests with a temporary directory. */
    internal constructor(directory: File) : this(directory, {})

    private val file = File(directory, "contacts.json")
    private val removedFile = File(directory, "removed.json")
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

    /** Removes every contact and every local-removal tombstone. */
    fun clearAll() {
        synchronized(lock) {
            contacts.clear()
            removed.clear()
            runCatching { if (removedFile.exists()) removedFile.delete() }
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
    /** Stores a previously unknown signing key without touching other state. */
    /**
     * Learns a contact's Ed25519 signing key when none is stored yet. An
     * existing key is never overwritten here: changing it requires a signed
     * rotation chain (see [applyRotationChain]). Returns false when the offered
     * key conflicts with the stored one.
     */
    fun setSigningKey(contactId: String, signingKey: ByteArray?): Boolean {
        if (signingKey == null || signingKey.size != 32) return true
        var changed = false
        var accepted = true
        synchronized(lock) {
            val existing = contacts[contactId] ?: return true
            val stored = existing.signingKey
            if (stored != null) {
                accepted = stored.contentEquals(signingKey)
                return@synchronized
            }
            if (existing.unpaired) return@synchronized
            contacts[contactId] = existing.copy(signingKey = signingKey.copyOf())
            changed = true
            persist()
        }
        if (accepted && changed) onChange()
        return accepted
    }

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
        signingKey: ByteArray? = null,
    ): Contact? {
        if (ContactId.fromPublicKey(publicKey) != contactId) return null
        val validSigningKey = signingKey?.takeIf { it.size == 32 }?.copyOf()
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
                    unpaired = false,
                    requestEndpoint = endpoint,
                    requestTransport = transport,
                    requestedAtEpochMs = now,
                    requestAttempt = if (attempt > 0L) {
                        maxOf(attempt, existing.requestAttempt)
                    } else {
                        existing.requestAttempt
                    },
                    deviceKind = deviceKind.ifBlank { existing.deviceKind },
                    signingKey = validSigningKey ?: existing.signingKey,
                )
                contacts[contactId] = updated
                persist()
                updated
            } else {
                val contact = Contact(
                    contactId = contactId,
                    displayName = displayName.ifBlank { contactId },
                    publicKey = publicKey,
                    signingKey = validSigningKey,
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
                unpaired = false,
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

    /**
     * Restores portable contact entries from a backup.
     *
     * When [unpaired] is true (the backup did not include identity keys) each
     * entry is stored as an address-book record only: it keeps its labels and
     * keys for reference but is never dialled or trusted until paired fresh.
     * Existing active contacts are never downgraded, and a restored active
     * entry upgrades an existing unpaired one.
     */
    fun restoreFromBackup(
        array: JSONArray,
        unpaired: Boolean,
        awaitingMyRotation: Boolean = false,
    ): Int {
        var changed = 0
        synchronized(lock) {
            for (index in 0 until array.length()) {
                val json = array.optJSONObject(index) ?: continue
                val parsed = runCatching { Contact.fromJson(json) }.getOrNull() ?: continue
                if (!ContactId.isWellFormed(parsed.contactId)) continue
                if (parsed.publicKey.size != 32) continue
                if (ContactId.fromPublicKey(parsed.publicKey) != parsed.contactId) continue
                val existing = contacts[parsed.contactId]
                if (existing != null) {
                    if (unpaired) continue
                    if (!existing.unpaired) continue
                    contacts[parsed.contactId] = normalizePerson(
                        parsed.copy(
                            unpaired = false,
                            approved = true,
                            rotationNotice = null,
                            rotationConflict = false,
                            rotationAlerted = false,
                            rotationPill = false,
                            awaitingMyRotation = awaitingMyRotation,
                            myRotationAttempts = 0,
                            myRotationNextAttemptAtEpochMs = 0L,
                        ),
                    )
                    changed++
                    continue
                }
                val restored = if (unpaired) {
                    parsed.copy(
                        unpaired = true,
                        approved = false,
                        pendingIncoming = false,
                        pendingOutgoing = false,
                        rejected = false,
                        requestQueued = false,
                        removedByPeer = false,
                        signingKey = null,
                        rotationSeq = 0L,
                        previousKeys = emptyList(),
                        rotationChain = emptyList(),
                        rotationNotice = null,
                        rotationConflict = false,
                        rotationAlerted = false,
                        rotationPill = false,
                        awaitingMyRotation = false,
                        myRotationAttempts = 0,
                        myRotationNextAttemptAtEpochMs = 0L,
                        lastEndpoint = null,
                        irohTicket = null,
                        lastConnectedAtEpochMs = 0L,
                        requestEndpoint = null,
                        requestTransport = null,
                        requestedAtEpochMs = 0L,
                        requestAttempt = 0L,
                        remoteApps = emptyList(),
                    )
                } else {
                    parsed.copy(
                        unpaired = false,
                        approved = true,
                        rotationNotice = null,
                        rotationConflict = false,
                        rotationAlerted = false,
                        rotationPill = false,
                        awaitingMyRotation = awaitingMyRotation,
                        myRotationAttempts = 0,
                        myRotationNextAttemptAtEpochMs = 0L,
                    )
                }
                contacts[restored.contactId] = normalizePerson(restored)
                changed++
            }
            if (changed > 0) persist()
        }
        if (changed > 0) onChange()
        return changed
    }

    /**
     * Finds a contact by its current id or by any retired id it used before a
     * signed rotation. The retired ids stay resolvable forever so a late
     * handshake can still be routed and answered with the proof of the move.
     */
    fun resolve(contactId: String): Contact? = synchronized(lock) {
        contacts[contactId] ?: contacts.values.firstOrNull { contact ->
            contact.previousKeys.any { it.contactId == contactId } ||
                contact.rotationChain.any { it.from == contactId }
        }
    }

    /** Returns the contact and the retired key entry matching [contactId]. */
    fun resolvedRetiredKey(contactId: String, key: ByteArray): Pair<Contact, PreviousKey>? =
        synchronized(lock) {
            for (contact in contacts.values) {
                if (contact.unpaired) continue
                val retired = contact.previousKeys.firstOrNull {
                    it.contactId == contactId && it.publicKey.contentEquals(key)
                }
                if (retired != null) return@synchronized contact to retired
            }
            null
        }

    /**
     * Verifies a signed move chain presented by [knownContactId]'s device and
     * replaces the stored key with the proven current key. The old key becomes
     * a tombstone in [Contact.previousKeys] and is never removed.
     *
     * Returns the updated contact on success, including when the chain only
     * confirms the key already stored. Invalid, unsigned or skipped chains are
     * rejected so the caller can fall back to a normal pairing request.
     */
    /**
     * Applies a signed move chain when the initiator's routing prefix is its
     * immediate predecessor id, which may not be an id this contact book has
     * seen yet. The chain itself starts at some ancestor; find the single
     * stored contact that can verify it and update that record.
     */
    fun applyRotationChain(remoteKey: ByteArray, chain: List<KeyRotation>): Contact? {
        if (chain.isEmpty() || remoteKey.size != 32) return null
        val presentedId = ContactId.fromPublicKey(remoteKey)
        val last = chain.last()
        // A restored device dials once with the key it had before the restore
        // (the "from" key of the last move) and presents the signed moves to
        // its new key. A device that already moved dials with the new key.
        val targetId = when {
            last.to == presentedId -> presentedId
            last.from == presentedId -> last.to
            else -> return null
        }
        val candidate = synchronized(lock) {
            val matches = contacts.values.filter { contact ->
                if (contact.unpaired || !contact.approved || contact.signingKey == null) {
                    return@filter false
                }
                val verifiesFromCurrent = verifyRotationChain(
                    chain = chain,
                    knownContactId = contact.contactId,
                    knownSigningKey = contact.signingKey,
                    knownSeq = contact.rotationSeq,
                )?.lastOrNull()?.to == targetId
                if (verifiesFromCurrent) return@filter true
                // A competing restore may present a chain that forks from a
                // key this contact has already retired. Match the contact by
                // its history so applyRotationChain can flag the conflict and
                // reject it instead of letting it pass as an unknown peer.
                chain.any { record ->
                    record.from == contact.contactId ||
                        contact.previousKeys.any { it.contactId == record.from } ||
                        contact.rotationChain.any { it.from == record.from }
                }
            }
            if (matches.size == 1) matches.single().contactId else null
        } ?: return null
        return applyRotationChain(candidate, last.toPublicKey, chain)
    }

    fun applyRotationChain(
        knownContactId: String,
        remoteKey: ByteArray,
        chain: List<KeyRotation>,
    ): Contact? {
        if (chain.isEmpty()) return null
        var result: Contact? = null
        var noticeChanged = false
        synchronized(lock) {
            val existing = contacts[knownContactId]
                ?: contacts.values.firstOrNull { contact ->
                    contact.previousKeys.any { it.contactId == knownContactId } ||
                        contact.rotationChain.any { it.from == knownContactId }
                }
                ?: return@synchronized
            if (existing.unpaired) return@synchronized
            if (remoteKey.contentEquals(existing.publicKey)) {
                result = existing
                return@synchronized
            }
            if (!existing.approved) return@synchronized
            val signingKey = existing.signingKey ?: return@synchronized
            // A different successor with the same or older sequence is a
            // conflict (for example two restores of one backup). Never
            // silently replace the current key; flag it for the user.
            val conflict = chain.any { record ->
                record.seq <= existing.rotationSeq &&
                    record.to != existing.contactId &&
                    existing.rotationChain.none { it == record } &&
                    (existing.previousKeys.any { it.contactId == record.from } ||
                        existing.rotationChain.any { it.from == record.from })
            }
            if (conflict) {
                if (!existing.rotationConflict || existing.rotationAlerted) {
                    val updated = existing.copy(
                        rotationConflict = true,
                        rotationAlerted = false,
                        rotationPill = false,
                    )
                    contacts[updated.contactId] = updated
                    noticeChanged = true
                    persist()
                }
                // Reject the competing successor; the user decides manually.
                return@synchronized
            }
            val accepted = verifyRotationChain(
                chain = chain,
                knownContactId = existing.contactId,
                knownSigningKey = signingKey,
                knownSeq = existing.rotationSeq,
            ) ?: return@synchronized
            val last = accepted.last()
            if (last.to != ContactId.fromPublicKey(remoteKey)) return@synchronized
            if (contacts.containsKey(last.to) && last.to != existing.contactId) return@synchronized
            var cursor = existing
            val tombstones = existing.previousKeys.toMutableList()
            for (record in accepted) {
                if (tombstones.none { it.contactId == cursor.contactId }) {
                    tombstones += PreviousKey(
                        contactId = cursor.contactId,
                        publicKey = cursor.publicKey,
                        signingKey = cursor.signingKey,
                        seq = cursor.rotationSeq,
                    )
                }
                cursor = cursor.copy(
                    contactId = record.to,
                    publicKey = record.toPublicKey,
                    signingKey = record.toSigningKey,
                    rotationSeq = record.seq,
                    previousKeys = tombstones.toList(),
                    rotationChain = cursor.rotationChain + record,
                    rotationNotice = RotationNotice(
                        oldContactId = record.from,
                        newContactId = record.to,
                        oldFingerprint = fingerprintOf(cursor.publicKey),
                        newFingerprint = fingerprintOf(record.toPublicKey),
                        atEpochMs = System.currentTimeMillis(),
                    ),
                    rotationConflict = false,
                    rotationAlerted = false,
                    rotationPill = false,
                    irohTicket = null,
                    lastEndpoint = null,
                    requestEndpoint = null,
                    requestTransport = null,
                )
            }
            contacts.remove(existing.contactId)
            // Drop any stale duplicate created for an intermediate key.
            for (record in accepted.dropLast(1)) {
                if (record.to != existing.contactId) contacts.remove(record.to)
            }
            val updated = normalizePerson(cursor)
            contacts[updated.contactId] = updated
            persist()
            result = updated
        }
        if (result != null || noticeChanged) onChange()
        return result
    }

    fun dismissRotationNotice(contactId: String) {
        val existing = get(contactId) ?: return
        if (existing.rotationNotice == null && !existing.rotationConflict &&
            !existing.rotationAlerted && !existing.rotationPill
        ) return
        synchronized(lock) {
            val current = contacts[contactId] ?: return
            contacts[contactId] = current.copy(
                rotationNotice = null,
                rotationConflict = false,
                rotationAlerted = false,
                rotationPill = false,
            )
            persist()
        }
        onChange()
    }

    /** Records that the Android device-change notification was posted once. */
    fun markRotationAlerted(contactId: String) {
        var changed = false
        synchronized(lock) {
            val existing = contacts[contactId] ?: return
            if (existing.rotationAlerted) return
            if (existing.rotationNotice == null && !existing.rotationConflict) return
            contacts[contactId] = existing.copy(rotationAlerted = true)
            persist()
            changed = true
        }
        if (changed) onChange()
    }

    /** Shows the persistent "Device changed" pill after the alert is dismissed. */
    fun showRotationPill(contactId: String) {
        var changed = false
        synchronized(lock) {
            val existing = contacts[contactId] ?: return
            if (existing.rotationPill) return
            if (existing.rotationNotice == null && !existing.rotationConflict) return
            contacts[contactId] = existing.copy(rotationPill = true)
            persist()
            changed = true
        }
        if (changed) onChange()
    }

    /**
     * Marks every known contact as still knowing the identity this device had
     * before a restore, so the next handshake carries the signed move.
     */
    fun markAllAwaitingMyRotation() {
        var changed = false
        synchronized(lock) {
            for ((id, contact) in contacts.entries.toList()) {
                if (contact.unpaired || !contact.approved) continue
                if (contact.awaitingMyRotation &&
                    contact.myRotationAttempts == 0 &&
                    contact.myRotationNextAttemptAtEpochMs == 0L
                ) {
                    continue
                }
                contacts[id] = contact.copy(
                    awaitingMyRotation = true,
                    myRotationAttempts = 0,
                    myRotationNextAttemptAtEpochMs = 0L,
                )
                changed = true
            }
            if (changed) persist()
        }
        if (changed) onChange()
    }

    /** The peer proved it learned our new identity; stop sending the old id. */
    fun markMyRotationDelivered(contactId: String) {
        var changed = false
        synchronized(lock) {
            val current = contacts[contactId] ?: return
            if (!current.awaitingMyRotation &&
                current.myRotationAttempts == 0 &&
                current.myRotationNextAttemptAtEpochMs == 0L
            ) {
                return
            }
            contacts[contactId] = current.copy(
                awaitingMyRotation = false,
                myRotationAttempts = 0,
                myRotationNextAttemptAtEpochMs = 0L,
            )
            persist()
            changed = true
        }
        if (changed) onChange()
    }

    /**
     * Records that a sync attempt could not be confirmed and advances the
     * persisted retry schedule. Returns the updated contact, or null when it
     * no longer needs syncing.
     */
    fun markMyRotationAttemptFailed(
        contactId: String,
        nowEpochMs: Long = System.currentTimeMillis(),
    ): Contact? {
        val updated = synchronized(lock) {
            val current = contacts[contactId] ?: return null
            if (!current.awaitingMyRotation) return null
            val attempts = current.myRotationAttempts + 1
            val next = current.copy(
                myRotationAttempts = attempts,
                myRotationNextAttemptAtEpochMs = RotationSync.nextAttemptAt(nowEpochMs, attempts),
            )
            contacts[contactId] = next
            persist()
            next
        }
        onChange()
        return updated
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
            signingKey = invite.signingKey,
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
        signingKey: ByteArray? = null,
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
                        signingKey = signingKey ?: existing.signingKey,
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
                        unpaired = false,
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
                    signingKey = signingKey?.takeIf { it.size == 32 }?.copyOf(),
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
        return fingerprintOf(contact.publicKey)
    }

    private fun fingerprintOf(publicKey: ByteArray): String =
        sha256(publicKey).take(8).joinToString("") { "%02x".format(it) }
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
    private const val COMPACT_PREFIX = "MTHQ2."
    private val PAIRING_CODE = Regex("^[2-9A-HJ-NP-Z]{6}$")

    data class Parsed(
        val contactId: String,
        val displayName: String,
        val publicKey: ByteArray,
        val endpoints: List<Endpoint> = emptyList(),
        val irohTicket: String? = null,
        val deviceKind: String = "",
        val signingKey: ByteArray? = null,
        val pairingCode: String? = null,
    )

    fun create(
        contactId: String,
        displayName: String,
        publicKey: ByteArray,
        endpoints: List<Endpoint> = emptyList(),
        irohTicket: String? = null,
        deviceKind: String = "",
        signingKey: ByteArray? = null,
    ): String {
        val json = JSONObject()
            .put("v", 1)
            .put("id", contactId)
            .put("name", displayName)
            .put("key", Base64.encodeToString(publicKey, Base64.NO_WRAP))
        signingKey?.takeIf { it.size == 32 }?.let {
            json.put("sign", Base64.encodeToString(it, Base64.NO_WRAP))
        }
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

    /**
     * Compact share code: public key, signing key, optional expired-safe
     * pairing code, name and device kind. It is small enough for a QR code
     * scanned by an ordinary phone camera, unlike the full invite card.
     */
    fun createCompact(
        contactId: String,
        displayName: String,
        publicKey: ByteArray,
        signingKey: ByteArray? = null,
        pairingCode: String? = null,
        deviceKind: String = "",
    ): String {
        require(publicKey.size == 32) { "invalid public key" }
        require(ContactId.fromPublicKey(publicKey) == contactId) { "contact id does not match key" }
        fun part(value: ByteArray): String =
            Base64.encodeToString(value, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
        fun textPart(value: String): String = if (value.isBlank()) {
            "-"
        } else {
            part(value.toByteArray(Charsets.UTF_8))
        }
        val code = pairingCode?.trim()?.uppercase()?.takeIf { it.isNotEmpty() }
        if (code != null) require(PAIRING_CODE.matches(code)) { "invalid pairing code" }
        return COMPACT_PREFIX + listOf(
            part(publicKey),
            signingKey?.takeIf { it.size == 32 }?.let(::part) ?: "-",
            code ?: "-",
            textPart(displayName.trim().take(64)),
            textPart(deviceKind.trim().take(16)),
        ).joinToString(".")
    }

    fun isCompact(code: String): Boolean = code.trim().startsWith(COMPACT_PREFIX)

    private fun parseCompact(trimmed: String): Parsed {
        val parts = trimmed.removePrefix(COMPACT_PREFIX).split('.')
        require(parts.size == 5) { "invalid share code" }
        fun part(value: String): ByteArray = Base64.decode(
            value,
            Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING,
        )
        fun textPart(value: String): String =
            if (value == "-") "" else String(part(value), Charsets.UTF_8).trim()
        val publicKey = part(parts[0])
        require(publicKey.size == 32) { "invalid public key" }
        val signingKey = if (parts[1] == "-") {
            null
        } else {
            part(parts[1]).also { require(it.size == 32) { "invalid signing key" } }
        }
        val pairingCode = if (parts[2] == "-") {
            null
        } else {
            parts[2].uppercase().also { require(PAIRING_CODE.matches(it)) { "invalid pairing code" } }
        }
        val displayName = textPart(parts[3]).take(64)
        val deviceKind = textPart(parts[4]).take(16)
        return Parsed(
            contactId = ContactId.fromPublicKey(publicKey),
            displayName = displayName,
            publicKey = publicKey,
            deviceKind = deviceKind,
            signingKey = signingKey,
            pairingCode = pairingCode,
        )
    }

    fun parse(code: String): Parsed {
        val trimmed = code.trim()
        if (trimmed.startsWith(COMPACT_PREFIX)) return parseCompact(trimmed)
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
        require(ContactId.fromPublicKey(publicKey) == contactId) { "invalid contact id" }
        val signingKey = json.optString("sign")
            .takeIf { it.isNotEmpty() }
            ?.let { runCatching { Base64.decode(it, Base64.NO_WRAP) }.getOrNull() }
            ?.takeIf { it.size == 32 }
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
            signingKey = signingKey,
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
