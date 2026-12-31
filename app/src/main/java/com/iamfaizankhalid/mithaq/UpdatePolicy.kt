package com.iamfaizankhalid.mithaq

import java.net.URLEncoder

internal data class UpdateRelease(
    val tagName: String,
    val version: String,
    val releaseUrl: String,
)

/** Pure release/version rules for the GitHub update checker. */
internal object UpdatePolicy {
    const val REPOSITORY = "IamFaizanKhalid/Mithaq"
    const val LATEST_RELEASE_URL =
        "https://api.github.com/repos/$REPOSITORY/releases/latest"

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
