package com.iamfaizankhalid.mithaq.core.dht

import com.iamfaizankhalid.mithaq.core.contacts.Endpoint
import com.iamfaizankhalid.mithaq.core.identity.ContactId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DhtProtocolTest {
    private val publicKey = ByteArray(32) { (it + 1).toByte() }

    @Test
    fun peerKeyAndContactIdAreDerivedFromTheIdentityKey() {
        val key = NodeId.forPeer(publicKey)
        assertEquals(key, NodeId.forPeer(publicKey.copyOf()))
        assertEquals(ContactId.fromPublicKey(publicKey), DhtRecord(
            publicKey,
            sequence = 1,
            expiresAtEpochMs = 2,
            endpoints = emptyList(),
        ).contactId)
        assertFalse(key == NodeId.forNode(publicKey))
    }

    @Test
    fun recordRoundTripsWithoutPrivateInformation() {
        val record = DhtRecord(
            publicKey = publicKey,
            sequence = 1_700_000_000_000,
            expiresAtEpochMs = 1_700_000_600_000,
            endpoints = listOf(
                Endpoint("203.0.113.8", 47821),
                Endpoint("2001:db8::8", 47821),
            ),
            irohTicket = null,
        )
        val decoded = DhtRecord.decode(record.encode())
        assertNotNull(decoded)
        assertEquals(record, decoded)
        assertNull(decoded!!.irohTicket)
        assertEquals(record.key, decoded.key)
        assertTrue(record.encode().size < DhtRecord.MAX_BYTES)
    }

    @Test
    fun recordRejectsGarbageAndWrongVersion() {
        assertNull(DhtRecord.decode(ByteArray(0)))
        assertNull(DhtRecord.decode(ByteArray(64) { 9 }))
        val encoded = DhtRecord(
            publicKey,
            1,
            2,
            listOf(Endpoint("203.0.113.8", 47821)),
        ).encode()
        val wrongVersion = encoded.copyOf().also { it[0] = 9 }
        assertNull(DhtRecord.decode(wrongVersion))
    }

    @Test
    fun verifyChecksKeyExpiryAndAddresses() {
        val now = 1_000_000L
        val record = DhtRecord(
            publicKey,
            sequence = 10,
            expiresAtEpochMs = now + 10_000,
            endpoints = listOf(Endpoint("203.0.113.8", 47821)),
        )
        assertTrue(DhtRecord.verify(record, publicKey, now, 60_000))
        assertFalse(DhtRecord.verify(record, ByteArray(32) { 7 }, now, 60_000))
        assertFalse(DhtRecord.verify(record, publicKey, now + 120_000, 60_000))
        // A record cannot win the update race with a sequence from the future.
        assertFalse(
            DhtRecord.verify(
                DhtRecord(publicKey, now + 120_000, now + 10_000, listOf(Endpoint("203.0.113.8", 47821))),
                publicKey,
                now,
                60_000,
            ),
        )
        assertFalse(
            DhtRecord.verify(
                DhtRecord(publicKey, 10, now + 10_000, listOf(Endpoint("203.0.113.8", 0))),
                publicKey,
                now,
                60_000,
            ),
        )
    }

    @Test
    fun addressPolicyRejectsPrivateAndReservedAddresses() {
        assertTrue(DhtAddresses.isUsable(Endpoint("8.8.8.8", 3478), false))
        assertFalse(DhtAddresses.isUsable(Endpoint("192.168.1.5", 3478), false))
        assertFalse(DhtAddresses.isUsable(Endpoint("10.0.0.5", 3478), false))
        assertFalse(DhtAddresses.isUsable(Endpoint("100.64.1.5", 3478), false))
        assertFalse(DhtAddresses.isUsable(Endpoint("127.0.0.1", 3478), false))
        assertTrue(DhtAddresses.isUsable(Endpoint("127.0.0.1", 3478), true))
        assertTrue(DhtAddresses.isUsable(Endpoint("2001:db8::1", 3478), false))
        assertFalse(DhtAddresses.isUsable(Endpoint("fe80::1", 3478), false))
    }

    @Test
    fun packetCodecRoundTripsEveryMessage() {
        val sender = NodeId.forNode(publicKey)
        val target = NodeId.forPeer(publicKey)
        val nodes = listOf(DhtNodeInfo(sender, Endpoint("203.0.113.8", 9000)))
        val record = DhtRecord(
            publicKey,
            1,
            2,
            listOf(Endpoint("203.0.113.8", 47821)),
        )
        listOf(
            DhtPacket(DhtCodec.PING, 7, sender),
            DhtPacket(DhtCodec.FIND_NODE, 8, sender, target = target),
            DhtPacket(DhtCodec.NODES, 9, sender, nodes = nodes),
            DhtPacket(DhtCodec.STORE, 10, sender, record = record),
            DhtPacket(DhtCodec.STORED, 11, sender, status = KademliaDht.STATUS_OK),
            DhtPacket(DhtCodec.GET, 12, sender, target = target),
            DhtPacket(DhtCodec.VALUE, 13, sender, record = record, status = KademliaDht.STATUS_OK),
            DhtPacket(DhtCodec.ERROR, 14, sender, status = 1, error = "bad"),
        ).forEach { packet ->
            val decoded = DhtCodec.decode(DhtCodec.encode(packet))
            assertEquals(packet.type, decoded?.type)
            assertEquals(packet.transaction, decoded?.transaction)
            assertEquals(packet.sender, decoded?.sender)
            assertEquals(packet.target, decoded?.target)
            assertEquals(packet.nodes, decoded?.nodes)
            assertEquals(packet.record, decoded?.record)
            assertEquals(packet.status, decoded?.status)
            assertEquals(packet.error, decoded?.error)
        }
    }

    @Test
    fun codecRejectsMalformedDatagrams() {
        assertNull(DhtCodec.decode(ByteArray(0)))
        assertNull(DhtCodec.decode(ByteArray(40)))
        val packet = DhtCodec.encode(DhtPacket(DhtCodec.PING, 1, NodeId.forNode(publicKey)))
        assertNotNull(DhtCodec.decode(packet))
        assertNull(DhtCodec.decode(packet.copyOf().also { it[4] = 9 }))
        assertNull(DhtCodec.decode(packet + byteArrayOf(0)))
    }

    @Test
    fun bootstrapTextParsingAcceptsOnlyLiteralAddresses() {
        assertEquals(Endpoint("203.0.113.8", 9000), DhtAddresses.parse("203.0.113.8:9000"))
        assertEquals(Endpoint("2001:db8::1", 9000), DhtAddresses.parse("[2001:db8::1]:9000"))
        assertNull(DhtAddresses.parse("203.0.113.8"))
        assertNull(DhtAddresses.parse("203.0.113.8:0"))
        assertNull(DhtAddresses.parse(""))
        // Hostnames are rejected instead of resolved.
        assertNull(DhtAddresses.parse("dht.example.com:9000"))
        assertNull(DhtAddresses.parse("localhost:9000"))
    }
}
