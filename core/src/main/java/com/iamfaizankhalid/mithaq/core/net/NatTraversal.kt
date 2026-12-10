package com.iamfaizankhalid.mithaq.core.net

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import com.iamfaizankhalid.mithaq.core.contacts.Endpoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.io.File
import java.io.StringReader
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.URI
import java.net.URL

data class NatMapping(
    val externalAddress: String?,
    val externalPort: Int,
    val method: String,
    val expiresAtEpochMs: Long,
    val gateway: String? = null,
    val controlUrl: String? = null,
    val serviceType: String? = null,
)

/**
 * Opportunistic router port mapping.
 *
 * A device behind a router can be unreachable from a peer on another LAN even
 * though the reverse direction works. When the router already allows it,
 * NAT-PMP or UPnP can create a temporary mapping for a port. Mithaq asks for
 * two independent mappings:
 *
 *  - TCP for the ordinary Mithaq listener, so LAN-direct peers can dial back.
 *  - UDP for iroh's QUIC socket, which is what turns a relayed internet
 *    session into a direct one.
 *
 * The app probes silently, uses a mapping only while it is valid, and removes
 * it on shutdown. Nothing is shown to the user if the router has these
 * features disabled.
 */
class NatTraversal(
    context: Context,
    private val log: (String) -> Unit,
) {
    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var networkCallback: ConnectivityManager.NetworkCallback? = null

    /** Fires whenever the UDP mapping changes; used to register the iroh address. */
    @Volatile
    var onUdpMapping: ((NatMapping?) -> Unit)? = null

    private val tcp = Mapper("TCP")
    private val udp = Mapper("UDP")

    /** Gateway and local address last seen, to notice a real link change. */
    @Volatile
    private var linkSignature: String? = null

    fun start(port: Int) {
        if (port <= 0) return
        tcp.start(port)
        registerNetworkCallback()
    }

    /** Maps a UDP port; called once iroh reports the socket it actually bound. */
    fun startUdp(port: Int) {
        if (port <= 0) return
        udp.start(port)
        registerNetworkCallback()
    }

    fun stop() {
        tcp.stop()
        udp.stop()
        unregisterNetworkCallback()
    }

    fun externalPort(): Int = tcp.mapping?.externalPort ?: 0

    fun externalHost(): String? = tcp.mapping?.externalAddress

    fun externalEndpoint(): Endpoint? = tcp.endpoint()

    fun udpExternalPort(): Int = udp.mapping?.externalPort ?: 0

    fun udpEndpoint(): Endpoint? = udp.endpoint()

    private suspend fun refresh() {
        tcp.refresh()
        udp.refresh()
    }

    /**
     * One port mapping for one protocol. The two run independently so a router
     * that only maps TCP still gets a working LAN listener.
     */
    private inner class Mapper(private val protocol: String) {
        @Volatile
        var mapping: NatMapping? = null
            private set

        private var job: Job? = null

        @Volatile
        private var port = 0

        @Volatile
        private var stopped = true

        @Volatile
        private var activeSocket: DatagramSocket? = null

        /** PCP needs its nonce and client address again to delete a mapping. */
        @Volatile
        private var pcpNonce: ByteArray? = null

        @Volatile
        private var pcpClientIp: String? = null

        fun start(nextPort: Int) {
            if (!stopped && port == nextPort && job?.isActive == true) return
            port = nextPort
            stopped = false
            job?.cancel()
            job = scope.launch { loop(nextPort) }
        }

        fun stop() {
            if (stopped) return
            stopped = true
            job?.cancel()
            job = null
            runCatching { activeSocket?.close() }
            activeSocket = null
            val last = mapping
            mapping = null
            if (last != null) scope.launch { runCatching { remove(last) } }
            if (protocol == "UDP") onUdpMapping?.invoke(null)
        }

        /** Forgets a mapping whose network disappeared; the router is gone too. */
        fun forget() {
            mapping = null
        }

        fun endpoint(): Endpoint? {
            val current = mapping ?: return null
            val host = current.externalAddress ?: return null
            return Endpoint(host, current.externalPort)
        }

        suspend fun refresh() {
            if (stopped || port <= 0) return
            val found = runCatching { discover(port, protocol) }.getOrNull()
            if (!stopped) {
                mapping = found
                if (protocol == "UDP") onUdpMapping?.invoke(found)
            }
        }

        private suspend fun loop(target: Int) {
            var loggedNone = false
            while (!stopped) {
                if (!onLocalNetwork()) {
                    if (!loggedNone) {
                        loggedNone = true
                        log("nat: no Wi-Fi or Ethernet uplink; skipping $protocol port mapping")
                    }
                    delay(RETRY_INTERVAL_MS)
                    continue
                }
                val current = mapping
                val now = System.currentTimeMillis()
                val needsMapping = current == null || current.expiresAtEpochMs - now < RENEW_BEFORE_MS
                if (needsMapping) {
                    val found = runCatching { discover(target, protocol) }.getOrNull()
                    if (stopped) return
                    if (found != null) {
                        val previous = current?.externalAddress
                        mapping = found
                        val where = found.externalAddress?.let { " at $it:${found.externalPort}" } ?: ""
                        log("nat: ${found.method} mapped ${protocol.lowercase()} $target$where")
                        if (previous != null && found.externalAddress != null &&
                            previous != found.externalAddress
                        ) {
                            log("nat: WAN address changed $previous -> ${found.externalAddress}")
                        }
                        loggedNone = false
                        if (protocol == "UDP") onUdpMapping?.invoke(found)
                    } else {
                        if (current != null && current.expiresAtEpochMs <= now) {
                            mapping = null
                            if (protocol == "UDP") onUdpMapping?.invoke(null)
                        }
                        if (!loggedNone) {
                            loggedNone = true
                            log("nat: no automatic $protocol port mapping available")
                        }
                    }
                }
                val wait = mapping?.let {
                    (it.expiresAtEpochMs - System.currentTimeMillis() - RENEW_BEFORE_MS)
                        .coerceIn(60_000L, RENEW_INTERVAL_MS)
                } ?: RETRY_INTERVAL_MS
                delay(wait)
            }
        }

        private fun discover(target: Int, proto: String): NatMapping? {
            if (!onLocalNetwork()) return null
            val gateway = defaultGateway()
            if (gateway != null) {
                pcp(gateway, target, proto)?.let { return it }
                natPmp(gateway, target, proto)?.let { return it }
            }
            return upnp(target, proto)
        }

        /**
         * PCP MAP request. Some routers answer a malformed PCP with silence,
         * so the caller falls back to NAT-PMP and UPnP immediately.
         */
        private fun pcp(gateway: String, target: Int, proto: String): NatMapping? = runCatching {
            val client = localIpv4() ?: return@runCatching null
            val socket = DatagramSocket()
            activeSocket = socket
            try {
                socket.soTimeout = PCP_TIMEOUT_MS
                socket.connect(InetSocketAddress(gateway, PCP_PORT))
                val nonce = Pcp.randomNonce()
                val request = Pcp.request(
                    localIpv4 = client,
                    protocol = proto,
                    internalPort = target,
                    lifetimeSeconds = PCP_LIFETIME_SECONDS,
                    nonce = nonce,
                )
                socket.send(DatagramPacket(request, request.size))
                val buffer = ByteArray(128)
                val packet = DatagramPacket(buffer, buffer.size)
                socket.receive(packet)
                val answer = Pcp.parseResponse(
                    packet.data.copyOfRange(0, packet.length),
                    nonce,
                ) ?: return@runCatching null
                val lifetime = answer.lifetimeSeconds
                    .coerceIn(60L, PCP_LIFETIME_SECONDS)
                pcpNonce = answer.nonce
                pcpClientIp = client
                NatMapping(
                    externalAddress = answer.externalAddress,
                    externalPort = answer.externalPort,
                    method = "PCP",
                    expiresAtEpochMs = System.currentTimeMillis() + lifetime * 1_000,
                    gateway = gateway,
                )
            } finally {
                activeSocket = null
                runCatching { socket.close() }
            }
        }.getOrNull()

        private fun pcpRemove(gateway: String, target: Int, proto: String) {
            val nonce = pcpNonce ?: return
            val client = pcpClientIp ?: return
            runCatching {
                DatagramSocket().use { socket ->
                    socket.soTimeout = 1_000
                    socket.connect(InetSocketAddress(gateway, PCP_PORT))
                    val request = Pcp.delete(client, proto, target, nonce)
                    socket.send(DatagramPacket(request, request.size))
                    runCatching { socket.receive(DatagramPacket(ByteArray(128), 128)) }
                }
            }
            pcpNonce = null
            pcpClientIp = null
        }

        private fun natPmp(gateway: String, target: Int, proto: String): NatMapping? = runCatching {
            val socket = DatagramSocket()
            activeSocket = socket
            try {
                socket.soTimeout = NAT_PMP_TIMEOUT_MS
                socket.connect(InetSocketAddress(gateway, NAT_PMP_PORT))

                // Public address request (opcode 0).
                socket.send(DatagramPacket(byteArrayOf(0, 0), 2))
                val address = ByteArray(16)
                val addressPacket = DatagramPacket(address, address.size)
                socket.receive(addressPacket)
                if (addressPacket.length < 12) return@runCatching null
                if (address[0].toInt() != 0 || (address[1].toInt() and 0xff) != 0x80) {
                    return@runCatching null
                }
                if (resultCode(address, 2) != 0) return@runCatching null
                val host = "${address[8].toInt() and 0xff}.${address[9].toInt() and 0xff}." +
                    "${address[10].toInt() and 0xff}.${address[11].toInt() and 0xff}"

                // Mapping request: opcode 1 is UDP, opcode 2 is TCP (RFC 6886).
                val opcode = if (proto == "UDP") 1 else 2
                val request = ByteArray(12)
                request[0] = 0
                request[1] = opcode.toByte()
                request[4] = (target ushr 8).toByte()
                request[5] = target.toByte()
                request[6] = (target ushr 8).toByte()
                request[7] = target.toByte()
                putUInt32(request, 8, NAT_PMP_LIFETIME_SECONDS.toLong())
                socket.send(DatagramPacket(request, request.size))

                val result = ByteArray(16)
                val resultPacket = DatagramPacket(result, result.size)
                socket.receive(resultPacket)
                if (resultPacket.length < 16) return@runCatching null
                if (result[0].toInt() != 0 ||
                    (result[1].toInt() and 0xff) != (opcode or 0x80)
                ) {
                    return@runCatching null
                }
                if (resultCode(result, 2) != 0) return@runCatching null
                val externalPort = ((result[10].toInt() and 0xff) shl 8) or
                    (result[11].toInt() and 0xff)
                if (externalPort !in 1..65535) return@runCatching null
                val lifetime = uint32(result, 12).coerceIn(60L, NAT_PMP_LIFETIME_SECONDS.toLong())
                NatMapping(
                    externalAddress = host,
                    externalPort = externalPort,
                    method = "NAT-PMP",
                    expiresAtEpochMs = System.currentTimeMillis() + lifetime * 1_000,
                    gateway = gateway,
                )
            } finally {
                activeSocket = null
                runCatching { socket.close() }
            }
        }.getOrNull()

        private fun natPmpRemove(gateway: String, target: Int, proto: String) {
            runCatching {
                DatagramSocket().use { socket ->
                    socket.soTimeout = 1_000
                    socket.connect(InetSocketAddress(gateway, NAT_PMP_PORT))
                    val request = ByteArray(12)
                    request[0] = 0
                    request[1] = (if (proto == "UDP") 1 else 2).toByte()
                    request[4] = (target ushr 8).toByte()
                    request[5] = target.toByte()
                    // external port 0 and lifetime 0 delete the mapping
                    socket.send(DatagramPacket(request, request.size))
                    runCatching { socket.receive(DatagramPacket(ByteArray(16), 16)) }
                }
            }
        }

        private fun upnp(target: Int, proto: String): NatMapping? {
            val local = localIpv4() ?: return null
            for (location in ssdpLocations()) {
                val description = fetch(location) ?: continue
                val service = findWanService(description, location) ?: continue
                if (!addPortMapping(service, local, target, proto)) continue
                val host = externalIp(service)
                return NatMapping(
                    externalAddress = host,
                    externalPort = target,
                    method = "UPnP",
                    expiresAtEpochMs = System.currentTimeMillis() + UPNP_LEASE_SECONDS * 1_000,
                    controlUrl = service.controlUrl,
                    serviceType = service.serviceType,
                )
            }
            return null
        }

        private fun addPortMapping(
            service: WanService,
            local: String,
            target: Int,
            proto: String,
        ): Boolean {
            val body = """
                <u:AddPortMapping xmlns:u="${service.serviceType}">
                  <NewRemoteHost></NewRemoteHost>
                  <NewExternalPort>$target</NewExternalPort>
                  <NewProtocol>$proto</NewProtocol>
                  <NewInternalPort>$target</NewInternalPort>
                  <NewInternalClient>$local</NewInternalClient>
                  <NewEnabled>1</NewEnabled>
                  <NewPortMappingDescription>Mithaq</NewPortMappingDescription>
                  <NewLeaseDuration>$UPNP_LEASE_SECONDS</NewLeaseDuration>
                </u:AddPortMapping>
            """.trimIndent()
            return soap(service, "AddPortMapping", body) != null
        }

        private fun deletePortMapping(service: WanService, target: Int, proto: String) {
            val body = """
                <u:DeletePortMapping xmlns:u="${service.serviceType}">
                  <NewRemoteHost></NewRemoteHost>
                  <NewExternalPort>$target</NewExternalPort>
                  <NewProtocol>$proto</NewProtocol>
                </u:DeletePortMapping>
            """.trimIndent()
            soap(service, "DeletePortMapping", body)
        }

        private fun remove(mapping: NatMapping) {
            when (mapping.method) {
                "PCP" -> mapping.gateway?.let { pcpRemove(it, port, protocol) }
                "NAT-PMP" -> mapping.gateway?.let { natPmpRemove(it, port, protocol) }
                "UPnP" -> {
                    val url = mapping.controlUrl ?: return
                    val type = mapping.serviceType ?: return
                    deletePortMapping(WanService(type, url), port, protocol)
                }
            }
        }
    }

    // ---- Router discovery ------------------------------------------------------

    private data class WanService(val serviceType: String, val controlUrl: String)

    private fun findWanService(xml: String, base: String): WanService? = runCatching {
        val parser = XmlPullParserFactory.newInstance().newPullParser()
        parser.setInput(StringReader(xml))
        var inService = false
        var type: String? = null
        var control: String? = null
        // IGDv2 and IGDv1 can both be present. Keep the newest.
        var best: WanService? = null
        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            when (event) {
                XmlPullParser.START_TAG -> when (parser.name) {
                    "service" -> {
                        inService = true
                        type = null
                        control = null
                    }
                    "serviceType" -> if (inService) type = parser.nextText().trim()
                    "controlURL" -> if (inService) control = parser.nextText().trim()
                }
                XmlPullParser.END_TAG -> if (parser.name == "service" && inService) {
                    if (type != null && control != null &&
                        (type.contains("WANIPConnection") || type.contains("WANPPPConnection"))
                    ) {
                        val found = WanService(type, resolve(base, control))
                        if (best == null || found.serviceType.contains(":2")) best = found
                    }
                    inService = false
                }
            }
            event = parser.next()
        }
        best
    }.getOrNull()

    private fun externalIp(service: WanService): String? {
        val body = """
            <u:GetExternalIPAddress xmlns:u="${service.serviceType}">
            </u:GetExternalIPAddress>
        """.trimIndent()
        val response = soap(service, "GetExternalIPAddress", body) ?: return null
        return EXTERNAL_IP.find(response)?.groupValues?.get(1)?.trim()?.takeIf { it.isNotEmpty() }
    }

    private fun soap(service: WanService, action: String, body: String): String? = runCatching {
        val connection = URL(service.controlUrl).openConnection() as HttpURLConnection
        connection.requestMethod = "POST"
        connection.connectTimeout = UPNP_HTTP_TIMEOUT_MS
        connection.readTimeout = UPNP_HTTP_TIMEOUT_MS
        connection.doOutput = true
        connection.setRequestProperty("Content-Type", "text/xml; charset=\"utf-8\"")
        connection.setRequestProperty("SOAPAction", "\"${service.serviceType}#$action\"")
        val envelope = """
            <?xml version="1.0" encoding="utf-8"?>
            <s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/"
                s:encodingStyle="http://schemas.xmlsoap.org/soap/encoding/">
              <s:Body>$body</s:Body>
            </s:Envelope>
        """.trimIndent()
        try {
            connection.outputStream.use { it.write(envelope.toByteArray(Charsets.UTF_8)) }
            if (connection.responseCode !in 200..299) return@runCatching null
            connection.inputStream.bufferedReader().use { it.readText().take(MAX_XML) }
        } finally {
            connection.disconnect()
        }
    }.getOrNull()

    private fun fetch(url: String): String? = runCatching {
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.connectTimeout = UPNP_HTTP_TIMEOUT_MS
        connection.readTimeout = UPNP_HTTP_TIMEOUT_MS
        connection.requestMethod = "GET"
        connection.setRequestProperty("Connection", "close")
        try {
            if (connection.responseCode !in 200..299) return@runCatching null
            connection.inputStream.bufferedReader().use { it.readText().take(MAX_XML) }
        } finally {
            connection.disconnect()
        }
    }.getOrNull()

    private fun resolve(base: String, reference: String): String =
        runCatching { URI(base).resolve(reference).toString() }.getOrDefault(reference)

    private fun ssdpLocations(): List<String> {
        val locations = LinkedHashSet<String>()
        val searchTargets = listOf(
            "urn:schemas-upnp-org:device:InternetGatewayDevice:2",
            "urn:schemas-upnp-org:device:InternetGatewayDevice:1",
        )
        runCatching {
            DatagramSocket().use { socket ->
                socket.soTimeout = 400
                val target = InetAddress.getByName("239.255.255.250")
                val deadline = System.currentTimeMillis() + UPNP_SEARCH_TIMEOUT_MS
                var nextSend = 0L
                var targetIndex = 0
                while (System.currentTimeMillis() < deadline) {
                    val now = System.currentTimeMillis()
                    if (now >= nextSend) {
                        // Ask for IGDv2 first, then IGDv1, so a modern router
                        // answers with its newest service description.
                        val request = (
                            "M-SEARCH * HTTP/1.1\r\n" +
                                "HOST: 239.255.255.250:1900\r\n" +
                                "MAN: \"ssdp:discover\"\r\n" +
                                "MX: 2\r\n" +
                                "ST: ${searchTargets[targetIndex % searchTargets.size]}\r\n\r\n"
                            ).toByteArray(Charsets.US_ASCII)
                        targetIndex++
                        runCatching {
                            socket.send(DatagramPacket(request, request.size, target, 1900))
                        }
                        nextSend = now + 700
                    }
                    val buffer = ByteArray(4096)
                    val packet = DatagramPacket(buffer, buffer.size)
                    val received = runCatching { socket.receive(packet); true }
                        .getOrDefault(false)
                    if (!received) continue
                    val text = String(packet.data, 0, packet.length, Charsets.US_ASCII)
                    LOCATION.find(text)?.groupValues?.get(1)?.trim()?.let(locations::add)
                }
            }
        }
        return locations.toList()
    }

    private fun localIpv4(): String? {
        val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        val fromLink = runCatching {
            val network = cm?.activeNetwork
            cm?.getLinkProperties(network)?.linkAddresses
                ?.firstOrNull { it.address is Inet4Address }
                ?.address?.hostAddress
        }.getOrNull()
        if (fromLink != null) return fromLink
        return runCatching {
            NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
                .asSequence()
                .filter { it.isUp && !it.isLoopback }
                .flatMap { it.inetAddresses.toList().asSequence() }
                .filterIsInstance<Inet4Address>()
                .firstOrNull { it.isSiteLocalAddress }
                ?.hostAddress
        }.getOrNull()
    }

    private fun onLocalNetwork(): Boolean {
        val wifi = appContext.getSystemService(Context.WIFI_SERVICE) as? android.net.wifi.WifiManager
        if (wifi?.isWifiEnabled != true) {
            val ethernet = runCatching {
                NetworkInterface.getNetworkInterfaces()?.toList().orEmpty().any { network ->
                    network.isUp && !network.isLoopback &&
                        network.name.startsWith("eth")
                }
            }.getOrDefault(false)
            if (!ethernet) return false
        }
        // A mapped port is only useful when this device has a LAN address on
        // the interface that faces the router. The default network can be a
        // VPN, so look at the interfaces rather than at activeNetwork.
        return runCatching {
            NetworkInterface.getNetworkInterfaces()?.toList().orEmpty().any { network ->
                network.isUp && !network.isLoopback &&
                    !network.name.startsWith("p2p") &&
                    (network.name.startsWith("wlan") || network.name.startsWith("eth")) &&
                    network.inetAddresses.toList().any { address ->
                        address is Inet4Address && !address.isLoopbackAddress &&
                            address.isSiteLocalAddress
                    }
            }
        }.getOrDefault(false)
    }

    private fun defaultGateway(): String? {
        val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        val fromLink = runCatching {
            val network = cm?.activeNetwork
            cm?.getLinkProperties(network)?.routes
                ?.firstOrNull { it.isDefaultRoute && it.gateway is Inet4Address }
                ?.gateway?.hostAddress
        }.getOrNull()
        return fromLink ?: procGateway()
    }

    private fun procGateway(): String? = runCatching {
        val lines = File("/proc/net/route").readLines()
        if (lines.isEmpty()) return@runCatching null
        val header = lines.first().trim().split(Regex("\\s+"))
        val destination = header.indexOf("Destination")
        val gateway = header.indexOf("Gateway")
        if (destination < 0 || gateway < 0) return@runCatching null
        for (line in lines.drop(1)) {
            val parts = line.trim().split(Regex("\\s+"))
            if (parts.size <= maxOf(destination, gateway)) continue
            if (parts[destination] != "00000000") continue
            val value = parts[gateway].toLongOrNull(16) ?: continue
            return@runCatching "${value and 0xff}.${(value shr 8) and 0xff}." +
                "${(value shr 16) and 0xff}.${(value shr 24) and 0xff}"
        }
        null
    }.getOrNull()

    private fun registerNetworkCallback() {
        if (networkCallback != null) return
        val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                scope.launch { refresh() }
            }

            override fun onLinkPropertiesChanged(network: Network, properties: LinkProperties) {
                // A new router or a new LAN address invalidates both mappings.
                // Ignore changes that do not touch either, so DHCP renewals do
                // not turn into a probe storm.
                val signature = linkSignature(properties)
                if (signature == linkSignature) return
                linkSignature = signature
                tcp.forget()
                udp.forget()
                onUdpMapping?.invoke(null)
                scope.launch { refresh() }
            }

            override fun onLost(network: Network) {
                tcp.forget()
                udp.forget()
                linkSignature = null
                onUdpMapping?.invoke(null)
            }
        }
        if (runCatching { cm.registerDefaultNetworkCallback(callback) }.isSuccess) {
            networkCallback = callback
        }
    }

    private fun unregisterNetworkCallback() {
        val callback = networkCallback ?: return
        networkCallback = null
        val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        runCatching { cm?.unregisterNetworkCallback(callback) }
    }

    /** The router and LAN address a mapping depends on. */
    private fun linkSignature(properties: LinkProperties): String {
        val gateway = properties.routes
            ?.firstOrNull { it.isDefaultRoute && it.gateway is Inet4Address }
            ?.gateway?.hostAddress
        val local = properties.linkAddresses
            ?.mapNotNull { it.address }
            ?.filterIsInstance<Inet4Address>()
            ?.firstOrNull { it.isSiteLocalAddress }
            ?.hostAddress
        return "${gateway.orEmpty()}|${local.orEmpty()}"
    }

    private fun resultCode(bytes: ByteArray, offset: Int): Int =
        ((bytes[offset].toInt() and 0xff) shl 8) or (bytes[offset + 1].toInt() and 0xff)

    private fun uint32(bytes: ByteArray, offset: Int): Long =
        ((bytes[offset].toLong() and 0xff) shl 24) or
            ((bytes[offset + 1].toLong() and 0xff) shl 16) or
            ((bytes[offset + 2].toLong() and 0xff) shl 8) or
            (bytes[offset + 3].toLong() and 0xff)

    private fun putUInt32(bytes: ByteArray, offset: Int, value: Long) {
        bytes[offset] = (value ushr 24).toByte()
        bytes[offset + 1] = (value ushr 16).toByte()
        bytes[offset + 2] = (value ushr 8).toByte()
        bytes[offset + 3] = value.toByte()
    }

    companion object {
        private const val NAT_PMP_PORT = 5351
        private const val NAT_PMP_TIMEOUT_MS = 1_200
        private const val NAT_PMP_LIFETIME_SECONDS = 3_600

        private const val PCP_PORT = 5351
        private const val PCP_TIMEOUT_MS = 1_200
        private const val PCP_LIFETIME_SECONDS = 3_600L

        private const val UPNP_SEARCH_TIMEOUT_MS = 3_000L
        private const val UPNP_HTTP_TIMEOUT_MS = 2_000
        private const val UPNP_LEASE_SECONDS = 3_600
        private const val MAX_XML = 256 * 1024

        private const val RENEW_BEFORE_MS = 5 * 60 * 1_000L
        private const val RENEW_INTERVAL_MS = 30 * 60 * 1_000L
        private const val RETRY_INTERVAL_MS = 2 * 60 * 1_000L

        private val LOCATION = Regex("(?im)^location:\\s*(.+)$")
        private val EXTERNAL_IP =
            Regex("<NewExternalIPAddress>([^<]+)</NewExternalIPAddress>")
    }
}
