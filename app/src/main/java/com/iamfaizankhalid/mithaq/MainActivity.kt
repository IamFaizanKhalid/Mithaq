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
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.List
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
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
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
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

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val engine = MithaqEngine.get(applicationContext)
        runCatching {
            startForegroundService(Intent(this, MithaqService::class.java))
        }
        val initialTab = if (intent.getStringExtra(MithaqSdk.EXTRA_TAB) == MithaqSdk.TAB_APPS) {
            Tab.APPS
        } else {
            Tab.CONTACTS
        }
        AppLock.refresh(applicationContext)
        setContent {
            MithaqTheme {
                AppLockGate(this@MainActivity) {
                    MithaqApp(engine, initialTab)
                }
            }
        }
    }
}

/**
 * Shows Android's own biometric or device-credential prompt and only runs
 * [onSuccess] after the owner is verified. [onFallback] is used on older
 * releases that only offer the system credential screen.
 */
private fun requestDeviceAuth(
    activity: ComponentActivity,
    subtitle: String,
    onSuccess: () -> Unit,
    onFailure: (String) -> Unit,
    onFallback: (android.content.Intent) -> Unit,
) {
    val keyguard = activity.getSystemService(KeyguardManager::class.java)
    if (keyguard == null || !keyguard.isDeviceSecure) {
        onFailure("Set up a screen lock or fingerprint in system settings first")
        return
    }

    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        val executor = ContextCompat.getMainExecutor(activity)
        val prompt = BiometricPrompt.Builder(activity)
            .setTitle("Verify it's you")
            .setSubtitle(subtitle)
            .setDeviceCredentialAllowed(true)
            .build()
        runCatching {
            prompt.authenticate(
                CancellationSignal(),
                executor,
                object : BiometricPrompt.AuthenticationCallback() {
                    override fun onAuthenticationSucceeded(
                        result: BiometricPrompt.AuthenticationResult,
                    ) = onSuccess()

                    override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                        if (errString.contains("cancel", ignoreCase = true)) return
                        onFailure(errString.toString())
                    }
                },
            )
        }.onFailure { onFailure(it.message ?: "Verification failed") }
        return
    }

    val intent = keyguard.createConfirmDeviceCredentialIntent("Verify it's you", subtitle)
    if (intent == null) {
        onFailure("Device verification is unavailable")
    } else {
        onFallback(intent)
    }
}

private enum class Tab(val label: String) {
    CONTACTS("Contacts"),
    APPS("Apps"),
    SETTINGS("Settings"),
}

/** A contact or one of its devices. Back pops one step, so a contact and its
 * devices can be walked back and forth indefinitely. */
private sealed interface ContactDestination {
    data class Person(val personId: String) : ContactDestination
    data class Device(val contactId: String) : ContactDestination
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MithaqApp(engine: MithaqEngine, initialTab: Tab = Tab.CONTACTS) {
    val state by engine.state.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val activity = context as? ComponentActivity

    var tab by rememberSaveable { mutableStateOf(initialTab) }
    BackHandler(enabled = tab != Tab.CONTACTS) { tab = Tab.CONTACTS }
    var showAdd by remember { mutableStateOf(false) }
    var showName by remember { mutableStateOf(false) }
    var showQr by remember { mutableStateOf(false) }
    var showScanner by remember { mutableStateOf(false) }
    var qrBaseline by remember { mutableStateOf(emptySet<String>()) }
    var contactNav by remember { mutableStateOf<List<ContactDestination>>(emptyList()) }
    var dismissedAccess by rememberSaveable { mutableStateOf<String?>(null) }
    var showDiagnostics by remember { mutableStateOf(false) }
    var showNat by remember { mutableStateOf(false) }
    var showDht by remember { mutableStateOf(false) }
    var showIroh by remember { mutableStateOf(false) }
    var showBluetoothSettings by remember { mutableStateOf(false) }
    var showWifiSettings by remember { mutableStateOf(false) }
    var showBackup by remember { mutableStateOf(false) }
    var showRestore by remember { mutableStateOf(false) }
    var syncPersonId by remember { mutableStateOf<String?>(null) }
    var pendingImport by remember { mutableStateOf(false) }
    fun notify(text: String) {
        scope.launch { snackbar.showSnackbar(text) }
    }

    fun popContactNav() {
        contactNav = contactNav.dropLast(1)
    }

    /** Opens a contact, optionally stacked above whatever is already open. */
    fun openPerson(personId: String, stack: Boolean = false) {
        val destination = ContactDestination.Person(personId)
        contactNav = if (stack) contactNav + destination else listOf(destination)
    }

    /**
     * Stacks the device on top of whatever is open. From a contact this keeps
     * Back on the contact; from the contact list Back returns straight to the
     * list instead of opening a contact the user never visited.
     */
    fun openDevice(contactId: String) {
        contactNav = contactNav + ContactDestination.Device(contactId)
    }

    // Older builds only wrote the invisible custom MIME row. Re-add the
    // readable note once so the identity shows up in the system Contacts app.
    val healedContacts = remember { mutableSetOf<String>() }
    LaunchedEffect(state.contactGroups) {
        val linked = state.contactGroups.filter {
            it.phoneContactId != 0L && healedContacts.add(it.groupId)
        }
        if (linked.isNotEmpty()) {
            withContext(Dispatchers.IO) {
                linked.forEach { person ->
                    val device = person.devices.firstOrNull() ?: return@forEach
                    PhoneContacts.ensureNote(
                        context,
                        person.phoneContactId,
                        device.contactId,
                        device.displayName,
                    )
                }
            }
        }
    }

    // Apply the global contact-info preference. Off by default; when enabled
    // the chosen side is authoritative for the person, never for a device.
    LaunchedEffect(state.contactGroups, state.photoSync) {
        if (state.photoSync == PhotoSyncMode.OFF) return@LaunchedEffect
        val linked = state.contactGroups
            .filter { it.phoneContactId != 0L }
            .distinctBy { it.phoneContactId }
        if (linked.isEmpty()) return@LaunchedEffect
        // Names follow the same direction as photos. Bi-directional lets the
        // phonebook win only when it actually changed; otherwise the local
        // person name is written back.
        val renamedPeople = withContext(Dispatchers.IO) {
            linked.mapNotNull { person ->
                val phoneName = PhoneContacts.displayName(context, person.phoneContactId)
                val localName = person.displayName
                when {
                    phoneName.isNullOrBlank() -> {
                        if (state.photoSync != PhotoSyncMode.PHONE_TO_MITHAQ &&
                            localName.isNotBlank()
                        ) {
                            PhoneContacts.rename(context, person.phoneContactId, localName)
                        }
                        null
                    }
                    phoneName == localName -> null
                    state.photoSync == PhotoSyncMode.MITHAQ_TO_PHONE -> {
                        PhoneContacts.rename(context, person.phoneContactId, localName)
                        null
                    }
                    else -> person.groupId to phoneName
                }
            }
        }
        renamedPeople.forEach { (personId, name) -> engine.renamePerson(personId, name) }
        val results = withContext(Dispatchers.IO) {
            linked.mapNotNull { person ->
                val target = ContactPhotos.Target(
                    personId = person.groupId,
                    phoneContactId = person.phoneContactId,
                    avatarPath = person.avatarPath,
                    avatarOrigin = person.avatarOrigin,
                    avatarSyncedHash = person.avatarSyncedHash,
                    avatarPhoneHash = person.avatarPhoneHash,
                    phonePhotoSetByUs = person.phonePhotoSetByUs,
                )
                ContactPhotos.sync(context, target, state.photoSync)?.let {
                    person.groupId to it
                }
            }
        }
        results.forEach { (id, sync) ->
            if (sync.changed) {
                engine.applyPersonPhotoSync(
                    id,
                    sync.path,
                    sync.origin,
                    sync.syncedHash,
                    sync.phoneHash,
                    sync.setByUs,
                )
            }
        }
    }

    var avatarTarget by remember { mutableStateOf<String?>(null) }
    var cropSource by remember { mutableStateOf<Bitmap?>(null) }
    var cropTarget by remember { mutableStateOf<String?>(null) }
    var photoMenu by remember { mutableStateOf<String?>(null) }
    var viewingPhoto by remember { mutableStateOf<String?>(null) }
    val avatarPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.GetContent(),
    ) { uri ->
        val target = avatarTarget
        avatarTarget = null
        if (uri == null || target == null) return@rememberLauncherForActivityResult
        scope.launch {
            val bitmap = withContext(Dispatchers.IO) { Avatars.load(context, uri) }
            if (bitmap == null) {
                notify("Could not read that image")
            } else {
                cropTarget = target
                cropSource = bitmap
            }
        }
    }

    fun pickAvatar(target: String) {
        avatarTarget = target
        avatarPicker.launch("image/*")
    }

    cropSource?.let { source ->
        CropAvatarDialog(
            source = source,
            onDismiss = {
                cropSource = null
                cropTarget = null
            },
            onCrop = { cropped ->
                val target = cropTarget
                cropSource = null
                cropTarget = null
                if (target != null) {
                    scope.launch {
                        val path = withContext(Dispatchers.IO) {
                            Avatars.save(context, cropped, target)
                        }
                        if (path == null) {
                            notify("Could not save that image")
                        } else {
                            engine.setPersonAvatar(target, path)
                            notify("Photo updated")
                        }
                    }
                }
            },
        )
    }

