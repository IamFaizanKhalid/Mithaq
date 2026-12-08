package com.iamfaizankhalid.mithaq

import android.content.Context
import android.content.DialogInterface
import android.hardware.biometrics.BiometricPrompt
import android.os.Build
import android.os.CancellationSignal
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import androidx.core.hardware.fingerprint.FingerprintManagerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.iamfaizankhalid.mithaq.ui.BrandMark
import com.iamfaizankhalid.mithaq.ui.noRippleClickable
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec

/**
 * Local app lock. The PIN is kept only as a salted PBKDF2 hash; the fingerprint
 * option is backed by an Android Keystore key that the platform invalidates
 * when the enrolled fingerprints change.
 */
object AppLock {
    private const val PREFS = "mithaq_app_lock"
    private const val KEY_SALT = "pinSalt"
    private const val KEY_HASH = "pinHash"
    private const val KEY_ITERATIONS = "pinIterations"
    private const val KEY_BIOMETRIC = "biometric"
    private const val KEY_BIO_IV = "bioIv"
    private const val KEY_BIO_BLOB = "bioBlob"
    private const val KEYSTORE = "AndroidKeyStore"
    private const val KEY_ALIAS = "mithaq_app_lock_biometric"
    private const val ITERATIONS = 120_000
    private const val AAD = "mithaq-app-lock"

    // android.hardware.biometrics.BiometricPrompt error codes.
    private const val BIOMETRIC_ERROR_CANCELED = 5
    private const val BIOMETRIC_ERROR_USER_CANCELED = 10
    private const val BIOMETRIC_ERROR_NEGATIVE_BUTTON = 13

    /**
     * Observed by the lock gate so adding or removing the PIN takes effect
     * immediately. A fresh process starts locked.
     */
    private val pinSetState = mutableStateOf(false)
    private val unlockedState = mutableStateOf(false)

    val pinSet: Boolean get() = pinSetState.value
    val sessionUnlocked: Boolean get() = unlockedState.value

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun isPinSet(context: Context): Boolean = prefs(context).contains(KEY_HASH)

    /** Mirrors the stored state into the snapshot state the UI observes. */
    fun refresh(context: Context) {
        pinSetState.value = isPinSet(context)
    }

    fun lockSession() {
        unlockedState.value = false
    }

    fun unlockSession() {
        unlockedState.value = true
    }

    fun setPin(context: Context, pin: String): Boolean {
        if (pin.length != 6 || !pin.all(Char::isDigit)) return false
        val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
        val hash = derive(pin, salt, ITERATIONS)
        prefs(context).edit()
            .putString(KEY_SALT, encode(salt))
            .putString(KEY_HASH, encode(hash))
            .putInt(KEY_ITERATIONS, ITERATIONS)
            .apply()
        pinSetState.value = true
        // The person setting the PIN is already inside the app.
        unlockedState.value = true
        return true
    }

    fun verifyPin(context: Context, pin: String): Boolean {
        val prefs = prefs(context)
        val salt = prefs.getString(KEY_SALT, null)?.let(::decode) ?: return false
        val expected = prefs.getString(KEY_HASH, null)?.let(::decode) ?: return false
        val iterations = prefs.getInt(KEY_ITERATIONS, ITERATIONS)
        return MessageDigest.isEqual(expected, derive(pin, salt, iterations))
    }

    /** Forgets the PIN and the fingerprint key. */
    fun clearAll(context: Context) {
        disableBiometric(context)
        prefs(context).edit().clear().apply()
        pinSetState.value = false
        unlockedState.value = true
    }

