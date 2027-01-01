package com.iamfaizankhalid.mithaq

import android.util.Base64
import com.iamfaizankhalid.mithaq.core.MithaqEngine
import com.iamfaizankhalid.mithaq.core.contacts.AddDeviceResult

/**
 * Brings every device already saved on a selected phone contact into the
 * linked Mithaq contact. Older rows are imported through the phone-link path
 * (so an explicit link still works after a restore) and placed under the
 * target contact without removing rows from other phone contacts.
 */
object PhoneLinkMerge {
    fun merge(
        engine: MithaqEngine,
        devices: List<PhoneContacts.Device>,
        targetContactId: String,
    ): Int {
        var linked = 0
        devices.forEach { device ->
            val deviceId = device.deviceId.trim()
            if (deviceId.isEmpty()) return@forEach
            // Existing contacts keep their approval, alias and key state. Only
            // identities missing from Mithaq are imported from the phone row.
            val contactId = engine.devices.get(deviceId)?.contactId ?: run {
                val key = runCatching {
                    Base64.decode(device.publicKey.trim(), Base64.NO_WRAP)
                }.getOrNull() ?: return@forEach
                if (key.size != 32) return@forEach
                when (
                    val result = engine.importDevice(
                        deviceId,
                        device.displayName.trim(),
                        key,
                        fromPhoneLink = true,
                    )
                ) {
                    is AddDeviceResult.Added -> result.device.contactId
                    is AddDeviceResult.AlreadyExists -> result.device.contactId
                    is AddDeviceResult.Invalid -> return@forEach
                }
            }
            if (engine.localContactIdOf(contactId) != targetContactId) {
                engine.moveDeviceToContact(contactId, targetContactId)
            }
            linked++
        }
        return linked
    }
}
