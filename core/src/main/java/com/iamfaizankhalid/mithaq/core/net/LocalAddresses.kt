package com.iamfaizankhalid.mithaq.core.net

import java.net.InetAddress
import java.net.NetworkInterface

/**
 * Snapshot of the addresses this device currently owns. It separates ordinary
 * interfaces (Wi-Fi, cellular, hotspot, USB) from VPN tunnels and keeps the
 * subnets so stale or loopback paths can be told apart before dialling.
 */
data class LocalAddressSnapshot(
    val physicalHosts: Set<String>,
    val virtualHosts: Set<String>,
    val localSubnets: List<LocalSubnet>,
) {
    val allHosts: Set<String> get() = physicalHosts + virtualHosts

    fun inLocalSubnet(host: String): Boolean {
        val address = parseIpLiteral(host) ?: return false
        return localSubnets.any { it.contains(address) }
    }

    companion object {
        fun current(): LocalAddressSnapshot {
            val physical = LinkedHashSet<String>()
            val virtual = LinkedHashSet<String>()
            val subnets = ArrayList<LocalSubnet>()
            val interfaces = runCatching {
                NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
            }.getOrDefault(emptyList())
            for (nif in interfaces) {
                if (!nif.isUp || nif.isLoopback) continue
                val name = nif.name.lowercase()
                if (name.startsWith("dummy")) continue
                val isVirtual = isVirtualInterface(name)
                runCatching {
                    nif.inetAddresses.toList().forEach { address ->
                        val host = normalizeHost(address.hostAddress ?: return@forEach)
                        if (host.isEmpty()) return@forEach
                        if (isVirtual) virtual += host else physical += host
                    }
                }
                if (!isVirtual) {
                    runCatching {
                        nif.interfaceAddresses.forEach { entry ->
                            val address = entry.address ?: return@forEach
                            if (address.isLoopbackAddress || address.isLinkLocalAddress) {
                                return@forEach
                            }
                            val bytes = address.address
                            val prefix = entry.networkPrefixLength.toInt()
                                .coerceIn(0, bytes.size * 8)
                            subnets += LocalSubnet(bytes, prefix)
                        }
                    }
                }
            }
            return LocalAddressSnapshot(physical, virtual, subnets)
        }
    }
}

data class LocalSubnet(val network: ByteArray, val prefixLength: Int) {
    fun contains(address: ByteArray): Boolean {
        if (address.size != network.size) return false
        val fullBytes = prefixLength / 8
        val remainingBits = prefixLength % 8
        if (fullBytes > network.size) return false
        for (i in 0 until fullBytes) {
            if (address[i] != network[i]) return false
        }
        if (remainingBits > 0) {
            val mask = (0xff shl (8 - remainingBits)) and 0xff
            val a = address[fullBytes].toInt() and mask
            val b = network[fullBytes].toInt() and mask
            if (a != b) return false
        }
        return true
    }
}

/** True for tunnel-like interfaces whose addresses must not be advertised. */
fun isVirtualInterface(name: String): Boolean {
    val lower = name.lowercase()
    return lower.startsWith("tun") ||
        lower.startsWith("ppp") ||
        lower.startsWith("wg") ||
        lower.startsWith("tap") ||
        lower.startsWith("ipsec") ||
        lower.startsWith("utun") ||
        lower.startsWith("vpn")
}

/** Extracts the host part of an `address:port` or `[ipv6]:port` label. */
fun addressHost(label: String): String {
    val text = label.trim()
    if (text.startsWith("[")) {
        return text.substringAfter('[').substringBefore(']').substringBefore('%')
    }
    val firstColon = text.indexOf(':')
    val lastColon = text.lastIndexOf(':')
    if (firstColon > 0 && firstColon == lastColon) {
        return text.substring(0, lastColon).substringBefore('%')
    }
    return text.substringBefore('%')
}

/**
 * Canonical textual form of an IP literal so addresses reported by iroh and
 * Android interfaces compare equal regardless of compression or scope id.
 */
