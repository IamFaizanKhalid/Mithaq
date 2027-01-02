package com.iamfaizankhalid.mithaq

import java.net.URLEncoder

internal data class UpdateRelease(
    val tagName: String,
    val version: String,
    val releaseUrl: String,
    val apkUrl: String,
    val releaseNotes: String = "",
)

/** One downloadable GitHub release asset. */
internal data class UpdateAsset(
    val name: String,
    val downloadUrl: String,
)

/** Pure release/version rules for the GitHub update checker. */
internal object UpdatePolicy {
    const val REPOSITORY = "IamFaizanKhalid/Mithaq"
    const val LATEST_RELEASE_URL =
        "https://api.github.com/repos/$REPOSITORY/releases/latest"
    const val UPDATE_ASSET_NAME = "app-release.apk"

    private val VERSION_PATTERN = Regex("""^(\d+(?:\.\d+)*)(?:[-+].*)?$""")

    /** Strips a leading `v` and returns the tag only when it looks like a version. */
    fun versionFromTag(tag: String?): String? {
        val trimmed = tag?.trim().orEmpty()
        if (trimmed.isEmpty()) return null
        val normalized = if (trimmed.startsWith("v", ignoreCase = true)) {
            trimmed.substring(1)
        } else {
            trimmed
        }
        return normalized.takeIf { parseVersion(it) != null }
    }

    fun parseVersion(value: String?): List<Int>? {
        val trimmed = value?.trim().orEmpty()
        if (trimmed.isEmpty()) return null
        val normalized = if (trimmed.startsWith("v", ignoreCase = true)) {
            trimmed.substring(1)
        } else {
            trimmed
        }
        val match = VERSION_PATTERN.matchEntire(normalized) ?: return null
        val parts = match.groupValues[1].split('.')
        return parts.map { it.toIntOrNull() ?: return null }
    }

    /** True only when [candidate] is a valid version newer than [current]. */
    fun isNewer(candidate: String?, current: String?): Boolean =
        compare(candidate, current) > 0

    fun sameVersion(first: String?, second: String?): Boolean =
        compare(first, second) == 0 && parseVersion(first) != null

    fun isSkipped(version: String?, skippedVersion: String?): Boolean =
        version != null && skippedVersion != null && sameVersion(version, skippedVersion)

    fun isSnoozed(
        version: String?,
        snoozedVersion: String?,
        snoozeUntil: Long,
        now: Long,
    ): Boolean = version != null &&
        snoozedVersion != null &&
        sameVersion(version, snoozedVersion) &&
        now < snoozeUntil

    /**
     * Auto-download is independent of the connection switch, but it is only
     * active while automatic update checks are enabled.
     */
    fun shouldAutoDownload(
        autoDownloadEnabled: Boolean,
        autoUpdateEnabled: Boolean,
    ): Boolean = autoDownloadEnabled && autoUpdateEnabled

    /**
     * A cached APK is kept only while it is still the newer available release
     * for this installed version and has not been skipped.
     */
    fun shouldKeepDownload(
        downloadedVersion: String?,
        installedVersion: String?,
        availableVersion: String?,
        skippedVersion: String?,
    ): Boolean {
        if (parseVersion(downloadedVersion) == null) return false
        if (!isNewer(downloadedVersion, installedVersion)) return false
        if (availableVersion == null || !isNewer(availableVersion, installedVersion)) {
            return false
        }
        if (!sameVersion(downloadedVersion, availableVersion)) return false
        return !isSkipped(downloadedVersion, skippedVersion)
    }

    /** Normalizes a GitHub release description for display in the update prompt. */
    fun releaseNotes(raw: String?): String =
        raw.orEmpty()
            .replace("\r\n", "\n")
            .replace('\r', '\n')
            .trim()

    /**
     * Picks the APK for this device: the release asset matching the first
     * supported ABI (for example `Mithaq_v1.0.1_arm64-v8a.apk`), then a
     * `_universal.apk` asset, then the legacy `app-release.apk` asset.
     * Returns null when the release has no usable APK asset so the caller can
     * still build a direct fallback download URL.
     */
    fun selectApkAsset(
        assets: List<UpdateAsset>,
        supportedAbis: List<String>,
        appName: String,
    ): UpdateAsset? {
        val apkAssets = assets.filter { it.name.endsWith(".apk", ignoreCase = true) }
        val preferred = apkAssets.filter {
            it.name.startsWith("${appName}_", ignoreCase = true)
        }
        for (abi in supportedAbis) {
            val match = preferred.firstOrNull {
                it.name.endsWith("_${abi}.apk", ignoreCase = true)
            }
            if (match != null) return match
        }
        preferred.firstOrNull {
            it.name.endsWith("_universal.apk", ignoreCase = true)
        }?.let { return it }
        return assets.firstOrNull {
            it.name.equals(UPDATE_ASSET_NAME, ignoreCase = true)
        }
    }

    /**
     * Uses the API's GitHub release page when it is an HTTPS github.com URL;
     * otherwise falls back to the tag page constructed from the release tag.
     */
    fun releasePageUrl(apiHtmlUrl: String?, tagName: String): String {
        val candidate = apiHtmlUrl?.trim().orEmpty()
        if (
            candidate.startsWith("https://github.com/", ignoreCase = true) &&
            !candidate.contains(' ') &&
            !candidate.contains('\n') &&
            !candidate.contains('\r')
        ) {
            return candidate
        }
        val tag = tagName.trim()
        val encoded = URLEncoder.encode(tag, "UTF-8").replace("+", "%20")
        return "https://github.com/$REPOSITORY/releases/tag/$encoded"
    }

    /**
     * Uses the API's GitHub asset URL when it is an HTTPS github.com URL;
     * otherwise falls back to the release download URL constructed from the
     * release tag and the fixed APK asset name.
     */
    fun apkDownloadUrl(apiDownloadUrl: String?, tagName: String): String {
        val candidate = apiDownloadUrl?.trim().orEmpty()
        if (
            candidate.startsWith("https://github.com/", ignoreCase = true) &&
            !candidate.contains(' ') &&
            !candidate.contains('\n') &&
            !candidate.contains('\r')
        ) {
            return candidate
        }
        val tag = tagName.trim()
        val encoded = URLEncoder.encode(tag, "UTF-8").replace("+", "%20")
        return "https://github.com/$REPOSITORY/releases/download/$encoded/$UPDATE_ASSET_NAME"
    }

    private fun compare(candidate: String?, current: String?): Int {
        val left = parseVersion(candidate) ?: return 0
        val right = parseVersion(current) ?: return 0
        val size = maxOf(left.size, right.size)
        for (index in 0 until size) {
            val a = left.getOrElse(index) { 0 }
            val b = right.getOrElse(index) { 0 }
            if (a != b) return a.compareTo(b)
        }
        return 0
    }
}
