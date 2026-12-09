package com.iamfaizankhalid.mithaq.core.dht

import com.iamfaizankhalid.mithaq.core.contacts.Endpoint
import com.iamfaizankhalid.mithaq.core.identity.ContactId
import com.iamfaizankhalid.mithaq.core.util.sha256
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.SocketTimeoutException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

data class DhtConfig(
    /** Nodes kept per bucket and returned per lookup. */
    val k: Int = 16,
    /** Parallel requests per round. */
    val alpha: Int = 3,
    val requestTimeoutMs: Long = 2_500,
    val requestRetries: Int = 1,
    val lookupTimeoutMs: Long = 8_000,
    val recordTtlMs: Long = 10 * 60_000,
    val maxRecordTtlMs: Long = 30 * 60_000,
    val maintenanceMs: Long = 5 * 60_000,
    val maxRecords: Int = 512,
    val clockSkewMs: Long = 60_000,
    /** Only tests and LAN-only deployments should allow loopback/private endpoints. */
    val allowPrivateAddresses: Boolean = false,
)

data class DhtStatus(
    val running: Boolean = false,
    val nodeId: String = "",
    val udpPort: Int = 0,
    val nodes: Int = 0,
    val records: Int = 0,
    val publishedAtEpochMs: Long = 0L,
    val bootstrapped: Boolean = false,
    val lastError: String? = null,
)

data class DhtPeer(
    val publicKey: ByteArray,
    val contactId: String,
    val endpoints: List<Endpoint>,
    val irohTicket: String?,
    val expiresAtEpochMs: Long,
)

/**
 * Narrow Kademlia DHT used only to find a contact's current transport
 * endpoints. It stores no names, contact lists, messages or application
 * payloads, and it is never started unless the user enables it.
 *
 * Records are filed under a domain-separated hash of the peer's identity key.
 * Any node can recompute that key from the record's public key, so the DHT
 * cannot invent a record for a different identity; the Noise handshake still
 * proves possession before a connection is trusted.
 *
 * Iroh's bundled discovery is not reused because iroh-android 1.2.0 exposes no
 * discovery API: the n0 preset wires DNS/pkarr discovery inside the native
 * endpoint with no way to configure, query or self-host it. This class also
 * leaves Iroh's own discovery and relay settings untouched.
 */