    var pendingAuthAction by remember { mutableStateOf<(() -> Unit)?>(null) }
    val credentialFallback = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        val action = pendingAuthAction
        pendingAuthAction = null
        when (result.resultCode) {
            android.app.Activity.RESULT_OK -> action?.invoke()
            android.app.Activity.RESULT_CANCELED -> notify("Verification cancelled")
        }
    }

    fun verifyDeviceThen(subtitle: String, action: () -> Unit) {
        val host = activity
        if (host == null) {
            notify("Device verification is unavailable")
            return
        }
        requestDeviceAuth(
            activity = host,
            subtitle = subtitle,
            onSuccess = action,
            onFailure = { message -> if (message.isNotBlank()) notify(message) },
            onFallback = { intent ->
                pendingAuthAction = action
                credentialFallback.launch(intent)
            },
        )
    }

    // Nearby devices are refreshed only while the app is in front. Discovery
    // is passive: it updates addresses but never opens a connection by itself.
    LaunchedEffect(Unit) {
        while (true) {
            engine.nearbyTick()
            delay(3_000)
        }
    }

    // If our QR is open and someone connects, close it and show the contact.
    LaunchedEffect(showQr, state.sessions) {
        if (!showQr) return@LaunchedEffect
        val newId = state.sessions.firstOrNull { it !in qrBaseline } ?: return@LaunchedEffect
        val name = state.contacts.firstOrNull { it.contactId == newId }?.displayName ?: "the new device"
        showQr = false
        notify("Connected to $name")
    }

    val cameraPermission = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) showScanner = true else notify("Camera permission is needed to scan QR codes")
    }

    val bluetoothPermissions = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { engine.retryBluetooth() }

    val notificationPermission = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { }

    LaunchedEffect(Unit) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS,
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    LaunchedEffect(Unit) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val wanted = mutableListOf(
                Manifest.permission.BLUETOOTH_SCAN,
                Manifest.permission.BLUETOOTH_CONNECT,
                Manifest.permission.BLUETOOTH_ADVERTISE,
            )
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                wanted += Manifest.permission.NEARBY_WIFI_DEVICES
            } else {
                // Android 12 needs location for Wi-Fi Direct discovery.
                wanted += Manifest.permission.ACCESS_FINE_LOCATION
            }
            val missing = wanted.filter {
                ContextCompat.checkSelfPermission(context, it) != PackageManager.PERMISSION_GRANTED
            }
            if (missing.isEmpty()) {
                engine.retryBluetooth()
            } else {
                bluetoothPermissions.launch(missing.toTypedArray())
            }
        } else if (ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.ACCESS_FINE_LOCATION,
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            bluetoothPermissions.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION))
        } else {
            engine.retryBluetooth()
        }
    }

    fun applyCode(text: String) {
        when (val result = engine.addContact(text.trim())) {
            is AddContactResult.Added -> {
                engine.requestConnection(result.contact.contactId)
                notify("Added ${result.contact.displayName}, asking them to allow the connection…")
            }
            is AddContactResult.AlreadyExists -> {
                engine.requestConnection(result.contact.contactId)
                notify("${result.contact.displayName} is already a contact")
            }
            is AddContactResult.Invalid -> notify(result.reason)
        }
    }

    fun importPhoneContacts() {
        val saved = PhoneContacts.savedIdentities(context)
        var added = 0
        var known = 0
        var invalid = 0
        saved.forEach { entry ->
            val key = runCatching {
                android.util.Base64.decode(entry.publicKey, android.util.Base64.NO_WRAP)
            }.getOrNull()
            if (key == null || key.size != 32) {
                invalid++
                return@forEach
            }
            when (engine.importContact(entry.mithaqId, entry.displayName, key)) {
                is AddContactResult.Added -> added++
                is AddContactResult.AlreadyExists -> known++
                is AddContactResult.Invalid -> invalid++
            }
            engine.linkPhoneContact(entry.mithaqId, entry.phoneContactId, entry.phoneName)
        }
        notify(
            when {
                saved.isEmpty() -> "No Mithaq identities found in your phone contacts"
                added > 0 -> "Imported $added contact${if (added == 1) "" else "s"}"
                known > 0 -> "All $known phonebook contacts are already here"
                else -> "No valid identities found"
            },
        )
        if (invalid > 0 && added == 0 && known == 0) {
            notify("Some phone contacts have an invalid saved identity")
        }
    }

    val pickPhoneContact = rememberLauncherForActivityResult(
        ActivityResultContracts.PickContact(),
    ) { uri ->
        val personId = syncPersonId
        syncPersonId = null
        if (uri == null || personId == null) return@rememberLauncherForActivityResult
        val person = state.contactGroups.firstOrNull { it.groupId == personId }
        val device = person?.devices?.firstOrNull()
        val key = device?.let { engine.contactPublicKeyBase64(it.contactId) }
        if (person == null || device == null || key == null) {
            notify("That contact is no longer available")
            return@rememberLauncherForActivityResult
        }
        val link = PhoneContacts.selected(context, uri)
        if (link == null) {
            notify("Could not read that phone contact")
            return@rememberLauncherForActivityResult
        }
        val owner = state.contactGroups.firstOrNull {
            it.phoneContactId == link.contactId && it.groupId != personId
        }
        if (owner != null) {
            notify("${link.displayName} is already linked to ${owner.displayName}")
            return@rememberLauncherForActivityResult
        }
        val storedId = PhoneContacts.storedIdentity(context, link.contactId)
        if (!storedId.isNullOrBlank() && person.devices.none { it.contactId == storedId }) {
            val holder = state.contactGroups.firstOrNull { group ->
                group.devices.any { it.contactId == storedId }
            }
            notify(
                if (holder != null) {
                    "${link.displayName} already holds ${holder.displayName}"
                } else {
                    "${link.displayName} already holds another Mithaq identity"
                },
            )
            return@rememberLauncherForActivityResult
        }
        val saved = PhoneContacts.save(context, link, device.contactId, key, device.displayName)
        if (saved) {
            engine.linkPersonPhoneContact(personId, link.contactId, link.displayName)
            notify("Saved to ${link.displayName}")
        } else {
            notify("Could not update that phone contact")
        }
    }

    val contactsPermissions = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { grants ->
        if (grants.values.any { !it }) {
            pendingImport = false
            syncPersonId = null
            notify("Contacts permission is needed to link or import phone contacts")
            return@rememberLauncherForActivityResult
        }
        if (pendingImport) {
            pendingImport = false
            importPhoneContacts()
        } else if (syncPersonId != null) {
            pickPhoneContact.launch(null)
        }
    }

    fun startPhoneSync(personId: String) {
        syncPersonId = personId
        pendingImport = false
        val missing = listOf(
            Manifest.permission.READ_CONTACTS,
            Manifest.permission.WRITE_CONTACTS,
        ).filter {
            ContextCompat.checkSelfPermission(context, it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isEmpty()) {
            pickPhoneContact.launch(null)
        } else {
            contactsPermissions.launch(missing.toTypedArray())
        }
    }

    fun startPhoneImport() {
        pendingImport = true
        syncPersonId = null
        val missing = listOf(Manifest.permission.READ_CONTACTS).filter {
            ContextCompat.checkSelfPermission(context, it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isEmpty()) {
            pendingImport = false
            importPhoneContacts()
        } else {
            contactsPermissions.launch(missing.toTypedArray())
        }
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            TopAppBar(
                title = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        BrandMark(size = 28.dp)
                        Spacer(Modifier.width(10.dp))
                        Text("Mithaq")
                    }
                },
                actions = {
                    IconButton(onClick = {
                        qrBaseline = state.sessions.toSet()
                        showQr = true
                    }) {
                        Icon(
                            painterResource(R.drawable.ic_qr_code),
                            contentDescription = "Share",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                    titleContentColor = MaterialTheme.colorScheme.onBackground,
                    actionIconContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                ),
            )
        },
        bottomBar = {
            Column {
                HorizontalDivider(
                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f),
                )
                NavigationBar(
                    containerColor = MaterialTheme.colorScheme.background,
                    tonalElevation = 0.dp,
                ) {
                    NavigationBarItem(
                        selected = tab == Tab.CONTACTS,
                        onClick = { tab = Tab.CONTACTS },
                        icon = { Icon(Icons.Filled.Person, contentDescription = null) },
                        label = { Text("Contacts") },
                        colors = navColors(),
                    )
                    NavigationBarItem(
                        selected = tab == Tab.APPS,
                        onClick = { tab = Tab.APPS },
                        icon = { Icon(Icons.Filled.List, contentDescription = null) },
                        label = { Text("Apps") },
                        colors = navColors(),
                    )
                    NavigationBarItem(
                        selected = tab == Tab.SETTINGS,
                        onClick = { tab = Tab.SETTINGS },
                        icon = { Icon(Icons.Filled.Settings, contentDescription = null) },
                        label = { Text("Settings") },
                        colors = navColors(),
                    )
                }
            }
        },
        floatingActionButton = {
            if (tab == Tab.CONTACTS) {
                FloatingActionButton(
                    onClick = { showAdd = true },
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary,
                ) {
                    Icon(Icons.Filled.Add, contentDescription = "Add contact")
                }
            }
        },
    ) { padding ->
        if (tab == Tab.CONTACTS) {
            ContactsScreen(
                state = state,
                modifier = Modifier.fillMaxSize().padding(padding),
                onAdd = { showAdd = true },
                onOpen = { deviceId -> openDevice(deviceId) },
                onOpenPerson = { personId -> openPerson(personId) },
                onApprove = {
                    engine.approvePerson(it)
                    notify("Connection allowed")
                },
                onDeny = {
                    engine.rejectPerson(it)
                    notify("Request rejected")
                },
            )
        } else if (tab == Tab.APPS) {
            AppsScreen(
                state = state,
                engine = engine,
                modifier = Modifier.fillMaxSize().padding(padding),
                onNotify = ::notify,
            )
        } else {
            SettingsScreen(
                state = state,
                engine = engine,
                modifier = Modifier.fillMaxSize().padding(padding),
                onChangeName = { showName = true },
                onNotify = ::notify,
                onOpenDiagnostics = { showDiagnostics = true },
                onOpenNat = { showNat = true },
                onOpenDht = { showDht = true },
                onOpenIroh = { showIroh = true },
                onOpenBluetooth = { showBluetoothSettings = true },
                onOpenWifi = { showWifiSettings = true },
                onOpenBackup = {
                    verifyDeviceThen(
                        "Confirm it's you before showing your identity backup",
                    ) { showBackup = true }
                },
                onOpenRestore = { showRestore = true },
                onImportPhoneContacts = { startPhoneImport() },
            )
        }
    }

    if (showAdd) {
        AddContactDialog(
            state = state,
            engine = engine,
            onDismiss = { showAdd = false },
            onScanQr = {
                showAdd = false
                if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                    PackageManager.PERMISSION_GRANTED
                ) {
                    showScanner = true
                } else {
                    cameraPermission.launch(Manifest.permission.CAMERA)
                }
            },
            onAdded = { id, name ->
                showAdd = false
                engine.requestConnection(id)
                notify("Added $name, asking them to allow the connection…")
            },
            onNotify = ::notify,
        )
    }

    if (showDiagnostics) {
        DiagnosticsScreen(engine = engine, onDismiss = { showDiagnostics = false })
    }

    if (showNat) {
        NatDiagnosticsScreen(
            state = state,
            engine = engine,
            onDismiss = { showNat = false },
            onNotify = ::notify,
        )
    }

    if (showDht) {
        DhtSettingsScreen(
            state = state,
            engine = engine,
            onDismiss = { showDht = false },
            onNotify = ::notify,
        )
    }

    if (showName) {
        NameDialog(
            current = state.displayName,
            onDismiss = { showName = false },
            onSave = {
                engine.setDisplayName(it)
                showName = false
                notify("Name updated")
            },
        )
    }

    // Contact -> devices -> back -> contact -> devices ... Each destination is
    // one step in the stack, so Back always returns to the previous screen.
    when (val destination = contactNav.lastOrNull()) {
        is ContactDestination.Person -> {
            val person = state.contactGroups.firstOrNull { it.groupId == destination.personId }
            if (person != null) {
                PersonDialog(
                    person = person,
                    allDevices = state.contacts,
                    connectionSpeed = connectionSpeed(
                        person.devices.first().contactId,
                        state.appConnections,
                    ),
                    phoneToMithaqSync = state.photoSync == PhotoSyncMode.PHONE_TO_MITHAQ,
                    onDismiss = ::popContactNav,
                    onOpenDevice = { deviceId ->
                        contactNav = contactNav + ContactDestination.Device(deviceId)
                    },
                    onRename = {
                        engine.renamePerson(person.groupId, it)
                        notify("Contact renamed")
                    },
                    onMoveDevice = { deviceId ->
                        engine.moveDeviceToPerson(deviceId, person.groupId)
                        notify("Device moved to ${person.displayName}")
                    },
                    onPhotoOptions = { photoMenu = person.groupId },
                    onLinkPhoneContact = { startPhoneSync(person.groupId) },
                    onUnlinkPhoneContact = {
                        engine.unlinkPersonPhoneContact(person.groupId)
                        notify("Phone contact unlinked")
                    },
                    onBlockChange = { blocked ->
                        engine.setPersonBlocked(person.groupId, blocked)
                        notify(if (blocked) "Contact blocked" else "Contact unblocked")
                    },
                    onApprove = {
                        engine.approvePerson(person.groupId)
                        notify("Connection allowed")
                    },
                    onDeny = {
                        engine.rejectPerson(person.groupId)
                        notify("Request rejected")
                    },
                    onRequest = {
                        engine.requestPerson(person.groupId)
                        notify("Connection request sent")
                    },
                )
            }
        }
        is ContactDestination.Device -> {
            val contact = state.contacts.firstOrNull { it.contactId == destination.contactId }
            if (contact != null) {
                val person = state.contactGroups.firstOrNull { it.groupId == contact.personId }
                ContactDialog(
                    contact = contact,
                    personName = person?.displayName ?: contact.personName,
                    personAvatarPath = person?.avatarPath ?: contact.avatarPath,
                    personDeviceCount = person?.devices?.size ?: 1,
                    commonApps = person?.commonApps ?: contact.remoteApps,
                    otherPeople = state.contactGroups.filter {
                        it.groupId != contact.personId && it.isInContactBook()
                    },
                    engine = engine,
                    onDismiss = ::popContactNav,
                    onNotify = ::notify,
                    onMoveToPerson = { targetId ->
                        engine.moveDeviceToPerson(contact.contactId, targetId)
                        notify("Device moved")
                        openPerson(targetId)
                    },
                    onMoveToNewContact = {
                        engine.detachDevice(contact.contactId)
                        notify("New contact created")
                        openPerson(contact.contactId)
                    },
                    onApprove = {
                        person?.let {
                            engine.approvePerson(it.groupId)
                            notify("Connection allowed")
                        }
                    },
                    onDeny = {
                        person?.let {
                            engine.rejectPerson(it.groupId)
                            notify("Request rejected")
                        }
                    },
                    onRequest = {
                        engine.requestConnection(contact.contactId)
                        notify("Connection request sent")
                    },
                    connectionSpeed = connectionSpeed(contact.contactId, state.appConnections),
                )
            }
        }
        null -> Unit
    }

    photoMenu?.let { target ->
        val person = state.contactGroups.firstOrNull { it.groupId == target }
        if (person != null) {
            val menuPath = person.avatarPath
            AvatarOptionsDialog(
                name = person.displayName,
                subtitle = "Contact photo",
                imagePath = menuPath,
                onDismiss = { photoMenu = null },
                onView = {
                    photoMenu = null
                    viewingPhoto = menuPath
                },
                onChange = {
                    photoMenu = null
                    pickAvatar(target)
                },
                onRemove = {
                    photoMenu = null
                    val phoneId = person.phoneContactId
                    scope.launch {
                        val phoneHash = withContext(Dispatchers.IO) {
                            if (phoneId != 0L) {
                                ContactPhotos.currentPhonePhotoHash(context, phoneId)
                            } else {
                                ""
                            }
                        }
                        engine.clearPersonAvatar(target, phoneHash)
                        notify("Photo removed")
                    }
                },
            )
        }
    }

    viewingPhoto?.let { path ->
        if (path.isNotBlank()) {
            PhotoViewerDialog(path) { viewingPhoto = null }
        }
    }

    if (showQr) {
        QrShareScreen(
            state = state,
            engine = engine,
            onDismiss = { showQr = false },
            onNotify = ::notify,
        )
    }

    if (showIroh) {
        IrohSettingsScreen(
            state = state,
            engine = engine,
            onDismiss = { showIroh = false },
            onNotify = ::notify,
        )
    }

    if (showBluetoothSettings) {
        BluetoothSettingsScreen(
            state = state,
            engine = engine,
            onDismiss = { showBluetoothSettings = false },
        )
    }

    if (showWifiSettings) {
        WifiSettingsScreen(
            state = state,
            engine = engine,
            onDismiss = { showWifiSettings = false },
        )
    }

    if (showBackup) {
        BackupIdentityScreen(
            engine = engine,
            onDismiss = { showBackup = false },
            onNotify = ::notify,
        )
    }

    if (showRestore) {
        RestoreIdentityScreen(
            engine = engine,
            onDismiss = { showRestore = false },
            onNotify = ::notify,
        )
    }

    if (showScanner) {
        QrScannerDialog(
            onResult = { text ->
                scope.launch {
                    showScanner = false
                    applyCode(text)
                }
            },
            onDismiss = { showScanner = false },
        )
    }

    val pendingApp = state.apps.firstOrNull { !it.approved && !it.revoked }
    if (pendingApp != null && pendingApp.appId != dismissedAccess) {
        val pendingLabel = appLabel(pendingApp.appId)
        AlertDialog(
            onDismissRequest = { dismissedAccess = pendingApp.appId },
            title = { Text("Allow $pendingLabel?") },
            text = {
                Text(
                    "$pendingLabel wants to see your contacts and open " +
                        "connections. Nothing is shared until you allow it.",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    engine.allowApplication(pendingApp.appId)
                    MithaqNotifier.cancelAccess(context, pendingApp.appId)
                    dismissedAccess = pendingApp.appId
                    notify("$pendingLabel allowed")
                }) { Text("Allow") }
            },
            dismissButton = {
                Row {
                    TextButton(onClick = {
                        dismissedAccess = pendingApp.appId
                    }) { Text("Not now") }
                    TextButton(onClick = {
                        engine.revokeApplication(pendingApp.appId)
                        MithaqNotifier.cancelAccess(context, pendingApp.appId)
                        dismissedAccess = pendingApp.appId
                        notify("$pendingLabel blocked")
                    }) { Text("Block") }
                }
            },
        )
    }
}

