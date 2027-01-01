package com.iamfaizankhalid.mithaq.service

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.iamfaizankhalid.mithaq.MainActivity
import com.iamfaizankhalid.mithaq.R
import com.iamfaizankhalid.mithaq.sdk.MithaqSdk

/** Notifications for the always-on service and for app access requests. */
object MithaqNotifier {
    const val CHANNEL_ACCESS = "app_access"
    const val CHANNEL_DEVICE_CHANGES = "device_changes"
    const val CHANNEL_UPDATES = "app_updates"
    const val CHANNEL_SERVICE = "service_min"
    private const val CHANNEL_SERVICE_LEGACY = "service"

    const val SERVICE_NOTIFICATION_ID = 1001
    const val UPDATE_NOTIFICATION_ID = 5001

    const val ACTION_ALLOW = "com.iamfaizankhalid.mithaq.APP_ACCESS_ALLOW"
    const val ACTION_DENY = "com.iamfaizankhalid.mithaq.APP_ACCESS_DENY"
    const val ACTION_DISMISS_DEVICE_CHANGE =
        "com.iamfaizankhalid.mithaq.DEVICE_CHANGE_DISMISS"
    const val EXTRA_APP_ID = "com.iamfaizankhalid.mithaq.extra.APP_ID"
    const val EXTRA_CONTACT_ID = "contactId"

    fun appLabel(context: Context, appId: String): String =
        runCatching {
            val pm = context.packageManager
            pm.getApplicationLabel(pm.getApplicationInfo(appId, 0)).toString()
        }.getOrElse {
            appId.substringAfterLast('.').replaceFirstChar { it.uppercase() }
        }

