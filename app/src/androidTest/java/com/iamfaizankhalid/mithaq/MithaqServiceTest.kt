package com.iamfaizankhalid.mithaq

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.iamfaizankhalid.mithaq.core.MithaqEngine
import com.iamfaizankhalid.mithaq.core.contacts.AddContactResult
import com.iamfaizankhalid.mithaq.core.contacts.InviteCode
import com.iamfaizankhalid.mithaq.core.identity.Identity
import com.iamfaizankhalid.mithaq.core.session.ConnectionManager
import com.iamfaizankhalid.mithaq.core.session.PeerConnection
import com.iamfaizankhalid.mithaq.core.session.PeerTransport
import com.iamfaizankhalid.mithaq.sdk.Connection
import com.iamfaizankhalid.mithaq.sdk.IMithaqService
import com.iamfaizankhalid.mithaq.sdk.MithaqClient
import com.iamfaizankhalid.mithaq.sdk.MithaqEvents
import com.iamfaizankhalid.mithaq.sdk.MithaqSdk
import com.iamfaizankhalid.mithaq.service.MithaqService
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.net.ConnectException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

/**
 * Exercises the exported AIDL boundary and public SDK in-process on a real
 * device. The engine is the same singleton the UI uses; only the peer
 * transport is a loopback pair of pipes carrying real Noise-encrypted frames.
 */
@RunWith(AndroidJUnit4::class)
class MithaqServiceTest {
    private lateinit var context: Context
    private lateinit var engine: MithaqEngine
    private lateinit var packageNameValue: String

    private var rawBinder: IBinder? = null
    private var service: IMithaqService? = null
    private var rawConnection: ServiceConnection? = null
    private var rawBound = false

    private val clients = mutableListOf<MithaqClient>()
    private val links = mutableListOf<LoopbackLink>()
    private val contacts = mutableListOf<String>()

    private lateinit var approvedSnapshot: Set<String>
    private lateinit var revokedSnapshot: Set<String>
    private lateinit var approvedAtSnapshot: Map<String, Long>
    private var suspendedSnapshot = false

    private val svc: IMithaqService
        get() = checkNotNull(service) { "MithaqService is not bound" }

    @Before
    fun setUp() {
        context = InstrumentationRegistry.getInstrumentation().targetContext
        engine = MithaqEngine.get(context)
        packageNameValue = context.packageName
        approvedSnapshot = approvedApps().toSet()
        revokedSnapshot = revokedApps().toSet()
        approvedAtSnapshot = HashMap(appApprovedAt())
        suspendedSnapshot = engine.isConnectionsSuspended()
        bindRawService()
        runCatching { svc.unregisterApplication() }
        // Start every test from an unregistered, unapproved caller.
        approvedApps().remove(packageNameValue)
        revokedApps().remove(packageNameValue)
        appApprovedAt().remove(packageNameValue)
    }

    @After
    fun tearDown() {
        for (client in clients.toList()) {
            runCatching { client.unregister() }
            runCatching { client.unbind() }
        }
        clients.clear()
        if (engine.isConnectionsSuspended() != suspendedSnapshot) {
            runCatching { engine.setConnectionsSuspended(suspendedSnapshot) }
        }
        if (rawBound) {
            runCatching { svc.unregisterApplication() }
            runCatching { rawConnection?.let { context.unbindService(it) } }
            rawBound = false
        }
        service = null
        rawBinder = null
        rawConnection = null

        for (contactId in contacts.toList()) {
            sessions().remove(contactId)
            standbys().remove(contactId)
        }
        links.forEach { runCatching { it.close() } }
        links.clear()
        for (contactId in contacts.toList()) {
            runCatching {
                if (engine.contacts.get(contactId) != null) engine.removeContact(contactId)
            }
        }
        cleanEngineTraces()
        contacts.clear()
        restoreAppAccess()
    }

