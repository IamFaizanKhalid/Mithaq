package com.iamfaizankhalid.mithaq.core.session

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TransportPreferenceTest {
    @Test
    fun bluetoothBeatsInternetWhenIdle() {
        assertTrue(
            shouldPreferTransport(
                candidate = PeerTransport.BLUETOOTH,
                current = PeerTransport.IROH,
                streamsActive = false,
            ),
        )
        assertFalse(
            shouldPreferTransport(
                candidate = PeerTransport.IROH,
                current = PeerTransport.BLUETOOTH,
                streamsActive = false,
            ),
        )
    }

    @Test
    fun bluetoothNeverSupersedesInternetDuringActiveStreams() {
        assertFalse(
            shouldPreferTransport(
                candidate = PeerTransport.BLUETOOTH,
                current = PeerTransport.IROH,
                streamsActive = true,
            ),
        )
        assertFalse(
            shouldPreferTransport(
                candidate = PeerTransport.BLUETOOTH,
                current = PeerTransport.RELAY,
                streamsActive = true,
            ),
        )
    }

    @Test
    fun routedPathSupersedesBluetoothDuringActiveStreams() {
        assertTrue(
            shouldPreferTransport(
                candidate = PeerTransport.IROH,
                current = PeerTransport.BLUETOOTH,
                streamsActive = true,
            ),
        )
        assertTrue(
            shouldPreferTransport(
                candidate = PeerTransport.RELAY,
                current = PeerTransport.BLUETOOTH,
                streamsActive = true,
            ),
        )
    }

    @Test
    fun internetRankingIsUnchangedDuringActiveStreams() {
        assertTrue(
            shouldPreferTransport(
                candidate = PeerTransport.IROH,
                current = PeerTransport.RELAY,
                streamsActive = true,
            ),
        )
        assertFalse(
            shouldPreferTransport(
                candidate = PeerTransport.RELAY,
                current = PeerTransport.IROH,
                streamsActive = true,
            ),
        )
        assertFalse(
            shouldPreferTransport(
                candidate = PeerTransport.IROH,
                current = PeerTransport.WI_FI,
                streamsActive = true,
            ),
        )
    }
}
