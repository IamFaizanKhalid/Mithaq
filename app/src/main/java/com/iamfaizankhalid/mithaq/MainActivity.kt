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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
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
import androidx.lifecycle.repeatOnLifecycle
import com.iamfaizankhalid.mithaq.core.AppConnectionView
import com.iamfaizankhalid.mithaq.core.AppView
import com.iamfaizankhalid.mithaq.core.ConnectionOptions
import com.iamfaizankhalid.mithaq.core.PhotoSyncMode
import com.iamfaizankhalid.mithaq.core.ContactView
import com.iamfaizankhalid.mithaq.core.DeviceView
import com.iamfaizankhalid.mithaq.core.device.DeviceKind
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

class MainActivity : ComponentActivity() {
    private val openContactRequests = MutableStateFlow<String?>(null)
    private var pendingDebugUpdateVersion: String? = null
    private var pendingDebugUpdateUrl: String? = null
    private var pendingDebugUpdateApkUrl: String? = null
    private var pendingDebugUpdateNotes: String? = null

    private fun captureDebugUpdateIntent(intent: Intent?) {
        if (!BuildConfig.DEBUG || intent == null) return
        val version = intent.getStringExtra(UpdateManager.EXTRA_DEBUG_EMULATE_VERSION)
            ?: return
        pendingDebugUpdateVersion = version
        pendingDebugUpdateUrl = intent.getStringExtra(UpdateManager.EXTRA_DEBUG_EMULATE_URL)
        pendingDebugUpdateApkUrl = intent.getStringExtra(
            UpdateManager.EXTRA_DEBUG_EMULATE_APK_URL,
        )
        pendingDebugUpdateNotes = intent.getStringExtra(
            UpdateManager.EXTRA_DEBUG_EMULATE_NOTES,
        )
        intent.removeExtra(UpdateManager.EXTRA_DEBUG_EMULATE_VERSION)
        intent.removeExtra(UpdateManager.EXTRA_DEBUG_EMULATE_URL)
        intent.removeExtra(UpdateManager.EXTRA_DEBUG_EMULATE_APK_URL)
        intent.removeExtra(UpdateManager.EXTRA_DEBUG_EMULATE_NOTES)
    }

    private fun applyPendingDebugUpdate() {
        val version = pendingDebugUpdateVersion ?: return
        val url = pendingDebugUpdateUrl
        val apkUrl = pendingDebugUpdateApkUrl
        val notes = pendingDebugUpdateNotes
        pendingDebugUpdateVersion = null
        pendingDebugUpdateUrl = null
        pendingDebugUpdateApkUrl = null
        pendingDebugUpdateNotes = null
        UpdateManager.setDebugEmulatedRelease(this, version, url, apkUrl, notes)
        UpdateManager.checkNow(this)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val contactId = intent.getStringExtra(MithaqNotifier.EXTRA_CONTACT_ID)
        if (!contactId.isNullOrBlank()) {
            MithaqNotifier.cancelDeviceChanged(applicationContext, contactId)
            openContactRequests.value = contactId
        }
        captureDebugUpdateIntent(intent)
        if (pendingDebugUpdateVersion != null) {
            runCatching { applyPendingDebugUpdate() }
            runCatching { UpdateManager.onActivityResumed(this) }
        }
    }

    override fun onResume() {
        super.onResume()
        runCatching { applyPendingDebugUpdate() }
        runCatching { UpdateManager.onActivityResumed(this) }
        // Somebody opening Mithaq is usually about to exchange a contact, so
        // make peers visible now rather than on the next background burst.
        runCatching { MithaqEngine.get(applicationContext).setUiVisible(true) }
    }

