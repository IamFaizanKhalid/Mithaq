package com.iamfaizankhalid.mithaq.core.net

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class NatDiagnosticsServiceTest {
    private val server = StunServer("stun.example.test", 3478)

    @Test
    fun disabledStunSendsNoRequests() = runBlocking {
        val probe = FakeProbe { success(it) }
        val result = NatDiagnosticsService(probe).run(
            enabled = false,
            servers = listOf(server),
            selected = server,
            localAddresses = listOf("192.168.1.20"),
        )
        assertEquals(0, probe.calls.get())
        assertFalse(result.enabled)
        assertEquals("STUN is disabled", result.nat)
        assertTrue(result.sources.contains("Local network inspection"))
    }

    @Test
    fun enabledStunReportsPublicAddressAndEstimatedNat() = runBlocking {
        val probe = FakeProbe { success(it) }
        val result = NatDiagnosticsService(probe).run(
            enabled = true,
            servers = listOf(server),
            selected = server,
            localAddresses = listOf("192.168.1.20"),
        )
        assertTrue(probe.calls.get() > 0)
        assertTrue(result.enabled)
        assertEquals("203.0.113.9", result.publicAddress)
        assertEquals(54321, result.publicPort)
        assertTrue(result.mappingDiffers == true)
        assertTrue(result.nat.contains("Behind NAT"))
        assertEquals(NatConfidence.CONFIRMED, result.natConfidence)
        assertTrue(result.udp.contains("Reachable"))
    }

    @Test
    fun sharedAddressIsReportedAsConfirmedCgnat() = runBlocking {
        val probe = FakeProbe { success(it, host = "100.64.5.7") }
        val result = NatDiagnosticsService(probe).run(
            enabled = true,
            servers = listOf(server),
            selected = server,
            localAddresses = listOf("192.168.1.20"),
        )
        assertTrue(result.nat.contains("Carrier-grade"))
        assertEquals(NatConfidence.CONFIRMED, result.natConfidence)
    }

    @Test
    fun sharedLocalAddressIsConfirmedCgnat() = runBlocking {
        val probe = FakeProbe { success(it, host = "203.0.113.9") }
        val result = NatDiagnosticsService(probe).run(
            enabled = true,
            servers = listOf(server),
            selected = server,
            localAddresses = listOf("100.72.4.9"),
        )
        assertTrue(result.nat.contains("Carrier-grade"))
        assertEquals(NatConfidence.CONFIRMED, result.natConfidence)
    }

    @Test
    fun differentServersAreReportedAsInconsistent() = runBlocking {
        val second = StunServer("stun2.example.test", 3478)
        val probe = FakeProbe { target ->
            if (target.label() == server.label()) {
                success(target, host = "203.0.113.9")
            } else {
                success(target, host = "203.0.113.10")
            }
        }
        val result = NatDiagnosticsService(probe).run(
            enabled = true,
            servers = listOf(server, second),
            selected = server,
            localAddresses = listOf("192.168.1.20"),
        )
        assertEquals(false, result.consistent)
        assertTrue(result.nat.contains("different public addresses"))
    }

    @Test
    fun failedServerIsUnavailableNotAConnectivityClaim() = runBlocking {
        val probe = FakeProbe { target ->
            StunBinding(target, null, null, null, null, 0, "No STUN response")
        }
        val result = NatDiagnosticsService(probe).run(
            enabled = true,
            servers = listOf(server),
            selected = server,
            localAddresses = listOf("192.168.1.20"),
        )
        assertEquals(null, result.publicAddress)
        assertNotNull(result.error)
        assertEquals(NatConfidence.UNKNOWN, result.natConfidence)
        assertFalse(result.nat.contains("direct"))
    }

    @Test
    fun behaviourUsesServerWithAlternateAddress() = runBlocking {
        val second = StunServer("stun2.example.test", 3478)
        val behaviorServer = java.util.concurrent.atomic.AtomicReference<StunServer>()
        val probe = object : StunProbe {
            override fun bind(server: StunServer, timeoutMs: Long): StunBinding =
                success(server).copy(
                    otherAddress = if (server.label() == second.label()) {
                        StunAddress("198.51.100.8", 3479)
                    } else {
                        null
                    },
                )

            override fun behavior(server: StunServer, timeoutMs: Long): StunBehavior {
                behaviorServer.set(server)
                return behavior()
            }
        }
        NatDiagnosticsService(probe).run(
            enabled = true,
            servers = listOf(server, second),
            selected = server,
            localAddresses = listOf("192.168.1.20"),
        )
        assertEquals(second.label(), behaviorServer.get()?.label())
    }

    @Test
    fun cancelStopsFurtherProbes() = runBlocking {
        val firstStarted = CountDownLatch(1)
        val release = CountDownLatch(1)
        val calls = AtomicInteger()
        val probe = object : StunProbe {
            override fun bind(server: StunServer, timeoutMs: Long): StunBinding {
                val count = calls.incrementAndGet()
                if (count == 1) {
                    firstStarted.countDown()
                    release.await(2, TimeUnit.SECONDS)
                }
                return success(server)
            }

            override fun behavior(server: StunServer, timeoutMs: Long): StunBehavior =
                behavior()
        }
        val service = NatDiagnosticsService(probe)
        val servers = listOf(server, StunServer("stun2.example.test", 3478), StunServer("stun3.example.test", 3478))
        val job = launch(Dispatchers.Default) {
            service.run(
                enabled = true,
                servers = servers,
                selected = server,
                localAddresses = listOf("192.168.1.20"),
            )
        }
        assertTrue(firstStarted.await(2, TimeUnit.SECONDS))
        service.cancel()
        release.countDown()
        job.join()
        assertEquals(1, calls.get())
    }

    private fun success(
        server: StunServer,
        host: String = "203.0.113.9",
    ): StunBinding = StunBinding(
        server = server,
        local = StunAddress("192.168.1.20", 45678),
        mapped = StunAddress(host, 54321),
        otherAddress = null,
        responseOrigin = StunAddress(host, 3478),
        rttMs = 12,
    )

    private fun behavior(): StunBehavior = StunBehavior(
        mapping = "Not determined",
        mappingConfidence = NatConfidence.UNKNOWN,
        filtering = "Not determined",
        filteringConfidence = NatConfidence.UNKNOWN,
        hairpinning = "Not tested",
        hairpinConfidence = NatConfidence.UNKNOWN,
    )

    private class FakeProbe(
        private val handler: (StunServer) -> StunBinding,
    ) : StunProbe {
        val calls = AtomicInteger()
        override fun bind(server: StunServer, timeoutMs: Long): StunBinding {
            calls.incrementAndGet()
            return handler(server)
        }

        override fun behavior(server: StunServer, timeoutMs: Long): StunBehavior = StunBehavior(
            mapping = "Not determined",
            mappingConfidence = NatConfidence.UNKNOWN,
            filtering = "Not determined",
            filteringConfidence = NatConfidence.UNKNOWN,
            hairpinning = "Not tested",
            hairpinConfidence = NatConfidence.UNKNOWN,
        )
    }
}
