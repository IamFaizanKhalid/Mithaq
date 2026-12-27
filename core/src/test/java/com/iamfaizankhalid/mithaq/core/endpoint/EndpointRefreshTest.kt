package com.iamfaizankhalid.mithaq.core.endpoint

import com.iamfaizankhalid.mithaq.core.contacts.Contact
import com.iamfaizankhalid.mithaq.core.contacts.ContactStore
import com.iamfaizankhalid.mithaq.core.identity.Identity
import com.iamfaizankhalid.mithaq.core.transport.IrohTicket
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.Closeable
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.SocketException
import java.nio.file.Files
import java.util.concurrent.ConcurrentHashMap
import kotlin.concurrent.thread

class EndpointRefreshTest {
    private val now = 1_700_000_000_000L

    @Test
    fun bencodeIsCanonicalAndRoundTrips() {
        val encoded = Bencode.encode(
            mapOf(
                "b" to 2L,
                "a" to "x",
                "c" to listOf(1L, byteArrayOf(9, 8)),
            ),
        )
        assertEquals("d1:a1:x1:bi2e1:cli1e2:\u0009\u0008ee", String(encoded, Charsets.ISO_8859_1))

        @Suppress("UNCHECKED_CAST")
        val decoded = Bencode.decode(encoded) as Map<String, Any?>
        assertEquals("x", String(decoded["a"] as ByteArray))
        assertEquals(2L, decoded["b"])
        val list = decoded["c"] as List<*>
        assertEquals(1L, list[0])
        assertArrayEquals(byteArrayOf(9, 8), list[1] as ByteArray)

        assertNull(Bencode.decode("3:ab".toByteArray()))
        assertNull(Bencode.decode("i12x".toByteArray()))
        assertNull(Bencode.decode("d1:ai1ee".toByteArray().copyOf(6)))
    }

    @Test
    fun bep44SignatureBindsSaltSequenceAndValue() {
        val seed = ByteArray(32) { (it + 1).toByte() }
        val publicKey = com.iamfaizankhalid.mithaq.core.identity.Ed25519.publicKey(seed)
        val salt = ByteArray(32) { (it * 3).toByte() }
        val value = """{"hello":"world"}""".toByteArray()
        val signature = Bep44.sign(seed, salt, 42L, value)

        assertTrue(Bep44.verify(publicKey, salt, 42L, value, signature))
        assertFalse(Bep44.verify(publicKey, salt, 43L, value, signature))
        assertFalse(Bep44.verify(publicKey, salt, 42L, value + byteArrayOf(1), signature))
        assertFalse(Bep44.verify(publicKey, salt.copyOf().also { it[0] = 7 }, 42L, value, signature))
        assertEquals(
            "4:salt32:" + String(salt, Charsets.ISO_8859_1) +
                "3:seqi42e1:v17:{\"hello\":\"world\"}",
            String(Bep44.signingInput(salt, 42L, value), Charsets.ISO_8859_1),
        )
    }

    @Test
    fun bep44TestVectorVerifies() {
        val publicKey = hex("77ff84905a91936367c01360803104f92432fcd904a43511876df5cdf3e7e548")
        val salt = "foobar".toByteArray(Charsets.US_ASCII)
        val value = "Hello World!".toByteArray(Charsets.US_ASCII)
        val signature = hex(
            "6834284b6b24c3204eb2fea824d82f88883a3d95e8b4a21b8c0ded553d17d17d" +
                "df9a8a7104b1258f30bed3787e6cb896fca78c58f8e03b5f18f14951a87d9a08",
        )
        assertTrue(Bep44.verify(publicKey, salt, 1L, value, signature))
        assertFalse(Bep44.verify(publicKey, salt, 2L, value, signature))
        assertEquals(
            "411eba73b6f087ca51a3795d9c8c938d365e32c1",
            EndpointLookup.dhtTarget(publicKey, salt).joinToString("") { "%02x".format(it) },
        )
    }

    @Test
    fun oversizedRecordIsTrimmedToFitTheDhtValueLimit() {
        val alice = Identity.generate()
        val local = LocalEndpoint(
            endpointId = "ef".repeat(32),
            relay = "https://aps1.relay.example/",
            relays = (1..7).map { "https://relay$it.example/" },
            directAddresses = (1..16).map { "203.0.113.$it:47822" },
            tcpAddresses = (1..8).map { "198.51.100.$it:47821" },
        )
        val record = EndpointRecord.create(alice, local, issuedAt = now, ttlMs = 60_000)
        assertTrue(Bencode.encode(record.toBytes()).size <= Bep44.MAX_VALUE_BYTES)
        assertNull(record.rejectionReason(contactFor(alice), now))
        assertTrue(record.directAddresses.size >= 1)
    }