    fun isBiometricEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_BIOMETRIC, false)

    fun biometricsReady(context: Context): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val manager = context.getSystemService(android.hardware.biometrics.BiometricManager::class.java)
            return manager?.canAuthenticate(
                android.hardware.biometrics.BiometricManager.Authenticators.BIOMETRIC_STRONG,
            ) == android.hardware.biometrics.BiometricManager.BIOMETRIC_SUCCESS
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val manager = context.getSystemService(android.hardware.biometrics.BiometricManager::class.java)
            @Suppress("DEPRECATION")
            return manager?.canAuthenticate() ==
                android.hardware.biometrics.BiometricManager.BIOMETRIC_SUCCESS
        }
        @Suppress("DEPRECATION")
        val fingerprint = FingerprintManagerCompat.from(context)
        return fingerprint.isHardwareDetected && fingerprint.hasEnrolledFingerprints()
    }

    /**
     * Creates (or reuses) the key and remembers a nonce for the decrypt cipher
     * handed to the system prompt. Creating the key with
     * setInvalidatedByBiometricEnrollment(true) is what makes a fingerprint
     * change revoke fingerprint unlock.
     */
    fun prepareBiometric(context: Context): Boolean {
        if (runCatching { storeNonce(context) }.getOrDefault(false)) return true
        // An invalidated key from an earlier fingerprint change cannot be
        // reused; drop it and create a fresh one.
        runCatching {
            KeyStore.getInstance(KEYSTORE).apply { load(null) }.deleteEntry(KEY_ALIAS)
        }
        return runCatching { storeNonce(context) }.getOrDefault(false)
    }

    private fun storeNonce(context: Context): Boolean {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, ensureKey())
        cipher.updateAAD(AAD.toByteArray())
        prefs(context).edit()
            .putString(KEY_BIO_IV, encode(cipher.iv))
            .putString(KEY_BIO_BLOB, "v1")
            .apply()
        return true
    }

    fun setBiometricEnabled(context: Context, enabled: Boolean) {
        if (!enabled) {
            disableBiometric(context)
        } else {
            prefs(context).edit().putBoolean(KEY_BIOMETRIC, true).apply()
        }
    }

    fun disableBiometric(context: Context) {
        prefs(context).edit()
            .remove(KEY_BIOMETRIC)
            .remove(KEY_BIO_IV)
            .remove(KEY_BIO_BLOB)
            .apply()
        runCatching {
            KeyStore.getInstance(KEYSTORE).apply { load(null) }.deleteEntry(KEY_ALIAS)
        }
    }

    /**
     * Drops fingerprint unlock if the phone no longer has usable biometrics or
     * the key was invalidated by a fingerprint change. Called on every start.
     */
    fun reconcile(context: Context) {
        if (!isBiometricEnabled(context)) return
        if (!biometricsReady(context) || cipherForPrompt(context) == null) {
            disableBiometric(context)
        }
    }

    /**
     * A fresh cipher for the system prompt, or null if fingerprint unlock is
     * off or no longer valid. An invalidated key disables the option.
     */
    fun cipherForPrompt(context: Context): Cipher? {
        if (!isBiometricEnabled(context)) return null
        if (!biometricsReady(context)) {
            disableBiometric(context)
            return null
        }
        val prefs = prefs(context)
        val iv = prefs.getString(KEY_BIO_IV, null)?.let(::decode)
        if (iv == null || prefs.getString(KEY_BIO_BLOB, null) == null) {
            disableBiometric(context)
            return null
        }
        return runCatching {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, existingKey(), GCMParameterSpec(128, iv))
            cipher.updateAAD(AAD.toByteArray())
            cipher
        }.getOrElse {
            disableBiometric(context)
            null
        }
    }

    /** Shows the system fingerprint prompt and reports success. */
    fun authenticate(
        activity: ComponentActivity,
        onSuccess: () -> Unit,
        onFailure: (String) -> Unit,
        onCancel: () -> Unit,
    ) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
            onFailure("Fingerprint unlock requires Android 9 or newer")
            return
        }
        val cipher = cipherForPrompt(activity)
        if (cipher == null) {
            onFailure("Fingerprint unlock is unavailable")
            return
        }
        val executor = ContextCompat.getMainExecutor(activity)
        val builder = BiometricPrompt.Builder(activity)
            .setTitle("Unlock Mithaq")
            .setSubtitle("Use your fingerprint")
            .setNegativeButton("Use PIN", executor, DialogInterface.OnClickListener { _, _ -> onCancel() })
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            builder.setAllowedAuthenticators(
                android.hardware.biometrics.BiometricManager.Authenticators.BIOMETRIC_STRONG,
            )
        }
        val prompt = builder.build()
        runCatching {
            prompt.authenticate(
                BiometricPrompt.CryptoObject(cipher),
                CancellationSignal(),
                executor,
                object : BiometricPrompt.AuthenticationCallback() {
                    override fun onAuthenticationSucceeded(
                        result: BiometricPrompt.AuthenticationResult,
                    ) = onSuccess()

                    override fun onAuthenticationError(
                        errorCode: Int,
                        errString: CharSequence,
                    ) {
                        if (
                            errorCode == BIOMETRIC_ERROR_NEGATIVE_BUTTON ||
                            errorCode == BIOMETRIC_ERROR_USER_CANCELED ||
                            errorCode == BIOMETRIC_ERROR_CANCELED
                        ) {
                            onCancel()
                        } else {
                            onFailure(errString.toString())
                        }
                    }
                },
            )
        }.onFailure { onFailure(it.message ?: "Fingerprint unlock failed") }
    }

    private fun derive(pin: String, salt: ByteArray, iterations: Int): ByteArray {
        val spec = PBEKeySpec(pin.toCharArray(), salt, iterations, 256)
        return try {
            SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
                .generateSecret(spec)
                .encoded
        } finally {
            spec.clearPassword()
        }
    }

    private fun existingKey(): SecretKey? {
        val store = KeyStore.getInstance(KEYSTORE).apply { load(null) }
        return (store.getEntry(KEY_ALIAS, null) as? KeyStore.SecretKeyEntry)?.secretKey
    }

    private fun ensureKey(): SecretKey = existingKey() ?: createKey()

    private fun createKey(): SecretKey {
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE)
        val builder = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setUserAuthenticationRequired(true)
            .setInvalidatedByBiometricEnrollment(true)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            builder.setUserAuthenticationParameters(0, KeyProperties.AUTH_BIOMETRIC_STRONG)
        } else {
            @Suppress("DEPRECATION")
            builder.setUserAuthenticationValidityDurationSeconds(-1)
        }
        generator.init(builder.build())
        return generator.generateKey()
    }

    private fun encode(bytes: ByteArray): String =
        Base64.encodeToString(bytes, Base64.NO_WRAP)

    private fun decode(text: String): ByteArray =
        Base64.decode(text, Base64.NO_WRAP)
}

