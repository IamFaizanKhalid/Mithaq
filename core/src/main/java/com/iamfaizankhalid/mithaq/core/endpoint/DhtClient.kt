package com.iamfaizankhalid.mithaq.core.endpoint

import com.iamfaizankhalid.mithaq.core.net.isPublicHost
import com.iamfaizankhalid.mithaq.core.util.randomBytes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.SocketTimeoutException
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicInteger

/** A verified mutable item returned by the DHT. */
data class MutableValue(
    val value: ByteArray,
    val seq: Long,
    val signature: ByteArray,
)

data class MutableLookup(
    val value: MutableValue?,
    val nodes: Int,
)

/**
 * Small, dependency-free BitTorrent Mainline DHT client (BEP 5 + BEP 44).
 *
 * Only the mutable `get` and `put` messages Mithaq needs are implemented.
 * Every query is short-lived and bounded; there is no routing-table
 * maintenance, no background work and no listening socket for inbound DHT
 * traffic. A lookup returns the highest-sequence item whose public key,
 * target, signature and salt all verify.
 */
class DhtClient(
    bootstrap: List<Pair<String, Int>> = DEFAULT_BOOTSTRAP,
    private val log: (String) -> Unit = {},
    private val allowPrivateNodes: Boolean = false,
    private val queryTimeoutMs: Int = 900,
    private val overallTimeoutMs: Long = 7_000,
) {
    @Volatile
    private var bootstrap: List<Pair<String, Int>> = bootstrap.toList()
    @Volatile
    private var configurationGeneration: Long = 0L
    private val nodeId: ByteArray = randomBytes(20)
    private val transaction = AtomicInteger(1)
    @Volatile
    private var resolvedAt = 0L
    @Volatile
    private var resolvedBootstraps: List<InetSocketAddress> = emptyList()

    /**
     * Replaces the bootstrap nodes used by later lookups and clears resolved
     * addresses so a selection change takes effect immediately.
     */
    fun setBootstrap(nodes: List<Pair<String, Int>>) {
        synchronized(this) {
            bootstrap = nodes.toList()
            resolvedBootstraps = emptyList()
            resolvedAt = 0L
            configurationGeneration++
        }
    }

    /** Changes whenever the selected DHT nodes change, so caches can refresh. */
    internal fun configurationGeneration(): Long = configurationGeneration

    /**
     * Fetches the newest valid mutable item under [target] whose key is
     * [expectedKey] and whose salt is [salt]. Returns null when the network
     * is unreachable or no node has a valid item.
     */
    suspend fun getMutable(
        target: ByteArray,
        expectedKey: ByteArray,
        salt: ByteArray,
    ): MutableLookup = withContext(Dispatchers.IO) {
        val outcome = lookupBlocking(target, expectedKey, salt, collectTokens = false)
        MutableLookup(outcome.value, outcome.queried)
    }

    /**
     * Publishes a signed mutable item to the nodes closest to [target].
     * Returns the number of nodes that accepted the store.
     */
    suspend fun putMutable(
        target: ByteArray,
        key: ByteArray,
        salt: ByteArray,
        seq: Long,
        value: ByteArray,
        signature: ByteArray,
    ): Int = withContext(Dispatchers.IO) {
        ensureActive()
        val encodedValueSize = Bencode.encode(value).size
        if (encodedValueSize > Bep44.MAX_VALUE_BYTES) {
            log("dht: value too large ($encodedValueSize bytes)")
            return@withContext 0
        }
        val outcome = lookupBlocking(target, key, salt, collectTokens = true)
        ensureActive()
        val peers = outcome.tokens
            .sortedWith { a, b -> compareDistance(a.id, b.id, target) }
            .distinctBy { it.addressKey }
            .take(CLOSEST_FOR_STORE)
        if (peers.isEmpty()) {
            log("dht: no writable nodes for target")
            return@withContext 0
        }
        var stored = 0
        peers.chunked(STORAGE_PARALLEL).forEach { batch ->
            ensureActive()
            val results = batch.map { peer ->
                async {
                    putBlocking(peer, key, salt, seq, value, signature)
                }
            }.awaitAll()
            stored += results.count { it }
        }
        stored
    }

    private data class Node(
        val id: ByteArray?,
        val address: InetSocketAddress,
        val addressKey: String,
    )

    private data class TokenPeer(
        val id: ByteArray,
        val address: InetSocketAddress,
        val addressKey: String,
        val token: ByteArray,
    )

    private data class QueryResult(
        val nodeId: ByteArray?,
        val token: ByteArray?,
        val nodes: List<InetSocketAddress>,
        val value: MutableValue?,
    )

    private data class LookupOutcome(
        val value: MutableValue?,
        val tokens: List<TokenPeer>,
        val queried: Int,
    )

    private suspend fun lookupBlocking(
        target: ByteArray,
        expectedKey: ByteArray,
        salt: ByteArray,
        collectTokens: Boolean,
    ): LookupOutcome {
        currentCoroutineContext().ensureActive()
        val deadline = System.currentTimeMillis() + overallTimeoutMs
        val candidates = LinkedHashMap<String, Node>()
        val tokens = LinkedHashMap<String, TokenPeer>()
        val queried = HashSet<String>()
        var best: MutableValue? = null
        var queries = 0

        fun absorb(address: InetSocketAddress, result: QueryResult?) {
            if (result == null) return
            val key = addressKey(address)
            val id = result.nodeId?.takeIf { it.size == 20 }
            if (id != null && result.token != null) {
                tokens[key] = TokenPeer(id, address, key, result.token)
            }
            val value = result.value
            if (value != null && (best == null || value.seq > best!!.seq)) best = value
        }

        fun absorbWithIds(address: InetSocketAddress, result: QueryResult?, listed: Map<String, ByteArray>) {
            absorb(address, result)
            if (result == null) return
            for (nodeAddress in result.nodes) {
                val nodeKey = addressKey(nodeAddress)
                if (nodeKey in queried) continue
                val listedId = listed[nodeKey] ?: continue
                candidates.putIfAbsent(nodeKey, Node(listedId, nodeAddress, nodeKey))
            }
        }

        // Bootstrap nodes are queried first without knowing their ids.
        val bootstraps = resolveBootstrap()
        val bootstrapAddresses = bootstraps.map { Node(null, it, addressKey(it)) }
        if (bootstrapAddresses.isEmpty()) {
            log("dht: no bootstrap addresses")
            return LookupOutcome(null, emptyList(), 0)
        }
        var bootstrapSeeds = queryListGet(bootstrapAddresses, target, expectedKey, salt, attempts = 1)
        if (bootstrapSeeds.none { it.second.result != null }) {
            // One lost or rate-limited bootstrap packet should not fail the
            // whole lookup; retry the entry points once.
            bootstrapSeeds = queryListGet(bootstrapAddresses, target, expectedKey, salt, attempts = 1)
        }
        for ((node, lookup) in bootstrapSeeds) {
            queried += node.addressKey
            queries++
            absorbWithIds(node.address, lookup.result, lookup.listedIds)
        }

        var rounds = 0
        while (System.currentTimeMillis() < deadline && rounds < MAX_ROUNDS) {
            currentCoroutineContext().ensureActive()
            val sorted = candidates.values
                .filter { it.addressKey !in queried && it.id != null }
                .sortedWith { a, b ->
                    compareDistance(a.id!!, b.id!!, target)
                }
            if (sorted.isEmpty()) break
            // Keep walking toward the target even after a valid value arrives:
            // a node that has not seen the latest publish may still hold an
            // older (already expired) record with a lower sequence number.
            val closest = candidates.values
                .sortedWith { a, b -> compareDistance(a.id!!, b.id!!, target) }
                .take(CLOSEST_FOR_STORE)
            if (closest.all { it.addressKey in queried }) break
            val batch = sorted.take(ALPHA)
            val results = queryListGet(batch, target, expectedKey, salt, attempts = 1)
            for ((node, lookup) in results) {
                queried += node.addressKey
                queries++
                absorbWithIds(node.address, lookup.result, lookup.listedIds)
            }
            rounds++
        }
        return LookupOutcome(best, tokens.values.toList(), queries)
    }

    private data class ListedResult(
        val result: QueryResult?,
        val listedIds: Map<String, ByteArray>,
    )

    private suspend fun queryListGet(
        nodes: List<Node>,
        target: ByteArray,
        expectedKey: ByteArray,
        salt: ByteArray,
        attempts: Int,
    ): List<Pair<Node, ListedResult>> = coroutineScope {
        nodes.map { node ->
            async(Dispatchers.IO) {
                var answer: Pair<QueryResult, Map<String, ByteArray>>? = null
                for (attempt in 0 until attempts) {
                    if (answer != null) break
                    answer = queryGet(node.address, target, expectedKey, salt)
                }
                val (result, ids) = answer ?: (null to emptyMap())
                node to ListedResult(result, ids)
            }
        }.awaitAll()
    }

    private fun queryGet(
        address: InetSocketAddress,
        target: ByteArray,
        expectedKey: ByteArray,
        salt: ByteArray,
    ): Pair<QueryResult, Map<String, ByteArray>>? {
        val tx = nextTransaction()
        val request = Bencode.encode(
            mapOf(
                "t" to tx,
                "y" to "q",
                "q" to "get",
                "a" to mapOf(
                    "id" to nodeId,
                    "target" to target,
                ),
            ),
        )
        val response = exchange(address, tx, request) ?: return null
        val y = response.text("y")
        if (y != "r") {
            return null
        }
        val r = response.dict("r") ?: return null
        val id = r.bytes("id")?.takeIf { it.size == 20 }
        val token = r.bytes("token")
        val listedIds = LinkedHashMap<String, ByteArray>()
        val listedAddresses = ArrayList<InetSocketAddress>()
        r.bytes("nodes")?.let { bytes ->
            parseCompactNodes(bytes, ipv6 = false, ids = listedIds, output = listedAddresses)
        }
        r.bytes("nodes6")?.let { bytes ->
            parseCompactNodes(bytes, ipv6 = true, ids = listedIds, output = listedAddresses)
        }
        val value = parseMutable(r, expectedKey, salt, target)
        return QueryResult(id, token, listedAddresses, value) to listedIds
    }

    private fun parseMutable(
        r: Map<String, Any?>,
        expectedKey: ByteArray,
        salt: ByteArray,
        target: ByteArray,
    ): MutableValue? {
        val key = r.bytes("k") ?: return null
        if (!key.contentEquals(expectedKey)) return null
        if (!MessageDigest.isEqual(EndpointLookup.dhtTarget(key, salt), target)) return null
        val value = r.bytes("v") ?: return null
        val seq = r.long("seq") ?: return null
        val sig = r.bytes("sig") ?: return null
        if (seq < 0L || sig.size != 64) return null
        if (Bencode.encode(value).size > Bep44.MAX_VALUE_BYTES) return null
        if (!Bep44.verify(key, salt, seq, value, sig)) return null
        return MutableValue(value, seq, sig)
    }

    private fun putBlocking(
        peer: TokenPeer,
        key: ByteArray,
        salt: ByteArray,
        seq: Long,
        value: ByteArray,
        signature: ByteArray,
    ): Boolean {
        val tx = nextTransaction()
        val request = Bencode.encode(
            mapOf(
                "t" to tx,
                "y" to "q",
                "q" to "put",
                "a" to mapOf(
                    "id" to nodeId,
                    "token" to peer.token,
                    "k" to key,
                    "salt" to salt,
                    "seq" to seq,
                    "sig" to signature,
                    "v" to value,
                ),
            ),
        )
        val response = exchange(peer.address, tx, request) ?: return false
        if (response.text("y") == "r") return true
        val error = response.list("e")
        log("dht: put rejected by ${peer.addressKey}: $error")
        return false
    }

    private fun exchange(
        address: InetSocketAddress,
        tx: ByteArray,
        request: ByteArray,
    ): Map<String, Any?>? {
        return runCatching {
            DatagramSocket().use { socket ->
                socket.soTimeout = queryTimeoutMs
                socket.connect(address)
                socket.send(DatagramPacket(request, request.size))
                val started = System.currentTimeMillis()
                while (System.currentTimeMillis() - started <= queryTimeoutMs) {
                    val buffer = ByteArray(MAX_PACKET)
                    val packet = DatagramPacket(buffer, buffer.size)
                    try {
                        socket.receive(packet)
                    } catch (_: SocketTimeoutException) {
                        return@use null
                    }
                    val data = buffer.copyOf(packet.length)
                    val response = decodeMap(data) ?: continue
                    val responseTx = response.bytes("t") ?: continue
                    if (!responseTx.contentEquals(tx)) continue
                    return@use response
                }
                null
            }
        }.getOrNull()
    }

    private fun parseCompactNodes(
        bytes: ByteArray,
        ipv6: Boolean,
        ids: MutableMap<String, ByteArray>,
        output: MutableList<InetSocketAddress>,
    ) {
        val idSize = 20
        val ipSize = if (ipv6) 16 else 4
        val stride = idSize + ipSize + 2
        var offset = 0
        while (offset + stride <= bytes.size) {
            val id = bytes.copyOfRange(offset, offset + idSize)
            val ip = bytes.copyOfRange(offset + idSize, offset + idSize + ipSize)
            val port = ((bytes[offset + idSize + ipSize].toInt() and 0xff) shl 8) or
                (bytes[offset + idSize + ipSize + 1].toInt() and 0xff)
            offset += stride
            if (port == 0) continue
            val address = runCatching { InetAddress.getByAddress(ip) }.getOrNull() ?: continue
            val host = address.hostAddress ?: continue
            if (!allowPrivateNodes && !isPublicHost(host)) continue
            val socketAddress = InetSocketAddress(address, port)
            val key = addressKey(socketAddress)
            ids[key] = id
            output += socketAddress
        }
    }

    private fun resolveBootstrap(): List<InetSocketAddress> = synchronized(this) {
        val now = System.currentTimeMillis()
        val cached = resolvedBootstraps
        if (cached.isNotEmpty() && now - resolvedAt < BOOTSTRAP_CACHE_MS) return cached
        val result = ArrayList<InetSocketAddress>()
        for ((host, port) in bootstrap) {
            val addresses = runCatching { InetAddress.getAllByName(host).toList() }
                .getOrDefault(emptyList())
            val address = addresses.firstOrNull { it is Inet4Address } ?: addresses.firstOrNull()
            if (address != null) result += InetSocketAddress(address, port)
        }
        resolvedBootstraps = result
        resolvedAt = now
        result
    }

    /** Kept separate so tests can feed compact node lists without sockets. */
    internal fun parseCompactNodesForTest(
        bytes: ByteArray,
        ipv6: Boolean,
    ): List<Pair<ByteArray, InetSocketAddress>> {
        val ids = LinkedHashMap<String, ByteArray>()
        val addresses = ArrayList<InetSocketAddress>()
        parseCompactNodes(bytes, ipv6, ids, addresses)
        return addresses.mapNotNull { address ->
            val id = ids[addressKey(address)] ?: return@mapNotNull null
            id to address
        }
    }

    private fun nextTransaction(): ByteArray {
        val number = transaction.getAndIncrement()
        return ByteBuffer.allocate(4).putInt(number).array()
    }

    private fun addressKey(address: InetSocketAddress): String {
        val host = address.address?.hostAddress ?: address.hostString
        return "$host:${address.port}"
    }

    private fun decodeMap(data: ByteArray): Map<String, Any?>? {
        @Suppress("UNCHECKED_CAST")
        return Bencode.decode(data) as? Map<String, Any?>
    }

    companion object {
        private const val ALPHA = 4
        private const val MAX_ROUNDS = 6
        private const val CLOSEST_FOR_STORE = 8
        private const val STORAGE_PARALLEL = 4
        private const val MAX_PACKET = 16 * 1024
        private const val BOOTSTRAP_CACHE_MS = 10L * 60_000L

        val DEFAULT_BOOTSTRAP: List<Pair<String, Int>> =
            listOf(DhtNode.DEFAULT.host to DhtNode.DEFAULT.port)

        internal fun compareDistance(a: ByteArray, b: ByteArray, target: ByteArray): Int {
            val size = minOf(a.size, b.size, target.size)
            for (index in 0 until size) {
                val left = (a[index].toInt() xor target[index].toInt()) and 0xff
                val right = (b[index].toInt() xor target[index].toInt()) and 0xff
                if (left != right) return left - right
            }
            return a.size - b.size
        }
    }
}
