package com.iamfaizankhalid.mithaq.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ConnectionSuspensionPolicyTest {
    @Test
    fun suspendedSwitchBlocksAllConnectionOperations() {
        assertFalse(
            ConnectionSuspensionPolicy.connectionsAllowed(
                started = true,
                identityLocked = false,
                suspended = true,
            ),
        )
        assertTrue(
            ConnectionSuspensionPolicy.connectionsAllowed(
                started = true,
                identityLocked = false,
                suspended = false,
            ),
        )
        assertFalse(
            ConnectionSuspensionPolicy.connectionsAllowed(
                started = false,
                identityLocked = false,
                suspended = false,
            ),
        )
        assertFalse(
            ConnectionSuspensionPolicy.connectionsAllowed(
                started = true,
                identityLocked = true,
                suspended = false,
            ),
        )
    }

    @Test
    fun approvedAppIsSuspendedWhileSuspendedButPendingAndRevokedKeepMeaning() {
        assertEquals(
            3,
            ConnectionSuspensionPolicy.applicationState(
                suspended = true,
                revoked = false,
                approved = true,
                registered = 0,
                unavailable = 1,
                pending = 2,
                suspendedState = 3,
            ),
        )
        assertEquals(
            0,
            ConnectionSuspensionPolicy.applicationState(
                suspended = false,
                revoked = false,
                approved = true,
                registered = 0,
                unavailable = 1,
                pending = 2,
                suspendedState = 3,
            ),
        )
        assertEquals(
            2,
            ConnectionSuspensionPolicy.applicationState(
                suspended = true,
                revoked = false,
                approved = false,
                registered = 0,
                unavailable = 1,
                pending = 2,
                suspendedState = 3,
            ),
        )
        assertEquals(
            1,
            ConnectionSuspensionPolicy.applicationState(
                suspended = false,
                revoked = true,
                approved = true,
                registered = 0,
                unavailable = 1,
                pending = 2,
                suspendedState = 3,
            ),
        )
    }

    @Test
    fun suspendedReachabilityReportsUnreachable() {
        assertEquals(
            1,
            ConnectionSuspensionPolicy.reachability(
                suspended = true,
                current = 3,
                unreachable = 1,
            ),
        )
        assertEquals(
            3,
            ConnectionSuspensionPolicy.reachability(
                suspended = false,
                current = 3,
                unreachable = 1,
            ),
        )
    }
}
