package com.iamfaizankhalid.mithaq

import android.app.Activity
import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.content.ClipData
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.util.Log
import androidx.core.content.FileProvider
import com.iamfaizankhalid.mithaq.core.logging.AppLogStore
import com.iamfaizankhalid.mithaq.service.MithaqNotifier
import com.iamfaizankhalid.mithaq.service.UpdateCheckJobService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.lang.ref.WeakReference
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.coroutineContext

/**
 * Checks the public GitHub release feed for Mithaq updates.
 *
 * When auto-download is enabled, a newer release's APK for this device ABI
 * (or its universal/legacy APK) is saved
 * in the app cache and the prompt offers Android's package-installer
 * confirmation. Mithaq never installs an APK silently. Without a usable
 * download, "Install" opens the GitHub release page, "Later" hides the prompt
 * for a few hours, and "Skip this version" suppresses that release until a
 * newer one appears. Downloaded APKs are deleted when installed, skipped, or
 * superseded by a newer release.
 */
internal object UpdateManager {
    enum class UpdatePhase {
        IDLE,
        CHECKING,
        UP_TO_DATE,
        AVAILABLE,
        NO_RELEASE,
        ERROR,
    }

    data class UpdateUiState(
        val phase: UpdatePhase = UpdatePhase.IDLE,
        val message: String = "",
        val availableVersion: String? = null,
        val releaseUrl: String? = null,
        val releaseNotes: String = "",
        val downloadedVersion: String? = null,
        val downloadInProgress: Boolean = false,
        val showPrompt: Boolean = false,
        val lastCheckedAt: Long? = null,
    )

    enum class AutoUpdateFrequency(
        val key: String,
        val title: String,
        val subtitle: String,
        val intervalMs: Long?,
    ) {
        HOURLY(
            "hourly",
            "Hourly",
            "Checks GitHub hourly and when Mithaq opens",
            60 * 60 * 1000L,
        ),
        DAILY(
            "daily",
            "Daily",
            "Checks GitHub daily and when Mithaq opens",
            24 * 60 * 60 * 1000L,
        ),
        WEEKLY(
            "weekly",
            "Weekly",
            "Checks GitHub weekly and when Mithaq opens",
            7 * 24 * 60 * 60 * 1000L,
        ),
        OFF(
            "off",
            "Off",
            "Never check GitHub automatically",
            null,
        );

        companion object {
            fun fromKey(key: String?): AutoUpdateFrequency =
                entries.firstOrNull { it.key == key } ?: HOURLY
        }
    }

    private const val PREFS = "mithaq_updates"
    private const val KEY_AUTO_UPDATE_FREQUENCY = "auto_update_frequency"
    private const val KEY_LEGACY_AUTO_UPDATE = "auto_update_enabled"
    private const val KEY_AUTO_DOWNLOAD_UPDATES = "auto_download_updates"
    private const val KEY_LAST_PHASE = "last_phase"
    private const val KEY_LAST_MESSAGE = "last_message"
    private const val KEY_LAST_CHECKED_AT = "last_checked_at"
    private const val KEY_AVAILABLE_VERSION = "available_version"
    private const val KEY_AVAILABLE_TAG = "available_tag"
    private const val KEY_RELEASE_URL = "release_url"
    private const val KEY_RELEASE_NOTES = "release_notes"
    private const val KEY_APK_URL = "apk_url"
    private const val KEY_DOWNLOADED_VERSION = "downloaded_apk_version"
    private const val KEY_SKIPPED_VERSION = "skipped_version"
    private const val KEY_SNOOZED_VERSION = "snoozed_version"
    private const val KEY_SNOOZE_UNTIL = "snooze_until"
    private const val KEY_NOTIFIED_VERSION = "notified_version"
    private const val KEY_NOTIFIED_DOWNLOADED = "notified_downloaded"
    private const val DEBUG_KEY_VERSION = "debug_emulated_version"
    private const val DEBUG_KEY_URL = "debug_emulated_url"
    private const val DEBUG_KEY_APK_URL = "debug_emulated_apk_url"
    private const val DEBUG_KEY_NOTES = "debug_emulated_notes"

    // Keys/files from the old forced-install updater; cleaned up on startup.
    private const val LEGACY_KEY_DOWNLOADED_VERSION = "downloaded_version"
    private const val LEGACY_KEY_DOWNLOADED_ASSET = "downloaded_asset"
    private const val LEGACY_KEY_INSTALL_ATTEMPT_VERSION = "install_attempt_version"
    private const val LEGACY_PHASE_READY = "READY"
    private const val LEGACY_UPDATE_DIR = "updates"

    const val JOB_ID = 9001
    const val EXTRA_DEBUG_EMULATE_VERSION =
        "com.iamfaizankhalid.mithaq.debug.EMULATE_UPDATE_VERSION"
    const val EXTRA_DEBUG_EMULATE_URL =
        "com.iamfaizankhalid.mithaq.debug.EMULATE_UPDATE_URL"
    const val EXTRA_DEBUG_EMULATE_APK_URL =
        "com.iamfaizankhalid.mithaq.debug.EMULATE_UPDATE_APK_URL"
    const val EXTRA_DEBUG_EMULATE_NOTES =
        "com.iamfaizankhalid.mithaq.debug.EMULATE_UPDATE_NOTES"
    // Old install-reminder job; kept so upgrades can cancel it.
    private const val LEGACY_REMINDER_JOB_ID = 9002
    private const val SNOOZE_INTERVAL_MS = 4 * 60 * 60 * 1000L
    private const val CONNECT_TIMEOUT_MS = 15_000
    private const val READ_TIMEOUT_MS = 30_000
    private const val UPDATE_DOWNLOAD_DIR = "update-downloads"
    private const val UPDATE_APK_NAME = "app-release.apk"
    private const val UPDATE_TEMP_SUFFIX = ".part"
    private const val MAX_APK_BYTES = 200L * 1024 * 1024
    private const val MIME_APK = "application/vnd.android.package-archive"

    private enum class DownloadResult {
        SUCCESS,
        FAILED,
        CANCELLED,
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val checkMutex = Mutex()
    private val _state = MutableStateFlow(UpdateUiState())
    val state: StateFlow<UpdateUiState> = _state.asStateFlow()
    private val downloadLock = Any()
    private val downloadGeneration = AtomicLong(0L)

    @Volatile
    private var initialized = false

    @Volatile
    private var failedDownloadVersion: String? = null

    @Volatile
    private var foregroundActivity: WeakReference<Activity>? = null

    private sealed interface Lookup {
        data class Found(val release: UpdateRelease) : Lookup
        data object NoRelease : Lookup
        data class Failure(val message: String) : Lookup
    }

    private sealed interface CheckOutcome {
        data class UpToDate(val version: String) : CheckOutcome
        data object NoRelease : CheckOutcome
        data class Available(val release: UpdateRelease) : CheckOutcome
        data class Failure(val message: String) : CheckOutcome
    }

