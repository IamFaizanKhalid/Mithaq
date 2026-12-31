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
import com.iamfaizankhalid.mithaq.core.AppView
import com.iamfaizankhalid.mithaq.core.ConnectionOptions
import com.iamfaizankhalid.mithaq.core.PhotoSyncMode
import com.iamfaizankhalid.mithaq.core.ContactGroupView
import com.iamfaizankhalid.mithaq.core.ContactView
import com.iamfaizankhalid.mithaq.core.device.DeviceKind
import com.iamfaizankhalid.mithaq.core.DiagCheck
import com.iamfaizankhalid.mithaq.core.DiagStatus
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

// Add-contact, nearby and status helpers.

internal fun formatTime(epochMs: Long): String {
    if (epochMs <= 0L) return "Never"
    val now = System.currentTimeMillis()
    val delta = now - epochMs
    if (delta < 60_000) return "Just now"
    if (delta < 3_600_000) return "${delta / 60_000} min ago"
    val sameDay = java.text.SimpleDateFormat("yyyyMMdd", java.util.Locale.US)
        .format(java.util.Date(epochMs)) ==
        java.text.SimpleDateFormat("yyyyMMdd", java.util.Locale.US).format(java.util.Date(now))
    return java.text.SimpleDateFormat(if (sameDay) "'Today' HH:mm" else "d MMM, HH:mm", java.util.Locale.US)
        .format(java.util.Date(epochMs))
}

internal fun appLabelText(context: android.content.Context, appId: String): String =
    runCatching {
        val pm = context.packageManager
        pm.getApplicationLabel(pm.getApplicationInfo(appId, 0)).toString()
    }.getOrElse {
        appId.substringAfterLast('.').replaceFirstChar { it.uppercase() }
    }

@Composable
internal fun appLabel(appId: String): String {
    val context = LocalContext.current
    return remember(appId) { appLabelText(context, appId) }
}

@Composable
internal fun AppAvatar(appId: String, size: Int = 44) {
    val context = LocalContext.current
    val icon = remember(appId) { AppIcons.load(context, appId) }
    if (icon != null) {
        Image(
            bitmap = icon.asImageBitmap(),
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier.size(size.dp).clip(RoundedCornerShape(size.dp / 5)),
        )
    } else {
        Avatar(appLabel(appId), size)
    }
}

/** Opaque stream bytes exchanged with a device, as upload and download. */
internal fun trafficSummary(bytesSent: Long, bytesReceived: Long): String =
    "${formatBytes(bytesSent)} up · ${formatBytes(bytesReceived)} down"

