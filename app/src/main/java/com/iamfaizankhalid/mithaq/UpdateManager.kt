package com.iamfaizankhalid.mithaq

import android.app.Activity
import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.util.Log
import com.iamfaizankhalid.mithaq.core.logging.AppLogStore
import com.iamfaizankhalid.mithaq.service.MithaqNotifier
import com.iamfaizankhalid.mithaq.service.UpdateCheckJobService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.lang.ref.WeakReference
import java.net.HttpURLConnection
import java.net.URL

/**
 * Checks the public GitHub release feed for Mithaq updates.
 *
 * Updates are never downloaded or installed in the background. A newer
 * release shows an in-app popup the next time Mithaq is opened, or a single
 * notification when Mithaq is in the background. "Install" opens the GitHub
 * release page, "Later" hides the prompt for a few hours, and "Skip this
 * version" suppresses that release until a newer one appears.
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
    private const val KEY_LAST_PHASE = "last_phase"
    private const val KEY_LAST_MESSAGE = "last_message"
    private const val KEY_LAST_CHECKED_AT = "last_checked_at"
    private const val KEY_AVAILABLE_VERSION = "available_version"
    private const val KEY_RELEASE_URL = "release_url"
    private const val KEY_SKIPPED_VERSION = "skipped_version"
    private const val KEY_SNOOZED_VERSION = "snoozed_version"
    private const val KEY_SNOOZE_UNTIL = "snooze_until"
    private const val KEY_NOTIFIED_VERSION = "notified_version"
    private const val DEBUG_KEY_VERSION = "debug_emulated_version"
    private const val DEBUG_KEY_URL = "debug_emulated_url"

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
    // Old install-reminder job; kept so upgrades can cancel it.
    private const val LEGACY_REMINDER_JOB_ID = 9002
    private const val SNOOZE_INTERVAL_MS = 4 * 60 * 60 * 1000L
    private const val CONNECT_TIMEOUT_MS = 15_000
    private const val READ_TIMEOUT_MS = 30_000

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val checkMutex = Mutex()
    private val _state = MutableStateFlow(UpdateUiState())
    val state: StateFlow<UpdateUiState> = _state.asStateFlow()

    @Volatile
    private var initialized = false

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
        if (updatesDisabledForBuild(app)) {
            cancelUpdateJobs(app)
            _state.value = UpdateUiState(message = "Updates are disabled in debug builds")
            return
        }
        migrateAutoUpdatePreference(prefs(app))
        cancelReminder(app)
        ensureScheduled(app)
        cleanupLegacyDownload(app)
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
        log(app, "update: automatic check frequency set to ${frequency.title.lowercase()}")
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
            applyOutcome(app, outcome)
            presentAvailable(app, allowNotification = true)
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
                applyOutcome(app, outcome)
                presentAvailable(app, allowNotification = true)
            }
        }
    }

    fun onActivityResumed(activity: Activity) {
        foregroundActivity = WeakReference(activity)
        val app = activity.applicationContext
        if (updatesDisabledForBuild(app)) return
        presentAvailable(app, allowNotification = false)
        if (_state.value.showPrompt) return
        if (shouldSkipOpenCheck(app)) return
        scope.launch {
            checkMutex.withLock {
                if (shouldSkipOpenCheck(app)) return@withLock
                val outcome = checkAndFetch(app)
                applyOutcome(app, outcome)
                presentAvailable(app, allowNotification = true)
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

    /** Opens the GitHub release page for the available update. */
    fun install(context: Context) {
        val app = context.applicationContext
        val current = _state.value
        val version = current.availableVersion ?: return
        if (current.phase != UpdatePhase.AVAILABLE) return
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
        prefs(app).edit()
            .putString(KEY_SKIPPED_VERSION, version)
            .remove(KEY_SNOOZED_VERSION)
            .remove(KEY_SNOOZE_UNTIL)
            .remove(KEY_NOTIFIED_VERSION)
            .apply()
        _state.value = _state.value.copy(
            message = availableMessage(prefs(app), version),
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
                    prefs.edit()
                        .remove(KEY_SNOOZED_VERSION)
                        .remove(KEY_SNOOZE_UNTIL)
                        .remove(KEY_NOTIFIED_VERSION)
                        .apply()
                }
                setAvailable(app, outcome.release, now)
            }
        }
    }

    private fun clearVersionState(app: Context) {
        prefs(app).edit()
            .remove(KEY_AVAILABLE_VERSION)
            .remove(KEY_RELEASE_URL)
            .remove(KEY_SKIPPED_VERSION)
            .remove(KEY_SNOOZED_VERSION)
            .remove(KEY_SNOOZE_UNTIL)
            .remove(KEY_NOTIFIED_VERSION)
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
            .putString(KEY_RELEASE_URL, release.releaseUrl)
            .apply()
        _state.value = UpdateUiState(
            phase = UpdatePhase.AVAILABLE,
            message = message,
            availableVersion = release.version,
            releaseUrl = release.releaseUrl,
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
        val url = prefs.getString(KEY_RELEASE_URL, null)?.takeIf { it.isNotBlank() }
            ?: UpdatePolicy.releasePageUrl(null, version)
        val message = availableMessage(prefs, version, checkedAt)
        prefs.edit()
            .putString(KEY_LAST_PHASE, UpdatePhase.AVAILABLE.name)
            .putString(KEY_LAST_MESSAGE, message)
            .putLong(KEY_LAST_CHECKED_AT, checkedAt)
            .apply()
        _state.value = UpdateUiState(
            phase = UpdatePhase.AVAILABLE,
            message = message,
            availableVersion = version,
            releaseUrl = url,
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
        val eligible = !UpdatePolicy.isSkipped(version, skipped) &&
            !UpdatePolicy.isSnoozed(version, snoozed, snoozeUntil, now)
        val message = availableMessage(prefs, version, now)
        if (eligible && foregroundActivity?.get() != null) {
            // The user is looking at Mithaq now; show the in-app popup and do
            // not also post a notification.
            _state.value = current.copy(message = message, showPrompt = true)
            prefs.edit().putString(KEY_NOTIFIED_VERSION, version).apply()
            MithaqNotifier.cancelUpdate(app)
        } else {
            _state.value = current.copy(message = message, showPrompt = false)
            if (!eligible) {
                MithaqNotifier.cancelUpdate(app)
            } else if (allowNotification) {
                notifyOnceIfNeeded(app, version)
            }
        }
    }

    private fun notifyOnceIfNeeded(app: Context, version: String) {
        val prefs = prefs(app)
        val notified = prefs.getString(KEY_NOTIFIED_VERSION, null)
        if (notified != null && UpdatePolicy.sameVersion(notified, version)) return
        if (MithaqNotifier.notifyUpdateAvailable(app, version)) {
            prefs.edit().putString(KEY_NOTIFIED_VERSION, version).apply()
            log(app, "update: notified user once about $version")
        }
    }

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
            showPrompt = false,
            lastCheckedAt = checkedAt,
        )
        prefs(app).edit()
            .putString(KEY_LAST_PHASE, phase.name)
            .putString(KEY_LAST_MESSAGE, message)
            .putLong(KEY_LAST_CHECKED_AT, checkedAt)
            .remove(KEY_AVAILABLE_VERSION)
            .remove(KEY_RELEASE_URL)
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
        return Lookup.Found(UpdateRelease(tag, version, releaseUrl))
    }

    private fun restoredState(app: Context): UpdateUiState {
        val prefs = prefs(app)
        val checkedAt = prefs.getLong(KEY_LAST_CHECKED_AT, 0L).takeIf { it > 0L }
        val available = prefs.getString(KEY_AVAILABLE_VERSION, null)
        if (available != null && UpdatePolicy.isNewer(available, BuildConfig.VERSION_NAME)) {
            val url = prefs.getString(KEY_RELEASE_URL, null)?.takeIf { it.isNotBlank() }
                ?: UpdatePolicy.releasePageUrl(null, available)
            return UpdateUiState(
                phase = UpdatePhase.AVAILABLE,
                message = availableMessage(prefs, available),
                availableVersion = available,
                releaseUrl = url,
                showPrompt = false,
                lastCheckedAt = checkedAt,
            )
        }
        val storedPhase = prefs.getString(KEY_LAST_PHASE, null)
        if (storedPhase == UpdatePhase.AVAILABLE.name || available != null) {
            // The installed app has caught up with the stored release.
            clearVersionState(app)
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
                .remove(KEY_RELEASE_URL)
        }
        if (hadLegacy) {
            // Let the new notifier announce an available release once instead
            // of leaving a stale "update ready to install" notification.
            editor.remove(KEY_NOTIFIED_VERSION)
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
    ) {
        if (!BuildConfig.DEBUG) return
        val app = context.applicationContext
        val prefs = prefs(app)
        if (version.isNullOrBlank() || version.trim().equals("clear", ignoreCase = true)) {
            prefs.edit()
                .remove(DEBUG_KEY_VERSION)
                .remove(DEBUG_KEY_URL)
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
        prefs.edit()
            .putString(DEBUG_KEY_VERSION, tag)
            .putString(DEBUG_KEY_URL, url)
            .remove(KEY_LAST_PHASE)
            .remove(KEY_LAST_MESSAGE)
            .remove(KEY_LAST_CHECKED_AT)
            .remove(KEY_AVAILABLE_VERSION)
            .remove(KEY_RELEASE_URL)
            .remove(KEY_SKIPPED_VERSION)
            .remove(KEY_SNOOZED_VERSION)
            .remove(KEY_SNOOZE_UNTIL)
            .remove(KEY_NOTIFIED_VERSION)
            .apply()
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
        return Lookup.Found(UpdateRelease(tag, version, url))
    }

    private fun prefs(app: Context) =
        app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun log(app: Context, message: String) {
        Log.d("Mithaq", message)
        AppLogStore.append(app, message)
    }
}
