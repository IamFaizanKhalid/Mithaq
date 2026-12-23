package com.iamfaizankhalid.mithaq

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings as AndroidSettings
import androidx.core.content.ContextCompat

private fun Context.granted(permission: String): Boolean =
    ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED

/**
 * The runtime permissions Mithaq asks for directly when it opens. Camera,
 * phonebook and display-over-other-apps stay optional and are requested where
 * they are used, because asking for them before the user has a reason makes
 * them harder to understand.
 */
internal fun missingCorePermissions(context: Context): List<String> {
    val wanted = mutableListOf<String>()
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        if (!context.granted(Manifest.permission.POST_NOTIFICATIONS)) {
            wanted += Manifest.permission.POST_NOTIFICATIONS
        }
        if (!context.granted(Manifest.permission.NEARBY_WIFI_DEVICES)) {
            wanted += Manifest.permission.NEARBY_WIFI_DEVICES
        }
    } else if (Build.VERSION.SDK_INT in Build.VERSION_CODES.S..Build.VERSION_CODES.S_V2) {
        // Android 12 still uses location for Wi-Fi Direct discovery.
        if (!context.granted(Manifest.permission.ACCESS_FINE_LOCATION)) {
            wanted += Manifest.permission.ACCESS_FINE_LOCATION
        }
    }
    wanted += nearbyPermissionList().filterNot { context.granted(it) }
    return wanted.distinct()
}

internal fun notificationPermissionMissing(context: Context): Boolean =
    Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
        !context.granted(Manifest.permission.POST_NOTIFICATIONS)

internal fun nearbyPermissionsMissing(context: Context): Boolean =
    !nearbyPermissionsGranted(context) ||
        (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            !context.granted(Manifest.permission.NEARBY_WIFI_DEVICES)) ||
        (Build.VERSION.SDK_INT in Build.VERSION_CODES.S..Build.VERSION_CODES.S_V2 &&
            !context.granted(Manifest.permission.ACCESS_FINE_LOCATION))

internal fun isIgnoringBatteryOptimizations(context: Context): Boolean {
    val power = context.getSystemService(PowerManager::class.java) ?: return false
    return power.isIgnoringBatteryOptimizations(context.packageName)
}

internal fun canDrawOverlays(context: Context): Boolean = AndroidSettings.canDrawOverlays(context)

/**
 * Whether Android will let Mithaq hand a downloaded APK to its package
 * installer. This is the \"install unknown apps\" app-op, not a runtime
 * permission dialog, so it is granted from a settings screen.
 */
internal fun canInstallPackages(context: Context): Boolean =
    Build.VERSION.SDK_INT < Build.VERSION_CODES.O ||
        context.packageManager.canRequestPackageInstalls()

internal fun openInstallPermissionSettings(context: Context) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
        openAppDetails(context)
        return
    }
    runCatching {
        context.startActivity(
            Intent(
                AndroidSettings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:${context.packageName}"),
            ),
        )
    }.onFailure { openAppDetails(context) }
}

/** Honor/Huawei phones hide background-running controls behind their own manager. */
internal fun needsBackgroundRunGuidance(): Boolean {
    val maker = "${Build.MANUFACTURER} ${Build.BRAND}".lowercase()
    return "honor" in maker || "huawei" in maker
}

internal fun requestIgnoreBatteryOptimization(context: Context) {
    runCatching {
        context.startActivity(
            Intent(
                AndroidSettings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                Uri.parse("package:${context.packageName}"),
            ),
        )
    }.onFailure {
        runCatching {
            context.startActivity(
                Intent(AndroidSettings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS),
            )
        }
    }
}

internal fun openOverlaySettings(context: Context) {
    runCatching {
        context.startActivity(
            Intent(
                AndroidSettings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:${context.packageName}"),
            ),
        )
    }.onFailure { openAppDetails(context) }
}

internal fun openNotificationSettings(context: Context) {
    runCatching {
        context.startActivity(
            Intent(AndroidSettings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                putExtra(AndroidSettings.EXTRA_APP_PACKAGE, context.packageName)
            },
        )
    }.onFailure { openAppDetails(context) }
}

internal fun openAppDetails(context: Context) {
    runCatching {
        context.startActivity(
            Intent(
                AndroidSettings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.parse("package:${context.packageName}"),
            ),
        )
    }
}
