package com.iamfaizankhalid.mithaq.core.discovery

import android.content.Context
import android.util.Base64
import com.iamfaizankhalid.mithaq.core.contacts.ContactStore
import com.iamfaizankhalid.mithaq.core.contacts.Endpoint
import com.iamfaizankhalid.mithaq.core.identity.ContactId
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
import java.util.concurrent.ConcurrentHashMap

data class DiscoveredPeer(
    val contactId: String,
    val displayName: String,
    val endpoint: Endpoint,
    val lastSeenEpochMs: Long,
    val publicKeyBase64: String,
    val deviceKind: String = "",
)

/**
 * LAN discovery.
 *
 * The listener is passive: it answers probes but never scans on its own. While
 * the user has a nearby-devices screen open, the UI sends a periodic announce
 * probe; peers that are visible answer with an unsigned identity card (id,
 * name, key, TCP port). The key is pinned into the contact book only when the
 * user adds the peer, and the Noise handshake authenticates it afterwards.
 *
 * A device answers unknown peers only while it is discoverable; otherwise only
 * known contacts are answered.
 */
class LanDiscovery(
    private val identity: Identity,
    private val localDisplayName: () -> String,
    private val localDeviceKind: () -> String = { "" },
    private val tcpPort: () -> Int,
    private val contacts: ContactStore,
    private val discoverable: () -> Boolean = { true },
    private val onDiscovered: () -> Unit = {},
    private val externalPort: () -> Int = { 0 },
    private val externalHost: () -> String? = { null },
    private val log: (String) -> Unit,
) {
    @Volatile
    private var socket: DatagramSocket? = null

    @Volatile
    private var running = false

    private val discovered = LinkedHashMap<String, DiscoveredPeer>()

    /**
     * Endpoints learned from a peer's probe. Across routers the probe source
     * address is the peer's public address and the probe carries the port the
     * peer mapped for Mithaq, which gives a usable return path even though
     * broadcast discovery cannot cross the router.
     */
    private val returnEndpoints = ConcurrentHashMap<String, TimedEndpoint>()

    private data class TimedEndpoint(val endpoint: Endpoint, val atEpochMs: Long)

    fun returnEndpoint(contactId: String): Endpoint? {
        val entry = returnEndpoints[contactId] ?: return null
        if (System.currentTimeMillis() - entry.atEpochMs > RETURN_ENDPOINT_TTL_MS) {
            returnEndpoints.remove(contactId, entry)
            return null
        }
        return entry.endpoint
    }

    /** Contact IDs that probed us recently, with a small hard cap. */
    private val probers = object : LinkedHashMap<String, Long>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Long>?): Boolean =
            size > 256
    }

    fun sawRecently(contactId: String, withinMs: Long = PROBER_TTL_MS): Boolean =
        synchronized(probers) {
            val at = probers[contactId] ?: return false
            System.currentTimeMillis() - at <= withinMs
        }

    fun isRunning(): Boolean = running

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
        returnEndpoints.clear()
    }

    fun known(): List<DiscoveredPeer> = synchronized(discovered) { discovered.values.toList() }

    /** Probes one host directly and returns its identity card, if any. */
    suspend fun probeHost(host: String, timeoutMs: Long = 2_500): DiscoveredPeer? =
        withContext(Dispatchers.IO) {
            val datagram = socket ?: return@withContext null
            val address = runCatching { InetAddress.getByName(host) }.getOrNull()
                ?: return@withContext null
            val packet = probePacket()
            val started = System.currentTimeMillis()
            var nextProbe = 0L
            while (System.currentTimeMillis() - started < timeoutMs) {
                val now = System.currentTimeMillis()
                if (now >= nextProbe) {
                    runCatching {
                        datagram.send(DatagramPacket(packet, packet.size, address, DISCOVERY_PORT))
                    }
                    nextProbe = now + PROBE_INTERVAL_MS
                }
                delay(50)
                synchronized(discovered) {
                    discovered.values.firstOrNull {
                        it.lastSeenEpochMs >= started && it.endpoint.host == address.hostAddress
                    }?.let { return@withContext it }
                }
            }
            null
        }

    /** Drops peers that have not been seen for [maxAgeMs]. */
    fun prune(maxAgeMs: Long) {
        val cutoff = System.currentTimeMillis() - maxAgeMs
        val changed = synchronized(discovered) {
            val before = discovered.size
            discovered.values.removeAll { it.lastSeenEpochMs < cutoff }
            discovered.size != before
        }
        if (changed) onDiscovered()
    }

    /** Sends one announce probe without waiting for answers. */
    fun announce() {
        val datagram = socket ?: return
        sendProbe(datagram, probePacket(), emptyList())
    }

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
        val packet = probePacket()
        val started = System.currentTimeMillis()
        var nextProbe = 0L
        while (System.currentTimeMillis() - started < timeoutMs) {
            val now = System.currentTimeMillis()
            if (now >= nextProbe) {
                val known = buildList {
                    target?.lastEndpoint?.let(::add)
                    targetContactId?.let { returnEndpoint(it) }?.let(::add)
                }
                sendProbe(datagram, packet, known)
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

    private fun probePacket(): ByteArray {
        val mapped = externalPort().takeIf { it in 1..65535 } ?: 0
        return "MTHQ-DISC-2:${identity.contactId}:$mapped".toByteArray(Charsets.US_ASCII)
    }

    private fun sendProbe(
        socket: DatagramSocket,
        packet: ByteArray,
        known: List<Endpoint>,
    ) {
        val destinations = LinkedHashMap<String, InetAddress>()
        broadcastAddresses().forEach { destinations[it.hostAddress ?: ""] = it }
        known.forEach { endpoint ->
            runCatching { InetAddress.getByName(endpoint.host) }
                .getOrNull()
                ?.let { destinations[it.hostAddress ?: ""] = it }
        }
        destinations.values.forEach { address ->
            runCatching {
                socket.send(DatagramPacket(packet, packet.size, address, DISCOVERY_PORT))
            }.onFailure { log("discovery: probe failed (${it.javaClass.simpleName}: ${it.message})") }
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
                text.startsWith(PROBE_PREFIX_V1) ->
                    handleProbe(socket, packet, text.removePrefix(PROBE_PREFIX_V1))
                text.startsWith(PROBE_PREFIX_V2) ->
                    handleProbe(socket, packet, text.removePrefix(PROBE_PREFIX_V2))
                text.startsWith(RESPONSE_PREFIX) ->
                    handleResponse(packet, text.removePrefix(RESPONSE_PREFIX))
            }
        }
    }

    private fun handleProbe(socket: DatagramSocket, packet: DatagramPacket, body: String) {
        val (contactId, mappedPort) = parseProbe(body)
        if (contactId.isEmpty() || contactId == identity.contactId) return
        // Known contacts always get an answer. Unknown peers only learn about a
        // device that has explicitly opted into nearby visibility.
        val known = contacts.get(contactId) != null
        if (!known && !discoverable()) return
        if (mappedPort in 1..65535) {
            rememberReturn(contactId, packet.address, mappedPort)
        }
        synchronized(probers) { probers[contactId] = System.currentTimeMillis() }
        val response = JSONObject()
            .put("id", identity.contactId)
            .put("name", localDisplayName())
            .put("key", identity.identityKeyBase64())
            .put("port", tcpPort())
            .apply {
                localDeviceKind().takeIf { it.isNotBlank() }?.let { put("kind", it) }
                externalPort().takeIf { it in 1..65535 }?.let { put("extPort", it) }
                externalHost()?.takeIf { it.isNotBlank() }?.let { put("extHost", it) }
            }
            .toString()
        val bytes = (RESPONSE_PREFIX + response).toByteArray(Charsets.UTF_8)
        runCatching {
            socket.send(DatagramPacket(bytes, bytes.size, packet.address, packet.port))
        }
    }

    private fun parseProbe(body: String): Pair<String, Int> {
        val trimmed = body.trim()
        val separator = trimmed.lastIndexOf(':')
        if (separator <= 0) return trimmed to 0
        val port = trimmed.substring(separator + 1).toIntOrNull() ?: return trimmed to 0
        return trimmed.substring(0, separator) to port
    }

    private fun rememberReturn(contactId: String, address: InetAddress, port: Int) {
        val host = address.hostAddress ?: return
        if (host == "0.0.0.0" || host.startsWith("127.") || host.startsWith("0:")) return
        returnEndpoints[contactId] = TimedEndpoint(
            Endpoint(host, port),
            System.currentTimeMillis(),
        )
    }

    private fun handleResponse(packet: DatagramPacket, body: String) {
        val json = runCatching { JSONObject(body) }.getOrNull() ?: return
        val contactId = json.optString("id")
        if (contactId.isEmpty() || contactId == identity.contactId) return
        if (!ContactId.isWellFormed(contactId)) return
        val port = json.optInt("port", 0)
        if (port <= 0) return
        val host = packet.address.hostAddress ?: return
        val key = json.optString("key")
        // Every card must carry a key that hashes to the advertised ContactID;
        // unsigned/broken cards are dropped before they reach the UI.
        val publicKey = runCatching { Base64.decode(key, Base64.NO_WRAP) }.getOrNull() ?: return
        if (publicKey.size != 32 || ContactId.fromPublicKey(publicKey) != contactId) return
        val mappedPort = json.optInt("extPort", 0)
        if (mappedPort in 1..65535) {
            // A response received over the LAN carries the peer's LAN source
            // address, but the mapped port belongs to its router. Prefer the
            // public address the peer advertised for that mapping.
            val mappedHost = json.optString("extHost")
                .takeIf { it.isNotBlank() }
                ?.let { runCatching { InetAddress.getByName(it) }.getOrNull() }
                ?: packet.address
            rememberReturn(contactId, mappedHost, mappedPort)
        }
        val peer = DiscoveredPeer(
            contactId = contactId,
            displayName = json.optString("name", contactId),
            endpoint = Endpoint(host, port),
            lastSeenEpochMs = System.currentTimeMillis(),
            publicKeyBase64 = key,
            deviceKind = json.optString("kind"),
        )
        val isNew = synchronized(discovered) {
            val previous = discovered.put(contactId, peer)
            previous == null || previous.endpoint != peer.endpoint
        }
        if (contacts.get(contactId) != null) {
            contacts.updateEndpoint(contactId, peer.endpoint)
            contacts.setDeviceKind(contactId, peer.deviceKind)
        }
        if (isNew) {
            if (contacts.get(contactId) != null) {
                log("discovery: found ${peer.displayName} at ${peer.endpoint.label()}")
            } else {
                log("discovery: nearby ${peer.displayName} (${peer.contactId})")
            }
            onDiscovered()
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
        private const val PROBE_PREFIX_V1 = "MTHQ-DISC-1:"
        private const val PROBE_PREFIX_V2 = "MTHQ-DISC-2:"
        private const val RESPONSE_PREFIX = "MTHQ-RESP-1:"
        private const val PROBE_INTERVAL_MS = 600L
        private const val PROBER_TTL_MS = 30_000L
        private const val RETURN_ENDPOINT_TTL_MS = 30 * 60 * 1_000L
    }
}
