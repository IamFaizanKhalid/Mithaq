package com.iamfaizankhalid.mithaq.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.iamfaizankhalid.mithaq.core.MithaqEngine

/** Handles Allow/Block from the app access notification without opening Mithaq. */
class MithaqAccessReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val appId = intent.getStringExtra(MithaqNotifier.EXTRA_APP_ID) ?: return
        val engine = MithaqEngine.get(context)
        when (intent.action) {
            MithaqNotifier.ACTION_ALLOW -> engine.allowApplication(appId)
            MithaqNotifier.ACTION_DENY -> engine.revokeApplication(appId)
        }
        MithaqNotifier.cancelAccess(context, appId)
    }
}
