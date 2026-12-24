package com.iamfaizankhalid.mithaq.core.endpoint

import java.util.Locale

/**
 * A DHT bootstrap node. All nodes are equal; public routers are offered as
 * initial presets and custom nodes are contacted only while Fresh addresses
 * (DHT) is on.
 */
data class DhtNode(
    val host: String,
    val port: Int = 6881,
) {
    fun label(): String = if (host.contains(':')) "[$host]:$port" else "$host:$port"

    override fun toString(): String = label()

    companion object {
        val DEFAULT: DhtNode = DhtNode("router.bittorrent.com", 6881)

        val PRESETS: List<DhtNode> = listOf(
            DEFAULT,
            DhtNode("router.utorrent.com", 6881),
            DhtNode("dht.transmissionbt.com", 6881),
            DhtNode("dht.libtorrent.org", 25401),
            DhtNode("router.bitcomet.com", 6881),
        )

        /** Accepts host, host:port, [ipv6]:port, bare IPv6 and dht:// or dht:. */
        fun parse(value: String): DhtNode? {
            var text = value.trim()
            if (text.isEmpty()) return null
            if (text.startsWith("dht://", ignoreCase = true)) {
                text = text.substring(6).trim()
            } else if (text.startsWith("dht:", ignoreCase = true)) {
                text = text.substring(4).trim()
            }
            if (text.isEmpty() || text.contains("://")) return null
            var host: String
            var port = 6881
            if (text.startsWith("[")) {
                val end = text.indexOf(']')
                if (end <= 1) return null
                host = text.substring(1, end)
                val rest = text.substring(end + 1)
                if (rest.isNotEmpty()) {
                    if (!rest.startsWith(":")) return null
                    port = rest.substring(1).toIntOrNull() ?: return null
                }
            } else if (text.count { it == ':' } == 1) {
                host = text.substringBefore(':')
                port = text.substringAfter(':').toIntOrNull() ?: return null
            } else {
                // A bare IPv6 literal, or a hostname without a port.
                host = text
            }
            host = host.trimEnd('.').lowercase(Locale.ROOT)
            if (host.isEmpty() || port !in 1..65535) return null
            if (host.any { !it.isLetterOrDigit() && it !in ".:-_%" }) return null
            return DhtNode(host, port)
        }
    }
}
