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
}