fun normalizeHost(host: String): String {
    val raw = host.trim().removePrefix("[").substringBefore(']').substringBefore('%')
    if (raw.isEmpty()) return ""
    val parsed = parseIpLiteral(raw)
    return if (parsed != null) {
        runCatching { InetAddress.getByAddress(parsed).hostAddress }
            .getOrNull()?.substringBefore('%') ?: raw.lowercase()
    } else {
        raw.lowercase()
    }
}

private val IPV4_LITERAL = Regex("^[0-9.]+$")
private val IPV6_LITERAL = Regex("^[0-9a-fA-F:.]+$")

private fun parseIpLiteral(host: String): ByteArray? {
    val value = host.trim().removePrefix("[").substringBefore(']').substringBefore('%')
    if (value.isEmpty()) return null
    val hasColon = value.contains(':')
    val hasDot = value.contains('.')
    if (!hasColon && !hasDot) return null
    if (hasColon && !IPV6_LITERAL.matches(value)) return null
    if (!hasColon && !IPV4_LITERAL.matches(value)) return null
    return runCatching { InetAddress.getByName(value).address }.getOrNull()
}

private fun isUsableHost(host: String): Boolean {
    val bytes = parseIpLiteral(host) ?: return false
    if (bytes.all { it == 0.toByte() }) return false
    return if (bytes.size == 4) {
        val a = bytes[0].toInt() and 0xff
        val b = bytes[1].toInt() and 0xff
        a != 127 && !(a == 169 && b == 254) && a < 224
    } else {
        val first = bytes[0].toInt() and 0xff
        val second = bytes[1].toInt() and 0xff
        val loopback = first == 0 && second == 0 &&
            bytes.sliceArray(2 until 15).all { it == 0.toByte() } &&
            bytes[15] == 1.toByte()
        val linkLocal = first == 0xfe && (second and 0xc0) == 0x80
        val multicast = first == 0xff
        !loopback && !linkLocal && !multicast
    }
}

/**
 * Direct addresses this device should publish in its iroh ticket. VPN tunnel
 * addresses and old LAN addresses that are no longer assigned are dropped;
 * current interface addresses, explicit mappings and public addresses stay.
 */
fun sanitizeTicketAddresses(
    addresses: List<String>,
    externalHosts: Set<String> = emptySet(),
    snapshot: LocalAddressSnapshot = LocalAddressSnapshot.current(),
): List<String> {
    val external = externalHosts.mapTo(HashSet(), ::normalizeHost)
    val result = LinkedHashSet<String>()
    for (raw in addresses) {
        val label = raw.trim()
        if (label.isEmpty()) continue
        val host = normalizeHost(addressHost(label))
        if (host.isEmpty() || !isUsableHost(host)) continue
        if (host in snapshot.virtualHosts) continue
        val keep = host in snapshot.physicalHosts ||
            host in external ||
            isPublicHost(host)
        if (keep) result += label
    }
    return result.toList()
}

/**
 * Filters a peer's advertised direct addresses before dialling. Addresses that
 * belong to our own interfaces (including a shared VPN tunnel IP), link-local
 * addresses and private addresses outside our current subnets cannot work and
 * only delay the relay handshake. Public addresses and same-subnet LAN
 * addresses are kept.
 */
fun sanitizeDialAddresses(
    addresses: List<String>,
    snapshot: LocalAddressSnapshot = LocalAddressSnapshot.current(),
): List<String> {
    val localHosts = snapshot.allHosts
    val result = LinkedHashSet<String>()
    for (raw in addresses) {
        val label = raw.trim()
        if (label.isEmpty()) continue
        val host = normalizeHost(addressHost(label))
        if (host.isEmpty() || !isUsableHost(host)) continue
        if (host in localHosts) continue
        if (isPublicHost(host) || snapshot.inLocalSubnet(host)) {
            result += label
        }
    }
    return result.toList()
}
