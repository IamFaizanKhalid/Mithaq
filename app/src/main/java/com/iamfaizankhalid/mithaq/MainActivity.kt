package com.iamfaizankhalid.mithaq

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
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
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.iamfaizankhalid.mithaq.core.MithaqEngine
import com.iamfaizankhalid.mithaq.core.contacts.AddContactResult
import com.iamfaizankhalid.mithaq.core.session.Reachability
import com.iamfaizankhalid.mithaq.ui.MithaqTheme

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
                        Text("Add a contact", style = MaterialTheme.typography.titleMedium)
                        Text(
                            "Paste the other device's Mithaq invite code. The code pins its " +
                                "X25519 key; the contact ID must match that key.",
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
                                when (val result = engine.addContact(inviteInput)) {
                                    is AddContactResult.Added -> {
                                        inviteInput = ""
                                        message = "Added ${result.contact.displayName}"
                                    }
                                    is AddContactResult.AlreadyExists -> {
                                        inviteInput = ""
                                        message = "Contact already present"
                                    }
                                    is AddContactResult.Invalid -> message = result.reason
                                }
                            },
                        ) { Text("Add contact") }
                    }
                }
            }

            item {
                Text("Contacts", style = MaterialTheme.typography.titleMedium)
            }

            if (state.contacts.isEmpty()) {
                item {
                    Text(
                        "No contacts yet. Exchange invite codes with the other device.",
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
                Text("Discovered on LAN", style = MaterialTheme.typography.titleMedium)
                Text(
                    "Discovery is on demand only. Unknown peers can see this device only when " +
                        "they already know its contact ID.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            if (state.discovered.isEmpty()) {
                item {
                    Text(
                        "No peer answers cached. Press Scan LAN or Connect on a contact.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            } else {
                items(state.discovered, key = { it.contactId + it.endpoint.label() }) { peer ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column {
                            Text(peer.displayName, style = MaterialTheme.typography.bodyMedium)
                            Text(
                                "${peer.contactId} · ${peer.endpoint.label()}",
                                fontFamily = FontFamily.Monospace,
                                style = MaterialTheme.typography.labelSmall,
                            )
                        }
                        Text(
                            if (state.contacts.any { it.contactId == peer.contactId }) "contact" else "unknown",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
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
}

private fun reachabilityLabel(code: Int): String = when (code) {
    Reachability.REACHABLE -> "reachable"
    Reachability.CONNECTING -> "connecting"
    Reachability.UNREACHABLE -> "unreachable"
    else -> "unknown"
}
