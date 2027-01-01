package com.iamfaizankhalid.mithaq

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings as AndroidSettings
import android.util.Base64
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import android.os.Bundle
import android.app.KeyguardManager
import android.hardware.biometrics.BiometricPrompt
import android.os.CancellationSignal
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.List
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.compose.runtime.DisposableEffect
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.iamfaizankhalid.mithaq.core.AppConnectionView
import com.iamfaizankhalid.mithaq.core.AppView
import com.iamfaizankhalid.mithaq.core.ConnectionOptions
import com.iamfaizankhalid.mithaq.core.PhotoSyncMode
import com.iamfaizankhalid.mithaq.core.ContactGroupView
import com.iamfaizankhalid.mithaq.core.ContactView
import com.iamfaizankhalid.mithaq.core.device.DeviceKind
import com.iamfaizankhalid.mithaq.core.DiagCheck
import com.iamfaizankhalid.mithaq.core.DiagStatus
import com.iamfaizankhalid.mithaq.core.PathView
import com.iamfaizankhalid.mithaq.core.EngineSnapshot
import com.iamfaizankhalid.mithaq.core.MithaqEngine
import com.iamfaizankhalid.mithaq.core.net.NatConfidence
import com.iamfaizankhalid.mithaq.core.net.StunServer
import com.iamfaizankhalid.mithaq.core.contacts.AddContactResult
import com.iamfaizankhalid.mithaq.core.contacts.InviteCode
import com.iamfaizankhalid.mithaq.core.identity.IdentityBackup
import com.iamfaizankhalid.mithaq.sdk.MithaqSdk
import com.iamfaizankhalid.mithaq.service.MithaqNotifier
import com.iamfaizankhalid.mithaq.service.MithaqService
import com.iamfaizankhalid.mithaq.service.RequestPopup
import com.iamfaizankhalid.mithaq.core.session.Reachability
import com.iamfaizankhalid.mithaq.core.transport.BleTransport
import com.iamfaizankhalid.mithaq.ui.BrandLink
import com.iamfaizankhalid.mithaq.ui.BrandMark
import com.iamfaizankhalid.mithaq.ui.MithaqTheme
import com.iamfaizankhalid.mithaq.ui.QrCodeImage
import com.iamfaizankhalid.mithaq.ui.QrScannerDialog
import com.iamfaizankhalid.mithaq.ui.noRippleClickable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableStateFlow
import java.text.SimpleDateFormat
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.io.File
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

// The settings tab and app lock.