@Composable
internal fun AddContactDialog(
    state: EngineSnapshot,
    engine: MithaqEngine,
    onDismiss: () -> Unit,
    onScanQr: () -> Unit,
    onAdded: (String, String) -> Unit,
    onNotify: (String) -> Unit,
) {
    var ip by remember { mutableStateOf(engine.localSubnetPrefix()) }
    var code by remember { mutableStateOf("") }
    var invite by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    fun addByIp() {
        val host = ip.trim()
        if (host.isEmpty()) return
        scope.launch {
            val result = engine.addByHost(host)
            if (result.added) {
                onAdded(result.contactId, result.displayName)
            } else {
                onNotify(result.message)
                if (result.contactId.isNotEmpty()) onDismiss()
            }
        }
    }

    fun joinByCode() {
        busy = true
        scope.launch {
            engine.joinWithCode(code)
                .onSuccess { outcome ->
                    if (outcome.added) {
                        engine.requestConnection(outcome.contact.contactId)
                        onAdded(outcome.contact.contactId, outcome.contact.displayName)
                    } else {
                        engine.requestConnection(outcome.contact.contactId)
                        onNotify("${outcome.contact.displayName} is already a contact")
                        onDismiss()
                    }
                }
                .onFailure { onNotify(it.message ?: "Could not use that code") }
            busy = false
        }
    }

    fun addByInvite() {
        val text = invite.trim()
        if (InviteCode.isCompact(text)) {
            if (busy) return
            busy = true
            scope.launch {
                engine.joinShareCode(text)
                    .onSuccess { outcome ->
                        engine.requestConnection(outcome.contact.contactId)
                        if (outcome.added) {
                            onAdded(outcome.contact.contactId, outcome.contact.displayName)
                        } else {
                            onNotify("${outcome.contact.displayName} is already a contact")
                            onDismiss()
                        }
                    }
                    .onFailure { onNotify(it.message ?: "Could not use that code") }
                busy = false
            }
            return
        }
        when (val result = engine.addContact(text)) {
            is AddContactResult.Added -> {
                engine.requestConnection(result.contact.contactId)
                onAdded(result.contact.contactId, result.contact.displayName)
            }
            is AddContactResult.AlreadyExists -> {
                engine.requestConnection(result.contact.contactId)
                onNotify("${result.contact.displayName} is already a contact")
                onDismiss()
            }
            is AddContactResult.Invalid -> onNotify(result.reason)
        }
    }

    DialogSurface(onDismiss = onDismiss) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                "Add a contact",
                style = MaterialTheme.typography.headlineSmall,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = onDismiss) { Text("Close") }
        }
        Spacer(Modifier.height(16.dp))
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.spacedBy(20.dp),
            contentPadding = PaddingValues(bottom = 24.dp),
        ) {
            item {
                NearbySection(
                    state = state,
                    engine = engine,
                    onScanQr = onScanQr,
                    onAdded = onAdded,
                    onNotify = onNotify,
                )
            }
            item {
                Text("Other ways to add", style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(8.dp))
                SettingsCard {
                    Column(Modifier.fillMaxWidth()) {
                        AddFieldRow(
                            label = "IP address",
                            value = ip,
                            placeholder = engine.localSubnetPrefix(),
                            action = "Add",
                            enabled = isCompleteIpAddress(ip),
                            onValueChange = { ip = it },
                            onSubmit = ::addByIp,
                        )
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        AddFieldRow(
                            label = "6-character code",
                            value = code,
                            placeholder = "AB12CD",
                            action = if (busy) "Connecting…" else "Connect",
                            enabled = code.length == 6 && !busy,
                            center = true,
                            onValueChange = {
                                code = it.uppercase()
                                    .filter { c -> c.isLetterOrDigit() }
                                    .take(6)
                            },
                            onSubmit = ::joinByCode,
                        )
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        AddFieldRow(
                            label = "Invite code",
                            value = invite,
                            placeholder = "Paste invite code",
                            action = "Add",
                            enabled = runCatching { InviteCode.parse(invite) }.isSuccess,
                            multiline = true,
                            onValueChange = { invite = it },
                            onSubmit = ::addByInvite,
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun AddFieldRow(
    label: String,
    value: String,
    placeholder: String,
    action: String,
    enabled: Boolean,
    onValueChange: (String) -> Unit,
    onSubmit: () -> Unit,
    center: Boolean = false,
    multiline: Boolean = false,
) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)) {
        Text(
            label,
            style = MaterialTheme.typography.bodyLarge,
            fontWeight = FontWeight.Medium,
        )
        Spacer(Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = value,
                onValueChange = onValueChange,
                placeholder = {
                    Text(
                        placeholder,
                        modifier = Modifier.fillMaxWidth(),
                        textAlign = if (center) TextAlign.Center else TextAlign.Start,
                    )
                },
                singleLine = !multiline,
                minLines = if (multiline) 3 else 1,
                maxLines = if (multiline) 3 else 1,
                textStyle = LocalTextStyle.current.copy(
                    textAlign = if (center) TextAlign.Center else TextAlign.Start,
                    letterSpacing = if (center) 4.sp else 0.sp,
                ),
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(10.dp))
            Button(onClick = onSubmit, enabled = enabled) { Text(action) }
        }
    }
}

/** A full IPv4 or IPv6 literal, not the partial prefix the field starts with. */
internal fun isCompleteIpAddress(value: String): Boolean {
    val host = value.trim()
    if (host.isEmpty()) return false
    if (host.contains(':')) {
        return (
            runCatching { java.net.InetAddress.getByName(host) }.getOrNull()
                is java.net.Inet6Address
            )
    }
    val parts = host.split('.')
    if (parts.size != 4) return false
    return parts.all { part ->
        part.isNotEmpty() && part.length <= 3 && part.all(Char::isDigit) &&
            (part.toIntOrNull() ?: -1) in 0..255
    }
}

/** Describes the live path: "P2P direct via …" or "Via relay: …". */
internal fun connectionLabel(contact: ContactView): String {
    if (contact.reachability == Reachability.REACHABLE) {
        return when (contact.pathKind) {
            "p2p" -> "P2P direct via ${hostOnly(contact.pathAddress.orEmpty())}"
            "relay" -> "Via relay: ${relayHost(contact.pathAddress.orEmpty())}"
            "wifi" -> "Wi-Fi · ${hostOnly(contact.pathAddress.orEmpty())}"
            "wifi_direct" -> "Wi-Fi Direct · ${hostOnly(contact.pathAddress.orEmpty())}"
            "bluetooth" -> "Bluetooth · ${contact.pathAddress.orEmpty()}"
            else -> contact.transport ?: "Connected"
        }
    }
    return when {
        contact.usesBluetooth() -> "Bluetooth · last used"
        contact.endpoint != null -> "Last used · ${contact.endpoint}"
        else -> "Not connected yet"
    }
}

internal fun hostOnly(address: String): String {
    val host = if (address.startsWith("[")) {
        address.substringAfter("[").substringBefore("]").ifEmpty { address }
    } else {
        address.substringBeforeLast(":").ifEmpty { address }
    }
    // The `%wlan0` scope is local to this phone and meaningless on screen.
    return host.substringBefore('%')
}

internal fun relayHost(url: String): String = runCatching {
    java.net.URI(url).host?.trimEnd('.')
}.getOrNull()?.takeIf { it.isNotEmpty() } ?: url

internal fun cleanRelayUrl(url: String): String {
    val host = runCatching { java.net.URI(url).host }.getOrNull() ?: return url
    val clean = host.trimEnd('.')
    return if (clean.isEmpty() || clean == host) url else url.replaceFirst(host, clean)
}

@Composable
internal fun DialogSurface(onDismiss: () -> Unit, content: @Composable () -> Unit) {
    androidx.compose.ui.window.Dialog(
        onDismissRequest = onDismiss,
        properties = FullScreenDialogProps,
    ) {
        Surface(Modifier.fillMaxSize().safeDrawingPadding(), color = MaterialTheme.colorScheme.background) {
            DialogSystemBars()
            Column(Modifier.fillMaxSize().padding(20.dp)) { content() }
        }
    }
}

internal data class NearbyEntry(
    val key: String,
    val name: String,
    val detail: String,
    val kind: DeviceKind,
    val status: String?,
    val onAdd: (() -> Unit)?,
)

internal fun nearbyStatus(contact: ContactView?): String? = when {
    contact == null -> null
    contact.pendingIncoming -> "Wants to connect"
    contact.pendingOutgoing && contact.requestQueued -> "Sending request…"
    contact.pendingOutgoing -> "Waiting for approval"
    contact.rejected -> "Request rejected"
    contact.removedByPeer || contact.keyMismatch -> "Not a contact"
    contact.blocked -> "Blocked"
    else -> "Already a contact"
}

@Composable
internal fun NearbySection(
    state: EngineSnapshot,
    engine: MithaqEngine,
    onScanQr: () -> Unit,
    onAdded: (String, String) -> Unit,
    onNotify: (String) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val nearby = state.discovered
    val lanIds = nearby.mapTo(mutableSetOf()) { it.contactId }
    // A peer found on both Wi-Fi and Bluetooth must appear once. The
    // Bluetooth tag is derived from the same public key the LAN card carries.
    val lanTags = nearby.mapNotNullTo(mutableSetOf()) { peer ->
        runCatching {
            BleTransport.tagFor(Base64.decode(peer.publicKeyBase64, Base64.NO_WRAP))
        }.getOrNull()
    }
    val seenBluetoothTags = mutableSetOf<String>()
    val entries = buildList {
        nearby.forEach { peer ->
            val existing = state.contacts.firstOrNull { it.contactId == peer.contactId }
                ?.takeIf { it.isKnownOrRequesting() }
            add(
                NearbyEntry(
                    key = "lan:${peer.contactId}",
                    name = peer.displayName,
                    detail = "LAN - ${peer.endpoint.host}",
                    kind = DeviceKind.from(peer.deviceKind, peer.displayName),
                    status = nearbyStatus(existing),
                    onAdd = if (existing == null || existing.removedByPeer ||
                        existing.keyMismatch || existing.rejected
                    ) {
                        {
                            when (engine.addNearby(peer.contactId)) {
                                "ADDED" -> onAdded(peer.contactId, peer.displayName)
                                "EXISTS" -> onNotify(
                                    "Asked ${peer.displayName} to allow the connection again",
                                )
                                "SUSPENDED" -> onNotify("Connections are suspended")
                                else -> onNotify("Could not add this device")
                            }
                        }
                    } else {
                        null
                    },
                ),
            )
        }
        state.bluetoothPeers.forEach { peer ->
            if (peer.tag in lanTags) return@forEach
            if (peer.knownContactId != null && peer.knownContactId in lanIds) {
                return@forEach
            }
            if (!seenBluetoothTags.add(peer.tag)) return@forEach
            val known = state.contacts.firstOrNull { it.contactId == peer.knownContactId }
                ?.takeIf { it.isKnownOrRequesting() }
            add(
                NearbyEntry(
                    key = "bt:${peer.mac}",
                    name = peer.displayName,
                    detail = "Bluetooth - ${peer.mac}",
                    kind = peer.kind,
                    status = nearbyStatus(known),
                    onAdd = if (known == null || known.removedByPeer ||
                        known.keyMismatch || known.rejected
                    ) {
                        {
                            scope.launch {
                                val result = engine.addBluetoothPeer(peer.tag)
                                if (result.added) {
                                    onAdded(result.contactId, result.displayName)
                                } else {
                                    onNotify(result.message)
                                }
                            }
                        }
                    } else {
                        null
                    },
                ),
            )
        }
    }
    val bluetoothHint = when {
        !state.bluetoothSupported -> "Bluetooth discovery needs Android 10 or newer."
        !state.bluetoothEnabled -> "Turn on Bluetooth to find devices without Wi-Fi."
        !state.bluetoothReady -> "Allow nearby-device access to use Bluetooth."
        else -> null
    }

    Column(Modifier.fillMaxWidth()) {
        Text("Nearby", style = MaterialTheme.typography.titleMedium)
        Text(
            "Devices on your Wi-Fi or Bluetooth appear here.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(8.dp))
        SettingsCard {
            Column(Modifier.fillMaxWidth()) {
                if (entries.isEmpty()) {
                    Text(
                        "Looking for nearby devices…",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(16.dp),
                    )
                } else {
                    entries.forEachIndexed { index, entry ->
                        if (index > 0) {
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        }
                        PeerAddRow(
                            name = entry.name,
                            detail = entry.detail,
                            kind = entry.kind,
                            status = entry.status,
                            onAdd = entry.onAdd,
                        )
                    }
                }
                if (bluetoothHint != null) {
                    if (entries.isNotEmpty()) {
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    }
                    Text(
                        bluetoothHint,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(16.dp),
                    )
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        Text(
            "Some Wi-Fi networks block direct device-to-device traffic. If the other " +
                "device never appears, open Share on it and use its hotspot instead.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(12.dp))
        OutlinedButton(
            onClick = onScanQr,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Icon(painterResource(R.drawable.ic_qr_code), contentDescription = null)
            Spacer(Modifier.width(8.dp))
            Text("Scan QR code")
        }
    }
}

@Composable
internal fun PeerAddRow(
    name: String,
    detail: String,
    kind: DeviceKind,
    status: String?,
    onAdd: (() -> Unit)?,
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        DeviceIcon(kind, size = 26)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(name, style = MaterialTheme.typography.bodyLarge)
            Text(
                detail,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (status != null) {
                Text(
                    status,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }
        if (onAdd != null) {
            TextButton(onClick = onAdd) { Text("Add") }
        }
    }
}


internal val bluetoothAddress = Regex("^([0-9A-Fa-f]{2}:){5}[0-9A-Fa-f]{2}$")

internal fun ContactView.usesBluetooth(): Boolean =
    endpoint?.substringBeforeLast(":")?.let { bluetoothAddress.matches(it) } == true

/** Identity changes are shown as a pill next to the name, never as connection status. */
internal val ContactView.showsIdChangedPill: Boolean
    get() = rotationNotice != null || rotationPill

internal val ContactGroupView.showsIdChangedPill: Boolean
    get() = devices.any { it.showsIdChangedPill }

/** True until the peer confirms it learned our identity after a restore. */
internal val ContactView.showsNotSyncedPill: Boolean
    get() = awaitingMyRotation

internal val ContactGroupView.showsNotSyncedPill: Boolean
    get() = awaitingMyRotation || devices.any { it.showsNotSyncedPill }

internal fun contactGroupStatus(group: ContactGroupView): String {
    val deviceCount = group.devices.size
    val prefix = if (deviceCount > 1) "$deviceCount devices · " else ""
    return prefix + when {
        group.unpaired -> "Not connected — pair to connect"
        group.pendingIncoming -> "Wants to connect"
        group.pendingOutgoing && group.requestQueued -> "Sending request…"
        group.pendingOutgoing -> "Waiting for approval"
        group.rejected -> "Request rejected"
        group.removedByPeer || group.keyMismatch -> "Not a contact"
        group.blocked -> "Blocked"
        group.nearby && group.reachability == Reachability.UNKNOWN -> "Nearby"
        else -> statusLabel(group.reachability)
    }
}

@Composable
internal fun contactGroupStatusColor(group: ContactGroupView): Color = when {
    group.unpaired -> MaterialTheme.colorScheme.outline
    group.pendingIncoming -> MaterialTheme.colorScheme.error
    group.pendingOutgoing -> MaterialTheme.colorScheme.tertiary
    group.rejected -> MaterialTheme.colorScheme.error
    group.removedByPeer || group.keyMismatch -> MaterialTheme.colorScheme.outline
    group.blocked -> MaterialTheme.colorScheme.outline
    else -> statusColor(group.reachability)
}

internal fun contactStatus(contact: ContactView): String = when {
    contact.unpaired -> "Not connected — pair to connect"
    contact.pendingIncoming -> "Wants to connect"
    contact.pendingOutgoing && contact.requestQueued -> "Sending request…"
    contact.pendingOutgoing -> "Waiting for approval"
    contact.rejected -> "Request rejected"
    contact.removedByPeer || contact.keyMismatch -> "Not a contact"
    contact.blocked -> "Blocked"
    contact.nearby && contact.reachability == Reachability.UNKNOWN -> "Nearby"
    else -> statusLabel(contact.reachability)
}

/**
 * A device only belongs in the contact book once the user has allowed it, or
 * when this device started the request itself. Incoming requests and declined
 * requests stay in the request queue instead of masquerading as contacts.
 */
internal fun ContactView.isInContactBook(): Boolean =
    unpaired || approved || pendingOutgoing || rejected || removedByPeer || keyMismatch ||
        (blocked && !pendingIncoming)

internal fun ContactGroupView.isInContactBook(): Boolean =
    unpaired || approved || pendingOutgoing || rejected || removedByPeer || keyMismatch ||
        (blocked && !pendingIncoming) ||
        devices.any { it.isInContactBook() }

/** Also true while the peer is waiting for our answer, so Nearby can say so. */
internal fun ContactView.isKnownOrRequesting(): Boolean =
    isInContactBook() || pendingIncoming

internal fun approvalLabel(contact: ContactView): String = when {
    contact.unpaired -> "Restored from backup — pair to connect"
    contact.pendingIncoming -> "Waiting for you"
    contact.pendingOutgoing -> "Waiting for them"
    contact.rejected -> "Request rejected"
    contact.removedByPeer -> "Removed by them"
    contact.keyMismatch -> "Key mismatch — remove and pair again"
    contact.blocked -> "Blocked"
    contact.approved -> "Allowed"
    else -> "Not approved"
}

@Composable
internal fun contactStatusColor(contact: ContactView): Color = when {
    contact.unpaired -> MaterialTheme.colorScheme.outline
    contact.pendingIncoming -> MaterialTheme.colorScheme.error
    contact.pendingOutgoing -> MaterialTheme.colorScheme.tertiary
    contact.rejected -> MaterialTheme.colorScheme.error
    contact.removedByPeer || contact.keyMismatch -> MaterialTheme.colorScheme.outline
    contact.blocked -> MaterialTheme.colorScheme.outline
    else -> statusColor(contact.reachability)
}

internal fun statusLabel(code: Int): String = when (code) {
    Reachability.REACHABLE -> "Connected"
    Reachability.CONNECTING -> "Connecting…"
    Reachability.UNREACHABLE -> "Not available"
    else -> "Not connected"
}

@Composable
internal fun statusColor(code: Int): Color = when (code) {
    Reachability.REACHABLE -> Color(0xFF2F6B4F)
    Reachability.CONNECTING -> MaterialTheme.colorScheme.tertiary
    else -> MaterialTheme.colorScheme.outlineVariant
}