    @Test
    fun pairwiseSaltIsSymmetricAndContactSpecific() {
        val alice = Identity.generate()
        val bob = Identity.generate()
        val carol = Identity.generate()

        val fromAlice = EndpointLookup.pairwiseSalt(
            alice.contactId,
            bob.contactId,
            alice.privateKey,
            bob.publicKey,
        )
        val fromBob = EndpointLookup.pairwiseSalt(
            bob.contactId,
            alice.contactId,
            bob.privateKey,
            alice.publicKey,
        )
        assertArrayEquals(fromAlice, fromBob)
        assertEquals(32, fromAlice.size)

        val stranger = Identity.generate()
        val other = EndpointLookup.pairwiseSalt(
            stranger.contactId,
            bob.contactId,
            stranger.privateKey,
            bob.publicKey,
        )
        assertFalse(fromAlice.contentEquals(other))
        assertFalse(fromAlice.contentEquals(alice.publicKey))
        assertFalse(fromAlice.contentEquals(bob.publicKey))
        assertTrue(carol.publicKey.isNotEmpty())

        val target = EndpointLookup.dhtTarget(alice.signingPublicKey, fromAlice)
        assertEquals(20, target.size)
        assertFalse(target.contentEquals(EndpointLookup.dhtTarget(alice.signingPublicKey, other)))
    }

    @Test
    fun signedRecordVerifiesOnlyForTheRightContactAndTimeWindow() {
        val alice = Identity.generate()
        val bob = Identity.generate()
        val local = LocalEndpoint(
            endpointId = "ab".repeat(32),
            relay = "https://aps1.relay.example/",
            relays = listOf("https://euc1.relay.example/", "http://bad.example/"),
            directAddresses = listOf("203.0.113.5:47822", "bad"),
            tcpAddresses = listOf("203.0.113.5:47821"),
        )
        val record = EndpointRecord.create(alice, local, issuedAt = now - 1_000, ttlMs = 60_000)
        val contact = contactFor(alice)

        assertNull(record.rejectionReason(contact, now))
        assertTrue(record.verify(contact, now))
        assertEquals(listOf("https://euc1.relay.example/"), record.relays)
        assertEquals(listOf("203.0.113.5:47822"), record.directAddresses)
        assertEquals("record is expired", record.rejectionReason(contact, now + 60_000))
        assertEquals("signature does not match", record.copy(directAddresses = listOf("198.51.100.9:47822")).rejectionReason(contact, now))
        assertNotNull(record.copy(relay = "https://other.relay.example/").rejectionReason(contact, now))
        assertNotNull(record.rejectionReason(contact.copy(signingKey = bob.signingPublicKey), now))
        assertNotNull(record.rejectionReason(contact.copy(contactId = bob.contactId), now))

        val decoded = EndpointRecord.fromBytes(record.toBytes())
        assertEquals(record, decoded)
        val ticket = JSONObject(record.toTicket())
        assertEquals(record.endpointId, ticket.getString("id"))
        assertEquals(record.relay, ticket.getString("relay"))
        assertEquals(1, ticket.getJSONArray("addrs").length())
        assertEquals(1, ticket.getJSONArray("tcp").length())
    }