    @Synchronized
    fun initialize(context: Context) {
        if (initialized) return
        val app = context.applicationContext
        initialized = true
        cleanupLegacyDownload(app)
        if (updatesDisabledForBuild(app)) {
            deleteDownloadedApk(app)
            cancelUpdateJobs(app)
            _state.value = UpdateUiState(message = "Updates are disabled in debug builds")
            return
        }
        migrateAutoUpdatePreference(prefs(app))
        cancelReminder(app)
        ensureScheduled(app)
        _state.value = restoredState(app)
    }

    private fun cancelUpdateJobs(context: Context) {
        val scheduler = context.applicationContext
            .getSystemService(JobScheduler::class.java) ?: return
        runCatching { scheduler.cancel(JOB_ID) }
        runCatching { scheduler.cancel(LEGACY_REMINDER_JOB_ID) }
    }

    private fun requireApp(context: Context): Context {
        val app = context.applicationContext
        if (!initialized) initialize(app)
        return app
    }

    private fun migrateAutoUpdatePreference(prefs: android.content.SharedPreferences) {
        if (prefs.contains(KEY_AUTO_UPDATE_FREQUENCY)) return
        val enabled = prefs.getBoolean(KEY_LEGACY_AUTO_UPDATE, true)
        prefs.edit()
            .putString(
                KEY_AUTO_UPDATE_FREQUENCY,
                if (enabled) AutoUpdateFrequency.HOURLY.key else AutoUpdateFrequency.OFF.key,
            )
            .remove(KEY_LEGACY_AUTO_UPDATE)
            .apply()
    }

    fun autoUpdateFrequency(context: Context): AutoUpdateFrequency {
        val prefs = context.applicationContext
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (!prefs.contains(KEY_AUTO_UPDATE_FREQUENCY)) {
            migrateAutoUpdatePreference(prefs)
        }
        return AutoUpdateFrequency.fromKey(prefs.getString(KEY_AUTO_UPDATE_FREQUENCY, null))
    }

    fun setAutoUpdateFrequency(context: Context, frequency: AutoUpdateFrequency) {
        val app = context.applicationContext
        prefs(app).edit()
            .putString(KEY_AUTO_UPDATE_FREQUENCY, frequency.key)
            .remove(KEY_LEGACY_AUTO_UPDATE)
            .apply()
        ensureScheduled(app, forceReschedule = true)
        if (frequency == AutoUpdateFrequency.OFF) {
            cancelActiveDownload()
            _state.value = _state.value.copy(downloadInProgress = false)
        } else if (autoDownloadUpdates(app)) {
            failedDownloadVersion = null
            scheduleDownloadAndPresent(app)
        }
        log(app, "update: automatic check frequency set to ${frequency.title.lowercase()}")
    }

    /** True unless the user explicitly turned auto-download off; on by default. */
    fun autoDownloadUpdates(context: Context): Boolean =
        prefs(context.applicationContext).getBoolean(KEY_AUTO_DOWNLOAD_UPDATES, true)

    fun setAutoDownloadUpdates(context: Context, enabled: Boolean) {
        val app = context.applicationContext
        prefs(app).edit()
            .putBoolean(KEY_AUTO_DOWNLOAD_UPDATES, enabled)
            .apply()
        if (!enabled) {
            cancelActiveDownload()
            _state.value = _state.value.copy(downloadInProgress = false)
        } else {
            failedDownloadVersion = null
            scheduleDownloadAndPresent(app)
        }
        log(app, "update: automatic APK download ${if (enabled) "enabled" else "disabled"}")
    }

    private fun shouldAutoDownload(app: Context): Boolean =
        UpdatePolicy.shouldAutoDownload(
            autoDownloadEnabled = autoDownloadUpdates(app),
            autoUpdateEnabled = autoUpdateFrequency(app) != AutoUpdateFrequency.OFF,
        )

    private fun scheduleDownloadAndPresent(app: Context) {
        if (updatesDisabledForBuild(app)) return
        scope.launch {
            checkMutex.withLock {
                if (updatesDisabledForBuild(app)) return@withLock
                val release = currentAvailableRelease(app) ?: return@withLock
                if (_state.value.phase != UpdatePhase.AVAILABLE) return@withLock
                maybeAutoDownload(app, release, retryFailed = true)
                presentAvailable(app, allowNotification = true)
            }
        }
    }

    fun ensureScheduled(context: Context, forceReschedule: Boolean = false) {
        val app = context.applicationContext
        val scheduler = app.getSystemService(JobScheduler::class.java) ?: return
        val frequency = autoUpdateFrequency(app)
        val intervalMs = frequency.intervalMs
        if (intervalMs == null) {
            runCatching { scheduler.cancel(JOB_ID) }
            return
        }
        val pending = scheduler.getPendingJob(JOB_ID)
        if (!forceReschedule && pending != null && pending.intervalMillis == intervalMs) return
        runCatching { scheduler.cancel(JOB_ID) }
        val component = ComponentName(app, UpdateCheckJobService::class.java)
        val job = JobInfo.Builder(JOB_ID, component)
            .setPeriodic(intervalMs)
            .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
            .setPersisted(true)
            .build()
        runCatching { scheduler.schedule(job) }
            .onFailure {
                log(app, "update: could not schedule ${frequency.title.lowercase()} checks: ${it.message}")
            }
    }

    private fun cancelReminder(context: Context) {
        val app = context.applicationContext
        val scheduler = app.getSystemService(JobScheduler::class.java) ?: return
        runCatching { scheduler.cancel(LEGACY_REMINDER_JOB_ID) }
    }

    /** Entry point for the persisted scheduled check JobScheduler job. */
    suspend fun runPeriodicCheck(context: Context) {
        val app = requireApp(context)
        if (updatesDisabledForBuild(app)) return
        if (autoUpdateFrequency(app) == AutoUpdateFrequency.OFF) {
            log(app, "update: automatic checks are off")
            return
        }
        checkMutex.withLock {
            if (autoUpdateFrequency(app) == AutoUpdateFrequency.OFF) return
            val outcome = checkAndFetch(app)
            handleOutcome(
                app = app,
                outcome = outcome,
                allowNotification = true,
                retryFailedDownload = true,
            )
        }
    }

    /** User tapped "Check for updates now". */
    fun checkNow(context: Context) {
        val app = requireApp(context)
        if (updatesDisabledForBuild(app)) return
        if (_state.value.phase == UpdatePhase.CHECKING) return
        _state.value = _state.value.copy(
            phase = UpdatePhase.CHECKING,
            message = "Checking GitHub for a new release…",
            showPrompt = false,
        )
        scope.launch {
            checkMutex.withLock {
                val outcome = checkAndFetch(app)
                handleOutcome(
                    app = app,
                    outcome = outcome,
                    allowNotification = true,
                    retryFailedDownload = true,
                )
            }
        }
    }

