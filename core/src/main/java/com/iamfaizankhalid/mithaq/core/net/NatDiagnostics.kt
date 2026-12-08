package com.iamfaizankhalid.mithaq.core.net

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicInteger

/** One STUN server's contribution, kept even when it failed. */
data class NatServerReport(
    val server: String,
    val status: String,
    val mapped: String?,
    val local: String?,
    val otherAddress: String?,
    val rttMs: Long,
    val error: String?,
)

/**
 * A diagnostic snapshot. Every field with a confidence also carries how it was
 * reached, so the UI can distinguish a measurement from an inference.
 * Absent information is represented by null or "Not determined", never by a
 * failed-connectivity claim.
 */
data class NatDiagnostics(
    val enabled: Boolean,
    val ranAtEpochMs: Long,
    val durationMs: Long,
    val localAddress: String?,
    val localPort: Int,
    val publicAddress: String?,
    val publicPort: Int,
    val mappingDiffers: Boolean?,
    val servers: List<NatServerReport>,
    val consistent: Boolean?,
    val nat: String,
    val natConfidence: NatConfidence,
    val mappingBehavior: String,
    val mappingConfidence: NatConfidence,
    val filteringBehavior: String,
    val filteringConfidence: NatConfidence,
    val hairpinning: String,
    val hairpinConfidence: NatConfidence,
    val udp: String,
    val sources: List<String>,
    val irohDirect: List<String> = emptyList(),
    val irohRelay: String? = null,
    val upnp: String? = null,
    val notes: List<String> = emptyList(),
    val error: String? = null,
) {
    companion object {
        fun disabled(
            localAddresses: List<String> = emptyList(),
            irohDirect: List<String> = emptyList(),
            irohRelay: String? = null,
            upnp: String? = null,
            now: Long = System.currentTimeMillis(),
        ): NatDiagnostics {
            val sources = buildList {
                add("Local network inspection")
                if (irohDirect.isNotEmpty() || irohRelay != null) add("Iroh endpoint")
                if (upnp != null) add("Router mapping (UPnP/NAT-PMP)")
            }
            return NatDiagnostics(
                enabled = false,
                ranAtEpochMs = now,
                durationMs = 0,
                localAddress = localAddresses.firstOrNull { !it.contains(':') }
                    ?: localAddresses.firstOrNull(),
                localPort = 0,
                publicAddress = null,
                publicPort = 0,
                mappingDiffers = null,
                servers = emptyList(),
                consistent = null,
                nat = "STUN is disabled",
                natConfidence = NatConfidence.UNKNOWN,
                mappingBehavior = "Not tested",
                mappingConfidence = NatConfidence.UNKNOWN,
                filteringBehavior = "Not tested",
                filteringConfidence = NatConfidence.UNKNOWN,
                hairpinning = "Not tested",
                hairpinConfidence = NatConfidence.UNKNOWN,
                udp = "Not tested",
                sources = sources,
                irohDirect = irohDirect,
                irohRelay = irohRelay,
                upnp = upnp,
            )
        }
    }
}

/**
 * Runs STUN and NAT diagnostics only when explicitly enabled. The service never
 * schedules itself: the app calls [run] from a user action. [cancel] stops
 * further requests after the in-flight one, which is what the settings toggle
 * uses when STUN is switched off.
 */
