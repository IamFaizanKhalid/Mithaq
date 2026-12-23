package com.iamfaizankhalid.mithaq

import android.app.Activity
import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.content.ClipData
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.util.Log
import androidx.core.content.FileProvider
import com.iamfaizankhalid.mithaq.core.logging.AppLogStore
import com.iamfaizankhalid.mithaq.service.MithaqNotifier
import com.iamfaizankhalid.mithaq.service.UpdateCheckJobService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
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
 * A persisted JobScheduler job runs hourly. New releases are downloaded in
 * the background, preferring `app-release.apk` and falling back to
 * `app-debug.apk`. Android does not allow a normal sideloaded app to install
 * an APK silently, so the downloaded APK is handed to the system package
 * installer. If Mithaq is in the foreground it opens the installer (or the
 * "install unknown apps" permission screen first); otherwise it posts a
 * high-priority notification and prompts again when the app is opened.
 */
internal object UpdateManager {
    enum class UpdatePhase {
        IDLE,
        CHECKING,
        DOWNLOADING,
        UP_TO_DATE,
        READY,
        NO_RELEASE,
        ERROR,
    }

    data class UpdateUiState(
        val phase: UpdatePhase = UpdatePhase.IDLE,
        val message: String = "",
        val availableVersion: String? = null,
        val lastCheckedAt: Long? = null,
    )

    private const val PREFS = "mithaq_updates"
    private const val KEY_AUTO_UPDATE = "auto_update_enabled"
    private const val KEY_DOWNLOADED_VERSION = "downloaded_version"
    private const val KEY_DOWNLOADED_ASSET = "downloaded_asset"
    private const val KEY_LAST_PHASE = "last_phase"
    private const val KEY_LAST_MESSAGE = "last_message"
    private const val KEY_LAST_CHECKED_AT = "last_checked_at"
    private const val KEY_AVAILABLE_VERSION = "available_version"

    private const val UPDATE_DIR = "updates"
    private const val UPDATE_FILE = "mithaq-update.apk"
    private const val UPDATE_TEMP = "mithaq-update.apk.part"
    private const val APK_MIME = "application/vnd.android.package-archive"

    const val JOB_ID = 9001
    private const val CHECK_INTERVAL_MS = 60 * 60 * 1000L
    private const val CONNECT_TIMEOUT_MS = 15_000
    private const val READ_TIMEOUT_MS = 30_000
    private const val DOWNLOAD_BUFFER_BYTES = 64 * 1024

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val checkMutex = Mutex()
    private val _state = MutableStateFlow(UpdateUiState())
    val state: StateFlow<UpdateUiState> = _state.asStateFlow()

    @Volatile
    private var initialized = false

    @Volatile
    private var foregroundActivity: WeakReference<Activity>? = null

    @Volatile
    private var pendingInstallRequest = false

    @Volatile
    private var awaitingUnknownSources = false

    private sealed interface Lookup {
        data class Found(val release: UpdateRelease) : Lookup
        data object NoRelease : Lookup
        data class Failure(val message: String) : Lookup
    }

    private sealed interface CheckOutcome {
        data class UpToDate(val version: String) : CheckOutcome
        data object NoRelease : CheckOutcome
        data class Ready(
            val release: UpdateRelease,
            val asset: ReleaseAsset,
            val downloaded: Boolean,
        ) : CheckOutcome
        data class Failure(val message: String) : CheckOutcome
    }

    @Synchronized
    fun initialize(context: Context) {
        if (initialized) return
        val app = context.applicationContext
        initialized = true
        val prefs = prefs(app)
        if (!prefs.contains(KEY_AUTO_UPDATE)) {
            prefs.edit().putBoolean(KEY_AUTO_UPDATE, true).apply()
        }
        ensureScheduled(app)
        cleanupStaleDownload(app)
        val restored = restoredState(app)
        _state.value = restored
        if (restored.phase == UpdatePhase.READY) {
            pendingInstallRequest = true
        }
    }

    private fun requireApp(context: Context): Context {
        val app = context.applicationContext
        if (!initialized) initialize(app)
        return app
    }

