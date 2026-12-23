package com.iamfaizankhalid.mithaq

internal data class ReleaseAsset(
    val name: String,
    val url: String,
    val size: Long = 0L,
)

internal data class UpdateRelease(
    val tagName: String,
    val version: String,
    val assets: List<ReleaseAsset>,
)

/** Pure release/version rules for the GitHub update checker. */
internal object UpdatePolicy {
    const val REPOSITORY = "IamFaizanKhalid/Mithaq"
    const val LATEST_RELEASE_URL =
        "https://api.github.com/repos/$REPOSITORY/releases/latest"
    const val PREFERRED_ASSET = "app-release.apk"
    const val FALLBACK_ASSET = "app-debug.apk"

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

    /** Prefer app-release.apk; fall back to app-debug.apk when release is absent. */
    fun selectAsset(assets: List<ReleaseAsset>): ReleaseAsset? {
        fun find(name: String) = assets.firstOrNull {
            it.name.substringAfterLast('/').equals(name, ignoreCase = true)
        }
        return find(PREFERRED_ASSET) ?: find(FALLBACK_ASSET)
    }
}