/**
 * Wraps the app content and shows the lock screen whenever a PIN is configured
 * and this process has not been unlocked since the app went to the background.
 * Because the unlocked flag lives only in memory, a fresh start always locks.
 */
@Composable
fun AppLockGate(activity: ComponentActivity, content: @Composable () -> Unit) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    LaunchedEffect(Unit) {
        AppLock.refresh(context)
        AppLock.reconcile(context)
    }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> {
                    AppLock.refresh(context)
                    AppLock.reconcile(context)
                }
                Lifecycle.Event.ON_STOP -> {
                    if (AppLock.isPinSet(context)) AppLock.lockSession()
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    if (AppLock.pinSet && !AppLock.sessionUnlocked) {
        AppLockScreen(
            activity = activity,
            onUnlocked = { AppLock.unlockSession() },
        )
    } else {
        content()
    }
}

/** Full-screen gate shown instead of the app while a PIN is configured. */
@Composable
fun AppLockScreen(activity: ComponentActivity, onUnlocked: () -> Unit) {
    val context = LocalContext.current
    var digits by remember { mutableStateOf("") }
    var error by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    val biometric = remember { AppLock.isBiometricEnabled(context) }

    LaunchedEffect(digits) {
        if (digits.length == 6) {
            if (AppLock.verifyPin(context, digits)) {
                onUnlocked()
            } else {
                error = true
                digits = ""
            }
        }
    }

    BackHandler(enabled = true) { }

    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .safeDrawingPadding()
                .padding(horizontal = 28.dp, vertical = 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Spacer(Modifier.weight(1f))
            BrandMark(size = 54.dp)
            Spacer(Modifier.height(18.dp))
            Text(
                "Mithaq is locked",
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.SemiBold,
            )
            Spacer(Modifier.height(6.dp))
            Text(
                "Enter your 6-digit PIN",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(26.dp))
            PinDots(filled = digits.length, error = error)
            Spacer(Modifier.height(10.dp))
            Text(
                when {
                    error -> "Wrong PIN. Try again."
                    message != null -> message!!
                    else -> ""
                },
                style = MaterialTheme.typography.bodySmall,
                color = if (error || message != null) {
                    MaterialTheme.colorScheme.error
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
            )
            Spacer(Modifier.weight(1f))
            if (biometric) {
                TextButton(
                    onClick = {
                        message = null
                        error = false
                        AppLock.authenticate(
                            activity = activity,
                            onSuccess = { onUnlocked() },
                            onFailure = { message = it },
                            onCancel = {},
                        )
                    },
                ) {
                    Text("Use fingerprint")
                }
                Spacer(Modifier.height(8.dp))
            }
            PinKeypad(
                onDigit = { digit ->
                    if (digits.length < 6) {
                        digits += digit
                        error = false
                        message = null
                    }
                },
                onBackspace = { digits = digits.dropLast(1) },
            )
        }
    }
}