    @Test
    fun registrationApprovalGateAndFilteredPhonebook() {
        val events = RecordingEvents()
        val client = newClient(events)
        assertTrue(client.bind())
        events.awaitConnected()

        // Nothing is exposed before registration and approval.
        assertEquals(MithaqSdk.APP_STATE_UNAVAILABLE, client.applicationState())
        assertEquals("", client.contactId())
        assertEquals("", client.displayName())
        assertTrue(client.contacts().isEmpty())
        assertTrue(runCatching { client.connect("no-device") }.exceptionOrNull() is SecurityException)

        assertTrue(client.listen())
        events.awaitState(MithaqSdk.APP_STATE_PENDING)
        assertEquals(MithaqSdk.APP_STATE_PENDING, client.applicationState())
        assertEquals("", client.contactId())
        assertTrue(client.contacts().isEmpty())
        assertTrue(runCatching { client.connect("no-device") }.exceptionOrNull() is SecurityException)

        val peerA = Identity.generate()
        val peerB = Identity.generate()
        val peerBlocked = Identity.generate()
        val idA = addContact(peerA)
        val idB = addContact(peerB)
        val idBlocked = addContact(peerBlocked)
        engine.approveContact(idA)
        engine.approveContact(idB)
        val personId = "test-person-${System.nanoTime()}"
        engine.contacts.assignPerson(idA, personId, "Alice")
        engine.contacts.assignPerson(idB, personId, "Alice")
        engine.contacts.setAlias(idA, "Phone A")
        engine.contacts.setAlias(idB, "Phone B")
        engine.contacts.setDeviceKind(idA, "phone")
        engine.contacts.setBlocked(idBlocked, true)

        engine.allowApplication(packageNameValue)
        events.awaitState(MithaqSdk.APP_STATE_REGISTERED)
        assertEquals(MithaqSdk.APP_STATE_REGISTERED, client.applicationState())
        assertEquals(engine.identity.contactId, client.contactId())
        assertEquals(engine.displayName(), client.displayName())

        val book = client.contacts()
        // The device may hold other real contacts; only this test's group is asserted.
        val alice = checkNotNull(book.firstOrNull { it.id == personId }) { "approved group missing" }
        assertEquals("Alice", alice.name)
        assertEquals(setOf(idA, idB), alice.devices.map { it.id }.toSet())
        val phoneA = alice.devices.first { it.id == idA }
        assertEquals("Phone A", phoneA.name)
        assertEquals("phone", phoneA.kind)
        assertFalse(phoneA.available)
        assertEquals(null, alice.devices.first { it.id == idB }.kind)
        assertNotNull(client.contact(personId))
        assertFalse(book.any { contact -> contact.devices.any { it.id == idBlocked } })

        // Revoking ends the public surface and sticky until allowed again.
        engine.revokeApplication(packageNameValue)
        events.awaitState(MithaqSdk.APP_STATE_UNAVAILABLE)
        assertEquals(MithaqSdk.APP_STATE_UNAVAILABLE, client.applicationState())
        assertEquals("", client.contactId())
        assertTrue(client.contacts().isEmpty())
        assertTrue(runCatching { client.connect(idA) }.exceptionOrNull() is SecurityException)

        client.stopListening()
        assertFalse(client.isListening)
        client.unregister()
        assertEquals(MithaqSdk.APP_STATE_UNAVAILABLE, client.applicationState())
    }

