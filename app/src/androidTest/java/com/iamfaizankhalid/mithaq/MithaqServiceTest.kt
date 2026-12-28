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
import com.iamfaizankhalid.mithaq.core.session.Reachability
import com.iamfaizankhalid.mithaq.core.session.ConnectionManager
import com.iamfaizankhalid.mithaq.core.session.PeerConnection
import com.iamfaizankhalid.mithaq.core.session.PeerTransport
import com.iamfaizankhalid.mithaq.sdk.IMithaqCallback
import com.iamfaizankhalid.mithaq.sdk.IMithaqService
import com.iamfaizankhalid.mithaq.sdk.MithaqSdk
import com.iamfaizankhalid.mithaq.service.MithaqService
import org.json.JSONArray
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Exercises the exported AIDL boundary in-process on a real device. The
 * engine is the same singleton the UI uses; only the peer transport is a
 * loopback pair of pipes carrying real Noise-encrypted frames.
 */
@RunWith(AndroidJUnit4::class)
class MithaqServiceTest {
    private lateinit var context: Context
    private lateinit var engine: MithaqEngine
    private lateinit var packageNameValue: String

    private var rawBinder: IBinder? = null
    private var service: IMithaqService? = null
    private var connection: ServiceConnection? = null
    private var bound = false

    private lateinit var approvedSnapshot: Set<String>
    private lateinit var revokedSnapshot: Set<String>
    private lateinit var approvedAtSnapshot: Map<String, Long>

    private val links = mutableListOf<LoopbackLink>()
    private val contacts = mutableListOf<String>()
    private val streams = mutableListOf<Int>()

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