@Composable
fun PinSetupDialog(
    requireCurrent: Boolean,
    onDismiss: () -> Unit,
    onDone: (String) -> Unit,
) {
    val context = LocalContext.current
    var stage by remember {
        mutableStateOf(if (requireCurrent) Stage.CURRENT else Stage.NEW)
    }
    var candidate by remember { mutableStateOf("") }
    var digits by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(digits) {
        if (digits.length != 6) return@LaunchedEffect
        val entered = digits
        digits = ""
        when (stage) {
            Stage.CURRENT -> {
                if (AppLock.verifyPin(context, entered)) {
                    stage = Stage.NEW
                    error = null
                } else {
                    error = "That PIN is not correct."
                }
            }
            Stage.NEW -> {
                candidate = entered
                stage = Stage.CONFIRM
                error = null
            }
            Stage.CONFIRM -> {
                if (candidate == entered) {
                    onDone(entered)
                } else {
                    candidate = ""
                    stage = Stage.NEW
                    error = "The PINs do not match. Try again."
                }
            }
        }
    }

    PinEntryDialog(
        title = when (stage) {
            Stage.CURRENT -> "Enter your current PIN"
            Stage.NEW -> "Choose a 6-digit PIN"
            Stage.CONFIRM -> "Confirm your PIN"
        },
        subtitle = when (stage) {
            Stage.CURRENT -> "Confirm it's you before changing the PIN."
            Stage.NEW -> "You will enter it whenever Mithaq is opened."
            Stage.CONFIRM -> "Enter the same six digits again."
        },
        digits = digits,
        error = error,
        onDigit = { digit ->
            digits += digit
            error = null
        },
        onBackspace = { digits = digits.dropLast(1) },
        onDismiss = onDismiss,
    )
}

/** Asks for the current PIN before a sensitive change such as turning it off. */
@Composable
fun PinVerifyDialog(
    title: String,
    subtitle: String,
    onDismiss: () -> Unit,
    onVerified: () -> Unit,
) {
    val context = LocalContext.current
    var digits by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(digits) {
        if (digits.length != 6) return@LaunchedEffect
        val entered = digits
        digits = ""
        if (AppLock.verifyPin(context, entered)) {
            onVerified()
        } else {
            error = "That PIN is not correct."
        }
    }

    PinEntryDialog(
        title = title,
        subtitle = subtitle,
        digits = digits,
        error = error,
        onDigit = { digit ->
            digits += digit
            error = null
        },
        onBackspace = { digits = digits.dropLast(1) },
        onDismiss = onDismiss,
    )
}

@Composable
private fun PinEntryDialog(
    title: String,
    subtitle: String,
    digits: String,
    error: String?,
    onDigit: (Char) -> Unit,
    onBackspace: () -> Unit,
    onDismiss: () -> Unit,
) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .safeDrawingPadding()
                    .padding(horizontal = 28.dp, vertical = 20.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Spacer(Modifier.weight(1f))
                Text(
                    title,
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.SemiBold,
                    textAlign = TextAlign.Center,
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    subtitle,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
                Spacer(Modifier.height(26.dp))
                PinDots(filled = digits.length, error = error != null)
                Spacer(Modifier.height(10.dp))
                Text(
                    error ?: "",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    textAlign = TextAlign.Center,
                )
                Spacer(Modifier.weight(1f))
                PinKeypad(
                    onDigit = { digit ->
                        if (digits.length < 6) onDigit(digit)
                    },
                    onBackspace = onBackspace,
                )
                TextButton(onClick = onDismiss) { Text("Cancel") }
            }
        }
    }
}

private enum class Stage { CURRENT, NEW, CONFIRM }

@Composable
private fun PinDots(filled: Int, error: Boolean) {
    Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        repeat(6) { index ->
            val active = index < filled
            Box(
                Modifier
                    .size(14.dp)
                    .background(
                        color = when {
                            error -> MaterialTheme.colorScheme.error
                            active -> MaterialTheme.colorScheme.primary
                            else -> MaterialTheme.colorScheme.outlineVariant
                        },
                        shape = CircleShape,
                    ),
            )
        }
    }
}

@Composable
private fun PinKeypad(onDigit: (Char) -> Unit, onBackspace: () -> Unit) {
    val keys = listOf(
        listOf('1', '2', '3'),
        listOf('4', '5', '6'),
        listOf('7', '8', '9'),
    )
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        keys.forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                row.forEach { digit -> KeypadKey(digit.toString()) { onDigit(digit) } }
            }
            Spacer(Modifier.height(10.dp))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(18.dp)) {
            Spacer(Modifier.size(72.dp))
            KeypadKey("0") { onDigit('0') }
            KeypadKey("⌫", enabled = true, onClick = onBackspace)
        }
    }
}

@Composable
private fun KeypadKey(
    label: String,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .size(72.dp)
            .background(
                MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                CircleShape,
            )
            .noRippleClickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            fontSize = if (label == "⌫") 20.sp else 26.sp,
            fontWeight = FontWeight.Medium,
            color = MaterialTheme.colorScheme.onSurface,
        )
    }
}