    fun isAutoUpdateEnabled(context: Context): Boolean =
        context.applicationContext
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_AUTO_UPDATE, true)

    fun ensureScheduled(context: Context) {
        val app = context.applicationContext
        val scheduler = app.getSystemService(JobScheduler::class.java) ?: return
        if (scheduler.getPendingJob(JOB_ID) != null) return
        val component = ComponentName(app, UpdateCheckJobService::class.java)
        val job = JobInfo.Builder(JOB_ID, component)
            .setPeriodic(CHECK_INTERVAL_MS)
            .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
            .setPersisted(true)
            .build()
        runCatching { scheduler.schedule(job) }
            .onFailure { log(app, "update: could not schedule hourly checks: ${it.message}") }
    }

    /** Entry point for the hourly JobScheduler job. */
    suspend fun runPeriodicCheck(context: Context) {
        val app = requireApp(context)
        if (!isAutoUpdateEnabled(app)) {
            log(app, "update: automatic checks are off")
            return
        }
        if (connectionsSuspended(app)) {
            log(app, "update: skipped while connections are suspended")
            return
        }
        checkMutex.withLock {
            if (!isAutoUpdateEnabled(app) || connectionsSuspended(app)) return
            val outcome = checkAndPrepare(app)
            val readyVersion = applyOutcome(app, outcome)?.version ?: readyDownloadedVersion(app)
            if (readyVersion != null && !connectionsSuspended(app)) {
                withContext(Dispatchers.Main) {
                    promptInstall(app, readyVersion, activity = null)
                }
            }
        }
    }

    /** User tapped "Check for updates now". */
    fun checkNow(context: Context) {
        val activity = context as? Activity
        val app = requireApp(context)
        if (connectionsSuspended(app)) {
            log(app, "update: manual check skipped while connections are suspended")
            return
        }
        if (_state.value.phase == UpdatePhase.CHECKING ||
            _state.value.phase == UpdatePhase.DOWNLOADING
        ) {
            return
        }
        _state.value = _state.value.copy(
            phase = UpdatePhase.CHECKING,
            message = "Checking GitHub for a new release…",
        )
        scope.launch {
            checkMutex.withLock {
                val outcome = checkAndPrepare(app)
                val readyVersion = applyOutcome(app, outcome)?.version ?: readyDownloadedVersion(app)
                if (readyVersion != null && !connectionsSuspended(app)) {
                    withContext(Dispatchers.Main) {
                        promptInstall(app, readyVersion, activity = activity)
                    }
                }
            }
        }
    }

    fun handleIntent(activity: Activity, intent: Intent) {
        if (!intent.getBooleanExtra(MithaqNotifier.EXTRA_INSTALL_UPDATE, false)) return
        intent.removeExtra(MithaqNotifier.EXTRA_INSTALL_UPDATE)
        pendingInstallRequest = true
        if (foregroundActivity?.get() === activity) {
            consumePendingInstall(activity)
        }
    }

    fun onActivityResumed(activity: Activity) {
        foregroundActivity = WeakReference(activity)
        if (awaitingUnknownSources) {
            awaitingUnknownSources = false
            if (activity.packageManager.canRequestPackageInstalls()) {
                consumePendingInstall(activity)
            } else {
                pendingInstallRequest = false
                log(activity.applicationContext, "update: install permission was not granted")
            }
        } else if (pendingInstallRequest) {
            consumePendingInstall(activity)
        }
    }

    fun onActivityPaused(activity: Activity) {
        if (foregroundActivity?.get() === activity) {
            foregroundActivity = null
        }
    }

    private suspend fun checkAndPrepare(app: Context): CheckOutcome {
        setTransient(app, UpdatePhase.CHECKING, "Checking GitHub for a new release…")
        log(app, "update: checking ${UpdatePolicy.LATEST_RELEASE_URL}")
        return when (val lookup = fetchLatestRelease()) {
            Lookup.NoRelease -> {
                log(app, "update: no published release yet")
                CheckOutcome.NoRelease
            }
            is Lookup.Failure -> {
                log(app, "update: check failed: ${lookup.message}")
                CheckOutcome.Failure(lookup.message)
            }
            is Lookup.Found -> prepareRelease(app, lookup.release)
        }
    }

    private suspend fun prepareRelease(app: Context, release: UpdateRelease): CheckOutcome {
        val current = BuildConfig.VERSION_NAME
        if (!UpdatePolicy.isNewer(release.version, current)) {
            log(app, "update: Mithaq $current is up to date (latest ${release.version})")
            return CheckOutcome.UpToDate(current)
        }
        val asset = UpdatePolicy.selectAsset(release.assets)
        if (asset == null) {
            log(app, "update: release ${release.tagName} has no APK asset")
            return CheckOutcome.Failure("Release has no app-release.apk or app-debug.apk")
        }
        if (isDownloaded(app, release, asset)) {
            log(app, "update: using already downloaded ${release.version} (${asset.name})")
            return CheckOutcome.Ready(release, asset, downloaded = false)
        }
        setTransient(app, UpdatePhase.DOWNLOADING, "Downloading Mithaq ${release.version}…")
        log(app, "update: downloading ${asset.name} for ${release.version}")
        return try {
            downloadApk(app, release, asset)
            CheckOutcome.Ready(release, asset, downloaded = true)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val reason = e.message?.takeIf { it.isNotBlank() } ?: "unknown error"
            log(app, "update: download failed: $reason")
            CheckOutcome.Failure("Download failed: $reason")
        }
    }

    private fun applyOutcome(app: Context, outcome: CheckOutcome): UpdateRelease? {
        val now = System.currentTimeMillis()
        return when (outcome) {
            is CheckOutcome.UpToDate -> {
                setTerminal(
                    app = app,
                    phase = UpdatePhase.UP_TO_DATE,
                    message = "Mithaq ${outcome.version} is up to date",
                    availableVersion = null,
                    checkedAt = now,
                )
                null
            }
            CheckOutcome.NoRelease -> {
                if (hasReadyUpdate(app)) {
                    keepReadyState(app, now)
                } else {
                    setTerminal(
                        app = app,
                        phase = UpdatePhase.NO_RELEASE,
                        message = "No published releases yet",
                        availableVersion = null,
                        checkedAt = now,
                    )
                }
                null
            }
            is CheckOutcome.Failure -> {
                if (hasReadyUpdate(app)) {
                    keepReadyState(app, now)
                } else {
                    setTerminal(
                        app = app,
                        phase = UpdatePhase.ERROR,
                        message = "Could not check for updates: ${outcome.message}",
                        availableVersion = null,
                        checkedAt = now,
                    )
                }
                null
            }
            is CheckOutcome.Ready -> {
                setTerminal(
                    app = app,
                    phase = UpdatePhase.READY,
                    message = "Mithaq ${outcome.release.version} is ready to install",
                    availableVersion = outcome.release.version,
                    checkedAt = now,
                )
                outcome.release
            }
        }
    }

    private fun keepReadyState(app: Context, checkedAt: Long) {
        val ready = prefs(app).getString(KEY_DOWNLOADED_VERSION, null) ?: return
        setTerminal(
            app = app,
            phase = UpdatePhase.READY,
            message = "Mithaq $ready is ready to install",
            availableVersion = ready,
            checkedAt = checkedAt,
        )
    }

    private fun setTransient(app: Context, phase: UpdatePhase, message: String) {
        _state.value = _state.value.copy(phase = phase, message = message)
    }

    private fun setTerminal(
        app: Context,
        phase: UpdatePhase,
        message: String,
        availableVersion: String?,
        checkedAt: Long,
    ) {
        _state.value = UpdateUiState(
            phase = phase,
            message = message,
            availableVersion = availableVersion,
            lastCheckedAt = checkedAt,
        )
        val editor = prefs(app).edit()
            .putString(KEY_LAST_PHASE, phase.name)
            .putString(KEY_LAST_MESSAGE, message)
            .putLong(KEY_LAST_CHECKED_AT, checkedAt)
        if (availableVersion != null) {
            editor.putString(KEY_AVAILABLE_VERSION, availableVersion)
        } else {
            editor.remove(KEY_AVAILABLE_VERSION)
        }
        editor.apply()
    }

    private fun fetchLatestRelease(): Lookup {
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
        val assetsJson = json.optJSONArray("assets")
        val assets = ArrayList<ReleaseAsset>()
        if (assetsJson != null) {
            for (index in 0 until assetsJson.length()) {
                val item = assetsJson.optJSONObject(index) ?: continue
                val name = item.optString("name").trim()
                val url = item.optString("browser_download_url").trim()
                if (name.isNotEmpty() && url.isNotEmpty()) {
                    assets += ReleaseAsset(name, url, item.optLong("size", 0L))
                }
            }
        }
        return Lookup.Found(UpdateRelease(tag, version, assets))
    }

    private fun downloadApk(app: Context, release: UpdateRelease, asset: ReleaseAsset) {
        val url = URL(asset.url)
        if (!url.protocol.equals("https", ignoreCase = true)) {
            throw IOException("Update download URL is not HTTPS")
        }
        val dir = updateDir(app).apply { mkdirs() }
        val temp = File(dir, UPDATE_TEMP)
        val target = updateFile(app)
        temp.delete()
        val connection = (url.openConnection() as? HttpURLConnection)
            ?: throw IOException("Download server is unavailable")
        connection.requestMethod = "GET"
        connection.connectTimeout = CONNECT_TIMEOUT_MS
        connection.readTimeout = READ_TIMEOUT_MS
        connection.instanceFollowRedirects = true
        connection.setRequestProperty(
            "User-Agent",
            "Mithaq/${BuildConfig.VERSION_NAME} (Android ${Build.VERSION.SDK_INT})",
        )
        try {
            val code = connection.responseCode
            if (code !in 200..299) throw IOException("GitHub returned HTTP $code")
            val expected = connection.contentLengthLong
            var total = 0L
            connection.inputStream.use { input ->
                temp.outputStream().buffered().use { output ->
                    val buffer = ByteArray(DOWNLOAD_BUFFER_BYTES)
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        output.write(buffer, 0, read)
                        total += read
                    }
                }
            }
            if (expected > 0 && total != expected) {
                throw IOException("Download was incomplete")
            }
            if (total <= 0) throw IOException("Downloaded file is empty")
            if (!validateApk(app, temp, release)) {
                throw IOException("Downloaded APK is not a valid Mithaq ${release.version} update")
            }
            if (target.exists() && !target.delete()) {
                throw IOException("Could not replace the previous update file")
            }
            if (!temp.renameTo(target)) {
                temp.copyTo(target, overwrite = true)
                temp.delete()
            }
            prefs(app).edit()
                .putString(KEY_DOWNLOADED_VERSION, release.version)
                .putString(KEY_DOWNLOADED_ASSET, asset.name)
                .apply()
            log(app, "update: downloaded ${asset.name} for ${release.version} ($total bytes)")
        } catch (e: Exception) {
            temp.delete()
            throw e
        } finally {
            connection.disconnect()
        }
    }

    private fun validateApk(app: Context, file: File, release: UpdateRelease): Boolean {
        val info = app.packageManager.getPackageArchiveInfo(file.absolutePath, 0) ?: return false
        if (info.packageName != app.packageName) return false
        val apkVersion = info.versionName ?: return false
        return UpdatePolicy.sameVersion(apkVersion, release.version) &&
            UpdatePolicy.isNewer(apkVersion, BuildConfig.VERSION_NAME)
    }

    private fun isDownloaded(app: Context, release: UpdateRelease, asset: ReleaseAsset): Boolean {
        val prefs = prefs(app)
        if (prefs.getString(KEY_DOWNLOADED_VERSION, null) != release.version) return false
        if (prefs.getString(KEY_DOWNLOADED_ASSET, null) != asset.name) return false
        val file = updateFile(app)
        if (!file.isFile || file.length() <= 0L) return false
        if (validateApk(app, file, release)) return true
        file.delete()
        clearDownloadPreferences(app)
        return false
    }

    private fun promptInstall(app: Context, version: String, activity: Activity?) {
        MithaqNotifier.notifyUpdateReady(app, version)
        pendingInstallRequest = true
        val target = activity ?: foregroundActivity?.get()
        if (target != null) {
            target.runOnUiThread {
                if (!target.isFinishing && foregroundActivity?.get() === target) {
                    consumePendingInstall(target)
                }
            }
        }
    }

    private fun consumePendingInstall(activity: Activity) {
        pendingInstallRequest = false
        val app = activity.applicationContext
        if (!hasReadyUpdate(app)) return
        if (!activity.packageManager.canRequestPackageInstalls()) {
            awaitingUnknownSources = true
            log(app, "update: waiting for install permission")
            val settings = Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:${activity.packageName}"),
            )
            runCatching { activity.startActivity(settings) }.onFailure {
                awaitingUnknownSources = false
                log(app, "update: could not open install permission: ${it.message}")
            }
            return
        }
        awaitingUnknownSources = false
        val version = prefs(app).getString(KEY_DOWNLOADED_VERSION, null)
        runCatching {
            val uri = FileProvider.getUriForFile(
                activity,
                "${activity.packageName}.files",
                updateFile(app),
            )
            val install = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, APK_MIME)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                clipData = ClipData.newRawUri("Mithaq update", uri)
            }
            activity.startActivity(install)
        }.onSuccess {
            log(app, "update: opened system installer for $version")
        }.onFailure {
            log(app, "update: could not open installer: ${it.message}")
            if (version != null) MithaqNotifier.notifyUpdateReady(app, version)
        }
    }

    private fun restoredState(app: Context): UpdateUiState {
        val prefs = prefs(app)
        val checkedAt = prefs.getLong(KEY_LAST_CHECKED_AT, 0L).takeIf { it > 0L }
        if (hasReadyUpdate(app)) {
            val downloaded = prefs.getString(KEY_DOWNLOADED_VERSION, null).orEmpty()
            return UpdateUiState(
                phase = UpdatePhase.READY,
                message = "Mithaq $downloaded is ready to install",
                availableVersion = downloaded,
                lastCheckedAt = checkedAt,
            )
        }
        val phase = when (prefs.getString(KEY_LAST_PHASE, null)) {
            UpdatePhase.UP_TO_DATE.name -> UpdatePhase.UP_TO_DATE
            UpdatePhase.NO_RELEASE.name -> UpdatePhase.NO_RELEASE
            UpdatePhase.ERROR.name -> UpdatePhase.ERROR
            else -> UpdatePhase.IDLE
        }
        return UpdateUiState(
            phase = phase,
            message = prefs.getString(KEY_LAST_MESSAGE, null).orEmpty(),
            availableVersion = prefs.getString(KEY_AVAILABLE_VERSION, null),
            lastCheckedAt = checkedAt,
        )
    }

    private fun cleanupStaleDownload(app: Context) {
        val dir = updateDir(app)
        File(dir, UPDATE_TEMP).delete()
        if (hasReadyUpdate(app)) return
        updateFile(app).delete()
        clearDownloadPreferences(app)
        MithaqNotifier.cancelUpdateReady(app)
        val prefs = prefs(app)
        if (prefs.getString(KEY_LAST_PHASE, null) == UpdatePhase.READY.name) {
            prefs.edit()
                .remove(KEY_LAST_PHASE)
                .remove(KEY_LAST_MESSAGE)
                .remove(KEY_AVAILABLE_VERSION)
                .apply()
        }
    }

    private fun hasReadyUpdate(app: Context): Boolean {
        val downloaded = prefs(app).getString(KEY_DOWNLOADED_VERSION, null) ?: return false
        if (!UpdatePolicy.isNewer(downloaded, BuildConfig.VERSION_NAME)) return false
        val file = updateFile(app)
        return file.isFile && file.length() > 0L
    }

    private fun readyDownloadedVersion(app: Context): String? =
        if (hasReadyUpdate(app)) {
            prefs(app).getString(KEY_DOWNLOADED_VERSION, null)?.takeIf { it.isNotBlank() }
        } else {
            null
        }

    private fun clearDownloadPreferences(app: Context) {
        prefs(app).edit()
            .remove(KEY_DOWNLOADED_VERSION)
            .remove(KEY_DOWNLOADED_ASSET)
            .apply()
        val current = _state.value
        if (current.phase == UpdatePhase.READY) {
            _state.value = current.copy(phase = UpdatePhase.IDLE, message = "", availableVersion = null)
        }
    }

    private fun updateDir(app: Context): File = File(app.filesDir, UPDATE_DIR)

    private fun updateFile(app: Context): File = File(updateDir(app), UPDATE_FILE)

    private fun prefs(app: Context) =
        app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /**
     * Read the engine's persisted shutdown state without instantiating the
     * engine, so an update-only check never starts transports as a side effect.
     */
    private fun connectionsSuspended(app: Context): Boolean =
        app.getSharedPreferences("mithaq", Context.MODE_PRIVATE)
            .getBoolean("connectionsSuspended", false)

    private fun log(app: Context, message: String) {
        Log.d("Mithaq", message)
        AppLogStore.append(app, message)
    }
}