    fun onActivityResumed(activity: Activity) {
        foregroundActivity = WeakReference(activity)
        val app = activity.applicationContext
        if (updatesDisabledForBuild(app)) return
        presentAvailable(app, allowNotification = false)
        if (_state.value.showPrompt) return
        scope.launch {
            checkMutex.withLock {
                if (updatesDisabledForBuild(app)) return@withLock
                if (_state.value.showPrompt) return@withLock
                val checkDue = !shouldSkipOpenCheck(app)
                val downloadNeeded = needsAutoDownloadNow(app)
                if (!checkDue && !downloadNeeded) return@withLock
                if (checkDue) {
                    val outcome = checkAndFetch(app)
                    handleOutcome(
                        app = app,
                        outcome = outcome,
                        allowNotification = true,
                        retryFailedDownload = true,
                    )
                } else {
                    val release = currentAvailableRelease(app) ?: return@withLock
                    maybeAutoDownload(app, release, retryFailed = true)
                    presentAvailable(app, allowNotification = true)
                }
            }
        }
    }

    fun onActivityPaused(activity: Activity) {
        if (foregroundActivity?.get() === activity) {
            foregroundActivity = null
            val current = _state.value
            if (current.showPrompt) {
                _state.value = current.copy(showPrompt = false)
            }
        }
    }