        bindService()
        runCatching { svc.unregisterApplication() }
        // Start every test from an unregistered, unapproved caller.
        approvedApps().remove(packageNameValue)
        revokedApps().remove(packageNameValue)
        appApprovedAt().remove(packageNameValue)
    }

    @After
    fun tearDown() {
        for (streamId in streams.toList()) {
            runCatching { engine.closeStream(streamId) }
        }
        streams.clear()

        if (bound) {
            runCatching { service?.unregisterApplication() }
            connection?.let { runCatching { context.unbindService(it) } }
            bound = false
        }
        service = null
        rawBinder = null
        connection = null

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
    fun registrationAndApprovalGateTheService() {
        val s = svc
        assertEquals(MithaqSdk.API_VERSION, s.apiVersion)

        // Nothing is exposed to a UID that has not registered.
        assertEquals(MithaqSdk.APP_STATE_UNAVAILABLE, s.applicationState)
        assertEquals("[]", s.listContacts())
        assertEquals("", s.contactId)
        assertEquals("", s.displayName)
        assertEquals(MithaqSdk.STREAM_UNKNOWN, s.openStream("no-contact", "test"))
        assertEquals(MithaqSdk.STREAM_UNKNOWN, s.writeStream(1, byteArrayOf(1)))
        assertNull(s.readStream(1, 16, 0))

        val callback = RecordingCallback()
        s.registerApplication(MithaqSdk.API_VERSION, false, callback)
        callback.awaitLastState(MithaqSdk.APP_STATE_PENDING)
        assertEquals(MithaqSdk.APP_STATE_PENDING, s.applicationState)
        assertEquals("[]", s.listContacts())
        assertEquals("", s.contactId)
        assertEquals(MithaqSdk.STREAM_UNKNOWN, s.openStream("no-contact", "test"))

        engine.allowApplication(packageNameValue)
        callback.awaitLastState(MithaqSdk.APP_STATE_REGISTERED)
        assertEquals(MithaqSdk.APP_STATE_REGISTERED, s.applicationState)
        assertTrue(s.contactId.isNotBlank())
        assertTrue(s.displayName.isNotBlank())
        assertNotNull(JSONArray(s.listContacts()))

        engine.revokeApplication(packageNameValue)
        callback.awaitLastState(MithaqSdk.APP_STATE_UNAVAILABLE)
        assertEquals(MithaqSdk.APP_STATE_UNAVAILABLE, s.applicationState)
        assertEquals("[]", s.listContacts())
        assertEquals("", s.contactId)

        // Revoked is sticky until the user allows the app again.
        s.registerApplication(MithaqSdk.API_VERSION, false, callback)
        callback.awaitLastState(MithaqSdk.APP_STATE_UNAVAILABLE)
        assertEquals(MithaqSdk.APP_STATE_UNAVAILABLE, s.applicationState)
        engine.allowApplication(packageNameValue)
        callback.awaitLastState(MithaqSdk.APP_STATE_REGISTERED)
        assertEquals(MithaqSdk.APP_STATE_REGISTERED, s.applicationState)

        s.unregisterApplication()
        assertEquals(MithaqSdk.APP_STATE_UNAVAILABLE, s.applicationState)
        assertEquals("[]", s.listContacts())
        assertEquals("", s.contactId)
    }

    @Test
    fun streamsOpenReadWriteCloseAndEnforceOwnership() {
        val s = svc
        val peer = Identity.generate()
        val contactId = addContact(peer)
        val link = openLink(peer, PeerTransport.WI_FI, "primary")
        sessions()[contactId] = link.local
        engine.approveContact(contactId)
        val callback = registerApproved()

        val streamId = s.openStream(contactId, "chat")
        assertTrue("openStream returned $streamId", streamId > 0)
        streams += streamId
        val incoming = link.host.awaitIncoming("chat")
        assertEquals(packageNameValue, incoming.appId)

        // Engine -> remote write.
        assertEquals(5, s.writeStream(streamId, "hello".toByteArray()))
        link.host.awaitText(incoming.streamId, "hello")

        // Remote -> engine read.
        link.remote.sendData(incoming.streamId, 0, "world".toByteArray())
        assertArrayEquals("world".toByteArray(), s.readStream(streamId, 64, 5_000))

        // The service records the owner from the calling UID.
        val owners = streamOwners()
        assertEquals(packageNameValue, owners[streamId])

        // A stream owned by another application cannot be written, read or
        // closed by this caller, and the rejection does not disturb it.
        owners[streamId] = "com.example.other"
        try {
            assertEquals(MithaqSdk.STREAM_UNKNOWN, s.writeStream(streamId, "nope".toByteArray()))
            assertNull(s.readStream(streamId, 16, 0))
            s.closeStream(streamId)
            assertEquals(0, link.host.closedCount())
        } finally {
            owners[streamId] = packageNameValue
        }

        assertEquals(2, s.writeStream(streamId, "ok".toByteArray()))
        link.host.awaitText(incoming.streamId, "hellook")

        // A null payload and unknown stream ids are rejected.
        assertEquals(MithaqSdk.STREAM_UNKNOWN, s.writeStream(streamId, null))
        assertEquals(MithaqSdk.STREAM_UNKNOWN, s.writeStream(99_999, byteArrayOf(1)))
        assertNull(s.readStream(99_999, 16, 0))

        s.closeStream(streamId)
        streams.remove(streamId)
        link.host.awaitClosed(incoming.streamId)
        assertEquals("closed locally", callback.awaitClosed(streamId).second)
        assertEquals(MithaqSdk.STREAM_UNKNOWN, s.writeStream(streamId, byteArrayOf(1)))
        assertNull(s.readStream(streamId, 16, 0))
    }

    @Test
    fun failoverReportsConnectionTypeAndRebindsStream() {
        val s = svc
        val peer = Identity.generate()
        val contactId = addContact(peer)
        val primary = openLink(peer, PeerTransport.BLUETOOTH, "primary")
        sessions()[contactId] = primary.local
        engine.approveContact(contactId)

        val callback = registerApproved()
        callback.awaitConnectionTypeSequence(
            contactId,
            MithaqSdk.CONNECTION_TYPE_DIRECT,
        )
        assertEquals(MithaqSdk.CONNECTION_TYPE_DIRECT, s.getConnectionType(contactId))

        val streamId = s.openStream(contactId, "call")
        assertTrue("openStream returned $streamId", streamId > 0)
        streams += streamId
        val primaryIncoming = primary.host.awaitIncoming("call")
        assertEquals(packageNameValue, primaryIncoming.appId)
        assertEquals(5, s.writeStream(streamId, "first".toByteArray()))
        primary.host.awaitText(primaryIncoming.streamId, "first")

        // ConnectionManager already has a replacement path while the old one
        // dies. Hold the reopen so the transient NONE callback is observable
        // before the stream rebinds.
        val replacement = openLink(peer, PeerTransport.WI_FI, "replacement")
        val gate = java.util.concurrent.CountDownLatch(1)
        replacement.host.incomingGate = gate
        sessions()[contactId] = replacement.local
        primary.local.close("link lost")

        callback.awaitConnectionTypeSequence(
            contactId,
            MithaqSdk.CONNECTION_TYPE_DIRECT,
            MithaqSdk.CONNECTION_TYPE_NONE,
        )
        assertEquals(MithaqSdk.CONNECTION_TYPE_NONE, s.getConnectionType(contactId))

        gate.countDown()
        callback.awaitConnectionTypeSequence(
            contactId,
            MithaqSdk.CONNECTION_TYPE_DIRECT,
            MithaqSdk.CONNECTION_TYPE_NONE,
            MithaqSdk.CONNECTION_TYPE_DIRECT,
        )
        assertEquals(MithaqSdk.CONNECTION_TYPE_DIRECT, s.getConnectionType(contactId))

        // The same virtual stream resumes on the new path with its token and
        // unacknowledged bytes replayed.
        val resumed = replacement.host.awaitIncoming("call")
        assertEquals(packageNameValue, resumed.appId)
        assertEquals(primaryIncoming.token, resumed.token)
        replacement.host.awaitText(resumed.streamId, "first")

        assertEquals(6, s.writeStream(streamId, "second".toByteArray()))
        replacement.host.awaitText(resumed.streamId, "firstsecond")
        assertFalse(primary.host.receivedText(primaryIncoming.streamId).contains("second"))
        assertTrue(replacement.host.gapsSnapshot().isEmpty())

        s.closeStream(streamId)
        streams.remove(streamId)
        replacement.host.awaitClosed(resumed.streamId)
    }

    @Test
    fun unapprovedAndRevokedAppsDoNotReceiveContactOrConnectionEvents() {
        val s = svc
        val peer = Identity.generate()
        val contactId = addContact(peer)
        val pending = RecordingCallback()
        s.registerApplication(MithaqSdk.API_VERSION, false, pending)
        pending.awaitLastState(MithaqSdk.APP_STATE_PENDING)

        val link = openLink(peer, PeerTransport.WI_FI, "pending")
        sessions()[contactId] = link.local
        engine.onReachability(contactId, Reachability.REACHABLE)
        Thread.sleep(300)
        assertEquals(0, pending.contactCount())
        assertEquals(0, pending.connectionTypeCount(contactId))

        // Once the user allows the app it receives the usual events.
        s.unregisterApplication()
        engine.allowApplication(packageNameValue)
        val allowed = RecordingCallback()
        s.registerApplication(MithaqSdk.API_VERSION, false, allowed)
        allowed.awaitLastState(MithaqSdk.APP_STATE_REGISTERED)
        allowed.awaitConnectionTypeSequence(contactId, MithaqSdk.CONNECTION_TYPE_DIRECT)
        engine.onReachability(contactId, Reachability.REACHABLE)
        allowed.awaitContactChanged(contactId, Reachability.REACHABLE)

        // Revoking stops both kinds of event immediately.
        engine.revokeApplication(packageNameValue)
        allowed.awaitLastState(MithaqSdk.APP_STATE_UNAVAILABLE)
        val contactsBefore = allowed.contactCount()
        val typesBefore = allowed.connectionTypeCount(contactId)
        appConnectionTypes().remove(contactId)
        engine.onReachability(contactId, Reachability.REACHABLE)
        Thread.sleep(300)
        assertEquals(contactsBefore, allowed.contactCount())
        assertEquals(typesBefore, allowed.connectionTypeCount(contactId))
    }

    // ---- Harness ---------------------------------------------------------------

    private fun bindService() {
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
        connection = conn
        assertTrue("bindService was rejected", context.bindService(intent, conn, Context.BIND_AUTO_CREATE))
        assertTrue("service connection timed out", latch.await(15, TimeUnit.SECONDS))
        val binder = checkNotNull(binderRef[0]) { "service returned no binder" }
        rawBinder = binder
        service = IMithaqService.Stub.asInterface(binder)
        bound = true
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

    private fun registerApproved(): RecordingCallback {
        engine.allowApplication(packageNameValue)
        val callback = RecordingCallback()
        svc.registerApplication(MithaqSdk.API_VERSION, false, callback)
        callback.awaitLastState(MithaqSdk.APP_STATE_REGISTERED)
        return callback
    }

    private fun connections(): ConnectionManager = fieldOf(engine, "connections")

    private fun sessions(): MutableMap<String, PeerConnection> = fieldOf(connections(), "sessions")

    private fun standbys(): MutableMap<String, MutableMap<PeerTransport, PeerConnection>> =
        fieldOf(connections(), "standbys")

    private fun streamOwners(): MutableMap<Int, String> {
        val binder = checkNotNull(rawBinder)
        val outerField = binder.javaClass.getDeclaredField("this$0").apply { isAccessible = true }
        val owner = checkNotNull(outerField.get(binder))
        return fieldOf(owner, "streamOwners")
    }

    private fun approvedApps(): MutableSet<String> = fieldOf(engine, "approvedApps")

    private fun revokedApps(): MutableSet<String> = fieldOf(engine, "revokedApps")

    private fun appApprovedAt(): MutableMap<String, Long> = fieldOf(engine, "appApprovedAt")

    private fun appConnectionTypes(): MutableMap<String, Int> = fieldOf(engine, "appConnectionTypes")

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

    private class RecordingCallback : IMithaqCallback.Stub() {
        @Suppress("PLATFORM_CLASS_MAPPED_TO_KOTLIN")
        private val lock = Object()
        private val states = mutableListOf<Int>()
        private val contactChanges = mutableListOf<Pair<String, Int>>()
        private val connectionTypes = mutableListOf<Pair<String, Int>>()
        private val closed = mutableListOf<Pair<Int, String?>>()

        override fun onServiceStateChanged(state: Int) {
            synchronized(lock) {
                states += state
                lock.notifyAll()
            }
        }

        override fun onIncomingStream(
            streamId: Int,
            appId: String?,
            contactId: String?,
            streamName: String?,
        ) = Unit

        override fun onStreamClosed(streamId: Int, reason: String?) {
            synchronized(lock) {
                closed += streamId to reason
                lock.notifyAll()
            }
        }

        override fun onContactChanged(contactId: String?, reachability: Int) {
            synchronized(lock) {
                contactChanges += contactId.orEmpty() to reachability
                lock.notifyAll()
            }
        }

        override fun onConnectionTypeChanged(contactId: String?, type: Int) {
            synchronized(lock) {
                connectionTypes += contactId.orEmpty() to type
                lock.notifyAll()
            }
        }

        fun awaitLastState(expected: Int, timeoutMs: Long = 5_000) {
            await("last state $expected", timeoutMs) {
                if (states.lastOrNull() == expected) Unit else null
            }
        }

        fun awaitContactChanged(contactId: String, reachability: Int, timeoutMs: Long = 5_000) {
            await("contact change $reachability for $contactId", timeoutMs) {
                if (contactChanges.any { it.first == contactId && it.second == reachability }) Unit else null
            }
        }

        fun contactCount(): Int = synchronized(lock) { contactChanges.size }

        fun connectionTypeCount(contactId: String): Int = synchronized(lock) {
            connectionTypes.count { it.first == contactId }
        }

        fun awaitConnectionTypeSequence(contactId: String, vararg expected: Int, timeoutMs: Long = 5_000) {
            val wanted = expected.toList()
            await("connection types $wanted for $contactId", timeoutMs) {
                val actual = connectionTypes.filter { it.first == contactId }.map { it.second }
                if (actual == wanted) Unit else null
            }
        }

        fun awaitClosed(streamId: Int, timeoutMs: Long = 5_000): Pair<Int, String?> =
            await("close callback for #$streamId", timeoutMs) {
                closed.lastOrNull { it.first == streamId }
            }

        private fun <T : Any> await(
            description: String,
            timeoutMs: Long,
            block: () -> T?,
        ): T {
            val deadline = System.currentTimeMillis() + timeoutMs
            synchronized(lock) {
                while (true) {
                    block()?.let { return it }
                    val remaining = deadline - System.currentTimeMillis()
                    if (remaining <= 0) {
                        throw AssertionError("timed out waiting for $description; states=$states contacts=$contactChanges types=$connectionTypes closed=$closed")
                    }
                    lock.wait(remaining)
                }
            }
        }
    }
}
