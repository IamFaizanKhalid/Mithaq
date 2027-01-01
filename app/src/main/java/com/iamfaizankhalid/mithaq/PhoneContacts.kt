package com.iamfaizankhalid.mithaq

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.provider.ContactsContract

/**
 * Stores a Mithaq contact's devices on an existing phone contact. Each device
 * is one extra data row with its public key, like an extra number on the
 * contact. The rows use a stable MIME type shared by debug and release builds
 * and do not depend on this installation's own Mithaq identity. Only these
 * rows and our readable note are written; the contact's name, numbers and
 * other fields are never touched.
 */
object PhoneContacts {
    const val MIME = "vnd.android.cursor.item/com.iamfaizankhalid.mithaq.device"

    /**
     * Earlier builds wrote one identity row under an application-id-specific
     * MIME type. They are read for migration and replaced on the next save.
     */
    private val LEGACY_MIMES = listOf(
        "vnd.android.cursor.item/com.iamfaizankhalid.mithaq.debug.identity",
        "vnd.android.cursor.item/com.iamfaizankhalid.mithaq.identity",
    )
    private val ALL_MIMES = listOf(MIME) + LEGACY_MIMES
    private const val NOTE_TITLE = "Mithaq devices"
    private const val LEGACY_NOTE_TITLE = "Mithaq identity"

    data class Link(val contactId: Long, val displayName: String)

    /** One device of the Mithaq contact, stored as its own data row. */
    data class Device(
        val deviceId: String,
        val publicKey: String,
        val displayName: String,
    )

    data class SavedDevice(
        val deviceId: String,
        val publicKey: String,
        /** The device name when the key was saved. */
        val displayName: String,
        /** The name of the phone contact that holds the saved device. */
        val phoneName: String,
        val phoneContactId: Long,
    )

    private data class Row(
        val rowId: Long,
        val contactId: Long,
        val mime: String,
        val deviceId: String,
        val publicKey: String,
        val displayName: String,
    )

