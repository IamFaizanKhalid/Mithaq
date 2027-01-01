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
import androidx.lifecycle.repeatOnLifecycle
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
    private val openContactRequests = MutableStateFlow<String?>(null)
    private var pendingDebugUpdateVersion: String? = null
    private var pendingDebugUpdateUrl: String? = null
    private var pendingDebugUpdateApkUrl: String? = null

    private fun captureDebugUpdateIntent(intent: Intent?) {
        if (!BuildConfig.DEBUG || intent == null) return
        val version = intent.getStringExtra(UpdateManager.EXTRA_DEBUG_EMULATE_VERSION)
            ?: return
        pendingDebugUpdateVersion = version
        pendingDebugUpdateUrl = intent.getStringExtra(UpdateManager.EXTRA_DEBUG_EMULATE_URL)
        pendingDebugUpdateApkUrl = intent.getStringExtra(
            UpdateManager.EXTRA_DEBUG_EMULATE_APK_URL,
        )
        intent.removeExtra(UpdateManager.EXTRA_DEBUG_EMULATE_VERSION)
        intent.removeExtra(UpdateManager.EXTRA_DEBUG_EMULATE_URL)
        intent.removeExtra(UpdateManager.EXTRA_DEBUG_EMULATE_APK_URL)
    }

    private fun applyPendingDebugUpdate() {
        val version = pendingDebugUpdateVersion ?: return
        val url = pendingDebugUpdateUrl
        val apkUrl = pendingDebugUpdateApkUrl
        pendingDebugUpdateVersion = null
        pendingDebugUpdateUrl = null
        pendingDebugUpdateApkUrl = null
        UpdateManager.setDebugEmulatedRelease(this, version, url, apkUrl)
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
    data class Person(val personId: String) : ContactDestination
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
    var nameGroupingId by remember { mutableStateOf<String?>(null) }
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
    var syncPersonId by remember { mutableStateOf<String?>(null) }
    var phoneLinkGroupingId by remember { mutableStateOf<String?>(null) }
    var pendingImport by remember { mutableStateOf(false) }
    fun notify(text: String) {
        scope.launch { snackbar.showSnackbar(text) }
    }

    LaunchedEffect(openContactId, state.contacts) {
        val contactId = openContactId ?: return@LaunchedEffect
        if (state.contacts.any { it.contactId == contactId }) {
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
        lastDeviceInPerson: Boolean,
        message: String,
        rejectedRotation: Boolean = false,
    ) {
        notify(message)
        popContactNav()
        scope.launch {
            withContext(Dispatchers.IO) {
                if (phoneContactId != 0L) {
                    if (lastDeviceInPerson) {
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
                engine.removeContact(contactId)
            }
        }
    }

    /**
     * Ends the add flow. The device is already a contact and its request is
     * already sent, so backing out of the optional grouping step leaves it as
     * its own contact exactly as before.
     */
    fun finishAdd(contactId: String, displayName: String) {
        showAdd = false
        notify("Added $displayName, asking them to allow the connection…")
        engine.offerGrouping(contactId)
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

    // Merge each linked Mithaq person's devices into its phone contact as one
    // row per device public key. This is additive: other identities already
    // on the contact stay, and contacts not linked in Mithaq are never touched.
    // Moves and restores therefore keep old rows instead of deleting them.
    val phoneLinkVersions = state.contactGroups
        .filter { it.phoneContactId != 0L }
        .map { person ->
            person.phoneContactId to person.devices
                .map { it.contactId to it.displayName }
                .sortedBy { it.first }
        }
        .sortedBy { it.first }
    LaunchedEffect(phoneLinkVersions) {
        if (phoneLinkVersions.isEmpty()) return@LaunchedEffect
        withContext(Dispatchers.IO) {
            phoneLinkVersions.forEach { (phoneContactId, entries) ->
                val devices = entries.mapNotNull { (contactId, displayName) ->
                    engine.contactPublicKeyBase64(contactId)?.let { key ->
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
        val name = state.contacts.firstOrNull { it.contactId == newId }?.displayName ?: "the new device"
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
                            engine.requestConnection(outcome.contact.contactId)
                            finishAdd(outcome.contact.contactId, outcome.contact.displayName)
                        } else {
                            engine.requestConnection(outcome.contact.contactId)
                            notify("${outcome.contact.displayName} is already a contact")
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
                        engine.requestConnection(outcome.contact.contactId)
                        if (outcome.added) {
                            finishAdd(outcome.contact.contactId, outcome.contact.displayName)
                        } else {
                            notify("${outcome.contact.displayName} is already a contact")
                        }
                    }
                    .onFailure { notify(it.message ?: "Could not use that code") }
            }
            return
        }
        when (val result = engine.addContact(trimmed)) {
            is AddContactResult.Added -> {
                engine.requestConnection(result.contact.contactId)
                finishAdd(result.contact.contactId, result.contact.displayName)
            }
            is AddContactResult.AlreadyExists -> {
                engine.requestConnection(result.contact.contactId)
                notify("${result.contact.displayName} is already a contact")
            }
            is AddContactResult.Invalid -> notify(result.reason)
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
                if (!engine.canImportPhonebookContact(entry.deviceId)) {
                    skipped++
                    return@forEach
                }
                when (
                    val result = engine.importContact(
                        entry.deviceId,
                        entry.displayName,
                        key,
                    )
                ) {
                    is AddContactResult.Added -> {
                        added++
                        importedIds += result.contact.contactId
                    }
                    is AddContactResult.AlreadyExists -> {
                        known++
                        importedIds += result.contact.contactId
                    }
                    is AddContactResult.Invalid -> invalid++
                }
            }
            if (importedIds.isNotEmpty()) {
                // Every device saved on the same phone contact belongs to one
                // Mithaq contact, just like several numbers on one phonebook row.
                val targetPersonId = engine.personIdOf(importedIds.first())
                    ?: importedIds.first()
                importedIds.drop(1).forEach { deviceId ->
                    if (engine.personIdOf(deviceId) != targetPersonId) {
                        engine.moveDeviceToPerson(deviceId, targetPersonId)
                    }
                }
                engine.linkPersonPhoneContact(targetPersonId, phoneContactId, phoneName)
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
        val personId = syncPersonId
        val groupingId = phoneLinkGroupingId
        syncPersonId = null
        phoneLinkGroupingId = null
        if (uri == null) return@rememberLauncherForActivityResult
        if (groupingId != null) {
            val device = state.contacts.firstOrNull { it.contactId == groupingId }
            val groupDevices = state.contactGroups
                .firstOrNull { it.groupId == groupingId }
                ?.devices
                ?: listOfNotNull(device)
            val devices = groupDevices.mapNotNull { item ->
                engine.contactPublicKeyBase64(item.contactId)?.let { key ->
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
            val owner = state.contactGroups.firstOrNull {
                it.phoneContactId == link.contactId && it.groupId != groupingId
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
            engine.renamePerson(groupingId, targetName)
            engine.linkPersonPhoneContact(groupingId, link.contactId, targetName)
            PhoneLinkMerge.merge(
                engine,
                PhoneContacts.devices(context, link.contactId),
                groupingId,
            )
            engine.dismissGrouping()
            notify("Linked to $targetName")
            scope.launch {
                val imported = withContext(Dispatchers.IO) {
                    ContactPhotos.importFromPhone(
                        context,
                        groupingId,
                        "",
                        link.contactId,
                    )
                }
                if (imported != null) {
                    engine.applyPersonPhotoSync(
                        groupingId,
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
        if (personId == null) return@rememberLauncherForActivityResult
        val person = state.contactGroups.firstOrNull { it.groupId == personId }
        val devices = person?.devices?.mapNotNull { device ->
            engine.contactPublicKeyBase64(device.contactId)?.let { key ->
                PhoneContacts.Device(device.contactId, key, device.displayName)
            }
        }.orEmpty()
        if (person == null || devices.isEmpty()) {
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
        val saved = PhoneContacts.save(context, link, devices)
        if (saved) {
            engine.linkPersonPhoneContact(personId, link.contactId, link.displayName)
            PhoneLinkMerge.merge(
                engine,
                PhoneContacts.devices(context, link.contactId),
                personId,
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
            syncPersonId = null
            phoneLinkGroupingId = null
            notify("Contacts permission is needed to link or import phone contacts")
            return@rememberLauncherForActivityResult
        }
        if (pendingImport) {
            pendingImport = false
            importPhoneContacts()
        } else if (syncPersonId != null || phoneLinkGroupingId != null) {
            pickPhoneContact.launch(null)
        }
    }

    fun startPhoneSync(personId: String) {
        syncPersonId = personId
        phoneLinkGroupingId = null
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

    fun startPhoneLinkForNewContact(groupingId: String) {
        phoneLinkGroupingId = groupingId
        syncPersonId = null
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
        phoneLinkGroupingId = null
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
                    onOpenPerson = { personId -> openPerson(personId) },
                    onApprove = {
                        engine.approvePerson(it)
                        notify("Connection allowed")
                    },
                    onDeny = {
                        engine.rejectPerson(it)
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
    state.pendingGrouping?.let { groupingId ->
        val device = state.contacts.firstOrNull { it.contactId == groupingId }
        if (device != null) {
            val people = state.contactGroups
                .filter { it.groupId != groupingId && !it.blocked }
                .sortedBy { it.displayName.lowercase() }
            ContactPickerDialog(
                title = "Select contact",
                explanation = "Choose an existing contact for ${device.displayName}, or " +
                    "give it a new contact name. Skip leaves it as its own contact.",
                people = people,
                actionLabel = "New contact",
                onAction = { nameGroupingId = groupingId },
                secondaryActionLabel = "Link phone contact",
                onSecondaryAction = { startPhoneLinkForNewContact(groupingId) },
                onSkip = {
                    nameGroupingId = null
                    engine.dismissGrouping()
                },
                onDismiss = {
                    nameGroupingId = null
                    engine.dismissGrouping()
                },
                onPick = { person ->
                    engine.moveDeviceToPerson(groupingId, person.groupId)
                    engine.dismissGrouping()
                    notify("${device.displayName} added to ${person.displayName}")
                },
            )
        }
    }

    // "New contact" from the grouping step asks for the name this device should
    // be stored under. The device is already its own contact, so this renames
    // that contact instead of creating a second one.
    nameGroupingId?.let { groupingId ->
        val device = state.contacts.firstOrNull { it.contactId == groupingId }
        PersonNameDialog(
            current = device?.displayName.orEmpty(),
            onDismiss = { nameGroupingId = null },
            onSave = { name ->
                engine.renamePerson(groupingId, name)
                nameGroupingId = null
                engine.dismissGrouping()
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
        is ContactDestination.Person -> {
            val person = state.contactGroups.firstOrNull { it.groupId == destination.personId }
            if (person != null) {
                PersonDialog(
                    person = person,
                    allDevices = state.contacts,
                    bytesSent = person.devices.sumOf { it.bytesSent },
                    bytesReceived = person.devices.sumOf { it.bytesReceived },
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
                        val phoneContactId = person.phoneContactId
                        scope.launch {
                            withContext(Dispatchers.IO) {
                                if (phoneContactId != 0L) {
                                    PhoneContacts.removeAll(context, phoneContactId)
                                }
                            }
                            engine.unlinkPersonPhoneContact(person.groupId)
                            notify("Phone contact unlinked")
                        }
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
                    onRemoveDevice = {
                        removeMithaqContact(
                            contactId = contact.contactId,
                            phoneContactId = contact.phoneContactId,
                            lastDeviceInPerson = (person?.devices?.size ?: 1) <= 1,
                            message = "Device removed",
                        )
                    },
                    onRejectRotation = {
                        removeMithaqContact(
                            contactId = contact.contactId,
                            phoneContactId = contact.phoneContactId,
                            lastDeviceInPerson = (person?.devices?.size ?: 1) <= 1,
                            message = "Contact removed",
                            rejectedRotation = true,
                        )
                    },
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
                    bytesSent = contact.bytesSent,
                    bytesReceived = contact.bytesReceived,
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
