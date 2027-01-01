package com.iamfaizankhalid.mithaq

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.iamfaizankhalid.mithaq.core.MithaqEngine
import com.iamfaizankhalid.mithaq.core.contacts.AddDeviceResult
import com.iamfaizankhalid.mithaq.core.contacts.InviteCode
import com.iamfaizankhalid.mithaq.core.identity.Identity
import com.iamfaizankhalid.mithaq.core.session.ConnectionManager
import com.iamfaizankhalid.mithaq.core.session.PeerConnection
import com.iamfaizankhalid.mithaq.core.session.PeerTransport
import com.iamfaizankhalid.mithaq.sdk.Connection
import com.iamfaizankhalid.mithaq.sdk.IMithaqService
import com.iamfaizankhalid.mithaq.sdk.MithaqClient
import com.iamfaizankhalid.mithaq.sdk.MithaqEvents
import com.iamfaizankhalid.mithaq.sdk.MithaqHttpClient
import com.iamfaizankhalid.mithaq.sdk.MithaqHttpResponse
import com.iamfaizankhalid.mithaq.sdk.MithaqHttpServer
import com.iamfaizankhalid.mithaq.sdk.MithaqSdk
import com.iamfaizankhalid.mithaq.service.MithaqService
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.Closeable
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
    private companion object {
        const val TEST_PORT = 1
    }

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
                if (engine.devices.get(contactId) != null) engine.removeDevice(contactId)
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
        assertEquals(MithaqSdk.APP_STATE_UNAVAILABLE, client.applicationState())
        assertTrue(client.bind())
        events.awaitConnected()
        events.awaitState(MithaqSdk.APP_STATE_PENDING)

        // Binding registers automatically; nothing is exposed before approval.
        assertEquals(MithaqSdk.APP_STATE_PENDING, client.applicationState())
        assertEquals("", client.deviceId())
        assertEquals("", client.deviceName())
        val pendingBook = client.contacts()
        assertTrue(pendingBook.isEmpty())
        assertTrue(pendingBook.devices("no-contact").isEmpty())
        assertNull(pendingBook.device("no-device"))
        assertNull(pendingBook.contactForDevice("no-device"))
        assertTrue(runCatching { client.connect("no-device", TEST_PORT) }.exceptionOrNull() is SecurityException)

        val listener = client.listen(TEST_PORT) { }
        assertEquals(MithaqSdk.APP_STATE_PENDING, client.applicationState())
        assertEquals("", client.deviceId())
        val pendingBookAfterListen = client.contacts()
        assertTrue(pendingBookAfterListen.isEmpty())
        assertNull(pendingBookAfterListen.device("no-device"))
        assertNull(pendingBookAfterListen.contactForDevice("no-device"))
        assertTrue(runCatching { client.connect("no-device", TEST_PORT) }.exceptionOrNull() is SecurityException)

        val peerA = Identity.generate()
        val peerB = Identity.generate()
        val peerBlocked = Identity.generate()
        val idA = addDevice(peerA)
        val idB = addDevice(peerB)
        val idBlocked = addDevice(peerBlocked)
        engine.approveDevice(idA)
        engine.approveDevice(idB)
        val localContactId = "test-contact-${System.nanoTime()}"
        engine.devices.assignContact(idA, localContactId, "Alice")
        engine.devices.assignContact(idB, localContactId, "Alice")
        engine.devices.setAlias(idA, "Phone A")
        engine.devices.setAlias(idB, "Phone B")
        engine.devices.setDeviceKind(idA, "phone")
        engine.devices.setBlocked(idBlocked, true)

        engine.allowApplication(packageNameValue)
        events.awaitState(MithaqSdk.APP_STATE_REGISTERED)
        assertEquals(MithaqSdk.APP_STATE_REGISTERED, client.applicationState())
        assertEquals(engine.identity.contactId, client.deviceId())
        assertEquals(engine.displayName(), client.deviceName())

        val book = client.contacts()
        // The device may hold other real contacts; only this test's contact is asserted.
        val alice = checkNotNull(book.firstOrNull { it.id == localContactId }) { "approved contact missing" }
        assertEquals("Alice", alice.name)
        assertEquals(setOf(idA, idB), alice.devices.map { it.id }.toSet())
        val phoneA = alice.devices.first { it.id == idA }
        assertEquals("Phone A", phoneA.name)
        assertEquals("phone", phoneA.kind)
        assertEquals(null, alice.devices.first { it.id == idB }.kind)
        assertNotNull(book.contact(localContactId))
        assertEquals(listOf(idA, idB).toSet(), book.devices(localContactId).map { it.id }.toSet())
        assertTrue(book.devices("missing-contact").isEmpty())
        assertEquals(phoneA, book.device(idA))
        assertNull(book.device(idBlocked))
        assertEquals(localContactId, book.contactForDevice(idA)?.id)
        assertEquals(localContactId, book.contactForDevice(idB)?.id)
        assertNull(book.contactForDevice(idBlocked))
        assertFalse(book.any { contact -> contact.devices.any { it.id == idBlocked } })

        // Contact-level changes stay contact events; device reachability stays device events.
        engine.renameContact(localContactId, "Alice Renamed")
        events.awaitContactChanged(localContactId)
        assertEquals("Alice Renamed", client.contacts().contact(localContactId)?.name)

        // Revoking ends the public surface and sticky until allowed again.
        engine.revokeApplication(packageNameValue)
        events.awaitState(MithaqSdk.APP_STATE_UNAVAILABLE)
        assertEquals(MithaqSdk.APP_STATE_UNAVAILABLE, client.applicationState())
        assertEquals("", client.deviceId())
        val revokedBook = client.contacts()
        assertTrue(revokedBook.isEmpty())
        assertNull(revokedBook.device(idA))
        assertNull(revokedBook.contactForDevice(idA))
        assertTrue(runCatching { client.connect(idA, TEST_PORT) }.exceptionOrNull() is SecurityException)

        listener.close()
        client.unregister()
        assertEquals(MithaqSdk.APP_STATE_UNAVAILABLE, client.applicationState())
    }

    @Test
    fun outboundOnlyLifecycleAndUnbindCleanup() {
        val events = RecordingEvents()
        val client = newClient(events)
        assertEquals(MithaqSdk.APP_STATE_UNAVAILABLE, client.applicationState())
        assertTrue(client.bind())
        events.awaitConnected()
        events.awaitState(MithaqSdk.APP_STATE_PENDING)

        val peer = Identity.generate()
        val contactId = addDevice(peer)
        engine.approveDevice(contactId)
        engine.allowApplication(packageNameValue)
        events.awaitState(MithaqSdk.APP_STATE_REGISTERED)
        assertEquals(MithaqSdk.APP_STATE_REGISTERED, client.applicationState())
        assertEquals(engine.identity.contactId, client.deviceId())
        assertEquals(engine.displayName(), client.deviceName())
        assertNotNull(client.contacts().contact(contactId))

        // Explicit unregister while bound stops access until register() is called.
        client.unregister()
        assertEquals(MithaqSdk.APP_STATE_UNAVAILABLE, client.applicationState())
        assertTrue(client.contacts().isEmpty())
        val statesBeforeRegister = events.stateCount()
        client.register()
        awaitTrue("re-registration callback") {
            events.stateCount() > statesBeforeRegister &&
                events.lastState() == MithaqSdk.APP_STATE_REGISTERED
        }
        assertEquals(MithaqSdk.APP_STATE_REGISTERED, client.applicationState())

        // Unbinding unregisters the application instead of leaving it active.
        client.unbind()
        val callbacks = engineCallbacks()
        assertFalse(callbacks.containsKey(packageNameValue))

        // Context-owned HTTP-only clients also register and clean up on close.
        val http = MithaqHttpClient(context)
        awaitTrue("HTTP-only client registration") {
            engineCallbacks().containsKey(packageNameValue)
        }
        http.close()
        awaitTrue("HTTP-only client cleanup") {
            !engineCallbacks().containsKey(packageNameValue)
        }
    }

    @Test
    fun connectBlockingIoTimeoutsHalfCloseAndOwnership() {
        val peer = Identity.generate()
        val contactId = addDevice(peer)
        val link = openLink(peer, PeerTransport.WI_FI, "io")
        sessions()[contactId] = link.local
        engine.approveDevice(contactId)
        val events = RecordingEvents()
        val client = approvedClient(events)

        val conn = client.connect(contactId, TEST_PORT, 5_000)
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
        val reader = client.connect(contactId, TEST_PORT, 5_000)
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
        val contactId = addDevice(peer)
        val link = openLink(peer, PeerTransport.WI_FI, "concurrent")
        sessions()[contactId] = link.local
        engine.approveDevice(contactId)
        val client = approvedClient(RecordingEvents())
        val conn = client.connect(contactId, TEST_PORT, 5_000)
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
        val contactId = addDevice(peer)
        val link = openLink(peer, PeerTransport.WI_FI, "graceful")
        sessions()[contactId] = link.local
        engine.approveDevice(contactId)
        val client = approvedClient(RecordingEvents())
        val conn = client.connect(contactId, TEST_PORT, 5_000)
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
        val contactId = addDevice(peer)
        val link = openLink(peer, PeerTransport.WI_FI, "window")
        sessions()[contactId] = link.local
        engine.approveDevice(contactId)
        val client = approvedClient(RecordingEvents())
        val conn = client.connect(contactId, TEST_PORT, 5_000)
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
        val contactId = addDevice(peer)
        val link = openLink(peer, PeerTransport.WI_FI, "reset")
        sessions()[contactId] = link.local
        engine.approveDevice(contactId)
        val client = approvedClient(RecordingEvents())

        // Peer RST wakes a blocked reader and discards data.
        val first = client.connect(contactId, TEST_PORT, 5_000)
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
        val second = client.connect(contactId, TEST_PORT, 5_000)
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
        engine.removeDevice(contactId)
        contacts.remove(contactId)
        removalReader.join(5_000)
        assertFalse(removalReader.isAlive)
        assertSocketError(removalRead.get(), "Connection reset")
        link.host.awaitReset(secondRemote.streamId)
        second.close()

        // The shutdown switch resets live connections too.
        val peer2 = Identity.generate()
        val contactId2 = addDevice(peer2)
        val link2 = openLink(peer2, PeerTransport.WI_FI, "reset2")
        sessions()[contactId2] = link2.local
        engine.approveDevice(contactId2)
        val third = client.connect(contactId2, TEST_PORT, 5_000)
        val thirdRemote = link2.host.awaitIncoming(packageNameValue)
        engine.setConnectionsSuspended(true)
        assertSocketError(runCatching { third.read() }.exceptionOrNull(), "Connection reset")
        link2.host.awaitReset(thirdRemote.streamId)
        third.close()
        engine.setConnectionsSuspended(false)

        // Resume on a fresh path, then unregistering resets live connections.
        val resumed = openLink(peer2, PeerTransport.WI_FI, "reset2-resume")
        sessions()[contactId2] = resumed.local
        val fourth = client.connect(contactId2, TEST_PORT, 5_000)
        val fourthRemote = resumed.host.awaitIncoming(packageNameValue)
        client.unregister()
        assertSocketError(runCatching { fourth.read() }.exceptionOrNull(), "Connection reset")
        resumed.host.awaitReset(fourthRemote.streamId)
        assertTrue(client.contacts().isEmpty())
    }

    @Test
    fun failoverPreservesHalfClosesAndReplaysUnacknowledgedBytes() {
        val peer = Identity.generate()
        val contactId = addDevice(peer)
        val primary = openLink(peer, PeerTransport.BLUETOOTH, "primary")
        sessions()[contactId] = primary.local
        engine.approveDevice(contactId)
        val client = approvedClient(RecordingEvents())

        val conn = client.connect(contactId, TEST_PORT, 5_000)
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
        val contactId = addDevice(peer)
        val primary = openLink(peer, PeerTransport.WI_FI, "incoming")
        sessions()[contactId] = primary.local
        engine.approveDevice(contactId)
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

        // Closing the port keeps the live connection working but refuses new arrivals.
        val firstListener = checkNotNull(events.portListener)
        firstListener.close()
        events.portListener = null
        primary.remote.sendData(remoteId, 2, "still".toByteArray())
        assertEquals(5, accepted.read(buffer, 0, buffer.size, 2_000))
        val refused = runCatching {
            kotlinx.coroutines.runBlocking {
                primary.remote.openRemoteStream(packageNameValue, TEST_PORT, 555L)
            }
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
        events.portListener = client.listen(TEST_PORT) { events.recordAccepted(it) }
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
        val contactId = addDevice(peer)
        val link = openLink(peer, PeerTransport.WI_FI, "errors")
        sessions()[contactId] = link.local
        engine.approveDevice(contactId)
        val client = approvedClient(RecordingEvents())

        assertTrue(runCatching { client.connect("not-a-device", TEST_PORT) }.exceptionOrNull() is UnknownHostException)
        assertTrue(runCatching { client.connect("nope", TEST_PORT) }.exceptionOrNull() is UnknownHostException)
        val other = Identity.generate()
        assertTrue(runCatching { client.connect(other.contactId, TEST_PORT) }.exceptionOrNull() is UnknownHostException)

        val blockedPeer = Identity.generate()
        val blockedId = addDevice(blockedPeer)
        engine.approveDevice(blockedId)
        engine.devices.setBlocked(blockedId, true)
        assertTrue(runCatching { client.connect(blockedId, TEST_PORT) }.exceptionOrNull() is UnknownHostException)

        // Peer application not listening -> ConnectException.
        link.host.acceptStreams = false
        assertTrue(runCatching { client.connect(contactId, TEST_PORT, 2_000) }.exceptionOrNull() is ConnectException)

        // No answer in the connect window -> SocketTimeoutException.
        link.host.acceptStreams = true
        val gate = CountDownLatch(1)
        link.host.incomingGate = gate
        val started = System.currentTimeMillis()
        val timedOut = runCatching { client.connect(contactId, TEST_PORT, 350) }.exceptionOrNull()
        assertTrue("expected timeout but got $timedOut", timedOut is SocketTimeoutException)
        assertTrue(System.currentTimeMillis() - started < 3_000)
        gate.countDown()
        link.host.incomingGate = null
    }

    @Test
    fun httpClientSendsGetPostChunkedResponseAndReportsRefusedPort() {
        val peer = Identity.generate()
        val contactId = addDevice(peer)
        val link = openLink(peer, PeerTransport.WI_FI, "http-client")
        sessions()[contactId] = link.local
        engine.approveDevice(contactId)
        val client = approvedClient(RecordingEvents())
        val http = MithaqHttpClient(client, connectTimeoutMs = 5_000, readTimeoutMs = 5_000)

        // GET: request line, Host, Connection: close, and a chunked response.
        val getResponse = AtomicReference<MithaqHttpResponse?>()
        val getError = AtomicReference<Throwable?>()
        val getter = thread(name = "http-get") {
            try {
                getResponse.set(
                    http.get("mithaq://$contactId:8080/hello?x=1").execute(),
                )
            } catch (error: Throwable) {
                getError.set(error)
            }
        }
        val getRemote = link.host.awaitIncoming(packageNameValue, port = 8080)
        assertEquals(8080, getRemote.port)
        link.host.awaitText(getRemote.streamId, "GET /hello?x=1 HTTP/1.1\r\n")
        link.host.awaitText(getRemote.streamId, "Host: $contactId:8080\r\n")
        link.host.awaitText(getRemote.streamId, "Connection: close\r\n")
        val chunked = (
            "HTTP/1.1 200 OK\r\n" +
                "Content-Type: text/plain\r\n" +
                "Transfer-Encoding: chunked\r\n" +
                "\r\n" +
                "5\r\nhello\r\n" +
                "6\r\n world\r\n" +
                "0\r\n\r\n"
            ).toByteArray(Charsets.ISO_8859_1)
        link.remote.sendData(getRemote.streamId, 0, chunked)
        link.remote.sendFin(getRemote.streamId)
        getter.join(10_000)
        assertFalse("GET blocked", getter.isAlive)
        assertEquals(null, getError.get())
        val get = checkNotNull(getResponse.get())
        assertEquals(200, get.statusCode)
        assertEquals("hello world", get.bodyText())
        assertEquals("text/plain", get.header("Content-Type"))

        // POST: body with Content-Length and a fixed-length response.
        val postResponse = AtomicReference<MithaqHttpResponse?>()
        val postError = AtomicReference<Throwable?>()
        val poster = thread(name = "http-post") {
            try {
                postResponse.set(
                    http.post("mithaq://$contactId:8080/echo")
                        .header("Content-Type", "text/plain")
                        .body("ping")
                        .execute(),
                )
            } catch (error: Throwable) {
                postError.set(error)
            }
        }
        val postRemote = link.host.awaitIncomingAt(1)
        assertEquals(8080, postRemote.port)
        link.host.awaitText(postRemote.streamId, "POST /echo HTTP/1.1\r\n")
        link.host.awaitText(postRemote.streamId, "Content-Length: 4\r\n")
        link.host.awaitText(postRemote.streamId, "\r\n\r\nping")
        link.remote.sendData(
            postRemote.streamId,
            0,
            "HTTP/1.1 201 Created\r\nContent-Length: 4\r\n\r\npong".toByteArray(Charsets.ISO_8859_1),
        )
        link.remote.sendFin(postRemote.streamId)
        poster.join(10_000)
        assertFalse("POST blocked", poster.isAlive)
        assertEquals(null, postError.get())
        val post = checkNotNull(postResponse.get())
        assertEquals(201, post.statusCode)
        assertEquals("pong", post.bodyText())

        // A port with no listener on the remote end is refused.
        link.host.acceptStreams = false
        val refused = runCatching {
            http.get("mithaq://$contactId:9090/").execute()
        }.exceptionOrNull()
        assertTrue("expected ConnectException but got $refused", refused is ConnectException)
        link.host.acceptStreams = true
        http.close()
    }

    @Test
    fun httpServerServesPortsAndEnforcesLimits() {
        val peer = Identity.generate()
        val contactId = addDevice(peer)
        val link = openLink(peer, PeerTransport.WI_FI, "http-server")
        sessions()[contactId] = link.local
        engine.approveDevice(contactId)
        val client = approvedClient(RecordingEvents())
        val server = MithaqHttpServer(
            client = client,
            port = 8080,
            readTimeoutMs = 5_000,
            maxRequestHeaderBytes = 1_024,
            maxRequestBodyBytes = 16,
        )
        server.start { request ->
            when (request.path) {
                "/echo" -> MithaqHttpResponse(200)
                    .header("Content-Type", "text/plain")
                    .header("X-Remote", request.remoteDeviceId)
                    .body(request.bodyText())
                "/hello" -> MithaqHttpResponse(200).body("hi?${request.query}")
                "/boom" -> throw IllegalStateException("handler failure")
                else -> MithaqHttpResponse(404).body("missing")
            }
        }

        // POST body is reassembled before the handler runs.
        val echoId = runBlockingOpen(link, 81_001L, port = 8080)
        val post = (
            "POST /echo?x=1 HTTP/1.1\r\n" +
                "Host: device\r\n" +
                "Content-Length: 4\r\n" +
                "Connection: close\r\n" +
                "\r\n" +
                "ping"
            ).toByteArray(Charsets.ISO_8859_1)
        link.remote.sendData(echoId, 0, post)
        link.remote.sendFin(echoId)
        link.host.awaitText(echoId, "HTTP/1.1 200 OK\r\n")
        link.host.awaitText(echoId, "Content-Length: 4\r\n")
        link.host.awaitText(echoId, "Connection: close\r\n")
        link.host.awaitText(echoId, "\r\n\r\nping")

        // Chunked request bodies are accepted too.
        val helloId = runBlockingOpen(link, 81_002L, port = 8080)
        val get = (
            "GET /hello?name=x HTTP/1.1\r\n" +
                "Host: device\r\n" +
                "\r\n"
            ).toByteArray(Charsets.ISO_8859_1)
        link.remote.sendData(helloId, 0, get)
        link.remote.sendFin(helloId)
        link.host.awaitText(helloId, "HTTP/1.1 200 OK\r\n")
        link.host.awaitText(helloId, "\r\n\r\nhi?name=x")

        // A handler exception becomes 500 without killing the server.
        val boomId = runBlockingOpen(link, 81_003L, port = 8080)
        link.remote.sendData(
            boomId,
            0,
            "GET /boom HTTP/1.1\r\nHost: device\r\n\r\n".toByteArray(Charsets.ISO_8859_1),
        )
        link.host.awaitText(boomId, "HTTP/1.1 500 Internal Server Error\r\n")

        // Body over the configured limit is rejected before the handler.
        val largeId = runBlockingOpen(link, 81_004L, port = 8080)
        link.remote.sendData(
            largeId,
            0,
            "POST /echo HTTP/1.1\r\nHost: device\r\nContent-Length: 17\r\n\r\n"
                .toByteArray(Charsets.ISO_8859_1),
        )
        link.host.awaitText(largeId, "HTTP/1.1 413 Payload Too Large\r\n")

        // A port with no open listener is refused.
        val refused = runCatching {
            runBlockingOpen(link, 81_005L, port = 8081)
        }.exceptionOrNull()
        assertTrue("expected refused stream but got $refused", refused is PeerConnection.StreamOpenException)
        assertEquals(
            PeerConnection.OpenFailure.REJECTED,
            (refused as PeerConnection.StreamOpenException).failure,
        )

        // Closing the server closes the port.
        server.close()
        val afterClose = runCatching {
            runBlockingOpen(link, 81_006L, port = 8080)
        }.exceptionOrNull()
        assertTrue(
            "expected refused stream after server close but got $afterClose",
            afterClose is PeerConnection.StreamOpenException,
        )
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
        events.portListener = client.listen(TEST_PORT) { events.recordAccepted(it) }
        events.awaitState(MithaqSdk.APP_STATE_REGISTERED)
        return client
    }

    private fun runBlockingOpen(link: LoopbackLink, token: Long, port: Int = TEST_PORT): Int =
        kotlinx.coroutines.runBlocking {
            link.remote.openRemoteStream(packageNameValue, port, token, timeoutMs = 5_000)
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

    private fun addDevice(peer: Identity): String {
        val code = InviteCode.create(
            contactId = peer.contactId,
            displayName = "Loopback test",
            publicKey = peer.publicKey,
            signingKey = peer.signingPublicKey,
        )
        val added = engine.addDevice(code)
        assertTrue("addDevice failed: $added", added is AddDeviceResult.Added)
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

    private fun engineCallbacks(): MutableMap<String, Any> = fieldOf(engine, "callbacks")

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
        private val deviceChanges = mutableListOf<Pair<String, Int>>()
        private val contactChanges = mutableListOf<String>()

        @Volatile
        var portListener: Closeable? = null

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

        fun recordAccepted(connection: Connection) {
            synchronized(lock) {
                accepted += connection
                lock.notifyAll()
            }
        }

        override fun onDeviceReachabilityChanged(deviceId: String, reachability: Int) {
            synchronized(lock) {
                deviceChanges += deviceId to reachability
                lock.notifyAll()
            }
        }

        override fun onContactChanged(contactId: String) {
            synchronized(lock) {
                contactChanges += contactId
                lock.notifyAll()
            }
        }

        fun stateCount(): Int = synchronized(lock) { states.size }

        fun lastState(): Int? = synchronized(lock) { states.lastOrNull() }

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

        fun awaitContactChanged(contactId: String, timeoutMs: Long = 5_000) {
            await("contact change $contactId", timeoutMs) {
                if (contactId in contactChanges) Unit else null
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
