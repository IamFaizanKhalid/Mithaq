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
import com.iamfaizankhalid.mithaq.core.HotspotShare
import com.iamfaizankhalid.mithaq.core.PathView
import com.iamfaizankhalid.mithaq.core.EngineSnapshot
import com.iamfaizankhalid.mithaq.core.MithaqEngine
import com.iamfaizankhalid.mithaq.core.RestoreSummary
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

// Identity backup, restore and sharing screens.

@Composable
internal fun BackupIdentityScreen(
    engine: MithaqEngine,
    onDismiss: () -> Unit,
    onNotify: (String) -> Unit,
) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    var includeIdentity by remember { mutableStateOf(true) }
    var includeContacts by remember { mutableStateOf(true) }
    var includeSettings by remember { mutableStateOf(true) }
    var includeAppSettings by remember { mutableStateOf(true) }
    var protect by remember { mutableStateOf(true) }
    var password by remember { mutableStateOf("") }
    var confirm by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var code by remember { mutableStateOf("") }

    val selection = IdentityBackup.Selection(
        identity = includeIdentity,
        contacts = includeContacts,
        settings = includeSettings,
        appSettings = includeAppSettings,
    )
    // Identity keys always require a password; the other sections stay
    // optional to encrypt, matching the original backup flow.
    val passwordRequired = includeIdentity
    val protected = protect || passwordRequired
    val passwordTooShort = protected && password.length < 6
    val passwordsDiffer = protected && confirm.isNotEmpty() && confirm != password

    fun clearOutput() {
        code = ""
        error = null
    }

    fun showBackup() {
        if (!selection.any) {
            error = "Choose at least one thing to back up."
            return
        }
        if (protected) {
            if (password.length < 6) {
                error = "Use at least 6 characters."
                return
            }
            if (password != confirm) {
                error = "Passwords don't match."
                return
            }
        }
        code = runCatching {
            engine.exportBackup(if (protected) password else "", selection)
        }.getOrElse {
            error = it.message ?: "Could not create the backup."
            ""
        }
        if (code.isNotBlank()) error = null
    }

    val saveFile = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("text/plain"),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val saved = runCatching {
            context.contentResolver.openOutputStream(uri)?.use {
                it.write(code.toByteArray(Charsets.UTF_8))
            } != null
        }.getOrDefault(false)
        onNotify(if (saved) "Backup saved" else "Could not save the backup")
    }

    ScreenDialog(onDismiss = onDismiss) {
        ScreenHeader("Back up", onDismiss)
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            item {
                Text(
                    "Choose what to save. Restoring identity keys creates a new active " +
                        "identity on the new device; the old key only signs the move so people " +
                        "who saved you can reach you again. Contacts and settings can be restored " +
                        "on their own, even without identity keys.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            item {
                SettingsCard {
                    BackupSectionRow(
                        title = "Identity",
                        subtitle = "Lets people who saved you reach the new device after you restore.",
                        checked = includeIdentity,
                        onCheckedChange = {
                            includeIdentity = it
                            if (it) protect = true
                            clearOutput()
                        },
                    )
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    BackupSectionRow(
                        title = "Contacts",
                        subtitle = "Saved contacts, labels and aliases.",
                        checked = includeContacts,
                        onCheckedChange = {
                            includeContacts = it
                            clearOutput()
                        },
                    )
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    BackupSectionRow(
                        title = "Settings",
                        subtitle = "Mithaq settings, relays, servers and STUN choices.",
                        checked = includeSettings,
                        onCheckedChange = {
                            includeSettings = it
                            clearOutput()
                        },
                    )
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    BackupSectionRow(
                        title = "Dependent app settings",
                        subtitle = "Settings stored by connected apps that depend on Mithaq.",
                        checked = includeAppSettings,
                        onCheckedChange = {
                            includeAppSettings = it
                            clearOutput()
                        },
                    )
                }
            }
            if (includeIdentity) {
                item {
                    Card(
                        shape = RoundedCornerShape(20.dp),
                        border = BorderStroke(
                            1.dp,
                            MaterialTheme.colorScheme.tertiary.copy(alpha = 0.3f),
                        ),
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.tertiaryContainer,
                        ),
                    ) {
                        Row(Modifier.fillMaxWidth().padding(16.dp)) {
                            Text(
                                "⚠",
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onTertiaryContainer,
                            )
                            Spacer(Modifier.width(12.dp))
                            Text(
                                "Identity keys can impersonate this device. Keep the backup " +
                                    "secret — it is always encrypted with a password.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onTertiaryContainer,
                            )
                        }
                    }
                }
            }
            item {
                SettingsCard {
                    Row(
                        modifier = Modifier.fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text("Protect with a password", style = MaterialTheme.typography.bodyLarge)
                            Text(
                                if (passwordRequired) {
                                    "Required when identity keys are included. You'll enter this password when restoring."
                                } else {
                                    "Encrypts the code and file. You'll enter this password when restoring."
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Switch(
                            checked = protected,
                            enabled = !passwordRequired,
                            onCheckedChange = { checked ->
                                protect = checked
                                password = ""
                                confirm = ""
                                clearOutput()
                            },
                        )
                    }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    Column(Modifier.fillMaxWidth().padding(16.dp)) {
                        if (protected) {
                            OutlinedTextField(
                                value = password,
                                onValueChange = {
                                    password = it
                                    error = null
                                    code = ""
                                },
                                singleLine = true,
                                label = { Text("Password") },
                                isError = passwordTooShort,
                                visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(),
                                modifier = Modifier.fillMaxWidth(),
                            )
                            Spacer(Modifier.height(10.dp))
                            OutlinedTextField(
                                value = confirm,
                                onValueChange = {
                                    confirm = it
                                    error = null
                                    code = ""
                                },
                                singleLine = true,
                                label = { Text("Confirm password") },
                                isError = passwordsDiffer,
                                visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(),
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                        if (passwordTooShort || passwordsDiffer || error != null) {
                            Spacer(Modifier.height(6.dp))
                            Text(
                                error ?: if (passwordTooShort) {
                                    "Use at least 6 characters."
                                } else {
                                    "Passwords don't match."
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error,
                            )
                        }
                        Spacer(Modifier.height(14.dp))
                        Button(
                            onClick = { showBackup() },
                            enabled = selection.any,
                            modifier = Modifier.fillMaxWidth(),
                        ) { Text("Show backup") }
                    }
                }
            }
            if (code.isNotBlank()) {
                item {
                    Card(
                        shape = RoundedCornerShape(20.dp),
                        border = BorderStroke(
                            1.dp,
                            MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f),
                        ),
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
                        ),
                    ) {
                        Column(
                            Modifier.fillMaxWidth().padding(20.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            QrCodeImage(code, size = 240.dp)
                        }
                    }
                }
                item {
                    Text(
                        "Scan this on the new device, or copy the code below.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                item {
                    SettingsCard {
                        Row(
                            modifier = Modifier.fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            SelectionContainer(Modifier.weight(1f)) {
                                Text(
                                    code,
                                    style = MaterialTheme.typography.bodySmall,
                                    fontFamily = FontFamily.Monospace,
                                )
                            }
                            IconButton(
                                onClick = {
                                    clipboard.setText(AnnotatedString(code))
                                    onNotify("Backup code copied")
                                },
                            ) {
                                Icon(
                                    painterResource(R.drawable.ic_copy),
                                    contentDescription = "Copy backup code",
                                )
                            }
                        }
                    }
                }
                item {
                    OutlinedButton(
                        onClick = {
                            saveFile.launch(
                                if (includeIdentity) {
                                    "mithaq-identity.mithaqkey"
                                } else {
                                    "mithaq-backup.mithaqkey"
                                },
                            )
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Icon(
                            painterResource(R.drawable.ic_download),
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(8.dp))
                        Text("Save to file")
                    }
                }
            } else {
                item {
                    Text(
                        "Choose what to include above, then tap \"Show backup\".",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            item { Spacer(Modifier.height(24.dp)) }
        }
    }
}

@Composable
private fun BackupSectionRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onCheckedChange(!checked) }
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(checked = checked, onCheckedChange = onCheckedChange)
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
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
    var password by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var bundle by remember { mutableStateOf<IdentityBackup.Bundle?>(null) }
    var includeIdentity by remember { mutableStateOf(true) }
    var includeContacts by remember { mutableStateOf(true) }
    var includeSettings by remember { mutableStateOf(true) }
    var includeAppSettings by remember { mutableStateOf(true) }
    var summary by remember { mutableStateOf<RestoreSummary?>(null) }
    var showScanner by remember { mutableStateOf(false) }
    var showConfirm by remember { mutableStateOf(false) }
    val needsPassword = IdentityBackup.isEncrypted(code)
    val inspected = bundle

    val selection = IdentityBackup.Selection(
        identity = includeIdentity && inspected?.hasIdentity == true,
        contacts = includeContacts && inspected?.hasContacts == true,
        settings = includeSettings && inspected?.hasSettings == true,
        appSettings = includeAppSettings && inspected?.hasAppSettings == true,
    )

    fun setCode(value: String) {
        code = value.trim()
        error = null
        bundle = null
        if (!IdentityBackup.isEncrypted(code)) password = ""
    }

    fun inspect() {
        if (!IdentityBackup.looksLikeBackup(code)) {
            error = "That doesn't look like a Mithaq backup."
            return
        }
        if (needsPassword && password.isBlank()) {
            error = "Enter the password for this backup."
            return
        }
        IdentityBackup.decode(code, password)
            .onSuccess {
                bundle = it
                includeIdentity = it.hasIdentity
                includeContacts = it.hasContacts
                includeSettings = it.hasSettings
                includeAppSettings = it.hasAppSettings
                error = if (it.hasIdentity || it.hasContacts || it.hasSettings || it.hasAppSettings) {
                    null
                } else {
                    "This backup has nothing to restore."
                }
            }
            .onFailure {
                error = when {
                    it is IdentityBackup.WrongPasswordException ->
                        "Wrong password. Check it and try again."
                    needsPassword ->
                        "Could not decrypt this backup. Check the password and try again."
                    else -> it.message ?: "This backup is damaged or incomplete."
                }
            }
    }

    fun restore() {
        if (!selection.any) {
            error = "Choose at least one thing to restore."
            return
        }
        error = null
        engine.restoreBackup(code, password, selection)
            .onSuccess {
                summary = it
                onNotify("Restore complete")
            }
            .onFailure {
                error = when {
                    it is IdentityBackup.WrongPasswordException ->
                        "Wrong password. Check it and try again."
                    else -> it.message ?: "This backup is damaged or incomplete."
                }
            }
    }

    val pickFile = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val text = runCatching {
            context.contentResolver.openInputStream(uri)?.use {
                it.readBytes().toString(Charsets.UTF_8)
            }
        }.getOrNull()
        if (text.isNullOrBlank()) {
            error = "Could not read that file."
        } else if (!IdentityBackup.looksLikeBackup(text)) {
            error = "That file isn't a Mithaq backup."
        } else {
            setCode(text)
        }
    }
    val cameraPermission = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) showScanner = true else onNotify("Camera permission is needed to scan QR codes")
    }

    ScreenDialog(onDismiss = onDismiss) {
        ScreenHeader("Restore", onDismiss)
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            item {
                Text(
                    "Paste a backup code, scan its QR, or pick a saved .mithaqkey file. " +
                        "Encrypted backups need the password that was set when they were saved.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            item {
                OutlinedTextField(
                    value = code,
                    onValueChange = { setCode(it) },
                    minLines = 3,
                    maxLines = 7,
                    label = { Text("Backup code") },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedButton(
                        onClick = {
                            if (ContextCompat.checkSelfPermission(
                                    context,
                                    Manifest.permission.CAMERA,
                                ) == PackageManager.PERMISSION_GRANTED
                            ) {
                                showScanner = true
                            } else {
                                cameraPermission.launch(Manifest.permission.CAMERA)
                            }
                        },
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(
                            painterResource(R.drawable.ic_qr_code),
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(8.dp))
                        Text("Scan QR")
                    }
                    OutlinedButton(
                        onClick = { pickFile.launch(arrayOf("text/plain", "application/octet-stream", "*/*")) },
                        modifier = Modifier.weight(1f),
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
            }
            if (needsPassword) {
                item {
                    OutlinedTextField(
                        value = password,
                        onValueChange = {
                            password = it
                            error = null
                            bundle = null
                        },
                        singleLine = true,
                        label = { Text("Password") },
                        supportingText = { Text("This backup is password-protected.") },
                        visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
            if (inspected == null) {
                error?.let {
                    item {
                        Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                    }
                }
                item {
                    Button(
                        onClick = { inspect() },
                        enabled = IdentityBackup.looksLikeBackup(code),
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text("Continue") }
                }
            } else {
                item {
                    Text(
                        "Choose what to restore from this backup.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                item {
                    SettingsCard {
                        if (inspected.hasIdentity) {
                            BackupSectionRow(
                                title = "Identity",
                                subtitle = "Creates a new active identity here; the backed-up key only signs the move. Mithaq restarts after restoring.",
                                checked = includeIdentity,
                                onCheckedChange = {
                                    includeIdentity = it
                                    error = null
                                },
                            )
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        }
                        if (inspected.hasContacts) {
                            BackupSectionRow(
                                title = "Contacts",
                                subtitle = if (includeIdentity) {
                                    "Kept as contacts; they are informed of the move on your next connection, not asked to confirm."
                                } else {
                                    "Added to your address book as \"not a contact\". Pair again to connect."
                                },
                                checked = includeContacts,
                                onCheckedChange = {
                                    includeContacts = it
                                    error = null
                                },
                            )
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        }
                        if (inspected.hasSettings) {
                            BackupSectionRow(
                                title = "Settings",
                                subtitle = "Mithaq settings, relays, servers and STUN choices.",
                                checked = includeSettings,
                                onCheckedChange = {
                                    includeSettings = it
                                    error = null
                                },
                            )
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        }
                        if (inspected.hasAppSettings) {
                            BackupSectionRow(
                                title = "Dependent app settings",
                                subtitle = "Settings stored by connected apps that depend on Mithaq.",
                                checked = includeAppSettings,
                                onCheckedChange = {
                                    includeAppSettings = it
                                    error = null
                                },
                            )
                        }
                    }
                }
                if (includeContacts && !(includeIdentity && inspected.hasIdentity)) {
                    item {
                        Card(
                            shape = RoundedCornerShape(20.dp),
                            border = BorderStroke(
                                1.dp,
                                MaterialTheme.colorScheme.tertiary.copy(alpha = 0.3f),
                            ),
                            colors = CardDefaults.cardColors(
                                containerColor = MaterialTheme.colorScheme.tertiaryContainer,
                            ),
                        ) {
                            Text(
                                "Contacts restored without identity keys are kept only as " +
                                    "address-book entries marked \"not a contact\". They are " +
                                    "never contacted automatically; pair with them again to connect.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onTertiaryContainer,
                                modifier = Modifier.padding(16.dp),
                            )
                        }
                    }
                }
                error?.let {
                    item {
                        Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                    }
                }
                item {
                    Button(
                        onClick = {
                            if (selection.identity) showConfirm = true else restore()
                        },
                        enabled = selection.any,
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text(if (selection.identity) "Restore identity" else "Restore selected") }
                }
                item {
                    TextButton(
                        onClick = {
                            bundle = null
                            error = null
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text("Use a different backup") }
                }
            }
            item { Spacer(Modifier.height(24.dp)) }
        }
    }

    if (showScanner) {
        QrScannerDialog(
            onResult = {
                showScanner = false
                if (IdentityBackup.looksLikeBackup(it)) {
                    setCode(it)
                } else {
                    error = "That QR code isn't a Mithaq backup."
                }
            },
            onDismiss = { showScanner = false },
        )
    }

    if (showConfirm) {
        AlertDialog(
            onDismissRequest = { showConfirm = false },
            title = { Text("Restore as a new device identity?") },
            text = {
                Text(
                    "This device gets a fresh active identity. The backup's old key signs " +
                        "a move record so your contacts can accept it automatically—they are " +
                        "informed, not asked to confirm.\n\n" +
                        "The old device cannot be revoked remotely: it locks itself the next " +
                        "time it connects to a contact that knows about the move. If you haven't " +
                        "backed up the current identity, people who saved this device will need " +
                        "to pair again. Use a restored identity on only one device at a time; " +
                        "restoring the same backup twice creates conflicting successors.",
                )
            },
            dismissButton = {
                TextButton(onClick = { showConfirm = false }) { Text("Cancel") }
            },
            confirmButton = {
                TextButton(onClick = {
                    showConfirm = false
                    restore()
                }) { Text("Replace") }
            },
        )
    }

    summary?.let { done ->
        if (done.identityRestored) {
            AlertDialog(
                onDismissRequest = { },
                title = { Text("New device identity ready") },
                text = {
                    Text(
                        "Mithaq will restart to use the new active identity. The old key " +
                            "is kept only to sign the move to it." + summarizeRestore(done),
                    )
                },
                confirmButton = {
                    TextButton(onClick = {
                        android.os.Process.killProcess(android.os.Process.myPid())
                    }) { Text("Restart Mithaq") }
                },
            )
        } else {
            AlertDialog(
                onDismissRequest = onDismiss,
                title = { Text("Restore complete") },
                text = {
                    Text(
                        summarizeRestore(done).trimStart().ifEmpty { "Nothing changed." },
                    )
                },
                confirmButton = {
                    TextButton(onClick = onDismiss) { Text("Done") }
                },
            )
        }
    }
}

private fun summarizeRestore(summary: RestoreSummary): String {
    val parts = mutableListOf<String>()
    if (summary.identityRestored) parts += "New device identity created."
    if (summary.contactsRestored > 0) {
        parts += if (summary.contactsUnpaired) {
            "${summary.contactsRestored} contact(s) added to your address book as \"not a contact\". Pair again to connect."
        } else {
            "${summary.contactsRestored} contact(s) restored; they will be informed of the move on the next connection."
        }
    }
    if (summary.settingsRestored) parts += "Settings restored."
    if (summary.appSettingsRestored > 0) {
        parts += "${summary.appSettingsRestored} dependent app setting(s) restored."
    }
    return if (parts.isEmpty()) "" else "\n\n" + parts.joinToString(" ")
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
    val invite = engine.inviteCode()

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
                            copy(state.contactId, "Invite key copied")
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
                        QrCodeImage(invite)
                        Spacer(Modifier.height(10.dp))
                        Text(
                            "Scan to add this device. The connection opens automatically.",
                            style = MaterialTheme.typography.bodySmall,
                            textAlign = TextAlign.Center,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(10.dp))
                        OutlinedButton(onClick = { copy(invite, "Invite code copied") }) {
                            Icon(
                                painterResource(R.drawable.ic_copy),
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(Modifier.width(8.dp))
                            Text("Copy invite code")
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
 * Shown when a contact presented a valid signed move away from this device's
 * identity. The old installation cannot be revoked remotely, so it stops
 * itself here and lets the user restore a newer backup if they have one.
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
            "A contact verified a signed move from this identity's key to a newer " +
                "device, so this copy is now locked and will not connect. If you have " +
                "a newer backup, restore it to continue on this device.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(20.dp))
        Button(onClick = onRestore) {
            Text("Restore from backup")
        }
    }
}