/**
 * Full-screen dialogs draw their own surface, so let them extend behind the
 * system bars; content still pads itself for the bars.
 */
private val FullScreenDialogProps = androidx.compose.ui.window.DialogProperties(
    usePlatformDefaultWidth = false,
    decorFitsSystemWindows = false,
)

/** Match the dialog window's bar icons to the surface it draws. */
@Composable
private fun DialogSystemBars() {
    val view = LocalView.current
    val lightSurface = MaterialTheme.colorScheme.background.luminance() > 0.5f
    SideEffect {
        val window = (view.parent as? androidx.compose.ui.window.DialogWindowProvider)
            ?.window ?: return@SideEffect
        WindowCompat.getInsetsController(window, view).apply {
            isAppearanceLightStatusBars = lightSurface
            isAppearanceLightNavigationBars = lightSurface
        }
    }
}

@Composable
private fun navColors() = NavigationBarItemDefaults.colors(
    selectedIconColor = MaterialTheme.colorScheme.onPrimaryContainer,
    selectedTextColor = MaterialTheme.colorScheme.primary,
    indicatorColor = MaterialTheme.colorScheme.primaryContainer,
    unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
    unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant,
)

@Composable
private fun SearchField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerLow)
            .border(
                1.dp,
                MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f),
                RoundedCornerShape(16.dp),
            )
            .padding(horizontal = 14.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            Icons.Filled.Search,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(18.dp),
        )
        Spacer(Modifier.width(10.dp))
        Box(Modifier.weight(1f)) {
            if (value.isEmpty()) {
                Text(
                    placeholder,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                singleLine = true,
                textStyle = MaterialTheme.typography.bodyMedium.copy(
                    color = MaterialTheme.colorScheme.onSurface,
                ),
                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                modifier = Modifier.fillMaxWidth(),
            )
        }
        if (value.isNotEmpty()) {
            IconButton(onClick = { onValueChange("") }, modifier = Modifier.size(28.dp)) {
                Icon(
                    Icons.Filled.Close,
                    contentDescription = "Clear search",
                    modifier = Modifier.size(16.dp),
                )
            }
        }
    }
}

@Composable
private fun ContactsScreen(
    state: EngineSnapshot,
    modifier: Modifier,
    onAdd: () -> Unit,
    onOpen: (String) -> Unit,
    onOpenPerson: (String) -> Unit,
    onApprove: (String) -> Unit,
    onDeny: (String) -> Unit,
) {
    val listed = state.contactGroups.filter { it.isInContactBook() }
    val pending = state.contactGroups.filter { it.pendingIncoming }
    if (listed.isEmpty() && pending.isEmpty()) {
        Column(
            modifier = modifier.padding(32.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            BrandLink(size = 64.dp)
            Spacer(Modifier.height(20.dp))
            Text("No contacts yet", style = MaterialTheme.typography.headlineSmall)
            Spacer(Modifier.height(8.dp))
            Text(
                "Add someone nearby, scan their QR code, or enter their local IP.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(24.dp))
            Button(onClick = onAdd) { Text("Add contact") }
        }
    } else {
        var query by rememberSaveable { mutableStateOf("") }
        val needle = query.trim()
        fun matches(group: ContactGroupView): Boolean =
            needle.isEmpty() || group.displayName.contains(needle, ignoreCase = true)
        val groups = listed.filter(::matches)
        val requests = pending.filter(::matches)
        var expandedGroupId by remember { mutableStateOf<String?>(null) }
        LazyColumn(
            modifier = modifier,
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item {
                SearchField(
                    value = query,
                    onValueChange = { query = it },
                    placeholder = "Search contacts",
                )
            }
            if (requests.isNotEmpty()) {
                item {
                    Text(
                        "Connection requests",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(start = 4.dp, top = 4.dp, bottom = 2.dp),
                    )
                }
                items(requests, key = { "request-${it.groupId}" }) { person ->
                    RequestRow(
                        person = person,
                        onApprove = { onApprove(person.groupId) },
                        onDeny = { onDeny(person.groupId) },
                    )
                }
                item { Spacer(Modifier.height(8.dp)) }
            }
            if (groups.isNotEmpty() || needle.isNotEmpty()) {
                item {
                    val count = groups.size
                    Text(
                        when {
                            needle.isNotEmpty() -> "$count ${if (count == 1) "match" else "matches"}"
                            count == 1 -> "1 contact"
                            else -> "$count contacts"
                        },
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(start = 4.dp, bottom = 4.dp),
                    )
                }
            }
            if (groups.isEmpty() && needle.isNotEmpty()) {
                item {
                    Text(
                        "No contacts match \"$needle\".",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 4.dp, vertical = 12.dp),
                    )
                }
            }
            items(groups, key = { it.groupId }) { group ->
                ContactGroupRow(
                    group = group,
                    expanded = expandedGroupId == group.groupId,
                    onOpenPerson = onOpenPerson,
                    onOpenDevice = onOpen,
                    onToggle = {
                        expandedGroupId = if (expandedGroupId == group.groupId) {
                            null
                        } else {
                            group.groupId
                        }
                    },
                )
            }
            item { Spacer(Modifier.height(72.dp)) }
        }
    }
}

@Composable
private fun RequestRow(
    person: ContactGroupView,
    onApprove: () -> Unit,
    onDeny: () -> Unit,
) {
    Card(
        shape = RoundedCornerShape(20.dp),
        border = BorderStroke(
            1.dp,
            MaterialTheme.colorScheme.secondary.copy(alpha = 0.3f),
        ),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.secondaryContainer,
        ),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.fillMaxWidth().padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Avatar(
                    person.displayName,
                    imagePath = person.avatarPath,
                )
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        person.displayName,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Medium,
                    )
                    Text(
                        if (person.devices.size == 1) {
                            "Wants to connect. Nothing is shared until you allow it."
                        } else {
                            "${person.devices.size} devices want to connect. Nothing is shared " +
                                "until you allow it."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                    )
                }
            }
            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = onApprove) { Text("Allow") }
                OutlinedButton(onClick = onDeny) { Text("Reject") }
            }
        }
    }
}

@Composable
private fun ContactGroupRow(
    group: ContactGroupView,
    expanded: Boolean,
    onOpenPerson: (String) -> Unit,
    onOpenDevice: (String) -> Unit,
    onToggle: () -> Unit,
) {
    val chevronTurn by animateFloatAsState(
        targetValue = if (expanded) 180f else 0f,
        animationSpec = tween(220),
        label = "contact-chevron",
    )
    Card(
        onClick = onToggle,
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        border = BorderStroke(
            1.dp,
            MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f),
        ),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        ),
    ) {
        Column(Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier.fillMaxWidth()
                    .padding(start = 16.dp, end = 10.dp, top = 13.dp, bottom = 13.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.noRippleClickable { onOpenPerson(group.groupId) }) {
                    Avatar(
                        group.displayName,
                        imagePath = group.avatarPath,
                    )
                }
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        group.displayName,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Medium,
                    )
                    Spacer(Modifier.height(2.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            Modifier
                                .size(7.dp)
                                .background(contactGroupStatusColor(group), CircleShape),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            contactGroupStatus(group),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(CircleShape)
                        .background(
                            if (expanded) {
                                MaterialTheme.colorScheme.secondary.copy(alpha = 0.12f)
                            } else {
                                Color.Transparent
                            },
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        Icons.Filled.KeyboardArrowDown,
                        contentDescription = if (expanded) "Collapse" else "Expand",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(22.dp).rotate(chevronTurn),
                    )
                }
            }
            AnimatedVisibility(
                visible = expanded,
                enter = expandVertically(tween(220)) + fadeIn(tween(160)),
                exit = shrinkVertically(tween(180)) + fadeOut(tween(120)),
            ) {
                Column {
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    group.devices.forEachIndexed { index, device ->
                        if (index > 0) {
                            HorizontalDivider(
                                modifier = Modifier.padding(start = 74.dp, end = 16.dp),
                                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f),
                            )
                        }
                        DeviceRow(
                            device = device,
                            onClick = { onOpenDevice(device.contactId) },
                        )
                    }
                    Spacer(Modifier.height(4.dp))
                }
            }
        }
    }
}

