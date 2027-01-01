package com.iamfaizankhalid.mithaq.core.contacts

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * A local contact. A contact owns one or more Mithaq devices, and all contact
 * level state lives here: name, contact photo, phonebook link and blocking.
 * Devices themselves never carry a contact photo; the UI shows a device type
 * icon for them instead.
 */
data class Contact(
    val localContactId: String,
    val name: String,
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
    val blocked: Boolean = false,
    val createdAtEpochMs: Long = 0L,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("localContactId", localContactId)
        .put("name", name)
        .put("phoneContactId", phoneContactId)
        .put("phoneContactName", phoneContactName)
        .put("avatarPath", avatarPath)
        .put("avatarOrigin", avatarOrigin)
        .put("avatarSyncedHash", avatarSyncedHash)
        .put("avatarPhoneHash", avatarPhoneHash)
        .put("phonePhotoSetByUs", phonePhotoSetByUs)
        .put("blocked", blocked)
        .put("createdAt", createdAtEpochMs)

    companion object {
        fun fromJson(json: JSONObject): Contact = Contact(
            localContactId = json.getString("localContactId"),
            name = json.optString("name"),
            phoneContactId = json.optLong("phoneContactId", 0L),
            phoneContactName = json.optString("phoneContactName"),
            avatarPath = json.optString("avatarPath"),
            avatarOrigin = json.optString("avatarOrigin"),
            avatarSyncedHash = json.optString("avatarSyncedHash"),
            avatarPhoneHash = json.optString("avatarPhoneHash"),
            phonePhotoSetByUs = json.optBoolean("phonePhotoSetByUs", false),
            blocked = json.optBoolean("blocked", false),
            createdAtEpochMs = json.optLong("createdAt", 0L),
        )
    }
}