class KademliaDht(
    private val scope: CoroutineScope,
    private val selfPublicKey: ByteArray,
    private val config: DhtConfig = DhtConfig(),
    private val addressProvider: () -> List<Endpoint> = { emptyList() },
    private val irohTicketProvider: () -> String? = { null },
    private val log: (String) -> Unit = {},
    private val clock: () -> Long = System::currentTimeMillis,
) {
    /**
     * A random routing ID, generated once per process. It is not derived from
     * the identity key, so nearby nodes cannot associate the routing layer
     * with the published contact identity. The record key remains
     * [NodeId.forPeer] of the identity, which is what contacts look up.
     */
    val nodeId: NodeId = NodeId.random()
    private val table = DhtRoutingTable(nodeId, config.k)
    private val records = ConcurrentHashMap<NodeId, DhtRecord>()
    private val pending = ConcurrentHashMap<Int, Pending>()
    private val transactions = AtomicInteger(1)
    private val requestWindowStart = AtomicLong(0)
    private val requestWindowCount = AtomicInteger(0)
    private val bootstrapLock = Any()
    private var bootstrap: List<Endpoint> = emptyList()

    @Volatile private var socket: DatagramSocket? = null
    @Volatile private var receiveThread: Thread? = null
    @Volatile private var running = false
    @Volatile private var publishedAt = 0L
    @Volatile private var publishedSequence = 0L
    @Volatile private var lastError: String? = null
    @Volatile private var bootstrapped = false
    private var maintenanceJob: Job? = null

    private class Pending(
        val deferred: CompletableDeferred<DhtPacket>,
        val address: InetAddress,
        val port: Int,
    )

    fun isRunning(): Boolean = running

    fun status(): DhtStatus = DhtStatus(
        running = running,
        nodeId = nodeId.toBase32(),
        udpPort = socket?.localPort ?: 0,
        nodes = table.size(),
        records = records.size,
        publishedAtEpochMs = publishedAt,
        bootstrapped = bootstrapped,
        lastError = lastError,
    )

    fun bootstrapNodes(): List<Endpoint> = synchronized(bootstrapLock) { bootstrap.toList() }

    fun setBootstrapNodes(nodes: List<Endpoint>) {
        val clean = nodes.filter { DhtAddresses.isValidEndpoint(it) }.distinctBy { it.label() }
        synchronized(bootstrapLock) { bootstrap = clean }
        if (running) scope.launch { runCatching { refreshNow() } }
    }

    fun start(nodes: List<Endpoint>) {
        synchronized(this) {
            if (running) return
            synchronized(bootstrapLock) {
                bootstrap = nodes.filter { DhtAddresses.isValidEndpoint(it) }.distinctBy { it.label() }
            }
            val bound = runCatching {
                DatagramSocket(null).apply {
                    reuseAddress = true
                    bind(InetSocketAddress(0))
                    soTimeout = 500
                }
            }.getOrNull()
            if (bound == null) {
                lastError = "could not open UDP socket"
                log("dht: could not open UDP socket")
                return
            }
            socket = bound
            running = true
            bootstrapped = false
            lastError = null
            receiveThread = Thread({ receiveLoop(bound) }, "mithaq-dht").apply {
                isDaemon = true
                start()
            }
            maintenanceJob = scope.launch {
                runCatching {
                    delay(300)
                    refreshNow()
                    publishSelf()
                }.onFailure {
                    lastError = it.message
                    log("dht: initial refresh failed: ${it.message}")
                }
                while (isActive && running) {
                    delay(config.maintenanceMs)
                    if (!running) break
                    runCatching { refreshNow() }
                        .onFailure { log("dht: refresh failed: ${it.message}") }
                    runCatching { publishSelf() }
                        .onFailure { log("dht: publish failed: ${it.message}") }
                    pruneRecords()
                }
            }
            log("dht: listening on UDP ${bound.localPort}, node ${nodeId.toBase32()}")
        }
    }

    fun stop() {
        synchronized(this) {
            if (!running) return
            running = false
            maintenanceJob?.cancel()
            maintenanceJob = null
            receiveThread?.interrupt()
            receiveThread = null
            runCatching { socket?.close() }
            socket = null
            pending.values.forEach { it.deferred.cancel() }
            pending.clear()
            records.clear()
            table.clear()
            bootstrapped = false
            publishedAt = 0L
            log("dht: stopped")
        }
    }

    /** Re-bootstrap after the underlying network changed. */
    fun onNetworkChanged() {
        if (!running) return
        table.clear()
        bootstrapped = false
        scope.launch {
            runCatching { refreshNow() }
                .onFailure { log("dht: network refresh failed: ${it.message}") }
            runCatching { publishSelf() }
                .onFailure { log("dht: network publish failed: ${it.message}") }
        }
    }

    /** Contacts the bootstrap endpoints and fills the routing table. */
    suspend fun refreshNow(): Boolean {
        if (!running) return false
        val seeds = seedContacts()
        if (seeds.isEmpty() && table.size() == 0) {
            bootstrapped = false
            lastError = "no bootstrap nodes configured"
            return false
        }
        val known = table.closest(nodeId, config.alpha)
        val targets = (seeds + known)
            .distinctBy { it.endpoint.label() }
            .take(config.k)
        val replies = coroutineScope {
            targets.map { contact ->
                async {
                    contact to request(
                        contact.endpoint,
                        DhtCodec.FIND_NODE,
                        target = nodeId,
                        expected = setOf(DhtCodec.NODES),
                        nodeIdForFailure = contact.id.takeUnless { contact.synthetic },
                    )
                }
            }.awaitAll()
        }
        var answered = 0
        replies.forEach { (contact, response) ->
            if (response == null) return@forEach
            answered += 1
            table.add(response.sender, contact.endpoint, clock())
            response.nodes.forEach { node ->
                if (node.id != nodeId) table.add(node.id, node.endpoint, clock())
            }
        }
        bootstrapped = answered > 0 || table.size() > 0
        if (!bootstrapped) {
            lastError = if (seeds.isEmpty()) "no bootstrap nodes configured" else "no bootstrap node answered"
        } else if (lastError?.startsWith("no bootstrap") == true) {
            lastError = null
        }
        return bootstrapped
    }

    /**
     * Publishes this device's current endpoints under its own identity key.
     * Returns how many remote nodes accepted the record.
     */
    suspend fun publishSelf(): Int {
        if (!running) return 0
        val now = clock()
        val addresses = addressProvider()
            .filter { DhtAddresses.isUsable(it, config.allowPrivateAddresses) }
            .distinctBy { it.label() }
            .take(DhtRecord.MAX_ENDPOINTS)
        val ticket = irohTicketProvider()
            ?.takeIf { it.isNotBlank() && it.length <= DhtRecord.MAX_TICKET }
        if (addresses.isEmpty() && ticket == null) {
            lastError = "no public address to publish"
            log("dht: no public address or Iroh ticket; record not published")
            return 0
        }
        if (bootstrapNodes().isEmpty() && table.size() == 0) {
            lastError = "no bootstrap nodes configured"
            return 0
        }
        val key = NodeId.forPeer(selfPublicKey)
        // Sequence is an epoch-millisecond stamp. Keep it monotonic locally and
        // never let a record received for this key push it into the future.
        val sequence = maxOf(now, publishedSequence + 1)
            .coerceAtMost(now + config.clockSkewMs)
        val record = DhtRecord(
            publicKey = selfPublicKey,
            sequence = sequence,
            expiresAtEpochMs = now + config.recordTtlMs,
            endpoints = addresses,
            irohTicket = ticket,
        )
        val stored = storeRecord(record, now)
        if (stored == STATUS_OK) publishedSequence = sequence
        val closest = lookupNodes(key, config.k)
        // Send in parallel: a single slow node must not hold up the rest of
        // the publish, and the maintenance loop should stay short.
        val replies = coroutineScope {
            closest.map { contact ->
                async {
                    request(
                        contact.endpoint,
                        DhtCodec.STORE,
                        record = record,
                        expected = setOf(DhtCodec.STORED),
                        nodeIdForFailure = contact.id.takeUnless { contact.synthetic },
                    )
                }
            }.awaitAll()
        }
        val accepted = replies.count { reply ->
            reply?.type == DhtCodec.STORED && reply.status == STATUS_OK
        }
        if (accepted > 0) {
            publishedAt = now
            lastError = null
        } else {
            lastError = when {
                closest.isEmpty() -> "no DHT nodes known yet"
                else -> "no node accepted the record"
            }
        }
        log("dht: published to $accepted/${closest.size} node(s)")
        return accepted
    }

    /** Finds a contact's record by its identity public key. */
    suspend fun lookup(publicKey: ByteArray): DhtPeer? {
        if (!running) return null
        if (publicKey.size != 32) return null
        val key = NodeId.forPeer(publicKey)
        val now = clock()
        records[key]
            ?.takeIf { !it.isExpired(now, config.clockSkewMs) }
            ?.let { cached ->
                if (DhtRecord.verify(
                        cached,
                        publicKey,
                        now,
                        config.maxRecordTtlMs,
                        config.clockSkewMs,
                        config.allowPrivateAddresses,
                    )
                ) {
                    return DhtPeer(
                        publicKey = cached.publicKey.copyOf(),
                        contactId = ContactId.fromPublicKey(cached.publicKey),
                        endpoints = cached.endpoints,
                        irohTicket = cached.irohTicket,
                        expiresAtEpochMs = cached.expiresAtEpochMs,
                    )
                }
            }
        val found = findValue(key, publicKey) ?: return null
        return DhtPeer(
            publicKey = found.publicKey.copyOf(),
            contactId = ContactId.fromPublicKey(found.publicKey),
            endpoints = found.endpoints,
            irohTicket = found.irohTicket,
            expiresAtEpochMs = found.expiresAtEpochMs,
        )
    }

    /** Adds bootstrap endpoints without restarting the node. */
    fun addBootstrapNode(endpoint: Endpoint): Boolean {
        if (!DhtAddresses.isValidEndpoint(endpoint)) return false
        val current = bootstrapNodes()
        if (current.any { it.label() == endpoint.label() }) return false
        setBootstrapNodes(current + endpoint)
        return true
    }

    fun removeBootstrapNode(endpoint: Endpoint): Boolean {
        val current = bootstrapNodes()
        if (current.none { it.label() == endpoint.label() }) return false
        setBootstrapNodes(current.filterNot { it.label() == endpoint.label() })
        return true
    }

    private suspend fun lookupNodes(target: NodeId, count: Int): List<DhtContact> {
        val shortlist = initialShortlist(target)
        val queried = HashSet<NodeId>()
        val deadline = clock() + config.lookupTimeoutMs
        while (running && clock() < deadline) {
            val candidates = closerCandidates(shortlist, queried, target)
            if (candidates.isEmpty()) break
            val results = coroutineScope {
                candidates.map { contact ->
                    async {
                        queried += contact.id
                        contact to request(
                            contact.endpoint,
                            DhtCodec.FIND_NODE,
                            target = target,
                            expected = setOf(DhtCodec.NODES),
                            nodeIdForFailure = contact.id.takeUnless { contact.synthetic },
                        )
                    }
                }.awaitAll()
            }
            var added = false
            results.forEach { (contact, response) ->
                if (response == null) return@forEach
                table.add(response.sender, contact.endpoint, clock())
                response.nodes.forEach { node ->
                    if (node.id != nodeId && shortlist.putIfAbsent(
                            node.id,
                            DhtContact(node.id, node.endpoint, clock()),
                        ) == null
                    ) {
                        added = true
                    }
                    if (node.id != nodeId) table.add(node.id, node.endpoint, clock())
                }
            }
            if (!added && !hasCloserUnqueried(shortlist, queried, target)) break
        }
        return shortlist.values
            .sortedWith { a, b -> NodeId.compareDistance(a.id, b.id, target) }
            .take(count)
    }

    private suspend fun findValue(key: NodeId, expectedPublicKey: ByteArray): DhtRecord? {
        val shortlist = initialShortlist(key)
        val queried = HashSet<NodeId>()
        val deadline = clock() + config.lookupTimeoutMs
        while (running && clock() < deadline) {
            val candidates = closerCandidates(shortlist, queried, key)
            if (candidates.isEmpty()) break
            val results = coroutineScope {
                candidates.map { contact ->
                    async {
                        queried += contact.id
                        contact to request(
                            contact.endpoint,
                            DhtCodec.GET,
                            target = key,
                            expected = setOf(DhtCodec.VALUE),
                            nodeIdForFailure = contact.id.takeUnless { contact.synthetic },
                        )
                    }
                }.awaitAll()
            }
            var added = false
            results.forEach { (contact, response) ->
                if (response == null) return@forEach
                table.add(response.sender, contact.endpoint, clock())
                val record = response.record
                if (record != null) {
                    val now = clock()
                    if (record.key == key &&
                        DhtRecord.verify(
                            record,
                            expectedPublicKey,
                            now,
                            config.maxRecordTtlMs,
                            config.clockSkewMs,
                            config.allowPrivateAddresses,
                        )
                    ) {
                        if (storeRecord(record, now) == STATUS_STALE) {
                            return records[key] ?: record
                        }
                        return record
                    }
                }
                response.nodes.forEach { node ->
                    if (node.id != nodeId && shortlist.putIfAbsent(
                            node.id,
                            DhtContact(node.id, node.endpoint, clock()),
                        ) == null
                    ) {
                        added = true
                    }
                    if (node.id != nodeId) table.add(node.id, node.endpoint, clock())
                }
            }
            if (!added && !hasCloserUnqueried(shortlist, queried, key)) break
        }
        return null
    }

    private fun closerCandidates(
        shortlist: Map<NodeId, DhtContact>,
        queried: Set<NodeId>,
        target: NodeId,
    ): List<DhtContact> = shortlist.values
        .filter { it.id !in queried }
        .sortedWith { a, b -> NodeId.compareDistance(a.id, b.id, target) }
        .take(config.alpha)

    private fun hasCloserUnqueried(
        shortlist: Map<NodeId, DhtContact>,
        queried: Set<NodeId>,
        target: NodeId,
    ): Boolean {
        val closestQueried = shortlist.values
            .filter { it.id in queried }
            .minWithOrNull { a, b -> NodeId.compareDistance(a.id, b.id, target) }
            ?: return true
        return shortlist.values.any {
            it.id !in queried && NodeId.compareDistance(it.id, closestQueried.id, target) < 0
        }
    }

    private fun seedContacts(): List<DhtContact> = synchronized(bootstrapLock) {
        bootstrap.map { endpoint ->
            val id = NodeId.fromBytes(
                sha256(BOOTSTRAP_DOMAIN, endpoint.label().toByteArray(Charsets.US_ASCII))
                    .copyOf(NodeId.SIZE),
            )
            DhtContact(id, endpoint, clock(), synthetic = true)
        }
    }

    /**
     * Starting contacts for a lookup. Bootstrap nodes are only mixed in while
     * the table is still small, so steady-state lookups do not keep revealing
     * every query to the same seed nodes.
     */
    private fun initialShortlist(target: NodeId): LinkedHashMap<NodeId, DhtContact> {
        val shortlist = LinkedHashMap<NodeId, DhtContact>()
        table.closest(target, config.k).forEach { shortlist[it.id] = it }
        if (table.size() < config.k) {
            seedContacts().forEach { seed -> shortlist.putIfAbsent(seed.id, seed) }
        }
        return shortlist
    }

    private suspend fun request(
        endpoint: Endpoint,
        type: Int,
        target: NodeId? = null,
        record: DhtRecord? = null,
        expected: Set<Int>,
        nodeIdForFailure: NodeId? = null,
    ): DhtPacket? {
        val bound = socket ?: return null
        val address = DhtAddresses.rawAddress(endpoint.host)
        if (address == null || endpoint.port !in 1..65535) {
            lastError = "invalid endpoint ${endpoint.label()}"
            return null
        }
        repeat(config.requestRetries + 1) {
            val transaction = transactions.getAndIncrement() and 0xffff
            val deferred = CompletableDeferred<DhtPacket>()
            pending[transaction] = Pending(deferred, address, endpoint.port)
            val bytes = runCatching {
                DhtCodec.encode(
                    DhtPacket(
                        type = type,
                        transaction = transaction,
                        sender = nodeId,
                        target = target,
                        record = record,
                    ),
                )
            }.getOrNull()
            if (bytes == null) {
                pending.remove(transaction)
                lastError = "could not encode request"
                return null
            }
            val sent = runCatching {
                bound.send(DatagramPacket(bytes, bytes.size, address, endpoint.port))
            }.isSuccess
            if (!sent) {
                pending.remove(transaction)
                if (nodeIdForFailure != null) table.markFailure(nodeIdForFailure)
                lastError = "could not send to ${endpoint.label()}"
                return null
            }
            try {
                val response = withTimeoutOrNull(config.requestTimeoutMs) { deferred.await() }
                if (response != null && (expected.isEmpty() || response.type in expected)) {
                    return response
                }
            } finally {
                pending.remove(transaction)
            }
        }
        if (nodeIdForFailure != null) table.markFailure(nodeIdForFailure)
        return null
    }

    private fun storeRecord(record: DhtRecord?, nowEpochMs: Long): Int {
        if (record == null) return STATUS_REJECTED
        if (!DhtRecord.verify(
                record,
                expectedPublicKey = null,
                nowEpochMs = nowEpochMs,
                maxTtlMs = config.maxRecordTtlMs,
                clockSkewMs = config.clockSkewMs,
                allowPrivateAddresses = config.allowPrivateAddresses,
            )
        ) {
            return STATUS_REJECTED
        }
        if (!record.hasUsableAddress(config.allowPrivateAddresses) && record.irohTicket == null) {
            return STATUS_REJECTED
        }
        val existing = records[record.key]
        if (existing != null && record.sequence <= existing.sequence) return STATUS_STALE
        if (records.size >= config.maxRecords && existing == null) {
            val expired = records.entries.firstOrNull {
                it.value.isExpired(nowEpochMs, config.clockSkewMs)
            } ?: return STATUS_REJECTED
            records.remove(expired.key)
        }
        records[record.key] = record
        return STATUS_OK
    }

    private fun pruneRecords() {
        val now = clock()
        records.entries.removeIf { it.value.isExpired(now, config.clockSkewMs) }
    }

    private fun receiveLoop(bound: DatagramSocket) {
        val buffer = ByteArray(DhtCodec.MAX_DATAGRAM)
        while (running && !bound.isClosed) {
            val datagram = DatagramPacket(buffer, buffer.size)
            try {
                bound.receive(datagram)
            } catch (timeout: SocketTimeoutException) {
                continue
            } catch (closed: Exception) {
                break
            }
            val data = datagram.data.copyOfRange(datagram.offset, datagram.offset + datagram.length)
            val message = DhtCodec.decode(data) ?: continue
            if (message.sender == nodeId) continue
            if (DhtCodec.isResponse(message.type)) {
                val entry = pending[message.transaction] ?: continue
                // Only the node that was asked may answer. A spoofed node ID
                // alone is not enough to complete a request.
                if (entry.address != datagram.address || entry.port != datagram.port) continue
                if (pending.remove(message.transaction, entry)) {
                    entry.deferred.complete(message)
                }
            } else {
                val source = Endpoint(
                    datagram.address.hostAddress ?: continue,
                    datagram.port,
                )
                runCatching { handleRequest(message, source) }
                    .onFailure { log("dht: request failed: ${it.message}") }
            }
        }
    }

    private fun handleRequest(message: DhtPacket, source: Endpoint) {
        val now = clock()
        if (!allowRequest(now)) return
        // Only routable addresses belong in the table. A peer behind NAT can
        // still query us, but its private source is useless as a contact.
        if (DhtAddresses.isUsable(source, config.allowPrivateAddresses)) {
            table.add(message.sender, source, now)
        }
        when (message.type) {
            DhtCodec.PING -> send(source, DhtPacket(DhtCodec.PONG, message.transaction, nodeId))
            DhtCodec.FIND_NODE -> {
                val target = message.target ?: return
                val nodes = table.closest(target, minOf(config.k, 12))
                    .map { DhtNodeInfo(it.id, it.endpoint) }
                send(
                    source,
                    DhtPacket(
                        DhtCodec.NODES,
                        message.transaction,
                        nodeId,
                        nodes = nodes,
                    ),
                )
            }
            DhtCodec.STORE -> {
                val status = storeRecord(message.record, now)
                send(
                    source,
                    DhtPacket(
                        DhtCodec.STORED,
                        message.transaction,
                        nodeId,
                        status = status,
                    ),
                )
            }
            DhtCodec.GET -> {
                val target = message.target ?: return
                val record = records[target]
                    ?.takeIf { !it.isExpired(now, config.clockSkewMs) }
                send(
                    source,
                    DhtPacket(
                        DhtCodec.VALUE,
                        message.transaction,
                        nodeId,
                        record = record,
                        status = if (record == null) STATUS_NOT_FOUND else STATUS_OK,
                    ),
                )
            }
        }
    }

    private fun send(endpoint: Endpoint, packet: DhtPacket) {
        val bound = socket ?: return
        val address = DhtAddresses.rawAddress(endpoint.host) ?: return
        val bytes = runCatching { DhtCodec.encode(packet) }.getOrNull() ?: return
        runCatching {
            bound.send(DatagramPacket(bytes, bytes.size, address, endpoint.port))
        }.onFailure { lastError = it.message }
    }

    /**
     * Very small guard against using the node as a UDP amplifier. It is not a
     * precise limiter, just enough to keep a flood from turning every request
     * into a larger reply.
     */
    private fun allowRequest(nowEpochMs: Long): Boolean {
        val start = requestWindowStart.get()
        if (nowEpochMs - start >= 1_000L || nowEpochMs < start) {
            if (requestWindowStart.compareAndSet(start, nowEpochMs)) {
                requestWindowCount.set(0)
            }
        }
        return requestWindowCount.incrementAndGet() <= MAX_REQUESTS_PER_SECOND
    }

    companion object {
        const val STATUS_OK = 0
        const val STATUS_NOT_FOUND = 1
        const val STATUS_REJECTED = 2
        const val STATUS_STALE = 3

        private const val MAX_REQUESTS_PER_SECOND = 120
        private val BOOTSTRAP_DOMAIN = "mithaq/dht/bootstrap/v1".toByteArray(Charsets.US_ASCII)
    }
}
