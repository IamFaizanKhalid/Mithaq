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
    fun assetSelectionPrefersReleaseThenFallsBackToDebug() {
        val debug = ReleaseAsset("app-debug.apk", "https://example.test/debug")
        val release = ReleaseAsset("app-release.apk", "https://example.test/release")
        assertEquals(release, UpdatePolicy.selectAsset(listOf(debug, release)))
        assertEquals(debug, UpdatePolicy.selectAsset(listOf(debug)))
        assertEquals(
            "APP-RELEASE.APK",
            UpdatePolicy.selectAsset(
                listOf(ReleaseAsset("APP-RELEASE.APK", "https://example.test/release")),
            )?.name,
        )
        assertNull(
            UpdatePolicy.selectAsset(
                listOf(ReleaseAsset("app-unsigned.apk", "https://example.test/unsigned")),
            ),
        )
    }
}