    @Test
    fun connectBlockingIoTimeoutsHalfCloseAndOwnership() {
        val peer = Identity.generate()
        val contactId = addContact(peer)
        val link = openLink(peer, PeerTransport.WI_FI, "io")
        sessions()[contactId] = link.local
        engine.approveContact(contactId)
        val events = RecordingEvents()
        val client = approvedClient(events)

        val conn = client.connect(contactId, 5_000)
        assertEquals(contactId, conn.deviceId)
        val remote = link.host.awaitIncoming(packageNameValue)

        conn.write("hello".toByteArray())
        link.host.awaitText(remote.streamId, "hello")

        link.remote.sendData(remote.streamId, 0, "world".toByteArray())
        val buffer = ByteArray(64)
        assertEquals(5, conn.read(buffer, 0, buffer.size, 2_000))
        assertArrayEquals("world".toByteArray(), buffer.copyOf(5))

        // A read timeout leaves the connection open and loses no data.
        try {
            conn.read(buffer, 0, buffer.size, 150)
            fail("read should have timed out")
        } catch (_: SocketTimeoutException) {
        }
        link.remote.sendData(remote.streamId, 5, "again".toByteArray())
        assertEquals(5, conn.read(buffer, 0, buffer.size, 2_000))
        assertArrayEquals("again".toByteArray(), buffer.copyOf(5))

        // Ownership is enforced from the calling UID.
        val originalRecord = handleRecord(conn)
        replaceHandleRecord(conn, newHandleRecord("com.example.other"))
        try {
            val handle = connectionHandle(conn)
            assertEquals(5, svc.readConnection(handle, 16, 100).status) // UNKNOWN
            assertEquals(5, svc.writeConnection(handle, byteArrayOf(1)))
            assertEquals(5, svc.shutdownOutput(handle))
            assertEquals(5, svc.shutdownInput(handle))
            assertEquals(-1, svc.available(handle))
            svc.closeConnection(handle)
        } finally {
            replaceHandleRecord(conn, originalRecord)
        }
        assertTrue(link.host.resetCount() == 0)

        // Peer FIN yields EOF after buffered bytes, but our output stays open.
        link.remote.sendFin(remote.streamId)
        assertEquals(-1, conn.read(buffer, 0, buffer.size, 2_000))
        conn.write("after-fin".toByteArray())
        link.host.awaitText(remote.streamId, "helloafter-fin")

        // Local half-close sends FIN after earlier writes; reads still work.
        assertTrue(conn.isOutputShutdown.not())
        assertTrue(conn.isInputShutdown.not())

        conn.close()
        conn.close()
        assertTrue(conn.isClosed)
        val closed = runCatching { conn.read(buffer, 0, 1, 100) }.exceptionOrNull()
        assertTrue(closed is SocketException)
        assertEquals("Socket closed", closed?.message)
        assertTrue(runCatching { conn.write(byteArrayOf(1)) }.exceptionOrNull() is SocketException)

        // A fresh connection proves shutdownOutput leaves the inbound half open.
        val reader = client.connect(contactId, 5_000)
        val readerRemote = link.host.awaitIncomingAt(1)
        reader.shutdownOutput()
        link.host.awaitClosed(readerRemote.streamId)
        val broken = runCatching { reader.write(byteArrayOf(1)) }.exceptionOrNull()
        assertSocketError(broken, "Broken pipe")
        assertTrue(reader.isOutputShutdown)
        assertTrue(reader.isInputShutdown.not())
        link.remote.sendData(readerRemote.streamId, 0, "late".toByteArray())
        assertEquals(4, reader.read(buffer, 0, buffer.size, 2_000))
        assertArrayEquals("late".toByteArray(), buffer.copyOf(4))
        link.remote.sendFin(readerRemote.streamId)
        assertEquals(-1, reader.read(buffer, 0, buffer.size, 2_000))
        reader.close()
    }

    @Test
    fun concurrentReaderAndWriterRunWithoutDeadlock() {
        val peer = Identity.generate()
        val contactId = addContact(peer)
        val link = openLink(peer, PeerTransport.WI_FI, "concurrent")
        sessions()[contactId] = link.local
        engine.approveContact(contactId)
        val client = approvedClient(RecordingEvents())
        val conn = client.connect(contactId, 5_000)
        val remote = link.host.awaitIncoming(packageNameValue)

        val inbound = ByteArray(128 * 1024) { (it % 251).toByte() }
        val outbound = ByteArray(128 * 1024) { (it % 241).toByte() }
        val writerError = AtomicReference<Throwable?>()
        val readerError = AtomicReference<Throwable?>()
        val received = ByteArray(inbound.size)
        val writer = thread(name = "sdk-writer") {
            try {
                conn.write(outbound)
            } catch (error: Throwable) {
                writerError.set(error)
            }
        }
        val reader = thread(name = "sdk-reader") {
            try {
                var offset = 0
                while (offset < received.size) {
                    val count = conn.read(received, offset, received.size - offset, 5_000)
                    if (count < 0) break
                    offset += count
                }
            } catch (error: Throwable) {
                readerError.set(error)
            }
        }
        // The remote side sends while the SDK writer is active.
        link.remote.sendData(remote.streamId, 0, inbound)
        reader.join(10_000)
        writer.join(10_000)
        assertFalse("reader blocked", reader.isAlive)
        assertFalse("writer blocked", writer.isAlive)
        assertEquals(null, writerError.get())
        assertEquals(null, readerError.get())
        assertArrayEquals(inbound, received)
        link.host.awaitReceivedSize(remote.streamId, outbound.size)
        assertArrayEquals(outbound, link.host.receivedBytes(remote.streamId))
        conn.close()
    }