    fun selected(context: Context, uri: Uri): Link? = runCatching {
        val contactId = ContentUris.parseId(uri)
        val name = context.contentResolver.query(
            ContentUris.withAppendedId(ContactsContract.Contacts.CONTENT_URI, contactId),
            arrayOf(ContactsContract.Contacts.DISPLAY_NAME),
            null,
            null,
            null,
        )?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0).orEmpty() else ""
        }.orEmpty()
        Link(contactId, name)
    }.getOrNull()

    /**
     * Adds or updates every device in [devices] on the selected phone contact.
     * Devices already stored on the contact by another Mithaq installation are
     * left alone; removing one is an explicit [remove] operation.
     */
    @Synchronized
    fun save(context: Context, link: Link, devices: List<Device>): Boolean =
        saveLocked(context, link.contactId, devices)

    @Synchronized
    fun save(context: Context, phoneContactId: Long, devices: List<Device>): Boolean =
        saveLocked(context, phoneContactId, devices)

    private fun saveLocked(
        context: Context,
        phoneContactId: Long,
        devices: List<Device>,
    ): Boolean = runCatching {
        val rawIds = rawIdsOf(context, phoneContactId)
        val rawId = rawIds.firstOrNull() ?: return false
        val unique = LinkedHashMap<String, Device>()
        devices.forEach { device ->
            val id = device.deviceId.trim()
            val key = device.publicKey.trim()
            if (id.isNotEmpty() && key.isNotEmpty()) {
                unique[id] = Device(id, key, device.displayName.trim())
            }
        }
        val existing = rowsForContact(context, phoneContactId)
        var stored = true
        unique.values.forEach { device ->
            val forDevice = existing.filter { it.deviceId == device.deviceId }
            // Migrate the old single-identity row for this device. Old rows
            // for other devices are left readable until they are updated or
            // explicitly removed, just like another Mithaq contact's numbers.
            forDevice.filter { it.mime != MIME }.forEach { deleteRow(context, it.rowId) }
            val stable = forDevice.filter { it.mime == MIME }
            val keep = stable.firstOrNull()
            stable.drop(1).forEach { deleteRow(context, it.rowId) }
            if (keep == null) {
                if (!insertRow(context, rawId, device)) stored = false
            } else if (keep.publicKey != device.publicKey ||
                keep.displayName != device.displayName
            ) {
                if (!updateRow(context, keep.rowId, device)) stored = false
            }
        }
        rewriteNote(context, phoneContactId, rawIds, rawId)
        stored
    }.getOrDefault(false)

    /**
     * Removes only the given devices from the phone contact. Other device rows
     * stay, just like deleting one number leaves the other numbers intact.
     */
    @Synchronized
    fun remove(
        context: Context,
        phoneContactId: Long,
        deviceIds: Set<String>,
    ): Boolean = runCatching {
        if (deviceIds.isEmpty()) return true
        val rawIds = rawIdsOf(context, phoneContactId)
        val rawId = rawIds.firstOrNull() ?: return false
        rowsForContact(context, phoneContactId)
            .filter { it.deviceId in deviceIds }
            .forEach { deleteRow(context, it.rowId) }
        rewriteNote(context, phoneContactId, rawIds, rawId)
        true
    }.getOrDefault(false)

    /** Devices currently saved on one phone contact, including legacy rows. */
    fun devices(context: Context, phoneContactId: Long): List<Device> = runCatching {
        devicesOfRows(rowsForContact(context, phoneContactId))
    }.getOrDefault(emptyList())

    /**
     * Removes every Mithaq device row and our readable note from a phone
     * contact. The phone contact itself and its other fields stay intact.
     */
    @Synchronized
    fun removeAll(context: Context, phoneContactId: Long): Boolean = runCatching {
        val rawIds = rawIdsOf(context, phoneContactId)
        val rawId = rawIds.firstOrNull() ?: return false
        rowsForContact(context, phoneContactId).forEach { deleteRow(context, it.rowId) }
        rewriteNote(context, phoneContactId, rawIds, rawId)
        true
    }.getOrDefault(false)

    private fun insertRow(context: Context, rawId: Long, device: Device): Boolean {
        val values = ContentValues().apply {
            put(ContactsContract.Data.RAW_CONTACT_ID, rawId)
            put(ContactsContract.Data.MIMETYPE, MIME)
            put(ContactsContract.Data.DATA1, device.deviceId)
            put(ContactsContract.Data.DATA2, device.publicKey)
            put(ContactsContract.Data.DATA3, device.displayName)
        }
        return context.contentResolver.insert(
            ContactsContract.Data.CONTENT_URI,
            values,
        ) != null
    }

    private fun updateRow(context: Context, rowId: Long, device: Device): Boolean {
        val values = ContentValues().apply {
            put(ContactsContract.Data.DATA2, device.publicKey)
            put(ContactsContract.Data.DATA3, device.displayName)
        }
        return context.contentResolver.update(
            ContentUris.withAppendedId(ContactsContract.Data.CONTENT_URI, rowId),
            values,
            null,
            null,
        ) > 0
    }

    private fun deleteRow(context: Context, rowId: Long) {
        context.contentResolver.delete(
            ContentUris.withAppendedId(ContactsContract.Data.CONTENT_URI, rowId),
            null,
            null,
        )
    }

    private fun rawIdsOf(context: Context, contactId: Long): List<Long> {
        val ids = mutableListOf<Long>()
        context.contentResolver.query(
            ContactsContract.RawContacts.CONTENT_URI,
            arrayOf(ContactsContract.RawContacts._ID),
            "${ContactsContract.RawContacts.CONTACT_ID}=?",
            arrayOf(contactId.toString()),
            null,
        )?.use { cursor ->
            while (cursor.moveToNext()) ids += cursor.getLong(0)
        }
        return ids
    }

    private fun rowsForContact(context: Context, contactId: Long): List<Row> {
        val placeholders = ALL_MIMES.joinToString(",") { "?" }
        val selection = "${ContactsContract.Data.CONTACT_ID}=? AND " +
            "${ContactsContract.Data.MIMETYPE} IN ($placeholders)"
        val args = arrayOf(contactId.toString()) + ALL_MIMES
        return queryRows(context, selection, args)
    }

    private fun allRows(context: Context): List<Row> {
        val placeholders = ALL_MIMES.joinToString(",") { "?" }
        val selection = "${ContactsContract.Data.MIMETYPE} IN ($placeholders)"
        return queryRows(context, selection, ALL_MIMES.toTypedArray())
    }

    private fun queryRows(
        context: Context,
        selection: String,
        args: Array<String>,
    ): List<Row> {
        val result = mutableListOf<Row>()
        context.contentResolver.query(
            ContactsContract.Data.CONTENT_URI,
            arrayOf(
                ContactsContract.Data._ID,
                ContactsContract.Data.CONTACT_ID,
                ContactsContract.Data.MIMETYPE,
                ContactsContract.Data.DATA1,
                ContactsContract.Data.DATA2,
                ContactsContract.Data.DATA3,
            ),
            selection,
            args,
            "${ContactsContract.Data._ID} ASC",
        )?.use { cursor ->
            while (cursor.moveToNext()) {
                val deviceId = cursor.getString(3).orEmpty()
                val publicKey = cursor.getString(4).orEmpty()
                if (deviceId.isBlank() && publicKey.isBlank()) continue
                result += Row(
                    rowId = cursor.getLong(0),
                    contactId = cursor.getLong(1),
                    mime = cursor.getString(2).orEmpty(),
                    deviceId = deviceId,
                    publicKey = publicKey,
                    displayName = cursor.getString(5).orEmpty(),
                )
            }
        }
        return result
    }

    private fun devicesOfRows(rows: List<Row>): List<Device> {
        val devices = LinkedHashMap<String, Device>()
        fun add(row: Row) {
            if (row.deviceId.isBlank() || row.publicKey.isBlank()) return
            devices.putIfAbsent(
                row.deviceId,
                Device(row.deviceId, row.publicKey, row.displayName),
            )
        }
        // Prefer rows written in the stable format over legacy ones.
        rows.filter { it.mime == MIME }.forEach(::add)
        rows.filter { it.mime != MIME }.forEach(::add)
        return devices.values.toList()
    }

    private fun rewriteNote(
        context: Context,
        phoneContactId: Long,
        rawIds: List<Long>,
        rawId: Long,
    ) {
        // A custom MIME row is invisible in the system Contacts app. Keep one
        // readable note listing every device, replacing only notes this app wrote.
        rawIds.forEach { id ->
            context.contentResolver.delete(
                ContactsContract.Data.CONTENT_URI,
                "${ContactsContract.Data.RAW_CONTACT_ID}=? AND " +
                    "${ContactsContract.Data.MIMETYPE}=? AND (" +
                    "${ContactsContract.Data.DATA1} LIKE ? OR " +
                    "${ContactsContract.Data.DATA1} LIKE ?)",
                arrayOf(
                    id.toString(),
                    ContactsContract.CommonDataKinds.Note.CONTENT_ITEM_TYPE,
                    "$NOTE_TITLE%",
                    "$LEGACY_NOTE_TITLE%",
                ),
            )
        }
        val devices = devicesOfRows(rowsForContact(context, phoneContactId))
        if (devices.isEmpty()) return
        val note = buildString {
            append(NOTE_TITLE)
            devices.forEach { device ->
                append("\n\nName: ").append(device.displayName.ifBlank { device.deviceId })
                append("\nID: ").append(device.deviceId)
                append("\nPublic key: ").append(device.publicKey)
            }
        }
        context.contentResolver.insert(
            ContactsContract.Data.CONTENT_URI,
            ContentValues().apply {
                put(ContactsContract.Data.RAW_CONTACT_ID, rawId)
                put(ContactsContract.Data.MIMETYPE, ContactsContract.CommonDataKinds.Note.CONTENT_ITEM_TYPE)
                put(ContactsContract.CommonDataKinds.Note.NOTE, note)
            },
        )
    }

    /** Every saved device across all phone contacts, deduplicated by device ID. */
    fun savedDevices(context: Context): List<SavedDevice> = runCatching {
        val rows = allRows(context)
        val phoneNames = HashMap<Long, String>()
        val result = LinkedHashMap<String, SavedDevice>()
        (listOf(MIME) + LEGACY_MIMES).forEach { mime ->
            rows.filter { it.mime == mime }.forEach { row ->
                if (row.deviceId.isBlank() || row.publicKey.isBlank()) return@forEach
                if (result.containsKey(row.deviceId)) return@forEach
                val phoneName = phoneNames.getOrPut(row.contactId) {
                    nameOf(context, row.contactId).orEmpty()
                }
                result[row.deviceId] = SavedDevice(
                    deviceId = row.deviceId,
                    publicKey = row.publicKey,
                    displayName = row.displayName.ifBlank { phoneName },
                    phoneName = phoneName,
                    phoneContactId = row.contactId,
                )
            }
        }
        result.values.toList()
    }.getOrDefault(emptyList())

    /** Current display name of a linked phone contact. */
    fun displayName(context: Context, contactId: Long): String? = nameOf(context, contactId)

    /**
     * Writes a contact's name onto a linked phone contact. Only the structured
     * name row is touched, so numbers, photos and notes stay intact.
     */
    fun rename(context: Context, contactId: Long, newName: String): Boolean = runCatching {
        val name = newName.trim()
        if (name.isEmpty()) return false
        val rawIds = rawIdsOf(context, contactId)
        if (rawIds.isEmpty()) return false
        val parts = name.split(" ", limit = 2)
        var changed = false
        rawIds.forEach { rawId ->
            val values = ContentValues().apply {
                put(ContactsContract.Data.MIMETYPE, ContactsContract.CommonDataKinds.StructuredName.CONTENT_ITEM_TYPE)
                put(ContactsContract.CommonDataKinds.StructuredName.DISPLAY_NAME, name)
                put(ContactsContract.CommonDataKinds.StructuredName.GIVEN_NAME, parts.first())
                put(
                    ContactsContract.CommonDataKinds.StructuredName.FAMILY_NAME,
                    parts.getOrNull(1).orEmpty(),
                )
            }
            val updated = context.contentResolver.update(
                ContactsContract.Data.CONTENT_URI,
                values,
                "${ContactsContract.Data.RAW_CONTACT_ID}=? AND ${ContactsContract.Data.MIMETYPE}=?",
                arrayOf(
                    rawId.toString(),
                    ContactsContract.CommonDataKinds.StructuredName.CONTENT_ITEM_TYPE,
                ),
            )
            if (updated > 0) {
                changed = true
            } else {
                values.put(ContactsContract.Data.RAW_CONTACT_ID, rawId)
                changed = context.contentResolver.insert(
                    ContactsContract.Data.CONTENT_URI,
                    values,
                ) != null || changed
            }
        }
        changed
    }.getOrDefault(false)

    private fun nameOf(context: Context, contactId: Long): String? = runCatching {
        context.contentResolver.query(
            ContentUris.withAppendedId(ContactsContract.Contacts.CONTENT_URI, contactId),
            arrayOf(ContactsContract.Contacts.DISPLAY_NAME),
            null,
            null,
            null,
        )?.use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }
    }.getOrNull()
}
