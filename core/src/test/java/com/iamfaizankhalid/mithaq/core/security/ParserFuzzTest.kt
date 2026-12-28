package com.iamfaizankhalid.mithaq.core.security

import com.iamfaizankhalid.mithaq.core.contacts.InviteCode
import com.iamfaizankhalid.mithaq.core.discovery.Mdns
import com.iamfaizankhalid.mithaq.core.endpoint.Bencode
import com.iamfaizankhalid.mithaq.core.endpoint.Bep44
import com.iamfaizankhalid.mithaq.core.endpoint.DhtNode
import com.iamfaizankhalid.mithaq.core.endpoint.EndpointRecord
import com.iamfaizankhalid.mithaq.core.identity.ContactId
import com.iamfaizankhalid.mithaq.core.identity.Identity
import com.iamfaizankhalid.mithaq.core.identity.IdentityBackup
import com.iamfaizankhalid.mithaq.core.identity.IdentityHandshake
import com.iamfaizankhalid.mithaq.core.net.HotspotCode
import com.iamfaizankhalid.mithaq.core.net.HotspotInvite
import com.iamfaizankhalid.mithaq.core.net.Pcp
import com.iamfaizankhalid.mithaq.core.net.StunCodec
import com.iamfaizankhalid.mithaq.core.net.StunServer
import com.iamfaizankhalid.mithaq.core.net.TcpFallback
import com.iamfaizankhalid.mithaq.core.protocol.FrameType
import com.iamfaizankhalid.mithaq.core.protocol.WireFrame
import com.iamfaizankhalid.mithaq.core.rendezvous.PairingTicket
import com.iamfaizankhalid.mithaq.core.rendezvous.ServerUrls
import com.iamfaizankhalid.mithaq.core.transport.IrohTicket
import com.iamfaizankhalid.mithaq.core.transport.NanCodec
import com.iamfaizankhalid.mithaq.core.transport.NanPeerInfo
import com.iamfaizankhalid.mithaq.core.util.B64 as Base64
import com.iamfaizankhalid.mithaq.core.util.Base32
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random

/**
 * Deterministic hostile-input checks for the parsers that accept data from
 * remote peers, QR codes, backups and files. Fixed seeds keep failures
 * reproducible; the goal is that malformed input is rejected or bounded, never
 * an uncaught Error or an accepted identity mismatch.
 */
class ParserFuzzTest {
    private val random = Random(0x5EED5EEDL)

    private fun randomBytes(maxSize: Int): ByteArray =
        ByteArray(random.nextInt(maxSize + 1)).also(random::nextBytes)

    private fun mutate(source: ByteArray): ByteArray {
        if (source.isEmpty()) return randomBytes(64)
        var current = source.copyOf()
        repeat(1 + random.nextInt(4)) {
            current = when (random.nextInt(4)) {
                0 -> current.copyOf(random.nextInt(current.size + 1))
                1 -> current + randomBytes(32)
                2 -> current.copyOf().also {
                    if (it.isNotEmpty()) it[random.nextInt(it.size)] = random.nextInt(256).toByte()
                }
                else -> current.copyOf().also {
                    if (it.size > 1) {
                        val a = random.nextInt(it.size)
                        val b = random.nextInt(it.size)
                        val swap = it[a]
                        it[a] = it[b]
                        it[b] = swap
                    }
                }
            }
        }
        return current
    }

    private fun pick(vararg seeds: ByteArray): ByteArray {
        val useSeed = random.nextInt(3) != 0
        return if (useSeed) mutate(seeds[random.nextInt(seeds.size)]) else randomBytes(600)
    }

