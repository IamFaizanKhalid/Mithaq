package com.iamfaizankhalid.mithaq.core.session

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TransportPreferenceTest {
    @Test
    fun lanPathsOutrankIrohP2p() {
        listOf(
            PeerTransport.WI_FI,
            PeerTransport.WIFI_AWARE,
            PeerTransport.WIFI_DIRECT,
        ).forEach { local ->
            assertTrue(
                "$local should beat Iroh",
                shouldPreferTransport(
                    candidate = local,
                    current = PeerTransport.IROH,
                    streamsActive = false,
                ),
            )
            assertTrue(
                "$local should beat Iroh during active streams",
                shouldPreferTransport(
                    candidate = local,
                    current = PeerTransport.IROH,
                    streamsActive = true,
                ),
            )
            assertFalse(
                "Iroh should not supersede $local",
                shouldPreferTransport(
                    candidate = PeerTransport.IROH,
                    current = local,
                    streamsActive = false,
                ),
            )
        }
    }

    @Test
    fun irohP2pBeatsBluetoothEvenWhenIdle() {
        assertTrue(
            shouldPreferTransport(
                candidate = PeerTransport.IROH,
                current = PeerTransport.BLUETOOTH,
                streamsActive = false,
            ),
        )
        assertFalse(
            shouldPreferTransport(
                candidate = PeerTransport.BLUETOOTH,
                current = PeerTransport.IROH,
                streamsActive = false,
            ),
        )
    }

    @Test
    fun bluetoothBeatsRelayOnlyWhenIdle() {
        assertTrue(
            shouldPreferTransport(
                candidate = PeerTransport.BLUETOOTH,
                current = PeerTransport.RELAY,
                streamsActive = false,
            ),
        )
        assertFalse(
            shouldPreferTransport(
                candidate = PeerTransport.RELAY,
                current = PeerTransport.BLUETOOTH,
                streamsActive = false,
            ),
        )
        assertTrue(
            shouldPreferTransport(
                candidate = PeerTransport.RELAY,
                current = PeerTransport.BLUETOOTH,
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
    fun bluetoothNeverSupersedesInternetDuringActiveStreams() {
        listOf(
            PeerTransport.IROH,
            PeerTransport.TCP,
            PeerTransport.RELAY,
        ).forEach { internet ->
            assertFalse(
                "Bluetooth must not supersede $internet during streams",
                shouldPreferTransport(
                    candidate = PeerTransport.BLUETOOTH,
                    current = internet,
                    streamsActive = true,
                ),
            )
            assertTrue(
                "$internet should supersede Bluetooth during streams",
                shouldPreferTransport(
                    candidate = internet,
                    current = PeerTransport.BLUETOOTH,
                    streamsActive = true,
                ),
            )
        }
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
                current = PeerTransport.TCP,
                streamsActive = true,
            ),
        )
        assertTrue(
            shouldPreferTransport(
                candidate = PeerTransport.IROH,
                current = PeerTransport.RELAY,
                streamsActive = true,
            ),
        )
        assertTrue(
            shouldPreferTransport(
                candidate = PeerTransport.TCP,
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

    @Test
    fun lanOrderingStaysWiFiAwareDirect() {
        assertTrue(
            shouldPreferTransport(
                candidate = PeerTransport.WI_FI,
                current = PeerTransport.WIFI_DIRECT,
                streamsActive = false,
            ),
        )
        assertTrue(
            shouldPreferTransport(
                candidate = PeerTransport.WIFI_AWARE,
                current = PeerTransport.WIFI_DIRECT,
                streamsActive = false,
            ),
        )
        assertTrue(
            shouldPreferTransport(
                candidate = PeerTransport.WI_FI,
                current = PeerTransport.WIFI_AWARE,
                streamsActive = false,
            ),
        )
    }
}