    @Test
    fun closeDeliversWritesAndFinWithoutResetForUnreadData() {
        val peer = Identity.generate()
        val contactId = addContact(peer)
        val link = openLink(peer, PeerTransport.WI_FI, "graceful")
        sessions()[contactId] = link.local
        engine.approveContact(contactId)
        val client = approvedClient(RecordingEvents())
        val conn = client.connect(contactId, 5_000)
        val remote = link.host.awaitIncoming(packageNameValue)

        conn.write("accepted".toByteArray())
        link.remote.sendData(remote.streamId, 0, "unread".toByteArray())
        awaitTrue("inbound bytes buffered") { conn.available() >= 6 }
        conn.close()
        // EOF on the peer is a graceful FIN, never RST for the unread buffer.
        link.host.awaitClosed(remote.streamId)
        assertEquals(0, link.host.resetCount())
        // Late data written by the peer is acknowledged and discarded.
        link.remote.sendData(remote.streamId, 6, "more".toByteArray())
        Thread.sleep(200)
        assertEquals(0, link.host.resetCount())
        link.remote.sendFin(remote.streamId)
    }

    @Test
    fun receiveWindowBackpressuresWriterUntilPeerAcknowledges() {
        val peer = Identity.generate()
        val contactId = addContact(peer)
        val link = openLink(peer, PeerTransport.WI_FI, "window")
        sessions()[contactId] = link.local
        engine.approveContact(contactId)
        val client = approvedClient(RecordingEvents())
        val conn = client.connect(contactId, 5_000)
        val remote = link.host.awaitIncoming(packageNameValue)

        link.host.autoAck = false
        val payload = ByteArray(300 * 1024) { (it % 239).toByte() }
        val writerError = AtomicReference<Throwable?>()
        val writer = thread(name = "window-writer") {
            try {
                conn.write(payload)
            } catch (error: Throwable) {
                writerError.set(error)
            }
        }
        // 256 KiB fills the window; the next chunk must block.
        link.host.awaitReceivedSize(remote.streamId, 256 * 1024)
        Thread.sleep(250)
        assertTrue("writer should block once the window is full", writer.isAlive)
        assertEquals(256 * 1024, link.host.receivedBytes(remote.streamId).size)

        link.host.acknowledge(remote.streamId, 128 * 1024)
        writer.join(5_000)
        assertFalse("writer should resume after ACK", writer.isAlive)
        assertEquals(null, writerError.get())
        link.host.awaitReceivedSize(remote.streamId, payload.size)
        assertArrayEquals(payload, link.host.receivedBytes(remote.streamId))
        conn.close()
    }

