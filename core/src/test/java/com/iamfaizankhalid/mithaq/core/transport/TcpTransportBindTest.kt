package com.iamfaizankhalid.mithaq.core.transport

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TcpTransportBindTest {
    private val sockets = mutableListOf<java.net.ServerSocket>()

    @After
    fun tearDown() {
        sockets.forEach { runCatching { it.close() } }
        sockets.clear()
    }

    /**
     * The optional IPv4 companion socket must only share the preferred port.
     * Regression: bindAll() used to retry that second bind on port 0, leaving a
     * second wildcard listener on a random ephemeral port on dual-stack devices.
     */
    @Test
    fun optionalIpv4BindNeverGetsAnEphemeralPort() {
        val bound = TcpTransport().bindAll(desiredPort = 0)
        sockets += bound
        assertTrue("at least the primary wildcard listener is bound", bound.isNotEmpty())
        val ports = bound.map { it.localPort }.toSet()
        assertEquals("all wildcard listeners must share one port", 1, ports.size)
        assertTrue("listener port must not be zero", ports.single() > 0)
    }
}
