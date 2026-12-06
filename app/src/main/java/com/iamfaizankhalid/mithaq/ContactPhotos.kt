package com.iamfaizankhalid.mithaq

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.provider.ContactsContract
import com.iamfaizankhalid.mithaq.core.ContactView
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest

/**
 * Keeps a Mithaq avatar and its linked phone contact photo in sync.
 *
 * Neither side blindly overwrites the other:
 *  - a missing phone photo is filled from Mithaq;
 *  - a missing Mithaq avatar is imported from the phone;
 *  - a Mithaq edit is pushed only while the phone photo is still the one
 *    Mithaq wrote;
 *  - a phone edit is imported only while the Mithaq avatar is still the one
 *    imported from that phone.
 * Both directions are automatic; there is nothing for the user to configure.
 */
object ContactPhotos {
    data class Sync(
        val path: String,
        val origin: String,
        val syncedHash: String,
        val phoneHash: String,
        val setByUs: Boolean,
        val changed: Boolean,
    )

    fun sync(context: Context, contact: ContactView): Sync? = runCatching {
        if (contact.phoneContactId == 0L) return null
        val phoneBytes = readPhonePhoto(context, contact.phoneContactId)
        val mithaqFile = contact.avatarPath
            .takeIf { it.isNotBlank() }
            ?.let(::File)
            ?.takeIf { it.isFile }
        val mithaqBytes = mithaqFile?.readBytes()
        val mithaqHash = mithaqBytes?.sha256()
        val phoneHash = phoneBytes?.sha256()

        var path = contact.avatarPath
        var origin = contact.avatarOrigin
        var synced = contact.avatarSyncedHash
        var phonePrev = contact.avatarPhoneHash
        var setByUs = contact.phonePhotoSetByUs
        var changed = false

        when {
            mithaqBytes != null && phoneBytes == null -> {
                writePhonePhoto(context, contact.phoneContactId, mithaqBytes)
                origin = "app"
                synced = mithaqHash!!
                phonePrev = readPhonePhoto(context, contact.phoneContactId)?.sha256() ?: mithaqHash
                setByUs = true
                changed = true
            }

            mithaqBytes == null && phoneBytes != null -> {
                // A user who removed the photo on the Mithaq side means it:
                // only import again once the phone photo itself changes.
                val removedHere = origin == "removed" && phoneHash == phonePrev
                if (!removedHere) {
                    path = saveImported(context, contact.contactId, contact.avatarPath, phoneBytes)
                    origin = "phone"
                    synced = phoneHash!!
                    phonePrev = phoneHash
                    setByUs = false
                    changed = true
                }
            }

            mithaqBytes != null && phoneBytes != null -> {
                when {
                    synced.isEmpty() -> {
                        synced = mithaqHash!!
                        phonePrev = phoneHash!!
                        changed = synced != contact.avatarSyncedHash ||
                            phonePrev != contact.avatarPhoneHash
                    }

                    mithaqHash != synced && phoneHash == phonePrev && setByUs -> {
                        writePhonePhoto(context, contact.phoneContactId, mithaqBytes)
                        synced = mithaqHash!!
                        phonePrev = readPhonePhoto(context, contact.phoneContactId)
                            ?.sha256() ?: mithaqHash
                        setByUs = true
                        changed = true
                    }

                    mithaqHash == synced && phoneHash != phonePrev && origin == "phone" -> {
                        path = saveImported(context, contact.contactId, contact.avatarPath, phoneBytes)
                        synced = phoneHash!!
                        phonePrev = phoneHash
                        setByUs = false
                        changed = true
                    }
                }
            }
        }

        Sync(path, origin, synced, phonePrev, setByUs, changed)
    }.getOrNull()

    /** Hash of the phone contact's current photo, used to anchor a removal. */
    fun currentPhonePhotoHash(context: Context, contactId: Long): String =
        readPhonePhoto(context, contactId)?.sha256().orEmpty()

    private fun readPhonePhoto(context: Context, contactId: Long): ByteArray? = runCatching {
        val uri = ContentUris.withAppendedId(ContactsContract.Contacts.CONTENT_URI, contactId)
        ContactsContract.Contacts.openContactPhotoInputStream(
            context.contentResolver,
            uri,
            true,
        )?.use { it.readBytes() }?.takeIf { it.isNotEmpty() }
    }.getOrNull()

    private fun writePhonePhoto(context: Context, contactId: Long, bytes: ByteArray) {
        val resolver = context.contentResolver
        val rawId = resolver.query(
            ContactsContract.RawContacts.CONTENT_URI,
            arrayOf(ContactsContract.RawContacts._ID),
            "${ContactsContract.RawContacts.CONTACT_ID}=?",
            arrayOf(contactId.toString()),
            null,
        )?.use { cursor -> if (cursor.moveToFirst()) cursor.getLong(0) else null } ?: return

        resolver.delete(
            ContactsContract.Data.CONTENT_URI,
            "${ContactsContract.Data.RAW_CONTACT_ID}=? AND ${ContactsContract.Data.MIMETYPE}=?",
            arrayOf(rawId.toString(), ContactsContract.CommonDataKinds.Photo.CONTENT_ITEM_TYPE),
        )
        resolver.insert(
            ContactsContract.Data.CONTENT_URI,
            ContentValues().apply {
                put(ContactsContract.Data.RAW_CONTACT_ID, rawId)
                put(ContactsContract.Data.MIMETYPE, ContactsContract.CommonDataKinds.Photo.CONTENT_ITEM_TYPE)
                put(ContactsContract.Data.DATA15, bytes)
            },
        )
    }

    private fun saveImported(
        context: Context,
        contactId: String,
        previousPath: String,
        bytes: ByteArray,
    ): String {
        val dir = File(context.filesDir, "avatars").apply { mkdirs() }
        val base = contactId.replace(Regex("[^A-Za-z0-9._-]"), "_")
        dir.listFiles()
            ?.filter { it.name.startsWith("${base}_") }
            ?.forEach { it.delete() }
        val file = File(dir, "${base}_${System.currentTimeMillis()}.jpg")
        FileOutputStream(file).use { it.write(bytes) }
        if (previousPath.isNotBlank() && previousPath != file.absolutePath) {
            runCatching { File(previousPath).delete() }
        }
        return file.absolutePath
    }

    private fun ByteArray.sha256(): String =
        MessageDigest.getInstance("SHA-256").digest(this)
            .joinToString("") { "%02x".format(it) }
}