    @Test
    fun bencodeRejectsHostileDepthLengthsAndTruncation() {
        assertNull(Bencode.decode("l".repeat(10_000).toByteArray()))
        assertNull(Bencode.decode("d".repeat(10_000).toByteArray()))
        assertNull(Bencode.decode("9999999999999:x".toByteArray()))
        assertNull(Bencode.decode("i".repeat(10_000).toByteArray()))
        assertNull(Bencode.decode("i9223372036854775808e".toByteArray()))

        val seed = Bencode.encode(
            mapOf(
                "y" to "r",
                "r" to mapOf(
                    "id" to ByteArray(20),
                    "k" to ByteArray(32),
                    "seq" to 1L,
                    "v" to "payload".toByteArray(),
                    "sig" to ByteArray(64),
                ),
            ),
        )
        val reference = EndpointRecord.create(
            Identity.generate(),
            com.iamfaizankhalid.mithaq.core.endpoint.LocalEndpoint(
                endpointId = "ef".repeat(32),
                relay = null,
                relays = emptyList(),
                directAddresses = listOf("203.0.113.5:47821"),
                tcpAddresses = emptyList(),
            ),
        )
        val recordSeed = reference.toBytes()
        repeat(2_000) {
            val bytes = pick(seed, recordSeed)
            val decoded = runCatching { Bencode.decode(bytes) }
            assertFalse("bencode leaked an Error", decoded.exceptionOrNull() is Error)
            EndpointRecord.fromBytes(bytes).let { record ->
                if (record != null) {
                    assertEquals(64, record.signature.size)
                }
            }
            assertFalse(
                "Bep44 leaked an Error",
                runCatching {
                    Bep44.verify(ByteArray(32), ByteArray(2), 1L, bytes, ByteArray(64))
                }.exceptionOrNull() is Error,
            )
        }
    }

    @Test
    fun invitePairingHotspotAndBackupParsersKeepIdentityInvariants() {
        val identity = Identity.generate()
        val other = Identity.generate()
        val compact = InviteCode.createCompact(
            identity.contactId,
            "Fuzz",
            identity.publicKey,
            signingKey = identity.signingPublicKey,
            deviceKind = "phone",
        )
        val full = InviteCode.create(
            identity.contactId,
            "Fuzz",
            identity.publicKey,
            signingKey = identity.signingPublicKey,
        )
        val hotspot = HotspotCode.encode(
            HotspotInvite(
                ssid = "Mithaq-Fuzz",
                password = "secret-pass",
                host = "192.168.43.1",
                port = 47821,
                contactId = identity.contactId,
                publicKey = identity.publicKey,
                displayName = "Fuzz",
                deviceKind = "phone",
                signingKey = identity.signingPublicKey,
            ),
        )
        val ticket = JSONObject()
            .put("cid", identity.contactId)
            .put("pk", Base64.encodeToString(identity.publicKey, Base64.NO_WRAP))
            .put("name", "Fuzz")
            .put("kind", "phone")
            .put("sign", Base64.encodeToString(identity.signingPublicKey, Base64.NO_WRAP))
            .toString()
        val backup = IdentityBackup.encode(
            IdentityBackup.Bundle(identity = null, displayName = "Fuzz", contacts = JSONArray()),
            "",
        )

        val codeSeeds = listOf(
            compact.toByteArray(),
            full.toByteArray(),
            hotspot.toByteArray(),
            ticket.toByteArray(),
            backup.toByteArray(),
        )
        repeat(3_000) {
            val raw = String(pick(*codeSeeds.toTypedArray()), Charsets.UTF_8)
            val invite = runCatching { InviteCode.parse(raw) }
            assertFalse("invite parser leaked an Error", invite.exceptionOrNull() is Error)
            invite.getOrNull()?.let { parsed ->
                assertEquals(32, parsed.publicKey.size)
                assertEquals(ContactId.fromPublicKey(parsed.publicKey), parsed.contactId)
            }
            PairingTicket.parse(raw)?.let { parsed ->
                assertEquals(32, parsed.publicKey.size)
                assertEquals(ContactId.fromPublicKey(parsed.publicKey), parsed.contactId)
                assertTrue(parsed.displayName.length <= 64)
            }
            HotspotCode.parse(raw)?.let { parsed ->
                assertEquals(32, parsed.publicKey.size)
                assertEquals(ContactId.fromPublicKey(parsed.publicKey), parsed.contactId)
            }
            val decodedBackup = IdentityBackup.decode(raw)
            assertFalse("backup parser leaked an Error", decodedBackup.exceptionOrNull() is Error)
            decodedBackup.getOrNull()?.let { decoded ->
                decoded.identity?.let { restored ->
                    assertEquals(32, restored.publicKey.size)
                    assertEquals(32, restored.signingPublicKey.size)
                    assertEquals(ContactId.fromPublicKey(restored.publicKey), restored.contactId)
                }
            }
        }
        // A code whose advertised ID does not match its key is never accepted.
        val mismatched = JSONObject(hotspot.removePrefix(HotspotCode.PREFIX))
            .put("cid", other.contactId)
            .toString()
        assertNull(HotspotCode.parse(HotspotCode.PREFIX + mismatched))
    }

