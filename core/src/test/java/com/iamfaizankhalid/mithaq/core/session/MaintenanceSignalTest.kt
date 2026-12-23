package com.iamfaizankhalid.mithaq.core.session

import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MaintenanceSignalTest {
    @Test
    fun closedSignalStopsMaintenanceWithoutThrowing() = runBlocking {
        val signal = Channel<Unit>(Channel.CONFLATED)
        signal.close()

        assertFalse(awaitMaintenanceSignal(signal, 10_000L))
    }

    @Test
    fun wakeSignalKeepsMaintenanceRunning() = runBlocking {
        val signal = Channel<Unit>(Channel.CONFLATED)
        signal.trySend(Unit)

        assertTrue(awaitMaintenanceSignal(signal, 10_000L))
    }

    @Test
    fun timeoutKeepsMaintenanceRunning() = runBlocking {
        val signal = Channel<Unit>(Channel.CONFLATED)

        assertTrue(awaitMaintenanceSignal(signal, 1L))
    }
}
