package com.iamfaizankhalid.mithaq.core.dht

import com.iamfaizankhalid.mithaq.core.contacts.Endpoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class KademliaDhtTest {
    private val config = DhtConfig(
        requestTimeoutMs = 700,
        requestRetries = 0,
        lookupTimeoutMs = 4_000,
        recordTtlMs = 30_000,
        maxRecordTtlMs = 60_000,
        maintenanceMs = 60_000,
        clockSkewMs = 0,
        allowPrivateAddresses = true,
    )

    private fun key(value: Int): ByteArray = ByteArray(32) { value.toByte() }

    @Test
    fun nodesBootstrapPublishAndFindAPeerRecord() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val first = KademliaDht(
            scope = scope,
            selfPublicKey = key(1),
            config = config,
            addressProvider = { listOf(Endpoint("127.0.0.1", 47_821)) },
        )
        val second = KademliaDht(
            scope = scope,
            selfPublicKey = key(2),
            config = config,
            addressProvider = { listOf(Endpoint("127.0.0.1", 47_822)) },
        )
        val third = KademliaDht(
            scope = scope,
            selfPublicKey = key(3),
            config = config,
            addressProvider = { listOf(Endpoint("127.0.0.1", 47_823)) },
        )
        try {
            first.start(emptyList())
            val firstPort = first.status().udpPort
            assertTrue(firstPort > 0)
            second.start(listOf(Endpoint("127.0.0.1", firstPort)))
            third.start(listOf(Endpoint("127.0.0.1", firstPort)))

            assertTrue(second.refreshNow())
            assertTrue(third.refreshNow())
            delay(200)

            assertTrue(second.publishSelf() > 0)
            delay(200)

            val peer = third.lookup(key(2))
            assertNotNull(peer)
            assertEquals(
                com.iamfaizankhalid.mithaq.core.identity.ContactId.fromPublicKey(key(2)),
                peer!!.contactId,
            )
            assertTrue(peer.endpoints.any { it.port == 47_822 })
            assertNull(peer.irohTicket)

            val missing = third.lookup(key(99))
            assertNull(missing)
        } finally {
            first.stop()
            second.stop()
            third.stop()
            scope.cancel()
        }
    }

    @Test
    fun lookupBeforeStartIsQuietlyUnavailable() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val node = KademliaDht(scope, key(4), config)
        try {
            assertNull(node.lookup(key(5)))
            assertFalse(node.isRunning())
        } finally {
            node.stop()
            scope.cancel()
        }
    }

    @Test
    fun publishingWithoutAnAddressIsRefused() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val node = KademliaDht(
            scope = scope,
            selfPublicKey = key(5),
            config = config.copy(allowPrivateAddresses = false),
            addressProvider = { emptyList() },
        )
        try {
            node.start(emptyList())
            assertEquals(0, node.publishSelf())
            assertTrue(node.status().lastError.orEmpty().contains("no public address"))
        } finally {
            node.stop()
            scope.cancel()
        }
    }

}