    @Test
    fun networkCodecsSurviveMutatedPackets() {
        val contact = ContactId.fromPublicKey(ByteArray(32) { it.toByte() })
        val frame = WireFrame(FrameType.DATA, 7, "payload".toByteArray(), 42L).encode()
        val stun = StunCodec.bindingRequest()
        val pcpNonce = ByteArray(12) { (it + 1).toByte() }
        val pcp = Pcp.request(
            localIpv4 = "192.168.1.2",
            protocol = "TCP",
            internalPort = 47821,
            lifetimeSeconds = 3600,
            nonce = pcpNonce,
        ).also {
            it[1] = (it[1].toInt() or 0x80).toByte()
        }
        val mdns = Mdns.answer(
            "Mithaq",
            mapOf(
                "id" to contact,
                "port" to "47821",
                "pk" to Base64.encodeToString(ByteArray(32), Base64.NO_WRAP),
                "name" to "Fuzz",
            ),
        )
        val nan = NanCodec.advertise(NanPeerInfo(contact, 47821, "Fuzz"))
        val listPrefixes = listOf(
            "MTHQ1.",
            "MTHQ2.",
            "MTHQ-HOTSPOT-1:",
            "mithaq-key:v1:",
            "mithaq-key:v1e:AA",
        )
        repeat(3_000) {
            val bytes = pick(frame, stun, pcp, mdns, nan)
            val text = String(bytes, Charsets.UTF_8)

            val wire = runCatching { WireFrame.decode(bytes) }
            assertFalse("WireFrame leaked an Error", wire.exceptionOrNull() is Error)
            wire.getOrNull()?.let { decoded ->
                assertTrue(decoded.payload.size <= WireFrame.MAX_PAYLOAD)
                assertArrayEquals(bytes, decoded.encode())
            }

            val stunMessage = runCatching { StunCodec.parse(bytes) }
            assertFalse("STUN leaked an Error", stunMessage.exceptionOrNull() is Error)
            stunMessage.getOrNull()?.let { message ->
                assertEquals(12, message.transactionId.size)
                message.mapped
                message.xorMapped(message.transactionId)
                message.otherAddress
                message.responseOrigin
                message.errorText
            }

            val pcpMapping = runCatching { Pcp.parseResponse(bytes, pcpNonce) }
            assertFalse("PCP leaked an Error", pcpMapping.exceptionOrNull() is Error)
            pcpMapping.getOrNull()?.let { mapping ->
                assertArrayEquals(pcpNonce, mapping.nonce)
                assertTrue(mapping.externalPort in 1..65535)
                mapping.externalAddress?.let { assertTrue(it.isNotBlank()) }
            }

            val mDNS = runCatching { Mdns.parse(bytes, bytes.size) }
            assertFalse("mDNS leaked an Error", mDNS.exceptionOrNull() is Error)
            mDNS.getOrNull()?.let { peer ->
                assertTrue(ContactId.isWellFormed(peer.contactId))
                assertTrue(peer.port in 1..65535)
                assertTrue(peer.publicKeyBase64.isNotBlank())
            }

            assertFalse(
                "NAN leaked an Error",
                runCatching {
                    NanCodec.parseAdvertise(bytes)?.let { peer ->
                        assertTrue(peer.contactId.isNotBlank())
                        assertTrue(peer.port in 1..65535)
                    }
                    NanCodec.parseDialMessage(bytes)?.let { peer ->
                        assertTrue(peer.contactId.isNotBlank())
                        assertTrue(peer.port in 1..65535)
                    }
                }.exceptionOrNull() is Error,
            )

            for (prefix in listPrefixes) {
                val preferred = prefix + text
                runCatching { InviteCode.parse(preferred) }
                PairingTicket.parse(preferred)
                HotspotCode.parse(preferred)
                runCatching { IdentityBackup.decode(preferred) }
            }

            runCatching { Base32.decode(text) }
            runCatching { Base64.decode(text, Base64.NO_WRAP) }
            runCatching { Base64.decode(text, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING) }
            DhtNode.parse(text)
            StunServer.parse(text)
            TcpFallback.parse(text)
            TcpFallback.endpoints(text)
            IrohTicket.relays(text)
            IrohTicket.primaryRelay(text)
            IrohTicket.preserveRelays(text, text)
            IrohTicket.retainRelays(text, listOf("https://relay.example/"))
            ServerUrls.relay(text)
            ServerUrls.server(text)
            IdentityHandshake.decode(bytes)?.let { handshake ->
                handshake.publicKey?.let { assertEquals(32, it.size) }
                handshake.signingKey?.let { assertEquals(32, it.size) }
            }
            runCatching { IdentityBackup.decode(backupPrefix(text)) }
        }
    }