    @Test
    fun dhtPublishAndLookupRoundTripThroughLocalNode() = runBlocking {
        val alice = Identity.generate()
        val bob = Identity.generate()
        val aliceDirectory = DirectoryFixture(alice)
        val bobDirectory = DirectoryFixture(bob)
        FakeDht().use { dht ->
            val client = DhtClient(
                bootstrap = listOf("127.0.0.1" to dht.port),
                allowPrivateNodes = true,
                queryTimeoutMs = 500,
                overallTimeoutMs = 2_000,
            )
            val local = LocalEndpoint(
                endpointId = "cd".repeat(32),
                relay = "https://aps1.relay.example/",
                relays = listOf("https://euc1.relay.example/", "https://use1.relay.example/"),
                directAddresses = listOf("203.0.113.10:47822"),
                tcpAddresses = listOf("203.0.113.10:47821"),
            )
            val aliceNode = EndpointDirectory(
                identity = alice,
                contacts = aliceDirectory.contacts,
                dht = client,
                clock = { now },
            )
            val bobNode = EndpointDirectory(
                identity = bob,
                contacts = bobDirectory.contacts,
                dht = client,
                clock = { now },
            )
            // Alice has Bob; Bob has Alice.
            aliceDirectory.contacts.upsert(contactFor(bob, approved = true))
            bobDirectory.contacts.upsert(contactFor(alice, approved = true))

            val published = aliceNode.publishAll(local)
            assertEquals(1, published.contacts)
            assertTrue(published.stored >= 1)
            assertEquals(1, dht.storedCount())
            assertTrue(dht.lastPutVerified)

            val resolved = bobNode.lookup(bobDirectory.contacts.get(alice.contactId)!!)
            assertNotNull(resolved)
            assertEquals(local.endpointId, resolved!!.endpointId)
            assertEquals(local.relay, resolved.relay)
            assertEquals(local.relays, resolved.relays)
            assertEquals(local.directAddresses, resolved.directAddresses)
            assertEquals(local.tcpAddresses, resolved.tcpAddresses)

            val saved = bobDirectory.contacts.get(alice.contactId)!!.irohTicket
            val savedJson = JSONObject(saved!!)
            assertEquals(local.endpointId, savedJson.getString("id"))
            assertEquals(local.relay, savedJson.getString("relay"))

            // An expired record is rejected and leaves the saved ticket alone.
            val expiredDirectory = EndpointDirectory(
                identity = bob,
                contacts = bobDirectory.contacts,
                dht = client,
                clock = { now + EndpointRecord.DEFAULT_TTL_MS + 1_000 },
            )
            assertNull(expiredDirectory.lookup(bobDirectory.contacts.get(alice.contactId)!!))
        }
    }

    @Test
    fun switchingBootstrapTakesEffectImmediately() = runBlocking {
        val alice = Identity.generate()
        val bob = Identity.generate()
        val aliceDirectory = DirectoryFixture(alice)
        val bobDirectory = DirectoryFixture(bob)
        FakeDht().use { first ->
            FakeDht().use { second ->
                val client = DhtClient(
                    bootstrap = listOf("127.0.0.1" to first.port),
                    allowPrivateNodes = true,
                    queryTimeoutMs = 1_500,
                    overallTimeoutMs = 5_000,
                )
                val aliceNode = EndpointDirectory(
                    identity = alice,
                    contacts = aliceDirectory.contacts,
                    dht = client,
                    clock = { now },
                )
                val bobNode = EndpointDirectory(
                    identity = bob,
                    contacts = bobDirectory.contacts,
                    dht = client,
                    clock = { now },
                )
                aliceDirectory.contacts.upsert(contactFor(bob, approved = true))
                bobDirectory.contacts.upsert(contactFor(alice, approved = true))
                val local = LocalEndpoint(
                    endpointId = "ab".repeat(32),
                    relay = null,
                    relays = emptyList(),
                    directAddresses = listOf("203.0.113.20:47822"),
                    tcpAddresses = emptyList(),
                )

                assertEquals(1, aliceNode.publishAll(local).contacts)
                assertEquals(1, first.storedCount())
                assertEquals(0, second.storedCount())
                assertNotNull(bobNode.lookup(bobDirectory.contacts.get(alice.contactId)!!))

                client.setBootstrap(listOf("127.0.0.1" to second.port))
                assertNull(bobNode.lookup(bobDirectory.contacts.get(alice.contactId)!!))
                assertEquals(1, aliceNode.publishAll(local).contacts)
                assertEquals(1, second.storedCount())
                assertNotNull(bobNode.lookup(bobDirectory.contacts.get(alice.contactId)!!))
            }
        }
    }

