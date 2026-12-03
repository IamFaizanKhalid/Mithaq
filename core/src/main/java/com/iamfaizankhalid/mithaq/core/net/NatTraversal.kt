package com.iamfaizankhalid.mithaq.core.net

import android.content.Context
import android.net.ConnectivityManager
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
 * NAT-PMP or UPnP can create a temporary TCP mapping for the Mithaq port. The
 * app probes silently, uses the mapping only while it is valid, and removes it
 * on shutdown. Nothing is shown to the user if the router has these features
 * disabled.
 */
class NatTraversal(
    context: Context,
    private val log: (String) -> Unit,
) {
    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private var job: Job? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null

    @Volatile
    private var mapping: NatMapping? = null

    @Volatile
    private var tcpPort = 0

    @Volatile
    private var stopped = true

    @Volatile
    private var activeSocket: DatagramSocket? = null

    fun start(port: Int) {
        if (port <= 0) return
        if (!stopped && tcpPort == port && job?.isActive == true) return
        tcpPort = port
        stopped = false
        job?.cancel()
        job = scope.launch { loop(port) }
        registerNetworkCallback()
    }

    fun stop() {
        if (stopped) return
        stopped = true
        job?.cancel()
        job = null
        unregisterNetworkCallback()
        runCatching { activeSocket?.close() }
        activeSocket = null
        val last = mapping
        mapping = null
        if (last != null) {
            scope.launch { runCatching { remove(last) } }
        }
    }

    fun externalPort(): Int = mapping?.externalPort ?: 0

    fun externalHost(): String? = mapping?.externalAddress

    fun externalEndpoint(): Endpoint? {
        val current = mapping ?: return null
        val host = current.externalAddress ?: return null
        return Endpoint(host, current.externalPort)
    }

    private suspend fun loop(port: Int) {
        var loggedNone = false
        while (!stopped) {
            if (!onLocalNetwork()) {
                if (!loggedNone) {
                    loggedNone = true
                    log("nat: no Wi-Fi or Ethernet uplink; skipping port mapping")
                }
                delay(RETRY_INTERVAL_MS)
                continue
            }
            val current = mapping
            val now = System.currentTimeMillis()
            val needsMapping = current == null || current.expiresAtEpochMs - now < RENEW_BEFORE_MS
            if (needsMapping) {
                val found = runCatching { discover(port) }.getOrNull()
                if (stopped) return
                if (found != null) {
                    mapping = found
                    val where = found.externalAddress?.let { " at $it:${found.externalPort}" } ?: ""
                    log("nat: ${found.method} mapped tcp $port$where")
                    loggedNone = false
                } else {
                    if (current != null && current.expiresAtEpochMs <= now) {
                        mapping = null
                    }
                    if (!loggedNone) {
                        loggedNone = true
                        log("nat: no automatic port mapping available")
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

    private suspend fun refresh() {
        if (stopped || tcpPort <= 0) return
        val found = runCatching { discover(tcpPort) }.getOrNull()
        if (!stopped) mapping = found
    }

    private fun discover(port: Int): NatMapping? {
        if (!onLocalNetwork()) return null
        val gateway = defaultGateway()
        if (gateway != null) {
            natPmp(gateway, port)?.let { return it }
        }
        return upnp(port)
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

    private fun natPmp(gateway: String, port: Int): NatMapping? = runCatching {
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

            // TCP mapping request (opcode 1), asking for the same port.
            val request = ByteArray(12)
            request[0] = 0
            request[1] = 1
            request[4] = (port ushr 8).toByte()
            request[5] = port.toByte()
            request[6] = (port ushr 8).toByte()
            request[7] = port.toByte()
            putUInt32(request, 8, NAT_PMP_LIFETIME_SECONDS.toLong())
            socket.send(DatagramPacket(request, request.size))

            val result = ByteArray(16)
            val resultPacket = DatagramPacket(result, result.size)
            socket.receive(resultPacket)
            if (resultPacket.length < 16) return@runCatching null
            if (result[0].toInt() != 0 || (result[1].toInt() and 0xff) != 0x81) {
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

    private fun natPmpRemove(gateway: String, port: Int) {
        runCatching {
            DatagramSocket().use { socket ->
                socket.soTimeout = 1_000
                socket.connect(InetSocketAddress(gateway, NAT_PMP_PORT))
                val request = ByteArray(12)
                request[0] = 0
                request[1] = 2
                request[4] = (port ushr 8).toByte()
                request[5] = port.toByte()
                // external port 0 and lifetime 0 delete the mapping
                socket.send(DatagramPacket(request, request.size))
                runCatching { socket.receive(DatagramPacket(ByteArray(16), 16)) }
            }
        }
    }

    private fun upnp(port: Int): NatMapping? {
        val local = localIpv4() ?: return null
        for (location in ssdpLocations()) {
            val description = fetch(location) ?: continue
            val service = findWanService(description, location) ?: continue
            if (!addPortMapping(service, local, port)) continue
            val host = externalIp(service)
            return NatMapping(
                externalAddress = host,
                externalPort = port,
                method = "UPnP",
                expiresAtEpochMs = System.currentTimeMillis() + UPNP_LEASE_SECONDS * 1_000,
                controlUrl = service.controlUrl,
                serviceType = service.serviceType,
            )
        }
        return null
    }

    private fun ssdpLocations(): List<String> {
        val locations = LinkedHashSet<String>()
        runCatching {
            DatagramSocket().use { socket ->
                socket.soTimeout = 400
                val request = (
                    "M-SEARCH * HTTP/1.1\r\n" +
                        "HOST: 239.255.255.250:1900\r\n" +
                        "MAN: \"ssdp:discover\"\r\n" +
                        "MX: 2\r\n" +
                        "ST: urn:schemas-upnp-org:device:InternetGatewayDevice:1\r\n\r\n"
                    ).toByteArray(Charsets.US_ASCII)
                val target = InetAddress.getByName("239.255.255.250")
                val deadline = System.currentTimeMillis() + UPNP_SEARCH_TIMEOUT_MS
                var nextSend = 0L
                while (System.currentTimeMillis() < deadline) {
                    val now = System.currentTimeMillis()
                    if (now >= nextSend) {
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

    private data class WanService(val serviceType: String, val controlUrl: String)

    private fun findWanService(xml: String, base: String): WanService? = runCatching {
        val parser = XmlPullParserFactory.newInstance().newPullParser()
        parser.setInput(StringReader(xml))
        var inService = false
        var type: String? = null
        var control: String? = null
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
                        return@runCatching WanService(type, resolve(base, control))
                    }
                    inService = false
                }
            }
            event = parser.next()
        }
        null
    }.getOrNull()

    private fun addPortMapping(service: WanService, local: String, port: Int): Boolean {
        val body = """
            <u:AddPortMapping xmlns:u="${service.serviceType}">
              <NewRemoteHost></NewRemoteHost>
              <NewExternalPort>$port</NewExternalPort>
              <NewProtocol>TCP</NewProtocol>
              <NewInternalPort>$port</NewInternalPort>
              <NewInternalClient>$local</NewInternalClient>
              <NewEnabled>1</NewEnabled>
              <NewPortMappingDescription>Mithaq</NewPortMappingDescription>
              <NewLeaseDuration>$UPNP_LEASE_SECONDS</NewLeaseDuration>
            </u:AddPortMapping>
        """.trimIndent()
        return soap(service, "AddPortMapping", body) != null
    }

    private fun externalIp(service: WanService): String? {
        val body = """
            <u:GetExternalIPAddress xmlns:u="${service.serviceType}">
            </u:GetExternalIPAddress>
        """.trimIndent()
        val response = soap(service, "GetExternalIPAddress", body) ?: return null
        return EXTERNAL_IP.find(response)?.groupValues?.get(1)?.trim()?.takeIf { it.isNotEmpty() }
    }

    private fun deletePortMapping(service: WanService, port: Int) {
        val body = """
            <u:DeletePortMapping xmlns:u="${service.serviceType}">
              <NewRemoteHost></NewRemoteHost>
              <NewExternalPort>$port</NewExternalPort>
              <NewProtocol>TCP</NewProtocol>
            </u:DeletePortMapping>
        """.trimIndent()
        soap(service, "DeletePortMapping", body)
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

    private fun remove(mapping: NatMapping) {
        when (mapping.method) {
            "NAT-PMP" -> mapping.gateway?.let { natPmpRemove(it, tcpPort) }
            "UPnP" -> {
                val url = mapping.controlUrl ?: return
                val type = mapping.serviceType ?: return
                deletePortMapping(WanService(type, url), mapping.externalPort)
            }
        }
    }

    private fun registerNetworkCallback() {
        if (networkCallback != null) return
        val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                scope.launch { refresh() }
            }

            override fun onLost(network: Network) {
                mapping = null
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
