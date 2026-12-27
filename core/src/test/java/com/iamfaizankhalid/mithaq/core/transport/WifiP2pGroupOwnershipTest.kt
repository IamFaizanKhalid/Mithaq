package com.iamfaizankhalid.mithaq.core.transport

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WifiP2pGroupOwnershipTest {
    private val ours = OwnedP2pGroup("DIRECT-Ab-AndroidShare_1234", isGroupOwner = true)

    @Test
    fun `group formed during our connect is claimed with its exact identity`() {
        val snapshot = P2pGroupSnapshot("DIRECT-Ab-AndroidShare_1234", isGroupOwner = false)

        assertEquals(
            OwnedP2pGroup("DIRECT-Ab-AndroidShare_1234", isGroupOwner = false),
            WifiP2pGroupOwnership.claim(snapshot, ownConnectAttemptActive = true),
        )
    }

    @Test
    fun `group observed outside our connect is never claimed`() {
        val snapshot = P2pGroupSnapshot("DIRECT-Ab-AndroidShare_1234", isGroupOwner = true)

        assertNull(WifiP2pGroupOwnership.claim(snapshot, ownConnectAttemptActive = false))
    }

    @Test
    fun `group without a name and null snapshot cannot be claimed`() {
        assertNull(
            WifiP2pGroupOwnership.claim(
                P2pGroupSnapshot(null, isGroupOwner = true),
                ownConnectAttemptActive = true,
            ),
        )
        assertNull(
            WifiP2pGroupOwnership.claim(
                P2pGroupSnapshot("   ", isGroupOwner = true),
                ownConnectAttemptActive = true,
            ),
        )
        assertNull(WifiP2pGroupOwnership.claim(null, ownConnectAttemptActive = true))
    }

    @Test
    fun `only the exact recorded group matches`() {
        assertTrue(
            WifiP2pGroupOwnership.matches(
                P2pGroupSnapshot(ours.networkName, ours.isGroupOwner),
                ours,
            ),
        )
        assertFalse(
            WifiP2pGroupOwnership.matches(
                P2pGroupSnapshot("DIRECT-xY-Chromecast", ours.isGroupOwner),
                ours,
            ),
        )
        assertFalse(
            WifiP2pGroupOwnership.matches(
                P2pGroupSnapshot("DIRECT-Ab-AndroidShare_12345", ours.isGroupOwner),
                ours,
            ),
        )
    }

    @Test
    fun `a group with the same name but a different owner role does not match`() {
        assertFalse(
            WifiP2pGroupOwnership.matches(
                P2pGroupSnapshot(ours.networkName, isGroupOwner = false),
                ours,
            ),
        )
    }

    @Test
    fun `foreign and missing snapshots never match`() {
        assertFalse(
            WifiP2pGroupOwnership.matches(
                P2pGroupSnapshot("DIRECT-xY-Cast", isGroupOwner = true),
                ours,
            ),
        )
        assertFalse(WifiP2pGroupOwnership.matches(null, ours))
        assertFalse(
            WifiP2pGroupOwnership.matches(
                P2pGroupSnapshot(ours.networkName, ours.isGroupOwner),
                null,
            ),
        )
    }

    @Test
    fun `stale teardown cannot clear a newer ownership marker`() {
        val newer = OwnedP2pGroup("DIRECT-Ab-AndroidShare_9999", isGroupOwner = true)

        assertTrue(WifiP2pGroupOwnership.shouldClear(ours, ours.copy()))
        assertFalse(WifiP2pGroupOwnership.shouldClear(newer, ours))
        assertFalse(WifiP2pGroupOwnership.shouldClear(null, ours))
        assertFalse(WifiP2pGroupOwnership.shouldClear(ours, null))
    }
}
