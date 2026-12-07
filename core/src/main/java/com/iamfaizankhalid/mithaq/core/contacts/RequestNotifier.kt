package com.iamfaizankhalid.mithaq.core.contacts

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.app.KeyguardManager
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings

/**
 * A local notification for an inbound contact request. No push service or
 * third party is involved; the notification is posted by the Mithaq process
 * and opens the app when tapped.
 */
class RequestNotifier(private val context: Context) {
    private val manager = context.getSystemService(NotificationManager::class.java)

    init {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            manager?.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ID,
                    "Connection requests",
                    NotificationManager.IMPORTANCE_DEFAULT,
                ).apply {
                    description = "Someone asks to connect through Mithaq"
                },
            )
        }
    }

    fun notifyRequest(contactId: String, displayName: String) {
        // The app shows a modal overlay when it is allowed to; the
        // notification is only the fallback for when it is not (or while the
        // screen is locked, where overlays are hidden).
        val keyguard = context.getSystemService(KeyguardManager::class.java)
        if (Settings.canDrawOverlays(context) && keyguard?.isKeyguardLocked != true) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        val launch = context.packageManager.getLaunchIntentForPackage(context.packageName) ?: return
        launch.flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        launch.putExtra(EXTRA_CONTACT_ID, contactId)
        val pending = PendingIntent.getActivity(
            context,
            contactId.hashCode(),
            launch,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val notification = Notification.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_notify_chat)
            .setContentTitle("Connection request")
            .setContentText("$displayName wants to connect")
            .setContentIntent(pending)
            .setAutoCancel(true)
            .setCategory(Notification.CATEGORY_SOCIAL)
            .build()
        runCatching { manager?.notify(contactId.hashCode(), notification) }
    }

    fun cancel(contactId: String) {
        runCatching { manager?.cancel(contactId.hashCode()) }
    }

    companion object {
        const val CHANNEL_ID = "contact_requests"
        const val EXTRA_CONTACT_ID = "contactId"
    }
}
