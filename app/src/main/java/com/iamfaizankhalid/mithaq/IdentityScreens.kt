package com.iamfaizankhalid.mithaq

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings as AndroidSettings
import android.util.Base64
import android.widget.Toast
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
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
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
import com.iamfaizankhalid.mithaq.core.ContactView
import com.iamfaizankhalid.mithaq.core.DeviceView
import com.iamfaizankhalid.mithaq.core.device.DeviceKind
import com.iamfaizankhalid.mithaq.core.DiagCheck
import com.iamfaizankhalid.mithaq.core.DiagStatus
import com.iamfaizankhalid.mithaq.core.HotspotShare
import com.iamfaizankhalid.mithaq.core.PathView
import com.iamfaizankhalid.mithaq.core.EngineSnapshot
import com.iamfaizankhalid.mithaq.core.MithaqEngine
import com.iamfaizankhalid.mithaq.core.RestoreSummary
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
import com.iamfaizankhalid.mithaq.ui.qrFits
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

// Identity backup, restore and sharing screens.

@Composable
internal fun BackupIdentityScreen(
    engine: MithaqEngine,
    onDismiss: () -> Unit,
    onNotify: (String) -> Unit,
) {
    val context = LocalContext.current
    var password by remember { mutableStateOf("") }
    var confirmPassword by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var pendingBackup by remember { mutableStateOf<String?>(null) }
    var savingBackup by remember { mutableStateOf(false) }

    val saveFile = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("text/plain"),
    ) { uri ->
        val payload = pendingBackup
        pendingBackup = null
        savingBackup = false
        if (uri == null || payload == null) return@rememberLauncherForActivityResult
        val saved = runCatching {
            context.contentResolver.openOutputStream(uri)?.use {
                it.write(payload.toByteArray(Charsets.UTF_8))
            } != null
        }.getOrDefault(false)
        Toast.makeText(
            context,
            if (saved) "Backup saved" else "Could not save the backup",
            Toast.LENGTH_SHORT,
        ).show()
        if (saved) onDismiss()
    }

    fun saveBackup() {
        if (savingBackup) return
        if (password.isBlank()) {
            error = "Enter a password."
            return
        }
        if (confirmPassword != password) {
            error = "Passwords do not match."
            return
        }
        error = null
        savingBackup = true
        val code = runCatching {
            engine.exportBackup(password)
        }.getOrElse {
            savingBackup = false
            error = it.message ?: "Could not create the backup."
            return
        }
        pendingBackup = code
        val timestamp = java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")
            .format(java.time.LocalDateTime.now())
        saveFile.launch("mithaq-backup_$timestamp.mithaqkey")
    }

    ScreenDialog(onDismiss = onDismiss) {
        ScreenHeader("Backup", onDismiss)
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            item {
                Text(
                    "Save everything in Mithaq: your identity, contacts, Mithaq settings " +
                        "and app settings. The backup file is always encrypted with your password.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            item {
                Card(
                    shape = RoundedCornerShape(20.dp),
                    border = BorderStroke(1.dp, WarningOutline),
                    colors = CardDefaults.cardColors(containerColor = WarningContainer),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(16.dp),
                        verticalAlignment = Alignment.Top,
                    ) {
                        Icon(
                            Icons.Filled.Warning,
                            contentDescription = null,
                            tint = WarningContent,
                            modifier = Modifier.size(22.dp).padding(top = 1.dp),
                        )
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                "Keep this backup private",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = WarningContent,
                            )
                            Spacer(Modifier.height(4.dp))
                            Text(
                                "Anyone with this file and its password can restore your " +
                                    "identity and act as this device. Store it somewhere safe. " +
                                    "Mithaq cannot recover a forgotten password.",
                                style = MaterialTheme.typography.bodySmall,
                                color = WarningContent,
                            )
                        }
                    }
                }
            }
            item {
                SectionLabel("Included in every backup")
                SettingsCard {
                    BackupIncludedRow(
                        title = "Identity",
                        subtitle = "Lets your contacts reconnect after restoring.",
                    )
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    BackupIncludedRow(
                        title = "Contacts",
                        subtitle = "Contacts, devices, labels and aliases.",
                    )
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    BackupIncludedRow(
                        title = "Mithaq settings",
                        subtitle = "Relays, servers, STUN, network and privacy settings.",
                    )
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    BackupIncludedRow(
                        title = "App settings",
                        subtitle = "Approved and blocked apps and their permissions.",
                    )
                }
            }
            item {
                SettingsCard {
                    Column(Modifier.fillMaxWidth().padding(16.dp)) {
                        Text(
                            "Set a backup password",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            "Use any password; you will enter it when restoring. " +
                                "There is no way to restore this file without it.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(12.dp))
                        OutlinedTextField(
                            value = password,
                            onValueChange = {
                                password = it
                                error = null
                            },
                            singleLine = true,
                            label = { Text("Password") },
                            isError = error != null,
                            visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(),
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Spacer(Modifier.height(8.dp))
                        OutlinedTextField(
                            value = confirmPassword,
                            onValueChange = {
                                confirmPassword = it
                                error = null
                            },
                            singleLine = true,
                            label = { Text("Confirm password") },
                            isError = error != null,
                            visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(),
                            modifier = Modifier.fillMaxWidth(),
                        )
                        error?.let {
                            Spacer(Modifier.height(6.dp))
                            Text(
                                it,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error,
                            )
                        }
                        Spacer(Modifier.height(14.dp))
                        Button(
                            onClick = { saveBackup() },
                            enabled = !savingBackup,
                            modifier = Modifier.fillMaxWidth(),
                        ) { Text("Save backup") }
                    }
                }
            }
            item { Spacer(Modifier.height(24.dp)) }
        }
    }
}

