package com.iamfaizankhalid.mithaq.core.discovery

import android.content.Context
import com.iamfaizankhalid.mithaq.core.contacts.ContactStore
import com.iamfaizankhalid.mithaq.core.contacts.Endpoint
import com.iamfaizankhalid.mithaq.core.identity.Identity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface

data class DiscoveredPeer(
    val contactId: String,
    val displayName: String,
    val endpoint: Endpoint,
    val lastSeenEpochMs: Long,
)

/**
 * On-demand LAN discovery.
 *
 * The listener is passive: it answers probes but never scans, broadcasts or
 * polls on its own. A probe is only sent when the user or an application asks
 * for a specific contact (or explicitly requests a scan).
 */
class LanDiscovery(
    private val identity: Identity,
    private val localDisplayName: () -> String,
    private val tcpPort: () -> Int,
    private val contacts: ContactStore,
    private val log: (String) -> Unit,
) {
    @Volatile
    private var socket: DatagramSocket? = null

    @Volatile
    private var running = false

    private val discovered = LinkedHashMap<String, DiscoveredPeer>()

    fun start() {
        if (running) return
        val datagram = runCatching {
            DatagramSocket(null).apply {
                reuseAddress = true
                broadcast = true
                bind(InetSocketAddress(DISCOVERY_PORT))
            }
        }.getOrElse {
            log("discovery: could not bind UDP $DISCOVERY_PORT (${it.message})")
            return
        }
        socket = datagram
        running = true
        Thread({ receiveLoop(datagram) }, "mithaq-discovery").apply {
            isDaemon = true
            start()
        }
        log("discovery: listening on UDP $DISCOVERY_PORT")
    }

    fun stop() {
        running = false
        runCatching { socket?.close() }
        socket = null
    }

    fun known(): List<DiscoveredPeer> = synchronized(discovered) { discovered.values.toList() }

    /**
     * Sends a bounded probe round. Returns every peer that answered, including
     * peers that are not in the contact book (useful for explicit scans).
     */
    suspend fun probe(
        timeoutMs: Long = 3_000,
        targetContactId: String? = null,
    ): List<DiscoveredPeer> = withContext(Dispatchers.IO) {
        val datagram = socket ?: return@withContext emptyList()
        val target = targetContactId?.let { contacts.get(it) }
        val packet = "MTHQ-DISC-1:${identity.contactId}".toByteArray(Charsets.US_ASCII)
        val started = System.currentTimeMillis()
        var nextProbe = 0L
        while (System.currentTimeMillis() - started < timeoutMs) {
            val now = System.currentTimeMillis()
            if (now >= nextProbe) {
                sendProbe(datagram, packet, target?.lastEndpoint)
                nextProbe = now + PROBE_INTERVAL_MS
            }
            delay(50)
            if (targetContactId != null) {
                synchronized(discovered) {
                    val found = discovered[targetContactId]
                    if (found != null && found.lastSeenEpochMs >= started) {
                        return@withContext listOf(found)
                    }
                }
            }
        }
        synchronized(discovered) {
            discovered.values
                .filter { it.lastSeenEpochMs >= started }
                .filter { targetContactId == null || it.contactId == targetContactId }
        }
    }

    private fun sendProbe(socket: DatagramSocket, packet: ByteArray, known: Endpoint?) {
        val destinations = LinkedHashMap<String, InetAddress>()
        broadcastAddresses().forEach { destinations[it.hostAddress ?: ""] = it }
        if (known != null) {
            runCatching { InetAddress.getByName(known.host) }
                .getOrNull()
                ?.let { destinations[it.hostAddress ?: ""] = it }
        }
        destinations.values.forEach { address ->
            runCatching {
                socket.send(DatagramPacket(packet, packet.size, address, DISCOVERY_PORT))
            }.onFailure { log("discovery: probe failed (${it.message})") }
        }
    }

    private fun receiveLoop(socket: DatagramSocket) {
        val buffer = ByteArray(2048)
        while (running && !socket.isClosed) {
            val packet = DatagramPacket(buffer, buffer.size)
            val received = runCatching { socket.receive(packet); true }.getOrDefault(false)
            if (!received) continue
            val text = String(packet.data, packet.offset, packet.length, Charsets.UTF_8)
            when {
                text.startsWith(PROBE_PREFIX) -> handleProbe(socket, packet, text.removePrefix(PROBE_PREFIX))
                text.startsWith(RESPONSE_PREFIX) -> handleResponse(packet, text.removePrefix(RESPONSE_PREFIX))
            }
        }
    }

    private fun handleProbe(socket: DatagramSocket, packet: DatagramPacket, body: String) {
        val contactId = body.trim()
        if (contactId.isEmpty() || contactId == identity.contactId) return
        // Only answer peers that are known contacts. An unknown sender learns
        // nothing from us, which keeps the platform quiet and non-discoverable
        // to arbitrary devices.
        if (contacts.get(contactId) == null) return
        val response = JSONObject()
            .put("id", identity.contactId)
            .put("name", localDisplayName())
            .put("port", tcpPort())
            .toString()
        val bytes = (RESPONSE_PREFIX + response).toByteArray(Charsets.UTF_8)
        runCatching {
            socket.send(DatagramPacket(bytes, bytes.size, packet.address, packet.port))
        }
    }

    private fun handleResponse(packet: DatagramPacket, body: String) {
        val json = runCatching { JSONObject(body) }.getOrNull() ?: return
        val contactId = json.optString("id")
        if (contactId.isEmpty() || contactId == identity.contactId) return
        val port = json.optInt("port", 0)
        if (port <= 0) return
        val host = packet.address.hostAddress ?: return
        val peer = DiscoveredPeer(
            contactId = contactId,
            displayName = json.optString("name", contactId),
            endpoint = Endpoint(host, port),
            lastSeenEpochMs = System.currentTimeMillis(),
        )
        synchronized(discovered) { discovered[contactId] = peer }
        if (contacts.get(contactId) != null) {
            contacts.updateEndpoint(contactId, peer.endpoint)
            log("discovery: found ${peer.displayName} at ${peer.endpoint.label()}")
        }
    }

    private fun broadcastAddresses(): List<InetAddress> {
        val addresses = LinkedHashSet<InetAddress>()
        runCatching { InetAddress.getByName("255.255.255.255") }.getOrNull()?.let(addresses::add)
        runCatching {
            NetworkInterface.getNetworkInterfaces().toList().forEach { network ->
                if (!network.isUp || network.isLoopback) return@forEach
                network.interfaceAddresses.forEach { address ->
                    address.broadcast?.let(addresses::add)
                }
            }
        }
        return addresses.toList()
    }

    companion object {
        const val DISCOVERY_PORT = 47820
        private const val PROBE_PREFIX = "MTHQ-DISC-1:"
        private const val RESPONSE_PREFIX = "MTHQ-RESP-1:"
        private const val PROBE_INTERVAL_MS = 600L
    }
}