    @Test
    fun restoredDeviceFindsPeerUsingPreRestoreKeyUntilAcknowledged() = runBlocking {
        val oldA07 = Identity.generate()
        val firstRestore = Identity.successorOf(oldA07)
        val restoredA07 = Identity.successorOf(firstRestore)
        val a35 = Identity.generate()
        val a07 = DirectoryFixture(restoredA07)
        val a35Fixture = DirectoryFixture(a35)
        FakeDht().use { dht ->
            val client = DhtClient(
                bootstrap = listOf("127.0.0.1" to dht.port),
                allowPrivateNodes = true,
                queryTimeoutMs = 500,
                overallTimeoutMs = 2_000,
            )
            val a07Node = EndpointDirectory(
                identity = restoredA07,
                contacts = a07.contacts,
                dht = client,
                clock = { now },
            )
            val a35Node = EndpointDirectory(
                identity = a35,
                contacts = a35Fixture.contacts,
                dht = client,
                clock = { now },
            )
            // A35 still knows A07's pre-restore identity; restored A07 knows
            // A35 and is waiting to announce its new identity on the first
            // connection. The backup recorded which old key A35 knew.
            a35Fixture.contacts.upsert(contactFor(oldA07, approved = true))
            a07.contacts.upsert(contactFor(a35, approved = true))
            a07.contacts.markAllAwaitingMyRotation(
                defaultKnownLocalKeyId = oldA07.contactId,
            )
            assertEquals(
                oldA07.contactId,
                a07.contacts.get(a35.contactId)!!.knownLocalKeyId,
            )

            val local = LocalEndpoint(
                endpointId = "ab".repeat(32),
                relay = "https://aps1.relay.example/",
                relays = emptyList(),
                directAddresses = emptyList(),
                tcpAddresses = listOf("198.51.100.20:47821"),
            )
            assertEquals(1, a35Node.publishAll(local).contacts)

            val resolved = a07Node.lookup(a07.contacts.get(a35.contactId)!!)
            assertNotNull(resolved)
            assertEquals(local.endpointId, resolved!!.endpointId)

            // After A35 acknowledges the move, normal new-identity lookups
            // apply and the old pairwise address no longer resolves.
            a07.contacts.markMyRotationDelivered(a35.contactId, restoredA07.contactId)
            assertNull(a07Node.lookup(a07.contacts.get(a35.contactId)!!))
        }
    }

    @Test
    fun restoredDevicePublishesOldIdentityRecordForUnsyncedContact() = runBlocking {
        val oldA07 = Identity.generate()
        val restoredA07 = Identity.successorOf(oldA07)
        val a35 = Identity.generate()
        val a07 = DirectoryFixture(restoredA07)
        val a35Fixture = DirectoryFixture(a35)
        FakeDht().use { dht ->
            val client = DhtClient(
                bootstrap = listOf("127.0.0.1" to dht.port),
                allowPrivateNodes = true,
                queryTimeoutMs = 500,
                overallTimeoutMs = 2_000,
            )
            val a07Node = EndpointDirectory(
                identity = restoredA07,
                contacts = a07.contacts,
                dht = client,
                clock = { now },
            )
            val a35Node = EndpointDirectory(
                identity = a35,
                contacts = a35Fixture.contacts,
                dht = client,
                clock = { now },
            )
            // A35 still has restored A07 under the old key and signing key.
            a35Fixture.contacts.upsert(contactFor(oldA07, approved = true))
            a07.contacts.upsert(contactFor(a35, approved = true))
            a07.contacts.markAllAwaitingMyRotation(
                defaultKnownLocalKeyId = oldA07.contactId,
            )

            val local = LocalEndpoint(
                endpointId = "ef".repeat(32),
                relay = null,
                relays = emptyList(),
                directAddresses = listOf("203.0.113.44:47822"),
                tcpAddresses = emptyList(),
            )
            assertEquals(1, a07Node.publishAll(local).contacts)

            // A35 verifies the record against the old identity key it knows.
            val resolved = a35Node.lookup(a35Fixture.contacts.get(oldA07.contactId)!!)
            assertNotNull(resolved)
            assertEquals(local.endpointId, resolved!!.endpointId)
            assertEquals(oldA07.contactId, resolved.contactId)

            // Once synced, publication moves to the fresh current identity.
            // A peer that adopted the new key resolves the fresh record; the
            // previously published address stays in the DHT only until its
            // TTL expires.
            a07.contacts.markMyRotationDelivered(a35.contactId, restoredA07.contactId)
            assertEquals(1, a07Node.publishAll(local.copy(endpointId = "12".repeat(32))).contacts)
            val adopted = a35Fixture.contacts.applyKeyChange(
                oldA07.contactId,
                restoredA07.publicKey,
                restoredA07.signingPublicKey,
            )
            assertNotNull(adopted)
            val fresh = a35Node.lookup(a35Fixture.contacts.get(restoredA07.contactId)!!)
            assertNotNull(fresh)
            assertEquals("12".repeat(32), fresh!!.endpointId)
        }
    }

