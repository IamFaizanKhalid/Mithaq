package com.iamfaizankhalid.mithaq.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.iamfaizankhalid.mithaq.core.MithaqEngine

/** Handles Dismiss (or swipe) of a "device changed" notification. */
class MithaqDeviceChangeReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != MithaqNotifier.ACTION_DISMISS_DEVICE_CHANGE) return
        val contactId = intent.getStringExtra(MithaqNotifier.EXTRA_CONTACT_ID) ?: return
        val engine = MithaqEngine.get(context)
        engine.showRotationPill(contactId)
        MithaqNotifier.cancelDeviceChanged(context, contactId)
    }
}
