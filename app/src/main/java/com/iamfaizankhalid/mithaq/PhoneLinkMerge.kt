package com.iamfaizankhalid.mithaq

import android.util.Base64
import com.iamfaizankhalid.mithaq.core.MithaqEngine
import com.iamfaizankhalid.mithaq.core.contacts.AddContactResult

/**
 * Brings every device already saved on a selected phone contact into the
 * linked Mithaq contact. Older rows are imported through the phone-link path
 * (so an explicit link still works after a restore) and grouped under the
 * target person without removing rows from other phone contacts.
 */
object PhoneLinkMerge {
    fun merge(
        engine: MithaqEngine,
        devices: List<PhoneContacts.Device>,
        targetPersonId: String,
    ): Int {
        var linked = 0
        devices.forEach { device ->
            val deviceId = device.deviceId.trim()
            if (deviceId.isEmpty()) return@forEach
            // Existing contacts keep their approval, alias and key state. Only
            // identities missing from Mithaq are imported from the phone row.
            val contactId = engine.contacts.get(deviceId)?.contactId ?: run {
                val key = runCatching {
                    Base64.decode(device.publicKey.trim(), Base64.NO_WRAP)
                }.getOrNull() ?: return@forEach
                if (key.size != 32) return@forEach
                when (
                    val result = engine.importContact(
                        deviceId,
                        device.displayName.trim(),
                        key,
                        fromPhoneLink = true,
                    )
                ) {
                    is AddContactResult.Added -> result.contact.contactId
                    is AddContactResult.AlreadyExists -> result.contact.contactId
                    is AddContactResult.Invalid -> return@forEach
                }
            }
            if (engine.personIdOf(contactId) != targetPersonId) {
                engine.moveDeviceToPerson(contactId, targetPersonId)
            }
            linked++
        }
        return linked
    }
}