    /**
     * Opens Android's package-installer confirmation when the APK is
     * downloaded; otherwise opens the GitHub release page in the browser.
     */
    fun install(context: Context) {
        val app = context.applicationContext
        val current = _state.value
        val version = current.availableVersion ?: return
        if (current.phase != UpdatePhase.AVAILABLE) return
        if (isDownloaded(app, version)) {
            val openedInstaller = openPackageInstaller(context)
            if (openedInstaller) {
                snooze(app, version)
                _state.value = _state.value.copy(
                    message = availableMessage(prefs(app), version),
                    showPrompt = false,
                )
                MithaqNotifier.cancelUpdate(app)
                log(app, "update: opened package installer for $version")
                return
            }
            log(app, "update: could not open package installer for $version")
        }
        val url = current.releaseUrl ?: UpdatePolicy.releasePageUrl(null, version)
        val opened = runCatching {
            context.startActivity(
                Intent(Intent.ACTION_VIEW, Uri.parse(url))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }.isSuccess
        if (!opened) {
            log(app, "update: could not open release page")
            return
        }
        // The browser is handling the install now. If the user comes back
        // without updating, remind them again after the same snooze period
        // instead of reopening the popup immediately.
        snooze(app, version)
        _state.value = _state.value.copy(
            message = availableMessage(prefs(app), version),
            showPrompt = false,
        )
        MithaqNotifier.cancelUpdate(app)
        log(app, "update: opened release page for $version")
    }

    /** Dismisses the popup for now and asks again after a few hours. */
    fun later(context: Context) {
        val app = context.applicationContext
        val version = _state.value.availableVersion ?: return
        snooze(app, version)
        _state.value = _state.value.copy(
            message = availableMessage(prefs(app), version),
            showPrompt = false,
        )
        MithaqNotifier.cancelUpdate(app)
        log(app, "update: postponed $version for ${SNOOZE_INTERVAL_MS / 3_600_000} hours")
    }

    /** Never prompts or notifies for [version] again; a newer release still can. */
    fun skipVersion(context: Context) {
        val app = context.applicationContext
        val version = _state.value.availableVersion ?: return
        deleteDownloadedApk(app)
        prefs(app).edit()
            .putString(KEY_SKIPPED_VERSION, version)
            .remove(KEY_SNOOZED_VERSION)
            .remove(KEY_SNOOZE_UNTIL)
            .remove(KEY_NOTIFIED_VERSION)
            .remove(KEY_NOTIFIED_DOWNLOADED)
            .apply()
        _state.value = _state.value.copy(
            message = availableMessage(prefs(app), version),
            downloadedVersion = null,
            downloadInProgress = false,
            showPrompt = false,
        )
        MithaqNotifier.cancelUpdate(app)
        log(app, "update: skipped $version")
    }

    private fun snooze(app: Context, version: String) {
        prefs(app).edit()
            .putString(KEY_SNOOZED_VERSION, version)
            .putLong(KEY_SNOOZE_UNTIL, System.currentTimeMillis() + SNOOZE_INTERVAL_MS)
            .remove(KEY_NOTIFIED_VERSION)
            .remove(KEY_NOTIFIED_DOWNLOADED)
            .apply()
    }

    private fun shouldSkipOpenCheck(app: Context): Boolean {
        if (updatesDisabledForBuild(app)) return true
        val intervalMs = autoUpdateFrequency(app).intervalMs ?: return true
        if (_state.value.phase == UpdatePhase.CHECKING) return true
        val last = prefs(app).getLong(KEY_LAST_CHECKED_AT, 0L)
        return last > 0L && System.currentTimeMillis() - last < intervalMs
    }

    private suspend fun checkAndFetch(app: Context): CheckOutcome {
        setTransient(app, UpdatePhase.CHECKING, "Checking GitHub for a new release…")
        log(app, "update: checking ${UpdatePolicy.LATEST_RELEASE_URL}")
        return when (val lookup = fetchLatestRelease(app)) {
            Lookup.NoRelease -> {
                log(app, "update: no published release yet")
                CheckOutcome.NoRelease
            }
            is Lookup.Failure -> {
                log(app, "update: check failed: ${lookup.message}")
                CheckOutcome.Failure(lookup.message)
            }
            is Lookup.Found -> {
                val current = BuildConfig.VERSION_NAME
                if (!UpdatePolicy.isNewer(lookup.release.version, current)) {
                    log(
                        app,
                        "update: Mithaq $current is up to date (latest ${lookup.release.version})",
                    )
                    CheckOutcome.UpToDate(current)
                } else {
                    CheckOutcome.Available(lookup.release)
                }
            }
        }
    }

    private suspend fun handleOutcome(
        app: Context,
        outcome: CheckOutcome,
        allowNotification: Boolean,
        retryFailedDownload: Boolean,
    ) {
        applyOutcome(app, outcome)
        if (_state.value.phase == UpdatePhase.AVAILABLE) {
            val release = currentAvailableRelease(app)
            if (release != null) {
                maybeAutoDownload(app, release, retryFailed = retryFailedDownload)
            }
        }
        presentAvailable(app, allowNotification)
    }

    private fun applyOutcome(app: Context, outcome: CheckOutcome) {
        val now = System.currentTimeMillis()
        when (outcome) {
            is CheckOutcome.UpToDate -> {
                clearVersionState(app)
                setTerminal(
                    app = app,
                    phase = UpdatePhase.UP_TO_DATE,
                    message = "Mithaq ${outcome.version} is up to date",
                    checkedAt = now,
                )
            }
            CheckOutcome.NoRelease -> {
                if (!keepAvailableState(app, now)) {
                    setTerminal(
                        app = app,
                        phase = UpdatePhase.NO_RELEASE,
                        message = "No published releases yet",
                        checkedAt = now,
                    )
                }
            }
            is CheckOutcome.Failure -> {
                if (!keepAvailableState(app, now)) {
                    setTerminal(
                        app = app,
                        phase = UpdatePhase.ERROR,
                        message = "Could not check for updates: ${outcome.message}",
                        checkedAt = now,
                    )
                }
            }
            is CheckOutcome.Available -> {
                val prefs = prefs(app)
                val previous = prefs.getString(KEY_AVAILABLE_VERSION, null)
                if (previous != null &&
                    !UpdatePolicy.sameVersion(previous, outcome.release.version)
                ) {
                    // A newer release starts a fresh prompt/notification cycle.
                    failedDownloadVersion = null
                    prefs.edit()
                        .remove(KEY_SNOOZED_VERSION)
                        .remove(KEY_SNOOZE_UNTIL)
                        .remove(KEY_NOTIFIED_VERSION)
                        .remove(KEY_NOTIFIED_DOWNLOADED)
                        .apply()
                }
                cleanupDownloadedFor(app, outcome.release.version)
                setAvailable(app, outcome.release, now)
            }
        }
    }

    private fun clearVersionState(app: Context) {
        deleteDownloadedApk(app)
        failedDownloadVersion = null
        prefs(app).edit()
            .remove(KEY_AVAILABLE_VERSION)
            .remove(KEY_AVAILABLE_TAG)
            .remove(KEY_RELEASE_URL)
            .remove(KEY_RELEASE_NOTES)
            .remove(KEY_APK_URL)
            .remove(KEY_SKIPPED_VERSION)
            .remove(KEY_SNOOZED_VERSION)
            .remove(KEY_SNOOZE_UNTIL)
            .remove(KEY_NOTIFIED_VERSION)
            .remove(KEY_NOTIFIED_DOWNLOADED)
            .remove(KEY_LAST_PHASE)
            .remove(KEY_LAST_MESSAGE)
            .apply()
        MithaqNotifier.cancelUpdate(app)
    }

    private fun setAvailable(app: Context, release: UpdateRelease, checkedAt: Long) {
        val prefs = prefs(app)
        val message = availableMessage(prefs, release.version, checkedAt)
        prefs.edit()
            .putString(KEY_LAST_PHASE, UpdatePhase.AVAILABLE.name)
            .putString(KEY_LAST_MESSAGE, message)
            .putLong(KEY_LAST_CHECKED_AT, checkedAt)
            .putString(KEY_AVAILABLE_VERSION, release.version)
            .putString(KEY_AVAILABLE_TAG, release.tagName)
            .putString(KEY_RELEASE_URL, release.releaseUrl)
            .putString(KEY_RELEASE_NOTES, release.releaseNotes)
            .putString(KEY_APK_URL, release.apkUrl)
            .apply()
        _state.value = UpdateUiState(
            phase = UpdatePhase.AVAILABLE,
            message = message,
            availableVersion = release.version,
            releaseUrl = release.releaseUrl,
            releaseNotes = release.releaseNotes,
            downloadedVersion = downloadedVersion(app, release.version),
            showPrompt = false,
            lastCheckedAt = checkedAt,
        )
    }

    private fun keepAvailableState(app: Context, checkedAt: Long): Boolean {
        val prefs = prefs(app)
        val version = prefs.getString(KEY_AVAILABLE_VERSION, null) ?: return false
        if (!UpdatePolicy.isNewer(version, BuildConfig.VERSION_NAME)) {
            clearVersionState(app)
            return false
        }
        val release = releaseFromPrefs(prefs, version)
        cleanupDownloadedFor(app, version)
        val message = availableMessage(prefs, version, checkedAt)
        prefs.edit()
            .putString(KEY_LAST_PHASE, UpdatePhase.AVAILABLE.name)
            .putString(KEY_LAST_MESSAGE, message)
            .putLong(KEY_LAST_CHECKED_AT, checkedAt)
            .putString(KEY_AVAILABLE_TAG, release.tagName)
            .putString(KEY_RELEASE_URL, release.releaseUrl)
            .putString(KEY_RELEASE_NOTES, release.releaseNotes)
            .putString(KEY_APK_URL, release.apkUrl)
            .apply()
        _state.value = UpdateUiState(
            phase = UpdatePhase.AVAILABLE,
            message = message,
            availableVersion = version,
            releaseUrl = release.releaseUrl,
            releaseNotes = release.releaseNotes,
            downloadedVersion = downloadedVersion(app, version),
            showPrompt = false,
            lastCheckedAt = checkedAt,
        )
        return true
    }

    private fun availableMessage(
        prefs: android.content.SharedPreferences,
        version: String,
        now: Long = System.currentTimeMillis(),
    ): String {
        val skipped = prefs.getString(KEY_SKIPPED_VERSION, null)
        val snoozed = prefs.getString(KEY_SNOOZED_VERSION, null)
        val snoozeUntil = prefs.getLong(KEY_SNOOZE_UNTIL, 0L)
        return when {
            UpdatePolicy.isSkipped(version, skipped) -> "Mithaq $version was skipped"
            UpdatePolicy.isSnoozed(version, snoozed, snoozeUntil, now) ->
                "Mithaq $version is available · Later"
            else -> "Mithaq $version is available"
        }
    }

    private fun releaseFromPrefs(
        prefs: android.content.SharedPreferences,
        version: String,
    ): UpdateRelease {
        val tag = prefs.getString(KEY_AVAILABLE_TAG, null)?.takeIf { it.isNotBlank() }
            ?: "v$version"
        val releaseUrl = UpdatePolicy.releasePageUrl(
            prefs.getString(KEY_RELEASE_URL, null),
            tag,
        )
        val storedApkUrl = prefs.getString(KEY_APK_URL, null)
        val loopback = BuildConfig.DEBUG && storedApkUrl != null &&
            runCatching { URL(storedApkUrl) }.getOrNull()
                ?.let { isLoopbackUrl(it) } == true
        val apkUrl = if (loopback) {
            storedApkUrl.orEmpty()
        } else {
            UpdatePolicy.apkDownloadUrl(storedApkUrl, tag)
        }
        val releaseNotes = UpdatePolicy.releaseNotes(
            prefs.getString(KEY_RELEASE_NOTES, null),
        )
        return UpdateRelease(
            tagName = tag,
            version = version,
            releaseUrl = releaseUrl,
            apkUrl = apkUrl,
            releaseNotes = releaseNotes,
        )
    }

    private fun currentAvailableRelease(app: Context): UpdateRelease? {
        val prefs = prefs(app)
        val version = prefs.getString(KEY_AVAILABLE_VERSION, null) ?: return null
        if (!UpdatePolicy.isNewer(version, BuildConfig.VERSION_NAME)) return null
        return releaseFromPrefs(prefs, version)
    }

    private fun needsAutoDownloadNow(app: Context): Boolean {
        val current = _state.value
        val version = current.availableVersion ?: return false
        if (current.phase != UpdatePhase.AVAILABLE) return false
        if (!shouldAutoDownload(app)) return false
        val skipped = prefs(app).getString(KEY_SKIPPED_VERSION, null)
        if (UpdatePolicy.isSkipped(version, skipped)) return false
        if (isDownloaded(app, version)) return false
        if (UpdatePolicy.sameVersion(failedDownloadVersion, version)) return false
        return true
    }

    @Synchronized
    private fun presentAvailable(app: Context, allowNotification: Boolean) {
        val current = _state.value
        val version = current.availableVersion
        if (current.phase != UpdatePhase.AVAILABLE || version == null) {
            if (current.showPrompt) _state.value = current.copy(showPrompt = false)
            // Keep an existing notification while a check is still running;
            // the outcome will either replace it or clear it.
            if (current.phase != UpdatePhase.CHECKING) MithaqNotifier.cancelUpdate(app)
            return
        }
        val prefs = prefs(app)
        val now = System.currentTimeMillis()
        val skipped = prefs.getString(KEY_SKIPPED_VERSION, null)
        val snoozed = prefs.getString(KEY_SNOOZED_VERSION, null)
        val snoozeUntil = prefs.getLong(KEY_SNOOZE_UNTIL, 0L)
        val downloaded = downloadedVersion(app, version)
        val isSkipped = UpdatePolicy.isSkipped(version, skipped)
        val eligible = !isSkipped &&
            !UpdatePolicy.isSnoozed(version, snoozed, snoozeUntil, now)
        val waitingForDownload = shouldAutoDownload(app) &&
            downloaded == null &&
            !isSkipped &&
            !UpdatePolicy.sameVersion(failedDownloadVersion, version)
        val message = availableMessage(prefs, version, now)
        if (eligible && !waitingForDownload && foregroundActivity?.get() != null) {
            // The user is looking at Mithaq now; show the in-app popup and do
            // not also post a notification.
            _state.value = current.copy(
                message = message,
                downloadedVersion = downloaded,
                showPrompt = true,
            )
            prefs.edit()
                .putString(KEY_NOTIFIED_VERSION, version)
                .putBoolean(KEY_NOTIFIED_DOWNLOADED, downloaded != null)
                .apply()
            MithaqNotifier.cancelUpdate(app)
        } else {
            _state.value = current.copy(
                message = message,
                downloadedVersion = downloaded,
                showPrompt = false,
            )
            if (!eligible || waitingForDownload) {
                MithaqNotifier.cancelUpdate(app)
            } else if (allowNotification) {
                notifyOnceIfNeeded(app, version, downloaded != null)
            }
        }
    }

    private fun notifyOnceIfNeeded(app: Context, version: String, downloaded: Boolean) {
        val prefs = prefs(app)
        val notified = prefs.getString(KEY_NOTIFIED_VERSION, null)
        val notifiedDownloaded = prefs.getBoolean(KEY_NOTIFIED_DOWNLOADED, false)
        if (notified != null &&
            UpdatePolicy.sameVersion(notified, version) &&
            notifiedDownloaded == downloaded
        ) {
            return
        }
        if (MithaqNotifier.notifyUpdateAvailable(app, version, downloaded)) {
            prefs.edit()
                .putString(KEY_NOTIFIED_VERSION, version)
                .putBoolean(KEY_NOTIFIED_DOWNLOADED, downloaded)
                .apply()
            log(
                app,
                if (downloaded) {
                    "update: notified user that $version is ready to install"
                } else {
                    "update: notified user once about $version"
                },
            )
        }
    }

    private suspend fun maybeAutoDownload(
        app: Context,
        release: UpdateRelease,
        retryFailed: Boolean,
    ): Boolean {
        val version = release.version
        val prefs = prefs(app)
        val skipped = prefs.getString(KEY_SKIPPED_VERSION, null)
        if (!shouldAutoDownload(app) || UpdatePolicy.isSkipped(version, skipped)) {
            return false
        }
        if (!UpdatePolicy.isNewer(version, BuildConfig.VERSION_NAME)) return false
        if (isDownloaded(app, version)) {
            _state.value = _state.value.copy(downloadedVersion = version)
            return true
        }
        if (!retryFailed && UpdatePolicy.sameVersion(failedDownloadVersion, version)) {
            return false
        }
        // Remove any older/stale APK before attempting the newer release.
        deleteDownloadedApk(app)
        failedDownloadVersion = null
        val generation = downloadGeneration.incrementAndGet()
        _state.value = _state.value.copy(
            downloadedVersion = null,
            downloadInProgress = true,
            showPrompt = false,
            message = "Downloading Mithaq $version…",
        )
        log(app, "update: downloading ${release.apkUrl}")
        val result = try {
            downloadApk(app, release, generation)
        } finally {
            _state.value = _state.value.copy(downloadInProgress = false)
        }
        return when (result) {
            DownloadResult.SUCCESS -> {
                failedDownloadVersion = null
                val downloaded = downloadedVersion(app, version)
                _state.value = _state.value.copy(downloadedVersion = downloaded)
                log(app, "update: downloaded $version")
                true
            }
            DownloadResult.FAILED -> {
                if (generation == downloadGeneration.get()) {
                    failedDownloadVersion = version
                }
                log(app, "update: download failed for $version")
                false
            }
            DownloadResult.CANCELLED -> {
                log(app, "update: download cancelled for $version")
                false
            }
        }
    }

    private suspend fun downloadApk(
        app: Context,
        release: UpdateRelease,
        generation: Long,
    ): DownloadResult {
        val url = runCatching { URL(release.apkUrl) }.getOrNull()
        val isGitHubUrl = url != null &&
            url.protocol.equals("https", ignoreCase = true) &&
            url.host.equals("github.com", ignoreCase = true)
        if (url == null || (!isGitHubUrl && !isDebugLoopbackUrl(app, url))) {
            log(app, "update: refusing invalid APK URL")
            return DownloadResult.FAILED
        }
        val dir = updateDir(app)
        if (!dir.exists() && !dir.mkdirs()) {
            log(app, "update: could not create download directory")
            return DownloadResult.FAILED
        }
        val temp = tempFile(app)
        val target = updateFile(app)
        var connection: HttpURLConnection? = null
        var input: java.io.InputStream? = null
        var output: java.io.OutputStream? = null
        var committed = false
        try {
            connection = (url.openConnection() as? HttpURLConnection)
                ?: return DownloadResult.FAILED
            connection.requestMethod = "GET"
            connection.connectTimeout = CONNECT_TIMEOUT_MS
            connection.readTimeout = READ_TIMEOUT_MS
            connection.instanceFollowRedirects = true
            connection.setRequestProperty("Accept", "application/octet-stream")
            connection.setRequestProperty(
                "User-Agent",
                "Mithaq/${BuildConfig.VERSION_NAME} (Android ${Build.VERSION.SDK_INT})",
            )
            val code = connection.responseCode
            if (code !in 200..299) {
                log(app, "update: APK download returned HTTP $code")
                return DownloadResult.FAILED
            }
            val contentLength = connection.contentLengthLong
            if (contentLength > MAX_APK_BYTES) {
                log(app, "update: APK download is too large")
                return DownloadResult.FAILED
            }
            val source = connection.inputStream.buffered()
            input = source
            val sink = FileOutputStream(temp).buffered()
            output = sink
            val buffer = ByteArray(64 * 1024)
            var total = 0L
            while (true) {
                coroutineContext.ensureActive()
                if (generation != downloadGeneration.get() || !shouldAutoDownload(app)) {
                    return DownloadResult.CANCELLED
                }
                val read = source.read(buffer)
                if (read < 0) break
                total += read
                if (total > MAX_APK_BYTES) {
                    log(app, "update: APK download exceeded size limit")
                    return DownloadResult.FAILED
                }
                sink.write(buffer, 0, read)
            }
            sink.flush()
            sink.close()
            output = null
            source.close()
            input = null
            if (temp.length() <= 0L) {
                log(app, "update: downloaded APK is empty")
                return DownloadResult.FAILED
            }
            if (!isValidUpdateApk(app, temp, release.version)) {
                log(app, "update: downloaded APK failed validation")
                return DownloadResult.FAILED
            }
            synchronized(downloadLock) {
                if (generation != downloadGeneration.get() ||
                    !shouldAutoDownload(app) ||
                    !UpdatePolicy.isNewer(release.version, BuildConfig.VERSION_NAME) ||
                    UpdatePolicy.isSkipped(
                        release.version,
                        prefs(app).getString(KEY_SKIPPED_VERSION, null),
                    ) ||
                    !UpdatePolicy.sameVersion(
                        prefs(app).getString(KEY_AVAILABLE_VERSION, null),
                        release.version,
                    )
                ) {
                    return DownloadResult.CANCELLED
                }
                if (target.exists() && !target.delete()) {
                    log(app, "update: could not replace old downloaded APK")
                    return DownloadResult.FAILED
                }
                if (!temp.renameTo(target)) {
                    log(app, "update: could not finalize downloaded APK")
                    return DownloadResult.FAILED
                }
                prefs(app).edit()
                    .putString(KEY_DOWNLOADED_VERSION, release.version)
                    .apply()
                committed = true
            }
            return DownloadResult.SUCCESS
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            log(app, "update: APK download error: ${e.message}")
            return DownloadResult.FAILED
        } catch (e: SecurityException) {
            log(app, "update: APK download blocked: ${e.message}")
            return DownloadResult.FAILED
        } finally {
            runCatching { output?.close() }
            runCatching { input?.close() }
            connection?.disconnect()
            if (!committed) runCatching { temp.delete() }
        }
    }

    private fun isValidUpdateApk(app: Context, file: File, expectedVersion: String): Boolean {
        @Suppress("DEPRECATION")
        val info = app.packageManager.getPackageArchiveInfo(
            file.absolutePath,
            PackageManager.GET_META_DATA,
        ) ?: return false
        val packageName = info.packageName
        val acceptedPackages = if (BuildConfig.DEBUG) {
            setOf("com.iamfaizankhalid.mithaq", "com.iamfaizankhalid.mithaq.debug")
        } else {
            setOf(BuildConfig.APPLICATION_ID)
        }
        if (packageName !in acceptedPackages) return false
        val apkVersion = info.versionName ?: return false
        // Debug emulation may deliberately point at an existing release APK;
        // release builds require the archive to be the announced version.
        if (BuildConfig.DEBUG) return UpdatePolicy.parseVersion(apkVersion) != null
        return UpdatePolicy.sameVersion(apkVersion, expectedVersion)
    }

    private fun downloadedVersion(app: Context, expectedVersion: String? = null): String? {
        val stored = prefs(app).getString(KEY_DOWNLOADED_VERSION, null) ?: return null
        if (!updateFile(app).isFile) return null
        if (UpdatePolicy.parseVersion(stored) == null) return null
        if (expectedVersion != null && !UpdatePolicy.sameVersion(stored, expectedVersion)) {
            return null
        }
        return stored
    }

    private fun isDownloaded(app: Context, version: String): Boolean {
        val downloaded = downloadedVersion(app, version) ?: return false
        return UpdatePolicy.sameVersion(downloaded, version)
    }

    private fun cleanupDownloadedFor(app: Context, availableVersion: String) {
        val prefs = prefs(app)
        val stored = prefs.getString(KEY_DOWNLOADED_VERSION, null)
        if (stored == null) {
            deleteDownloadedApk(app)
            return
        }
        val keep = UpdatePolicy.shouldKeepDownload(
            downloadedVersion = stored,
            installedVersion = BuildConfig.VERSION_NAME,
            availableVersion = availableVersion,
            skippedVersion = prefs.getString(KEY_SKIPPED_VERSION, null),
        ) && updateFile(app).isFile
        if (keep) {
            runCatching { tempFile(app).delete() }
        } else {
            deleteDownloadedApk(app)
        }
    }

    private fun deleteDownloadedApk(app: Context) {
        synchronized(downloadLock) {
            downloadGeneration.incrementAndGet()
            runCatching { updateFile(app).delete() }
            runCatching { tempFile(app).delete() }
            prefs(app).edit().remove(KEY_DOWNLOADED_VERSION).apply()
        }
    }

    private fun cancelActiveDownload() {
        downloadGeneration.incrementAndGet()
    }

    private fun openPackageInstaller(context: Context): Boolean {
        val file = updateFile(context)
        if (!file.isFile) return false
        return runCatching {
            val uri = FileProvider.getUriForFile(
                context,
                "${context.packageName}.files",
                file,
            )
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, MIME_APK)
                clipData = ClipData.newRawUri("update", uri)
                addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_GRANT_READ_URI_PERMISSION,
                )
            }
            context.startActivity(intent)
        }.isSuccess
    }

    private fun updateDir(app: Context): File = File(app.cacheDir, UPDATE_DOWNLOAD_DIR)

    private fun updateFile(app: Context): File = File(updateDir(app), UPDATE_APK_NAME)

    private fun tempFile(app: Context): File =
        File(updateDir(app), UPDATE_APK_NAME + UPDATE_TEMP_SUFFIX)

    private fun setTransient(app: Context, phase: UpdatePhase, message: String) {
        _state.value = _state.value.copy(
            phase = phase,
            message = message,
            showPrompt = false,
        )
    }

    private fun setTerminal(
        app: Context,
        phase: UpdatePhase,
        message: String,
        checkedAt: Long,
    ) {
        _state.value = UpdateUiState(
            phase = phase,
            message = message,
            availableVersion = null,
            releaseUrl = null,
            downloadedVersion = null,
            showPrompt = false,
            lastCheckedAt = checkedAt,
        )
        prefs(app).edit()
            .putString(KEY_LAST_PHASE, phase.name)
            .putString(KEY_LAST_MESSAGE, message)
            .putLong(KEY_LAST_CHECKED_AT, checkedAt)
            .remove(KEY_AVAILABLE_VERSION)
            .remove(KEY_AVAILABLE_TAG)
            .remove(KEY_RELEASE_URL)
            .remove(KEY_RELEASE_NOTES)
            .remove(KEY_APK_URL)
            .apply()
    }

    private fun fetchLatestRelease(app: Context): Lookup {
        if (BuildConfig.DEBUG) return debugEmulatedRelease(app)
        val connection = try {
            URL(UpdatePolicy.LATEST_RELEASE_URL).openConnection() as? HttpURLConnection
        } catch (e: IOException) {
            return Lookup.Failure("Network unavailable")
        } ?: return Lookup.Failure("Network unavailable")
        connection.requestMethod = "GET"
        connection.connectTimeout = CONNECT_TIMEOUT_MS
        connection.readTimeout = READ_TIMEOUT_MS
        connection.instanceFollowRedirects = true
        connection.setRequestProperty("Accept", "application/vnd.github+json")
        connection.setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
        connection.setRequestProperty(
            "User-Agent",
            "Mithaq/${BuildConfig.VERSION_NAME} (Android ${Build.VERSION.SDK_INT})",
        )
        return try {
            val code = connection.responseCode
            when {
                code == HttpURLConnection.HTTP_NOT_FOUND -> Lookup.NoRelease
                code == 403 ->
                    Lookup.Failure("GitHub rate limit reached or access denied (HTTP 403)")
                code !in 200..299 -> Lookup.Failure("GitHub returned HTTP $code")
                else -> parseRelease(connection.inputStream.bufferedReader(Charsets.UTF_8).use {
                    it.readText()
                })
            }
        } catch (e: IOException) {
            val message = e.message.orEmpty()
            val friendly = if (
                message.isBlank() ||
                message.contains("Unable to resolve host", ignoreCase = true)
            ) {
                "Network unavailable"
            } else {
                message
            }
            Lookup.Failure(friendly)
        } catch (e: JSONException) {
            Lookup.Failure("Invalid release information")
        } finally {
            connection.disconnect()
        }
    }

    private fun parseRelease(body: String): Lookup {
        val json = JSONObject(body)
        val tag = json.optString("tag_name").trim()
        val version = UpdatePolicy.versionFromTag(tag)
            ?: return Lookup.Failure("Latest release tag is not a version")
        val releaseUrl = UpdatePolicy.releasePageUrl(json.optString("html_url"), tag)
        val releaseAssets = ArrayList<UpdateAsset>()
        val assets = json.optJSONArray("assets")
        if (assets != null) {
            for (index in 0 until assets.length()) {
                val asset = assets.optJSONObject(index) ?: continue
                val name = asset.optString("name")
                val url = asset.optString("browser_download_url")
                if (name.isNotBlank() && url.isNotBlank()) {
                    releaseAssets += UpdateAsset(name, url)
                }
            }
        }
        val selected = UpdatePolicy.selectApkAsset(
            assets = releaseAssets,
            supportedAbis = Build.SUPPORTED_ABIS.toList(),
            appName = "Mithaq",
        )
        val apkUrl = UpdatePolicy.apkDownloadUrl(selected?.downloadUrl, tag)
        val rawNotes = if (json.isNull("body")) null else json.optString("body")
        val releaseNotes = UpdatePolicy.releaseNotes(rawNotes)
        return Lookup.Found(
            UpdateRelease(
                tagName = tag,
                version = version,
                releaseUrl = releaseUrl,
                apkUrl = apkUrl,
                releaseNotes = releaseNotes,
            ),
        )
    }

    private fun restoredState(app: Context): UpdateUiState {
        val prefs = prefs(app)
        val checkedAt = prefs.getLong(KEY_LAST_CHECKED_AT, 0L).takeIf { it > 0L }
        val available = prefs.getString(KEY_AVAILABLE_VERSION, null)
        if (available != null && UpdatePolicy.isNewer(available, BuildConfig.VERSION_NAME)) {
            val release = releaseFromPrefs(prefs, available)
            cleanupDownloadedFor(app, available)
            return UpdateUiState(
                phase = UpdatePhase.AVAILABLE,
                message = availableMessage(prefs, available),
                availableVersion = available,
                releaseUrl = release.releaseUrl,
                releaseNotes = release.releaseNotes,
                downloadedVersion = downloadedVersion(app, available),
                showPrompt = false,
                lastCheckedAt = checkedAt,
            )
        }
        val storedPhase = prefs.getString(KEY_LAST_PHASE, null)
        if (storedPhase == UpdatePhase.AVAILABLE.name || available != null) {
            // The installed app has caught up with the stored release.
            clearVersionState(app)
        } else {
            // No pending newer release can own a cached APK.
            cleanupDownloadedFor(app, availableVersion = "")
        }
        val phase = when (storedPhase) {
            UpdatePhase.UP_TO_DATE.name -> UpdatePhase.UP_TO_DATE
            UpdatePhase.NO_RELEASE.name -> UpdatePhase.NO_RELEASE
            UpdatePhase.ERROR.name -> UpdatePhase.ERROR
            else -> UpdatePhase.IDLE
        }
        return UpdateUiState(
            phase = phase,
            message = prefs.getString(KEY_LAST_MESSAGE, null).orEmpty(),
            availableVersion = null,
            releaseUrl = null,
            downloadedVersion = null,
            showPrompt = false,
            lastCheckedAt = checkedAt,
        )
    }

    /** Removes the old downloaded APK, install preferences and reminder state. */
    private fun cleanupLegacyDownload(app: Context) {
        val prefs = prefs(app)
        val dir = File(app.filesDir, LEGACY_UPDATE_DIR)
        val oldPhase = prefs.getString(KEY_LAST_PHASE, null)
        val hadLegacy = dir.exists() ||
            prefs.contains(LEGACY_KEY_DOWNLOADED_VERSION) ||
            prefs.contains(LEGACY_KEY_DOWNLOADED_ASSET) ||
            prefs.contains(LEGACY_KEY_INSTALL_ATTEMPT_VERSION) ||
            oldPhase == LEGACY_PHASE_READY
        dir.deleteRecursively()
        val editor = prefs.edit()
            .remove(LEGACY_KEY_DOWNLOADED_VERSION)
            .remove(LEGACY_KEY_DOWNLOADED_ASSET)
            .remove(LEGACY_KEY_INSTALL_ATTEMPT_VERSION)
        if (oldPhase == LEGACY_PHASE_READY) {
            editor.remove(KEY_LAST_PHASE)
                .remove(KEY_LAST_MESSAGE)
                .remove(KEY_AVAILABLE_VERSION)
                .remove(KEY_AVAILABLE_TAG)
                .remove(KEY_RELEASE_URL)
                .remove(KEY_RELEASE_NOTES)
                .remove(KEY_APK_URL)
        }
        if (hadLegacy) {
            // Let the new notifier announce an available release once instead
            // of leaving a stale "update ready to install" notification.
            editor.remove(KEY_NOTIFIED_VERSION)
                .remove(KEY_NOTIFIED_DOWNLOADED)
            MithaqNotifier.cancelUpdate(app)
        }
        editor.apply()
    }

    private fun updatesDisabledForBuild(app: Context): Boolean =
        BuildConfig.DEBUG && !isDebugEmulationActive(app)

    /** True when a debug build is deliberately emulating a newer release. */
    fun isDebugEmulationActive(context: Context): Boolean =
        debugEmulatedVersion(context) != null

    /** The emulated release tag in debug builds, or null outside emulation. */
    fun debugEmulatedVersion(context: Context): String? {
        if (!BuildConfig.DEBUG) return null
        return prefs(context.applicationContext)
            .getString(DEBUG_KEY_VERSION, null)
            ?.takeIf { it.isNotBlank() }
    }

    /**
     * Debug-only adb hook for exercising the real update prompt/notification
     * flow without a published release. Disabled in release builds.
     */
    fun setDebugEmulatedRelease(
        context: Context,
        version: String?,
        releaseUrl: String? = null,
        apkUrl: String? = null,
        releaseNotes: String? = null,
    ) {
        if (!BuildConfig.DEBUG) return
        val app = context.applicationContext
        val prefs = prefs(app)
        if (version.isNullOrBlank() || version.trim().equals("clear", ignoreCase = true)) {
            prefs.edit()
                .remove(DEBUG_KEY_VERSION)
                .remove(DEBUG_KEY_URL)
                .remove(DEBUG_KEY_APK_URL)
                .remove(DEBUG_KEY_NOTES)
                .apply()
            cancelUpdateJobs(app)
            clearVersionState(app)
            _state.value = UpdateUiState(message = "Updates are disabled in debug builds")
            log(app, "update: debug emulation cleared")
            return
        }
        val tag = version.trim()
        if (UpdatePolicy.versionFromTag(tag) == null) {
            log(app, "update: debug emulation ignored invalid tag $tag")
            return
        }
        val url = UpdatePolicy.releasePageUrl(releaseUrl, tag)
        deleteDownloadedApk(app)
        failedDownloadVersion = null
        val editor = prefs.edit()
            .putString(DEBUG_KEY_VERSION, tag)
            .putString(DEBUG_KEY_URL, url)
            .remove(KEY_LAST_PHASE)
            .remove(KEY_LAST_MESSAGE)
            .remove(KEY_LAST_CHECKED_AT)
            .remove(KEY_AVAILABLE_VERSION)
            .remove(KEY_AVAILABLE_TAG)
            .remove(KEY_RELEASE_URL)
            .remove(KEY_RELEASE_NOTES)
            .remove(KEY_APK_URL)
            .remove(KEY_SKIPPED_VERSION)
            .remove(KEY_SNOOZED_VERSION)
            .remove(KEY_SNOOZE_UNTIL)
            .remove(KEY_NOTIFIED_VERSION)
            .remove(KEY_NOTIFIED_DOWNLOADED)
        if (apkUrl.isNullOrBlank()) {
            editor.remove(DEBUG_KEY_APK_URL)
        } else {
            val trimmed = apkUrl.trim()
            val loopback = runCatching { URL(trimmed) }.getOrNull()
                ?.let { isLoopbackUrl(it) } == true
            editor.putString(
                DEBUG_KEY_APK_URL,
                if (loopback) trimmed else UpdatePolicy.apkDownloadUrl(trimmed, tag),
            )
        }
        val normalizedNotes = UpdatePolicy.releaseNotes(releaseNotes)
        if (normalizedNotes.isEmpty()) {
            editor.remove(DEBUG_KEY_NOTES)
        } else {
            editor.putString(DEBUG_KEY_NOTES, normalizedNotes)
        }
        editor.apply()
        _state.value = UpdateUiState()
        MithaqNotifier.cancelUpdate(app)
        ensureScheduled(app)
        log(app, "update: debug emulation set to $tag ($url)")
    }

    private fun debugEmulatedRelease(app: Context): Lookup {
        val prefs = prefs(app)
        val tag = prefs.getString(DEBUG_KEY_VERSION, null)?.takeIf { it.isNotBlank() }
            ?: return Lookup.NoRelease
        val version = UpdatePolicy.versionFromTag(tag)
            ?: return Lookup.Failure("Debug emulated tag is not a version")
        val url = UpdatePolicy.releasePageUrl(
            prefs.getString(DEBUG_KEY_URL, null),
            tag,
        )
        val storedApkUrl = prefs.getString(DEBUG_KEY_APK_URL, null)
        val loopback = storedApkUrl
            ?.let { runCatching { URL(it) }.getOrNull() }
            ?.let { isDebugLoopbackUrl(app, it) } == true
        val apkUrl = if (loopback) {
            storedApkUrl.orEmpty()
        } else {
            UpdatePolicy.apkDownloadUrl(storedApkUrl, tag)
        }
        log(
            app,
            "update: debug release $tag apk=$apkUrl stored=$storedApkUrl loopback=$loopback active=${isDebugEmulationActive(app)}",
        )
        val releaseNotes = UpdatePolicy.releaseNotes(
            prefs.getString(DEBUG_KEY_NOTES, null),
        )
        return Lookup.Found(
            UpdateRelease(
                tagName = tag,
                version = version,
                releaseUrl = url,
                apkUrl = apkUrl,
                releaseNotes = releaseNotes,
            ),
        )
    }

    /** Debug emulation may serve an APK over an adb-reversed loopback port. */
    private fun isDebugLoopbackUrl(app: Context, url: URL): Boolean =
        BuildConfig.DEBUG &&
            isDebugEmulationActive(app) &&
            isLoopbackUrl(url)

    private fun isLoopbackUrl(url: URL): Boolean =
        url.protocol.equals("http", ignoreCase = true) &&
            (url.host.equals("127.0.0.1", ignoreCase = true) ||
                url.host.equals("localhost", ignoreCase = true))

    private fun prefs(app: Context) =
        app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun log(app: Context, message: String) {
        Log.d("Mithaq", message)
        AppLogStore.append(app, message)
    }
}
