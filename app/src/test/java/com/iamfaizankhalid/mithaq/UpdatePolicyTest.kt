package com.iamfaizankhalid.mithaq

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdatePolicyTest {
    @Test
    fun versionComparisonHandlesTagsAndPadding() {
        assertTrue(UpdatePolicy.isNewer("v0.16.13", "0.16.12"))
        assertTrue(UpdatePolicy.isNewer("1.0.0", "0.16.99"))
        assertTrue(UpdatePolicy.isNewer("0.17", "0.16.12"))
        assertTrue(UpdatePolicy.isNewer("0.17.0-beta", "0.16.12"))
        assertFalse(UpdatePolicy.isNewer("0.16.12", "0.16.12"))
        assertFalse(UpdatePolicy.isNewer("0.16.11", "0.16.12"))
        assertFalse(UpdatePolicy.isNewer("not-a-version", "0.16.12"))
        assertFalse(UpdatePolicy.isNewer("0.99999999999999.5", "0.16.12"))
        assertNull(UpdatePolicy.parseVersion("0.99999999999999.5"))
    }

    @Test
    fun tagParsingKeepsOnlyVersionShapedTags() {
        assertEquals("0.17.0", UpdatePolicy.versionFromTag(" v0.17.0 "))
        assertEquals("0.17.0", UpdatePolicy.versionFromTag("0.17.0"))
        assertNull(UpdatePolicy.versionFromTag("latest"))
        assertNull(UpdatePolicy.versionFromTag("v"))
    }

    @Test
    fun sameVersionIgnoresNumericPaddingAndSuffixes() {
        assertTrue(UpdatePolicy.sameVersion("0.17", "0.17.0"))
        assertTrue(UpdatePolicy.sameVersion("v0.17.0-debug", "0.17.0"))
        assertFalse(UpdatePolicy.sameVersion("0.17.1", "0.17.0"))
        assertFalse(UpdatePolicy.sameVersion("not-a-version", "0.17.0"))
    }

    @Test
    fun skipAndSnoozeApplyOnlyToTheSameVersion() {
        assertTrue(UpdatePolicy.isSkipped("0.18.0", "v0.18"))
        assertFalse(UpdatePolicy.isSkipped("0.19.0", "0.18.0"))

        val until = 10_000L
        assertTrue(UpdatePolicy.isSnoozed("0.18.0", "v0.18", until, now = 9_999L))
        assertFalse(UpdatePolicy.isSnoozed("0.18.0", "v0.18", until, now = 10_000L))
        assertFalse(UpdatePolicy.isSnoozed("0.19.0", "0.18.0", until, now = 9_999L))
        assertFalse(UpdatePolicy.isSnoozed("0.18.0", "0.18.0", 0L, now = 0L))
    }

    @Test
    fun releasePagePrefersSafeGitHubHtmlUrlAndFallsBackToTagPage() {
        assertEquals(
            "https://github.com/IamFaizanKhalid/Mithaq/releases/tag/v0.18.0",
            UpdatePolicy.releasePageUrl(
                "https://github.com/IamFaizanKhalid/Mithaq/releases/tag/v0.18.0",
                "v0.18.0",
            ),
        )
        // Non-GitHub, insecure or malformed HTML URLs are not used.
        for (bad in listOf(
            "",
            "http://github.com/IamFaizanKhalid/Mithaq/releases/tag/v0.18.0",
            "https://example.test/releases/v0.18.0",
            "https://github.com/evil page",
        )) {
            assertEquals(
                "https://github.com/IamFaizanKhalid/Mithaq/releases/tag/v0.18.0",
                UpdatePolicy.releasePageUrl(bad, "v0.18.0"),
            )
        }
        assertEquals(
            "https://github.com/IamFaizanKhalid/Mithaq/releases/tag/0.18.0-beta%2B1",
            UpdatePolicy.releasePageUrl(null, "0.18.0-beta+1"),
        )
    }

    @Test
    fun releaseNotesNormalizeLineEndingsAndTrimBlankSpace() {
        assertEquals("", UpdatePolicy.releaseNotes(null))
        assertEquals("", UpdatePolicy.releaseNotes("  \n\t "))
        assertEquals(
            "Fixed sync\n\n- Faster connects\n- UI polish",
            UpdatePolicy.releaseNotes("  Fixed sync\r\n\r\n- Faster connects\r- UI polish \n"),
        )
    }

    @Test
    fun autoDownloadRequiresBothSettings() {
        assertTrue(UpdatePolicy.shouldAutoDownload(true, true))
        assertFalse(UpdatePolicy.shouldAutoDownload(false, true))
        assertFalse(UpdatePolicy.shouldAutoDownload(true, false))
        assertFalse(UpdatePolicy.shouldAutoDownload(false, false))
    }

    @Test
    fun downloadedApkIsKeptOnlyForTheCurrentUnskippedNewerRelease() {
        assertTrue(
            UpdatePolicy.shouldKeepDownload(
                downloadedVersion = "1.0.1",
                installedVersion = "1.0.0",
                availableVersion = "1.0.1",
                skippedVersion = null,
            ),
        )
        // Installed app has caught up with (or passed) the downloaded APK.
        assertFalse(
            UpdatePolicy.shouldKeepDownload("1.0.1", "1.0.1", "1.0.1", null),
        )
        assertFalse(
            UpdatePolicy.shouldKeepDownload("1.0.1", "1.0.2", "1.0.2", null),
        )
        // A newer available release supersedes the downloaded APK.
        assertFalse(
            UpdatePolicy.shouldKeepDownload("1.0.1", "1.0.0", "1.0.2", null),
        )
        // Skipping the release removes its APK.
        assertFalse(
            UpdatePolicy.shouldKeepDownload("1.0.1", "1.0.0", "1.0.1", "v1.0.1"),
        )
        assertFalse(
            UpdatePolicy.shouldKeepDownload("not-a-version", "1.0.0", "1.0.1", null),
        )
    }

    @Test
    fun apkAssetSelectionPrefersDeviceAbiThenUniversalThenLegacy() {
        val base = "https://github.com/IamFaizanKhalid/Mithaq/releases/download/v1.0.1/"
        fun asset(name: String) = UpdateAsset(name, base + name)
        val assets = listOf(
            asset("Mithaq_v1.0.1_armeabi-v7a.apk"),
            asset("Mithaq_v1.0.1_x86_64.apk"),
            asset("Mithaq_v1.0.1_universal.apk"),
            asset("Mithaq_v1.0.1_arm64-v8a.apk"),
            asset("app-release.apk"),
            asset("notes.txt"),
        )
        assertEquals(
            "Mithaq_v1.0.1_arm64-v8a.apk",
            UpdatePolicy.selectApkAsset(
                assets,
                listOf("arm64-v8a", "armeabi-v7a"),
                "Mithaq",
            )?.name,
        )
        // The first supported ABI wins when multiple assets match.
        assertEquals(
            "Mithaq_v1.0.1_armeabi-v7a.apk",
            UpdatePolicy.selectApkAsset(
                assets,
                listOf("armeabi-v7a", "arm64-v8a"),
                "Mithaq",
            )?.name,
        )
        // A device with no matching split gets the universal APK.
        assertEquals(
            "Mithaq_v1.0.1_universal.apk",
            UpdatePolicy.selectApkAsset(assets, listOf("riscv64"), "Mithaq")?.name,
        )
        // Older releases with only the legacy asset still update.
        assertEquals(
            "app-release.apk",
            UpdatePolicy.selectApkAsset(
                listOf(asset("app-release.apk")),
                listOf("arm64-v8a"),
                "Mithaq",
            )?.name,
        )
        // Unrelated APK assets are not chosen in place of the app's own APK.
        assertEquals(
            "app-release.apk",
            UpdatePolicy.selectApkAsset(
                listOf(asset("Other_v1.0.1_arm64-v8a.apk"), asset("app-release.apk")),
                listOf("arm64-v8a"),
                "Mithaq",
            )?.name,
        )
        assertNull(
            UpdatePolicy.selectApkAsset(
                listOf(asset("Mithaq_v1.0.1_arm64-v8a.apk")),
                listOf("x86_64"),
                "Mithaq",
            ),
        )
    }

    @Test
    fun apkDownloadPrefersSafeGitHubAssetUrlAndFallsBackToTagDownload() {
        assertEquals(
            "https://github.com/IamFaizanKhalid/Mithaq/releases/download/v1.0.0/app-release.apk",
            UpdatePolicy.apkDownloadUrl(
                "https://github.com/IamFaizanKhalid/Mithaq/releases/download/v1.0.0/app-release.apk",
                "v1.0.0",
            ),
        )
        for (bad in listOf(
            "",
            "http://github.com/IamFaizanKhalid/Mithaq/releases/download/v1.0.0/app-release.apk",
            "https://example.test/app-release.apk",
            "https://github.com/evil page/app-release.apk",
        )) {
            assertEquals(
                "https://github.com/IamFaizanKhalid/Mithaq/releases/download/v1.0.0/app-release.apk",
                UpdatePolicy.apkDownloadUrl(bad, "v1.0.0"),
            )
        }
        assertEquals(
            "https://github.com/IamFaizanKhalid/Mithaq/releases/download/0.18.0-beta%2B1/app-release.apk",
            UpdatePolicy.apkDownloadUrl(null, "0.18.0-beta+1"),
        )
    }
}
