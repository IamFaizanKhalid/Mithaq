package com.iamfaizankhalid.mithaq

import android.Manifest
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.provider.ContactsContract
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PhoneContactsTest {
    private lateinit var context: Context
    private var rawId: Long = 0L
    private var contactId: Long = 0L
    private val permissions = listOf(
        Manifest.permission.READ_CONTACTS,
        Manifest.permission.WRITE_CONTACTS,
    )

    @Before
    fun setUp() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        context = instrumentation.targetContext
        instrumentation.uiAutomation.adoptShellPermissionIdentity(*permissions.toTypedArray())
        rawId = ContentUris.parseId(
            context.contentResolver.insert(
                ContactsContract.RawContacts.CONTENT_URI,
                ContentValues().apply {
                    put(ContactsContract.RawContacts.ACCOUNT_TYPE, "com.iamfaizankhalid.mithaq.test")
                    put(ContactsContract.RawContacts.ACCOUNT_NAME, "PhoneContactsTest")
                },
            )!!,
        )
        context.contentResolver.insert(
            ContactsContract.Data.CONTENT_URI,
            ContentValues().apply {
                put(ContactsContract.Data.RAW_CONTACT_ID, rawId)
                put(
                    ContactsContract.Data.MIMETYPE,
                    ContactsContract.CommonDataKinds.StructuredName.CONTENT_ITEM_TYPE,
                )
                put(ContactsContract.CommonDataKinds.StructuredName.DISPLAY_NAME, "Phone Contacts Test")
            },
        )
        contactId = context.contentResolver.query(
            ContactsContract.RawContacts.CONTENT_URI,
            arrayOf(ContactsContract.RawContacts.CONTACT_ID),
            "${ContactsContract.RawContacts._ID}=?",
            arrayOf(rawId.toString()),
            null,
        )?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getLong(0) else 0L
        } ?: 0L
    }

    @After
    fun tearDown() {
        val deleteUri = ContactsContract.RawContacts.CONTENT_URI.buildUpon()
            .appendQueryParameter(ContactsContract.CALLER_IS_SYNCADAPTER, "true")
            .appendQueryParameter(
                ContactsContract.RawContacts.ACCOUNT_NAME,
                "PhoneContactsTest",
            )
            .appendQueryParameter(
                ContactsContract.RawContacts.ACCOUNT_TYPE,
                "com.iamfaizankhalid.mithaq.test",
            )
            .build()
        context.contentResolver.delete(deleteUri, null, null)
        runCatching {
            InstrumentationRegistry.getInstrumentation().uiAutomation
                .dropShellPermissionIdentity()
        }
    }

    private fun countRows(mime: String): Int {
        var count = 0
        context.contentResolver.query(
            ContactsContract.Data.CONTENT_URI,
            arrayOf(ContactsContract.Data._ID),
            "${ContactsContract.Data.RAW_CONTACT_ID}=? AND ${ContactsContract.Data.MIMETYPE}=?",
            arrayOf(rawId.toString(), mime),
            null,
        )?.use { cursor -> count = cursor.count }
        return count
    }

    @Test
    fun storesEveryDeviceAsItsOwnRowAndRemovesOnlyTheChosenOne() {
        assertFalse(PhoneContacts.MIME.contains(".debug"))
        val first = PhoneContacts.Device("DEVICE-A", "KEY-A", "Phone A")
        val second = PhoneContacts.Device("DEVICE-B", "KEY-B", "Phone B")
        assertTrue(PhoneContacts.save(context, contactId, listOf(first, second)))

        val stored = PhoneContacts.savedDevices(context).filter {
            it.phoneContactId == contactId
        }
        assertEquals(setOf("DEVICE-A", "DEVICE-B"), stored.map { it.deviceId }.toSet())
        assertEquals("KEY-A", stored.first { it.deviceId == "DEVICE-A" }.publicKey)

        // Saving the same merge again must not add duplicate rows or notes.
        assertTrue(PhoneContacts.save(context, contactId, listOf(first, second)))
        assertEquals(2, countRows(PhoneContacts.MIME))
        assertEquals(1, countRows(ContactsContract.CommonDataKinds.Note.CONTENT_ITEM_TYPE))

        assertTrue(PhoneContacts.remove(context, contactId, setOf("DEVICE-A")))
        val remaining = PhoneContacts.savedDevices(context).filter {
            it.phoneContactId == contactId
        }
        assertEquals(listOf("DEVICE-B"), remaining.map { it.deviceId })
        assertEquals("KEY-B", remaining.single().publicKey)

        assertTrue(PhoneContacts.remove(context, contactId, setOf("DEVICE-B")))
        assertTrue(PhoneContacts.savedDevices(context).none { it.phoneContactId == contactId })
    }

    @Test
    fun removesAllSavedDevicesWithoutDeletingThePhoneContact() {
        val first = PhoneContacts.Device("DEVICE-A", "KEY-A", "Phone A")
        val second = PhoneContacts.Device("DEVICE-B", "KEY-B", "Phone B")
        assertTrue(PhoneContacts.save(context, contactId, listOf(first, second)))
        assertEquals(
            setOf("DEVICE-A", "DEVICE-B"),
            PhoneContacts.devices(context, contactId).map { it.deviceId }.toSet(),
        )
        val legacyMime = "vnd.android.cursor.item/com.iamfaizankhalid.mithaq.identity"
        context.contentResolver.insert(
            ContactsContract.Data.CONTENT_URI,
            ContentValues().apply {
                put(ContactsContract.Data.RAW_CONTACT_ID, rawId)
                put(ContactsContract.Data.MIMETYPE, legacyMime)
                put(ContactsContract.Data.DATA1, "LEGACY-DEVICE")
                put(ContactsContract.Data.DATA2, "OLD-KEY")
                put(ContactsContract.Data.DATA3, "Legacy Phone")
            },
        )
        assertEquals(
            setOf("DEVICE-A", "DEVICE-B", "LEGACY-DEVICE"),
            PhoneContacts.devices(context, contactId).map { it.deviceId }.toSet(),
        )

        assertTrue(PhoneContacts.removeAll(context, contactId))
        assertTrue(PhoneContacts.devices(context, contactId).isEmpty())
        assertTrue(PhoneContacts.savedDevices(context).none { it.phoneContactId == contactId })
        val stillExists = context.contentResolver.query(
            ContactsContract.RawContacts.CONTENT_URI,
            arrayOf(ContactsContract.RawContacts._ID),
            "${ContactsContract.RawContacts._ID}=?",
            arrayOf(rawId.toString()),
            null,
        )?.use { it.moveToFirst() } ?: false
        assertTrue(stillExists)
    }

    @Test
    fun readsLegacyRowsAndMigratesOnlyTheSavedDevice() {
        val legacyMime = "vnd.android.cursor.item/com.iamfaizankhalid.mithaq.debug.identity"
        fun insertLegacy(deviceId: String, key: String, name: String) {
            context.contentResolver.insert(
                ContactsContract.Data.CONTENT_URI,
                ContentValues().apply {
                    put(ContactsContract.Data.RAW_CONTACT_ID, rawId)
                    put(ContactsContract.Data.MIMETYPE, legacyMime)
                    put(ContactsContract.Data.DATA1, deviceId)
                    put(ContactsContract.Data.DATA2, key)
                    put(ContactsContract.Data.DATA3, name)
                },
            )
        }
        insertLegacy("LEGACY-DEVICE", "OLD-KEY", "Old Phone")
        insertLegacy("OTHER-DEVICE", "OTHER-KEY", "Other Phone")
        context.contentResolver.insert(
            ContactsContract.Data.CONTENT_URI,
            ContentValues().apply {
                put(ContactsContract.Data.RAW_CONTACT_ID, rawId)
                put(
                    ContactsContract.Data.MIMETYPE,
                    ContactsContract.CommonDataKinds.Note.CONTENT_ITEM_TYPE,
                )
                put(ContactsContract.CommonDataKinds.Note.NOTE, "Mithaq identity\nName: Old Phone")
            },
        )
        val beforeSave = PhoneContacts.savedDevices(context).filter {
            it.phoneContactId == contactId
        }
        assertEquals(
            setOf("LEGACY-DEVICE", "OTHER-DEVICE"),
            beforeSave.map { it.deviceId }.toSet(),
        )

        assertTrue(
            PhoneContacts.save(
                context,
                contactId,
                listOf(
                    PhoneContacts.Device("LEGACY-DEVICE", "NEW-KEY", "New Phone"),
                    PhoneContacts.Device("NEW-DEVICE", "NEW-DEVICE-KEY", "New Device"),
                ),
            ),
        )
        val afterSave = PhoneContacts.savedDevices(context).filter {
            it.phoneContactId == contactId
        }
        assertEquals(
            setOf("LEGACY-DEVICE", "NEW-DEVICE", "OTHER-DEVICE"),
            afterSave.map { it.deviceId }.toSet(),
        )
        assertEquals(
            "NEW-KEY",
            afterSave.first { it.deviceId == "LEGACY-DEVICE" }.publicKey,
        )
        assertEquals(
            "OTHER-KEY",
            afterSave.first { it.deviceId == "OTHER-DEVICE" }.publicKey,
        )

        val legacyRows = mutableListOf<String>()
        val stableRows = mutableListOf<String>()
        context.contentResolver.query(
            ContactsContract.Data.CONTENT_URI,
            arrayOf(ContactsContract.Data.MIMETYPE, ContactsContract.Data.DATA1),
            "${ContactsContract.Data.RAW_CONTACT_ID}=? AND " +
                "${ContactsContract.Data.MIMETYPE} IN (?, ?)",
            arrayOf(rawId.toString(), legacyMime, PhoneContacts.MIME),
            null,
        )?.use { cursor ->
            while (cursor.moveToNext()) {
                val target = if (cursor.getString(0) == legacyMime) legacyRows else stableRows
                target += cursor.getString(1)
            }
        }
        assertEquals(listOf("OTHER-DEVICE"), legacyRows)
        assertEquals(setOf("LEGACY-DEVICE", "NEW-DEVICE"), stableRows.toSet())

        val notes = mutableListOf<String>()
        context.contentResolver.query(
            ContactsContract.Data.CONTENT_URI,
            arrayOf(ContactsContract.CommonDataKinds.Note.NOTE),
            "${ContactsContract.Data.RAW_CONTACT_ID}=? AND ${ContactsContract.Data.MIMETYPE}=?",
            arrayOf(
                rawId.toString(),
                ContactsContract.CommonDataKinds.Note.CONTENT_ITEM_TYPE,
            ),
            null,
        )?.use { cursor ->
            while (cursor.moveToNext()) notes += cursor.getString(0).orEmpty()
        }
        assertEquals(1, notes.size)
        assertTrue(notes.single().startsWith("Mithaq devices"))
        assertTrue(notes.single().contains("LEGACY-DEVICE"))
        assertTrue(notes.single().contains("NEW-DEVICE"))
        assertTrue(notes.single().contains("OTHER-DEVICE"))
    }
}