    @Test
    fun lookupPreservesPreviousRelayWhenFreshRecordHasNoRelay() = runBlocking {
        val alice = Identity.generate()
        val bob = Identity.generate()
        val aliceDirectory = DirectoryFixture(alice)
        val bobDirectory = DirectoryFixture(bob)
        FakeDht().use { dht ->
            val client = DhtClient(
                bootstrap = listOf("127.0.0.1" to dht.port),
                allowPrivateNodes = true,
                queryTimeoutMs = 500,
                overallTimeoutMs = 2_000,
            )
            var clock = now
            val aliceNode = EndpointDirectory(
                identity = alice,
                contacts = aliceDirectory.contacts,
                dht = client,
                clock = { clock },
            )
            val bobNode = EndpointDirectory(
                identity = bob,
                contacts = bobDirectory.contacts,
                dht = client,
                clock = { clock },
            )
            aliceDirectory.contacts.upsert(contactFor(bob, approved = true))
            bobDirectory.contacts.upsert(contactFor(alice, approved = true))

            val initial = LocalEndpoint(
                endpointId = "cd".repeat(32),
                relay = "https://aps1.relay.example/",
                relays = listOf("https://euc1.relay.example/"),
                directAddresses = listOf("203.0.113.10:47822"),
                tcpAddresses = emptyList(),
            )
            assertTrue(aliceNode.publishAll(initial).stored >= 1)
            assertNotNull(bobNode.lookup(bobDirectory.contacts.get(alice.contactId)!!))

            clock += 1_000L
            val relayless = initial.copy(
                relay = null,
                relays = emptyList(),
                directAddresses = listOf("203.0.113.11:47822"),
            )
            assertTrue(aliceNode.publishAll(relayless).stored >= 1)
            val record = bobNode.lookup(bobDirectory.contacts.get(alice.contactId)!!)
            assertNotNull(record)
            assertNull(record!!.relay)

            val savedTicket = bobDirectory.contacts.get(alice.contactId)!!.irohTicket
            assertEquals(
                listOf("https://aps1.relay.example/", "https://euc1.relay.example/"),
                IrohTicket.relays(savedTicket),
            )
            val savedAddrs = JSONObject(savedTicket!!).getJSONArray("addrs")
            assertEquals(1, savedAddrs.length())
            assertEquals("203.0.113.11:47822", savedAddrs.getString(0))
        }
    }

    @Test
    fun unchangedPublishIsSkippedUntilRenewalWindowOrAddressChange() = runBlocking {
        val alice = Identity.generate()
        val bob = Identity.generate()
        val aliceDirectory = DirectoryFixture(alice)
        val bobDirectory = DirectoryFixture(bob)
        aliceDirectory.contacts.upsert(contactFor(bob, approved = true))
        bobDirectory.contacts.upsert(contactFor(alice, approved = true))
        FakeDht().use { dht ->
            val client = DhtClient(
                bootstrap = listOf("127.0.0.1" to dht.port),
                allowPrivateNodes = true,
                queryTimeoutMs = 500,
                overallTimeoutMs = 2_000,
            )
            var clock = now
            val directory = EndpointDirectory(
                identity = alice,
                contacts = aliceDirectory.contacts,
                dht = client,
                clock = { clock },
            )
            val local = LocalEndpoint(
                endpointId = "ab".repeat(32),
                relay = null,
                relays = emptyList(),
                directAddresses = listOf("203.0.113.30:47822"),
                tcpAddresses = emptyList(),
            )
            val first = directory.publishAll(local)
            assertEquals(1, first.contacts)
            assertEquals(0, first.skipped)

            val repeated = directory.publishAll(local)
            assertEquals(0, repeated.contacts)
            assertEquals(0, repeated.stored)
            assertEquals(1, repeated.skipped)

            // Default 12 min TTL renews inside the last quarter (3 min).
            clock += 9 * 60_000L
            val renewed = directory.publishAll(local)
            assertEquals(1, renewed.contacts)
            assertEquals(0, renewed.skipped)

            val changed = local.copy(directAddresses = listOf("203.0.113.31:47822"))
            val moved = directory.publishAll(changed)
            assertEquals(1, moved.contacts)
            assertEquals(0, moved.skipped)
            clock += 1_000L
            val afterMove = directory.publishAll(changed)
            assertEquals(0, afterMove.contacts)
            assertEquals(1, afterMove.skipped)
        }
    }