    @Test
    fun resetOnPeerRstContactRemovalUnregisterAndShutdown() {
        val peer = Identity.generate()
        val contactId = addContact(peer)
        val link = openLink(peer, PeerTransport.WI_FI, "reset")
        sessions()[contactId] = link.local
        engine.approveContact(contactId)
        val client = approvedClient(RecordingEvents())

        // Peer RST wakes a blocked reader and discards data.
        val first = client.connect(contactId, 5_000)
        val firstRemote = link.host.awaitIncomingAt(0)
        val blockedRead = AtomicReference<Throwable?>()
        val reader = thread(name = "reset-reader") {
            try {
                first.read(ByteArray(16), 0, 16, 10_000)
            } catch (error: Throwable) {
                blockedRead.set(error)
            }
        }
        Thread.sleep(150)
        link.remote.sendReset(firstRemote.streamId)
        reader.join(5_000)
        assertFalse(reader.isAlive)
        assertSocketError(blockedRead.get(), "Connection reset")
        assertSocketError(runCatching { first.read() }.exceptionOrNull(), "Connection reset")
        assertSocketError(runCatching { first.write(byteArrayOf(1)) }.exceptionOrNull(), "Connection reset")
        first.close()

        // Contact removal resets both sides.
        val second = client.connect(contactId, 5_000)
        val secondRemote = link.host.awaitIncomingAt(1)
        val removalRead = AtomicReference<Throwable?>()
        val removalReader = thread(name = "removal-reader") {
            try {
                second.read(ByteArray(16), 0, 16, 10_000)
            } catch (error: Throwable) {
                removalRead.set(error)
            }
        }
        Thread.sleep(150)
        engine.removeContact(contactId)
        contacts.remove(contactId)
        removalReader.join(5_000)
        assertFalse(removalReader.isAlive)
        assertSocketError(removalRead.get(), "Connection reset")
        link.host.awaitReset(secondRemote.streamId)
        second.close()

        // The shutdown switch resets live connections too.
        val peer2 = Identity.generate()
        val contactId2 = addContact(peer2)
        val link2 = openLink(peer2, PeerTransport.WI_FI, "reset2")
        sessions()[contactId2] = link2.local
        engine.approveContact(contactId2)
        val third = client.connect(contactId2, 5_000)
        val thirdRemote = link2.host.awaitIncoming(packageNameValue)
        engine.setConnectionsSuspended(true)
        assertSocketError(runCatching { third.read() }.exceptionOrNull(), "Connection reset")
        link2.host.awaitReset(thirdRemote.streamId)
        third.close()
        engine.setConnectionsSuspended(false)

        // Resume on a fresh path, then unregistering resets live connections.
        val resumed = openLink(peer2, PeerTransport.WI_FI, "reset2-resume")
        sessions()[contactId2] = resumed.local
        val fourth = client.connect(contactId2, 5_000)
        val fourthRemote = resumed.host.awaitIncoming(packageNameValue)
        client.unregister()
        assertSocketError(runCatching { fourth.read() }.exceptionOrNull(), "Connection reset")
        resumed.host.awaitReset(fourthRemote.streamId)
        assertTrue(client.contacts().isEmpty())
    }

    @Test
    fun failoverPreservesHalfClosesAndReplaysUnacknowledgedBytes() {
        val peer = Identity.generate()
        val contactId = addContact(peer)
        val primary = openLink(peer, PeerTransport.BLUETOOTH, "primary")
        sessions()[contactId] = primary.local
        engine.approveContact(contactId)
        val client = approvedClient(RecordingEvents())

        val conn = client.connect(contactId, 5_000)
        val first = primary.host.awaitIncoming(packageNameValue)
        // Leave the first bytes unacknowledged so failover must replay them.
        primary.host.autoAck = false
        conn.write("first".toByteArray())
        primary.host.awaitText(first.streamId, "first")
        primary.remote.sendData(first.streamId, 0, "reply".toByteArray())
        val buffer = ByteArray(64)
        assertEquals(5, conn.read(buffer, 0, buffer.size, 2_000))

        // Half-close output before the path change.
        conn.shutdownOutput()
        primary.host.awaitClosed(first.streamId)

        val replacement = openLink(peer, PeerTransport.WI_FI, "replacement")
        val gate = CountDownLatch(1)
        replacement.host.incomingGate = gate
        sessions()[contactId] = replacement.local
        primary.local.close("link lost")
        Thread.sleep(200)
        gate.countDown()

        val resumed = replacement.host.awaitIncoming(packageNameValue, 5_000)
        assertEquals(first.token, resumed.token)
        assertEquals(packageNameValue, resumed.appId)
        replacement.host.awaitText(resumed.streamId, "first")
        replacement.host.awaitClosed(resumed.streamId)
        assertFalse(primary.host.receivedText(first.streamId).contains("again"))

        // A half-closed output stays closed across failover.
        val broken = runCatching { conn.write("no".toByteArray()) }.exceptionOrNull()
        assertSocketError(broken, "Broken pipe")

        // Inbound half stays readable at its offset.
        replacement.remote.sendData(resumed.streamId, 5, "again".toByteArray())
        assertEquals(5, conn.read(buffer, 0, buffer.size, 5_000))
        assertArrayEquals("again".toByteArray(), buffer.copyOf(5))
        replacement.remote.sendFin(resumed.streamId)
        assertEquals(-1, conn.read(buffer, 0, buffer.size, 2_000))
        conn.close()
    }