    @Test
    fun deeplyNestedJsonIsRejectedAsAnOrdinaryError() {
        val nested = "[".repeat(8_192) + "]".repeat(8_192)
        val invite = runCatching { InviteCode.parse("MTHQ1." + base64Url(nested)) }
        assertTrue(invite.isFailure)
        assertFalse(invite.exceptionOrNull() is Error)

        assertNull(PairingTicket.parse(nested))
        assertNull(HotspotCode.parse(HotspotCode.PREFIX + nested))
        assertNull(EndpointRecord.fromBytes(nested.toByteArray()))

        val backup = IdentityBackup.decode("mithaq-key:v1:" + base64Url(nested))
        assertTrue(backup.isFailure)
        assertFalse(backup.exceptionOrNull() is Error)
        // The nested payload is not encrypted, so this avoids PBKDF2 work.
        assertTrue(IrohTicket.relays("{\"relay\":$nested}").isEmpty())
        assertNull(IrohTicket.primaryRelay("{\"relay\":$nested}"))
        assertTrue(TcpFallback.endpoints("{\"tcp\":$nested}").isEmpty())
        assertTrue(TcpFallback.endpoints("{\"tcp\":[${nested}]}").isEmpty())
    }

    private fun base64Url(value: String): String =
        java.util.Base64.getUrlEncoder().withoutPadding()
            .encodeToString(value.toByteArray(Charsets.UTF_8))

    private fun backupPrefix(value: String): String = "mithaq-key:v1:" + base64Url(value)

    @Test
    fun hotspotParseRejectsTamperedIdentity() {
        val first = Identity.generate()
        val second = Identity.generate()
        val text = HotspotCode.encode(
            HotspotInvite(
                ssid = "Mithaq-Test",
                password = "password",
                host = "192.168.43.1",
                port = 47821,
                contactId = first.contactId,
                publicKey = first.publicKey,
                displayName = "First",
                deviceKind = "phone",
                signingKey = first.signingPublicKey,
            ),
        )
        val parsed = HotspotCode.parse(text)
        assertNotNull(parsed)
        assertEquals(first.contactId, parsed!!.contactId)
        assertArrayEquals(first.signingPublicKey, parsed.signingKey)

        val swapped = JSONObject(text.removePrefix(HotspotCode.PREFIX))
            .put("cid", second.contactId)
            .toString()
        assertNull(HotspotCode.parse(HotspotCode.PREFIX + swapped))

        val swappedKey = JSONObject(text.removePrefix(HotspotCode.PREFIX))
            .put("pk", Base64.encodeToString(second.publicKey, Base64.NO_WRAP))
            .toString()
        assertNull(HotspotCode.parse(HotspotCode.PREFIX + swappedKey))
    }
}
