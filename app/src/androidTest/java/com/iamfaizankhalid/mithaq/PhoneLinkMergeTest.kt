package com.iamfaizankhalid.mithaq

import android.Manifest
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.provider.ContactsContract
import android.util.Base64
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.iamfaizankhalid.mithaq.core.MithaqEngine
import com.iamfaizankhalid.mithaq.core.contacts.AddDeviceResult
import com.iamfaizankhalid.mithaq.core.identity.Identity
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PhoneLinkMergeTest {
    private lateinit var context: Context
    private lateinit var engine: MithaqEngine
    private var rawId: Long = 0L
    private var contactId: Long = 0L
    private val added = mutableListOf<String>()
    private val permissions = listOf(
        Manifest.permission.READ_CONTACTS,
        Manifest.permission.WRITE_CONTACTS,
    )

    @Before
    fun setUp() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        context = instrumentation.targetContext
        engine = MithaqEngine.get(context)
        instrumentation.uiAutomation.adoptShellPermissionIdentity(*permissions.toTypedArray())
        rawId = ContentUris.parseId(
            context.contentResolver.insert(
                ContactsContract.RawContacts.CONTENT_URI,
                ContentValues().apply {
                    put(ContactsContract.RawContacts.ACCOUNT_TYPE, "com.iamfaizankhalid.mithaq.test")
                    put(ContactsContract.RawContacts.ACCOUNT_NAME, "PhoneLinkMergeTest")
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
                put(ContactsContract.CommonDataKinds.StructuredName.DISPLAY_NAME, "Link Merge Test")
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
        added.forEach { id ->
            if (engine.devices.get(id) != null) engine.removeDevice(id)
        }
        val deleteUri = ContactsContract.RawContacts.CONTENT_URI.buildUpon()
            .appendQueryParameter(ContactsContract.CALLER_IS_SYNCADAPTER, "true")
            .appendQueryParameter(
                ContactsContract.RawContacts.ACCOUNT_NAME,
                "PhoneLinkMergeTest",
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

    private fun device(identity: Identity, name: String) = PhoneContacts.Device(
        deviceId = identity.contactId,
        publicKey = Base64.encodeToString(identity.publicKey, Base64.NO_WRAP),
        displayName = name,
    )

    @Test
    fun linkingImportsOlderSavedDevicesUnderTheTargetContact() {
        val target = Identity.generate()
        val olderA = Identity.generate()
        val olderB = Identity.generate()
        val olderRows = listOf(device(olderA, "Older A"), device(olderB, "Older B"))
        assertTrue(PhoneContacts.save(context, contactId, olderRows))

        val result = engine.devices.add(
            contactId = target.contactId,
            displayName = "Target",
            publicKey = target.publicKey,
            endpoint = null,
            approved = false,
            pendingOutgoing = true,
        )
        assertTrue(result is AddDeviceResult.Added)
        added += target.contactId
        added += olderA.contactId
        added += olderB.contactId
        assertTrue(
            PhoneContacts.save(
                context,
                contactId,
                listOf(device(target, "Target")),
            ),
        )

        val merged = PhoneLinkMerge.merge(
            engine,
            PhoneContacts.devices(context, contactId),
            target.contactId,
        )
        assertEquals(3, merged)
        val contact = engine.state.value.contacts
            .firstOrNull { it.localContactId == target.contactId }
        assertTrue(contact != null)
        assertEquals(
            setOf(target.contactId, olderA.contactId, olderB.contactId),
            contact!!.devices.map { it.contactId }.toSet(),
        )
        assertEquals(
            setOf(target.contactId, olderA.contactId, olderB.contactId),
            PhoneContacts.devices(context, contactId).map { it.deviceId }.toSet(),
        )
        assertEquals(false, engine.devices.get(target.contactId)?.approved)
    }
}
