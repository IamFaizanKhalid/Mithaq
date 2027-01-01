package com.iamfaizankhalid.mithaq

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.iamfaizankhalid.mithaq.core.EngineSnapshot
import com.iamfaizankhalid.mithaq.core.MithaqEngine

/** The runtime permissions Mithaq needs for nearby Bluetooth discovery. */
internal fun nearbyPermissionList(): List<String> =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        listOf(
            Manifest.permission.BLUETOOTH_SCAN,
            Manifest.permission.BLUETOOTH_CONNECT,
            Manifest.permission.BLUETOOTH_ADVERTISE,
        )
    } else {
        listOf(Manifest.permission.ACCESS_FINE_LOCATION)
    }

internal fun nearbyPermissionsGranted(context: Context): Boolean =
    nearbyPermissionList().all {
        ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED
    }

/**
 * MithaqDrop's settings page. The switch stays in Privacy & security, but this
 * page spells out what the feature actually needs: Bluetooth, the nearby
 * devices permission, and display over other apps when Mithaq is not in front.
 */
@Composable
internal fun MithaqDropSettingsScreen(
    state: EngineSnapshot,
    engine: MithaqEngine,
    overlaysAllowed: Boolean,
    onDismiss: () -> Unit,
    onOpenBluetooth: () -> Unit,
    onRequestOverlay: () -> Unit,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var nearbyAllowed by remember { mutableStateOf(nearbyPermissionsGranted(context)) }
    val nearbyLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) {
        nearbyAllowed = nearbyPermissionsGranted(context)
        engine.retryBluetooth()
    }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                nearbyAllowed = nearbyPermissionsGranted(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    fun requestNearby() {
        if (nearbyAllowed) {
            onOpenBluetooth()
        } else {
            nearbyLauncher.launch(nearbyPermissionList().toTypedArray())
        }
    }

    ScreenDialog(onDismiss = onDismiss) {
        ScreenHeader("MithaqDrop", onDismiss)
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                Text(
                    "Hold two phones close to share a contact. Both devices confirm before " +
                        "anything is shared.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            item {
                SectionLabel("Requirements")
                SettingsCard {
                    SettingsLinkRow(
                        title = "Bluetooth",
                        subtitle = if (state.options.bluetooth) {
                            "On · MithaqDrop keeps Bluetooth on"
                        } else {
                            "Off · turn on Bluetooth to use MithaqDrop"
                        },
                        onClick = onOpenBluetooth,
                        iconRes = R.drawable.ic_bluetooth,
                    )
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    SettingsLinkRow(
                        title = "Nearby devices permission",
                        subtitle = if (nearbyAllowed) {
                            "Allowed"
                        } else {
                            "Not allowed · tap to allow Bluetooth discovery"
                        },
                        onClick = ::requestNearby,
                        iconRes = R.drawable.ic_bluetooth,
                    )
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    SettingsLinkRow(
                        title = "Display over other apps",
                        subtitle = if (overlaysAllowed) {
                            "Allowed · prompts can appear while Mithaq is closed"
                        } else {
                            "Not allowed · needed for prompts while Mithaq is closed"
                        },
                        onClick = onRequestOverlay,
                        iconRes = R.drawable.ic_visibility,
                    )
                }
            }
            item {
                SectionLabel("How it works")
                Text(
                    "The phone that starts a share must have Mithaq open. It scans only while " +
                        "the app is open and never in the background. The other phone can be " +
                        "in another app; display over other apps lets the approval appear " +
                        "there. A locked phone shows it after it is unlocked.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            item {
                SectionLabel("Feature")
                SettingsCard {
                    AutomationToggle(
                        title = "MithaqDrop",
                        subtitle = if (state.mithaqDrop) {
                            "On · ready for a phone held close"
                        } else {
                            "Off · turn on to share by holding phones close"
                        },
                        checked = state.mithaqDrop,
                        enabled = true,
                        onChange = { engine.setMithaqDrop(it) },
                    )
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    Text(
                        "Turning Bluetooth off turns MithaqDrop off. Mithaq stops using " +
                            "Bluetooth, but does not turn off the phone's Bluetooth radio " +
                            "because other apps may be using it.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.fillMaxWidth().padding(16.dp),
                    )
                }
            }
            item { Spacer(Modifier.height(24.dp)) }
        }
    }
}