    fun ensureChannels(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_SERVICE,
                "Mithaq service",
                NotificationManager.IMPORTANCE_MIN,
            ).apply {
                description = "Keeps Mithaq available in the background"
                setShowBadge(false)
                enableVibration(false)
                setSound(null, null)
            },
        )
        // Importance cannot be lowered on an existing channel, so move off
        // the old low-importance service channel instead of updating it.
        if (manager.getNotificationChannel(CHANNEL_SERVICE_LEGACY) != null) {
            manager.deleteNotificationChannel(CHANNEL_SERVICE_LEGACY)
        }
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ACCESS,
                "App access requests",
                NotificationManager.IMPORTANCE_HIGH,
            ).apply {
                description = "Apps asking to use Mithaq contacts and connections"
                enableVibration(true)
            },
        )
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_DEVICE_CHANGES,
                "Device changes",
                NotificationManager.IMPORTANCE_HIGH,
            ).apply {
                description = "A contact reported that they changed their device"
                enableVibration(true)
            },
        )
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_UPDATES,
                "App updates",
                NotificationManager.IMPORTANCE_HIGH,
            ).apply {
                description = "Mithaq update downloads and install prompts"
                enableVibration(false)
            },
        )
    }

    fun serviceNotification(context: Context): Notification {
        val open = Intent(context, MainActivity::class.java).addFlags(
            Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP,
        )
        val pending = PendingIntent.getActivity(
            context,
            0,
            open,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(context, CHANNEL_SERVICE)
            .setSmallIcon(R.drawable.ic_mithaq_notification)
            .setShowWhen(false)
            .setContentIntent(pending)
            .setOngoing(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .build()
    }

    fun notifyAccessRequest(context: Context, appId: String) {
        ensureChannels(context)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        val label = appLabel(context, appId)
        val open = Intent(context, MainActivity::class.java)
            .putExtra(MithaqSdk.EXTRA_TAB, MithaqSdk.TAB_APPS)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        val content = PendingIntent.getActivity(
            context,
            appId.hashCode(),
            open,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val allow = action(context, appId, ACTION_ALLOW, "Allow")
        val deny = action(context, appId, ACTION_DENY, "Block")
        val notification = NotificationCompat.Builder(context, CHANNEL_ACCESS)
            .setSmallIcon(R.drawable.ic_mithaq_notification)
            .setContentTitle("Allow $label?")
            .setContentText("$label wants to see your contacts and open connections.")
            .setStyle(
                NotificationCompat.BigTextStyle()
                    .bigText("$label wants to see your contacts and open connections. Nothing is shared until you allow it."),
            )
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setAutoCancel(true)
            .setContentIntent(content)
            .addAction(0, "Allow", allow)
            .addAction(0, "Block", deny)
            .build()
        context.getSystemService(NotificationManager::class.java)
            ?.notify(accessNotificationId(appId), notification)
    }

    fun cancelAccess(context: Context, appId: String) {
        context.getSystemService(NotificationManager::class.java)
            ?.cancel(accessNotificationId(appId))
    }

    /**
     * Announces that a contact restored from backup and changed key. Returns false when
     * notifications are not permitted so the caller can fall back to the list
     * pill instead of silently dropping the alert.
     */
    fun notifyDeviceChanged(
        context: Context,
        contactId: String,
        displayName: String,
    ): Boolean {
        ensureChannels(context)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            return false
        }
        val manager = context.getSystemService(NotificationManager::class.java) ?: return false
        val reviewIntent = Intent(context, MainActivity::class.java)
            .putExtra(EXTRA_CONTACT_ID, contactId)
            .addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP,
            )
        val review = PendingIntent.getActivity(
            context,
            ("review:$contactId").hashCode(),
            reviewIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val dismiss = PendingIntent.getBroadcast(
            context,
            ("dismiss:$contactId").hashCode(),
            Intent(context, MithaqDeviceChangeReceiver::class.java)
                .setAction(ACTION_DISMISS_DEVICE_CHANGE)
                .putExtra(EXTRA_CONTACT_ID, contactId),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val name = displayName.ifBlank { "A contact" }
        val text =
            "They announced a new identity key. Open Mithaq to review it."
        val notification = NotificationCompat.Builder(context, CHANNEL_DEVICE_CHANGES)
            .setSmallIcon(R.drawable.ic_mithaq_notification)
            .setColor(android.graphics.Color.rgb(224, 181, 74))
            .setContentTitle("$name has changed their device")
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_SOCIAL)
            .setAutoCancel(true)
            .setContentIntent(review)
            .setDeleteIntent(dismiss)
            .addAction(0, "Dismiss", dismiss)
            .addAction(0, "Review", review)
            .build()
        return runCatching {
            manager.notify(deviceChangedNotificationId(contactId), notification)
            true
        }.getOrDefault(false)
    }

    fun cancelDeviceChanged(context: Context, contactId: String) {
        context.getSystemService(NotificationManager::class.java)
            ?.cancel(deviceChangedNotificationId(contactId))
    }

    /**
     * Posts one notification for an available release and returns true when
     * it was actually shown. Tapping it opens Mithaq, which then shows the
     * in-app update popup.
     */
    fun notifyUpdateAvailable(
        context: Context,
        version: String,
        downloaded: Boolean = false,
    ): Boolean {
        ensureChannels(context)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            return false
        }
        val manager = context.getSystemService(NotificationManager::class.java) ?: return false
        val open = Intent(context, MainActivity::class.java).addFlags(
            Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_CLEAR_TOP or
                Intent.FLAG_ACTIVITY_SINGLE_TOP,
        )
        val pending = PendingIntent.getActivity(
            context,
            UPDATE_NOTIFICATION_ID,
            open,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val title = if (downloaded) "Update ready to install" else "Mithaq update available"
        val text = if (downloaded) {
            "Mithaq $version is downloaded. Tap to install."
        } else {
            "Mithaq $version is available. Tap to view."
        }
        val notification = NotificationCompat.Builder(context, CHANNEL_UPDATES)
            .setSmallIcon(R.drawable.ic_mithaq_notification)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_SYSTEM)
            .setAutoCancel(true)
            .setContentIntent(pending)
            .build()
        return runCatching {
            manager.notify(UPDATE_NOTIFICATION_ID, notification)
            true
        }.getOrDefault(false)
    }

    fun cancelUpdate(context: Context) {
        context.getSystemService(NotificationManager::class.java)
            ?.cancel(UPDATE_NOTIFICATION_ID)
    }

    private fun deviceChangedNotificationId(contactId: String): Int =
        4000 + contactId.hashCode()

    private fun accessNotificationId(appId: String): Int = 2000 + appId.hashCode()

    private fun action(
        context: Context,
        appId: String,
        action: String,
        title: String,
    ): PendingIntent {
        val intent = Intent(context, MithaqAccessReceiver::class.java)
            .setAction(action)
            .putExtra(EXTRA_APP_ID, appId)
        return PendingIntent.getBroadcast(
            context,
            (appId + action).hashCode(),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }
}