@Composable
private fun DeviceRow(device: ContactView, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(start = 28.dp, end = 14.dp, top = 11.dp, bottom = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier.size(34.dp),
            contentAlignment = Alignment.Center,
        ) {
            DeviceIcon(device.deviceKind, size = 19)
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                device.displayName,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(2.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier
                        .size(7.dp)
                        .background(contactStatusColor(device), CircleShape),
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    contactStatus(device),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Icon(
            Icons.AutoMirrored.Filled.KeyboardArrowRight,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.outline,
            modifier = Modifier.size(18.dp),
        )
    }
}

@Composable
private fun CropAvatarDialog(
    source: Bitmap,
    onDismiss: () -> Unit,
    onCrop: (Bitmap) -> Unit,
) {
    var boxSide by remember { mutableStateOf(0f) }
    var scale by remember { mutableStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = RoundedCornerShape(24.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
        ) {
            Column(
                Modifier.padding(20.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    "Crop photo",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold,
                )
                Spacer(Modifier.height(16.dp))
                Box(
                    Modifier
                        .size(300.dp)
                        .clip(RoundedCornerShape(16.dp))
                        .background(Color.Black)
                        .onSizeChanged {
                            boxSide = it.width.toFloat()
                            scale = 1f
                            offset = Offset.Zero
                        }
                        .pointerInput(source) {
                            detectTransformGestures { _, pan, zoom, _ ->
                                scale = (scale * zoom).coerceIn(1f, 4f)
                                val box = size.width.toFloat()
                                val base = if (box > 0f) {
                                    maxOf(box / source.width, box / source.height)
                                } else {
                                    1f
                                }
                                val maxX = ((source.width * base * scale - box) / 2f)
                                    .coerceAtLeast(0f)
                                val maxY = ((source.height * base * scale - box) / 2f)
                                    .coerceAtLeast(0f)
                                offset = Offset(
                                    (offset.x + pan.x).coerceIn(-maxX, maxX),
                                    (offset.y + pan.y).coerceIn(-maxY, maxY),
                                )
                            }
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Image(
                        bitmap = source.asImageBitmap(),
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .fillMaxSize()
                            .graphicsLayer(
                                scaleX = scale,
                                scaleY = scale,
                                translationX = offset.x,
                                translationY = offset.y,
                            ),
                    )
                }
                Spacer(Modifier.height(12.dp))
                Text(
                    "Drag to position, pinch to zoom.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(12.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = onDismiss) { Text("Cancel") }
                    TextButton(
                        onClick = {
                            val box = boxSide
                            if (box <= 0f) return@TextButton
                            val base = maxOf(box / source.width, box / source.height)
                            val finalScale = base * scale
                            val side = (box / finalScale)
                                .coerceAtMost(minOf(source.width, source.height).toFloat())
                            val sideInt = side.roundToInt().coerceAtLeast(1)
                            val centerX = source.width / 2f - offset.x / finalScale
                            val centerY = source.height / 2f - offset.y / finalScale
                            val left = (centerX - side / 2f).roundToInt()
                                .coerceIn(0, source.width - sideInt)
                            val top = (centerY - side / 2f).roundToInt()
                                .coerceIn(0, source.height - sideInt)
                            onCrop(Bitmap.createBitmap(source, left, top, sideInt, sideInt))
                        },
                    ) { Text("Done") }
                }
            }
        }
    }
}

@Composable
private fun DeviceIcon(kind: DeviceKind, size: Int = 44) {
    Icon(
        painter = painterResource(kind.iconRes()),
        contentDescription = kind.label,
        tint = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.size(size.dp),
    )
}

private fun DeviceKind.iconRes(): Int = when (this) {
    DeviceKind.PHONE -> R.drawable.ic_device_phone
    DeviceKind.TABLET -> R.drawable.ic_device_tablet
    DeviceKind.LAPTOP -> R.drawable.ic_device_laptop
    DeviceKind.TV -> R.drawable.ic_device_tv
    DeviceKind.WATCH -> R.drawable.ic_device_watch
    DeviceKind.CAR -> R.drawable.ic_device_car
    DeviceKind.UNKNOWN -> R.drawable.ic_device_unknown
}

@Composable
private fun Avatar(
    name: String,
    size: Int = 44,
    imagePath: String? = null,
    fallback: DeviceKind? = null,
) {
    val bitmap = remember(imagePath, imagePath?.let { File(it).lastModified() }) {
        imagePath?.takeIf { it.isNotBlank() }?.let {
            runCatching { BitmapFactory.decodeFile(it) }.getOrNull()
        }
    }
    if (bitmap != null) {
        Image(
            bitmap = bitmap.asImageBitmap(),
            contentDescription = name,
            contentScale = ContentScale.Crop,
            modifier = Modifier.size(size.dp).clip(CircleShape),
        )
        return
    }
    if (fallback != null) {
        DeviceIcon(fallback, size)
        return
    }
    val palette = listOf(
        Color(0xFF0F4D3A),
        Color(0xFF3F5E52),
        Color(0xFF8B6A2E),
        Color(0xFF5E6B62),
        Color(0xFF6B5540),
        Color(0xFF2E4A3F),
    )
    val color = palette[(name.hashCode() and 0x7fffffff) % palette.size]
    Box(
        Modifier.size(size.dp).background(color.copy(alpha = 0.15f), CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            name.trim().take(1).uppercase().ifEmpty { "?" },
            color = color,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
        )
    }
}

@Composable
private fun AvatarOptionsDialog(
    name: String,
    subtitle: String,
    imagePath: String,
    onDismiss: () -> Unit,
    onView: () -> Unit,
    onChange: () -> Unit,
    onRemove: () -> Unit,
) {
    val hasPhoto = imagePath.isNotBlank()
    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = RoundedCornerShape(24.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            tonalElevation = 6.dp,
        ) {
            Column(Modifier.fillMaxWidth().padding(vertical = 10.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Avatar(name, size = 48, imagePath = imagePath)
                    Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            name,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            if (hasPhoto) subtitle else "No photo",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                HorizontalDivider(
                    color = MaterialTheme.colorScheme.outlineVariant,
                    modifier = Modifier.padding(vertical = 4.dp),
                )
                PhotoOptionRow(
                    iconRes = R.drawable.ic_visibility,
                    label = "View photo",
                    enabled = hasPhoto,
                    onClick = onView,
                )
                PhotoOptionRow(
                    iconRes = R.drawable.ic_edit,
                    label = "Change photo",
                    onClick = onChange,
                )
                PhotoOptionRow(
                    iconRes = R.drawable.ic_delete,
                    label = "Remove photo",
                    enabled = hasPhoto,
                    destructive = true,
                    onClick = onRemove,
                )
            }
        }
    }
}

@Composable
private fun PhotoOptionRow(
    iconRes: Int,
    label: String,
    enabled: Boolean = true,
    destructive: Boolean = false,
    onClick: () -> Unit,
) {
    val color = when {
        !enabled -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f)
        destructive -> MaterialTheme.colorScheme.error
        else -> MaterialTheme.colorScheme.onSurface
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            painterResource(iconRes),
            contentDescription = null,
            tint = color,
            modifier = Modifier.size(20.dp),
        )
        Spacer(Modifier.width(14.dp))
        Text(label, style = MaterialTheme.typography.bodyLarge, color = color)
    }
}

@Composable
private fun PhotoViewerDialog(imagePath: String, onDismiss: () -> Unit) {
    val bitmap = remember(imagePath, File(imagePath).lastModified()) {
        runCatching { BitmapFactory.decodeFile(imagePath) }.getOrNull()
    }
    Dialog(
        onDismissRequest = onDismiss,
        properties = FullScreenDialogProps,
    ) {
        Box(
            Modifier
                .fillMaxSize()
                .background(Color.Black)
                .clickable(onClick = onDismiss),
            contentAlignment = Alignment.Center,
        ) {
            bitmap?.let {
                Image(
                    bitmap = it.asImageBitmap(),
                    contentDescription = "Photo",
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxSize().padding(16.dp),
                )
            }
            IconButton(
                onClick = onDismiss,
                modifier = Modifier.align(Alignment.TopEnd).safeDrawingPadding().padding(8.dp),
            ) {
                Icon(
                    imageVector = Icons.Filled.Close,
                    contentDescription = "Close",
                    tint = Color.White,
                )
            }
        }
    }
}