    override fun onPause() {
        runCatching { UpdateManager.onActivityPaused(this) }
        runCatching { MithaqEngine.get(applicationContext).setUiVisible(false) }
        super.onPause()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        captureDebugUpdateIntent(intent)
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
        val initialContactId = intent.getStringExtra(MithaqNotifier.EXTRA_CONTACT_ID)
        if (!initialContactId.isNullOrBlank()) {
            MithaqNotifier.cancelDeviceChanged(applicationContext, initialContactId)
        }
        openContactRequests.value = initialContactId
        UpdateManager.initialize(applicationContext)
        AppLock.refresh(applicationContext)
        setContent {
            MithaqTheme {
                AppLockGate(this@MainActivity) {
                    val openContactId by openContactRequests.collectAsStateWithLifecycle()
                    MithaqApp(
                        engine = engine,
                        initialTab = initialTab,
                        openContactId = openContactId,
                        onOpenContactHandled = { openContactRequests.value = null },
                    )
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
internal fun requestDeviceAuth(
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

internal enum class Tab(val label: String) {
    CONTACTS("Contacts"),
    APPS("Apps"),
    SETTINGS("Settings"),
}

/** A contact or one of its devices. Back pops one step, so a contact and its
 * devices can be walked back and forth indefinitely. */
internal sealed interface ContactDestination {
    data class Contact(val localContactId: String) : ContactDestination
    data class Device(val contactId: String) : ContactDestination
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun MithaqApp(
    engine: MithaqEngine,
    initialTab: Tab = Tab.CONTACTS,
    openContactId: String? = null,
    onOpenContactHandled: () -> Unit = {},
) {
    val state by engine.state.collectAsStateWithLifecycle()
    val updateState by UpdateManager.state.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val activity = context as? ComponentActivity

    var tab by rememberSaveable { mutableStateOf(initialTab) }
    BackHandler(enabled = tab != Tab.CONTACTS) { tab = Tab.CONTACTS }
    var showAdd by remember { mutableStateOf(false) }
    var nameContactOfferDeviceId by remember { mutableStateOf<String?>(null) }
    var showName by remember { mutableStateOf(false) }
    var showQr by remember { mutableStateOf(false) }
    var showScanner by remember { mutableStateOf(false) }
    var qrBaseline by remember { mutableStateOf(emptySet<String>()) }
    var contactNav by remember { mutableStateOf<List<ContactDestination>>(emptyList()) }
    var dismissedAccess by rememberSaveable { mutableStateOf<String?>(null) }
    var showDiagnostics by remember { mutableStateOf(false) }
    var showInternet by remember { mutableStateOf(false) }
    var showBluetoothSettings by remember { mutableStateOf(false) }
    var showWifiSettings by remember { mutableStateOf(false) }
    var showBackup by remember { mutableStateOf(false) }
    var showRestore by remember { mutableStateOf(false) }
    var showSuspendConfirm by remember { mutableStateOf(false) }
    var syncContactId by remember { mutableStateOf<String?>(null) }
    var phoneLinkContactOfferDeviceId by remember { mutableStateOf<String?>(null) }
    var pendingImport by remember { mutableStateOf(false) }
    fun notify(text: String) {
        scope.launch { snackbar.showSnackbar(text) }
    }

    LaunchedEffect(openContactId, state.devices) {
        val contactId = openContactId ?: return@LaunchedEffect
        if (state.devices.any { it.contactId == contactId }) {
            tab = Tab.CONTACTS
            contactNav = listOf(ContactDestination.Device(contactId))
            onOpenContactHandled()
        } else if (state.contactId.isNotBlank()) {
            onOpenContactHandled()
        }
    }

    // Direct permission setup: every time Mithaq comes to the foreground ask
    // Android for the missing runtime permissions, then walk through battery
    // optimization and display-over-other-apps if still needed. Optional
    // permissions (camera, phonebook) stay tied to the action that needs them.
    var missingPermissions by remember { mutableStateOf(missingCorePermissions(context)) }
    var batteryOptimized by remember { mutableStateOf(!isIgnoringBatteryOptimizations(context)) }
    var overlaysAllowed by remember { mutableStateOf(canDrawOverlays(context)) }
    val permissionPrefs = remember {
        context.getSharedPreferences("mithaq_permissions", android.content.Context.MODE_PRIVATE)
    }
    var backgroundGuidanceDismissed by remember {
        mutableStateOf(permissionPrefs.getBoolean("background_guidance_dismissed", false))
    }
    var promptedThisForeground by remember { mutableStateOf(false) }
    var awaitingSystemSetting by remember { mutableStateOf<String?>(null) }
    fun refreshPermissionState() {
        missingPermissions = missingCorePermissions(context)
        batteryOptimized = !isIgnoringBatteryOptimizations(context)
        overlaysAllowed = canDrawOverlays(context)
    }
    fun promptSystemSettings() {
        if (!isIgnoringBatteryOptimizations(context)) {
            awaitingSystemSetting = "battery"
            requestIgnoreBatteryOptimization(context)
        } else if (!canDrawOverlays(context)) {
            awaitingSystemSetting = "overlay"
            openOverlaySettings(context)
        } else {
            awaitingSystemSetting = null
        }
    }
    val startupPermissions = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) {
        engine.retryBluetooth()
        refreshPermissionState()
        promptSystemSettings()
    }
    fun startStartupPrompts() {
        refreshPermissionState()
        if (missingPermissions.isNotEmpty()) {
            startupPermissions.launch(missingPermissions.toTypedArray())
        } else {
            promptSystemSettings()
        }
    }
    val permissionLifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(permissionLifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> {
                    refreshPermissionState()
                    when (awaitingSystemSetting) {
                        "battery" -> {
                            awaitingSystemSetting = null
                            if (isIgnoringBatteryOptimizations(context)) {
                                if (!canDrawOverlays(context)) {
                                    awaitingSystemSetting = "overlay"
                                    openOverlaySettings(context)
                                }
                            }
                        }
                        "overlay", "manual" -> awaitingSystemSetting = null
                        else -> if (!promptedThisForeground) {
                            promptedThisForeground = true
                            startStartupPrompts()
                        }
                    }
                }
                Lifecycle.Event.ON_STOP -> promptedThisForeground = false
                else -> Unit
            }
        }
        permissionLifecycleOwner.lifecycle.addObserver(observer)
        onDispose { permissionLifecycleOwner.lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(Unit) {
        if (!promptedThisForeground) {
            promptedThisForeground = true
            startStartupPrompts()
        }
    }

    fun popContactNav() {
        contactNav = contactNav.dropLast(1)
    }

    fun removeMithaqContact(
        contactId: String,
        phoneContactId: Long,
        lastDeviceInContact: Boolean,
        message: String,
        rejectedRotation: Boolean = false,
    ) {
        notify(message)
        popContactNav()
        scope.launch {
            withContext(Dispatchers.IO) {
                if (phoneContactId != 0L) {
                    if (lastDeviceInContact) {
                        // The whole Mithaq contact is gone. Clear every saved
                        // device row from its phone contact, but keep the phone
                        // contact itself and all of its other fields.
                        PhoneContacts.removeAll(context, phoneContactId)
                    } else {
                        PhoneContacts.remove(context, phoneContactId, setOf(contactId))
                    }
                }
            }
            if (rejectedRotation) {
                engine.rejectRotation(contactId)
            } else {
                engine.removeDevice(contactId)
            }
        }
    }

    /**
     * Ends the add flow. The device is already added and its request is
     * already sent, so backing out of the optional contact-offer step leaves
     * it in its own contact exactly as before.
     */
    fun finishAdd(contactId: String, displayName: String) {
        showAdd = false
        notify("Added $displayName, asking them to allow the connection…")
        engine.offerContact(contactId)
    }

    /** Opens a contact, optionally stacked above whatever is already open. */
    fun openContact(localContactId: String, stack: Boolean = false) {
        val destination = ContactDestination.Contact(localContactId)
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

    // Merge each linked contact's devices into its phone contact as one
    // row per device public key. This is additive: other identities already
    // on the contact stay, and contacts not linked in Mithaq are never touched.
    // Moves and restores therefore keep old rows instead of deleting them.
    val phoneLinkVersions = state.contacts
        .filter { it.phoneContactId != 0L }
        .map { contact ->
            contact.phoneContactId to contact.devices
                .map { it.contactId to it.displayName }
                .sortedBy { it.first }
        }
        .sortedBy { it.first }
    LaunchedEffect(phoneLinkVersions) {
        if (phoneLinkVersions.isEmpty()) return@LaunchedEffect
        withContext(Dispatchers.IO) {
            phoneLinkVersions.forEach { (phoneContactId, entries) ->
                val devices = entries.mapNotNull { (contactId, displayName) ->
                    engine.devicePublicKeyBase64(contactId)?.let { key ->
                        PhoneContacts.Device(contactId, key, displayName)
                    }
                }
                if (devices.isNotEmpty()) {
                    PhoneContacts.save(context, phoneContactId, devices)
                }
            }
        }
    }

    // Apply the global contact-info preference. Off by default; when enabled
    // the chosen side is authoritative for the contact, never for a device.
    LaunchedEffect(state.contacts, state.photoSync) {
        if (state.photoSync == PhotoSyncMode.OFF) return@LaunchedEffect
        val linked = state.contacts
            .filter { it.phoneContactId != 0L }
            .distinctBy { it.phoneContactId }
        if (linked.isEmpty()) return@LaunchedEffect
        // Names follow the same direction as photos. Bi-directional lets the
        // phonebook win only when it actually changed; otherwise the local
        // contact name is written back.
        val renamedContacts = withContext(Dispatchers.IO) {
            linked.mapNotNull { contact ->
                val phoneName = PhoneContacts.displayName(context, contact.phoneContactId)
                val localName = contact.displayName
                when {
                    phoneName.isNullOrBlank() -> {
                        if (state.photoSync != PhotoSyncMode.PHONE_TO_MITHAQ &&
                            localName.isNotBlank()
                        ) {
                            PhoneContacts.rename(context, contact.phoneContactId, localName)
                        }
                        null
                    }
                    phoneName == localName -> null
                    state.photoSync == PhotoSyncMode.MITHAQ_TO_PHONE -> {
                        PhoneContacts.rename(context, contact.phoneContactId, localName)
                        null
                    }
                    else -> contact.localContactId to phoneName
                }
            }
        }
        renamedContacts.forEach { (localContactId, name) -> engine.renameContact(localContactId, name) }
        val results = withContext(Dispatchers.IO) {
            linked.mapNotNull { contact ->
                val target = ContactPhotos.Target(
                    localContactId = contact.localContactId,
                    phoneContactId = contact.phoneContactId,
                    avatarPath = contact.avatarPath,
                    avatarOrigin = contact.avatarOrigin,
                    avatarSyncedHash = contact.avatarSyncedHash,
                    avatarPhoneHash = contact.avatarPhoneHash,
                    phonePhotoSetByUs = contact.phonePhotoSetByUs,
                )
                ContactPhotos.sync(context, target, state.photoSync)?.let {
                    contact.localContactId to it
                }
            }
        }
        results.forEach { (id, sync) ->
            if (sync.changed) {
                engine.applyContactPhotoSync(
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
                            engine.setContactAvatar(target, path)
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

    fun openRestoreWithAuth() {
        val keyguard = context.getSystemService(KeyguardManager::class.java)
        if (keyguard?.isDeviceSecure == true) {
            verifyDeviceThen("Confirm it's you before restoring your Mithaq data") {
                showRestore = true
            }
        } else {
            // No device lock is configured; mirror backup and open directly.
            showRestore = true
        }
    }

    // Nearby devices are refreshed only while the app is in front. Discovery
    // is passive: it updates addresses but never opens a connection by itself.
    // Scope the loop to STARTED: a LaunchedEffect alone keeps composing while
    // the activity is stopped, which kept broadcasting and probing in the
    // background long after the user left the app.
    val nearbyLifecycleOwner = LocalLifecycleOwner.current
    LaunchedEffect(nearbyLifecycleOwner) {
        nearbyLifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                engine.nearbyTick()
                delay(3_000)
            }
        }
    }

    // MithaqDrop watches Bluetooth signal strength more often than the nearby
    // list. It is a local check, so it does not add network traffic.
    LaunchedEffect(Unit) {
        while (true) {
            engine.mithaqDropTick()
            delay(300)
        }
    }

    // If our QR is open and someone connects, close it and show the contact.
    LaunchedEffect(showQr, state.sessions) {
        if (!showQr) return@LaunchedEffect
        val newId = state.sessions.firstOrNull { it !in qrBaseline } ?: return@LaunchedEffect
        val name = state.devices.firstOrNull { it.contactId == newId }?.displayName ?: "the new device"
        showQr = false
        notify("Connected to $name")
    }

    val cameraPermission = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) showScanner = true else notify("Camera permission is needed to scan QR codes")
    }

    fun applyCode(text: String) {
        val trimmed = text.trim()
        if (com.iamfaizankhalid.mithaq.core.net.HotspotCode.isHotspotCode(trimmed)) {
            scope.launch {
                notify("Joining the hotspot…")
                engine.joinHotspot(trimmed)
                    .onSuccess { outcome ->
                        if (outcome.added) {
                            engine.requestConnection(outcome.device.contactId)
                            finishAdd(outcome.device.contactId, outcome.device.displayName)
                        } else {
                            engine.requestConnection(outcome.device.contactId)
                            notify("${outcome.device.displayName} is already added")
                        }
                    }
                    .onFailure { notify(it.message ?: "Could not use that hotspot code") }
            }
            return
        }
        if (InviteCode.isCompact(trimmed)) {
            scope.launch {
                engine.joinShareCode(trimmed)
                    .onSuccess { outcome ->
                        engine.requestConnection(outcome.device.contactId)
                        if (outcome.added) {
                            finishAdd(outcome.device.contactId, outcome.device.displayName)
                        } else {
                            notify("${outcome.device.displayName} is already added")
                        }
                    }
                    .onFailure { notify(it.message ?: "Could not use that code") }
            }
            return
        }
        when (val result = engine.addDevice(trimmed)) {
            is AddDeviceResult.Added -> {
                engine.requestConnection(result.device.contactId)
                finishAdd(result.device.contactId, result.device.displayName)
            }
            is AddDeviceResult.AlreadyExists -> {
                engine.requestConnection(result.device.contactId)
                notify("${result.device.displayName} is already added")
            }
            is AddDeviceResult.Invalid -> notify(result.reason)
        }
    }

    fun importPhoneContacts() {
        val saved = PhoneContacts.savedDevices(context)
        var added = 0
        var known = 0
        var skipped = 0
        var invalid = 0
        saved.groupBy { it.phoneContactId }.values.forEach { entries ->
            val phoneContactId = entries.first().phoneContactId
            val phoneName = entries.first().phoneName
            val importedIds = mutableListOf<String>()
            entries.forEach { entry ->
                val key = runCatching {
                    android.util.Base64.decode(entry.publicKey, android.util.Base64.NO_WRAP)
                }.getOrNull()
                if (key == null || key.size != 32) {
                    invalid++
                    return@forEach
                }
                if (!engine.canImportPhonebookDevice(entry.deviceId)) {
                    skipped++
                    return@forEach
                }
                when (
                    val result = engine.importDevice(
                        entry.deviceId,
                        entry.displayName,
                        key,
                    )
                ) {
                    is AddDeviceResult.Added -> {
                        added++
                        importedIds += result.device.contactId
                    }
                    is AddDeviceResult.AlreadyExists -> {
                        known++
                        importedIds += result.device.contactId
                    }
                    is AddDeviceResult.Invalid -> invalid++
                }
            }
            if (importedIds.isNotEmpty()) {
                // Every device saved on the same phone contact belongs to one
                // Mithaq contact, just like several numbers on one phonebook row.
                val targetContactId = engine.localContactIdOf(importedIds.first())
                    ?: importedIds.first()
                importedIds.drop(1).forEach { deviceId ->
                    if (engine.localContactIdOf(deviceId) != targetContactId) {
                        engine.moveDeviceToContact(deviceId, targetContactId)
                    }
                }
                engine.linkContactPhoneContact(targetContactId, phoneContactId, phoneName)
            }
        }
        notify(
            when {
                saved.isEmpty() -> "No Mithaq device keys found in your phone contacts"
                added > 0 && skipped > 0 ->
                    "Imported $added device key${if (added == 1) "" else "s"}; " +
                        "skipped $skipped not in your restored contacts"
                added > 0 ->
                    "Imported $added device key${if (added == 1) "" else "s"}"
                known > 0 && skipped > 0 ->
                    "Linked $known saved device${if (known == 1) "" else "s"}; " +
                        "skipped $skipped not in your restored contacts"
                known > 0 ->
                    "All $known saved device${if (known == 1) "" else "s"} " +
                        "are already here"
                skipped > 0 ->
                    "Skipped $skipped saved device${if (skipped == 1) "" else "s"} " +
                        "not in your restored contacts"
                else -> "No valid device keys found"
            },
        )
        if (invalid > 0 && added == 0 && known == 0) {
            notify("Some phone contacts have an invalid saved Mithaq key")
        }
    }

    val pickPhoneContact = rememberLauncherForActivityResult(
        ActivityResultContracts.PickContact(),
    ) { uri ->
        val localContactId = syncContactId
        val offerDeviceId = phoneLinkContactOfferDeviceId
        syncContactId = null
        phoneLinkContactOfferDeviceId = null
        if (uri == null) return@rememberLauncherForActivityResult
        if (offerDeviceId != null) {
            val device = state.devices.firstOrNull { it.contactId == offerDeviceId }
            val contactDevices = state.contacts
                .firstOrNull { it.localContactId == offerDeviceId }
                ?.devices
                ?: listOfNotNull(device)
            val devices = contactDevices.mapNotNull { item ->
                engine.devicePublicKeyBase64(item.contactId)?.let { key ->
                    PhoneContacts.Device(item.contactId, key, item.displayName)
                }
            }
            if (device == null || devices.isEmpty()) {
                notify("That contact is no longer available")
                return@rememberLauncherForActivityResult
            }
            val link = PhoneContacts.selected(context, uri)
            if (link == null) {
                notify("Could not read that phone contact")
                return@rememberLauncherForActivityResult
            }
            val targetName = link.displayName.trim().ifBlank { device.displayName }
            val owner = state.contacts.firstOrNull {
                it.phoneContactId == link.contactId && it.localContactId != offerDeviceId
            }
            if (owner != null) {
                notify("$targetName is already linked to ${owner.displayName}")
                return@rememberLauncherForActivityResult
            }
            val saved = PhoneContacts.save(context, link, devices)
            if (!saved) {
                notify("Could not update that phone contact")
                return@rememberLauncherForActivityResult
            }
            engine.renameContact(offerDeviceId, targetName)
            engine.linkContactPhoneContact(offerDeviceId, link.contactId, targetName)
            PhoneLinkMerge.merge(
                engine,
                PhoneContacts.devices(context, link.contactId),
                offerDeviceId,
            )
            engine.dismissContactOffer()
            notify("Linked to $targetName")
            scope.launch {
                val imported = withContext(Dispatchers.IO) {
                    ContactPhotos.importFromPhone(
                        context,
                        offerDeviceId,
                        "",
                        link.contactId,
                    )
                }
                if (imported != null) {
                    engine.applyContactPhotoSync(
                        offerDeviceId,
                        imported.path,
                        imported.origin,
                        imported.syncedHash,
                        imported.phoneHash,
                        imported.setByUs,
                    )
                }
            }
            return@rememberLauncherForActivityResult
        }
        if (localContactId == null) return@rememberLauncherForActivityResult
        val contact = state.contacts.firstOrNull { it.localContactId == localContactId }
        val devices = contact?.devices?.mapNotNull { device ->
            engine.devicePublicKeyBase64(device.contactId)?.let { key ->
                PhoneContacts.Device(device.contactId, key, device.displayName)
            }
        }.orEmpty()
        if (contact == null || devices.isEmpty()) {
            notify("That contact is no longer available")
            return@rememberLauncherForActivityResult
        }
        val link = PhoneContacts.selected(context, uri)
        if (link == null) {
            notify("Could not read that phone contact")
            return@rememberLauncherForActivityResult
        }
        val owner = state.contacts.firstOrNull {
            it.phoneContactId == link.contactId && it.localContactId != localContactId
        }
        if (owner != null) {
            notify("${link.displayName} is already linked to ${owner.displayName}")
            return@rememberLauncherForActivityResult
        }
        val saved = PhoneContacts.save(context, link, devices)
        if (saved) {
            engine.linkContactPhoneContact(localContactId, link.contactId, link.displayName)
            PhoneLinkMerge.merge(
                engine,
                PhoneContacts.devices(context, link.contactId),
                localContactId,
            )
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
            syncContactId = null
            phoneLinkContactOfferDeviceId = null
            notify("Contacts permission is needed to link or import phone contacts")
            return@rememberLauncherForActivityResult
        }
        if (pendingImport) {
            pendingImport = false
            importPhoneContacts()
        } else if (syncContactId != null || phoneLinkContactOfferDeviceId != null) {
            pickPhoneContact.launch(null)
        }
    }

    fun startPhoneSync(localContactId: String) {
        syncContactId = localContactId
        phoneLinkContactOfferDeviceId = null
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

    fun startPhoneLinkForNewContact(deviceId: String) {
        phoneLinkContactOfferDeviceId = deviceId
        syncContactId = null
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
        syncContactId = null
        phoneLinkContactOfferDeviceId = null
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
                    if (!state.identityLocked) {
                        IconButton(onClick = {
                            if (state.connectionsSuspended) {
                                engine.setConnectionsSuspended(false)
                                notify("Connections resumed")
                            } else {
                                showSuspendConfirm = true
                            }
                        }) {
                            Icon(
                                painterResource(R.drawable.ic_power_settings_new),
                                contentDescription = if (state.connectionsSuspended) {
                                    "Resume connections"
                                } else {
                                    "Suspend connections"
                                },
                                tint = if (state.connectionsSuspended) {
                                    WarningContent
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                            )
                        }
                        IconButton(onClick = {
                            if (state.connectionsSuspended) {
                                notify("Connections are suspended")
                            } else {
                                qrBaseline = state.sessions.toSet()
                                showQr = true
                            }
                        }) {
                            Icon(
                                painterResource(R.drawable.ic_qr_code),
                                contentDescription = "Share",
                                tint = if (state.connectionsSuspended) {
                                    MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f)
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                            )
                        }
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
                        icon = { Icon(Icons.Filled.AccountCircle, contentDescription = null) },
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
            if (tab == Tab.CONTACTS && !state.identityLocked && !state.connectionsSuspended) {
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
        Column(Modifier.fillMaxSize().padding(padding)) {
            if (state.connectionsSuspended) {
                ConnectionsSuspendedBanner(
                    onResume = {
                        engine.setConnectionsSuspended(false)
                        notify("Connections resumed")
                    },
                )
            }
            PermissionBanners(
                notificationMissing = notificationPermissionMissing(context),
                nearbyMissing = nearbyPermissionsMissing(context),
                batteryOptimized = batteryOptimized,
                overlaysAllowed = overlaysAllowed,
                backgroundRunNeeded = needsBackgroundRunGuidance() &&
                    !backgroundGuidanceDismissed,
                onAllowNotifications = {
                    awaitingSystemSetting = "manual"
                    openNotificationSettings(context)
                },
                onAllowNearby = {
                    val missing = missingCorePermissions(context)
                    if (missing.isNotEmpty()) startupPermissions.launch(missing.toTypedArray())
                },
                onDisableBatteryOptimization = {
                    awaitingSystemSetting = "battery"
                    requestIgnoreBatteryOptimization(context)
                },
                onAllowOverlays = {
                    awaitingSystemSetting = "overlay"
                    openOverlaySettings(context)
                },
                onOpenBackgroundSettings = {
                    awaitingSystemSetting = "manual"
                    openAppDetails(context)
                },
                onDismissBackgroundGuidance = {
                    permissionPrefs.edit()
                        .putBoolean("background_guidance_dismissed", true)
                        .apply()
                    backgroundGuidanceDismissed = true
                },
            )
            if (state.identityLocked) {
                Box(Modifier.fillMaxSize()) {
                    IdentityLockedScreen(onRestore = { openRestoreWithAuth() })
                }
            } else if (tab == Tab.CONTACTS) {
                ContactsScreen(
                    state = state,
                    modifier = Modifier.fillMaxSize(),
                    onAdd = { showAdd = true },
                    onOpen = { deviceId -> openDevice(deviceId) },
                    onOpenContact = { localContactId -> openContact(localContactId) },
                    onApprove = {
                        engine.approveContact(it)
                        notify("Connection allowed")
                    },
                    onDeny = {
                        engine.rejectContact(it)
                        notify("Request rejected")
                    },
                    onDismissRotation = { contactId ->
                        engine.dismissRotationNotice(contactId)
                        MithaqNotifier.cancelDeviceChanged(context, contactId)
                    },
                )
            } else if (tab == Tab.APPS) {
                AppsScreen(
                    state = state,
                    engine = engine,
                    modifier = Modifier.fillMaxSize(),
                    onNotify = ::notify,
                )
            } else {
                SettingsScreen(
                    state = state,
                    engine = engine,
                    modifier = Modifier.fillMaxSize(),
                    onChangeName = { showName = true },
                    onNotify = ::notify,
                    onOpenDiagnostics = { showDiagnostics = true },
                    onOpenInternet = { showInternet = true },
                    onOpenBluetooth = { showBluetoothSettings = true },
                    onOpenWifi = { showWifiSettings = true },
                    onOpenBackup = {
                        val keyguard = context.getSystemService(KeyguardManager::class.java)
                        if (keyguard?.isDeviceSecure == true) {
                            verifyDeviceThen(
                                "Confirm it's you before backing up your Mithaq data",
                            ) { showBackup = true }
                        } else {
                            // No device lock is configured; don't nag the user to
                            // add one just to export a backup.
                            showBackup = true
                        }
                    },
                    onOpenRestore = { openRestoreWithAuth() },
                    onShareLogs = {
                        runCatching { AppLogSharing.share(context) }
                            .onFailure { notify("Could not share app logs") }
                    },
                    onImportPhoneContacts = { startPhoneImport() },
                )
            }
        }
    }

    if (showSuspendConfirm) {
        AlertDialog(
            onDismissRequest = { showSuspendConfirm = false },
            icon = {
                Icon(
                    painterResource(R.drawable.ic_power_settings_new),
                    contentDescription = null,
                )
            },
            title = { Text("Suspend connections?") },
            text = {
                Text(
                    "Active sessions and app streams will close immediately. Mithaq " +
                        "will stop listening and connecting until you tap the shutdown " +
                        "icon again. Your identity, contacts, settings and phone radios " +
                        "are left untouched.",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    showSuspendConfirm = false
                    engine.setConnectionsSuspended(true)
                    notify("Connections suspended")
                }) {
                    Text("Suspend")
                }
            },
            dismissButton = {
                TextButton(onClick = { showSuspendConfirm = false }) {
                    Text("Cancel")
                }
            },
        )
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
            onAdded = { id, name -> finishAdd(id, name) },
            onNotify = ::notify,
        )
    }

    // Optional last step of the add flow: keep the new device on its own, or
    // file it under an existing contact so its name and photo are shared. The
    // engine raises this after an add and after an incoming request is
    // allowed, so the step appears on both phones without extra wiring.
    state.pendingContactOffer?.let { offerDeviceId ->
        val device = state.devices.firstOrNull { it.contactId == offerDeviceId }
        if (device != null) {
            val contacts = state.contacts
                .filter { it.localContactId != offerDeviceId && !it.blocked }
                .sortedBy { it.displayName.lowercase() }
            ContactPickerDialog(
                title = "Select contact",
                explanation = "Choose an existing contact for ${device.displayName}, or " +
                    "give it a new contact name. Skip leaves it as its own contact.",
                contacts = contacts,
                actionLabel = "New contact",
                onAction = { nameContactOfferDeviceId = offerDeviceId },
                secondaryActionLabel = "Link phone contact",
                onSecondaryAction = { startPhoneLinkForNewContact(offerDeviceId) },
                onSkip = {
                    nameContactOfferDeviceId = null
                    engine.dismissContactOffer()
                },
                onDismiss = {
                    nameContactOfferDeviceId = null
                    engine.dismissContactOffer()
                },
                onPick = { contact ->
                    engine.moveDeviceToContact(offerDeviceId, contact.localContactId)
                    engine.dismissContactOffer()
                    notify("${device.displayName} added to ${contact.displayName}")
                },
            )
        }
    }

    // "New contact" from the contact-offer step asks for the name this device
    // should be stored under. The device is already its own contact, so this
    // renames that contact instead of creating a second one.
    nameContactOfferDeviceId?.let { offerDeviceId ->
        val device = state.devices.firstOrNull { it.contactId == offerDeviceId }
        ContactNameDialog(
            current = device?.displayName.orEmpty(),
            onDismiss = { nameContactOfferDeviceId = null },
            onSave = { name ->
                engine.renameContact(offerDeviceId, name)
                nameContactOfferDeviceId = null
                engine.dismissContactOffer()
                notify("Saved as $name")
            },
        )
    }

    // A phone held close while MithaqDrop is on. The sheet is only shown while
    // the app is in front, so it can be a real dialog instead of an overlay.
    state.dropCandidate?.let { candidate ->
        MithaqDropDialog(
            candidate = candidate,
            onShare = {
                scope.launch {
                    notify(engine.shareDrop(candidate.tag))
                }
            },
            onDismiss = { engine.dismissDrop(candidate.tag) },
        )
    }

    if (showDiagnostics) {
        DiagnosticsScreen(engine = engine, onDismiss = { showDiagnostics = false })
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
        is ContactDestination.Contact -> {
            val contact = state.contacts.firstOrNull { it.localContactId == destination.localContactId }
            if (contact != null) {
                ContactDialog(
                    contact = contact,
                    allDevices = state.devices,
                    bytesSent = contact.devices.sumOf { it.bytesSent },
                    bytesReceived = contact.devices.sumOf { it.bytesReceived },
                    phoneToMithaqSync = state.photoSync == PhotoSyncMode.PHONE_TO_MITHAQ,
                    onDismiss = ::popContactNav,
                    onOpenDevice = { deviceId ->
                        contactNav = contactNav + ContactDestination.Device(deviceId)
                    },
                    onRename = {
                        engine.renameContact(contact.localContactId, it)
                        notify("Contact renamed")
                    },
                    onMoveDevice = { deviceId ->
                        engine.moveDeviceToContact(deviceId, contact.localContactId)
                        notify("Device moved to ${contact.displayName}")
                    },
                    onPhotoOptions = { photoMenu = contact.localContactId },
                    onLinkPhoneContact = { startPhoneSync(contact.localContactId) },
                    onUnlinkPhoneContact = {
                        val phoneContactId = contact.phoneContactId
                        scope.launch {
                            withContext(Dispatchers.IO) {
                                if (phoneContactId != 0L) {
                                    PhoneContacts.removeAll(context, phoneContactId)
                                }
                            }
                            engine.unlinkContactPhoneContact(contact.localContactId)
                            notify("Phone contact unlinked")
                        }
                    },
                    onBlockChange = { blocked ->
                        engine.setContactBlocked(contact.localContactId, blocked)
                        notify(if (blocked) "Contact blocked" else "Contact unblocked")
                    },
                    onApprove = {
                        engine.approveContact(contact.localContactId)
                        notify("Connection allowed")
                    },
                    onDeny = {
                        engine.rejectContact(contact.localContactId)
                        notify("Request rejected")
                    },
                    onRequest = {
                        engine.requestContact(contact.localContactId)
                        notify("Connection request sent")
                    },
                )
            }
        }
        is ContactDestination.Device -> {
            val device = state.devices.firstOrNull { it.contactId == destination.contactId }
            if (device != null) {
                val localContact = state.contacts.firstOrNull { it.localContactId == device.localContactId }
                DeviceDialog(
                    device = device,
                    localContactName = localContact?.displayName ?: device.localContactName,
                    contactAvatarPath = localContact?.avatarPath ?: device.avatarPath,
                    contactDeviceCount = localContact?.devices?.size ?: 1,
                    commonApps = localContact?.commonApps ?: device.remoteApps,
                    otherContacts = state.contacts.filter {
                        it.localContactId != device.localContactId && it.isInContactBook()
                    },
                    engine = engine,
                    onDismiss = ::popContactNav,
                    onRemoveDevice = {
                        removeMithaqContact(
                            contactId = device.contactId,
                            phoneContactId = device.phoneContactId,
                            lastDeviceInContact = (localContact?.devices?.size ?: 1) <= 1,
                            message = "Device removed",
                        )
                    },
                    onRejectRotation = {
                        removeMithaqContact(
                            contactId = device.contactId,
                            phoneContactId = device.phoneContactId,
                            lastDeviceInContact = (localContact?.devices?.size ?: 1) <= 1,
                            message = "Device removed",
                            rejectedRotation = true,
                        )
                    },
                    onMoveToContact = { targetId ->
                        engine.moveDeviceToContact(device.contactId, targetId)
                        notify("Device moved")
                        openContact(targetId)
                    },
                    onMoveToNewContact = {
                        engine.detachDevice(device.contactId)
                        notify("New contact created")
                        openContact(device.contactId)
                    },
                    onApprove = {
                        localContact?.let {
                            engine.approveContact(it.localContactId)
                            notify("Connection allowed")
                        }
                    },
                    onDeny = {
                        localContact?.let {
                            engine.rejectContact(it.localContactId)
                            notify("Request rejected")
                        }
                    },
                    onRequest = {
                        engine.requestConnection(device.contactId)
                        notify("Connection request sent")
                    },
                    bytesSent = device.bytesSent,
                    bytesReceived = device.bytesReceived,
                )
            }
        }
        null -> Unit
    }

    photoMenu?.let { target ->
        val contact = state.contacts.firstOrNull { it.localContactId == target }
        if (contact != null) {
            val menuPath = contact.avatarPath
            AvatarOptionsDialog(
                name = contact.displayName,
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
                    val phoneId = contact.phoneContactId
                    scope.launch {
                        val phoneHash = withContext(Dispatchers.IO) {
                            if (phoneId != 0L) {
                                ContactPhotos.currentPhonePhotoHash(context, phoneId)
                            } else {
                                ""
                            }
                        }
                        engine.clearContactAvatar(target, phoneHash)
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

    if (showInternet) {
        InternetSettingsScreen(
            state = state,
            engine = engine,
            onDismiss = { showInternet = false },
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
    // Keep permission prompts out of the way while a restore is in progress and
    // until Mithaq restarts to finish it.
    if (pendingApp != null && pendingApp.appId != dismissedAccess && !showRestore) {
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

    val availableVersion = updateState.availableVersion
    if (updateState.showPrompt && availableVersion != null &&
        updateState.phase == UpdateManager.UpdatePhase.AVAILABLE
    ) {
        val apkDownloaded = updateState.downloadedVersion != null &&
            UpdatePolicy.sameVersion(updateState.downloadedVersion, availableVersion)
        AlertDialog(
            onDismissRequest = { UpdateManager.later(context) },
            title = {
                Text(if (apkDownloaded) "Update ready to install" else "Update available")
            },
            text = {
                Column {
                    val availableLabel = if (availableVersion.startsWith("v", true)) {
                        availableVersion
                    } else {
                        "v$availableVersion"
                    }
                    val currentVersion = BuildConfig.VERSION_NAME
                    val currentLabel = if (currentVersion.startsWith("v", true)) {
                        currentVersion
                    } else {
                        "v$currentVersion"
                    }
                    Text(
                        "New version: $availableLabel\n" +
                            "Current version: $currentLabel",
                    )
                    val releaseNotes = updateState.releaseNotes.trim()
                    if (releaseNotes.isNotEmpty()) {
                        Spacer(Modifier.height(12.dp))
                        Text(
                            "What's new",
                            style = MaterialTheme.typography.labelLarge,
                        )
                        Spacer(Modifier.height(4.dp))
                        Column(
                            Modifier
                                .heightIn(max = 220.dp)
                                .verticalScroll(rememberScrollState()),
                        ) {
                            SelectionContainer {
                                Text(
                                    releaseNotes,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                    Spacer(Modifier.height(2.dp))
                    Text(
                        "Skip this version",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                        modifier = Modifier
                            .clickable { UpdateManager.skipVersion(context) }
                            .padding(vertical = 2.dp),
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = { UpdateManager.install(context) }) {
                    Text("Install")
                }
            },
            dismissButton = {
                TextButton(onClick = { UpdateManager.later(context) }) {
                    Text("Later")
                }
            },
        )
    }
}

/**
 * Full-screen dialogs draw their own surface, so let them extend behind the
 * system bars; content still pads itself for the bars.
 */
internal val FullScreenDialogProps = androidx.compose.ui.window.DialogProperties(
    usePlatformDefaultWidth = false,
    decorFitsSystemWindows = false,
)

/** Match the dialog window's bar icons to the surface it draws. */
@Composable
internal fun DialogSystemBars() {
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
internal fun navColors() = NavigationBarItemDefaults.colors(
    selectedIconColor = MaterialTheme.colorScheme.onPrimaryContainer,
    selectedTextColor = MaterialTheme.colorScheme.primary,
    indicatorColor = MaterialTheme.colorScheme.primaryContainer,
    unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
    unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant,
)

@Composable
internal fun SearchField(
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
