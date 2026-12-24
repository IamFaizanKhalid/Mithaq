package com.iamfaizankhalid.mithaq

import android.content.Context
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DhtSettingsTest {
    @get:Rule
    val compose = createAndroidComposeRule<MainActivity>()

    @Test
    fun unifiedNodesSupportMultiSelectWithDefaultBitTorrentAndGuards() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val prefs = context.getSharedPreferences("mithaq_dht", Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
        compose.waitForIdle()

        // Settings -> Internet -> DHT.
        compose.onNodeWithText("Settings").performClick()
        compose.waitForIdle()
        compose.onAllNodes(hasScrollAction())[0]
            .performScrollToNode(hasText("Internet"))
        compose.onNodeWithText("Internet").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("DHT").performClick()
        compose.waitForIdle()

        val dhtList = compose.onAllNodes(hasScrollAction())[1]
        val bittorrent = "router.bittorrent.com:6881"
        val utorrent = "router.utorrent.com:6881"
        dhtList.performScrollToNode(hasText(bittorrent))
        compose.onNode(hasText(bittorrent) and isToggleable()).assertIsOn()
        compose.onNode(hasText(utorrent) and isToggleable()).assertIsOff()

        // Selecting another node keeps both selected.
        compose.onNode(hasText(utorrent) and isToggleable()).performClick()
        compose.waitForIdle()
        compose.onNode(hasText(bittorrent) and isToggleable()).assertIsOn()
        compose.onNode(hasText(utorrent) and isToggleable()).assertIsOn()
        assertEquals(
            setOf(bittorrent, utorrent),
            selected(prefs),
        )

        // Unselecting the first leaves the second selected.
        compose.onNode(hasText(bittorrent) and isToggleable()).performClick()
        compose.waitForIdle()
        compose.onNode(hasText(bittorrent) and isToggleable()).assertIsOff()
        compose.onNode(hasText(utorrent) and isToggleable()).assertIsOn()
        assertEquals(setOf(utorrent), selected(prefs))

        // The last selected node cannot be unselected.
        compose.onNode(hasText(utorrent) and isToggleable()).performClick()
        compose.waitForIdle()
        compose.onNode(hasText(utorrent) and isToggleable()).assertIsOn()
        assertEquals(setOf(utorrent), selected(prefs))
        compose.onNodeWithText("At least one node must stay selected").assertExists()

        // The last selected node cannot be removed either.
        compose.onNodeWithContentDescription("Remove $utorrent").performClick()
        compose.waitForIdle()
        compose.onNode(hasText(utorrent) and isToggleable()).assertIsOn()
        assertEquals(setOf(utorrent), selected(prefs))

        // Add and auto-select a custom node.
        val custom = "dht.example.com:6999"
        dhtList.performScrollToNode(hasSetTextAction())
        // Dismiss the snackbar by waiting for its timeout.
        compose.mainClock.advanceTimeBy(5_000)
        compose.onNode(hasSetTextAction()).performTextInput(custom)
        compose.onNodeWithText("Add node").performClick()
        compose.waitForIdle()
        dhtList.performScrollToNode(hasText(custom))
        compose.onNode(hasText(custom) and isToggleable()).assertIsOn()
        assertEquals(setOf(utorrent, custom), selected(prefs))

        // Custom nodes are removable like any other node.
        compose.onNodeWithContentDescription("Remove $custom").performClick()
        compose.waitForIdle()
        assertEquals(setOf(utorrent), selected(prefs))
        assertEquals(
            listOf(
                "router.bittorrent.com:6881",
                "router.utorrent.com:6881",
                "dht.transmissionbt.com:6881",
                "dht.libtorrent.org:25401",
                "router.bitcomet.com:6881",
            ),
            nodes(prefs),
        )

        // Restore the default selection so the device keeps BitTorrent only.
        dhtList.performScrollToNode(hasText(bittorrent))
        compose.onNode(hasText(bittorrent) and isToggleable()).performClick()
        compose.waitForIdle()
        compose.onNode(hasText(utorrent) and isToggleable()).performClick()
        compose.waitForIdle()
        compose.onNode(hasText(bittorrent) and isToggleable()).assertIsOn()
        compose.onNode(hasText(utorrent) and isToggleable()).assertIsOff()
        assertEquals(setOf(bittorrent), selected(prefs))
        // Leave the persisted state equivalent to a fresh install.
        prefs.edit().clear().commit()
    }

    private fun selected(prefs: android.content.SharedPreferences): Set<String> =
        strings(prefs.getString("selected", "[]")).toSet()

    private fun nodes(prefs: android.content.SharedPreferences): List<String> =
        strings(prefs.getString("nodes", "[]"))

    private fun strings(value: String?): List<String> {
        val array = JSONArray(value ?: "[]")
        return (0 until array.length()).map { array.optString(it) }
    }
}
