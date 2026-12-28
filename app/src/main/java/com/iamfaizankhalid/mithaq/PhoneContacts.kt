package com.iamfaizankhalid.mithaq

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.provider.ContactsContract

/**
 * Stores a Mithaq identity as one extra data row on an existing phone contact.
 * Only that row is written; the contact's name, numbers and other fields are
 * never touched. Import only reads rows that this app wrote.
 */
object PhoneContacts {
    val MIME: String = "vnd.android.cursor.item/${BuildConfig.APPLICATION_ID}.identity"

    data class Link(val contactId: Long, val displayName: String)
    data class Saved(
        val mithaqId: String,
        val publicKey: String,
        /** The name the peer chose for itself when the identity was saved. */
        val displayName: String,
        /** The name of the phone contact that holds the saved identity. */
        val phoneName: String,
        val phoneContactId: Long,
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

    fun save(
        context: Context,
        link: Link,
        mithaqId: String,
        publicKeyBase64: String,
        mithaqName: String,
    ): Boolean = runCatching {
        val rawId = context.contentResolver.query(
            ContactsContract.RawContacts.CONTENT_URI,
            arrayOf(ContactsContract.RawContacts._ID),
            "${ContactsContract.RawContacts.CONTACT_ID}=?",
            arrayOf(link.contactId.toString()),
            null,
        )?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getLong(0) else null
        } ?: return false

        context.contentResolver.delete(
            ContactsContract.Data.CONTENT_URI,
            "${ContactsContract.Data.RAW_CONTACT_ID}=? AND ${ContactsContract.Data.MIMETYPE}=?",
            arrayOf(rawId.toString(), MIME),
        )
        val values = ContentValues().apply {
            put(ContactsContract.Data.RAW_CONTACT_ID, rawId)
            put(ContactsContract.Data.MIMETYPE, MIME)
            put(ContactsContract.Data.DATA1, mithaqId)
            put(ContactsContract.Data.DATA2, publicKeyBase64)
            put(ContactsContract.Data.DATA3, mithaqName)
        }
        val stored = context.contentResolver.insert(ContactsContract.Data.CONTENT_URI, values) != null
        if (stored) writeNote(context, rawId, mithaqId, mithaqName)
        stored
    }.getOrDefault(false)

    /** Writes the readable note again for a contact linked by an older build. */
    fun ensureNote(context: Context, contactId: Long, mithaqId: String, mithaqName: String) {
        runCatching {
            val rawId = context.contentResolver.query(
                ContactsContract.RawContacts.CONTENT_URI,
                arrayOf(ContactsContract.RawContacts._ID),
                "${ContactsContract.RawContacts.CONTACT_ID}=?",
                arrayOf(contactId.toString()),
                null,
            )?.use { cursor -> if (cursor.moveToFirst()) cursor.getLong(0) else null } ?: return
            writeNote(context, rawId, mithaqId, mithaqName)
        }
    }

    private fun writeNote(context: Context, rawId: Long, mithaqId: String, mithaqName: String) {
        // A custom MIME row is invisible in the system Contacts app. Keep a
        // readable note there too, replacing only notes this app wrote.
        context.contentResolver.delete(
            ContactsContract.Data.CONTENT_URI,
            "${ContactsContract.Data.RAW_CONTACT_ID}=? AND " +
                "${ContactsContract.Data.MIMETYPE}=? AND ${ContactsContract.Data.DATA1} LIKE ?",
            arrayOf(rawId.toString(), ContactsContract.CommonDataKinds.Note.CONTENT_ITEM_TYPE, "Mithaq identity%"),
        )
        context.contentResolver.insert(
            ContactsContract.Data.CONTENT_URI,
            ContentValues().apply {
                put(ContactsContract.Data.RAW_CONTACT_ID, rawId)
                put(ContactsContract.Data.MIMETYPE, ContactsContract.CommonDataKinds.Note.CONTENT_ITEM_TYPE)
                put(
                    ContactsContract.CommonDataKinds.Note.NOTE,
                    "Mithaq identity\nName: $mithaqName\nID: $mithaqId",
                )
            },
        )
    }

    fun linkedContact(context: Context, mithaqId: String): Link? = runCatching {
        val contactId = context.contentResolver.query(
            ContactsContract.Data.CONTENT_URI,
            arrayOf(ContactsContract.Data.CONTACT_ID),
            "${ContactsContract.Data.MIMETYPE}=? AND ${ContactsContract.Data.DATA1}=?",
            arrayOf(MIME, mithaqId),
            null,
        )?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getLong(0) else null
        } ?: return null
        nameOf(context, contactId)?.let { Link(contactId, it) }
    }.getOrNull()

    /** The Mithaq ID already stored on this phone contact, if any. */
    fun storedIdentity(context: Context, phoneContactId: Long): String? = runCatching {
        context.contentResolver.query(
            ContactsContract.Data.CONTENT_URI,
            arrayOf(ContactsContract.Data.DATA1),
            "${ContactsContract.Data.CONTACT_ID}=? AND ${ContactsContract.Data.MIMETYPE}=?",
            arrayOf(phoneContactId.toString(), MIME),
            null,
        )?.use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }
    }.getOrNull()

    fun savedIdentities(context: Context): List<Saved> = runCatching {
        val result = LinkedHashMap<String, Saved>()
        context.contentResolver.query(
            ContactsContract.Data.CONTENT_URI,
            arrayOf(
                ContactsContract.Data.CONTACT_ID,
                ContactsContract.Data.DATA1,
                ContactsContract.Data.DATA2,
                ContactsContract.Data.DATA3,
            ),
            "${ContactsContract.Data.MIMETYPE}=?",
            arrayOf(MIME),
            null,
        )?.use { cursor ->
            while (cursor.moveToNext()) {
                val contactId = cursor.getLong(0)
                val mithaqId = cursor.getString(1).orEmpty()
                val publicKey = cursor.getString(2).orEmpty()
                val savedName = cursor.getString(3).orEmpty()
                if (mithaqId.isBlank() || publicKey.isBlank()) continue
                val phoneName = nameOf(context, contactId).orEmpty()
                result.putIfAbsent(
                    mithaqId,
                    Saved(
                        mithaqId = mithaqId,
                        publicKey = publicKey,
                        displayName = savedName.ifBlank { phoneName },
                        phoneName = phoneName,
                        phoneContactId = contactId,
                    ),
                )
            }
        }
        result.values.toList()
    }.getOrDefault(emptyList())

    /** Current display name of a linked phone contact. */
    fun displayName(context: Context, contactId: Long): String? = nameOf(context, contactId)

    /**
     * Writes a person's name onto a linked phone contact. Only the structured
     * name row is touched, so numbers, photos and notes stay intact.
     */
    fun rename(context: Context, contactId: Long, newName: String): Boolean = runCatching {
        val name = newName.trim()
        if (name.isEmpty()) return false
        val rawIds = mutableListOf<Long>()
        context.contentResolver.query(
            ContactsContract.RawContacts.CONTENT_URI,
            arrayOf(ContactsContract.RawContacts._ID),
            "${ContactsContract.RawContacts.CONTACT_ID}=?",
            arrayOf(contactId.toString()),
            null,
        )?.use { cursor ->
            while (cursor.moveToNext()) rawIds += cursor.getLong(0)
        }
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