/** Durable contact book. Keyed by a local-only contact ID. */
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
                contacts[contact.localContactId] = contact
            }
        }
    }

    private fun persist() {
        runCatching {
            val array = JSONArray()
            contacts.values.forEach { array.put(it.toJson()) }
            file.writeText(array.toString())
        }
    }

    fun all(): List<Contact> = synchronized(lock) { contacts.values.toList() }

    fun get(localContactId: String): Contact? = synchronized(lock) { contacts[localContactId] }

    /**
     * Ensures a contact exists for a device. This is also the legacy migration
     * path: it fills only missing fields, so repeated calls never overwrite
     * user changes. It does not notify observers, so it can run from snapshot
     * construction.
     */
    fun ensure(
        localContactId: String,
        name: String,
        phoneContactId: Long = 0L,
        phoneContactName: String = "",
        avatarPath: String = "",
        avatarOrigin: String = "",
        avatarSyncedHash: String = "",
        avatarPhoneHash: String = "",
        phonePhotoSetByUs: Boolean = false,
        blocked: Boolean = false,
        createdAtEpochMs: Long = 0L,
    ): Contact {
        val id = localContactId.trim()
        synchronized(lock) {
            val existing = contacts[id]
            if (existing == null) {
                val created = Contact(
                    localContactId = id,
                    name = name.trim(),
                    phoneContactId = phoneContactId,
                    phoneContactName = phoneContactName.trim(),
                    avatarPath = avatarPath,
                    avatarOrigin = avatarOrigin,
                    avatarSyncedHash = avatarSyncedHash,
                    avatarPhoneHash = avatarPhoneHash,
                    phonePhotoSetByUs = phonePhotoSetByUs,
                    blocked = blocked,
                    createdAtEpochMs = createdAtEpochMs.takeIf { it > 0L }
                        ?: System.currentTimeMillis(),
                )
                contacts[id] = created
                persist()
                return created
            }
            var updated = existing
            if (updated.name.isBlank() && name.isNotBlank()) updated = updated.copy(name = name.trim())
            if (updated.phoneContactId == 0L && phoneContactId != 0L) {
                updated = updated.copy(
                    phoneContactId = phoneContactId,
                    phoneContactName = phoneContactName.trim(),
                )
            }
            if (updated.avatarPath.isBlank() && avatarPath.isNotBlank()) {
                updated = updated.copy(
                    avatarPath = avatarPath,
                    avatarOrigin = avatarOrigin,
                    avatarSyncedHash = avatarSyncedHash,
                    avatarPhoneHash = avatarPhoneHash,
                    phonePhotoSetByUs = phonePhotoSetByUs,
                )
            }
            if (blocked && !updated.blocked) updated = updated.copy(blocked = true)
            if (updated != existing) {
                contacts[id] = updated
                persist()
            }
            return updated
        }
    }

    fun rename(localContactId: String, name: String) {
        val cleaned = name.trim().take(40)
        if (cleaned.isEmpty()) return
        synchronized(lock) {
            val existing = contacts[localContactId] ?: return
            if (existing.name == cleaned) return
            contacts[localContactId] = existing.copy(name = cleaned)
            persist()
        }
        onChange()
    }

    fun setPhoneContact(localContactId: String, phoneContactId: Long, phoneContactName: String) {
        synchronized(lock) {
            val existing = contacts[localContactId] ?: return
            val name = phoneContactName.trim()
            val localContactName = name.ifBlank { existing.name }
            contacts[localContactId] = existing.copy(
                phoneContactId = phoneContactId,
                phoneContactName = name,
                name = localContactName,
            )
            persist()
        }
        onChange()
    }

    fun clearPhoneContact(localContactId: String) {
        synchronized(lock) {
            val existing = contacts[localContactId] ?: return
            if (existing.phoneContactId == 0L && existing.phoneContactName.isBlank()) return
            contacts[localContactId] = existing.copy(
                phoneContactId = 0L,
                phoneContactName = "",
            )
            persist()
        }
        onChange()
    }

    fun setAvatar(localContactId: String, path: String) {
        synchronized(lock) {
            val existing = contacts[localContactId] ?: return
            if (existing.avatarPath == path && existing.avatarOrigin == "app") return
            contacts[localContactId] = existing.copy(avatarPath = path, avatarOrigin = "app")
            persist()
        }
        onChange()
    }

    /** Clears the contact photo and suppresses re-importing the same phone photo. */
    fun clearAvatar(localContactId: String, phoneHash: String) {
        synchronized(lock) {
            val existing = contacts[localContactId] ?: return
            contacts[localContactId] = existing.copy(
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
        localContactId: String,
        path: String,
        origin: String,
        syncedHash: String,
        phoneHash: String,
        setByUs: Boolean,
    ) {
        synchronized(lock) {
            val existing = contacts[localContactId] ?: return
            val updated = existing.copy(
                avatarPath = path,
                avatarOrigin = origin,
                avatarSyncedHash = syncedHash,
                avatarPhoneHash = phoneHash,
                phonePhotoSetByUs = setByUs,
            )
            if (updated == existing) return
            contacts[localContactId] = updated
            persist()
        }
        onChange()
    }

    fun setBlocked(localContactId: String, blocked: Boolean) {
        synchronized(lock) {
            val existing = contacts[localContactId] ?: return
            if (existing.blocked == blocked) return
            contacts[localContactId] = existing.copy(blocked = blocked)
            persist()
        }
        onChange()
    }

    /**
     * Folds [sourceId] into [targetId] and removes the source. The target
     * keeps its name and any data it already has, adopting the source photo,
     * phone link or blocked state only where the target has none.
     */
    fun merge(sourceId: String, targetId: String) {
        if (sourceId == targetId) return
        var changed = false
        synchronized(lock) {
            val source = contacts[sourceId] ?: return
            val target = contacts[targetId] ?: return
            var merged = target
            if (merged.phoneContactId == 0L && source.phoneContactId != 0L) {
                merged = merged.copy(
                    phoneContactId = source.phoneContactId,
                    phoneContactName = source.phoneContactName,
                )
            }
            if (merged.avatarPath.isBlank() && source.avatarPath.isNotBlank()) {
                merged = merged.copy(
                    avatarPath = source.avatarPath,
                    avatarOrigin = source.avatarOrigin,
                    avatarSyncedHash = source.avatarSyncedHash,
                    avatarPhoneHash = source.avatarPhoneHash,
                    phonePhotoSetByUs = source.phonePhotoSetByUs,
                )
            }
            if (source.blocked && !merged.blocked) merged = merged.copy(blocked = true)
            if (merged != target) contacts[targetId] = merged
            contacts.remove(sourceId)
            persist()
            changed = true
        }
        if (changed) onChange()
    }

    fun remove(localContactId: String) {
        var removed = false
        synchronized(lock) {
            if (contacts.remove(localContactId) != null) {
                removed = true
                persist()
            }
        }
        if (removed) onChange()
    }

    /** Drops contacts that no longer own any device. */
    fun prune(activeContactIds: Set<String>) {
        var changed = false
        synchronized(lock) {
            val stale = contacts.keys.filter { it !in activeContactIds }
            stale.forEach {
                contacts.remove(it)
                changed = true
            }
            if (changed) persist()
        }
        if (changed) onChange()
    }

    /** Removes every contact, for a full-state restore. */
    fun clearAll() {
        var changed = false
        synchronized(lock) {
            if (contacts.isNotEmpty()) {
                contacts.clear()
                persist()
                changed = true
            } else if (file.exists()) {
                persist()
            }
        }
        if (changed) onChange()
    }
}
