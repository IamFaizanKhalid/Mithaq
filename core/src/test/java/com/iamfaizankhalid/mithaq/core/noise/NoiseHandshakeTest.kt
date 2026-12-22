package com.iamfaizankhalid.mithaq.core.noise

import com.iamfaizankhalid.mithaq.core.contacts.ContactStore
import com.iamfaizankhalid.mithaq.core.identity.Identity
import com.iamfaizankhalid.mithaq.core.identity.IdentityHandshake
import com.iamfaizankhalid.mithaq.core.identity.KeyRotation
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicReference

class NoiseHandshakeTest {
    private class Duplex {
        val c2sIn = PipedInputStream(16384)
        val c2sOut = PipedOutputStream(c2sIn)
        val s2cIn = PipedInputStream(16384)
        val s2cOut = PipedOutputStream(s2cIn)
    }

    @Test
    fun payloadBindsSigningKeysAndChannelsWork() {
        val initiator = Identity.generate()
        val responder = Identity.generate()
        val duplex = Duplex()
        val serverResult = AtomicReference<Noise.Result>()
        val serverError = AtomicReference<Throwable>()
        val worker = Thread {
            runCatching {
                Noise.respond(
                    local = responder,
                    initiatorContactId = initiator.contactId,
                    responderContactId = responder.contactId,
                    input = duplex.c2sIn,
                    output = duplex.s2cOut,
                    acceptRemote = { remoteKey, payload ->
                        remoteKey.contentEquals(initiator.publicKey) &&
                            IdentityHandshake.decode(payload)?.signingKey
                                ?.contentEquals(initiator.signingPublicKey) == true
                    },
                    payload = {
                        IdentityHandshake.encode(responder.signingPublicKey, emptyList())
                    },
                )
            }.onSuccess { serverResult.set(it) }.onFailure { serverError.set(it) }
        }
        worker.start()
        val client = Noise.initiate(
            local = initiator,
            remotePublicKey = responder.publicKey,
            initiatorContactId = initiator.contactId,
            responderContactId = responder.contactId,
            input = duplex.s2cIn,
            output = duplex.c2sOut,
            payload = IdentityHandshake.encode(initiator.signingPublicKey, emptyList()),
        )
        worker.join(10_000)
        assertTrue("server failed: ${serverError.get()}", serverError.get() == null)
        val server = serverResult.get()
        assertNotNull(server)

        val clientSeesServer = IdentityHandshake.decode(client.remotePayload)
        assertArrayEquals(responder.signingPublicKey, clientSeesServer?.signingKey)
        val serverSeesClient = IdentityHandshake.decode(server.remotePayload)
        assertArrayEquals(initiator.signingPublicKey, serverSeesClient?.signingKey)

        val ciphertext = client.channel.seal("hello".toByteArray())
        assertArrayEquals("hello".toByteArray(), server.channel.open(ciphertext))
        val reply = server.channel.seal("hi".toByteArray())
        assertArrayEquals("hi".toByteArray(), client.channel.open(reply))
    }

    @Test
    fun oldDeviceReceivesSignedProofOfMoveInResponse() {
        val old = Identity.generate()
        val moved = Identity.successorOf(old)
        val friend = Identity.generate()
        val duplex = Duplex()
        val serverResult = AtomicReference<Noise.Result>()
        val worker = Thread {
            serverResult.set(
                Noise.respond(
                    local = friend,
                    initiatorContactId = old.contactId,
                    responderContactId = friend.contactId,
                    input = duplex.c2sIn,
                    output = duplex.s2cOut,
                    acceptRemote = { remoteKey, _ ->
                        remoteKey.contentEquals(old.publicKey)
                    },
                    payload = {
                        // The friend learned the move and answers with the
                        // signed chain, which locks the still-old device.
                        IdentityHandshake.encode(
                            friend.signingPublicKey,
                            moved.rotationChain,
                        )
                    },
                ),
            )
        }
        worker.start()
        val result = Noise.initiate(
            local = old,
            remotePublicKey = friend.publicKey,
            initiatorContactId = old.contactId,
            responderContactId = friend.contactId,
            input = duplex.s2cIn,
            output = duplex.c2sOut,
            payload = IdentityHandshake.encode(old.signingPublicKey, emptyList()),
        )
        worker.join(10_000)
        val response = IdentityHandshake.decode(result.remotePayload)
        assertNotNull(response)
        assertTrue(
            KeyRotation.provesSuperseded(
                response!!.chain,
                old.contactId,
                old.signingPublicKey,
            ),
        )
    }

    @Test
    fun responderAcceptsPreviousContactIdAfterRestore() {
        val initiator = Identity.generate()
        val oldResponder = Identity.generate()
        val restored = Identity.successorOf(oldResponder)
        val duplex = Duplex()
        val serverResult = AtomicReference<Noise.Result>()
        val serverError = AtomicReference<Throwable>()
        val worker = Thread {
            runCatching {
                Noise.respond(
                    local = restored,
                    initiatorContactId = initiator.contactId,
                    responderContactId = restored.contactId,
                    fallbackResponderContactId = oldResponder.contactId,
                    input = duplex.c2sIn,
                    output = duplex.s2cOut,
                    acceptRemote = { remoteKey, _ ->
                        remoteKey.contentEquals(initiator.publicKey)
                    },
                    payload = {
                        IdentityHandshake.encode(restored.signingPublicKey, restored.rotationChain)
                    },
                )
            }.onSuccess { serverResult.set(it) }.onFailure { serverError.set(it) }
        }
        worker.start()
        val client = Noise.initiate(
            local = initiator,
            remotePublicKey = restored.publicKey,
            initiatorContactId = initiator.contactId,
            responderContactId = oldResponder.contactId,
            input = duplex.s2cIn,
            output = duplex.c2sOut,
            payload = IdentityHandshake.encode(initiator.signingPublicKey, emptyList()),
        )
        worker.join(10_000)
        assertTrue("server failed: ${serverError.get()}", serverError.get() == null)
        assertNotNull(serverResult.get())
        val response = IdentityHandshake.decode(client.remotePayload)
        assertEquals(restored.rotationChain, response?.chain)
    }

