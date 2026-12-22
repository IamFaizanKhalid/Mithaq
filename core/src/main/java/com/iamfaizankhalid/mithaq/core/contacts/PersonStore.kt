package com.iamfaizankhalid.mithaq.core.contacts

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * A local person. A person owns one or more Mithaq devices, and all person
 * level state lives here: name, contact photo, phonebook link and blocking.
 * Devices themselves never carry a contact photo; the UI shows a device type
 * icon for them instead.
 */
data class Person(
    val personId: String,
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
        .put("personId", personId)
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
        fun fromJson(json: JSONObject): Person = Person(
            personId = json.getString("personId"),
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

/** Durable person book. Keyed by a local-only person ID. */
class PersonStore(context: Context, private val onChange: () -> Unit = {}) {
    private val file = File(context.filesDir, "persons.json")
    private val lock = Any()
    private val persons = LinkedHashMap<String, Person>()

    init {
        load()
    }

    private fun load() {
        if (!file.exists()) return
        runCatching {
            val array = JSONArray(file.readText())
            for (i in 0 until array.length()) {
                val person = Person.fromJson(array.getJSONObject(i))
                persons[person.personId] = person
            }
        }
    }

    private fun persist() {
        runCatching {
            val array = JSONArray()
            persons.values.forEach { array.put(it.toJson()) }
            file.writeText(array.toString())
        }
    }

    fun all(): List<Person> = synchronized(lock) { persons.values.toList() }

    fun get(personId: String): Person? = synchronized(lock) { persons[personId] }

    /**
     * Ensures a person exists for a device. This is also the legacy migration
     * path: it fills only missing fields, so repeated calls never overwrite
     * user changes. It does not notify observers, so it can run from snapshot
     * construction.
     */
    fun ensure(
        personId: String,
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
    ): Person {
        val id = personId.trim()
        synchronized(lock) {
            val existing = persons[id]
            if (existing == null) {
                val created = Person(
                    personId = id,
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
                persons[id] = created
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
                persons[id] = updated
                persist()
            }
            return updated
        }
    }

    fun rename(personId: String, name: String) {
        val cleaned = name.trim().take(40)
        if (cleaned.isEmpty()) return
        synchronized(lock) {
            val existing = persons[personId] ?: return
            if (existing.name == cleaned) return
            persons[personId] = existing.copy(name = cleaned)
            persist()
        }
        onChange()
    }

    fun setPhoneContact(personId: String, phoneContactId: Long, phoneContactName: String) {
        synchronized(lock) {
            val existing = persons[personId] ?: return
            val name = phoneContactName.trim()
            val personName = name.ifBlank { existing.name }
            persons[personId] = existing.copy(
                phoneContactId = phoneContactId,
                phoneContactName = name,
                name = personName,
            )
            persist()
        }
        onChange()
    }

    fun clearPhoneContact(personId: String) {
        synchronized(lock) {
            val existing = persons[personId] ?: return
            if (existing.phoneContactId == 0L && existing.phoneContactName.isBlank()) return
            persons[personId] = existing.copy(
                phoneContactId = 0L,
                phoneContactName = "",
            )
            persist()
        }
        onChange()
    }

    fun setAvatar(personId: String, path: String) {
        synchronized(lock) {
            val existing = persons[personId] ?: return
            if (existing.avatarPath == path && existing.avatarOrigin == "app") return
            persons[personId] = existing.copy(avatarPath = path, avatarOrigin = "app")
            persist()
        }
        onChange()
    }

    /** Clears the contact photo and suppresses re-importing the same phone photo. */
    fun clearAvatar(personId: String, phoneHash: String) {
        synchronized(lock) {
            val existing = persons[personId] ?: return
            persons[personId] = existing.copy(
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
        personId: String,
        path: String,
        origin: String,
        syncedHash: String,
        phoneHash: String,
        setByUs: Boolean,
    ) {
        synchronized(lock) {
            val existing = persons[personId] ?: return
            val updated = existing.copy(
                avatarPath = path,
                avatarOrigin = origin,
                avatarSyncedHash = syncedHash,
                avatarPhoneHash = phoneHash,
                phonePhotoSetByUs = setByUs,
            )
            if (updated == existing) return
            persons[personId] = updated
            persist()
        }
        onChange()
    }

    fun setBlocked(personId: String, blocked: Boolean) {
        synchronized(lock) {
            val existing = persons[personId] ?: return
            if (existing.blocked == blocked) return
            persons[personId] = existing.copy(blocked = blocked)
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
            val source = persons[sourceId] ?: return
            val target = persons[targetId] ?: return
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
            if (merged != target) persons[targetId] = merged
            persons.remove(sourceId)
            persist()
            changed = true
        }
        if (changed) onChange()
    }

    fun remove(personId: String) {
        var removed = false
        synchronized(lock) {
            if (persons.remove(personId) != null) {
                removed = true
                persist()
            }
        }
        if (removed) onChange()
    }

    /** Drops people that no longer own any device. */
    fun prune(activePersonIds: Set<String>) {
        var changed = false
        synchronized(lock) {
            val stale = persons.keys.filter { it !in activePersonIds }
            stale.forEach {
                persons.remove(it)
                changed = true
            }
            if (changed) persist()
        }
        if (changed) onChange()
    }

    /** Removes every person, for a full-state restore. */
    fun clearAll() {
        var changed = false
        synchronized(lock) {
            if (persons.isNotEmpty()) {
                persons.clear()
                persist()
                changed = true
            } else if (file.exists()) {
                persist()
            }
        }
        if (changed) onChange()
    }
}
