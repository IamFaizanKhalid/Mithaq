package com.iamfaizankhalid.mithaq

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

/**
 * Shown at the top of the app while the universal shutdown switch is on, so
 * it is always obvious that Mithaq is not listening or connecting.
 */
@Composable
internal fun ConnectionsSuspendedBanner(onResume: () -> Unit) {
    Card(
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, WarningOutline),
        colors = CardDefaults.cardColors(containerColor = WarningContainer),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 6.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 14.dp, end = 6.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                painterResource(R.drawable.ic_power_settings_new),
                contentDescription = null,
                tint = WarningContent,
                modifier = Modifier.size(20.dp),
            )
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    "Connections suspended",
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    color = WarningContent,
                )
                Text(
                    "Mithaq is not listening or connecting. Identity, contacts and settings are safe.",
                    style = MaterialTheme.typography.bodySmall,
                    color = WarningContent,
                )
            }
            TextButton(onClick = onResume) {
                Text("Resume", color = WarningContent)
            }
        }
    }
}

/**
 * Persistent amber reminders at the top of the app for anything that stops
 * Mithaq from staying reachable. Each one has a direct action and disappears
 * as soon as Android reports the requirement is met.
 */
@Composable
internal fun PermissionBanners(
    notificationMissing: Boolean,
    nearbyMissing: Boolean,
    batteryOptimized: Boolean,
    overlaysAllowed: Boolean,
    installAllowed: Boolean,
    backgroundRunNeeded: Boolean,
    onAllowNotifications: () -> Unit,
    onAllowNearby: () -> Unit,
    onDisableBatteryOptimization: () -> Unit,
    onAllowOverlays: () -> Unit,
    onAllowInstall: () -> Unit,
    onOpenBackgroundSettings: () -> Unit,
    onDismissBackgroundGuidance: () -> Unit,
) {
    if (!notificationMissing && !nearbyMissing && !batteryOptimized &&
        overlaysAllowed && installAllowed && !backgroundRunNeeded
    ) {
        return
    }
    Column(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (notificationMissing) {
            PermissionBanner(
                title = "Notifications are off",
                detail = "Connection requests and the ongoing service stay hidden.",
                actionLabel = "Allow",
                onAction = onAllowNotifications,
            )
        }
        if (batteryOptimized) {
            PermissionBanner(
                title = "Battery optimization is on",
                detail = "Android may freeze Mithaq in the background and miss connections.",
                actionLabel = "Disable",
                onAction = onDisableBatteryOptimization,
            )
        }
        if (backgroundRunNeeded) {
            PermissionBanner(
                title = "Allow background running",
                detail = "In App info, allow background activity so Mithaq stays reachable.",
                actionLabel = "Open",
                onAction = onOpenBackgroundSettings,
                onDismiss = onDismissBackgroundGuidance,
            )
        }
        if (!overlaysAllowed) {
            PermissionBanner(
                title = "Display over other apps is off",
                detail = "Connection request pop-ups cannot appear over other apps.",
                actionLabel = "Allow",
                onAction = onAllowOverlays,
            )
        }
        if (!installAllowed) {
            PermissionBanner(
                title = "Install app permission is off",
                detail = "Downloaded Mithaq updates cannot be installed until this is allowed.",
                actionLabel = "Allow",
                onAction = onAllowInstall,
            )
        }
        if (nearbyMissing) {
            PermissionBanner(
                title = "Nearby devices permission is off",
                detail = "Phones around you cannot be found over Bluetooth or Wi-Fi.",
                actionLabel = "Allow",
                onAction = onAllowNearby,
            )
        }
    }
}

@Composable
private fun PermissionBanner(
    title: String,
    detail: String,
    actionLabel: String,
    onAction: () -> Unit,
    onDismiss: (() -> Unit)? = null,
) {
    Card(
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, WarningOutline),
        colors = CardDefaults.cardColors(containerColor = WarningContainer),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(start = 14.dp, end = 6.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                Icons.Filled.Warning,
                contentDescription = null,
                tint = WarningContent,
                modifier = Modifier.size(20.dp),
            )
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    title,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    color = WarningContent,
                )
                Text(
                    detail,
                    style = MaterialTheme.typography.bodySmall,
                    color = WarningContent,
                )
            }
            Spacer(Modifier.width(4.dp))
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                TextButton(onClick = onAction) {
                    Text(actionLabel, color = WarningContent)
                }
                if (onDismiss != null) {
                    TextButton(onClick = onDismiss) {
                        Text("Dismiss", color = WarningContent, style = MaterialTheme.typography.labelSmall)
                    }
                }
            }
        }
    }
}