class NatDiagnosticsService(
    private val probe: StunProbe = StunClient(),
) {
    private val generation = AtomicInteger(0)

    fun cancel() {
        generation.incrementAndGet()
    }

    suspend fun run(
        enabled: Boolean,
        servers: List<StunServer>,
        selected: StunServer,
        localAddresses: List<String>,
        irohDirect: List<String> = emptyList(),
        irohRelay: String? = null,
        upnp: String? = null,
        timeoutMs: Long = 1_500,
    ): NatDiagnostics = withContext(Dispatchers.IO) {
        val runId = generation.incrementAndGet()
        val startedAt = System.currentTimeMillis()
        fun active() = enabled && generation.get() == runId

        if (!enabled) {
            return@withContext NatDiagnostics.disabled(
                localAddresses = localAddresses,
                irohDirect = irohDirect,
                irohRelay = irohRelay,
                upnp = upnp,
                now = startedAt,
            )
        }

        val reports = mutableListOf<NatServerReport>()
        val ordered = (listOf(selected) + servers).distinctBy { it.label() }
        for (server in ordered) {
            if (!active()) break
            val binding = runCatching { probe.bind(server, timeoutMs) }.getOrElse { error ->
                StunBinding(
                    server = server,
                    local = null,
                    mapped = null,
                    otherAddress = null,
                    responseOrigin = null,
                    rttMs = 0,
                    error = error.message ?: "STUN request failed",
                )
            }
            reports += NatServerReport(
                server = server.label(),
                status = when {
                    binding.success -> "OK"
                    binding.error != null -> "Failed"
                    else -> "No response"
                },
                mapped = binding.mapped?.label(),
                local = binding.local?.label(),
                otherAddress = binding.otherAddress?.label(),
                rttMs = binding.rttMs,
                error = binding.error,
            )
        }

        val successful = reports.filter { it.mapped != null }
        val primary = successful.firstOrNull { report ->
            report.mapped?.let(::isIpv4Endpoint) == true
        } ?: successful.firstOrNull()

        var behavior: StunBehavior? = null
        if (active() && primary != null) {
            // Prefer a server that advertises an alternate address: it is the
            // only kind that can answer RFC 5780 mapping/filtering probes.
            val behaviorServer = successful.firstOrNull { it.otherAddress != null }?.server
                ?: primary.server
            behavior = runCatching {
                probe.behavior(StunServer.parse(behaviorServer) ?: selected, timeoutMs)
            }.getOrElse { error ->
                StunBehavior(
                    mapping = "Not determined",
                    mappingConfidence = NatConfidence.UNKNOWN,
                    filtering = "Not determined",
                    filteringConfidence = NatConfidence.UNKNOWN,
                    hairpinning = "Not tested",
                    hairpinConfidence = NatConfidence.UNKNOWN,
                    notes = listOf(error.message ?: "Behaviour probe failed"),
                )
            }
        }

        val localAddress = localAddresses.firstOrNull { !it.contains(':') }
            ?: primary?.local?.substringBeforeLast(':')
            ?: localAddresses.firstOrNull()
        val localPort = primary?.local?.substringAfterLast(':')?.toIntOrNull() ?: 0
        val public = primary?.mapped?.let(::parseEndpoint)
        val mappingDiffers = if (public != null && primary?.local != null) {
            public.label() != primary.local
        } else {
            null
        }
        val consistent = consistency(successful)
        val assessment = assessNat(
            localAddress = localAddress,
            public = public,
            reports = reports,
            upnp = upnp,
        )
        val udp = if (successful.isNotEmpty()) {
            "Reachable (STUN response received)"
        } else {
            reports.firstOrNull { it.error != null }?.error?.let { "No response: $it" }
                ?: "No UDP response"
        }
        val notes = buildList {
            behavior?.notes?.let(::addAll)
            if (successful.size > 1 && consistent == false) {
                add("Different STUN servers reported different public addresses.")
            }
            val mappedPorts = successful.mapNotNull { it.mapped }
                .filter(::isIpv4Endpoint)
                .map { it.substringAfterLast(':') }
                .distinct()
            if (mappedPorts.size > 1) {
                add("Servers reported different mapped ports; the router may allocate a mapping per destination.")
            }
            if (public?.host?.contains(':') == true) {
                add("The public mapping was IPv6; IPv4 NAT was not assessed.")
            }
            if (public != null && !public.host.contains(':')) {
                add("A public-looking IPv4 address may still be shared by a carrier; CGNAT cannot be ruled out from STUN alone.")
            }
        }.distinct()
        val sources = buildList {
            add("Local network inspection")
            if (successful.isNotEmpty()) add("STUN (${primary?.server ?: selected.label()})")
            if (irohDirect.isNotEmpty() || irohRelay != null) add("Iroh endpoint")
            if (upnp != null) add("Router mapping (UPnP/NAT-PMP)")
        }

        NatDiagnostics(
            enabled = true,
            ranAtEpochMs = startedAt,
            durationMs = System.currentTimeMillis() - startedAt,
            localAddress = localAddress,
            localPort = localPort,
            publicAddress = public?.host,
            publicPort = public?.port ?: 0,
            mappingDiffers = mappingDiffers,
            servers = reports,
            consistent = consistent,
            nat = assessment.first,
            natConfidence = assessment.second,
            mappingBehavior = behavior?.mapping ?: "Not determined",
            mappingConfidence = behavior?.mappingConfidence ?: NatConfidence.UNKNOWN,
            filteringBehavior = behavior?.filtering ?: "Not determined",
            filteringConfidence = behavior?.filteringConfidence ?: NatConfidence.UNKNOWN,
            hairpinning = behavior?.hairpinning ?: "Not tested",
            hairpinConfidence = behavior?.hairpinConfidence ?: NatConfidence.UNKNOWN,
            udp = udp,
            sources = sources,
            irohDirect = irohDirect,
            irohRelay = irohRelay,
            upnp = upnp,
            notes = notes,
            error = if (successful.isEmpty()) {
                reports.firstOrNull()?.error ?: "No STUN server answered"
            } else {
                null
            },
        )
    }

    private fun consistency(reports: List<NatServerReport>): Boolean? {
        val v4 = reports.mapNotNull { it.mapped }.filter(::isIpv4Endpoint)
        if (v4.size < 2) return null
        return v4.map { it.substringBeforeLast(':') }.distinct().size == 1
    }

    /** True for an IPv4 "a.b.c.d:port" endpoint, false for IPv6 brackets. */
    private fun isIpv4Endpoint(label: String): Boolean {
        val host = if (label.startsWith("[")) {
            label.substringAfter('[').substringBefore(']')
        } else {
            label.substringBeforeLast(':', label)
        }
        return host.contains('.') && !host.contains(':')
    }

    private fun assessNat(
        localAddress: String?,
        public: StunAddress?,
        reports: List<NatServerReport>,
        upnp: String?,
    ): Pair<String, NatConfidence> {
        if (public == null) {
            return "Not determined; no STUN server answered" to NatConfidence.UNKNOWN
        }
        if (public.host.contains(':')) {
            return "Public IPv6 observed; IPv4 NAT is not assessed" to NatConfidence.UNKNOWN
        }
        val publicClass = ipv4Class(public.host)
        val localClass = localAddress?.takeIf { !it.contains(':') }?.let(::ipv4Class)
        val upnpHost = upnp?.let(::parseEndpoint)?.host
        val upnpClass = upnpHost?.takeIf { !it.contains(':') }?.let(::ipv4Class)
        if (publicClass == "SHARED" || upnpClass == "SHARED" || localClass == "SHARED") {
            return "Carrier-grade NAT (shared 100.64.0.0/10 address)" to NatConfidence.CONFIRMED
        }
        if (publicClass == "PRIVATE" || publicClass == "LINK_LOCAL" || publicClass == "LOOPBACK") {
            return "Private external address; direct IPv4 is not possible" to NatConfidence.CONFIRMED
        }
        if (upnpClass == "PRIVATE" || upnpClass == "LINK_LOCAL") {
            return "Router reports a private external address; likely carrier-grade NAT" to
                NatConfidence.ESTIMATED
        }
        if (localAddress != null && localAddress == public.host) {
            return "Public IPv4, no NAT observed" to NatConfidence.CONFIRMED
        }
        val distinctPublic = reports.mapNotNull { it.mapped }
            .filter(::isIpv4Endpoint)
            .map { it.substringBeforeLast(':') }
            .distinct()
        if (distinctPublic.size > 1) {
            return "Behind NAT; servers saw different public addresses (possible multi-layer NAT)" to
                NatConfidence.ESTIMATED
        }
        return if (localClass == "PRIVATE" || localClass == "LINK_LOCAL") {
            // The private local address and the public mapping together confirm
            // that some NAT exists. Whether it is a home router or a carrier
            // NAT cannot be proven from a public-looking mapping.
            "Behind NAT (private local address, public STUN mapping)" to NatConfidence.CONFIRMED
        } else {
            "Behind NAT" to NatConfidence.ESTIMATED
        }
    }

    private fun parseEndpoint(label: String): StunAddress? {
        val text = label.substringBefore(' ').trim()
        if (text.isEmpty()) return null
        if (text.startsWith("[")) {
            val end = text.indexOf(']')
            if (end <= 1) return null
            val host = text.substring(1, end)
            val port = text.substring(end + 1).removePrefix(":").toIntOrNull() ?: 0
            return StunAddress(host, port)
        }
        if (text.count { it == ':' } == 1) {
            val host = text.substringBefore(':')
            val port = text.substringAfter(':').toIntOrNull() ?: 0
            return StunAddress(host, port)
        }
        return StunAddress(text, 0)
    }

    private fun ipv4Class(host: String): String {
        val parts = host.substringBefore('%').split('.')
        if (parts.size != 4) return "INVALID"
        val octets = parts.map { it.toIntOrNull() ?: return "INVALID" }
        if (octets.any { it !in 0..255 }) return "INVALID"
        val a = octets[0]
        val b = octets[1]
        return when {
            a == 0 || a == 127 -> "LOOPBACK"
            a == 10 -> "PRIVATE"
            a == 169 && b == 254 -> "LINK_LOCAL"
            a == 172 && b in 16..31 -> "PRIVATE"
            a == 192 && b == 168 -> "PRIVATE"
            a == 100 && b in 64..127 -> "SHARED"
            a >= 224 -> "MULTICAST"
            else -> "PUBLIC"
        }
    }
}