@Composable
private fun BackupIdentityScreen(
    engine: MithaqEngine,
    onDismiss: () -> Unit,
    onNotify: (String) -> Unit,
) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    var protect by remember { mutableStateOf(false) }
    var password by remember { mutableStateOf("") }
    var confirm by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var code by remember {
        mutableStateOf(runCatching { engine.exportIdentity("") }.getOrDefault(""))
    }
    val passwordTooShort = protect && password.length < 6
    val passwordsDiffer = protect && confirm.isNotEmpty() && confirm != password

    fun showBackup() {
        when {
            password.length < 6 -> error = "Use at least 6 characters."
            password != confirm -> error = "Passwords don't match."
            else -> {
                code = runCatching { engine.exportIdentity(password) }.getOrDefault("")
                error = null
            }
        }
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
        onNotify(if (saved) "Identity backup saved" else "Could not save the backup")
    }

    ScreenDialog(onDismiss = onDismiss) {
        ScreenHeader("Back up identity", onDismiss)
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            item {
                Text(
                    "Save this to keep the same identity after reinstalling or moving to a new device. " +
                        "Restore it there and the people who saved you can still reach you — no need " +
                        "to re-pair or share a new code.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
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
                            "This code is your private key. Anyone who gets it can impersonate " +
                                "this device. Keep it secret — protect it with a password if " +
                                "you'll store it anywhere shared.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onTertiaryContainer,
                        )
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
                                "Encrypts the code and file. You'll enter this password when restoring.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Switch(
                            checked = protect,
                            onCheckedChange = { checked ->
                                protect = checked
                                password = ""
                                confirm = ""
                                error = null
                                code = if (checked) {
                                    ""
                                } else {
                                    runCatching { engine.exportIdentity("") }.getOrDefault("")
                                }
                            },
                        )
                    }
                    if (protect) {
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        Column(Modifier.fillMaxWidth().padding(16.dp)) {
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
                                modifier = Modifier.fillMaxWidth(),
                            ) { Text("Show backup") }
                        }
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
                        onClick = { saveFile.launch("mithaq-identity.mithaqkey") },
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
            } else if (protect) {
                item {
                    Text(
                        "Set a password above, then tap \"Show backup\".",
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
private fun RestoreIdentityScreen(
    engine: MithaqEngine,
    onDismiss: () -> Unit,
    onNotify: (String) -> Unit,
) {
    val context = LocalContext.current
    var code by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var restored by remember { mutableStateOf(false) }
    var showScanner by remember { mutableStateOf(false) }
    var showConfirm by remember { mutableStateOf(false) }
    val needsPassword = IdentityBackup.isEncrypted(code)

    fun setCode(value: String) {
        code = value.trim()
        error = null
        if (!IdentityBackup.isEncrypted(code)) password = ""
    }

    fun restore() {
        if (!IdentityBackup.looksLikeBackup(code)) {
            error = "That doesn't look like a Mithaq identity backup."
            return
        }
        if (needsPassword && password.isBlank()) {
            error = "Enter the password for this backup."
            return
        }
        error = null
        engine.restoreIdentity(code, password)
            .onSuccess {
                restored = true
                onNotify("Identity restored")
            }
            .onFailure {
                error = when {
                    it is IdentityBackup.WrongPasswordException ->
                        "Wrong password. Check it and try again."
                    needsPassword ->
                        "Could not decrypt this backup. Check the password and try again."
                    else ->
                        "This backup is damaged or incomplete."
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
            error = "That file isn't a Mithaq identity backup."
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
        ScreenHeader("Restore identity", onDismiss)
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
                        },
                        singleLine = true,
                        label = { Text("Password") },
                        supportingText = { Text("This backup is password-protected.") },
                        visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(),
                        modifier = Modifier.fillMaxWidth(),
                    )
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
                        if (!IdentityBackup.looksLikeBackup(code)) {
                            error = "That doesn't look like a Mithaq identity backup."
                        } else {
                            showConfirm = true
                        }
                    },
                    enabled = code.isNotBlank(),
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("Restore identity") }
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
                    error = "That QR code isn't a Mithaq identity backup."
                }
            },
            onDismiss = { showScanner = false },
        )
    }

    if (showConfirm) {
        AlertDialog(
            onDismissRequest = { showConfirm = false },
            title = { Text("Replace this device's identity?") },
            text = {
                Text(
                    "The current identity will be overwritten. If you haven't backed " +
                        "it up, people who saved this device will need to pair again.\n\n" +
                        "Use a restored identity on only one device at a time. If the old " +
                        "device still uses this key, the two will conflict.",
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

    if (restored) {
        AlertDialog(
            onDismissRequest = { },
            title = { Text("Identity restored") },
            text = {
                Text(
                    "Mithaq will restart to use the restored identity. Your contacts and " +
                        "settings stay on this device.",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    android.os.Process.killProcess(android.os.Process.myPid())
                }) { Text("Restart Mithaq") }
            },
        )
    }
}

@Composable
private fun QrShareScreen(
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
                                    style = if (readyPairing.code.length > 6) {
                                        MaterialTheme.typography.headlineMedium
                                    } else {
                                        MaterialTheme.typography.displaySmall
                                    },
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
private fun ShareAddressCard(address: String, onCopy: () -> Unit) {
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

@Composable
private fun BluetoothSettingsScreen(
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
private fun WifiSettingsScreen(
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
                        subtitle = "Used automatically when you are both nearby",
                        enabled = state.options.wifiDirect,
                        onEnabled = {
                            engine.setConnectionOptions(state.options.copy(wifiDirect = it))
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

@Composable
private fun IrohSettingsScreen(
    state: EngineSnapshot,
    engine: MithaqEngine,
    onDismiss: () -> Unit,
    onNotify: (String) -> Unit,
) {
    var revision by remember { mutableStateOf(0) }
    var newServer by remember { mutableStateOf("") }
    var newRelay by remember { mutableStateOf("") }
    var serverMenu by remember { mutableStateOf(false) }
    val servers = remember(revision) { engine.servers() }
    val selected = remember(revision) { engine.selectedServer() }
    val relayServers = remember(revision) { engine.relayServers() }

    ScreenDialog(onDismiss = onDismiss) {
        ScreenHeader("Iroh", onDismiss)
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                SettingsCard {
                    TransportToggle(
                        title = "Iroh",
                        subtitle = "Direct connection across networks",
                        enabled = state.options.iroh,
                        onEnabled = { engine.setConnectionOptions(state.options.copy(iroh = it)) },
                    )
                }
            }
            item {
                SectionLabel("Rendezvous")
                SettingsCard {
                    TransportToggle(
                        title = "Rendezvous",
                        subtitle = if (state.options.iroh) {
                            "Short code introduction; the server only sees ciphertext"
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
                            "Discovery server",
                            style = MaterialTheme.typography.bodyLarge,
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            "Only sealed pairing codes are exchanged here. The server " +
                                "cannot read the ticket or any messages.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(12.dp))
                        Box {
                            OutlinedButton(
                                onClick = { serverMenu = true },
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text(
                                    selected?.substringAfter("://") ?: "Not selected",
                                    modifier = Modifier.weight(1f),
                                    textAlign = TextAlign.Start,
                                )
                                Text("▾")
                            }
                            DropdownMenu(
                                expanded = serverMenu,
                                onDismissRequest = { serverMenu = false },
                                modifier = Modifier.fillMaxWidth(0.9f),
                            ) {
                                servers.forEach { url ->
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
                                            if (url == selected) {
                                                Text("✓", color = MaterialTheme.colorScheme.primary)
                                            }
                                        },
                                        onClick = {
                                            engine.selectServer(url)
                                            serverMenu = false
                                            revision++
                                        },
                                    )
                                }
                            }
                        }
                        val removable = servers.filterNot { engine.isDefaultServer(it) }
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
                                            onNotify("Server removed")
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
                            value = newServer,
                            onValueChange = { newServer = it },
                            label = { Text("Add discovery server") },
                            placeholder = { Text("https://example.com") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Spacer(Modifier.height(8.dp))
                        Button(onClick = {
                            val value = newServer.trim()
                            if (engine.addServer(value)) {
                                engine.selectServer(value)
                                newServer = ""
                                revision++
                                onNotify("Server saved")
                            } else {
                                onNotify("Enter a full http:// or https:// address")
                            }
                        }) { Text("Add server") }
                    }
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
                    LongInfoRow("Active relay", engine.relayServer() ?: "None")
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    Text(
                        "Relays are off by default, so Iroh uses direct paths only. " +
                            "Enabling this lets n0 relays coordinate a path and carry " +
                            "traffic as a last resort. Custom relays are added alongside them. " +
                            "Either way, Mithaq traffic stays end-to-end encrypted.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(16.dp),
                    )
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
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
                                "Built in, used only when Relay is on",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    relayServers.forEach { url ->
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(start = 16.dp, top = 4.dp, bottom = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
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
                                onNotify("Enter a full http:// or https:// address")
                            }
                        }) { Text("Add relay") }
                    }
                }
            }
            item { Spacer(Modifier.height(24.dp)) }
        }
    }
}

@Composable
private fun NatDiagnosticsScreen(
    state: EngineSnapshot,
    engine: MithaqEngine,
    onDismiss: () -> Unit,
    onNotify: (String) -> Unit,
) {
    var revision by remember { mutableStateOf(0) }
    var newServer by remember { mutableStateOf("") }
    var serverMenu by remember { mutableStateOf(false) }
    var running by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val servers = remember(revision) { engine.stunServers() }
    val selected = remember(revision) { engine.selectedStunServer() }
    val result = state.nat
    val preview = remember(revision, state.options.iroh, result?.ranAtEpochMs) {
        engine.networkPreview()
    }

    fun runTest() {
        if (!state.options.stun || running) return
        running = true
        scope.launch {
            val value = engine.runNatDiagnostics()
            running = false
            onNotify(
                if (value.error == null) "Network test finished"
                else "Test finished: ${value.error}",
            )
        }
    }

    ScreenDialog(onDismiss = onDismiss) {
        ScreenHeader("STUN", onDismiss)
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                SettingsCard {
                    Text(
                        if (state.options.stun) {
                            "STUN is on. Mithaq uses it automatically when it needs " +
                                "your public address, including after network changes. " +
                                "Requests go only to the servers listed here; no Mithaq " +
                                "server is involved."
                        } else {
                            "STUN is off. Mithaq will not contact a STUN server. " +
                                "Turn it on from Settings → Connectivity to let it " +
                                "measure the public address automatically."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(16.dp),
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
                SectionLabel("This network")
                SettingsCard {
                    LongInfoRow(
                        "Local addresses",
                        preview.localAddresses
                            .map { it.substringBefore('%') }
                            .joinToString("\n")
                            .ifEmpty { "None found" },
                    )
                    val upnp = preview.upnp
                    if (upnp != null) {
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        NatValueRow("Router mapping", upnp)
                    }
                    val stun = preview.stun
                    if (stun != null) {
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        NatValueRow("STUN address", stun)
                    }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    NatValueRow(
                        "Iroh",
                        when {
                            preview.irohDirect.isNotEmpty() && preview.irohRelay != null ->
                                "${preview.irohDirect.size} direct address(es), relay configured"
                            preview.irohDirect.isNotEmpty() ->
                                "${preview.irohDirect.size} direct address(es)"
                            preview.irohRelay != null -> "Relay configured"
                            else -> "Not available"
                        },
                    )
                }
            }

            item {
                SectionLabel("STUN server")
                SettingsCard {
                    Column(Modifier.fillMaxWidth().padding(16.dp)) {
                        Box {
                            OutlinedButton(
                                onClick = { serverMenu = true },
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text(
                                    selected?.label() ?: "Not selected",
                                    modifier = Modifier.weight(1f),
                                    textAlign = TextAlign.Start,
                                )
                                Text("▾")
                            }
                            DropdownMenu(
                                expanded = serverMenu,
                                onDismissRequest = { serverMenu = false },
                                modifier = Modifier.fillMaxWidth(0.9f),
                            ) {
                                servers.forEach { server ->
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
                                            if (server.label() == selected?.label()) {
                                                Text("✓", color = MaterialTheme.colorScheme.primary)
                                            }
                                        },
                                        onClick = {
                                            engine.selectStunServer(server)
                                            serverMenu = false
                                            revision++
                                        },
                                    )
                                }
                            }
                        }
                        val removable = servers.filterNot { it.builtIn }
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
                            value = newServer,
                            onValueChange = { newServer = it },
                            label = { Text("Add STUN server") },
                            placeholder = { Text("stun.example.com:3478") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Spacer(Modifier.height(8.dp))
                        Button(onClick = {
                            val value = newServer.trim()
                            val parsed = StunServer.parse(value)
                            if (parsed != null && engine.addStunServer(value)) {
                                engine.selectStunServer(parsed)
                                newServer = ""
                                revision++
                                onNotify("STUN server saved")
                            } else {
                                onNotify("Enter a host or host:port that is not already listed")
                            }
                        }) { Text("Add server") }
                    }
                }
            }

            item {
                SectionLabel("Manual test")
                SettingsCard {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text("Measure this network", style = MaterialTheme.typography.bodyLarge)
                            Text(
                                "Sends a few small UDP binding requests to the listed " +
                                    "servers. Nothing is published.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Spacer(Modifier.width(12.dp))
                        Button(
                            onClick = ::runTest,
                            enabled = state.options.stun && !running,
                        ) {
                            Text(if (running) "Testing…" else "Run")
                        }
                    }
                }
            }

            if (result != null) {
                item {
                    SectionLabel("Result")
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
                        NatValueRow("Sources", result.sources.joinToString(", "))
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
            item { Spacer(Modifier.height(24.dp)) }
        }
    }
}

@Composable
private fun NatValueRow(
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

@Composable
private fun DhtSettingsScreen(
    state: EngineSnapshot,
    engine: MithaqEngine,
    onDismiss: () -> Unit,
    onNotify: (String) -> Unit,
) {
    var revision by remember { mutableStateOf(0) }
    var tick by remember { mutableStateOf(0) }
    var newBootstrap by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val bootstrap = remember(revision, state.options.dht) { engine.dhtBootstrapNodes() }
    val status = remember(tick, state.options.dht) { engine.dhtStatus() }

    // The node keeps discovering in the background, so refresh the visible
    // counters while this screen is open instead of showing a stale snapshot.
    LaunchedEffect(state.options.dht) {
        while (true) {
            delay(2_000)
            if (state.options.dht) tick++
        }
    }

    fun addBootstrap() {
        val text = newBootstrap.trim()
        if (text.isEmpty()) return
        if (engine.addDhtBootstrap(text)) {
            newBootstrap = ""
            revision++
            onNotify("Bootstrap node added")
        } else {
            onNotify("Enter a literal IP and port, such as 203.0.113.8:47821")
        }
    }

    ScreenDialog(onDismiss = onDismiss) {
        ScreenHeader("DHT peer discovery", onDismiss)
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                SettingsCard {
                    TransportToggle(
                        title = "DHT discovery",
                        subtitle = "Find contacts without a central server",
                        enabled = state.options.dht,
                        onEnabled = {
                            engine.setConnectionOptions(state.options.copy(dht = it))
                            onNotify(if (it) "DHT enabled" else "DHT disabled")
                        },
                    )
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    Text(
                        "Off by default. When enabled, Mithaq joins a small UDP Kademlia " +
                            "DHT using only the bootstrap nodes below. A record carries a " +
                            "public identity key, public transport addresses, an optional " +
                            "Iroh ticket and an expiry; never names, messages or contact " +
                            "lists. Private LAN addresses are not published. The DHT only " +
                            "finds addresses: it does not traverse NAT or guarantee a " +
                            "connection.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(16.dp),
                    )
                }
            }

            item {
                SectionLabel("Status")
                SettingsCard {
                    InfoRow(
                        "State",
                        when {
                            !state.options.dht -> "Disabled"
                            status.running && status.bootstrapped -> "Running"
                            status.running && bootstrap.isEmpty() -> "No bootstrap node"
                            status.running -> "Joining"
                            else -> "Stopped"
                        },
                    )
                    if (status.nodeId.isNotEmpty()) {
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        InfoRow("Node ID", status.nodeId)
                    }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    InfoRow("Nodes", status.nodes.toString())
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    InfoRow("Records", status.records.toString())
                    if (status.udpPort > 0) {
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        InfoRow("UDP port", status.udpPort.toString())
                    }
                    if (status.publishedAtEpochMs > 0) {
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        InfoRow("Last publish", relativeTime(status.publishedAtEpochMs))
                    }
                    status.lastError?.let { error ->
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        InfoRow("Last error", error)
                    }
                }
            }

            item {
                SectionLabel("Bootstrap nodes")
                SettingsCard {
                    if (bootstrap.isEmpty()) {
                        Text(
                            "None configured. Add a Mithaq-compatible DHT node as a " +
                                "literal IP and port. Mithaq does not operate a public " +
                                "bootstrap node; without one the DHT cannot reach any node.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(16.dp),
                        )
                    }
                    bootstrap.forEachIndexed { index, endpoint ->
                        if (index > 0) {
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth()
                                .padding(start = 16.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                endpoint.label(),
                                style = MaterialTheme.typography.bodyMedium,
                                fontFamily = FontFamily.Monospace,
                                modifier = Modifier.weight(1f),
                            )
                            IconButton(onClick = {
                                if (engine.removeDhtBootstrap(endpoint.label())) {
                                    revision++
                                    onNotify("Bootstrap node removed")
                                }
                            }) {
                                Text("×", style = MaterialTheme.typography.titleLarge)
                            }
                        }
                    }
                }
            }

            item {
                SettingsCard {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        OutlinedTextField(
                            value = newBootstrap,
                            onValueChange = { newBootstrap = it },
                            label = { Text("IP:port") },
                            singleLine = true,
                            modifier = Modifier.weight(1f),
                        )
                        Spacer(Modifier.width(8.dp))
                        Button(onClick = ::addBootstrap, enabled = newBootstrap.isNotBlank()) {
                            Text("Add")
                        }
                    }
                }
            }

            item {
                SettingsCard {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(16.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        OutlinedButton(
                            onClick = {
                                busy = true
                                scope.launch {
                                    val joined = runCatching { engine.refreshDhtNow() }
                                        .getOrDefault(false)
                                    busy = false
                                    tick++
                                    onNotify(
                                        if (joined) {
                                            "DHT refreshed"
                                        } else {
                                            "No DHT node answered"
                                        },
                                    )
                                }
                            },
                            enabled = state.options.dht && !busy,
                            modifier = Modifier.weight(1f),
                        ) {
                            Text("Refresh")
                        }
                        Button(
                            onClick = {
                                busy = true
                                scope.launch {
                                    val accepted = runCatching { engine.publishDhtNow() }
                                        .getOrDefault(0)
                                    busy = false
                                    tick++
                                    onNotify(
                                        if (accepted > 0) {
                                            "Published to $accepted node(s)"
                                        } else {
                                            "No node accepted the record"
                                        },
                                    )
                                }
                            },
                            enabled = state.options.dht && !busy,
                            modifier = Modifier.weight(1f),
                        ) {
                            Text("Publish now")
                        }
                    }
                }
            }

            item {
                Text(
                    "Publishing needs a public address (from a STUN result or public " +
                        "IPv6) or an Iroh ticket; a device with neither cannot publish " +
                        "a record. Each lookup shows the queried contact's public key " +
                        "to nearby DHT nodes.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            item {
                Text(
                    "A discovered address is never trusted on its own: the normal Noise " +
                        "handshake still verifies the contact's identity before any data " +
                        "moves.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun DiagnosticsScreen(engine: MithaqEngine, onDismiss: () -> Unit) {
    // Seed every row up front so the screen is useful immediately; each row
    // turns from a spinner into its result as that check finishes.
    val checksFlow = remember { MutableStateFlow(engine.diagnosticPlan()) }
    val checks by checksFlow.collectAsStateWithLifecycle()
    var running by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    fun runChecks() {
        if (running) return
        running = true
        checksFlow.value = engine.diagnosticPlan()
        scope.launch {
            try {
                checksFlow.value = engine.runDiagnostics { checksFlow.value = it }
            } finally {
                running = false
            }
        }
    }

    LaunchedEffect(Unit) { runChecks() }

    androidx.compose.ui.window.Dialog(
        onDismissRequest = onDismiss,
        properties = FullScreenDialogProps,
    ) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(Modifier.fillMaxSize().safeDrawingPadding()) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(onClick = onDismiss) {
                        Icon(painterResource(R.drawable.ic_arrow_back), contentDescription = "Back")
                    }
                    Text(
                        "Connection test",
                        style = MaterialTheme.typography.titleLarge,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = { runChecks() }, enabled = !running) { Text("Run") }
                }
                val failures = checks.count { it.status == DiagStatus.FAIL }
                val warnings = checks.count { it.status == DiagStatus.WARN }
                if (!running) {
                    Text(
                        when {
                            failures > 0 -> "$failures problem(s), $warnings warning(s)"
                            warnings > 0 -> "$warnings warning(s)"
                            else -> "Everything looks good"
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = when {
                            failures > 0 -> MaterialTheme.colorScheme.error
                            warnings > 0 -> StandbyPathAmber
                            else -> ActivePathGreen
                        },
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp),
                    )
                }
                if (running) {
                    Text(
                        "Running checks…",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp),
                    )
                }
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    val groups = checks.map { it.group }.distinct()
                    groups.forEach { group ->
                        item {
                            SectionLabel(group)
                            SettingsCard {
                                checks.filter { it.group == group }.forEachIndexed { index, check ->
                                    if (index > 0) {
                                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                                    }
                                    DiagnosticRow(check)
                                }
                            }
                        }
                    }
                    item { Spacer(Modifier.height(24.dp)) }
                }
            }
        }
    }
}

@Composable
private fun DiagnosticRow(check: DiagCheck) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Box(Modifier.width(26.dp)) {
            if (check.status == DiagStatus.RUNNING) {
                CircularProgressIndicator(
                    modifier = Modifier.size(16.dp),
                    strokeWidth = 2.dp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                val (color, mark) = when (check.status) {
                    DiagStatus.PASS -> ActivePathGreen to "✓"
                    DiagStatus.WARN -> StandbyPathAmber to "!"
                    DiagStatus.FAIL -> MaterialTheme.colorScheme.error to "✕"
                    else -> MaterialTheme.colorScheme.onSurfaceVariant to "–"
                }
                Text(
                    mark,
                    style = MaterialTheme.typography.titleMedium,
                    color = color,
                )
            }
        }
        Column(Modifier.weight(1f)) {
            Text(check.label, style = MaterialTheme.typography.bodyMedium)
            Text(
                check.detail,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun SettingsScreen(
    state: EngineSnapshot,
    engine: MithaqEngine,
    modifier: Modifier,
    onChangeName: () -> Unit,
    onNotify: (String) -> Unit,
    onOpenDiagnostics: () -> Unit,
    onOpenNat: () -> Unit,
    onOpenDht: () -> Unit,
    onOpenIroh: () -> Unit,
    onOpenBluetooth: () -> Unit,
    onOpenWifi: () -> Unit,
    onOpenBackup: () -> Unit,
    onOpenRestore: () -> Unit,
    onImportPhoneContacts: () -> Unit,
) {
    val clipboard = LocalClipboardManager.current
    val context = LocalContext.current
    val pinSet = AppLock.pinSet
    var showAppLock by remember { mutableStateOf(false) }
    val lifecycleOwner = LocalLifecycleOwner.current
    var overlaysAllowed by remember { mutableStateOf(AndroidSettings.canDrawOverlays(context)) }
    var popupsEnabled by remember { mutableStateOf(RequestPopup.isEnabled(context)) }
    var requestingOverlay by rememberSaveable { mutableStateOf(false) }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                overlaysAllowed = AndroidSettings.canDrawOverlays(context)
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
                Spacer(Modifier.height(14.dp))
                SettingsCard {
                    IdentityActionRow(
                        iconRes = R.drawable.ic_backup,
                        title = "Back up identity",
                        onClick = onOpenBackup,
                    )
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    IdentityActionRow(
                        iconRes = R.drawable.ic_restore,
                        title = "Restore identity",
                        onClick = onOpenRestore,
                    )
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
                    Column(Modifier.weight(1f)) {
                        Text("Visible to nearby devices", style = MaterialTheme.typography.bodyLarge)
                        Text(
                            "Lets devices on the same Wi-Fi find and add you.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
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
                    Column(Modifier.weight(1f)) {
                        Text(
                            "Connection request pop-ups",
                            style = MaterialTheme.typography.bodyLarge,
                        )
                        Text(
                            when {
                                !overlaysAllowed ->
                                    "Off · allow pop-ups over other apps"
                                popupsEnabled ->
                                    "On · requests appear over other apps"
                                else ->
                                    "Off · requests stay in notifications"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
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
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                TransportToggle(
                    title = "Wi-Fi",
                    subtitle = "Same network and direct Wi-Fi",
                    enabled = state.options.wifi,
                    onEnabled = { engine.setConnectionOptions(state.options.copy(wifi = it)) },
                    onOpen = onOpenWifi,
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                TransportToggle(
                    title = "Iroh",
                    subtitle = "Direct connections across networks; relay optional",
                    enabled = state.options.iroh,
                    onEnabled = { engine.setConnectionOptions(state.options.copy(iroh = it)) },
                    onOpen = onOpenIroh,
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                TransportToggle(
                    title = "DHT",
                    subtitle = "Find contacts without a central server",
                    enabled = state.options.dht,
                    onEnabled = { engine.setConnectionOptions(state.options.copy(dht = it)) },
                    onOpen = onOpenDht,
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                TransportToggle(
                    title = "STUN",
                    subtitle = "Find this network's public address",
                    enabled = state.options.stun,
                    onEnabled = { engine.setConnectionOptions(state.options.copy(stun = it)) },
                    onOpen = onOpenNat,
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                SettingsLinkRow(
                    title = "Connection test",
                    subtitle = "Check the network and every way to connect.",
                    onClick = onOpenDiagnostics,
                )
            }
        }

        item {
            SectionLabel("Phonebook")
            SettingsCard {
                SettingsLinkRow(
                    title = "Import contacts from the phonebook",
                    subtitle = "Find contacts that already have a Mithaq identity saved.",
                    onClick = onImportPhoneContacts,
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                PhotoSyncSelector(
                    selected = state.photoSync,
                    onSelect = engine::setPhotoSync,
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
}

@Composable
private fun AppLockSettingsScreen(onDismiss: () -> Unit) {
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

@Composable
private fun AppsScreen(
    state: EngineSnapshot,
    engine: MithaqEngine,
    modifier: Modifier,
    onNotify: (String) -> Unit,
) {
    var selected by remember { mutableStateOf<AppView?>(null) }
    var query by rememberSaveable { mutableStateOf("") }
    val context = LocalContext.current
    val labels = remember(state.apps) {
        state.apps.map { app -> app.appId to appLabelText(context, app.appId) }.toMap()
    }
    val needle = query.trim()
    val apps = if (needle.isEmpty()) {
        state.apps
    } else {
        state.apps.filter { app ->
            app.appId.contains(needle, ignoreCase = true) ||
                labels[app.appId]?.contains(needle, ignoreCase = true) == true
        }
    }
    LazyColumn(
        modifier = modifier,
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item {
            Text(
                "Apps must be allowed here before they can see your contacts or open connections.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 4.dp),
            )
        }
        if (state.apps.isNotEmpty()) {
            item {
                SearchField(
                    value = query,
                    onValueChange = { query = it },
                    placeholder = "Search apps",
                )
            }
        }
        if (state.apps.isEmpty()) {
            item {
                Card(
                    shape = RoundedCornerShape(20.dp),
                    border = BorderStroke(
                        1.dp,
                        MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f),
                    ),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                    ),
                ) {
                    Column(Modifier.fillMaxWidth().padding(24.dp)) {
                        Text("No apps yet", style = MaterialTheme.typography.titleMedium)
                        Spacer(Modifier.height(4.dp))
                        Text(
                            "When an app connects to Mithaq, it appears here.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
        if (apps.isEmpty() && needle.isNotEmpty()) {
            item {
                Text(
                    "No apps match \"$needle\".",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 4.dp, vertical = 12.dp),
                )
            }
        }
        items(apps, key = { it.appId }) { app ->
            Card(
                modifier = Modifier.fillMaxWidth().clickable { selected = app },
                shape = RoundedCornerShape(20.dp),
                border = BorderStroke(
                    1.dp,
                    MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f),
                ),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                ),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    AppAvatar(app.appId)
                    Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            appLabel(app.appId),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Medium,
                        )
                        Text(
                            app.appId,
                            style = MaterialTheme.typography.labelSmall,
                            fontFamily = FontFamily.Monospace,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(2.dp))
                        Text(
                            appStatus(app),
                            style = MaterialTheme.typography.bodySmall,
                            color = when {
                                app.revoked -> MaterialTheme.colorScheme.error
                                !app.approved -> MaterialTheme.colorScheme.tertiary
                                else -> MaterialTheme.colorScheme.primary
                            },
                        )
                    }
                    Text(
                        "›",
                        style = MaterialTheme.typography.titleLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        item { Spacer(Modifier.height(24.dp)) }
    }
    selected?.let { app ->
        AppDetailsDialog(
            app = app,
            state = state,
            engine = engine,
            onDismiss = { selected = null },
            onNotify = onNotify,
        )
    }
}

private fun appStatus(app: AppView): String = when {
    app.revoked -> "Access revoked"
    !app.approved -> "Waiting for your approval"
    app.running -> "Access allowed · running"
    else -> "Access allowed · not running"
}

@Composable
private fun AppDetailsDialog(
    app: AppView,
    state: EngineSnapshot,
    engine: MithaqEngine,
    onDismiss: () -> Unit,
    onNotify: (String) -> Unit,
) {
    val context = LocalContext.current
    val label = appLabel(app.appId)
    val connections = state.appConnections.filter { it.appId == app.appId }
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
                        label,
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
                        SettingsCard {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(16.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                AppAvatar(app.appId, size = 40)
                                Spacer(Modifier.width(14.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        app.appId,
                                        style = MaterialTheme.typography.labelSmall,
                                        fontFamily = FontFamily.Monospace,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    Spacer(Modifier.height(6.dp))
                                    Text(
                                        appStatus(app),
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = when {
                                            app.revoked -> MaterialTheme.colorScheme.error
                                            !app.approved -> MaterialTheme.colorScheme.tertiary
                                            else -> MaterialTheme.colorScheme.primary
                                        },
                                    )
                                }
                            }
                        }
                    }
                    item {
                        SectionLabel("Analytics")
                        SettingsCard {
                            InfoRow("Streams opened", app.streamsOpened.toString())
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                            InfoRow("Open now", "${app.openStreams} · ${app.activeContacts} contact(s)")
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                            InfoRow("Data sent", formatBytes(app.bytesSent))
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                            InfoRow("Data received", formatBytes(app.bytesReceived))
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                            InfoRow(
                                "Last active",
                                if (app.lastActiveEpochMs > 0L) relativeTime(app.lastActiveEpochMs) else "Never",
                            )
                            if (app.approvedAtEpochMs > 0L) {
                                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                                InfoRow("Granted", dateTime(app.approvedAtEpochMs))
                            }
                            if (app.protocolVersion > 0) {
                                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                                InfoRow("Mithaq SDK protocol", "v${app.protocolVersion}")
                            }
                        }
                    }
                    item {
                        SectionLabel("Active connections")
                        SettingsCard {
                            if (connections.isEmpty()) {
                                Text(
                                    "No open streams",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(16.dp),
                                )
                            } else {
                                connections.forEachIndexed { index, connection ->
                                    if (index > 0) {
                                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                                    }
                                    AppConnectionRow(
                                        connection = connection,
                                        onClose = {
                                            engine.closeStream(connection.streamId)
                                            onNotify("Stream closed")
                                        },
                                    )
                                }
                            }
                        }
                    }
                    item {
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Button(
                                onClick = {
                                    if (app.approved) {
                                        engine.revokeApplication(app.appId)
                                        MithaqNotifier.cancelAccess(context, app.appId)
                                        onNotify("$label access revoked")
                                    } else {
                                        engine.allowApplication(app.appId)
                                        MithaqNotifier.cancelAccess(context, app.appId)
                                        onNotify("$label allowed")
                                    }
                                    onDismiss()
                                },
                                modifier = Modifier.weight(1f),
                            ) {
                                Text(if (app.approved) "Revoke access" else "Allow access")
                            }
                            OutlinedButton(onClick = onDismiss) { Text("Close") }
                        }
                    }
                    item { Spacer(Modifier.height(24.dp)) }
                }
            }
        }
    }
}

@Composable
private fun AppConnectionRow(connection: AppConnectionView, onClose: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                if (connection.streamOpen) {
                    "${connection.displayName} · ${connection.streamName}"
                } else {
                    connection.displayName
                },
                style = MaterialTheme.typography.bodyMedium,
            )
            val status = when {
                connection.streamOpen -> if (connection.incoming) "Incoming stream" else "Outgoing stream"
                connection.activeLink -> "Active link"
                else -> "Standby link"
            }
            Text(
                "$status · ${connection.transport} · ${formatDuration(connection.openForMs)}" +
                    if (connection.streamOpen) " · ${formatBytes(connection.bytes)}" else "",
                style = MaterialTheme.typography.labelSmall,
                color = if (connection.activeLink) ActivePathGreen else StandbyPathAmber,
            )
        }
        if (connection.streamOpen) {
            TextButton(onClick = onClose) { Text("Close") }
        }
    }
}

private fun formatBytes(bytes: Long): String {
    if (bytes < 1024) return "$bytes B"
    val units = listOf("KB", "MB", "GB", "TB")
    var value = bytes.toDouble()
    var unit = -1
    while (value >= 1024 && unit < units.lastIndex) {
        value /= 1024
        unit++
    }
    return String.format(Locale.getDefault(), "%.1f %s", value, units[unit])
}

private fun expiryLabel(expiresAt: String): String = runCatching {
    DateTimeFormatter.ofPattern("h:mm a", Locale.getDefault())
        .withZone(ZoneId.systemDefault())
        .format(Instant.parse(expiresAt))
}.getOrDefault(expiresAt)

private fun formatDuration(ms: Long): String {
    val seconds = ms / 1000
    return when {
        seconds < 60 -> "${seconds}s"
        seconds < 3_600 -> "${seconds / 60}m"
        else -> "${seconds / 3_600}h"
    }
}

@Composable
private fun AppDetail(label: String, value: String) {
    Row(modifier = Modifier.fillMaxWidth().padding(top = 3.dp)) {
        Text(
            label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.width(84.dp),
        )
        Text(
            value,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurface,
        )
    }
}

private fun dateTime(epochMs: Long): String =
    SimpleDateFormat("d MMM, HH:mm", Locale.getDefault()).format(Date(epochMs))

private fun relativeTime(epochMs: Long): String {
    val seconds = ((System.currentTimeMillis() - epochMs) / 1000).coerceAtLeast(0)
    return when {
        seconds < 60 -> "Just now"
        seconds < 3_600 -> "${seconds / 60} min ago"
        seconds < 86_400 -> "${seconds / 3_600} h ago"
        else -> "${seconds / 86_400} d ago"
    }
}

@Composable
private fun SectionLabel(text: String) {
    Text(
        text.uppercase(),
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.secondary,
        modifier = Modifier.padding(start = 6.dp, bottom = 8.dp),
    )
}

@Composable
private fun TransportToggle(
    title: String,
    subtitle: String,
    enabled: Boolean,
    onEnabled: (Boolean) -> Unit,
    onOpen: (() -> Unit)? = null,
    available: Boolean = true,
) {
    Column(
        Modifier.fillMaxWidth()
            .then(if (onOpen != null) Modifier.clickable(onClick = onOpen) else Modifier)
            .padding(horizontal = 16.dp, vertical = 10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.bodyLarge)
                Text(
                    subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (onOpen != null) {
                Text("›", style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(end = 6.dp))
            }
            Switch(checked = enabled, onCheckedChange = onEnabled, enabled = available)
        }
    }
}

@Composable
private fun AutomationToggle(
    title: String,
    subtitle: String,
    checked: Boolean,
    enabled: Boolean,
    onChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(
                subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Switch(checked = checked, onCheckedChange = onChange, enabled = enabled)
    }
}

@Composable
private fun ScreenDialog(onDismiss: () -> Unit, content: @Composable () -> Unit) {
    androidx.compose.ui.window.Dialog(
        onDismissRequest = onDismiss,
        properties = FullScreenDialogProps,
    ) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            DialogSystemBars()
            Column(Modifier.fillMaxSize().safeDrawingPadding()) { content() }
        }
    }
}

@Composable
private fun ScreenHeader(title: String, onBack: () -> Unit, trailing: @Composable () -> Unit = {}) {
    Column(Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onBack) {
                Icon(
                    painterResource(R.drawable.ic_arrow_back),
                    contentDescription = "Back",
                )
            }
            Text(
                title,
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.weight(1f),
            )
            trailing()
        }
        HorizontalDivider(
            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f),
        )
    }
}

@Composable
private fun SettingsCard(content: @Composable () -> Unit) {
    Card(
        shape = RoundedCornerShape(20.dp),
        border = BorderStroke(
            1.dp,
            MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f),
        ),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        ),
    ) {
        Column(Modifier.fillMaxWidth()) { content() }
    }
}

/**
 * Compact, copyable public-key chip: a short "ABCD…WXYZ" pill at 11sp with a
 * leading copy icon that turns into a check for a moment after tapping.
 */
@Composable
private fun PublicKeyPill(key: String, onCopy: () -> Unit) {
    val short = if (key.length > 9) key.take(4) + "…" + key.takeLast(4) else key
    var copied by remember { mutableStateOf(false) }
    LaunchedEffect(copied) {
        if (copied) {
            delay(1_400)
            copied = false
        }
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Surface(
            shape = RoundedCornerShape(6.dp),
            color = MaterialTheme.colorScheme.secondaryContainer,
        ) {
            Text(
                short,
                style = MaterialTheme.typography.labelSmall,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = 0.4.sp,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
                maxLines = 1,
                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
            )
        }
        Spacer(Modifier.width(2.dp))
        Box(
            modifier = Modifier
                .size(28.dp)
                .clip(CircleShape)
                .clickable {
                    onCopy()
                    copied = true
                },
            contentAlignment = Alignment.Center,
        ) {
            if (copied) {
                Icon(
                    imageVector = Icons.Filled.Check,
                    contentDescription = "Copy public key",
                    tint = ActivePathGreen,
                    modifier = Modifier.size(17.dp),
                )
            } else {
                Icon(
                    painter = painterResource(R.drawable.ic_copy),
                    contentDescription = "Copy public key",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f),
                    modifier = Modifier.size(17.dp),
                )
            }
        }
    }
}

private data class PhotoSyncOption(
    val mode: PhotoSyncMode,
    val title: String,
    val subtitle: String,
)

private val photoSyncOptions = listOf(
    PhotoSyncOption(PhotoSyncMode.OFF, "Off", "Leave phone and Mithaq separate"),
    PhotoSyncOption(PhotoSyncMode.PHONE_TO_MITHAQ, "Phone to Mithaq", "Import the phone contact info"),
    PhotoSyncOption(PhotoSyncMode.MITHAQ_TO_PHONE, "Mithaq to phone", "Write the Mithaq info to the phone contact"),
    PhotoSyncOption(PhotoSyncMode.BI_DIRECTIONAL, "Bi-directional", "Apply whichever side changed"),
)

@Composable
private fun PhotoSyncSelector(
    selected: PhotoSyncMode,
    onSelect: (PhotoSyncMode) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    val current = photoSyncOptions.firstOrNull { it.mode == selected } ?: photoSyncOptions.first()
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text("Sync contact info with phone", style = MaterialTheme.typography.bodyLarge)
            Text(
                current.subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.width(12.dp))
        Box {
            OutlinedButton(onClick = { expanded = true }) {
                Text(current.title)
                Spacer(Modifier.width(6.dp))
                Text("⌄")
            }
            DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                photoSyncOptions.forEach { option ->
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
                            onSelect(option.mode)
                            expanded = false
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun IdentityActionRow(iconRes: Int, title: String, onClick: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 15.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            painterResource(iconRes),
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(22.dp),
        )
        Spacer(Modifier.width(14.dp))
        Text(title, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
        Text("›", style = MaterialTheme.typography.titleLarge)
    }
}

@Composable
private fun SettingsLinkRow(title: String, subtitle: String, onClick: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(
                subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Text("›", style = MaterialTheme.typography.titleLarge)
    }
}

private val ActivePathGreen = Color(0xFF2F6B4F)
private val StandbyPathAmber = Color(0xFFA47A2E)

@Composable
private fun PathRow(path: PathView) {
    val shownAddress = when {
        path.relay != null || path.mac != null -> path.address
        else -> hostOnly(path.address)
    }
    val color = when {
        path.active -> ActivePathGreen
        path.standby -> StandbyPathAmber
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    Row(verticalAlignment = Alignment.Top) {
        Box(
            Modifier.padding(top = 5.dp).size(9.dp).background(color, CircleShape),
        )
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    path.transport,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    if (path.active) "Active" else "Standby",
                    style = MaterialTheme.typography.labelSmall,
                    color = color,
                )
            }
            if (path.address.isNotBlank()) {
                SelectionContainer {
                    Text(
                        shownAddress,
                        style = MaterialTheme.typography.labelSmall,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            val meta = listOfNotNull(
                path.mac?.takeIf { it != path.address }?.let { "MAC $it" },
                path.ip?.takeIf { !path.address.startsWith(it) }?.let { "IP $it" },
                path.relay?.takeIf { it != path.address }?.let { "Relay $it" },
                path.note,
            ).distinct().joinToString(" · ")
            if (meta.isNotBlank()) {
                Text(
                    meta,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun LongInfoRow(label: String, value: String) {
    Column(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
    ) {
        Text(
            label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            value,
            style = MaterialTheme.typography.bodyMedium,
            fontFamily = FontFamily.Monospace,
            modifier = Modifier.padding(top = 4.dp),
        )
    }
}

@Composable
private fun InfoRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
        SelectionContainer {
            Text(
                value,
                style = MaterialTheme.typography.bodyMedium,
                fontFamily = FontFamily.Monospace,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun NameDialog(current: String, onDismiss: () -> Unit, onSave: (String) -> Unit) {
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
private fun ContactNameDialog(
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
private fun PersonDialog(
    person: ContactGroupView,
    allDevices: List<ContactView>,
    connectionSpeed: String,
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
                            if (!person.approved && !person.pendingIncoming &&
                                !person.pendingOutgoing && !person.blocked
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
                            InfoRow("Connection speed", connectionSpeed)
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
                    "The contact keeps its current name and photo, but stops syncing with " +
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
private fun DeviceNameDialog(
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
private fun PersonNameDialog(current: String, onDismiss: () -> Unit, onSave: (String) -> Unit) {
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
                enabled = name.isNotBlank() && name != current,
            ) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun AddDeviceToPersonDialog(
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
private fun ContactDialog(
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
    connectionSpeed: String,
) {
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
                            if (!contact.pendingIncoming && !contact.pendingOutgoing &&
                                !contact.blocked
                            ) {
                                if (!contact.approved) {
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
                            InfoRow("Connection speed", connectionSpeed)
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)) {
                                if (contact.paths.isEmpty()) {
                                    Text(
                                        "No live path right now",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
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
private fun ContactPickerDialog(
    title: String,
    explanation: String,
    people: List<ContactGroupView>,
    actionLabel: String = "",
    onAction: (() -> Unit)? = null,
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

private fun formatTime(epochMs: Long): String {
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

private fun appLabelText(context: android.content.Context, appId: String): String =
    runCatching {
        val pm = context.packageManager
        pm.getApplicationLabel(pm.getApplicationInfo(appId, 0)).toString()
    }.getOrElse {
        appId.substringAfterLast('.').replaceFirstChar { it.uppercase() }
    }

@Composable
private fun appLabel(appId: String): String {
    val context = LocalContext.current
    return remember(appId) { appLabelText(context, appId) }
}

@Composable
private fun AppAvatar(appId: String, size: Int = 44) {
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

private fun connectionSpeed(contactId: String, connections: List<AppConnectionView>): String {
    val live = connections.filter {
        it.contactId == contactId && it.activeLink && it.streamOpen && it.openForMs > 1_000
    }
    if (live.isEmpty()) return "—"
    val bytes = live.sumOf { it.bytes }
    val ms = live.maxOf { it.openForMs }
    val bps = bytes * 1000.0 / ms
    return when {
        bps >= 1_000_000 -> String.format(Locale.US, "%.1f MB/s", bps / 1_000_000)
        bps >= 1_000 -> String.format(Locale.US, "%.0f KB/s", bps / 1_000)
        else -> String.format(Locale.US, "%.0f B/s", bps)
    }
}

@Composable
private fun AddContactDialog(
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
            onNotify(result)
            if (result.startsWith("Added") || result.contains("already")) onDismiss()
        }
    }

    fun joinByCode() {
        busy = true
        scope.launch {
            engine.joinWithCode(code)
                .onSuccess { contact ->
                    onAdded(contact.contactId, contact.displayName)
                    onNotify("Connecting to ${contact.displayName}…")
                }
                .onFailure { onNotify(it.message ?: "Could not use that code") }
            busy = false
        }
    }

    fun addByInvite() {
        onDismiss()
        when (val result = engine.addContact(invite.trim())) {
            is AddContactResult.Added -> {
                engine.requestConnection(result.contact.contactId)
                onNotify("Added ${result.contact.displayName}, asking them to allow the connection…")
            }
            is AddContactResult.AlreadyExists -> {
                engine.requestConnection(result.contact.contactId)
                onNotify("${result.contact.displayName} is already a contact")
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
                            label = "Pairing code",
                            value = code,
                            placeholder = "AB23CD",
                            action = if (busy) "Connecting…" else "Connect",
                            enabled = (code.length == 6 || code.length == 18) && !busy,
                            center = true,
                            onValueChange = {
                                code = it.uppercase()
                                    .filter { c -> c.isLetterOrDigit() }
                                    .take(18)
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
private fun AddFieldRow(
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
private fun isCompleteIpAddress(value: String): Boolean {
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
private fun connectionLabel(contact: ContactView): String {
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

private fun hostOnly(address: String): String {
    val host = if (address.startsWith("[")) {
        address.substringAfter("[").substringBefore("]").ifEmpty { address }
    } else {
        address.substringBeforeLast(":").ifEmpty { address }
    }
    // The `%wlan0` scope is local to this phone and meaningless on screen.
    return host.substringBefore('%')
}

private fun relayHost(url: String): String = runCatching {
    java.net.URI(url).host?.trimEnd('.')
}.getOrNull()?.takeIf { it.isNotEmpty() } ?: url

private fun cleanRelayUrl(url: String): String {
    val host = runCatching { java.net.URI(url).host }.getOrNull() ?: return url
    val clean = host.trimEnd('.')
    return if (clean.isEmpty() || clean == host) url else url.replaceFirst(host, clean)
}

@Composable
private fun DialogSurface(onDismiss: () -> Unit, content: @Composable () -> Unit) {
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

private data class NearbyEntry(
    val key: String,
    val name: String,
    val detail: String,
    val kind: DeviceKind,
    val status: String?,
    val onAdd: (() -> Unit)?,
)

private fun nearbyStatus(contact: ContactView?): String? = when {
    contact == null -> null
    contact.pendingIncoming -> "Wants to connect"
    contact.pendingOutgoing && contact.requestQueued -> "Sending request…"
    contact.pendingOutgoing -> "Waiting for approval"
    contact.rejected -> "Request rejected"
    contact.removedByPeer -> "Not a contact"
    contact.blocked -> "Blocked"
    else -> "Already a contact"
}

@Composable
private fun NearbySection(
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
                    onAdd = if (existing == null || existing.removedByPeer || existing.rejected) {
                        {
                            when (engine.addNearby(peer.contactId)) {
                                "ADDED" -> onAdded(peer.contactId, peer.displayName)
                                "EXISTS" -> onNotify(
                                    "Asked ${peer.displayName} to allow the connection again",
                                )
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
                    onAdd = if (known == null || known.removedByPeer || known.rejected) {
                        {
                            scope.launch {
                                onNotify(engine.addBluetoothPeer(peer.tag))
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
private fun PeerAddRow(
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


private val bluetoothAddress = Regex("^([0-9A-Fa-f]{2}:){5}[0-9A-Fa-f]{2}$")

private fun ContactView.usesBluetooth(): Boolean =
    endpoint?.substringBeforeLast(":")?.let { bluetoothAddress.matches(it) } == true

private fun contactGroupStatus(group: ContactGroupView): String {
    val deviceCount = group.devices.size
    val prefix = if (deviceCount > 1) "$deviceCount devices · " else ""
    return prefix + when {
        group.pendingIncoming -> "Wants to connect"
        group.pendingOutgoing && group.requestQueued -> "Sending request…"
        group.pendingOutgoing -> "Waiting for approval"
        group.rejected -> "Request rejected"
        group.removedByPeer -> "Not a contact"
        group.blocked -> "Blocked"
        group.nearby && group.reachability == Reachability.UNKNOWN -> "Nearby"
        else -> statusLabel(group.reachability)
    }
}

@Composable
private fun contactGroupStatusColor(group: ContactGroupView): Color = when {
    group.pendingIncoming -> MaterialTheme.colorScheme.error
    group.pendingOutgoing -> MaterialTheme.colorScheme.tertiary
    group.rejected -> MaterialTheme.colorScheme.error
    group.removedByPeer -> MaterialTheme.colorScheme.outline
    group.blocked -> MaterialTheme.colorScheme.outline
    else -> statusColor(group.reachability)
}

private fun contactStatus(contact: ContactView): String = when {
    contact.pendingIncoming -> "Wants to connect"
    contact.pendingOutgoing && contact.requestQueued -> "Sending request…"
    contact.pendingOutgoing -> "Waiting for approval"
    contact.rejected -> "Request rejected"
    contact.removedByPeer -> "Not a contact"
    contact.blocked -> "Blocked"
    contact.nearby && contact.reachability == Reachability.UNKNOWN -> "Nearby"
    else -> statusLabel(contact.reachability)
}

/**
 * A device only belongs in the contact book once the user has allowed it, or
 * when this device started the request itself. Incoming requests and declined
 * requests stay in the request queue instead of masquerading as contacts.
 */
private fun ContactView.isInContactBook(): Boolean =
    approved || pendingOutgoing || rejected || removedByPeer ||
        (blocked && !pendingIncoming)

private fun ContactGroupView.isInContactBook(): Boolean =
    approved || pendingOutgoing || rejected || removedByPeer ||
        (blocked && !pendingIncoming) ||
        devices.any { it.isInContactBook() }

/** Also true while the peer is waiting for our answer, so Nearby can say so. */
private fun ContactView.isKnownOrRequesting(): Boolean =
    isInContactBook() || pendingIncoming

private fun approvalLabel(contact: ContactView): String = when {
    contact.pendingIncoming -> "Waiting for you"
    contact.pendingOutgoing -> "Waiting for them"
    contact.rejected -> "Request rejected"
    contact.removedByPeer -> "Removed by them"
    contact.blocked -> "Blocked"
    contact.approved -> "Allowed"
    else -> "Not approved"
}

@Composable
private fun contactStatusColor(contact: ContactView): Color = when {
    contact.pendingIncoming -> MaterialTheme.colorScheme.error
    contact.pendingOutgoing -> MaterialTheme.colorScheme.tertiary
    contact.rejected -> MaterialTheme.colorScheme.error
    contact.removedByPeer -> MaterialTheme.colorScheme.outline
    contact.blocked -> MaterialTheme.colorScheme.outline
    else -> statusColor(contact.reachability)
}

private fun statusLabel(code: Int): String = when (code) {
    Reachability.REACHABLE -> "Connected"
    Reachability.CONNECTING -> "Connecting…"
    Reachability.UNREACHABLE -> "Not available"
    else -> "Not connected"
}

@Composable
private fun statusColor(code: Int): Color = when (code) {
    Reachability.REACHABLE -> Color(0xFF2F6B4F)
    Reachability.CONNECTING -> MaterialTheme.colorScheme.tertiary
    else -> MaterialTheme.colorScheme.outlineVariant
}
