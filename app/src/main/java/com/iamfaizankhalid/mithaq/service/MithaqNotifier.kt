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
    const val CHANNEL_SERVICE = "service"

    const val SERVICE_NOTIFICATION_ID = 1001

    const val ACTION_ALLOW = "com.iamfaizankhalid.mithaq.APP_ACCESS_ALLOW"
    const val ACTION_DENY = "com.iamfaizankhalid.mithaq.APP_ACCESS_DENY"
    const val EXTRA_APP_ID = "com.iamfaizankhalid.mithaq.extra.APP_ID"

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
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = "Keeps Mithaq available in the background"
                setShowBadge(false)
            },
        )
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
            .setColor(ContextCompat.getColor(context, R.color.ic_launcher_background))
            .setContentTitle("Mithaq is running")
            .setContentText("Your contacts and connections stay available.")
            .setContentIntent(pending)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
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
