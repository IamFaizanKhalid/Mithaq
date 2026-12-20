package com.iamfaizankhalid.mithaq.core.endpoint

import com.iamfaizankhalid.mithaq.core.contacts.Contact
import com.iamfaizankhalid.mithaq.core.identity.ContactId
import com.iamfaizankhalid.mithaq.core.identity.Ed25519
import com.iamfaizankhalid.mithaq.core.identity.Identity
import com.iamfaizankhalid.mithaq.core.net.TcpFallback
import com.iamfaizankhalid.mithaq.core.util.B64 as Base64
import com.iamfaizankhalid.mithaq.core.util.Base32
import com.southernstorm.noise.crypto.Curve25519
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.security.MessageDigest
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/** The local address set published for each contact. Reachability data only. */
data class LocalEndpoint(
    val endpointId: String,
    val relay: String?,
    val relays: List<String>,
    val directAddresses: List<String>,
    val tcpAddresses: List<String>,
)

/**
 * A short-lived, signed "how to reach me now" record.
 *
 * It is published under a pairwise-salted DHT target derived from the two
 * identities' X25519 keys, so DHT nodes learn a random target rather than who
 * is looking for whom. The record contains only addressing data and is signed
 * by the publisher's identity signing key.
 */
data class EndpointRecord(
    val contactId: String,
    val endpointId: String,
    val relay: String?,
    val relays: List<String>,
    val directAddresses: List<String>,
    val tcpAddresses: List<String>,
    val issuedAt: Long,
    val expiresAt: Long,
    val signature: ByteArray,
) {
    fun toBytes(): ByteArray = JSONObject()
        .put("version", VERSION)
        .put("contactId", contactId)
        .put("endpointId", endpointId)
        .apply {
            relay?.let { put("relay", it) }
            put("relays", JSONArray(relays))
        }
        .put("addrs", JSONArray(directAddresses))
        .put("tcp", JSONArray(tcpAddresses))
        .put("issuedAt", issuedAt)
        .put("expiresAt", expiresAt)
        .put("signature", Base64.encodeToString(signature, Base64.NO_WRAP))
        .toString()
        .toByteArray(Charsets.UTF_8)

    /** Builds the standard Iroh ticket consumed by the rest of the engine. */
    fun toTicket(): String = JSONObject()
        .put("id", endpointId)
        .apply {
            relay?.let { put("relay", it) }
            if (relays.isNotEmpty()) put("relays", JSONArray(relays))
        }
        .put("addrs", JSONArray(directAddresses))
        .apply {
            if (tcpAddresses.isNotEmpty()) put("tcp", JSONArray(tcpAddresses))
        }
        .toString()

    /**
     * Returns null when the record is acceptable for [contact] at [now], or a
     * short diagnostic reason when it must be rejected.
     */
    fun rejectionReason(contact: Contact, now: Long): String? {
        val signingKey = contact.signingKey
        if (signingKey == null || signingKey.size != 32) return "contact has no signing key"
        if (contactId != contact.contactId) return "record contact does not match"
        if (!ENDPOINT_ID.matches(endpointId)) return "invalid endpoint id"
        relay?.let { if (!validRelay(it)) return "invalid relay" }
        if (relays.size > MAX_RELAYS || relays.any { !validRelay(it) }) return "invalid relay list"
        if (directAddresses.size > MAX_DIRECT || directAddresses.any { !validAddress(it) }) {
            return "invalid direct address list"
        }
        if (tcpAddresses.size > MAX_TCP || tcpAddresses.any { !validAddress(it) }) {
            return "invalid TCP address list"
        }
        if (issuedAt <= 0L || expiresAt <= issuedAt) return "invalid validity window"
        if (expiresAt - issuedAt > MAX_TTL_MS) return "validity window is too long"
        if (now >= expiresAt) return "record is expired"
        if (now < issuedAt - CLOCK_SKEW_MS) return "record is from the future"
        if (signature.size != 64) return "invalid signature length"
        val valid = runCatching {
            Ed25519.verify(signingKey, signingInput(), signature)
        }.getOrDefault(false)
        return if (valid) null else "signature does not match"
    }

    fun verify(contact: Contact, now: Long): Boolean = rejectionReason(contact, now) == null

    private fun signingInput(): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(DOMAIN)
        out.write(VERSION)
        out.write(Base32.decode(contactId))
        writeText(out, endpointId)
        out.write(if (relay == null) 0 else 1)
        relay?.let { writeText(out, it) }
        writeList(out, relays)
        writeList(out, directAddresses)
        writeList(out, tcpAddresses)
        out.write(ByteBuffer.allocate(16).putLong(issuedAt).putLong(expiresAt).array())
        return out.toByteArray()
    }

    override fun equals(other: Any?): Boolean {
        if (other !is EndpointRecord) return false
        return contactId == other.contactId &&
            endpointId == other.endpointId &&
            relay == other.relay &&
            relays == other.relays &&
            directAddresses == other.directAddresses &&
            tcpAddresses == other.tcpAddresses &&
            issuedAt == other.issuedAt &&
            expiresAt == other.expiresAt &&
            signature.contentEquals(other.signature)
    }

    override fun hashCode(): Int {
        var result = contactId.hashCode()
        result = 31 * result + endpointId.hashCode()
        result = 31 * result + (relay?.hashCode() ?: 0)
        result = 31 * result + relays.hashCode()
        result = 31 * result + directAddresses.hashCode()
        result = 31 * result + tcpAddresses.hashCode()
        result = 31 * result + issuedAt.hashCode()
        result = 31 * result + expiresAt.hashCode()
        result = 31 * result + signature.contentHashCode()
        return result
    }

    companion object {
        const val VERSION = 1
        const val DEFAULT_TTL_MS = 12L * 60_000L
        const val MAX_TTL_MS = 30L * 60_000L
        const val CLOCK_SKEW_MS = 5L * 60_000L
        const val MAX_RELAYS = 7
        const val MAX_DIRECT = 16
        const val MAX_TCP = 8
        private const val MAX_TEXT = 512
        private val DOMAIN = "MTHQ-EP1".toByteArray(Charsets.US_ASCII)
        private val ENDPOINT_ID = Regex("^[0-9a-zA-Z_-]{16,128}$")

        fun create(
            identity: Identity,
            local: LocalEndpoint,
            issuedAt: Long = System.currentTimeMillis(),
            ttlMs: Long = DEFAULT_TTL_MS,
        ): EndpointRecord {
            val endpointId = local.endpointId.trim()
            require(ENDPOINT_ID.matches(endpointId)) { "invalid endpoint id" }
            val primaryRelay = local.relay?.trim()?.takeIf { validRelay(it) }
            var relays = local.relays
                .map { it.trim() }
                .filter { validRelay(it) && it != primaryRelay }
                .distinct()
                .take(MAX_RELAYS)
            var direct = local.directAddresses
                .map { it.trim() }
                .filter { validAddress(it) }
                .distinct()
                .take(MAX_DIRECT)
            var tcp = local.tcpAddresses
                .map { it.trim() }
                .filter { validAddress(it) }
                .distinct()
                .take(MAX_TCP)
            val expiresAt = issuedAt + ttlMs.coerceIn(1L, MAX_TTL_MS)
            var unsigned = EndpointRecord(
                contactId = identity.contactId,
                endpointId = endpointId,
                relay = primaryRelay,
                relays = relays,
                directAddresses = direct,
                tcpAddresses = tcp,
                issuedAt = issuedAt,
                expiresAt = expiresAt,
                signature = ByteArray(64),
            )
            // BEP 44 nodes may reject bencoded values over 1000 bytes. A device
            // with unusually many addresses drops the least important extras
            // instead of publishing a record peers cannot fetch.
            while (Bencode.encode(unsigned.toBytes()).size > Bep44.MAX_VALUE_BYTES) {
                when {
                    direct.isNotEmpty() -> {
                        direct = direct.dropLast(1)
                        unsigned = unsigned.copy(directAddresses = direct)
                    }
                    tcp.isNotEmpty() -> {
                        tcp = tcp.dropLast(1)
                        unsigned = unsigned.copy(tcpAddresses = tcp)
                    }
                    relays.isNotEmpty() -> {
                        relays = relays.dropLast(1)
                        unsigned = unsigned.copy(relays = relays)
                    }
                    else -> throw IllegalArgumentException("endpoint record is too large")
                }
            }
            val signature = Ed25519.sign(identity.signingPrivateKey, unsigned.signingInput())
            return unsigned.copy(signature = signature)
        }

        fun fromBytes(bytes: ByteArray): EndpointRecord? = runCatching {
            val json = JSONObject(String(bytes, Charsets.UTF_8))
            if (json.optInt("version") != VERSION) return null
            val signature = Base64.decode(json.getString("signature"), Base64.NO_WRAP)
            if (signature.size != 64) return null
            EndpointRecord(
                contactId = json.getString("contactId"),
                endpointId = json.getString("endpointId"),
                relay = json.optString("relay").takeIf { it.isNotEmpty() },
                relays = strings(json.optJSONArray("relays")),
                directAddresses = strings(json.optJSONArray("addrs")),
                tcpAddresses = strings(json.optJSONArray("tcp")),
                issuedAt = json.getLong("issuedAt"),
                expiresAt = json.getLong("expiresAt"),
                signature = signature,
            )
        }.getOrNull()


        internal fun validRelay(url: String): Boolean =
            url.length in 8..MAX_TEXT && url.startsWith("https://") && !url.contains(' ')

        internal fun validAddress(label: String): Boolean =
            label.length <= MAX_TEXT && TcpFallback.parse(label) != null

        private fun strings(array: JSONArray?): List<String> {
            if (array == null) return emptyList()
            val result = ArrayList<String>(array.length())
            for (index in 0 until array.length()) {
                val value = array.optString(index)
                if (value.isEmpty()) return emptyList()
                result += value
            }
            return result
        }

        internal fun writeText(out: ByteArrayOutputStream, value: String) {
            val bytes = value.toByteArray(Charsets.UTF_8)
            out.write(ByteBuffer.allocate(4).putInt(bytes.size).array())
            out.write(bytes)
        }

        private fun writeList(out: ByteArrayOutputStream, values: List<String>) {
            out.write(ByteBuffer.allocate(4).putInt(values.size).array())
            values.forEach { writeText(out, it) }
        }
    }
}

