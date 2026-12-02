package com.iamfaizankhalid.mithaq

import android.os.Bundle
import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.core.content.ContextCompat
import com.iamfaizankhalid.mithaq.core.MithaqEngine
import com.iamfaizankhalid.mithaq.core.contacts.AddContactResult
import com.iamfaizankhalid.mithaq.core.session.Reachability
import com.iamfaizankhalid.mithaq.ui.MithaqTheme
import com.iamfaizankhalid.mithaq.ui.QrCodeImage
import com.iamfaizankhalid.mithaq.ui.QrScannerDialog
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val engine = MithaqEngine.get(applicationContext)
        setContent {
            MithaqTheme {
                MithaqScreen(engine)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MithaqScreen(engine: MithaqEngine) {
    val state by engine.state.collectAsStateWithLifecycle()
    val clipboard = LocalClipboardManager.current
    var inviteInput by remember { mutableStateOf("") }
    var name by remember(state.displayName) { mutableStateOf(state.displayName) }
    var message by remember { mutableStateOf<String?>(null) }
    var ipInput by remember { mutableStateOf(engine.localSubnetPrefix()) }
    var showQr by remember { mutableStateOf(false) }
    var showScanner by remember { mutableStateOf(false) }
    var qrBaseline by remember { mutableStateOf(emptySet<String>()) }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val nearby = state.discovered.filter { peer ->
        state.contacts.none { it.contactId == peer.contactId }
    }
    val cameraPermission = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) showScanner = true else message = "Camera permission is needed to scan QR codes"
    }
    fun handleCode(text: String): String? = when (val result = engine.addContact(text.trim())) {
        is AddContactResult.Added -> {
            engine.requestReachability(result.contact.contactId)
            message = "Added ${result.contact.displayName}, connecting…"
            result.contact.contactId
        }
        is AddContactResult.AlreadyExists -> {
            engine.requestReachability(result.contact.contactId)
            message = "Connecting to ${result.contact.displayName}"
            result.contact.contactId
        }
        is AddContactResult.Invalid -> {
            message = result.reason
            null
        }
    }

    // While our own QR is shown, a new session means the other device scanned
    // us: close the QR view and surface the new contact.
    LaunchedEffect(showQr, state.sessions) {
        if (!showQr) return@LaunchedEffect
        val newId = state.sessions.firstOrNull { it !in qrBaseline } ?: return@LaunchedEffect
        val name = state.contacts.firstOrNull { it.contactId == newId }?.displayName ?: newId
        showQr = false
        message = "Connected to $name"
    }

    // While this screen is open, keep the nearby list fresh: one small announce
    // probe every 3 s. Nothing is broadcast once the screen is gone.
    LaunchedEffect(Unit) {
        while (true) {
            engine.nearbyTick()
            delay(3_000)
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Mithaq") },
                actions = {
                    Text(
                        text = "v${BuildConfig.VERSION_NAME}",
                        style = MaterialTheme.typography.labelMedium,
                        modifier = Modifier.padding(end = 16.dp),
                    )
                },
            )
        },
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("This device", style = MaterialTheme.typography.titleMedium)
                        Text(
                            text = "Contact ID",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        SelectionContainer {
                            Text(
                                text = state.contactId.ifEmpty { "…" },
                                fontFamily = FontFamily.Monospace,
                                style = MaterialTheme.typography.bodyMedium,
                            )
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedTextField(
                                value = name,
                                onValueChange = { name = it },
                                label = { Text("Display name") },
                                singleLine = true,
                                modifier = Modifier.weight(1f),
                            )
                            Button(
                                onClick = {
                                    engine.setDisplayName(name)
                                    message = "Display name saved"
                                },
                                modifier = Modifier.align(Alignment.CenterVertically),
                            ) { Text("Save") }
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(
                                onClick = {
                                    clipboard.setText(AnnotatedString(engine.inviteCode()))
                                    message = "Invite code copied"
                                },
                            ) { Text("Copy invite code") }
                            OutlinedButton(
                                onClick = {
                                    engine.scan(3_000)
                                    message = "Probing the local network for 3 s"
                                },
                            ) { Text("Scan LAN") }
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text("Visible to nearby devices", style = MaterialTheme.typography.bodyMedium)
                                Text(
                                    "Answers nearby probes with your name, contact ID and key. " +
                                        "Off means only known contacts are answered.",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Switch(
                                checked = state.nearbyVisible,
                                onCheckedChange = {
                                    engine.setDiscoverable(it)
                                    message = if (it) "Nearby visibility on" else "Nearby visibility off"
                                },
                            )
                        }
                        Text(
                            text = "TCP port ${state.tcpPort} · ${state.sessions.size} session(s) · " +
                                "${state.registeredApps.size} app(s)",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        message?.let {
                            Text(it, style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }
            }

            item {
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Remote invite code (optional)", style = MaterialTheme.typography.titleMedium)
                        Text(
                            "Only for devices that cannot see each other on the same Wi-Fi. " +
                                "Nearby devices need no code.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        OutlinedTextField(
                            value = inviteInput,
                            onValueChange = { inviteInput = it },
                            label = { Text("MTHQ1.…") },
                            minLines = 2,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Button(
                            onClick = {
                                handleCode(inviteInput)
                                if (inviteInput.isNotBlank()) inviteInput = ""
                            },
                        ) { Text("Add contact") }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(onClick = {
                                qrBaseline = state.sessions.toSet()
                                showQr = true
                            }) { Text("Show my QR") }
                            OutlinedButton(onClick = {
                                if (ContextCompat.checkSelfPermission(
                                        context,
                                        Manifest.permission.CAMERA,
                                    ) == PackageManager.PERMISSION_GRANTED
                                ) {
                                    showScanner = true
                                } else {
                                    cameraPermission.launch(Manifest.permission.CAMERA)
                                }
                            }) { Text("Scan QR") }
                        }
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            OutlinedTextField(
                                value = ipInput,
                                onValueChange = { ipInput = it },
                                label = { Text("Local IP") },
                                singleLine = true,
                                modifier = Modifier.weight(1f),
                            )
                            Button(onClick = {
                                val host = ipInput.trim()
                                if (host.isEmpty()) {
                                    message = "Enter the other device's local IP"
                                } else {
                                    scope.launch { message = engine.addByHost(host) }
                                }
                            }) { Text("Add by IP") }
                        }
                    }
                }
            }

            item {
                Text("Contacts", style = MaterialTheme.typography.titleMedium)
            }

            if (state.contacts.isEmpty()) {
                item {
                    Text(
                        "No contacts yet. Add a nearby device, scan a QR code, or enter its local IP.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            } else {
                items(state.contacts, key = { it.contactId }) { contact ->
                    Card(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(contact.displayName, style = MaterialTheme.typography.titleSmall)
                                Text(
                                    text = reachabilityLabel(contact.reachability),
                                    style = MaterialTheme.typography.labelMedium,
                                    color = when (contact.reachability) {
                                        Reachability.REACHABLE -> MaterialTheme.colorScheme.primary
                                        Reachability.UNREACHABLE -> MaterialTheme.colorScheme.error
                                        else -> MaterialTheme.colorScheme.onSurfaceVariant
                                    },
                                )
                            }
                            Text(
                                contact.contactId,
                                fontFamily = FontFamily.Monospace,
                                style = MaterialTheme.typography.labelSmall,
                            )
                            Text(
                                text = buildString {
                                    append(contact.endpoint ?: "no cached endpoint")
                                    if (contact.remoteApps.isNotEmpty()) {
                                        append(" · apps: ")
                                        append(contact.remoteApps.joinToString())
                                    }
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Button(onClick = { engine.requestReachability(contact.contactId) }) {
                                    Text("Connect")
                                }
                                OutlinedButton(onClick = { engine.setBlocked(contact.contactId, !contact.blocked) }) {
                                    Text(if (contact.blocked) "Unblock" else "Block")
                                }
                                TextButton(onClick = { engine.removeContact(contact.contactId) }) {
                                    Text("Remove")
                                }
                            }
                        }
                    }
                }
            }

            item {
                HorizontalDivider()
                Text("Nearby devices", style = MaterialTheme.typography.titleMedium)
                Text(
                    "Live while this screen is open. Tap Add to pin the device's key and connect; " +
                        "nothing is stored until you do.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            if (nearby.isEmpty()) {
                item {
                    Text(
                        "No nearby device yet. Both devices need to be on the same Wi-Fi and " +
                            "have this screen open.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            } else {
                items(nearby, key = { "nearby:${it.contactId}" }) { peer ->
                    val known = state.contacts.any { it.contactId == peer.contactId }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(peer.displayName, style = MaterialTheme.typography.bodyMedium)
                            Text(
                                "${peer.contactId} · ${peer.endpoint.label()}",
                                fontFamily = FontFamily.Monospace,
                                style = MaterialTheme.typography.labelSmall,
                            )
                        }
                        if (known) {
                            OutlinedButton(onClick = {
                                engine.requestReachability(peer.contactId)
                                message = "Connecting to ${peer.displayName}"
                            }) { Text("Connect") }
                        } else {
                            Button(onClick = {
                                when (engine.addNearby(peer.contactId)) {
                                    "ADDED" -> {
                                        message = "Added ${peer.displayName}"
                                        engine.requestReachability(peer.contactId)
                                    }
                                    "EXISTS" -> {
                                        message = "${peer.displayName} is already a contact"
                                        engine.requestReachability(peer.contactId)
                                    }
                                    "SELF" -> message = "That is this device"
                                    else -> message = "Could not add this device"
                                }
                            }) { Text("Add") }
                        }
                    }
                }
            }

            item {
                HorizontalDivider()
                Spacer(Modifier.height(4.dp))
                Text("Registered applications", style = MaterialTheme.typography.titleMedium)
                Text(
                    state.registeredApps.ifEmpty { listOf("none — start Najwa to register") }
                        .joinToString("\n"),
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace,
                )
            }

            item {
                HorizontalDivider()
                Spacer(Modifier.height(4.dp))
                Text("Activity", style = MaterialTheme.typography.titleMedium)
            }

            items(state.log.take(40)) { line ->
                Text(
                    line,
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = FontFamily.Monospace,
                )
            }

            item { Spacer(Modifier.height(24.dp)) }
        }
    }

    if (showQr) {
        AlertDialog(
            onDismissRequest = { showQr = false },
            title = { Text("Your invite QR") },
            text = {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    QrCodeImage(engine.inviteCode())
                    Text(
                        "Scan this with the other device's Mithaq, or share the text code.",
                        style = MaterialTheme.typography.labelSmall,
                        modifier = Modifier.padding(top = 8.dp),
                    )
                }
            },
            confirmButton = { TextButton(onClick = { showQr = false }) { Text("Close") } },
        )
    }

    if (showScanner) {
        QrScannerDialog(
            onResult = { text ->
                scope.launch {
                    showScanner = false
                    handleCode(text)
                }
            },
            onDismiss = { showScanner = false },
        )
    }
}

private fun reachabilityLabel(code: Int): String = when (code) {
    Reachability.REACHABLE -> "reachable"
    Reachability.CONNECTING -> "connecting"
    Reachability.UNREACHABLE -> "unreachable"
    else -> "unknown"
}