    @Test
    fun listenerStartStopAndIncomingHalfCloseAcrossFailover() {
        val peer = Identity.generate()
        val contactId = addContact(peer)
        val primary = openLink(peer, PeerTransport.WI_FI, "incoming")
        sessions()[contactId] = primary.local
        engine.approveContact(contactId)
        val events = RecordingEvents()
        val client = approvedClient(events)

        // Peer dials the application's port while it is listening.
        val token = 424242L
        val remoteId = runBlockingOpen(primary, token)
        val accepted = events.awaitAccepted()
        assertEquals(contactId, accepted.deviceId)

        primary.remote.sendData(remoteId, 0, "hi".toByteArray())
        val buffer = ByteArray(16)
        assertEquals(2, accepted.read(buffer, 0, buffer.size, 2_000))
        assertArrayEquals("hi".toByteArray(), buffer.copyOf(2))

        // Stop listening: the live connection keeps working, new arrivals are refused.
        client.stopListening()
        assertFalse(client.isListening)
        primary.remote.sendData(remoteId, 2, "still".toByteArray())
        assertEquals(5, accepted.read(buffer, 0, buffer.size, 2_000))
        val refused = runCatching {
            kotlinx.coroutines.runBlocking { primary.remote.openRemoteStream(packageNameValue, 555L) }
        }.exceptionOrNull()
        assertTrue("new incoming should be rejected: $refused", refused is PeerConnection.StreamOpenException)
        assertEquals(
            PeerConnection.OpenFailure.REJECTED,
            (refused as PeerConnection.StreamOpenException).failure,
        )

        // Existing incoming connections still resume after failover while stopped.
        accepted.shutdownOutput()
        primary.host.awaitClosed(remoteId)
        val replacement = openLink(peer, PeerTransport.BLUETOOTH, "incoming-replacement")
        sessions()[contactId] = replacement.local
        primary.local.close("link lost")
        val resumedRemoteId = runBlockingOpen(replacement, token)
        replacement.host.awaitClosed(resumedRemoteId)
        replacement.remote.sendData(resumedRemoteId, 7, "there".toByteArray())
        assertEquals(5, accepted.read(buffer, 0, buffer.size, 5_000))
        assertArrayEquals("there".toByteArray(), buffer.copyOf(5))
        replacement.remote.sendFin(resumedRemoteId)
        assertEquals(-1, accepted.read(buffer, 0, buffer.size, 2_000))
        accepted.close()

        // Listening can be explicitly reopened for new arrivals.
        assertTrue(client.startListening())
        assertTrue(client.isListening)
        val reopenedId = runBlockingOpen(replacement, 777L)
        val second = events.awaitAccepted(index = 1)
        replacement.remote.sendData(reopenedId, 0, "new".toByteArray())
        assertEquals(3, second.read(buffer, 0, buffer.size, 5_000))
        assertArrayEquals("new".toByteArray(), buffer.copyOf(3))
        second.close()
    }

    @Test
    fun connectErrorsUseStandardSocketExceptions() {
        val peer = Identity.generate()
        val contactId = addContact(peer)
        val link = openLink(peer, PeerTransport.WI_FI, "errors")
        sessions()[contactId] = link.local
        engine.approveContact(contactId)
        val client = approvedClient(RecordingEvents())

        assertTrue(runCatching { client.connect("not-a-device") }.exceptionOrNull() is UnknownHostException)
        assertTrue(runCatching { client.connect("nope") }.exceptionOrNull() is UnknownHostException)
        val other = Identity.generate()
        assertTrue(runCatching { client.connect(other.contactId) }.exceptionOrNull() is UnknownHostException)

        val blockedPeer = Identity.generate()
        val blockedId = addContact(blockedPeer)
        engine.approveContact(blockedId)
        engine.contacts.setBlocked(blockedId, true)
        assertTrue(runCatching { client.connect(blockedId) }.exceptionOrNull() is UnknownHostException)

        // Peer application not listening -> ConnectException.
        link.host.acceptStreams = false
        assertTrue(runCatching { client.connect(contactId, 2_000) }.exceptionOrNull() is ConnectException)

        // No answer in the connect window -> SocketTimeoutException.
        link.host.acceptStreams = true
        val gate = CountDownLatch(1)
        link.host.incomingGate = gate
        val started = System.currentTimeMillis()
        val timedOut = runCatching { client.connect(contactId, 350) }.exceptionOrNull()
        assertTrue("expected timeout but got $timedOut", timedOut is SocketTimeoutException)
        assertTrue(System.currentTimeMillis() - started < 3_000)
        gate.countDown()
        link.host.incomingGate = null
    }

