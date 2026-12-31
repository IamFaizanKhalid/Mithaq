package com.iamfaizankhalid.mithaq.core.discovery

import android.content.Context
import com.iamfaizankhalid.mithaq.core.util.B64 as Base64
import com.iamfaizankhalid.mithaq.core.contacts.ContactStore
import com.iamfaizankhalid.mithaq.core.contacts.Endpoint
import com.iamfaizankhalid.mithaq.core.identity.ContactId
import com.iamfaizankhalid.mithaq.core.identity.Identity
import com.iamfaizankhalid.mithaq.core.net.LocalAddressSnapshot
import com.iamfaizankhalid.mithaq.core.net.isGlobalIpv6Host
import com.iamfaizankhalid.mithaq.core.net.normalizeHost
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.MulticastSocket
import java.net.Inet6Address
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
    val signingKeyBase64: String = "",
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
    private val context: Context,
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
    private var socket: MulticastSocket? = null

    @Volatile
    private var joinedGroups: List<Pair<InetAddress, NetworkInterface>> = emptyList()

    @Volatile
    private var mdnsSocket: MulticastSocket? = null

    private var mdnsGroups: List<Pair<InetAddress, NetworkInterface>> = emptyList()

    private var multicastLock: android.net.wifi.WifiManager.MulticastLock? = null

    @Volatile
    private var running = false

    private val discovered = LinkedHashMap<String, DiscoveredPeer>()

    /**
     * Endpoints learned from a peer's probe. Across routers the probe source
     * address is the peer's public address and the probe carries the port the
     * peer mapped for Mithaq, which gives a usable return path even though
     * broadcast discovery cannot cross the router.
     */
    private val recentReturn = ConcurrentHashMap<String, TimedReturn>()
    private val returnLock = Any()

    private data class TimedReturn(val endpoints: List<Endpoint>, val atEpochMs: Long)

    /** The best return path, with a public IPv6 path tried first. */
    fun returnEndpoint(contactId: String): Endpoint? = returnEndpoints(contactId).firstOrNull()

    /**
     * Every usable return path heard recently. A dual-stack peer answers on
     * both families; keeping both lets the dialer fall back when one is blocked.
     */
    fun returnEndpoints(contactId: String): List<Endpoint> {
        val entry = recentReturn[contactId] ?: return emptyList()
        if (System.currentTimeMillis() - entry.atEpochMs > RETURN_ENDPOINT_TTL_MS) {
            recentReturn.remove(contactId, entry)
            return emptyList()
        }
        return entry.endpoints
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
            MulticastSocket(null).apply {
                reuseAddress = true
                broadcast = true
                // Link-local discovery: one hop, never routed.
                timeToLive = 1
                bind(InetSocketAddress(DISCOVERY_PORT))
            }
        }.getOrElse {
            log("discovery: could not bind UDP $DISCOVERY_PORT (${it.message})")
            return
        }
        socket = datagram
        running = true
        acquireMulticastLock()
        joinIpv6Multicast(datagram)
        Thread({ receiveLoop(datagram) }, "mithaq-discovery").apply {
            isDaemon = true
            start()
        }
        startMdns()
        log("discovery: listening on UDP $DISCOVERY_PORT")
    }

    fun stop() {
        running = false
        joinedGroups.forEach { (group, network) ->
            runCatching {
                socket?.leaveGroup(InetSocketAddress(group, DISCOVERY_PORT), network)
            }
        }
        joinedGroups = emptyList()
        mdnsGroups.forEach { (group, network) ->
            runCatching {
                mdnsSocket?.leaveGroup(InetSocketAddress(group, Mdns.PORT), network)
            }
        }
        mdnsGroups = emptyList()
        runCatching { mdnsSocket?.close() }
        mdnsSocket = null
        runCatching { multicastLock?.release() }
        multicastLock = null
        runCatching { socket?.close() }
        socket = null
        recentReturn.clear()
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
                    mdnsSocket?.let { mdns ->
                        val query = Mdns.query()
                        runCatching {
                            mdns.send(DatagramPacket(query, query.size, address, Mdns.PORT))
                        }
                    }
                    nextProbe = now + PROBE_INTERVAL_MS
                }
                delay(50)
                synchronized(discovered) {
                    discovered.values.firstOrNull {
                        it.lastSeenEpochMs >= started &&
                            sameHost(it.endpoint.host, address.hostAddress)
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
        sendMdnsQuery()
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
                sendMdnsQuery()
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
        socket: MulticastSocket,
        packet: ByteArray,
        known: List<Endpoint>,
    ) {
        val destinations = LinkedHashMap<String, InetAddress>()
        broadcastAddresses().forEach { destinations[it.hostAddress ?: ""] = it }
        ipv6MulticastAddresses().forEach { destinations[it.hostAddress ?: ""] = it }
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

    private fun receiveLoop(socket: MulticastSocket) {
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

    private fun handleProbe(socket: MulticastSocket, packet: DatagramPacket, body: String) {
        val (contactId, mappedPort) = parseProbe(body)
        if (contactId.isEmpty() || contactId == identity.contactId) return
        if (isLocalHost(packet.address)) return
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
            .put("sign", identity.signingKeyBase64())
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
        if (host == "0.0.0.0" || host == "::" || host == "::1" ||
            host.startsWith("127.") || host.startsWith("0:")
        ) return
        val endpoint = Endpoint(host, port)
        val now = System.currentTimeMillis()
        synchronized(returnLock) {
            val previous = recentReturn[contactId]
            val merged = buildList {
                add(endpoint)
                previous?.endpoints?.forEach { if (it.label() != endpoint.label()) add(it) }
            }
                .sortedBy { if (isGlobalIpv6Host(it.host)) 0 else 1 }
                .take(4)
            recentReturn[contactId] = TimedReturn(merged, now)
        }
    }

    private fun handleResponse(packet: DatagramPacket, body: String) {
        val json = runCatching { JSONObject(body) }.getOrNull() ?: return
        val contactId = json.optString("id")
        if (contactId.isEmpty() || contactId == identity.contactId) return
        if (isLocalHost(packet.address)) return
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
        recordPeer(
            DiscoveredPeer(
                contactId = contactId,
                displayName = json.optString("name", contactId),
                endpoint = Endpoint(host, port),
                lastSeenEpochMs = System.currentTimeMillis(),
                publicKeyBase64 = key,
                deviceKind = json.optString("kind"),
                signingKeyBase64 = json.optString("sign"),
            ),
        )
    }

    private fun recordPeer(peer: DiscoveredPeer) {
        // A dual-stack peer answers the same probe over IPv4 and IPv6. Keep an
        // established IPv4 endpoint instead of alternating addresses on every
        // reply (which also made the nearby row resize as the text changed).
        val stablePeer = synchronized(discovered) {
            val previous = discovered[peer.contactId]
            if (previous != null &&
                !previous.endpoint.host.contains(':') &&
                peer.endpoint.host.contains(':')
            ) {
                peer.copy(endpoint = previous.endpoint)
            } else {
                peer
            }
        }
        val isNew = synchronized(discovered) {
            val previous = discovered.put(stablePeer.contactId, stablePeer)
            previous == null || previous.endpoint != stablePeer.endpoint
        }
        val peer = stablePeer
        if (contacts.get(peer.contactId) != null) {
            contacts.updateEndpoint(peer.contactId, peer.endpoint)
            contacts.setDeviceKind(peer.contactId, peer.deviceKind)
            val signing = runCatching { Base64.decode(peer.signingKeyBase64, Base64.NO_WRAP) }
                .getOrNull()
                ?.takeIf { it.size == 32 }
            contacts.setSigningKey(peer.contactId, signing)
        }
        if (isNew) {
            if (contacts.get(peer.contactId) != null) {
                log("discovery: found ${peer.displayName} at ${peer.endpoint.label()}")
            } else {
                log("discovery: nearby ${peer.displayName} (${peer.contactId})")
            }
            onDiscovered()
        }
    }

    /**
     * mDNS is a second discovery channel for access points that drop broadcast
     * but pass multicast. It uses the same identity card as the UDP probe, so a
     * peer found either way is authenticated identically by the handshake.
     */
    private fun startMdns() {
        val datagram = runCatching {
            MulticastSocket(null).apply {
                reuseAddress = true
                bind(InetSocketAddress(Mdns.PORT))
                timeToLive = 255
            }
        }.getOrNull()
        if (datagram == null) {
            log("discovery: mDNS unavailable")
            return
        }
        mdnsSocket = datagram
        mdnsGroups = joinMdnsInterfaces(datagram, emptyList())
        Thread({ mdnsLoop(datagram) }, "mithaq-mdns").apply {
            isDaemon = true
            start()
        }
        if (mdnsGroups.isNotEmpty()) {
            log("discovery: mDNS on ${mdnsGroups.size} interface(s)")
        }
    }

    /**
     * Joins mDNS on every multicast-capable interface. Called again when a new
     * interface appears (a Wi-Fi Direct group, for example), so discovery works
     * inside a group formed after startup.
     */
    private fun joinMdnsInterfaces(
        datagram: MulticastSocket,
        existing: List<Pair<InetAddress, NetworkInterface>>,
    ): List<Pair<InetAddress, NetworkInterface>> {
        val v4 = runCatching { InetAddress.getByName(Mdns.GROUP_V4) }.getOrNull()
        val v6 = runCatching { InetAddress.getByName(Mdns.GROUP_V6) }.getOrNull()
        val joined = existing.toMutableList()
        fun joinedOn(group: InetAddress, network: NetworkInterface) =
            joined.any { it.first == group && it.second.name == network.name }
        runCatching {
            NetworkInterface.getNetworkInterfaces()?.toList().orEmpty().forEach { network ->
                if (!network.isUp || network.isLoopback || !network.supportsMulticast()) {
                    return@forEach
                }
                v4?.let { group ->
                    if (!joinedOn(group, network)) {
                        runCatching {
                            datagram.joinGroup(InetSocketAddress(group, Mdns.PORT), network)
                            joined += group to network
                        }
                    }
                }
                if (v6 != null && network.inetAddresses.toList().any { it is Inet6Address }) {
                    if (!joinedOn(v6, network)) {
                        runCatching {
                            datagram.joinGroup(InetSocketAddress(v6, Mdns.PORT), network)
                            joined += v6 to network
                        }
                    }
                }
            }
        }
        return joined
    }

    /** Re-joins multicast on interfaces that appeared after startup. */
    fun refreshInterfaces() {
        if (!running) return
        mdnsSocket?.let { mdnsGroups = joinMdnsInterfaces(it, mdnsGroups) }
        socket?.let { probe -> joinedGroups = joinIpv6ProbeGroup(probe, joinedGroups) }
        announce()
    }

    private fun joinIpv6ProbeGroup(
        socket: MulticastSocket,
        existing: List<Pair<InetAddress, NetworkInterface>>,
    ): List<Pair<InetAddress, NetworkInterface>> {
        val group = runCatching { InetAddress.getByName(IPV6_GROUP) }.getOrNull() ?: return existing
        val joined = existing.toMutableList()
        runCatching {
            NetworkInterface.getNetworkInterfaces().toList().forEach { network ->
                if (!network.isUp || network.isLoopback || !network.supportsMulticast()) {
                    return@forEach
                }
                if (network.inetAddresses.toList().none { it is Inet6Address }) return@forEach
                if (joined.any { it.first == group && it.second.name == network.name }) {
                    return@forEach
                }
                runCatching {
                    socket.joinGroup(InetSocketAddress(group, DISCOVERY_PORT), network)
                    joined += group to network
                }
            }
        }
        return joined
    }

    private fun sendMdnsQuery() {
        val datagram = mdnsSocket ?: return
        val packet = Mdns.query()
        val destinations = LinkedHashMap<String, InetAddress>()
        runCatching { InetAddress.getByName(Mdns.GROUP_V4) }
            .getOrNull()
            ?.let { destinations[it.hostAddress ?: ""] = it }
        ipv6MdnsAddresses().forEach { destinations[it.hostAddress ?: ""] = it }
        destinations.values.forEach { address ->
            runCatching {
                datagram.send(DatagramPacket(packet, packet.size, address, Mdns.PORT))
            }
        }
    }

    private fun mdnsLoop(datagram: MulticastSocket) {
        val buffer = ByteArray(4096)
        while (running && !datagram.isClosed) {
            val packet = DatagramPacket(buffer, buffer.size)
            val received = runCatching { datagram.receive(packet); true }.getOrDefault(false)
            if (!received) continue
            if (isMdnsQuery(packet)) {
                sendMdnsAnswer(datagram)
                continue
            }
            val peer = Mdns.parse(packet.data, packet.length) ?: continue
            if (peer.contactId == identity.contactId) continue
            if (isLocalHost(packet.address)) continue
            if (!ContactId.isWellFormed(peer.contactId)) continue
            val key = runCatching { Base64.decode(peer.publicKeyBase64, Base64.NO_WRAP) }
                .getOrNull() ?: continue
            if (key.size != 32 || ContactId.fromPublicKey(key) != peer.contactId) continue
            val host = packet.address.hostAddress ?: continue
            if (host == "0.0.0.0" || host == "::" || host == "::1" ||
                host.startsWith("127.") || host.startsWith("0:")
            ) continue
            // A response heard over multicast can only reach this device, so
            // the source address is the usable return path.
            recordPeer(
                DiscoveredPeer(
                    contactId = peer.contactId,
                    displayName = peer.displayName,
                    endpoint = Endpoint(host, peer.port),
                    lastSeenEpochMs = System.currentTimeMillis(),
                    publicKeyBase64 = peer.publicKeyBase64,
                    deviceKind = peer.deviceKind,
                    signingKeyBase64 = peer.signingKeyBase64,
                ),
            )
        }
    }

    private fun isMdnsQuery(packet: DatagramPacket): Boolean {
        if (packet.length < 12) return false
        val data = packet.data
        val flags = ((data[2].toInt() and 0xff) shl 8) or (data[3].toInt() and 0xff)
        if (flags and 0x8000 != 0) return false
        val text = String(data, 12, packet.length - 12, Charsets.ISO_8859_1)
        return text.contains("_mithaq") && text.contains("_tcp")
    }

    private fun sendMdnsAnswer(datagram: MulticastSocket) {
        // A hidden device still answers the identity-aware UDP probe for
        // known contacts; mDNS cannot carry the querier's identity, so it is
        // only answered while nearby visibility is on.
        if (!discoverable()) return
        val txt = mapOf(
            "id" to identity.contactId,
            "name" to localDisplayName(),
            "port" to tcpPort().toString(),
            "kind" to localDeviceKind(),
            "pk" to identity.identityKeyBase64(),
            "sign" to identity.signingKeyBase64(),
        )
        val payload = Mdns.answer(mdnsInstance(), txt)
        val destinations = LinkedHashMap<String, InetAddress>()
        runCatching { InetAddress.getByName(Mdns.GROUP_V4) }
            .getOrNull()
            ?.let { destinations[it.hostAddress ?: ""] = it }
        destinations.values.forEach { address ->
            runCatching {
                datagram.send(DatagramPacket(payload, payload.size, address, Mdns.PORT))
            }
        }
    }

    private fun mdnsInstance(): String =
        "Mithaq-${identity.contactId.take(8)}.${Mdns.SERVICE}"

    private fun ipv6MdnsAddresses(): List<InetAddress> {
        val group = runCatching { InetAddress.getByName(Mdns.GROUP_V6) }.getOrNull()
            as? Inet6Address ?: return emptyList()
        return runCatching {
            NetworkInterface.getNetworkInterfaces().toList()
                .filter { it.isUp && !it.isLoopback && it.supportsMulticast() }
                .filter { network ->
                    network.inetAddresses.toList().any { it is Inet6Address }
                }
                .mapNotNull { network ->
                    runCatching {
                        Inet6Address.getByAddress(null, group.address, network)
                    }.getOrNull()
                }
        }.getOrDefault(emptyList())
    }

    @Volatile
    private var loggedBroadcasts: String? = null

    private fun broadcastAddresses(): List<InetAddress> {
        val addresses = LinkedHashSet<InetAddress>()
        runCatching {
            NetworkInterface.getNetworkInterfaces().toList().forEach { network ->
                if (!network.isUp || network.isLoopback || network.isPointToPoint) {
                    return@forEach
                }
                // A VPN tunnel (tun/ppp) or a cellular PDN (rmnet) is not a
                // LAN. Broadcasting into it makes the VPN report a new
                // connection for every probe and never reaches a nearby peer.
                val name = network.name.lowercase()
                if (name.startsWith("tun") || name.startsWith("tap") ||
                    name.startsWith("ppp") || name.startsWith("rmnet") ||
                    name.startsWith("ccmni") || name.startsWith("clat")
                ) {
                    return@forEach
                }
                network.interfaceAddresses.forEach { address ->
                    // Directed broadcasts keep the probe on the interface
                    // that owns the subnet. The limited 255.255.255.255
                    // address follows the default route, which is the VPN
                    // tunnel whenever one is active.
                    address.broadcast?.let(addresses::add)
                }
            }
        }
        val list = addresses.toList()
        // One line per interface change: enough to prove a VPN tunnel is not
        // receiving every probe without filling the log on each interval.
        val signature = list.joinToString(",") { it.hostAddress ?: "" }
        if (signature != loggedBroadcasts) {
            loggedBroadcasts = signature
            log("discovery: probe broadcasts $signature")
        }
        return list
    }

    /**
     * Sends the probe to a link-local IPv6 multicast group on every interface
     * that has an IPv6 address. Each address is scoped to its interface, which
     * is what the kernel needs to pick the outgoing link.
     */
    private fun ipv6MulticastAddresses(): List<InetAddress> {
        val group = runCatching { InetAddress.getByName(IPV6_GROUP) }.getOrNull()
            as? Inet6Address ?: return emptyList()
        return runCatching {
            NetworkInterface.getNetworkInterfaces().toList()
                .filter { it.isUp && !it.isLoopback && it.supportsMulticast() }
                .filter { network ->
                    network.inetAddresses.toList().any { it is Inet6Address }
                }
                .mapNotNull { network ->
                    runCatching {
                        Inet6Address.getByAddress(null, group.address, network)
                    }.getOrNull()
                }
        }.getOrDefault(emptyList())
    }

    /** Joins the probe group so answers and probes over IPv6 are received. */
    private fun joinIpv6Multicast(socket: MulticastSocket) {
        joinedGroups = joinIpv6ProbeGroup(socket, joinedGroups)
        if (joinedGroups.isNotEmpty()) {
            log("discovery: IPv6 multicast on ${joinedGroups.size} interface(s)")
        }
    }

    private fun sameHost(a: String?, b: String?): Boolean {
        if (a == null || b == null) return false
        return a.substringBefore('%').equals(b.substringBefore('%'), ignoreCase = true)
    }

    /**
     * Another Mithaq package on this same phone (for example a release build
     * beside a debug build) uses a different identity but the same local IPs.
     * Those packets loop back on the device and must not look like a peer.
     */
    private fun isLocalHost(address: InetAddress): Boolean {
        val host = normalizeHost(address.hostAddress ?: return false)
        if (host.isEmpty()) return false
        val now = System.currentTimeMillis()
        val cached = localHostsCache
        val hosts = if (cached != null && now - cached.first < LOCAL_HOSTS_TTL_MS) {
            cached.second
        } else {
            LocalAddressSnapshot.current().allHosts.also { localHostsCache = now to it }
        }
        return host in hosts
    }

    @Volatile
    private var localHostsCache: Pair<Long, Set<String>>? = null

    /**
     * Android drops multicast packets unless the app holds a Wi-Fi multicast
     * lock, which would also silence the IPv6 link-local probe group.
     */
    private fun acquireMulticastLock() {
        val wifi = runCatching {
            context.applicationContext.getSystemService(Context.WIFI_SERVICE)
                as? android.net.wifi.WifiManager
        }.getOrNull() ?: return
        multicastLock = runCatching {
            wifi.createMulticastLock("mithaq-discovery").apply {
                setReferenceCounted(false)
                acquire()
            }
        }.getOrNull()
    }

    companion object {
        const val DISCOVERY_PORT = 47820
        private const val IPV6_GROUP = "ff02::4d54:4851"
        private const val PROBE_PREFIX_V1 = "MTHQ-DISC-1:"
        private const val PROBE_PREFIX_V2 = "MTHQ-DISC-2:"
        private const val RESPONSE_PREFIX = "MTHQ-RESP-1:"
        private const val PROBE_INTERVAL_MS = 600L
        private const val PROBER_TTL_MS = 30_000L
        private const val RETURN_ENDPOINT_TTL_MS = 30 * 60 * 1_000L
        private const val LOCAL_HOSTS_TTL_MS = 5_000L
    }
}
