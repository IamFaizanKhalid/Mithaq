package com.iamfaizankhalid.mithaq.core.noise

import com.iamfaizankhalid.mithaq.core.contacts.AddContactResult
import com.iamfaizankhalid.mithaq.core.contacts.ContactStore
import com.iamfaizankhalid.mithaq.core.identity.Identity
import com.iamfaizankhalid.mithaq.core.identity.IdentityHandshake
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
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

    private fun payloadFor(identity: Identity): ByteArray =
        IdentityHandshake.encode(identity.publicKey, identity.signingPublicKey)

    @Test
    fun payloadBindsIdentityAndSigningKeysAndChannelsWork() {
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
                        val handshake = IdentityHandshake.decode(payload)
                        if (remoteKey.contentEquals(initiator.publicKey) &&
                            handshake?.publicKey?.contentEquals(initiator.publicKey) == true &&
                            handshake.signingKey?.contentEquals(initiator.signingPublicKey) == true
                        ) {
                            null
                        } else {
                            HandshakeRejection.KEY_MISMATCH
                        }
                    },
                    payload = { payloadFor(responder) },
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
            payload = payloadFor(initiator),
        )
        worker.join(10_000)
        assertTrue("server failed: ${serverError.get()}", serverError.get() == null)
        val server = serverResult.get()
        assertNotNull(server)

        val clientSeesServer = IdentityHandshake.decode(client.remotePayload)
        assertArrayEquals(responder.publicKey, clientSeesServer?.publicKey)
        assertArrayEquals(responder.signingPublicKey, clientSeesServer?.signingKey)
        val serverSeesClient = IdentityHandshake.decode(server.remotePayload)
        assertArrayEquals(initiator.publicKey, serverSeesClient?.publicKey)
        assertArrayEquals(initiator.signingPublicKey, serverSeesClient?.signingKey)

        val ciphertext = client.channel.seal("hello".toByteArray())
        assertArrayEquals("hello".toByteArray(), server.channel.open(ciphertext))
        val reply = server.channel.seal("hi".toByteArray())
        assertArrayEquals("hi".toByteArray(), client.channel.open(reply))
    }

    @Test
    fun restoredResponderAcceptsOldKeyDialAndAnnouncesCurrentKeys() {
        val friend = Identity.generate()
        val oldResponder = Identity.generate()
        val restored = Identity.successorOf(oldResponder)
        val oldIdentity = restored.previousHandshakeIdentity()
        assertNotNull(oldIdentity)
        val duplex = Duplex()
        val serverResult = AtomicReference<Noise.Result>()
        val serverError = AtomicReference<Throwable>()
        val worker = Thread {
            runCatching {
                Noise.respond(
                    local = restored,
                    initiatorContactId = friend.contactId,
                    responderContactId = restored.contactId,
                    alternativeLocals = listOf(oldIdentity!!),
                    input = duplex.c2sIn,
                    output = duplex.s2cOut,
                    acceptRemote = { remoteKey, _ ->
                        if (remoteKey.contentEquals(friend.publicKey)) null
                        else HandshakeRejection.KEY_MISMATCH
                    },
                    payload = { payloadFor(restored) },
                )
            }.onSuccess { serverResult.set(it) }.onFailure { serverError.set(it) }
        }
        worker.start()
        // The friend still only knows the old responder key and id.
        val client = Noise.initiate(
            local = friend,
            remotePublicKey = oldResponder.publicKey,
            initiatorContactId = friend.contactId,
            responderContactId = oldResponder.contactId,
            input = duplex.s2cIn,
            output = duplex.c2sOut,
            payload = payloadFor(friend),
        )
        worker.join(10_000)
        assertTrue("server failed: ${serverError.get()}", serverError.get() == null)
        assertNotNull(serverResult.get())
        assertArrayEquals(oldResponder.publicKey, client.remoteStatic)
        val response = IdentityHandshake.decode(client.remotePayload)
        assertNotNull(response)
        assertArrayEquals(restored.publicKey, response!!.publicKey)
        assertArrayEquals(restored.signingPublicKey, response.signingKey)
    }

    @Test
    fun restoredDeviceDialsWithOldKeyThenUsesNewKeyOnNextConnection() {
        val partner = Identity.generate()
        val old = Identity.generate()
        val restored = Identity.successorOf(old)
        val oldIdentity = restored.previousHandshakeIdentity()
        assertNotNull(oldIdentity)
        val store = ContactStore(Files.createTempDirectory("mithaq-noise-restore-test").toFile())
        assertTrue(
            store.add(
                old.contactId,
                "Restored",
                old.publicKey,
                null,
                approved = true,
                signingKey = old.signingPublicKey,
            ) is AddContactResult.Added,
        )

        fun connect(localIdentity: Identity, payloadIdentity: Identity): String {
            val duplex = Duplex()
            val serverResult = AtomicReference<Noise.Result>()
            val serverError = AtomicReference<Throwable>()
            val worker = Thread {
                runCatching {
                    Noise.respond(
                        local = partner,
                        initiatorContactId = localIdentity.contactId,
                        responderContactId = partner.contactId,
                        input = duplex.c2sIn,
                        output = duplex.s2cOut,
                        acceptRemote = { remoteKey, payload ->
                            val handshake = IdentityHandshake.decode(payload)
                            val contact = store.resolve(localIdentity.contactId)
                                ?: store.findRetiredContactId(localIdentity.contactId)
                            when {
                                contact == null -> HandshakeRejection.NOT_A_CONTACT
                                !remoteKey.contentEquals(contact.publicKey) ->
                                    HandshakeRejection.KEY_MISMATCH
                                handshake?.publicKey != null &&
                                    !handshake.publicKey.contentEquals(contact.publicKey) -> {
                                    if (handshake.signingKey != null &&
                                        store.applyKeyChange(
                                            contact.contactId,
                                            handshake.publicKey,
                                            handshake.signingKey,
                                        ) != null
                                    ) {
                                        null
                                    } else {
                                        HandshakeRejection.KEY_MISMATCH
                                    }
                                }
                                else -> {
                                    if (handshake?.signingKey != null) {
                                        store.setSigningKey(contact.contactId, handshake.signingKey)
                                        null
                                    } else {
                                        null
                                    }
                                }
                            }
                        },
                        payload = { payloadFor(partner) },
                    )
                }.onSuccess { serverResult.set(it) }.onFailure { serverError.set(it) }
            }
            worker.start()
            Noise.initiate(
                local = localIdentity,
                remotePublicKey = partner.publicKey,
                initiatorContactId = localIdentity.contactId,
                responderContactId = partner.contactId,
                input = duplex.s2cIn,
                output = duplex.c2sOut,
                payload = payloadFor(payloadIdentity),
            )
            worker.join(10_000)
            assertTrue("responder failed: ${serverError.get()}", serverError.get() == null)
            assertNotNull(serverResult.get())
            val contact = store.resolve(payloadIdentity.contactId)
            assertNotNull(contact)
            if (!payloadIdentity.contactId.equals(localIdentity.contactId)) {
                assertNull(store.get(localIdentity.contactId))
            }
            return contact!!.contactId
        }

        // First connection after restore dials with the old key from backup and
        // announces the fresh current pair in the payload.
        assertEquals(restored.contactId, connect(oldIdentity!!, restored))
        val saved = store.get(restored.contactId)
        assertNotNull(saved)
        assertTrue(saved!!.signingKey!!.contentEquals(restored.signingPublicKey))
        assertTrue(saved.previousKeys.any { it.contactId == old.contactId })

        // Once accepted, the next connection uses the new key directly.
        assertEquals(restored.contactId, connect(restored, restored))
        assertEquals(1, store.all().size)
    }

    @Test
    fun responderReportsAuthenticatedRejectionReason() {
        val initiator = Identity.generate()
        val responder = Identity.generate()
        val duplex = Duplex()
        val serverError = AtomicReference<Throwable>()
        val worker = Thread {
            runCatching {
                Noise.respond(
                    local = responder,
                    initiatorContactId = initiator.contactId,
                    responderContactId = responder.contactId,
                    input = duplex.c2sIn,
                    output = duplex.s2cOut,
                    acceptRemote = { _, _ -> HandshakeRejection.NOT_A_CONTACT },
                    payload = { payloadFor(responder) },
                )
            }.onFailure { serverError.set(it) }
        }
        worker.start()
        val failure = runCatching {
            Noise.initiate(
                local = initiator,
                remotePublicKey = responder.publicKey,
                initiatorContactId = initiator.contactId,
                responderContactId = responder.contactId,
                input = duplex.s2cIn,
                output = duplex.c2sOut,
                payload = payloadFor(initiator),
            )
        }.exceptionOrNull()
        worker.join(10_000)
        assertTrue(failure is HandshakeRejected)
        assertEquals(HandshakeRejection.NOT_A_CONTACT, (failure as HandshakeRejected).rejection)
        assertTrue(serverError.get() is HandshakeRejected)
    }

    @Test
    fun staleResponderKeyGetsPlaintextKeyMismatchHint() {
        val initiator = Identity.generate()
        val responder = Identity.generate()
        val staleKey = Identity.generate().publicKey
        val duplex = Duplex()
        val serverError = AtomicReference<Throwable>()
        val worker = Thread {
            runCatching {
                Noise.respond(
                    local = responder,
                    initiatorContactId = initiator.contactId,
                    responderContactId = responder.contactId,
                    input = duplex.c2sIn,
                    output = duplex.s2cOut,
                    acceptRemote = { _, _ -> null },
                    payload = { payloadFor(responder) },
                )
            }.onFailure { serverError.set(it) }
        }
        worker.start()
        val failure = runCatching {
            Noise.initiate(
                local = initiator,
                remotePublicKey = staleKey,
                initiatorContactId = initiator.contactId,
                responderContactId = responder.contactId,
                input = duplex.s2cIn,
                output = duplex.c2sOut,
                payload = payloadFor(initiator),
            )
        }.exceptionOrNull()
        worker.join(10_000)
        assertTrue(failure is HandshakeRejected)
        assertEquals(HandshakeRejection.KEY_MISMATCH, (failure as HandshakeRejected).rejection)
        assertTrue(serverError.get() is HandshakeRejected)
    }

    @Test
    fun rejectionFrameRoundTripsAndRejectsCorruptInput() {
        for (rejection in HandshakeRejection.values()) {
            val encoded = Noise.encodeRejection(rejection)
            assertEquals(6, encoded.size)
            assertEquals(rejection, Noise.decodeRejection(encoded))
        }
        assertNull(Noise.decodeRejection(ByteArray(0)))
        assertNull(Noise.decodeRejection("MTHR".toByteArray() + byteArrayOf(1)))
        assertNull(
            Noise.decodeRejection(
                "MTHR".toByteArray() + byteArrayOf(2, HandshakeRejection.KEY_MISMATCH.code.toByte()),
            ),
        )
        assertNull(
            Noise.decodeRejection(
                "MTHR".toByteArray() + byteArrayOf(1, 99.toByte()),
            ),
        )
    }

    @Test
    fun responderReportsRetiredKeyOverAuthenticatedMessage() {
        val initiator = Identity.generate()
        val responder = Identity.generate()
        val duplex = Duplex()
        val serverError = AtomicReference<Throwable>()
        val worker = Thread {
            runCatching {
                Noise.respond(
                    local = responder,
                    initiatorContactId = initiator.contactId,
                    responderContactId = responder.contactId,
                    input = duplex.c2sIn,
                    output = duplex.s2cOut,
                    acceptRemote = { _, _ -> HandshakeRejection.RETIRED_KEY },
                    payload = { payloadFor(responder) },
                )
            }.onFailure { serverError.set(it) }
        }
        worker.start()
        val failure = runCatching {
            Noise.initiate(
                local = initiator,
                remotePublicKey = responder.publicKey,
                initiatorContactId = initiator.contactId,
                responderContactId = responder.contactId,
                input = duplex.s2cIn,
                output = duplex.c2sOut,
                payload = payloadFor(initiator),
            )
        }.exceptionOrNull()
        worker.join(10_000)
        assertTrue(failure is HandshakeRejected)
        assertEquals(HandshakeRejection.RETIRED_KEY, (failure as HandshakeRejected).rejection)
        assertTrue(serverError.get() is HandshakeRejected)
    }

    @Test
    fun responderAdmissionRejectionSendsPlaintextReason() {
        val initiator = Identity.generate()
        val responder = Identity.generate()
        val duplex = Duplex()
        val serverError = AtomicReference<Throwable>()
        val worker = Thread {
            runCatching {
                Noise.respond(
                    local = responder,
                    initiatorContactId = initiator.contactId,
                    responderContactId = responder.contactId,
                    input = duplex.c2sIn,
                    output = duplex.s2cOut,
                    acceptRemote = { _, _ -> null },
                    admitsFirstMessage = { HandshakeRejection.REPLAY },
                    payload = { payloadFor(responder) },
                )
            }.onFailure { serverError.set(it) }
        }
        worker.start()
        val failure = runCatching {
            Noise.initiate(
                local = initiator,
                remotePublicKey = responder.publicKey,
                initiatorContactId = initiator.contactId,
                responderContactId = responder.contactId,
                input = duplex.s2cIn,
                output = duplex.c2sOut,
                payload = payloadFor(initiator),
            )
        }.exceptionOrNull()
        worker.join(10_000)
        assertTrue(failure is HandshakeRejected)
        assertEquals(HandshakeRejection.REPLAY, (failure as HandshakeRejected).rejection)
        assertTrue(serverError.get() is HandshakeRejected)
    }
}
