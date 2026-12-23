package com.iamfaizankhalid.mithaq

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build

/** Receives the result of a background [PackageInstaller] update session. */
class UpdateInstallReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != UpdateManager.ACTION_INSTALL_STATUS) return
        val status = intent.getIntExtra(
            PackageInstaller.EXTRA_STATUS,
            PackageInstaller.STATUS_FAILURE,
        )
        val message = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)
        val launchUi = intent.getBooleanExtra(UpdateManager.EXTRA_LAUNCH_INSTALL_UI, false)
        val version = intent.getStringExtra(UpdateManager.EXTRA_INSTALL_VERSION)
        val confirmIntent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(Intent.EXTRA_INTENT)
        }
        UpdateManager.onInstallSessionResult(
            context = context,
            status = status,
            message = message,
            launchUi = launchUi,
            confirmIntent = confirmIntent,
            resultVersion = version,
        )
    }
}
