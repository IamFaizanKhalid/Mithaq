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

// Identity, person and contact dialogs.

@Composable
internal fun NameDialog(current: String, onDismiss: () -> Unit, onSave: (String) -> Unit) {
    var name by remember { mutableStateOf(current) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Your name") },
        text = {
            Column {
                Text(
                    "Other devices see this name when they find you.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(12.dp))
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    singleLine = true,
                    label = { Text("Name") },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onSave(name) },
                enabled = name.isNotBlank() && name != current,
            ) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
internal fun ContactNameDialog(
    current: String,
    peerName: String,
    onDismiss: () -> Unit,
    onSave: (String) -> Unit,
) {
    var name by remember { mutableStateOf(current) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Contact name") },
        text = {
            Column {
                if (peerName.isNotBlank()) {
                    Text(
                        "Their display name is $peerName.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(12.dp))
                }
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    singleLine = true,
                    label = { Text("Name") },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onSave(name) },
                enabled = name.isNotBlank() && name != current,
            ) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
internal fun PersonDialog(
    person: ContactGroupView,
    allDevices: List<ContactView>,
    bytesSent: Long,
    bytesReceived: Long,
    phoneToMithaqSync: Boolean,
    onDismiss: () -> Unit,
    onOpenDevice: (String) -> Unit,
    onRename: (String) -> Unit,
    onMoveDevice: (String) -> Unit,
    onPhotoOptions: () -> Unit,
    onLinkPhoneContact: () -> Unit,
    onUnlinkPhoneContact: () -> Unit,
    onBlockChange: (Boolean) -> Unit,
    onApprove: () -> Unit,
    onDeny: () -> Unit,
    onRequest: () -> Unit,
) {
    var editingName by remember { mutableStateOf(false) }
    var addingDevice by remember { mutableStateOf(false) }
    var confirmUnlink by remember { mutableStateOf(false) }
    val otherDevices = allDevices.filter {
        it.personId.ifBlank { it.contactId } != person.groupId
    }

    androidx.compose.ui.window.Dialog(
        onDismissRequest = onDismiss,
        properties = FullScreenDialogProps,
    ) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            DialogSystemBars()
            Column(Modifier.fillMaxSize().safeDrawingPadding()) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(onClick = onDismiss) {
                        Icon(painterResource(R.drawable.ic_arrow_back), contentDescription = "Back")
                    }
                    Text(
                        "Contact",
                        style = MaterialTheme.typography.titleLarge,
                        modifier = Modifier.weight(1f),
                    )
                }
                HorizontalDivider(
                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f),
                )
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    item {
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Box(
                                Modifier
                                    .size(96.dp)
                                    .then(
                                        if (phoneToMithaqSync) Modifier
                                        else Modifier.noRippleClickable(onClick = onPhotoOptions),
                                    ),
                                contentAlignment = Alignment.Center,
                            ) {
                                Avatar(
                                    person.displayName,
                                    size = 92,
                                    imagePath = person.avatarPath,
                                )
                            }
                            Spacer(Modifier.height(10.dp))
                            Text(
                                person.displayName,
                                style = MaterialTheme.typography.headlineSmall,
                                textAlign = TextAlign.Center,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .then(
                                        if (phoneToMithaqSync) Modifier
                                        else Modifier.clickable { editingName = true },
                                    )
                                    .padding(horizontal = 48.dp),
                            )
                            if (person.showsIdChangedPill) {
                                Spacer(Modifier.height(6.dp))
                                IdChangedPill()
                            }
                            if (person.showsNotSyncedPill) {
                                Spacer(Modifier.height(6.dp))
                                NotSyncedPill()
                            }
                            Spacer(Modifier.height(6.dp))
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Box(
                                    Modifier
                                        .size(8.dp)
                                        .background(contactGroupStatusColor(person), CircleShape),
                                )
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    contactGroupStatus(person),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            if (person.blocked) {
                                Spacer(Modifier.height(6.dp))
                                Text(
                                    "Blocked",
                                    style = MaterialTheme.typography.labelLarge,
                                    color = MaterialTheme.colorScheme.error,
                                )
                            }
                            if (person.keyMismatch) {
                                Spacer(Modifier.height(6.dp))
                                Text(
                                    "Key mismatch — remove this contact and pair again.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            if (!person.approved && !person.pendingIncoming &&
                                !person.pendingOutgoing && !person.blocked &&
                                !person.keyMismatch
                            ) {
                                Spacer(Modifier.height(14.dp))
                                Button(onClick = onRequest) {
                                    Text(
                                        if (person.rejected || person.removedByPeer) {
                                            "Request again"
                                        } else {
                                            "Send request"
                                        },
                                    )
                                }
                            }
                        }
                    }

                    if (person.pendingIncoming) {
                        item {
                            Card(
                                shape = RoundedCornerShape(20.dp),
                                border = BorderStroke(
                                    1.dp,
                                    MaterialTheme.colorScheme.secondary.copy(alpha = 0.3f),
                                ),
                                colors = CardDefaults.cardColors(
                                    containerColor = MaterialTheme.colorScheme.secondaryContainer,
                                ),
                            ) {
                                Column(Modifier.fillMaxWidth().padding(16.dp)) {
                                    Text(
                                        "Connection request",
                                        style = MaterialTheme.typography.titleMedium,
                                    )
                                    Spacer(Modifier.height(4.dp))
                                    Text(
                                        "${person.displayName} added you and wants to connect. " +
                                            "Nothing is shared until you allow it.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                                    )
                                    Spacer(Modifier.height(12.dp))
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        Button(onClick = onApprove) { Text("Allow") }
                                        OutlinedButton(onClick = onDeny) { Text("Reject") }
                                    }
                                }
                            }
                        }
                    }

                    item {
                        SectionLabel("Overview")
                        SettingsCard {
                            InfoRow("Status", contactGroupStatus(person))
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                            TrafficInfoRow(
                                "Traffic",
                                bytesSent,
                                bytesReceived,
                                person.devices.any { it.reachability == Reachability.REACHABLE },
                            )
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                            InfoRow("Last connected", formatTime(person.lastConnectedAtEpochMs))
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                            InfoRow("Added", formatTime(person.addedAtEpochMs))
                        }
                    }

                    item {
                        SettingsCard {
                            Column(Modifier.fillMaxWidth()) {
                                Row(
                                    modifier = Modifier.fillMaxWidth()
                                        .padding(start = 16.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        "Devices",
                                        style = MaterialTheme.typography.titleSmall,
                                        modifier = Modifier.weight(1f),
                                    )
                                    IconButton(onClick = { addingDevice = true }) {
                                        Icon(
                                            Icons.Filled.Add,
                                            contentDescription = "Add device",
                                        )
                                    }
                                }
                                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                                person.devices.forEach { device ->
                                    Row(
                                        modifier = Modifier.fillMaxWidth()
                                            .clickable { onOpenDevice(device.contactId) }
                                            .padding(horizontal = 16.dp, vertical = 12.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        DeviceIcon(device.deviceKind, size = 24)
                                        Spacer(Modifier.width(12.dp))
                                        Column(Modifier.weight(1f)) {
                                            Text(
                                                device.displayName,
                                                style = MaterialTheme.typography.bodyLarge,
                                                fontWeight = FontWeight.Medium,
                                            )
                                            Text(
                                                "${device.deviceKind.label} · ${contactStatus(device)}",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                        }
                                        if (device.showsIdChangedPill || device.showsNotSyncedPill) {
                                            Spacer(Modifier.width(8.dp))
                                            Column(
                                                horizontalAlignment = Alignment.End,
                                                verticalArrangement = Arrangement.spacedBy(4.dp),
                                            ) {
                                                if (device.showsIdChangedPill) IdChangedPill()
                                                if (device.showsNotSyncedPill) NotSyncedPill()
                                            }
                                        }
                                        Text(
                                            "›",
                                            style = MaterialTheme.typography.titleLarge,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }
                            }
                        }
                    }

                    item {
                        SectionLabel("Contact")
                        SettingsCard {
                            Column(Modifier.fillMaxWidth()) {
                                Row(
                                    modifier = Modifier.fillMaxWidth()
                                        .padding(horizontal = 16.dp, vertical = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Column(Modifier.weight(1f)) {
                                        Text(
                                            "Linked phone contact",
                                            style = MaterialTheme.typography.bodyLarge,
                                        )
                                        if (person.phoneContactName.isNotBlank()) {
                                            Spacer(Modifier.height(4.dp))
                                            Row(verticalAlignment = Alignment.CenterVertically) {
                                                Avatar(
                                                    person.displayName,
                                                    size = 24,
                                                    imagePath = person.avatarPath,
                                                )
                                                Spacer(Modifier.width(8.dp))
                                                Text(
                                                    person.phoneContactName,
                                                    style = MaterialTheme.typography.bodyMedium,
                                                )
                                            }
                                        } else {
                                            Spacer(Modifier.height(2.dp))
                                            Text(
                                                "Not linked",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                        }
                                    }
                                    OutlinedButton(
                                        onClick = {
                                            if (person.phoneContactName.isNotBlank()) {
                                                confirmUnlink = true
                                            } else {
                                                onLinkPhoneContact()
                                            }
                                        },
                                    ) {
                                        Text(
                                            if (person.phoneContactName.isNotBlank()) {
                                                "Unlink"
                                            } else {
                                                "Link"
                                            },
                                        )
                                    }
                                }
                                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                                Row(
                                    modifier = Modifier.fillMaxWidth()
                                        .padding(horizontal = 16.dp, vertical = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Column(Modifier.weight(1f)) {
                                        Text(
                                            "Block contact",
                                            style = MaterialTheme.typography.bodyLarge,
                                        )
                                        Text(
                                            "Stop every device that belongs to this contact.",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                    Switch(
                                        checked = person.blocked,
                                        onCheckedChange = onBlockChange,
                                    )
                                }
                            }
                        }
                    }

                    item {
                        SectionLabel("Apps we both use")
                        SettingsCard {
                            Column(Modifier.fillMaxWidth().padding(16.dp)) {
                                if (person.commonApps.isEmpty()) {
                                    Text(
                                        "No shared apps yet. Open an app that uses Mithaq to share it.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                } else {
                                    person.commonApps.forEach { appId ->
                                        Row(
                                            modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            AppAvatar(appId, size = 26)
                                            Spacer(Modifier.width(12.dp))
                                            Column(Modifier.weight(1f)) {
                                                Text(
                                                    appLabel(appId),
                                                    style = MaterialTheme.typography.bodyLarge,
                                                )
                                                Text(
                                                    appId,
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }

                    item { Spacer(Modifier.height(24.dp)) }
                }
            }
        }
    }

    if (editingName) {
        PersonNameDialog(
            current = person.displayName,
            onDismiss = { editingName = false },
            onSave = {
                onRename(it)
                editingName = false
            },
        )
    }

    if (addingDevice) {
        AddDeviceToPersonDialog(
            personName = person.displayName,
            devices = otherDevices,
            onDismiss = { addingDevice = false },
            onPick = {
                onMoveDevice(it.contactId)
                addingDevice = false
            },
        )
    }

    if (confirmUnlink) {
        AlertDialog(
            onDismissRequest = { confirmUnlink = false },
            title = { Text("Unlink phone contact?") },
            text = {
                Text(
                    "The contact keeps its current name and photo, but its saved Mithaq " +
                        "device keys are removed and it stops syncing with " +
                        "${person.phoneContactName}.",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmUnlink = false
                    onUnlinkPhoneContact()
                }) { Text("Unlink") }
            },
            dismissButton = {
                TextButton(onClick = { confirmUnlink = false }) { Text("Cancel") }
            },
        )
    }
}

@Composable
internal fun DeviceNameDialog(
    current: String,
    advertised: String,
    onDismiss: () -> Unit,
    onSave: (String) -> Unit,
) {
    var name by remember { mutableStateOf(current) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Device name") },
        text = {
            Column {
                Text(
                    "This name is saved on this device only. It is not sent to the other side.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (advertised.isNotBlank() && advertised != current) {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "Their advertised name is $advertised.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Spacer(Modifier.height(12.dp))
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    singleLine = true,
                    label = { Text("Name") },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onSave(name.trim()) },
                enabled = name.isNotBlank() && name.trim() != current,
            ) { Text("Save") }
        },
        dismissButton = {
            Row {
                if (current != advertised && advertised.isNotBlank()) {
                    TextButton(onClick = { onSave("") }) { Text("Reset") }
                }
                TextButton(onClick = onDismiss) { Text("Cancel") }
            }
        },
    )
}

@Composable
internal fun PersonNameDialog(current: String, onDismiss: () -> Unit, onSave: (String) -> Unit) {
    var name by remember { mutableStateOf(current) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Person name") },
        text = {
            Column {
                Text(
                    "This name is local to this device. It is not sent to the other side.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(12.dp))
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    singleLine = true,
                    label = { Text("Name") },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onSave(name) },
                enabled = name.isNotBlank(),
            ) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
internal fun AddDeviceToPersonDialog(
    personName: String,
    devices: List<ContactView>,
    onDismiss: () -> Unit,
    onPick: (ContactView) -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Add device to $personName") },
        text = {
            if (devices.isEmpty()) {
                Text(
                    "No other devices are available to add yet.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            LazyColumn(Modifier.heightIn(max = 360.dp)) {
                items(devices, key = { it.contactId }) { device ->
                    Row(
                        modifier = Modifier.fillMaxWidth()
                            .clickable { onPick(device) }
                            .padding(vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        DeviceIcon(device.deviceKind, size = 24)
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(device.displayName, style = MaterialTheme.typography.bodyLarge)
                            Text(
                                "${device.deviceKind.label} · currently under ${device.personName}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        },
    )
}

@Composable
internal fun ContactDialog(
    contact: ContactView,
    personName: String,
    personAvatarPath: String,
    personDeviceCount: Int,
    commonApps: List<String>,
    otherPeople: List<ContactGroupView>,
    engine: MithaqEngine,
    onDismiss: () -> Unit,
    onNotify: (String) -> Unit,
    onMoveToPerson: (String) -> Unit,
    onMoveToNewContact: () -> Unit,
    onApprove: () -> Unit,
    onDeny: () -> Unit,
    onRequest: () -> Unit,
    bytesSent: Long,
    bytesReceived: Long,
) {
    val context = LocalContext.current
    var confirmRemove by remember { mutableStateOf(false) }
    var moving by remember { mutableStateOf(false) }
    var editingName by remember { mutableStateOf(false) }
    androidx.compose.ui.window.Dialog(
        onDismissRequest = onDismiss,
        properties = FullScreenDialogProps,
    ) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            DialogSystemBars()
            Column(Modifier.fillMaxSize().safeDrawingPadding()) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(onClick = onDismiss) {
                        Icon(painterResource(R.drawable.ic_arrow_back), contentDescription = "Back")
                    }
                    Text(
                        "Device",
                        style = MaterialTheme.typography.titleLarge,
                        modifier = Modifier.weight(1f),
                    )
                    IconButton(onClick = { confirmRemove = true }) {
                        Icon(
                            painterResource(R.drawable.ic_delete),
                            contentDescription = "Remove device",
                            tint = MaterialTheme.colorScheme.error,
                        )
                    }
                }
                HorizontalDivider(
                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f),
                )
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    contact.rotationNotice?.let { notice ->
                        item {
                            Card(
                                border = BorderStroke(1.dp, WarningOutline),
                                colors = CardDefaults.cardColors(
                                    containerColor = WarningContainer,
                                ),
                            ) {
                                Column(Modifier.fillMaxWidth().padding(14.dp)) {
                                    Text(
                                        "${contact.displayName} moved to a new identity",
                                        style = MaterialTheme.typography.titleSmall,
                                        color = WarningContent,
                                    )
                                    Spacer(Modifier.height(6.dp))
                                    Text(
                                        "They restored from a backup and announced a new " +
                                            "identity key. Old fingerprint: " +
                                            "${notice.oldFingerprint}\n" +
                                            "New fingerprint: ${notice.newFingerprint}\n" +
                                            "The old key stays unusable on this device and " +
                                            "is deleted after you tap OK.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = WarningContent,
                                    )
                                    Spacer(Modifier.height(8.dp))
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        TextButton(
                                            onClick = {
                                                engine.dismissRotationNotice(
                                                    contact.contactId,
                                                )
                                                MithaqNotifier.cancelDeviceChanged(
                                                    context,
                                                    contact.contactId,
                                                )
                                            },
                                        ) { Text("OK", color = WarningContent) }
                                        TextButton(
                                            onClick = {
                                                engine.rejectRotation(contact.contactId)
                                                onNotify("Contact removed")
                                                onDismiss()
                                            },
                                        ) {
                                            Text(
                                                "This wasn't ${contact.displayName}",
                                                color = WarningContent,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                    item {
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            DeviceIcon(contact.deviceKind, size = 22)
                            Spacer(Modifier.height(10.dp))
                            Text(
                                contact.displayName,
                                style = MaterialTheme.typography.headlineSmall,
                                textAlign = TextAlign.Center,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(10.dp))
                                    .clickable { editingName = true }
                                    .padding(horizontal = 10.dp, vertical = 2.dp),
                            )
                            if (contact.showsIdChangedPill) {
                                Spacer(Modifier.height(6.dp))
                                IdChangedPill()
                            }
                            if (contact.showsNotSyncedPill) {
                                Spacer(Modifier.height(6.dp))
                                NotSyncedPill()
                            }
                            Spacer(Modifier.height(6.dp))
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Box(
                                    Modifier.size(8.dp)
                                        .background(contactStatusColor(contact), CircleShape),
                                )
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    contactStatus(contact),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            if (contact.keyMismatch) {
                                Spacer(Modifier.height(6.dp))
                                Text(
                                    "Key mismatch — remove this contact and pair again.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            if (!contact.pendingIncoming && !contact.pendingOutgoing &&
                                !contact.blocked
                            ) {
                                if (!contact.approved && !contact.keyMismatch) {
                                    Spacer(Modifier.height(14.dp))
                                    Button(onClick = onRequest) {
                                        Text(
                                            if (contact.rejected || contact.removedByPeer) {
                                                "Request again"
                                            } else {
                                                "Send request"
                                            },
                                        )
                                    }
                                } else if (!contact.approved) {
                                    Unit
                                } else if (contact.paths.isEmpty()) {
                                    Spacer(Modifier.height(14.dp))
                                    Button(
                                        onClick = {
                                            engine.requestReachability(
                                                contact.contactId,
                                                force = true,
                                                announce = true,
                                            )
                                        },
                                    ) { Text("Connect") }
                                }
                            }
                        }
                    }

                    item {
                        SectionLabel("Contact")
                        SettingsCard {
                            Row(
                                modifier = Modifier.fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Avatar(
                                    personName,
                                    size = 40,
                                    imagePath = personAvatarPath,
                                )
                                Spacer(Modifier.width(12.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        personName,
                                        style = MaterialTheme.typography.bodyLarge,
                                        fontWeight = FontWeight.Medium,
                                    )
                                    Text(
                                        if (personDeviceCount == 1) "1 device in this contact"
                                        else "$personDeviceCount devices in this contact",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                OutlinedButton(onClick = { moving = true }) { Text("Change") }
                            }
                        }
                    }

                    if (contact.pendingIncoming) {
                        item {
                            Card(
                                shape = RoundedCornerShape(20.dp),
                                border = BorderStroke(
                                    1.dp,
                                    MaterialTheme.colorScheme.secondary.copy(alpha = 0.3f),
                                ),
                                colors = CardDefaults.cardColors(
                                    containerColor = MaterialTheme.colorScheme.secondaryContainer,
                                ),
                            ) {
                                Column(Modifier.fillMaxWidth().padding(16.dp)) {
                                    Text(
                                        "Connection request",
                                        style = MaterialTheme.typography.titleMedium,
                                    )
                                    Spacer(Modifier.height(4.dp))
                                    Text(
                                        "${contact.displayName} wants to connect. Nothing is " +
                                            "shared until you allow it.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                                    )
                                    Spacer(Modifier.height(12.dp))
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        Button(onClick = onApprove) { Text("Allow") }
                                        OutlinedButton(onClick = onDeny) { Text("Reject") }
                                    }
                                }
                            }
                        }
                    }

                    item {
                        SectionLabel("Connection")
                        SettingsCard {
                            InfoRow("Status", contactStatus(contact))
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                            TrafficInfoRow(
                                "Traffic",
                                bytesSent,
                                bytesReceived,
                                contact.reachability == Reachability.REACHABLE,
                            )
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)) {
                                if (contact.paths.isEmpty()) {
                                    val lastPath = contact.lastPath
                                    if (lastPath != null) {
                                        Text(
                                            "Last connected path",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                        Spacer(Modifier.height(8.dp))
                                        PathRow(lastPath)
                                    } else {
                                        Text(
                                            "No live path right now",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                } else {
                                    contact.paths.forEachIndexed { index, path ->
                                        if (index > 0) {
                                            HorizontalDivider(
                                                color = MaterialTheme.colorScheme.outlineVariant,
                                                modifier = Modifier.padding(vertical = 8.dp),
                                            )
                                        }
                                        PathRow(path)
                                    }
                                }
                            }
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                            InfoRow("Last connected", formatTime(contact.lastConnectedAtEpochMs))
                        }
                    }

                    item {
                        SectionLabel("Apps we both use")
                        SettingsCard {
                            Column(Modifier.fillMaxWidth().padding(16.dp)) {
                                if (commonApps.isEmpty()) {
                                    Text(
                                        "No shared apps yet. Open an app that uses Mithaq to share it.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                } else {
                                    commonApps.forEach { appId ->
                                        Row(
                                            modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            AppAvatar(appId, size = 26)
                                            Spacer(Modifier.width(12.dp))
                                            Column(Modifier.weight(1f)) {
                                                Text(
                                                    appLabel(appId),
                                                    style = MaterialTheme.typography.bodyLarge,
                                                )
                                                Text(
                                                    appId,
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }

                    item {
                        SectionLabel("Details")
                        SettingsCard {
                            InfoRow("Added", formatTime(contact.addedAtEpochMs))
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                            InfoRow("Connection", approvalLabel(contact))
                            if (contact.pendingIncoming && contact.requestedAtEpochMs > 0) {
                                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                                InfoRow("Requested", formatTime(contact.requestedAtEpochMs))
                            }
                        }
                    }

                    item { Spacer(Modifier.height(24.dp)) }
                }
            }
        }
    }
    if (confirmRemove) {
        AlertDialog(
            onDismissRequest = { confirmRemove = false },
            title = { Text("Remove device?") },
            text = {
                Text(
                    "This removes ${contact.displayName} from Mithaq and closes its connection. " +
                        "Other devices in the contact are not affected.",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmRemove = false
                    engine.removeContact(contact.contactId)
                    onNotify("Device removed")
                    onDismiss()
                }) { Text("Remove", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { confirmRemove = false }) { Text("Cancel") }
            },
        )
    }

    if (moving) {
        ContactPickerDialog(
            title = "Move ${contact.displayName}",
            explanation = "Choose a contact to move this device into, or create a new " +
                "contact for it. It leaves $personName either way.",
            people = otherPeople,
            actionLabel = "Create a new contact",
            onAction = {
                moving = false
                onMoveToNewContact()
            },
            onDismiss = { moving = false },
            onPick = {
                moving = false
                onMoveToPerson(it.groupId)
            },
        )
    }

    if (editingName) {
        DeviceNameDialog(
            current = contact.displayName,
            advertised = contact.peerDisplayName,
            onDismiss = { editingName = false },
            onSave = { name ->
                engine.setContactAlias(contact.contactId, name)
                editingName = false
            },
        )
    }
}

@Composable
internal fun ContactPickerDialog(
    title: String,
    explanation: String,
    people: List<ContactGroupView>,
    actionLabel: String = "",
    onAction: (() -> Unit)? = null,
    secondaryActionLabel: String = "",
    onSecondaryAction: (() -> Unit)? = null,
    onSkip: (() -> Unit)? = null,
    onDismiss: () -> Unit,
    onPick: (ContactGroupView) -> Unit,
) {
    var query by remember { mutableStateOf("") }
    val needle = query.trim()
    val filtered = people.filter {
        needle.isEmpty() || it.displayName.contains(needle, ignoreCase = true)
    }

    androidx.compose.ui.window.Dialog(
        onDismissRequest = onDismiss,
        properties = FullScreenDialogProps,
    ) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            DialogSystemBars()
            Column(Modifier.fillMaxSize().safeDrawingPadding().imePadding()) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(onClick = onDismiss) {
                        Icon(painterResource(R.drawable.ic_arrow_back), contentDescription = "Back")
                    }
                    Text(
                        title,
                        style = MaterialTheme.typography.titleLarge,
                        modifier = Modifier.weight(1f),
                    )
                    if (onSkip != null) {
                        TextButton(onClick = onSkip) {
                            Text(
                                "Skip",
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                    }
                }
                Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
                    Text(
                        explanation,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(10.dp))
                    SearchField(
                        value = query,
                        onValueChange = { query = it },
                        placeholder = "Search contacts",
                    )
                }
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                ) {
                    if (onAction != null) {
                        item {
                            Row(
                                modifier = Modifier.fillMaxWidth()
                                    .clickable { onAction() }
                                    .padding(vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(
                                    Icons.Filled.Add,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(20.dp),
                                )
                                Spacer(Modifier.width(12.dp))
                                Text(
                                    actionLabel,
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                            }
                            HorizontalDivider(
                                color = MaterialTheme.colorScheme.outlineVariant,
                            )
                        }
                    }
                    if (onSecondaryAction != null) {
                        item {
                            Row(
                                modifier = Modifier.fillMaxWidth()
                                    .clickable { onSecondaryAction() }
                                    .padding(vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(
                                    Icons.Filled.Person,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(20.dp),
                                )
                                Spacer(Modifier.width(12.dp))
                                Text(
                                    secondaryActionLabel,
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                            }
                            HorizontalDivider(
                                color = MaterialTheme.colorScheme.outlineVariant,
                            )
                        }
                    }
                    items(filtered, key = { it.groupId }) { person ->
                        Row(
                            modifier = Modifier.fillMaxWidth()
                                .clickable { onPick(person) }
                                .padding(vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Avatar(
                                person.displayName,
                                size = 36,
                                imagePath = person.avatarPath,
                            )
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text(
                                    person.displayName,
                                    style = MaterialTheme.typography.bodyLarge,
                                    fontWeight = FontWeight.Medium,
                                )
                                Text(
                                    "${person.devices.size} " +
                                        (if (person.devices.size == 1) "device" else "devices") +
                                        " · " + contactGroupStatus(person),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                    if (filtered.isEmpty()) {
                        item {
                            Text(
                                "No contacts match your search.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(vertical = 12.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}