/**
 * Pairwise lookup target derivation for the public DHT.
 *
 * Both sides compute the same target from the shared X25519 secret and the two
 * ContactIDs. A DHT node only sees the resulting SHA-1 target and a salt; it
 * cannot link it to an identity or derive the contact graph.
 */
object EndpointLookup {
    const val PROTOCOL = "mithaq-endpoint-v1"

    fun pairwiseSalt(
        ownContactId: String,
        peerContactId: String,
        ownPrivateKey: ByteArray,
        peerPublicKey: ByteArray,
    ): ByteArray {
        require(ContactId.isWellFormed(ownContactId)) { "invalid own contact id" }
        require(ContactId.isWellFormed(peerContactId)) { "invalid peer contact id" }
        require(ownPrivateKey.size == 32) { "own X25519 key must be 32 bytes" }
        require(peerPublicKey.size == 32) { "peer X25519 key must be 32 bytes" }
        val shared = ByteArray(32)
        Curve25519.eval(shared, 0, ownPrivateKey, peerPublicKey)
        try {
            val low = if (ownContactId <= peerContactId) ownContactId else peerContactId
            val high = if (ownContactId <= peerContactId) peerContactId else ownContactId
            val input = ByteArrayOutputStream()
            input.write(PROTOCOL.toByteArray(Charsets.US_ASCII))
            input.write(Base32.decode(low))
            input.write(Base32.decode(high))
            val mac = Mac.getInstance("HmacSHA256")
            mac.init(SecretKeySpec(shared, "HmacSHA256"))
            return mac.doFinal(input.toByteArray())
        } finally {
            shared.fill(0)
        }
    }

    fun dhtTarget(signingKey: ByteArray, salt: ByteArray): ByteArray {
        require(signingKey.size == 32) { "signing key must be 32 bytes" }
        require(salt.isNotEmpty() && salt.size <= Bep44.MAX_SALT_BYTES) { "invalid salt" }
        val digest = MessageDigest.getInstance("SHA-1")
        digest.update(signingKey)
        digest.update(salt)
        return digest.digest()
    }
}