    @Test
    fun unconfirmedPublishCountsFailedContacts() = runBlocking {
        val alice = Identity.generate()
        val bob = Identity.generate()
        val aliceDirectory = DirectoryFixture(alice)
        aliceDirectory.contacts.upsert(contactFor(bob, approved = true))
        // Hold then release a local UDP port so the DHT bootstrap points at
        // a port where nobody answers.
        val deadPort = DatagramSocket(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0)).use {
            it.localPort
        }
        val client = DhtClient(
            bootstrap = listOf("127.0.0.1" to deadPort),
            allowPrivateNodes = true,
            queryTimeoutMs = 150,
            overallTimeoutMs = 500,
        )
        val directory = EndpointDirectory(
            identity = alice,
            contacts = aliceDirectory.contacts,
            dht = client,
            clock = { now },
        )
        val local = LocalEndpoint(
            endpointId = "ab".repeat(32),
            relay = null,
            relays = emptyList(),
            directAddresses = listOf("203.0.113.30:47822"),
            tcpAddresses = emptyList(),
        )
        val result = directory.publishAll(local)
        assertEquals(0, result.contacts)
        assertEquals(0, result.stored)
        assertEquals(0, result.skipped)
        assertEquals(1, result.failed)
        assertFalse(result.confirmed)
    }

    private fun hex(text: String): ByteArray =
        ByteArray(text.length / 2) { index ->
            text.substring(index * 2, index * 2 + 2).toInt(16).toByte()
        }

    private class DirectoryFixture(val identity: Identity) {
        val contacts: ContactStore = run {
            val dir = Files.createTempDirectory("mithaq-endpoint-test").toFile()
            ContactStore(dir)
        }
    }

    private fun contactFor(identity: Identity, approved: Boolean = true) = Contact(
        contactId = identity.contactId,
        displayName = "Peer",
        publicKey = identity.publicKey.copyOf(),
        signingKey = identity.signingPublicKey.copyOf(),
        addedAtEpochMs = 1L,
        approved = approved,
    )

    /** Minimal BEP 44 node: stores one mutable item and verifies signatures. */
    private class FakeDht : Closeable {
        private val socket = DatagramSocket(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0))
        val port: Int get() = socket.localPort
        private val items = ConcurrentHashMap<String, Map<String, Any?>>()
        @Volatile var lastPutVerified = false
        private val nodeId = ByteArray(20) { 7 }
        private val token = byteArrayOf(1, 2, 3, 4)

        private val thread = thread(isDaemon = true, name = "fake-dht") {
            val buffer = ByteArray(8192)
            while (!socket.isClosed) {
                try {
                    val packet = DatagramPacket(buffer, buffer.size)
                    socket.receive(packet)
                    handle(packet)
                } catch (_: SocketException) {
                    break
                } catch (_: Exception) {
                    // Ignore malformed test packets.
                }
            }
        }

        fun storedCount(): Int = items.size

        private fun handle(packet: DatagramPacket) {
            @Suppress("UNCHECKED_CAST")
            val request = Bencode.decode(packet.data.copyOf(packet.length)) as? Map<String, Any?>
                ?: return
            val tx = request.bytes("t") ?: return
            val query = request.text("q")
            @Suppress("UNCHECKED_CAST")
            val args = request["a"] as? Map<String, Any?> ?: return
            val response = when (query) {
                "get" -> {
                    val target = args.bytes("target") ?: return
                    val item = items[target.joinToString("") { "%02x".format(it) }]
                    val r = ArrayList<Pair<String, Any?>>()
                    r += "id" to nodeId
                    r += "token" to token
                    if (item != null) r += item.entries.map { it.key to it.value }
                    mapOf("t" to tx, "y" to "r", "r" to r.toMap())
                }
                "put" -> {
                    val key = args.bytes("k") ?: return
                    val salt = args.bytes("salt") ?: return
                    val seq = args.long("seq") ?: return
                    val value = args.bytes("v") ?: return
                    val sig = args.bytes("sig") ?: return
                    val valid = Bep44.verify(key, salt, seq, value, sig) &&
                        args.bytes("token")?.contentEquals(token) == true
                    lastPutVerified = valid
                    if (valid) {
                        val target = EndpointLookup.dhtTarget(key, salt)
                        items[target.joinToString("") { "%02x".format(it) }] = mapOf(
                            "k" to key,
                            "seq" to seq,
                            "v" to value,
                            "sig" to sig,
                        )
                        mapOf("t" to tx, "y" to "r", "r" to mapOf("id" to nodeId))
                    } else {
                        mapOf("t" to tx, "y" to "e", "e" to listOf(206L, "invalid signature"))
                    }
                }
                else -> mapOf("t" to tx, "y" to "e", "e" to listOf(204L, "unsupported"))
            }
            val bytes = Bencode.encode(response)
            socket.send(DatagramPacket(bytes, bytes.size, packet.address, packet.port))
        }

        override fun close() {
            socket.close()
            thread.join(1_000)
        }
    }
}
