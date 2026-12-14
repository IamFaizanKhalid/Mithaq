package com.iamfaizankhalid.mithaq

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat

private fun Context.granted(permission: String): Boolean =
    ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED

/**
 * The core permissions Mithaq needs on first open. Camera, phonebook and
 * display-over-other-apps stay optional and are requested where they are used,
 * because asking for them before the user has a reason makes them harder to
 * understand.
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

/** Plain-language groups shown before Android's own permission dialogs. */
internal fun missingPermissionSummary(context: Context): List<String> {
    val missing = missingCorePermissions(context).toSet()
    return buildList {
        val nearby = missing.any {
            it == Manifest.permission.BLUETOOTH_SCAN ||
                it == Manifest.permission.BLUETOOTH_CONNECT ||
                it == Manifest.permission.BLUETOOTH_ADVERTISE ||
                it == Manifest.permission.NEARBY_WIFI_DEVICES ||
                it == Manifest.permission.ACCESS_FINE_LOCATION
        }
        if (nearby) add("Nearby devices — find and connect to phones around you")
        if (Manifest.permission.POST_NOTIFICATIONS in missing) {
            add("Notifications — connection requests and the ongoing service")
        }
    }
}
