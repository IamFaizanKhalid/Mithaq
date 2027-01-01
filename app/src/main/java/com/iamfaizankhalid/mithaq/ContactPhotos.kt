package com.iamfaizankhalid.mithaq

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.provider.ContactsContract
import com.iamfaizankhalid.mithaq.core.PhotoSyncMode
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest

/**
 * Applies the global contact-photo preference to a linked phone contact.
 *
 * Sync is off by default. When enabled the user picks the authoritative side:
 *  - [PhotoSyncMode.PHONE_TO_MITHAQ] imports the phone photo, and re-imports
 *    when the phone photo changes;
 *  - [PhotoSyncMode.MITHAQ_TO_PHONE] writes the Mithaq avatar, and keeps the
 *    phone photo matching it;
 *  - [PhotoSyncMode.BI_DIRECTIONAL] applies whichever side changed, and uses
 *    the phone photo when both changed independently.
 * Hashes remember what was last exchanged so provider recompression does not
 * cause a write loop.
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

    /** Contact-level photo state. Device contact-photo fields are legacy only. */
    data class Target(
        val localContactId: String,
        val phoneContactId: Long,
        val avatarPath: String,
        val avatarOrigin: String,
        val avatarSyncedHash: String,
        val avatarPhoneHash: String,
        val phonePhotoSetByUs: Boolean,
    )

    fun sync(
        context: Context,
        target: Target,
        mode: PhotoSyncMode,
    ): Sync? = runCatching {
        if (mode == PhotoSyncMode.OFF || target.phoneContactId == 0L) return null
        val phoneBytes = readPhonePhoto(context, target.phoneContactId)
        val mithaqFile = target.avatarPath
            .takeIf { it.isNotBlank() }
            ?.let(::File)
            ?.takeIf { it.isFile }
        val mithaqBytes = mithaqFile?.readBytes()
        val mithaqHash = mithaqBytes?.sha256()
        val phoneHash = phoneBytes?.sha256()

        var path = target.avatarPath
        var origin = target.avatarOrigin
        var synced = target.avatarSyncedHash
        var phonePrev = target.avatarPhoneHash
        var setByUs = target.phonePhotoSetByUs
        var changed = false

        when (mode) {
            PhotoSyncMode.PHONE_TO_MITHAQ -> {
                if (phoneBytes != null) {
                    // Removing the local avatar sticks until the phone photo
                    // itself changes.
                    val removedHere = origin == "removed" && phoneHash == phonePrev
                    val phoneChanged = phoneHash != phonePrev
                    if (!removedHere && (mithaqBytes == null || phoneChanged)) {
                        path = saveImported(context, target.localContactId, target.avatarPath, phoneBytes)
                        origin = "phone"
                        synced = phoneHash!!
                        phonePrev = phoneHash
                        setByUs = false
                        changed = true
                    }
                }
            }

            PhotoSyncMode.MITHAQ_TO_PHONE -> {
                if (mithaqBytes != null) {
                    val phoneChanged = phoneHash != phonePrev
                    val mithaqChanged = mithaqHash != synced
                    if (phoneBytes == null || mithaqChanged || phoneChanged) {
                        writePhonePhoto(context, target.phoneContactId, mithaqBytes)
                        origin = "app"
                        synced = mithaqHash!!
                        phonePrev = readPhonePhoto(context, target.phoneContactId)
                            ?.sha256() ?: mithaqHash
                        setByUs = true
                        changed = true
                    }
                }
            }

            PhotoSyncMode.BI_DIRECTIONAL -> {
                val removedHere = origin == "removed" && phoneHash == phonePrev
                val phoneChanged = phoneHash != phonePrev
                val mithaqChanged = mithaqHash != synced
                val firstSync = synced.isEmpty() && phonePrev.isEmpty()

                when {
                    phoneBytes == null && mithaqBytes == null -> Unit

                    mithaqBytes == null && phoneBytes != null -> {
                        if (!removedHere) {
                            path = saveImported(context, target.localContactId, target.avatarPath, phoneBytes)
                            origin = "phone"
                            synced = phoneHash!!
                            phonePrev = phoneHash
                            setByUs = false
                            changed = true
                        }
                    }

                    phoneBytes == null && mithaqBytes != null -> {
                        writePhonePhoto(context, target.phoneContactId, mithaqBytes)
                        origin = "app"
                        synced = mithaqHash!!
                        phonePrev = readPhonePhoto(context, target.phoneContactId)
                            ?.sha256() ?: mithaqHash
                        setByUs = true
                        changed = true
                    }

                    // On first enable, remember both sides without overwriting
                    // either photo. Later edits are then unambiguous.
                    firstSync -> {
                        synced = mithaqHash!!
                        phonePrev = phoneHash!!
                        changed = true
                    }

                    phoneChanged && !mithaqChanged -> {
                        path = saveImported(context, target.localContactId, target.avatarPath, phoneBytes!!)
                        origin = "phone"
                        synced = phoneHash!!
                        phonePrev = phoneHash
                        setByUs = false
                        changed = true
                    }

                    mithaqChanged && !phoneChanged -> {
                        writePhonePhoto(context, target.phoneContactId, mithaqBytes!!)
                        origin = "app"
                        synced = mithaqHash!!
                        phonePrev = readPhonePhoto(context, target.phoneContactId)
                            ?.sha256() ?: mithaqHash
                        setByUs = true
                        changed = true
                    }

                    phoneChanged && mithaqChanged -> {
                        // Both changed independently; the phonebook wins.
                        path = saveImported(context, target.localContactId, target.avatarPath, phoneBytes!!)
                        origin = "phone"
                        synced = phoneHash!!
                        phonePrev = phoneHash
                        setByUs = false
                        changed = true
                    }
                }
            }

            PhotoSyncMode.OFF -> Unit
        }

        Sync(path, origin, synced, phonePrev, setByUs, changed)
    }.getOrNull()

    /**
     * Copies the phone contact's current photo into Mithaq right away, even
     * when automatic phone sync is off. Used when creating a new contact from
     * an existing phone contact.
     */
    fun importFromPhone(
        context: Context,
        localContactId: String,
        previousPath: String,
        phoneContactId: Long,
    ): Sync? = runCatching {
        if (phoneContactId == 0L) return null
        val bytes = readPhonePhoto(context, phoneContactId) ?: return null
        val hash = bytes.sha256()
        val path = saveImported(context, localContactId, previousPath, bytes)
        Sync(
            path = path,
            origin = "phone",
            syncedHash = hash,
            phoneHash = hash,
            setByUs = false,
            changed = true,
        )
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