    // ---- Harness ---------------------------------------------------------------

    private fun newClient(events: MithaqEvents): MithaqClient {
        val client = MithaqClient(context, events)
        clients += client
        return client
    }

    private fun approvedClient(events: RecordingEvents): MithaqClient {
        engine.allowApplication(packageNameValue)
        val client = newClient(events)
        assertTrue("bind failed", client.bind())
        events.awaitConnected()
        assertTrue("listen failed", client.listen())
        events.awaitState(MithaqSdk.APP_STATE_REGISTERED)
        return client
    }

    private fun runBlockingOpen(link: LoopbackLink, token: Long): Int =
        kotlinx.coroutines.runBlocking {
            link.remote.openRemoteStream(packageNameValue, token, timeoutMs = 5_000)
        }

    private fun bindRawService() {
        val intent = Intent(context, MithaqService::class.java)
        runCatching { context.startForegroundService(intent) }
        val latch = CountDownLatch(1)
        val binderRef = arrayOfNulls<IBinder>(1)
        val conn = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
                binderRef[0] = binder
                latch.countDown()
            }

            override fun onServiceDisconnected(name: ComponentName?) {
                latch.countDown()
            }
        }
        rawConnection = conn
        assertTrue("bindService was rejected", context.bindService(intent, conn, Context.BIND_AUTO_CREATE))
        assertTrue("service connection timed out", latch.await(15, TimeUnit.SECONDS))
        val binder = checkNotNull(binderRef[0]) { "service returned no binder" }
        rawBinder = binder
        service = IMithaqService.Stub.asInterface(binder)
        rawBound = true
    }

    private fun addContact(peer: Identity): String {
        val code = InviteCode.create(
            contactId = peer.contactId,
            displayName = "Loopback test",
            publicKey = peer.publicKey,
            signingKey = peer.signingPublicKey,
        )
        val added = engine.addContact(code)
        assertTrue("addContact failed: $added", added is AddContactResult.Added)
        contacts += peer.contactId
        return peer.contactId
    }

    private fun openLink(peer: Identity, transport: PeerTransport, label: String): LoopbackLink {
        val link = loopbackLinkForEngine(
            engineHost = engine,
            localIdentity = engine.identity,
            remoteIdentity = peer,
            transport = transport,
            label = label,
        )
        links += link
        return link
    }

    private fun connectionHandle(connection: Connection): Int {
        val field = Connection::class.java.getDeclaredField("handle").apply { isAccessible = true }
        return field.getInt(connection)
    }

    private fun handleRecord(connection: Connection): Any =
        checkNotNull(handleRecords()[connectionHandle(connection)]) { "missing handle record" }

    @Suppress("UNCHECKED_CAST")
    private fun handleRecords(): MutableMap<Int, Any> {
        val binder = checkNotNull(rawBinder)
        val outerField = binder.javaClass.getDeclaredField("this\$0").apply { isAccessible = true }
        val owner = checkNotNull(outerField.get(binder))
        return fieldOf(owner, "handleRecords")
    }

    private fun newHandleRecord(appId: String): Any {
        val cls = Class.forName("com.iamfaizankhalid.mithaq.service.MithaqService\$HandleRecord")
        val ctor = cls.getDeclaredConstructor(String::class.java).apply { isAccessible = true }
        return ctor.newInstance(appId)
    }

    private fun replaceHandleRecord(connection: Connection, record: Any) {
        handleRecords()[connectionHandle(connection)] = record
    }

    private fun assertSocketError(error: Throwable?, message: String) {
        assertTrue("expected SocketException($message) but got $error", error is SocketException)
        assertEquals(message, error?.message)
    }

    private fun awaitTrue(description: String, timeoutMs: Long = 5_000, block: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (block()) return
            Thread.sleep(20)
        }
        throw AssertionError("timed out waiting for $description")
    }

    private fun connections(): ConnectionManager = fieldOf(engine, "connections")

    private fun sessions(): MutableMap<String, PeerConnection> = fieldOf(connections(), "sessions")

    private fun standbys(): MutableMap<String, MutableMap<PeerTransport, PeerConnection>> =
        fieldOf(connections(), "standbys")

    private fun approvedApps(): MutableSet<String> = fieldOf(engine, "approvedApps")

    private fun revokedApps(): MutableSet<String> = fieldOf(engine, "revokedApps")

    private fun appApprovedAt(): MutableMap<String, Long> = fieldOf(engine, "appApprovedAt")

    private fun restoreAppAccess() {
        val approved = approvedApps()
        synchronized(approved) {
            approved.clear()
            approved.addAll(approvedSnapshot)
        }
        val revoked = revokedApps()
        synchronized(revoked) {
            revoked.clear()
            revoked.addAll(revokedSnapshot)
        }
        val approvedAt = appApprovedAt()
        approvedAt.clear()
        approvedAt.putAll(approvedAtSnapshot)

        val prefs = context.getSharedPreferences("mithaq", Context.MODE_PRIVATE)
        val edit = prefs.edit()
            .putStringSet("approvedApps", approvedSnapshot)
            .putStringSet("revokedApps", revokedSnapshot)
        prefs.all.keys
            .filter { it.startsWith("appApprovedAt.") }
            .forEach { edit.remove(it) }
        approvedAtSnapshot.forEach { (appId, at) -> edit.putLong("appApprovedAt.$appId", at) }
        edit.commit()
    }

    private fun cleanEngineTraces() {
        val ids = setOf(packageNameValue) + contacts
        for (name in listOf(
            "appLastActive",
            "appStreamsOpened",
            "appBytesSent",
            "appBytesReceived",
            "appConnectionTypes",
            "appLinkContacts",
            "contactBytesSent",
            "contactBytesReceived",
            "remoteApps",
        )) {
            val map = fieldOf<MutableMap<Any?, Any?>>(engine, name)
            synchronized(map) {
                map.keys.filter { it in ids }.forEach(map::remove)
            }
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T : Any> fieldOf(target: Any, name: String): T {
        val field = target.javaClass.getDeclaredField(name)
        field.isAccessible = true
        return field.get(target) as T
    }

    private class RecordingEvents : MithaqEvents {
        private val lock = Object()
        private var connected = false
        private val states = mutableListOf<Int>()
        private val accepted = mutableListOf<Connection>()
        private val contactChanges = mutableListOf<Pair<String, Int>>()

        override fun onServiceConnected() {
            synchronized(lock) {
                connected = true
                lock.notifyAll()
            }
        }

        override fun onServiceDisconnected() = Unit

        override fun onApplicationState(state: Int) {
            synchronized(lock) {
                states += state
                lock.notifyAll()
            }
        }

        override fun onConnectionAccepted(connection: Connection) {
            synchronized(lock) {
                accepted += connection
                lock.notifyAll()
            }
        }

        override fun onContactChanged(deviceId: String, reachability: Int) {
            synchronized(lock) {
                contactChanges += deviceId to reachability
                lock.notifyAll()
            }
        }

        fun awaitConnected(timeoutMs: Long = 10_000) {
            await("service connection", timeoutMs) {
                if (connected) Unit else null
            }
        }

        fun awaitState(expected: Int, timeoutMs: Long = 5_000) {
            await("application state $expected", timeoutMs) {
                if (states.lastOrNull() == expected) Unit else null
            }
        }

        fun awaitAccepted(index: Int = 0, timeoutMs: Long = 5_000): Connection =
            await("accepted connection #$index", timeoutMs) {
                accepted.getOrNull(index)
            }

        private fun <T : Any> await(description: String, timeoutMs: Long, block: () -> T?): T {
            val deadline = System.currentTimeMillis() + timeoutMs
            synchronized(lock) {
                while (true) {
                    block()?.let { return it }
                    val remaining = deadline - System.currentTimeMillis()
                    if (remaining <= 0) {
                        throw AssertionError("timed out waiting for $description; states=$states accepted=${accepted.size}")
                    }
                    lock.wait(remaining)
                }
            }
        }
    }
}