    @Test
    fun responderRotationChainAppliesToContactBook() {
        val a = Identity.generate()
        val b0 = Identity.generate()
        val b1 = Identity.successorOf(b0)
        val dir = Files.createTempDirectory("mithaq-noise-test").toFile()
        val store = ContactStore(dir)
        assertTrue(
            store.add(
                b0.contactId,
                "B",
                b0.publicKey,
                null,
                approved = true,
                signingKey = b0.signingPublicKey,
            ) is com.iamfaizankhalid.mithaq.core.contacts.AddContactResult.Added,
        )
        val duplex = Duplex()
        val serverResult = AtomicReference<Noise.Result>()
        val worker = Thread {
            serverResult.set(
                Noise.respond(
                    local = b1,
                    initiatorContactId = a.contactId,
                    responderContactId = b1.contactId,
                    input = duplex.c2sIn,
                    output = duplex.s2cOut,
                    acceptRemote = { remoteKey, _ -> remoteKey.contentEquals(a.publicKey) },
                    payload = {
                        IdentityHandshake.encode(b1.signingPublicKey, b1.rotationChain)
                    },
                ),
            )
        }
        worker.start()
        val client = Noise.initiate(
            local = a,
            remotePublicKey = b1.publicKey,
            initiatorContactId = a.contactId,
            responderContactId = b1.contactId,
            input = duplex.s2cIn,
            output = duplex.c2sOut,
            payload = IdentityHandshake.encode(a.signingPublicKey, emptyList()),
        )
        worker.join(10_000)
        assertNotNull(serverResult.get())
        val response = IdentityHandshake.decode(client.remotePayload)
        assertNotNull(response)
        val rotated = store.applyRotationChain(
            b0.contactId,
            client.remoteStatic,
            response!!.chain,
        )
        assertNotNull(rotated)
        assertEquals(b1.contactId, rotated!!.contactId)
        assertTrue(rotated.signingKey!!.contentEquals(b1.signingPublicKey))
    }

    @Test
    fun restoredDeviceDialsWithOldKeyThenUsesNewKeyOnNextConnection() {
        val partner = Identity.generate()
        val old = Identity.generate()
        val restored = Identity.successorOf(old)
        val dir = Files.createTempDirectory("mithaq-noise-restore-test").toFile()
        val store = ContactStore(dir)
        assertTrue(
            store.add(
                old.contactId,
                "Restored",
                old.publicKey,
                null,
                approved = true,
                signingKey = old.signingPublicKey,
            ) is com.iamfaizankhalid.mithaq.core.contacts.AddContactResult.Added,
        )

        fun connect(local: Identity, chain: List<KeyRotation>): String {
            val duplex = Duplex()
            val serverResult = AtomicReference<Noise.Result>()
            val serverError = AtomicReference<Throwable>()
            val worker = Thread {
                runCatching {
                    Noise.respond(
                        local = partner,
                        initiatorContactId = local.contactId,
                        responderContactId = partner.contactId,
                        input = duplex.c2sIn,
                        output = duplex.s2cOut,
                        acceptRemote = { remoteKey, payload ->
                            val handshake = IdentityHandshake.decode(payload)
                            val contact = store.resolve(local.contactId)
                            when {
                                contact == null -> false
                                remoteKey.contentEquals(contact.publicKey) &&
                                    handshake?.chain?.isNotEmpty() == true -> {
                                    val moved = store.applyRotationChain(
                                        contact.contactId,
                                        handshake.chain.last().toPublicKey,
                                        handshake.chain,
                                    )
                                    moved != null &&
                                        handshake.signingKey != null &&
                                        moved.signingKey!!.contentEquals(handshake.signingKey)
                                }
                                remoteKey.contentEquals(contact.publicKey) -> true
                                else -> false
                            }
                        },
                        payload = {
                            IdentityHandshake.encode(partner.signingPublicKey, emptyList())
                        },
                    )
                }.onSuccess { serverResult.set(it) }.onFailure { serverError.set(it) }
            }
            worker.start()
            Noise.initiate(
                local = local,
                remotePublicKey = partner.publicKey,
                initiatorContactId = local.contactId,
                responderContactId = partner.contactId,
                input = duplex.s2cIn,
                output = duplex.c2sOut,
                payload = IdentityHandshake.encode(restored.signingPublicKey, chain),
            )
            worker.join(10_000)
            assertTrue("responder failed: ${serverError.get()}", serverError.get() == null)
            assertNotNull(serverResult.get())
            val contact = store.resolve(restored.contactId)
            assertNotNull(contact)
            return contact!!.contactId
        }

        // First connection after restore dials with the old key from backup.
        val oldIdentity = restored.previousHandshakeIdentity()
        assertNotNull(oldIdentity)
        assertEquals(old.contactId, oldIdentity!!.contactId)
        assertEquals(restored.contactId, connect(oldIdentity, restored.rotationChain))
        val saved = store.get(restored.contactId)
        assertNotNull(saved)
        assertTrue(saved!!.signingKey!!.contentEquals(restored.signingPublicKey))

        // Once accepted, the next connection uses the new key directly.
        assertEquals(restored.contactId, connect(restored, emptyList()))
    }
}