@Composable
internal fun SettingsScreen(
    state: EngineSnapshot,
    engine: MithaqEngine,
    modifier: Modifier,
    onChangeName: () -> Unit,
    onNotify: (String) -> Unit,
    onOpenDiagnostics: () -> Unit,
    onOpenInternet: () -> Unit,
    onOpenBluetooth: () -> Unit,
    onOpenWifi: () -> Unit,
    onOpenBackup: () -> Unit,
    onOpenRestore: () -> Unit,
    onShareLogs: () -> Unit,
    onImportPhoneContacts: () -> Unit,
) {
    val clipboard = LocalClipboardManager.current
    val context = LocalContext.current
    val pinSet = AppLock.pinSet
    val updateState by UpdateManager.state.collectAsStateWithLifecycle()
    var autoUpdateFrequency by remember { mutableStateOf(UpdateManager.autoUpdateFrequency(context)) }
    var autoDownloadUpdates by remember { mutableStateOf(UpdateManager.autoDownloadUpdates(context)) }
    val debugEmulatedVersion = UpdateManager.debugEmulatedVersion(context)
    var showAppLock by remember { mutableStateOf(false) }
    var showMithaqDrop by remember { mutableStateOf(false) }
    val lifecycleOwner = LocalLifecycleOwner.current
    var overlaysAllowed by remember { mutableStateOf(AndroidSettings.canDrawOverlays(context)) }
    var nearbyAllowed by remember { mutableStateOf(nearbyPermissionsGranted(context)) }
    var popupsEnabled by remember { mutableStateOf(RequestPopup.isEnabled(context)) }
    var requestingOverlay by rememberSaveable { mutableStateOf(false) }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                overlaysAllowed = AndroidSettings.canDrawOverlays(context)
                nearbyAllowed = nearbyPermissionsGranted(context)
                if (requestingOverlay && overlaysAllowed) {
                    requestingOverlay = false
                    RequestPopup.setEnabled(context, true)
                    popupsEnabled = true
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    fun requestOverlayPermission() {
        requestingOverlay = true
        runCatching {
            context.startActivity(
                Intent(
                    AndroidSettings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:${context.packageName}"),
                ),
            )
        }.onFailure { requestingOverlay = false }
    }

    fun setPopups(wanted: Boolean) {
        if (!wanted) {
            RequestPopup.setEnabled(context, false)
            popupsEnabled = false
        } else if (AndroidSettings.canDrawOverlays(context)) {
            RequestPopup.setEnabled(context, true)
            popupsEnabled = true
        } else {
            requestOverlayPermission()
        }
    }

    LazyColumn(
        modifier = modifier,
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            SectionLabel("Identity")
            Column(Modifier.fillMaxWidth()) {
                SettingsCard {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        DeviceIcon(state.deviceKind, size = 36)
                        Spacer(Modifier.width(14.dp))
                        Column(Modifier.weight(1f)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    state.displayName,
                                    style = MaterialTheme.typography.titleLarge,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier.weight(1f, fill = false),
                                )
                                Spacer(Modifier.width(4.dp))
                                IconButton(
                                    onClick = onChangeName,
                                    modifier = Modifier.size(32.dp),
                                ) {
                                    Icon(
                                        painterResource(R.drawable.ic_edit),
                                        contentDescription = "Edit your name",
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                            }
                            Spacer(Modifier.height(6.dp))
                            PublicKeyPill(state.contactId) {
                                clipboard.setText(AnnotatedString(state.contactId))
                                onNotify("Public key copied")
                            }
                        }
                    }
                }
            }
        }

        item {
            SectionLabel("Privacy & security")
            SettingsCard {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        painterResource(R.drawable.ic_visibility),
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(22.dp),
                    )
                    Spacer(Modifier.width(14.dp))
                    SettingsRowLabels(
                        "Visible to nearby devices",
                        "Lets devices on the same Wi-Fi find and add you.",
                        Modifier.weight(1f),
                    )
                    Spacer(Modifier.width(10.dp))
                    Switch(
                        checked = state.nearbyVisible,
                        onCheckedChange = { engine.setDiscoverable(it) },
                    )
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Row(
                    modifier = Modifier.fillMaxWidth()
                        .clickable { setPopups(!(overlaysAllowed && popupsEnabled)) }
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        painterResource(R.drawable.ic_bell),
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(22.dp),
                    )
                    Spacer(Modifier.width(14.dp))
                    SettingsRowLabels(
                        "Connection request pop-ups",
                        when {
                            !overlaysAllowed ->
                                "Off · allow pop-ups over other apps"
                            popupsEnabled ->
                                "On · requests appear over other apps"
                            else ->
                                "Off · requests stay in notifications"
                        },
                        Modifier.weight(1f),
                    )
                    Spacer(Modifier.width(10.dp))
                    Switch(
                        checked = overlaysAllowed && popupsEnabled,
                        onCheckedChange = { setPopups(it) },
                    )
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                SettingsLinkRow(
                    title = "App lock",
                    subtitle = if (pinSet) {
                        "On · PIN required when Mithaq opens"
                    } else {
                        "Off · require a PIN to open Mithaq"
                    },
                    onClick = { showAppLock = true },
                    iconRes = R.drawable.ic_lock,
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                TransportToggle(
                    title = "MithaqDrop",
                    subtitle = when {
                        !state.mithaqDrop ->
                            "Share with a phone held close. Needs Bluetooth and display over other apps."
                        !nearbyAllowed ->
                            "On · allow Nearby devices permission so Bluetooth can work."
                        !state.options.bluetooth ->
                            "On · Bluetooth is off; turn it on to use MithaqDrop."
                        !overlaysAllowed ->
                            "On · allow display over other apps for prompts while Mithaq is closed."
                        else ->
                            "On · Bluetooth is on; prompts can appear over other apps."
                    },
                    enabled = state.mithaqDrop,
                    onEnabled = { engine.setMithaqDrop(it) },
                    onOpen = { showMithaqDrop = true },
                    iconRes = R.drawable.ic_radar,
                )
            }
        }

        item {
            SectionLabel("Connectivity")
            SettingsCard {
                TransportToggle(
                    title = "Bluetooth",
                    subtitle = "Nearby devices over Bluetooth",
                    enabled = state.options.bluetooth,
                    onEnabled = { engine.setConnectionOptions(state.options.copy(bluetooth = it)) },
                    onOpen = onOpenBluetooth,
                    iconRes = R.drawable.ic_bluetooth,
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                TransportToggle(
                    title = "Wi-Fi",
                    subtitle = "Same network and direct Wi-Fi",
                    enabled = state.options.wifi,
                    onEnabled = { engine.setConnectionOptions(state.options.copy(wifi = it)) },
                    onOpen = onOpenWifi,
                    iconRes = R.drawable.ic_wifi,
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                SettingsLinkRow(
                    title = "Internet",
                    subtitle = "Iroh, STUN, relay and pairing",
                    onClick = onOpenInternet,
                    iconRes = R.drawable.ic_globe,
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                SettingsLinkRow(
                    title = "Connection test",
                    subtitle = "Check the network and every way to connect.",
                    onClick = onOpenDiagnostics,
                    iconRes = R.drawable.ic_checklist,
                )
            }
        }

        item {
            SectionLabel("Phonebook")
            SettingsCard {
                SettingsLinkRow(
                    title = "Import contacts from the phonebook",
                    subtitle = "Find contacts that already have Mithaq device keys saved.",
                    onClick = onImportPhoneContacts,
                    iconRes = R.drawable.ic_contacts,
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                PhotoSyncSelector(
                    selected = state.photoSync,
                    onSelect = engine::setPhotoSync,
                    iconRes = R.drawable.ic_sync,
                )
            }
        }

        item {
            SectionLabel("Backup and Restore")
            SettingsCard {
                IdentityActionRow(
                    iconRes = R.drawable.ic_backup,
                    title = "Backup",
                    onClick = onOpenBackup,
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                IdentityActionRow(
                    iconRes = R.drawable.ic_restore,
                    title = "Restore",
                    onClick = onOpenRestore,
                )
            }
        }

        item {
            SectionLabel("Updates")
            SettingsCard {
                AutoUpdateSelector(
                    selected = autoUpdateFrequency,
                    onSelect = {
                        UpdateManager.setAutoUpdateFrequency(context, it)
                        autoUpdateFrequency = it
                    },
                    enabled = !BuildConfig.DEBUG || debugEmulatedVersion != null,
                    debugNote = if (BuildConfig.DEBUG) {
                        if (debugEmulatedVersion != null) {
                            "Debug · Emulating update $debugEmulatedVersion."
                        } else {
                            "Updates are disabled in debug builds."
                        }
                    } else {
                        null
                    },
                )
                if (autoUpdateFrequency != UpdateManager.AutoUpdateFrequency.OFF) {
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    AutoDownloadRow(
                        checked = autoDownloadUpdates,
                        enabled = !BuildConfig.DEBUG || debugEmulatedVersion != null,
                        onCheckedChange = {
                            UpdateManager.setAutoDownloadUpdates(context, it)
                            autoDownloadUpdates = it
                        },
                    )
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                UpdateCheckRow(
                    state = updateState,
                    debugEmulationActive = debugEmulatedVersion != null,
                    onClick = { UpdateManager.checkNow(context) },
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                IdentityActionRow(
                    iconRes = R.drawable.ic_share,
                    title = "Share app logs",
                    onClick = onShareLogs,
                )
            }
        }

        item {
            Column(
                modifier = Modifier.fillMaxWidth().padding(top = 28.dp, bottom = 24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                BrandMark(size = 56.dp)
                Spacer(Modifier.height(16.dp))
                Text("Mithaq", style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(4.dp))
                Text(
                    "Covenant · Trust · Connection",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.secondary,
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    "Version ${BuildConfig.VERSION_NAME}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }

    if (showAppLock) {
        AppLockSettingsScreen(onDismiss = { showAppLock = false })
    }
    if (showMithaqDrop) {
        MithaqDropSettingsScreen(
            state = state,
            engine = engine,
            overlaysAllowed = overlaysAllowed,
            onDismiss = { showMithaqDrop = false },
            onOpenBluetooth = onOpenBluetooth,
            onRequestOverlay = ::requestOverlayPermission,
        )
    }
}


@Composable
private fun AutoUpdateSelector(
    selected: UpdateManager.AutoUpdateFrequency,
    onSelect: (UpdateManager.AutoUpdateFrequency) -> Unit,
    enabled: Boolean,
    debugNote: String?,
) {
    var expanded by remember { mutableStateOf(false) }
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            painterResource(R.drawable.ic_sync),
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(22.dp),
        )
        Spacer(Modifier.width(14.dp))
        SettingsRowLabels(
            "Auto update checks",
            debugNote ?: selected.subtitle,
            Modifier.weight(1f),
        )
        Spacer(Modifier.width(14.dp))
        Box {
            OutlinedButton(onClick = { expanded = true }, enabled = enabled) {
                Text(selected.title)
                Spacer(Modifier.width(6.dp))
                Text("⌄")
            }
            DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                UpdateManager.AutoUpdateFrequency.entries.forEach { option ->
                    DropdownMenuItem(
                        text = {
                            Column {
                                Text(option.title)
                                Text(
                                    option.subtitle,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        },
                        onClick = {
                            onSelect(option)
                            expanded = false
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun AutoDownloadRow(
    checked: Boolean,
    enabled: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            painterResource(R.drawable.ic_download),
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(
                alpha = if (enabled) 1f else 0.5f,
            ),
            modifier = Modifier.size(22.dp),
        )
        Spacer(Modifier.width(14.dp))
        SettingsRowLabels(
            "Auto-download updates",
            "Download new releases in the background and ask to install them",
            Modifier.weight(1f),
        )
        Spacer(Modifier.width(14.dp))
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            enabled = enabled,
        )
    }
}

@Composable
private fun UpdateCheckRow(
    state: UpdateManager.UpdateUiState,
    debugEmulationActive: Boolean,
    onClick: () -> Unit,
) {
    val busy = state.phase == UpdateManager.UpdatePhase.CHECKING
    val updatesDisabled = BuildConfig.DEBUG && !debugEmulationActive
    val enabled = !busy && !updatesDisabled
    val subtitle = when {
        updatesDisabled -> "Updates are disabled in debug builds"
        state.message.isNotBlank() -> state.message
        else -> "Check GitHub for a new release"
    }
    Row(
        modifier = Modifier.fillMaxWidth()
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            painterResource(
                if (state.phase == UpdateManager.UpdatePhase.AVAILABLE) {
                    R.drawable.ic_download
                } else {
                    R.drawable.ic_refresh
                },
            ),
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(
                alpha = if (enabled) 1f else 0.5f,
            ),
            modifier = Modifier.size(22.dp),
        )
        Spacer(Modifier.width(14.dp))
        SettingsRowLabels(
            "Check for updates now",
            subtitle,
            Modifier.weight(1f),
        )
        Spacer(Modifier.width(10.dp))
        if (busy) {
            CircularProgressIndicator(
                modifier = Modifier.size(18.dp),
                strokeWidth = 2.dp,
            )
        } else {
            Text(
                "›",
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(
                    alpha = if (enabled) 1f else 0.4f,
                ),
            )
        }
    }
}

@Composable
internal fun AppLockSettingsScreen(onDismiss: () -> Unit) {
    val context = LocalContext.current
    val activity = context as? ComponentActivity
    val pinSet = AppLock.pinSet
    var biometricEnabled by remember { mutableStateOf(AppLock.isBiometricEnabled(context)) }
    val biometricsReady = remember { AppLock.biometricsReady(context) }
    var setup by remember { mutableStateOf(false) }
    var confirmOff by remember { mutableStateOf(false) }
    var warning by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    // Fingerprints changed in system settings invalidate the key; reflect the
    // auto-disable as soon as the app comes back.
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                AppLock.reconcile(context)
                biometricEnabled = AppLock.isBiometricEnabled(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    ScreenDialog(onDismiss = onDismiss) {
        ScreenHeader("App lock", onDismiss)
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                SectionLabel("PIN")
                SettingsCard {
                    Column(Modifier.fillMaxWidth().padding(16.dp)) {
                        Text(
                            if (pinSet) {
                                "Mithaq asks for your 6-digit PIN every time it comes back to the foreground."
                            } else {
                                "Require a 6-digit PIN whenever Mithaq comes back to the foreground."
                            },
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        Spacer(Modifier.height(14.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(onClick = { setup = true }) {
                                Text(if (pinSet) "Change PIN" else "Set PIN")
                            }
                            if (pinSet) {
                                TextButton(
                                    onClick = { confirmOff = true },
                                ) {
                                    Text("Turn off PIN")
                                }
                            }
                        }
                    }
                }
            }
            if (pinSet) {
                item {
                    SectionLabel("Fingerprint")
                    SettingsCard {
                        Row(
                            modifier = Modifier.fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(
                                    "Unlock with fingerprint",
                                    style = MaterialTheme.typography.bodyLarge,
                                )
                                Text(
                                    if (biometricsReady) {
                                        "Any fingerprint registered on this phone can open Mithaq."
                                    } else {
                                        "Add a fingerprint in system settings first."
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Switch(
                                checked = biometricEnabled,
                                onCheckedChange = { wanted ->
                                    error = null
                                    if (!wanted) {
                                        AppLock.disableBiometric(context)
                                        biometricEnabled = false
                                    } else if (!AppLock.biometricsReady(context)) {
                                        error = "Add a fingerprint in system settings first."
                                    } else {
                                        warning = true
                                    }
                                },
                            )
                        }
                    }
                }
            }
            item {
                Text(
                    "The PIN is kept as a salted hash on this phone. Nothing leaves the device.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            error?.let {
                item {
                    Text(
                        it,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        }
    }

    if (setup) {
        PinSetupDialog(
            requireCurrent = pinSet,
            onDismiss = { setup = false },
            onDone = { pin ->
                if (AppLock.setPin(context, pin)) {
                    setup = false
                    error = null
                } else {
                    error = "That PIN could not be saved."
                }
            },
        )
    }

    if (confirmOff) {
        PinVerifyDialog(
            title = "Turn off app lock?",
            subtitle = "Enter your current PIN to remove it.",
            onDismiss = { confirmOff = false },
            onVerified = {
                AppLock.clearAll(context)
                biometricEnabled = false
                error = null
                confirmOff = false
            },
        )
    }

    if (warning) {
        AlertDialog(
            onDismissRequest = { warning = false },
            title = { Text("Use fingerprint?") },
            text = {
                Text(
                    "Any fingerprint registered on this phone can unlock Mithaq. " +
                        "If the fingerprints on the phone change, fingerprint unlock " +
                        "is turned off automatically and the PIN is required.",
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        warning = false
                        if (activity == null) {
                            error = "Fingerprint unlock is unavailable."
                            return@TextButton
                        }
                        if (!AppLock.prepareBiometric(context)) {
                            error = "Could not set up fingerprint unlock."
                            return@TextButton
                        }
                        // Enable before the prompt so it can use the key; a
                        // failure or cancel turns the option back off.
                        AppLock.setBiometricEnabled(context, true)
                        AppLock.authenticate(
                            activity = activity,
                            onSuccess = {
                                biometricEnabled = true
                                error = null
                            },
                            onFailure = {
                                AppLock.disableBiometric(context)
                                biometricEnabled = false
                                error = it
                            },
                            onCancel = {
                                AppLock.disableBiometric(context)
                                biometricEnabled = false
                            },
                        )
                    },
                ) {
                    Text("Continue")
                }
            },
            dismissButton = {
                TextButton(onClick = { warning = false }) { Text("Cancel") }
            },
        )
    }
}
