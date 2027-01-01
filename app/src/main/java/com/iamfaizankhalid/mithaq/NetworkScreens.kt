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
import androidx.compose.foundation.selection.toggleable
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
import androidx.compose.material.icons.filled.AccountCircle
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
import androidx.compose.runtime.key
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
import androidx.compose.ui.semantics.Role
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
import com.iamfaizankhalid.mithaq.core.ContactView
import com.iamfaizankhalid.mithaq.core.DeviceView
import com.iamfaizankhalid.mithaq.core.device.DeviceKind
import com.iamfaizankhalid.mithaq.core.endpoint.DhtNode
import com.iamfaizankhalid.mithaq.core.DiagCheck
import com.iamfaizankhalid.mithaq.core.DiagStatus
import com.iamfaizankhalid.mithaq.core.PathView
import com.iamfaizankhalid.mithaq.core.EngineSnapshot
import com.iamfaizankhalid.mithaq.core.MithaqEngine
import com.iamfaizankhalid.mithaq.core.net.NatConfidence
import com.iamfaizankhalid.mithaq.core.net.StunServer
import com.iamfaizankhalid.mithaq.core.contacts.AddDeviceResult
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

// Bluetooth, Wi-Fi, Iroh, STUN and NAT screens.

@Composable
internal fun BluetoothSettingsScreen(
    state: EngineSnapshot,
    engine: MithaqEngine,
    onDismiss: () -> Unit,
) {
    ScreenDialog(onDismiss = onDismiss) {
        ScreenHeader("Bluetooth", onDismiss)
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                SettingsCard {
                    TransportToggle(
                        title = "Bluetooth",
                        subtitle = "Find and connect to nearby devices",
                        enabled = state.options.bluetooth,
                        onEnabled = {
                            engine.setConnectionOptions(state.options.copy(bluetooth = it))
                        },
                    )
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    InfoRow("MAC address", engine.localBluetoothMac())
                }
            }
            item {
                SectionLabel("Discovery")
                SettingsCard {
                    AutomationToggle(
                        title = "Higher power discovery",
                        subtitle = "Find devices further away; uses more battery",
                        checked = state.options.bluetoothHighPower,
                        enabled = state.options.bluetooth,
                        onChange = {
                            engine.setConnectionOptions(
                                state.options.copy(bluetoothHighPower = it),
                            )
                        },
                    )
                }
            }
            item {
                SectionLabel("Automation")
                SettingsCard {
                    AutomationToggle(
                        title = "Turn on automatically",
                        subtitle = "Only while a connection needs it",
                        checked = state.options.autoBluetooth,
                        enabled = state.options.bluetooth,
                        onChange = {
                            engine.setConnectionOptions(
                                state.options.copy(autoBluetooth = it),
                            )
                        },
                    )
                }
            }
            item {
                Text(
                    "Bluetooth discovery works without Wi-Fi or internet and needs no pairing. " +
                        "Mithaq advertises while it is running so nearby devices can find you.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
internal fun WifiSettingsScreen(
    state: EngineSnapshot,
    engine: MithaqEngine,
    onDismiss: () -> Unit,
) {
    ScreenDialog(onDismiss = onDismiss) {
        ScreenHeader("Wi-Fi", onDismiss)
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                SettingsCard {
                    TransportToggle(
                        title = "Wi-Fi",
                        subtitle = "Same network and direct Wi-Fi",
                        enabled = state.options.wifi,
                        onEnabled = {
                            engine.setConnectionOptions(state.options.copy(wifi = it))
                        },
                    )
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    TransportToggle(
                        title = "Wi-Fi Direct",
                        subtitle = "Faster local transfers when nothing else connects",
                        enabled = state.options.wifiDirect,
                        onEnabled = {
                            engine.setConnectionOptions(state.options.copy(wifiDirect = it))
                        },
                    )
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    TransportToggle(
                        title = "Wi-Fi Aware",
                        subtitle = "Connect nearby without a network or hotspot",
                        enabled = state.options.wifiAware,
                        available = state.options.wifi,
                        onEnabled = {
                            engine.setConnectionOptions(state.options.copy(wifiAware = it))
                        },
                    )
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    InfoRow("IP address", engine.localAddress())
                }
            }
            item {
                SectionLabel("Automation")
                SettingsCard {
                    AutomationToggle(
                        title = "Turn on automatically",
                        subtitle = "Only while a local or direct path needs it",
                        checked = state.options.autoWifi,
                        enabled = state.options.wifi,
                        onChange = {
                            engine.setConnectionOptions(state.options.copy(autoWifi = it))
                        },
                    )
                }
            }
            item {
                Text(
                    "Devices on the same network find each other without leaving the network. " +
                        "Turning automation off never changes the main Wi-Fi switch.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

private enum class InternetPage(val title: String) {
    IROH("Iroh"),
    PAIRING("Pairing"),
    STUN("STUN"),
    DHT("DHT"),
}

@Composable
internal fun InternetSettingsScreen(
    state: EngineSnapshot,
    engine: MithaqEngine,
    onDismiss: () -> Unit,
    onNotify: (String) -> Unit,
) {
    var revision by remember { mutableStateOf(0) }
    var newPairingServer by remember { mutableStateOf("") }
    var newRelay by remember { mutableStateOf("") }
    var newStunServer by remember { mutableStateOf("") }
    var newDhtNode by remember { mutableStateOf("") }
    var pairingServerMenu by remember { mutableStateOf(false) }
    var stunServerMenu by remember { mutableStateOf(false) }
    var confirmIrohDiscovery by remember { mutableStateOf(false) }
    var confirmDisableDht by remember { mutableStateOf(false) }
    var page by remember { mutableStateOf<InternetPage?>(null) }
    val pairingServers = remember(revision) { engine.servers() }
    val selectedPairingServer = remember(revision) { engine.selectedServer() }
    val relayServers = remember(revision) { engine.relayServers() }
    val defaultRelays = remember(revision) { engine.defaultRelayServers() }
    val defaultChecks = remember(revision, state.options.relay) {
        defaultRelays.associateWith { engine.relayDefaultEnabled(it) }
    }
    val relayChecks = remember(revision, state.options.relay) {
        relayServers.associateWith { engine.relayServerEnabled(it) }
    }
    val stunServers = remember(revision) { engine.stunServers() }
    val selectedStunServer = remember(revision) { engine.selectedStunServer() }
    val dhtNodes = remember(revision) { engine.dhtNodes() }
    val selectedDhtLabels = remember(revision) {
        engine.selectedDhtNodes().map { it.label() }.toSet()
    }
    val result = state.nat

    ScreenDialog(
        onDismiss = {
            if (page == null) onDismiss() else page = null
        },
    ) {
        val current = page
        ScreenHeader(
            current?.title ?: "Internet",
            onBack = {
                if (current == null) onDismiss() else page = null
            },
        )
        key(current) {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (current == null) {
                    item {
                        SettingsCard {
                            TransportToggle(
                                title = "Iroh",
                                subtitle = "Direct connections over the internet",
                                enabled = state.options.iroh,
                                onEnabled = {
                                    engine.setConnectionOptions(state.options.copy(iroh = it))
                                },
                                onOpen = { page = InternetPage.IROH },
                                iconRes = R.drawable.ic_globe,
                            )
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                            TransportToggle(
                                title = "Pairing",
                                subtitle = "One-time codes to add contacts",
                                enabled = state.options.rendezvous,
                                available = state.options.iroh,
                                onEnabled = {
                                    engine.setConnectionOptions(
                                        state.options.copy(rendezvous = it),
                                    )
                                },
                                onOpen = { page = InternetPage.PAIRING },
                                iconRes = R.drawable.ic_qr_code,
                            )
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                            TransportToggle(
                                title = "STUN",
                                subtitle = "Find this network's public address",
                                enabled = state.options.stun,
                                onEnabled = {
                                    engine.setConnectionOptions(state.options.copy(stun = it))
                                },
                                onOpen = { page = InternetPage.STUN },
                                iconRes = R.drawable.ic_lan,
                            )
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                            TransportToggle(
                                title = "DHT",
                                subtitle = "Bootstrap nodes for Fresh addresses",
                                enabled = state.options.endpointRefresh,
                                available = state.options.iroh,
                                onEnabled = { enabled ->
                                    if (enabled) {
                                        engine.setConnectionOptions(
                                            state.options.copy(endpointRefresh = true),
                                        )
                                    } else {
                                        confirmDisableDht = true
                                    }
                                },
                                onOpen = { page = InternetPage.DHT },
                                iconRes = R.drawable.ic_device_hub,
                            )
                        }
                    }
                } else {
                    when (current) {
                        InternetPage.IROH -> {

            item {
                SectionLabel("Iroh")
                SettingsCard {
                    TransportToggle(
                        title = "Iroh",
                        subtitle = "Direct connection across networks",
                        enabled = state.options.iroh,
                        onEnabled = { engine.setConnectionOptions(state.options.copy(iroh = it)) },
                    )
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    TransportToggle(
                        title = "TCP fallback",
                        subtitle = "Try the public address over TCP when Iroh cannot connect",
                        enabled = state.options.tcpFallback,
                        available = state.options.iroh,
                        onEnabled = {
                            engine.setConnectionOptions(state.options.copy(tcpFallback = it))
                        },
                    )
                }
            }

            item {
                SectionLabel("Discovery")
                SettingsCard {
                    TransportToggle(
                        title = "Fresh addresses (DHT)",
                        subtitle = "Share a signed address record on the public BitTorrent DHT " +
                            "and look up a contact's current address when saved addresses fail",
                        enabled = state.options.endpointRefresh,
                        available = state.options.iroh,
                        onEnabled = { enabled ->
                            if (enabled) {
                                engine.setConnectionOptions(
                                    state.options.copy(endpointRefresh = true),
                                )
                            } else {
                                confirmDisableDht = true
                            }
                        },
                    )
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    TransportToggle(
                        title = "Iroh address discovery",
                        subtitle = when {
                            !state.options.iroh -> "Needs Iroh"
                            else ->
                                "Publish and look up addresses through Iroh's public " +
                                    "DNS/pkarr service (continuous background traffic)"
                        },
                        enabled = state.options.irohDiscovery,
                        available = state.options.iroh,
                        onEnabled = { enabled ->
                            if (enabled) {
                                confirmIrohDiscovery = true
                            } else {
                                engine.setConnectionOptions(
                                    state.options.copy(irohDiscovery = false),
                                )
                            }
                        },
                    )
                }
            }

            item {
                SectionLabel("Relay")
                SettingsCard {
                    TransportToggle(
                        title = "Relay",
                        subtitle = "Last resort when a direct path fails",
                        enabled = state.options.relay,
                        onEnabled = { engine.setConnectionOptions(state.options.copy(relay = it)) },
                    )
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    TransportToggle(
                        title = "Relay signaling",
                        subtitle = if (state.options.relay) {
                            "Use the relay to introduce a direct path"
                        } else {
                            "Use the relay only to introduce a direct path"
                        },
                        enabled = state.options.signaling,
                        available = state.options.iroh,
                        onEnabled = {
                            engine.setConnectionOptions(state.options.copy(signaling = it))
                        },
                    )
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    LongInfoRow("Active relay", engine.relayServer() ?: "None")
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    Text(
                        when {
                            state.options.relay ->
                                "Relays are on by default as a fallback; Iroh still prefers " +
                                    "direct paths. When on, the selected relays coordinate a path " +
                                    "and carry traffic as a last resort. Mithaq traffic stays " +
                                    "end-to-end encrypted either way."
                            state.options.signaling ->
                                "Relay traffic is off. The selected relays only introduce " +
                                    "the two devices so they can try a direct path; if no " +
                                    "direct path opens, the connection is not made. Mithaq " +
                                    "traffic stays end-to-end encrypted either way."
                            else ->
                                "Relay and relay signaling are off. Only direct addresses " +
                                    "and DHT are used, so two devices behind strict carrier " +
                                    "NAT may not reach each other."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(16.dp),
                    )
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    val enabledRelays = defaultChecks.count { it.value } +
                        relayChecks.count { it.value }
                    val canUncheck = (!state.options.relay && !state.options.signaling) ||
                        enabledRelays > 1
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            painterResource(R.drawable.ic_device_hub),
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.width(12.dp))
                        Column {
                            Text("n0 relays", style = MaterialTheme.typography.bodyLarge)
                            Text(
                                "Built-in public relays, closest first",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    defaultRelays.forEachIndexed { index, url ->
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        val checked = defaultChecks[url] == true
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Checkbox(
                                checked = checked,
                                onCheckedChange = {
                                    if (engine.setRelayDefaultEnabled(url, it)) revision++
                                },
                                enabled = canUncheck || !checked,
                            )
                            Column(Modifier.weight(1f)) {
                                Text(
                                    url.substringAfter("://").trimEnd('/', '.'),
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontFamily = FontFamily.Monospace,
                                )
                                if (index == 0) {
                                    Text(
                                        "Closest to you",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                    }
                    relayServers.forEach { url ->
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        val checked = relayChecks[url] == true
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Checkbox(
                                checked = checked,
                                onCheckedChange = {
                                    if (engine.setRelayServerEnabled(url, it)) revision++
                                },
                                enabled = canUncheck || !checked,
                            )
                            Text(
                                url.substringAfter("://"),
                                style = MaterialTheme.typography.bodyMedium,
                                fontFamily = FontFamily.Monospace,
                                modifier = Modifier.weight(1f),
                            )
                            IconButton(onClick = {
                                if (engine.removeRelayServer(url)) {
                                    revision++
                                    onNotify("Relay removed")
                                }
                            }) {
                                Icon(
                                    painterResource(R.drawable.ic_delete),
                                    contentDescription = "Remove relay",
                                    tint = MaterialTheme.colorScheme.error,
                                )
                            }
                        }
                    }
                    if (state.options.relay || state.options.signaling) {
                        Text(
                            "At least one relay stays selected while Relay or Relay signaling is on.",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                        )
                    }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    Column(Modifier.fillMaxWidth().padding(16.dp)) {
                        OutlinedTextField(
                            value = newRelay,
                            onValueChange = { newRelay = it },
                            label = { Text("Add relay server") },
                            placeholder = { Text("https://relay.example.com") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Spacer(Modifier.height(8.dp))
                        Button(onClick = {
                            val value = newRelay.trim()
                            if (engine.addRelayServer(value)) {
                                newRelay = ""
                                revision++
                                onNotify("Relay saved")
                            } else {
                                onNotify("Custom relays need an https:// address")
                            }
                        }) { Text("Add relay") }
                    }
                }
            }
                        }
                        InternetPage.PAIRING -> {

            item {
                SectionLabel("Pairing")
                SettingsCard {
                    TransportToggle(
                        title = "Rendezvous",
                        subtitle = if (state.options.iroh) {
                            "Exchange one-time pairing codes"
                        } else {
                            "Needs Iroh"
                        },
                        enabled = state.options.rendezvous,
                        available = state.options.iroh,
                        onEnabled = { engine.setConnectionOptions(state.options.copy(rendezvous = it)) },
                    )
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    Column(Modifier.fillMaxWidth().padding(16.dp)) {
                        Text(
                            "Pairing server",
                            style = MaterialTheme.typography.bodyLarge,
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            "Used only to exchange one-time pairing codes. Messages never pass through this server.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(12.dp))
                        Box {
                            OutlinedButton(
                                onClick = { pairingServerMenu = true },
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text(
                                    selectedPairingServer?.substringAfter("://") ?: "Not selected",
                                    modifier = Modifier.weight(1f),
                                    textAlign = TextAlign.Start,
                                )
                                Text("▾")
                            }
                            DropdownMenu(
                                expanded = pairingServerMenu,
                                onDismissRequest = { pairingServerMenu = false },
                                modifier = Modifier.fillMaxWidth(0.9f),
                            ) {
                                pairingServers.forEach { url ->
                                    DropdownMenuItem(
                                        text = {
                                            Column {
                                                Text(
                                                    url.substringAfter("://"),
                                                    style = MaterialTheme.typography.bodyMedium,
                                                )
                                                if (engine.isDefaultServer(url)) {
                                                    Text(
                                                        "Default",
                                                        style = MaterialTheme.typography.labelSmall,
                                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                    )
                                                }
                                            }
                                        },
                                        trailingIcon = {
                                            if (url == selectedPairingServer) {
                                                Text("✓", color = MaterialTheme.colorScheme.primary)
                                            }
                                        },
                                        onClick = {
                                            engine.selectServer(url)
                                            pairingServerMenu = false
                                            revision++
                                        },
                                    )
                                }
                            }
                        }
                        val removable = pairingServers.filterNot { engine.isDefaultServer(it) }
                        if (removable.isNotEmpty()) {
                            Spacer(Modifier.height(12.dp))
                            Text(
                                "Saved servers",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            removable.forEach { url ->
                                Row(
                                    modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        url.substringAfter("://"),
                                        style = MaterialTheme.typography.bodyMedium,
                                        modifier = Modifier.weight(1f),
                                    )
                                    IconButton(onClick = {
                                        if (engine.removeServer(url)) {
                                            revision++
                                            onNotify("Pairing server removed")
                                        }
                                    }) {
                                        Icon(
                                            painterResource(R.drawable.ic_delete),
                                            contentDescription = "Remove server",
                                            tint = MaterialTheme.colorScheme.error,
                                        )
                                    }
                                }
                            }
                        }
                        Spacer(Modifier.height(8.dp))
                        OutlinedTextField(
                            value = newPairingServer,
                            onValueChange = { newPairingServer = it },
                            label = { Text("Add pairing server") },
                            placeholder = { Text("https://example.com") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Spacer(Modifier.height(8.dp))
                        Button(onClick = {
                            val value = newPairingServer.trim()
                            if (engine.addServer(value)) {
                                engine.selectServer(value)
                                newPairingServer = ""
                                revision++
                                onNotify("Pairing server saved")
                            } else {
                                onNotify("Enter a full https:// address")
                            }
                        }) { Text("Add server") }
                    }
                }
            }
                        }
                        InternetPage.STUN -> {

            item {
                SectionLabel("STUN")
                SettingsCard {
                    TransportToggle(
                        title = "STUN",
                        subtitle = if (state.options.stun) {
                            "On — used only when a public address is needed"
                        } else {
                            "Off — no STUN requests are sent"
                        },
                        enabled = state.options.stun,
                        onEnabled = {
                            engine.setConnectionOptions(state.options.copy(stun = it))
                        },
                    )
                }
            }
            item {
                Text(
                    "STUN only asks the network what public address it shows. Mithaq " +
                        "uses that answer to reach contacts and never publishes it. " +
                        "Requests carry no identity: each uses a random transaction ID " +
                        "from an ephemeral port.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            item {
                SectionLabel("STUN server")
                SettingsCard {
                    Column(Modifier.fillMaxWidth().padding(16.dp)) {
                        Box {
                            OutlinedButton(
                                onClick = { stunServerMenu = true },
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text(
                                    selectedStunServer?.label() ?: "Not selected",
                                    modifier = Modifier.weight(1f),
                                    textAlign = TextAlign.Start,
                                )
                                Text("▾")
                            }
                            DropdownMenu(
                                expanded = stunServerMenu,
                                onDismissRequest = { stunServerMenu = false },
                                modifier = Modifier.fillMaxWidth(0.9f),
                            ) {
                                stunServers.forEach { server ->
                                    DropdownMenuItem(
                                        text = {
                                            Column {
                                                Text(
                                                    server.label(),
                                                    style = MaterialTheme.typography.bodyMedium,
                                                )
                                                if (server.builtIn) {
                                                    Text(
                                                        "Built-in public server",
                                                        style = MaterialTheme.typography.labelSmall,
                                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                    )
                                                }
                                            }
                                        },
                                        trailingIcon = {
                                            if (server.label() == selectedStunServer?.label()) {
                                                Text("✓", color = MaterialTheme.colorScheme.primary)
                                            }
                                        },
                                        onClick = {
                                            engine.selectStunServer(server)
                                            stunServerMenu = false
                                            revision++
                                        },
                                    )
                                }
                            }
                        }
                        val removable = stunServers.filterNot { it.builtIn }
                        if (removable.isNotEmpty()) {
                            Spacer(Modifier.height(12.dp))
                            Text(
                                "Saved servers",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            removable.forEach { server ->
                                Row(
                                    modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        server.label(),
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontFamily = FontFamily.Monospace,
                                        modifier = Modifier.weight(1f),
                                    )
                                    IconButton(onClick = {
                                        if (engine.removeStunServer(server)) {
                                            revision++
                                            onNotify("STUN server removed")
                                        }
                                    }) {
                                        Icon(
                                            painterResource(R.drawable.ic_delete),
                                            contentDescription = "Remove STUN server",
                                            tint = MaterialTheme.colorScheme.error,
                                        )
                                    }
                                }
                            }
                        }
                        Spacer(Modifier.height(8.dp))
                        OutlinedTextField(
                            value = newStunServer,
                            onValueChange = { newStunServer = it },
                            label = { Text("Add STUN server") },
                            placeholder = { Text("stun.example.com:3478") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Spacer(Modifier.height(8.dp))
                        Button(onClick = {
                            val value = newStunServer.trim()
                            val parsed = StunServer.parse(value)
                            if (parsed != null && engine.addStunServer(value)) {
                                engine.selectStunServer(parsed)
                                newStunServer = ""
                                revision++
                                onNotify("STUN server saved")
                            } else {
                                onNotify("Enter a host or host:port that is not already listed")
                            }
                        }) { Text("Add server") }
                    }
                }
            }
            if (result != null) {
                item {
                    SectionLabel("Last result")
                    SettingsCard {
                        NatValueRow(
                            "Public address",
                            result.publicAddress?.let { host ->
                                "$host:${result.publicPort}"
                            } ?: "Not available",
                        )
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        NatValueRow(
                            "Local socket",
                            result.localAddress?.let { host ->
                                if (result.localPort > 0) "$host:${result.localPort}" else host
                            } ?: "Not available",
                        )
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        NatValueRow(
                            "Mapping differs from local",
                            when (result.mappingDiffers) {
                                true -> "Yes"
                                false -> "No"
                                null -> "Not determined"
                            },
                        )
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        NatValueRow(
                            "NAT / CGNAT",
                            result.nat,
                            result.natConfidence,
                        )
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        NatValueRow("UDP reachability", result.udp)
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        NatValueRow(
                            "Mapping behaviour",
                            result.mappingBehavior,
                            result.mappingConfidence,
                        )
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        NatValueRow(
                            "Filtering behaviour",
                            result.filteringBehavior,
                            result.filteringConfidence,
                        )
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        NatValueRow(
                            "Hairpinning",
                            result.hairpinning,
                            result.hairpinConfidence,
                        )
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        NatValueRow(
                            "Iroh",
                            when {
                                result.irohDirect.isNotEmpty() && result.irohRelay != null ->
                                    "${result.irohDirect.size} direct address(es), relay configured"
                                result.irohDirect.isNotEmpty() ->
                                    "${result.irohDirect.size} direct address(es)"
                                result.irohRelay != null -> "Relay configured"
                                else -> "Not available"
                            },
                        )
                        val upnp = result.upnp
                        if (upnp != null) {
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                            NatValueRow("Router mapping", upnp)
                        }
                        if (result.servers.isNotEmpty()) {
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                            Column(Modifier.fillMaxWidth().padding(16.dp)) {
                                Text(
                                    "STUN servers",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                result.servers.forEach { report ->
                                    Text(
                                        "${report.server} · ${report.status}",
                                        style = MaterialTheme.typography.bodyMedium,
                                        modifier = Modifier.padding(top = 6.dp),
                                    )
                                    val detail = report.mapped
                                        ?: report.error
                                    if (detail != null) {
                                        Text(
                                            detail,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = if (report.mapped != null) {
                                                MaterialTheme.colorScheme.onSurfaceVariant
                                            } else {
                                                MaterialTheme.colorScheme.error
                                            },
                                            modifier = Modifier.padding(top = 2.dp),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
            item {
                Text(
                    "STUN can reveal this device's public address and how the router maps " +
                        "ports. Results marked Estimated are inferences, not guarantees. " +
                        "A public-looking IPv4 address may still be shared by a carrier.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
                        }
                        InternetPage.DHT -> {

            item {
                SectionLabel("Fresh addresses (DHT)")
                SettingsCard {
                    TransportToggle(
                        title = "Fresh addresses (DHT)",
                        subtitle = if (state.options.iroh) {
                            "Publish and look up signed address records on the DHT"
                        } else {
                            "Needs Iroh"
                        },
                        enabled = state.options.endpointRefresh,
                        available = state.options.iroh,
                        onEnabled = { enabled ->
                            if (enabled) {
                                engine.setConnectionOptions(
                                    state.options.copy(endpointRefresh = true),
                                )
                            } else {
                                confirmDisableDht = true
                            }
                        },
                    )
                }
            }
            item {
                Text(
                    "Mithaq contacts the selected bootstrap nodes only when it publishes " +
                        "or looks up a fresh address. It does not run a DHT node, listen " +
                        "for DHT traffic, or send application data through the DHT. " +
                        "Select one or more nodes; at least one stays selected.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            item {
                SectionLabel("Nodes")
                SettingsCard {
                    dhtNodes.forEachIndexed { index, node ->
                        val isSelected = node.label() in selectedDhtLabels
                        if (index > 0) {
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth()
                                .toggleable(
                                    value = isSelected,
                                    role = Role.Checkbox,
                                    onValueChange = { wanted ->
                                        if (engine.setDhtNodeSelected(node, wanted)) {
                                            revision++
                                        } else {
                                            onNotify("At least one node must stay selected")
                                        }
                                    },
                                )
                                .padding(start = 8.dp, end = 4.dp, top = 2.dp, bottom = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Checkbox(
                                checked = isSelected,
                                onCheckedChange = null,
                            )
                            Text(
                                node.label(),
                                style = MaterialTheme.typography.bodyMedium,
                                fontFamily = FontFamily.Monospace,
                                modifier = Modifier.weight(1f),
                            )
                            IconButton(onClick = {
                                if (engine.removeDhtNode(node)) {
                                    revision++
                                    onNotify("DHT node removed")
                                } else {
                                    onNotify("At least one selected node must remain")
                                }
                            }) {
                                Icon(
                                    painterResource(R.drawable.ic_delete),
                                    contentDescription = "Remove ${node.label()}",
                                    tint = MaterialTheme.colorScheme.error,
                                )
                            }
                        }
                    }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    Column(Modifier.fillMaxWidth().padding(16.dp)) {
                        OutlinedTextField(
                            value = newDhtNode,
                            onValueChange = { newDhtNode = it },
                            label = { Text("Add DHT node") },
                            placeholder = { Text("router.example.com:6881") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Spacer(Modifier.height(8.dp))
                        Button(onClick = {
                            val value = newDhtNode.trim()
                            if (DhtNode.parse(value) != null && engine.addDhtNode(value)) {
                                newDhtNode = ""
                                revision++
                                onNotify("DHT node saved and selected")
                            } else {
                                onNotify("Enter a host or host:port that is not already listed")
                            }
                        }) { Text("Add node") }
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
    if (confirmIrohDiscovery) {
        AlertDialog(
            onDismissRequest = { confirmIrohDiscovery = false },
            icon = { Icon(Icons.Filled.Warning, contentDescription = null) },
            title = { Text("Enable Iroh address discovery?") },
            text = {
                Text(
                    "This turns on Iroh's public DNS/pkarr discovery. While on, " +
                        "Mithaq continuously publishes this device's endpoint address " +
                        "and makes background lookups through Iroh's infrastructure, " +
                        "even when you are not connecting to anyone. That exposes " +
                        "your public address and that this device is online to Iroh's " +
                        "service, and adds background traffic outside Mithaq's own " +
                        "DHT. Mithaq does not need it for pairing or connections: " +
                        "contacts exchange tickets and Fresh addresses (DHT) handles " +
                        "stale addresses.",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmIrohDiscovery = false
                    engine.setConnectionOptions(state.options.copy(irohDiscovery = true))
                }) { Text("Enable anyway") }
            },
            dismissButton = {
                TextButton(onClick = { confirmIrohDiscovery = false }) { Text("Cancel") }
            },
        )
    }
    if (confirmDisableDht) {
        AlertDialog(
            onDismissRequest = { confirmDisableDht = false },
            icon = { Icon(Icons.Filled.Warning, contentDescription = null) },
            title = { Text("Turn off Fresh addresses (DHT)?") },
            text = {
                Text(
                    "Fresh addresses (DHT) lets approved contacts find your current " +
                        "signed address on the public BitTorrent DHT when their saved " +
                        "ticket is stale. Turning it off stops publishing and looking " +
                        "up fresh addresses. Contacts may then fail to connect when " +
                        "saved addresses are stale and direct paths are blocked. Your " +
                        "contacts and saved tickets are kept.",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmDisableDht = false
                    engine.setConnectionOptions(state.options.copy(endpointRefresh = false))
                }) { Text("Turn off anyway") }
            },
            dismissButton = {
                TextButton(onClick = { confirmDisableDht = false }) { Text("Cancel") }
            },
        )
    }
}

@Composable
internal fun NatValueRow(
    label: String,
    value: String,
    confidence: NatConfidence? = null,
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                label,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                value,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(top = 2.dp),
            )
        }
        if (confidence != null) {
            Text(
                confidence.label,
                style = MaterialTheme.typography.labelSmall,
                color = when (confidence) {
                    NatConfidence.CONFIRMED -> ActivePathGreen
                    NatConfidence.ESTIMATED -> StandbyPathAmber
                    NatConfidence.UNKNOWN -> MaterialTheme.colorScheme.onSurfaceVariant
                },
                modifier = Modifier.padding(start = 10.dp, top = 2.dp),
            )
        }
    }
}
