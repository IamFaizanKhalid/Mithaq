package com.iamfaizankhalid.mithaq.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Restarts the always-on Mithaq service after a reboot or app update. */
class MithaqBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED &&
            intent.action != Intent.ACTION_MY_PACKAGE_REPLACED
        ) {
            return
        }
        runCatching {
            context.startForegroundService(Intent(context, MithaqService::class.java))
        }
    }
}