@Composable
private fun BackupIncludedRow(title: String, subtitle: String) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            Icons.Filled.CheckCircle,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(20.dp),
        )
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                title,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Medium,
            )
            Text(
                subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
internal fun RestoreIdentityScreen(
    engine: MithaqEngine,
    onDismiss: () -> Unit,
    onNotify: (String) -> Unit,
) {
    val context = LocalContext.current
    var code by remember { mutableStateOf("") }
    var fileName by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var bundle by remember { mutableStateOf<IdentityBackup.Bundle?>(null) }
    var summary by remember { mutableStateOf<RestoreSummary?>(null) }
    var showPassword by remember { mutableStateOf(false) }
    var showAttention by remember { mutableStateOf(false) }
    var showWarning by remember { mutableStateOf(false) }
    var restoreError by remember { mutableStateOf<String?>(null) }
    var pickedUri by remember { mutableStateOf<android.net.Uri?>(null) }
    var markNotice by remember { mutableStateOf<String?>(null) }
    var busyMessage by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val inspected = bundle

    fun writeBackupFile(uri: android.net.Uri, text: String): Boolean {
        val bytes = text.toByteArray(Charsets.UTF_8)
        for (mode in listOf("wt", "rwt", "w")) {
            val written = runCatching {
                val out = context.contentResolver.openOutputStream(uri, mode)
                    ?: return@runCatching false
                out.use {
                    it.write(bytes)
                    it.flush()
                }
                true
            }.getOrDefault(false)
            if (written) return true
        }
        return false
    }

    fun inspect(pass: String) {
        if (busyMessage != null) return
        val text = code
        busyMessage = "Checking backup…"
        scope.launch {
            val result = withContext(Dispatchers.IO) { IdentityBackup.decode(text, pass) }
            busyMessage = null
            result
                .onSuccess {
                    if (it.hasIdentity || it.hasContacts || it.hasSettings || it.hasAppSettings) {
                        password = pass
                        bundle = it
                        error = null
                        showPassword = false
                        showAttention = true
                    } else {
                        bundle = null
                        error = "This backup has nothing to restore."
                    }
                }
                .onFailure {
                    bundle = null
                    error = when {
                        it is IdentityBackup.AlreadyRestoredException ->
                            "This backup has already been restored and can't be used again. " +
                                "Pick another backup file."
                        it is IdentityBackup.WrongPasswordException ->
                            "Wrong password. Check it and try again."
                        IdentityBackup.isEncrypted(text) ->
                            "Could not decrypt this backup. Check the password and try again."
                        else -> it.message ?: "This backup is damaged or incomplete."
                    }
                }
        }
    }

    fun restore() {
        if (busyMessage != null) return
        val b = bundle ?: return
        val text = code
        val pass = password
        val uri = pickedUri
        val selection = IdentityBackup.Selection(
            identity = b.hasIdentity,
            contacts = b.hasContacts,
            settings = b.hasSettings,
            appSettings = b.hasAppSettings,
        )
        busyMessage = "Restoring backup…"
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                engine.restoreBackup(text, pass, selection)
            }
            result
                .onSuccess {
                    // Mark the picked file as already used so it can never be
                    // restored a second time. The marker lives inside the
                    // encrypted payload sealed with the same password.
                    val marked = if (uri != null) {
                        busyMessage = "Finishing restore…"
                        withContext(Dispatchers.IO) {
                            runCatching {
                                writeBackupFile(
                                    uri,
                                    IdentityBackup.markRestored(text, pass),
                                )
                            }.getOrDefault(false)
                        }
                    } else {
                        false
                    }
                    markNotice = if (marked) {
                        null
                    } else {
                        "The backup file could not be marked as used. Delete or move it so " +
                            "it can't be restored again."
                    }
                    summary = it
                    onNotify("Restore complete")
                }
                .onFailure {
                    restoreError = when {
                        it is IdentityBackup.AlreadyRestoredException ->
                            "This backup has already been restored and can't be used again."
                        it is IdentityBackup.WrongPasswordException ->
                            "Wrong password. Check it and try again."
                        else -> it.message ?: "This backup is damaged or incomplete."
                    }
                }
            busyMessage = null
        }
    }

    fun readName(uri: android.net.Uri): String {
        val name = runCatching {
            context.contentResolver.query(
                uri,
                arrayOf(android.provider.OpenableColumns.DISPLAY_NAME),
                null,
                null,
                null,
            )?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            }
        }.getOrNull()
        return name?.takeIf { it.isNotBlank() }
            ?: uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
            ?: "mithaq-backup.mithaqkey"
    }

    val pickFile = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        if (busyMessage != null) return@rememberLauncherForActivityResult
        val name = readName(uri)
        pickedUri = uri
        fileName = name
        code = ""
        password = ""
        bundle = null
        error = null
        markNotice = null
        busyMessage = "Reading backup…"
        scope.launch {
            val text = withContext(Dispatchers.IO) {
                runCatching {
                    context.contentResolver.openInputStream(uri)?.use {
                        it.readBytes().toString(Charsets.UTF_8)
                    }
                }.getOrNull()?.trim()
            }
            busyMessage = null
            if (text.isNullOrBlank()) {
                error = "Could not read that file."
            } else if (!IdentityBackup.looksLikeBackup(text)) {
                error = "That file isn't a Mithaq backup."
            } else {
                code = text
                if (IdentityBackup.isEncrypted(text)) {
                    showPassword = true
                } else {
                    inspect("")
                }
            }
        }
    }

    fun pickAnother() {
        pickFile.launch(arrayOf("text/plain", "application/octet-stream", "*/*"))
    }

    ScreenDialog(onDismiss = { if (busyMessage == null) onDismiss() }) {
        ScreenHeader("Restore", onDismiss)
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            item {
                Text(
                    "Restore Mithaq from a saved .mithaqkey file. After you pick the file, " +
                        "you will enter the password that was set when the backup was saved.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            item {
                Card(
                    shape = RoundedCornerShape(20.dp),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.error),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.errorContainer,
                    ),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(16.dp),
                        verticalAlignment = Alignment.Top,
                    ) {
                        Icon(
                            Icons.Filled.Warning,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onErrorContainer,
                            modifier = Modifier.size(22.dp).padding(top = 1.dp),
                        )
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                "Restoring resets this device",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onErrorContainer,
                            )
                            Spacer(Modifier.height(4.dp))
                            Text(
                                "Your current identity, contacts, Mithaq settings and app " +
                                    "settings on this device will be replaced. This can't be undone.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onErrorContainer,
                            )
                        }
                    }
                }
            }
            if (code.isBlank()) {
                item {
                    OutlinedButton(
                        onClick = { pickAnother() },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Icon(
                            painterResource(R.drawable.ic_folder),
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(8.dp))
                        Text("Pick file")
                    }
                }
            } else {
                item {
                    SettingsCard {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(16.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                Icons.Filled.CheckCircle,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(24.dp),
                            )
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text(
                                    "File picked",
                                    style = MaterialTheme.typography.bodyLarge,
                                    fontWeight = FontWeight.Medium,
                                )
                                Text(
                                    fileName,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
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
                item {
                    if (inspected == null) {
                        Button(
                            onClick = {
                                if (IdentityBackup.isEncrypted(code)) {
                                    showPassword = true
                                } else {
                                    inspect("")
                                }
                            },
                            modifier = Modifier.fillMaxWidth(),
                        ) { Text("Enter password") }
                    } else {
                        Button(
                            onClick = { showAttention = true },
                            modifier = Modifier.fillMaxWidth(),
                        ) { Text("Continue") }
                    }
                }
                item {
                    TextButton(
                        onClick = { pickAnother() },
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text("Pick a different file") }
                }
            }
            item { Spacer(Modifier.height(24.dp)) }
        }
    }

    if (showPassword) {
        AlertDialog(
            onDismissRequest = { showPassword = false },
            title = { Text("Password") },
            text = {
                Column {
                    Text(
                        "This backup is password-protected.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(12.dp))
                    OutlinedTextField(
                        value = password,
                        onValueChange = {
                            password = it
                            error = null
                        },
                        singleLine = true,
                        label = { Text("Password") },
                        isError = error != null,
                        visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    error?.let {
                        Spacer(Modifier.height(6.dp))
                        Text(
                            it,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
            },
            dismissButton = {
                TextButton(onClick = { showPassword = false }) { Text("Cancel") }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        if (password.isBlank()) {
                            error = "Enter the password for this backup."
                        } else {
                            inspect(password)
                        }
                    },
                ) { Text("Continue") }
            },
        )
    }

    if (showAttention) {
        AlertDialog(
            onDismissRequest = { showAttention = false },
            icon = {
                Icon(
                    Icons.Filled.Warning,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.error,
                    modifier = Modifier.size(36.dp),
                )
            },
            title = {
                Text(
                    "Attention",
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onErrorContainer,
                )
            },
            text = {
                Column {
                    Text(
                        "This will reset all Mithaq data.",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "Your current identity, contacts, Mithaq settings and app settings " +
                            "on this device will be replaced by this backup.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                    )
                }
            },
            containerColor = MaterialTheme.colorScheme.errorContainer,
            dismissButton = {
                OutlinedButton(
                    onClick = { showAttention = false },
                    colors = ButtonDefaults.outlinedButtonColors(
                        contentColor = MaterialTheme.colorScheme.onErrorContainer,
                    ),
                ) { Text("Cancel") }
            },
            confirmButton = {
                Button(
                    onClick = {
                        showAttention = false
                        showWarning = true
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError,
                    ),
                ) { Text("Continue") }
            },
        )
    }

    if (showWarning) {
        AlertDialog(
            onDismissRequest = { showWarning = false },
            icon = {
                Icon(
                    Icons.Filled.Warning,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.error,
                    modifier = Modifier.size(36.dp),
                )
            },
            title = {
                Text(
                    "Warning",
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onErrorContainer,
                )
            },
            text = {
                Column {
                    Text(
                        "This action can't be undone.",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "Once restored, your current Mithaq data on this device is gone " +
                            "permanently.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                    )
                }
            },
            containerColor = MaterialTheme.colorScheme.errorContainer,
            dismissButton = {
                OutlinedButton(
                    onClick = { showWarning = false },
                    colors = ButtonDefaults.outlinedButtonColors(
                        contentColor = MaterialTheme.colorScheme.onErrorContainer,
                    ),
                ) { Text("Cancel") }
            },
            confirmButton = {
                Button(
                    onClick = {
                        showWarning = false
                        restore()
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError,
                    ),
                ) { Text("Restore") }
            },
        )
    }

    restoreError?.let { message ->
        AlertDialog(
            onDismissRequest = { restoreError = null },
            title = { Text("Restore failed") },
            text = { Text(message) },
            confirmButton = {
                TextButton(onClick = { restoreError = null }) { Text("OK") }
            },
        )
    }

    summary?.let { done ->
        val note = markNotice
        AlertDialog(
            onDismissRequest = { if (!done.identityRestored) onDismiss() },
            title = { Text("Restore complete") },
            text = when {
                done.identityRestored && note != null -> {
                    { Text("$note\n\nMithaq will restart to finish.") }
                }
                done.identityRestored -> {
                    { Text("Mithaq will restart to finish.") }
                }
                note != null -> {
                    { Text(note) }
                }
                else -> null
            },
            confirmButton = {
                TextButton(onClick = {
                    if (done.identityRestored) {
                        android.os.Process.killProcess(android.os.Process.myPid())
                    } else {
                        onDismiss()
                    }
                }) { Text(if (done.identityRestored) "Restart Mithaq" else "Done") }
            },
        )
    }

    busyMessage?.let { RestoreProgressDialog(it) }
}

@Composable
private fun RestoreProgressDialog(message: String) {
    Dialog(
        onDismissRequest = {},
        properties = androidx.compose.ui.window.DialogProperties(
            dismissOnBackPress = false,
            dismissOnClickOutside = false,
        ),
    ) {
        Surface(
            shape = RoundedCornerShape(24.dp),
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 6.dp,
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 28.dp, vertical = 24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                CircularProgressIndicator(modifier = Modifier.size(36.dp))
                Spacer(Modifier.height(16.dp))
                Text(
                    message,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    textAlign = TextAlign.Center,
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    "Please keep Mithaq open.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
            }
        }
    }
}

@Composable
internal fun QrShareScreen(
    state: EngineSnapshot,
    engine: MithaqEngine,
    onDismiss: () -> Unit,
    onNotify: (String) -> Unit,
) {
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()
    var pairing by remember { mutableStateOf(engine.currentPairingCode()) }
    var pairingError by remember { mutableStateOf<String?>(null) }
    var creating by remember { mutableStateOf(false) }
    var hotspot by remember { mutableStateOf(engine.currentHotspotShare()) }
    var hotspotBusy by remember { mutableStateOf(false) }
    var hotspotError by remember { mutableStateOf<String?>(null) }
    val canPair = state.options.rendezvous && state.options.iroh

    // While this screen is open, someone who only has our public key may send
    // a contact request over any available channel.
    DisposableEffect(Unit) {
        engine.beginShareWindow()
        onDispose { engine.endShareWindow() }
    }

    fun copy(text: String, message: String) {
        clipboard.setText(AnnotatedString(text))
        onNotify(message)
    }

    fun createCode(force: Boolean = false) {
        if (!canPair || creating) return
        creating = true
        pairingError = null
        scope.launch {
            engine.createPairingCode(force)
                .onSuccess { pairing = it }
                .onFailure {
                    val message = it.message.orEmpty()
                    pairingError = when {
                        message.contains("resolve host", ignoreCase = true) ||
                            message.contains("failed to connect", ignoreCase = true) ->
                            "Could not reach the rendezvous server. Check your connection and try again."
                        message.isBlank() -> "Could not create a pairing code"
                        else -> message
                    }
                }
            creating = false
        }
    }

    fun startSharing() {
        if (hotspotBusy) return
        hotspotBusy = true
        hotspotError = null
        scope.launch {
            engine.startHotspot()
                .onSuccess { hotspot = it }
                .onFailure {
                    hotspotError = it.message ?: "Could not start the hotspot"
                }
            hotspotBusy = false
        }
    }

    LaunchedEffect(canPair, pairing) {
        if (canPair && pairing == null) createCode()
    }

    LaunchedEffect(pairing?.code) {
        val expires = pairing?.expiresAt?.let {
            runCatching { Instant.parse(it).toEpochMilli() }.getOrNull()
        } ?: return@LaunchedEffect
        delay((expires - System.currentTimeMillis()).coerceAtLeast(0L) + 250L)
        pairing = null
    }

    val expiryMs = pairing?.expiresAt?.let {
        runCatching { Instant.parse(it).toEpochMilli() }.getOrNull()
    }
    val progress = remember { androidx.compose.animation.core.Animatable(0f) }
    LaunchedEffect(pairing?.code, expiryMs) {
        if (expiryMs == null) return@LaunchedEffect
        val remaining = (expiryMs - System.currentTimeMillis()).coerceAtLeast(0L)
        progress.snapTo((remaining / 360_000f).coerceIn(0f, 1f))
        progress.animateTo(
            targetValue = 0f,
            animationSpec = androidx.compose.animation.core.tween(
                durationMillis = remaining.toInt(),
                easing = androidx.compose.animation.core.LinearEasing,
            ),
        )
    }
    // Link-local IPv6 is scoped to this phone's interface, so its `%wlan0`
    // suffix means nothing on the other device. Discovery finds those paths on
    // its own; only addresses that are portable belong on the share screen.
    val localAddresses = engine.localAddresses()
        .filterNot { it.startsWith("fe80", ignoreCase = true) }
    val internetAddresses = engine.internetAddresses()
    val statusText: String
    val statusColor: Color
    when {
        !canPair -> {
            statusText = "Pairing off"
            statusColor = MaterialTheme.colorScheme.onSurfaceVariant
        }
        creating -> {
            statusText = "Creating code…"
            statusColor = StandbyPathAmber
        }
        pairingError != null -> {
            statusText = "Failed"
            statusColor = MaterialTheme.colorScheme.error
        }
        pairing != null -> {
            statusText = "Ready"
            statusColor = ActivePathGreen
        }
        else -> {
            statusText = "Starting…"
            statusColor = StandbyPathAmber
        }
    }
    val readyPairing = pairing.takeIf { canPair && !creating && pairingError == null }
    val sharePayload = engine.shareCode(readyPairing?.code)

    ScreenDialog(onDismiss = onDismiss) {
        ScreenHeader("Share", onDismiss)
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                SettingsCard {
                    Column(Modifier.fillMaxWidth().padding(20.dp)) {
                        Text(
                            state.displayName,
                            style = MaterialTheme.typography.headlineMedium,
                            fontWeight = FontWeight.Bold,
                        )
                        Spacer(Modifier.height(10.dp))
                        PublicKeyPill(state.contactId) {
                            copy(state.contactId, "Public key copied")
                        }
                        Spacer(Modifier.height(10.dp))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.size(10.dp).background(statusColor, CircleShape))
                            Spacer(Modifier.width(8.dp))
                            Text(
                                statusText,
                                style = MaterialTheme.typography.titleMedium,
                                color = statusColor,
                            )
                        }
                        when {
                            !canPair -> {
                                Spacer(Modifier.height(10.dp))
                                Text(
                                    "Pairing codes are disabled. Enable Iroh and Rendezvous in Settings.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            pairingError != null -> {
                                Spacer(Modifier.height(10.dp))
                                Text(
                                    pairingError!!,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.error,
                                )
                            }
                        }
                        if (readyPairing != null) {
                            Spacer(Modifier.height(28.dp))
                            Text(
                                "RECEIVE CODE",
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.Bold,
                                letterSpacing = 1.5.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Spacer(Modifier.height(10.dp))
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    readyPairing.code.chunked(3).joinToString(" "),
                                    style = MaterialTheme.typography.displaySmall,
                                    fontFamily = FontFamily.Monospace,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier.weight(1f),
                                )
                                IconButton(onClick = { copy(readyPairing.code, "Code copied") }) {
                                    Icon(
                                        painterResource(R.drawable.ic_copy),
                                        contentDescription = "Copy code",
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                OutlinedButton(
                                    onClick = { createCode(force = true) },
                                    enabled = !creating,
                                    shape = CircleShape,
                                    contentPadding = PaddingValues(10.dp),
                                ) {
                                    Icon(
                                        painterResource(R.drawable.ic_refresh),
                                        contentDescription = "New code",
                                    )
                                }
                            }
                            Spacer(Modifier.height(14.dp))
                            Box(
                                Modifier.fillMaxWidth().height(6.dp)
                                    .background(MaterialTheme.colorScheme.outlineVariant, CircleShape),
                            ) {
                                Box(
                                    Modifier.fillMaxWidth(progress.value).height(6.dp)
                                        .background(ActivePathGreen, CircleShape),
                                )
                            }
                            Spacer(Modifier.height(8.dp))
                            Text(
                                "Expires at ${expiryLabel(readyPairing.expiresAt)}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
            item {
                SectionLabel("QR code")
                SettingsCard {
                    Column(
                        Modifier.fillMaxWidth().padding(20.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        QrCodeImage(sharePayload)
                        Spacer(Modifier.height(10.dp))
                        Text(
                            if (readyPairing != null) {
                                "Scan to add this device. It connects over the internet with the " +
                                    "code above."
                            } else {
                                "Scan to add this device on the same Wi-Fi, or use another " +
                                    "available channel."
                            },
                            style = MaterialTheme.typography.bodySmall,
                            textAlign = TextAlign.Center,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(10.dp))
                        OutlinedButton(onClick = { copy(sharePayload, "Share code copied") }) {
                            Icon(
                                painterResource(R.drawable.ic_copy),
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(Modifier.width(8.dp))
                            Text("Copy share code")
                        }
                    }
                }
            }
            item {
                SectionLabel("No shared Wi-Fi?")
                SettingsCard {
                    Column(Modifier.fillMaxWidth().padding(16.dp)) {
                        val share = hotspot
                        when {
                            !engine.hotspotSupported() -> Text(
                                "This phone cannot share a hotspot. Use Bluetooth or a shared network instead.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            share == null -> {
                                Text(
                                    "Start a hotspot on this phone. The other device scans the code, " +
                                        "joins automatically and sends a request. No internet is used.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                Spacer(Modifier.height(12.dp))
                                Button(onClick = ::startSharing, enabled = !hotspotBusy) {
                                    Text(if (hotspotBusy) "Starting…" else "Share a hotspot")
                                }
                                hotspotError?.let { message ->
                                    Spacer(Modifier.height(8.dp))
                                    Text(
                                        message,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.error,
                                    )
                                }
                            }
                            else -> {
                                Text(
                                    "Hotspot",
                                    style = MaterialTheme.typography.labelLarge,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                Spacer(Modifier.height(4.dp))
                                Text(
                                    share.ssid,
                                    style = MaterialTheme.typography.titleMedium,
                                    fontFamily = FontFamily.Monospace,
                                )
                                share.password?.let { password ->
                                    Spacer(Modifier.height(4.dp))
                                    Text(
                                        "Password $password",
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontFamily = FontFamily.Monospace,
                                    )
                                }
                                Spacer(Modifier.height(14.dp))
                                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                                    QrCodeImage(share.code)
                                }
                                Spacer(Modifier.height(10.dp))
                                Text(
                                    "Scan this on the other device. It joins the hotspot and adds this device.",
                                    style = MaterialTheme.typography.bodySmall,
                                    textAlign = TextAlign.Center,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.fillMaxWidth(),
                                )
                                Spacer(Modifier.height(12.dp))
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    OutlinedButton(onClick = {
                                        copy(share.code, "Hotspot code copied")
                                    }) {
                                        Icon(
                                            painterResource(R.drawable.ic_copy),
                                            contentDescription = null,
                                            modifier = Modifier.size(18.dp),
                                        )
                                        Spacer(Modifier.width(8.dp))
                                        Text("Copy code")
                                    }
                                    TextButton(onClick = {
                                        engine.stopHotspot()
                                        hotspot = null
                                    }) {
                                        Text("Stop sharing")
                                    }
                                }
                            }
                        }
                    }
                }
            }
            item {
                SectionLabel("This device on the network")
                if (localAddresses.isEmpty()) {
                    SettingsCard {
                        Text(
                            "Connect to Wi-Fi or another local network to share this device.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(16.dp),
                        )
                    }
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        localAddresses.forEach { address ->
                            ShareAddressCard(address) { copy(address, "Address copied") }
                        }
                    }
                }
                Spacer(Modifier.height(8.dp))
                Text(
                    "No internet needed — both devices just need the same Wi-Fi.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                )
                if (internetAddresses.isNotEmpty()) {
                    Spacer(Modifier.height(16.dp))
                    SectionLabel("Over the internet")
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        internetAddresses.forEach { address ->
                            ShareAddressCard(address) { copy(address, "Address copied") }
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "Use these when the other device is on a different network.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                    )
                }
            }
            item { Spacer(Modifier.height(24.dp)) }
        }
    }
}

@Composable
internal fun ShareAddressCard(address: String, onCopy: () -> Unit) {
    SettingsCard {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                painterResource(R.drawable.ic_lan),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.width(12.dp))
            Text(
                address,
                style = MaterialTheme.typography.bodyLarge,
                fontFamily = FontFamily.Monospace,
                modifier = Modifier.weight(1f),
            )
            IconButton(onClick = onCopy) {
                Icon(
                    painterResource(R.drawable.ic_copy),
                    contentDescription = "Copy address",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/**
 * Shown when this installation was locked after another device took over the
 * identity in an older version. The old installation cannot be revoked
 * remotely, so it stops itself here and lets the user restore a newer backup
 * if they have one.
 */
@Composable
internal fun IdentityLockedScreen(onRestore: () -> Unit) {
    Column(
        modifier = Modifier.fillMaxSize().padding(24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        BrandMark(size = 56.dp)
        Spacer(Modifier.height(18.dp))
        Text(
            "This identity moved to another device",
            style = MaterialTheme.typography.headlineSmall,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(10.dp))
        Text(
            "This identity is now active on another device, so this copy is locked " +
                "and will not connect. If you have a backup, restore it to continue on " +
                "this device.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(20.dp))
        Button(onClick = onRestore) {
            Text("Restore")
        }
    }
}
