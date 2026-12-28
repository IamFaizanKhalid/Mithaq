package com.iamfaizankhalid.mithaq.service

import android.app.Service
import android.content.Intent
import android.os.Binder
import android.os.IBinder
import android.os.RemoteException
import com.iamfaizankhalid.mithaq.core.AppConnectionType
import com.iamfaizankhalid.mithaq.core.MithaqAppCallback
import com.iamfaizankhalid.mithaq.core.MithaqEngine
import com.iamfaizankhalid.mithaq.sdk.IMithaqCallback
import com.iamfaizankhalid.mithaq.sdk.IMithaqService
import com.iamfaizankhalid.mithaq.sdk.MithaqSdk
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap

/**
 * Exported AIDL boundary. The service owns the process-wide engine; the UI
 * uses the same instance, so identity, contacts and sessions are singular.
 *
 * Access is tied to the calling UID: until the user allows an application in
 * Mithaq, its AIDL calls return empty data and cannot open or use streams.
 */
class MithaqService : Service() {

    private companion object {
        // Matches MithaqEngine's closed-stream drain window.
        const val STREAM_DRAIN_RETENTION_MS = 60_000L
    }

    private val engine: MithaqEngine by lazy { MithaqEngine.get(this) }
    private val applications = ConcurrentHashMap<String, BoundApplication>()
    private val registeredUids = ConcurrentHashMap<Int, String>()
    private val streamOwners = ConcurrentHashMap<Int, String>()
    private val requestScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var knownRequests: Set<String> = emptySet()
    private val knownDeviceAlerts = HashSet<String>()

    private inner class BoundApplication(
        val appId: String,
        val uid: Int,
        val callback: IMithaqCallback,
    ) {
        val deathRecipient = IBinder.DeathRecipient {
            applications.remove(appId)
            registeredUids.remove(uid, appId)
            streamOwners.entries.removeIf { it.value == appId }
            engine.unregisterApplication(appId)
        }

        fun attach() {
            runCatching { callback.asBinder().linkToDeath(deathRecipient, 0) }
        }

        fun detach() {
            runCatching { callback.asBinder().unlinkToDeath(deathRecipient, 0) }
        }
    }

    private fun callingAppId(): String? = registeredUids[Binder.getCallingUid()]

    /** Identity comes from the OS, never from a caller-supplied string. */
    private fun callingPackage(): String? =
        packageManager.getPackagesForUid(Binder.getCallingUid())?.firstOrNull()

    private fun callingApproved(): Boolean {
        val appId = callingAppId() ?: return false
        return engine.isApplicationApproved(appId)
    }

    private inline fun <T> gated(denied: T, block: () -> T): T =
        if (callingApproved()) block() else denied

    private fun sdkConnectionType(type: Int): Int = when (type) {
        AppConnectionType.DIRECT -> MithaqSdk.CONNECTION_TYPE_DIRECT
        AppConnectionType.RELAYED -> MithaqSdk.CONNECTION_TYPE_RELAYED
        else -> MithaqSdk.CONNECTION_TYPE_NONE
    }

    private fun ownsStream(streamId: Int): Boolean {
        val owner = streamOwners[streamId] ?: return false
        return owner == callingAppId() && engine.isApplicationApproved(owner)
    }

    private fun forgetApplication(appId: String) {
        applications.remove(appId)?.detach()
        registeredUids.entries.removeIf { it.value == appId }
        streamOwners.entries.removeIf { it.value == appId }
        MithaqNotifier.cancelAccess(this, appId)
        engine.unregisterApplication(appId)
    }

    private val binder = object : IMithaqService.Stub() {
        override fun getApiVersion(): Int = MithaqSdk.API_VERSION

        override fun registerApplication(
            protocolVersion: Int,
            discoverable: Boolean,
            callback: IMithaqCallback?,
        ) {
            if (callback == null) return
            val uid = Binder.getCallingUid()
            val appId = callingPackage() ?: return
            applications.remove(appId)?.detach()
            registeredUids.entries.removeIf { it.value == appId }
            registeredUids[uid] = appId
            val bound = BoundApplication(appId, uid, callback)
            bound.attach()
            applications[appId] = bound
            engine.registerApplication(
                appId = appId,
                protocolVersion = protocolVersion,
                discoverable = discoverable,
                callback = object : MithaqAppCallback {
                    override fun onServiceState(state: Int) {
                        deliver(appId, callback) { it.onServiceStateChanged(state) }
                    }

                    override fun onIncomingStream(
                        streamId: Int,
                        appId: String,
                        contactId: String,
                        streamName: String,
                    ) {
                        if (!engine.isApplicationApproved(appId)) return
                        streamOwners[streamId] = appId
                        deliver(appId, callback) {
                            it.onIncomingStream(streamId, appId, contactId, streamName)
                        }
                    }

                    override fun onStreamClosed(streamId: Int, reason: String?) {
                        val owner = streamOwners[streamId]
                        if (reason == null && owner != null) {
                            // The engine keeps a peer-closed stream readable
                            // briefly so the app can drain an ACK that arrived
                            // just before CLOSE. Keep ownership for that window
                            // so those reads pass the access gate.
                            requestScope.launch {
                                delay(STREAM_DRAIN_RETENTION_MS)
                                streamOwners.remove(streamId, owner)
                            }
                        } else {
                            streamOwners.remove(streamId)
                        }
                        deliver(appId, callback) { it.onStreamClosed(streamId, reason) }
                    }

                    override fun onContactChanged(contactId: String, reachability: Int) {
                        if (!engine.isApplicationApproved(appId)) return
                        deliver(appId, callback) { it.onContactChanged(contactId, reachability) }
                    }

                    override fun onConnectionTypeChanged(contactId: String, type: Int) {
                        if (!engine.isApplicationApproved(appId)) return
                        deliver(appId, callback) {
                            it.onConnectionTypeChanged(contactId, sdkConnectionType(type))
                        }
                    }
                },
            )
            if (engine.applicationState(appId) == MithaqEngine.STATE_PENDING) {
                MithaqNotifier.notifyAccessRequest(this@MithaqService, appId)
            }
        }

        override fun unregisterApplication() {
            val appId = callingAppId() ?: return
            forgetApplication(appId)
        }

        override fun getApplicationState(): Int {
            val appId = callingAppId() ?: return MithaqSdk.APP_STATE_UNAVAILABLE
            return engine.applicationState(appId)
        }

        override fun listContacts(): String = gated("[]") { engine.contactsJson() }

        override fun getContactId(): String = gated("") { engine.identity.contactId }

        override fun getDisplayName(): String = gated("") { engine.displayName() }

        override fun requestReachability(contactId: String?): Int =
            gated(MithaqSdk.REACHABILITY_UNKNOWN) {
                val id = contactId.orEmpty()
                engine.requestReachability(id)
                engine.reachability(id)
            }

        override fun getReachability(contactId: String?): Int =
            gated(MithaqSdk.REACHABILITY_UNKNOWN) {
                engine.reachability(contactId.orEmpty())
            }

        override fun getConnectionType(contactId: String?): Int =
            gated(MithaqSdk.CONNECTION_TYPE_NONE) {
                sdkConnectionType(engine.connectionType(contactId.orEmpty()))
            }

        override fun openStream(
            contactId: String?,
            streamName: String?,
        ): Int {
            val appId = callingAppId() ?: return MithaqSdk.STREAM_UNKNOWN
            if (contactId.isNullOrBlank() || !callingApproved()) return MithaqSdk.STREAM_UNKNOWN
            val streamId = runBlocking {
                withTimeoutOrNull(35_000) {
                    runCatching {
                        engine.openStream(appId, contactId, streamName.orEmpty())
                    }.getOrNull()
                }
            } ?: MithaqSdk.STREAM_UNKNOWN
            if (streamId != MithaqSdk.STREAM_UNKNOWN) streamOwners[streamId] = appId
            return streamId
        }

        override fun writeStream(streamId: Int, data: ByteArray?): Int {
            if (data == null || !ownsStream(streamId)) return MithaqSdk.STREAM_UNKNOWN
            return engine.writeStream(streamId, data)
        }

        override fun readStream(streamId: Int, maxBytes: Int, timeoutMs: Long): ByteArray? {
            if (!ownsStream(streamId)) return null
            return engine.readStream(streamId, maxBytes, timeoutMs.coerceIn(0, 30_000))
        }

        override fun closeStream(streamId: Int) {
            if (!ownsStream(streamId)) return
            streamOwners.remove(streamId)
            engine.closeStream(streamId)
        }
    }

    override fun onCreate() {
        super.onCreate()
        engine.start()
        MithaqNotifier.ensureChannels(this)
        startForeground(
            MithaqNotifier.SERVICE_NOTIFICATION_ID,
            MithaqNotifier.serviceNotification(this),
        )
        watchConnectionRequests()
        watchDeviceChanges()
    }

    /** Pops a modal card for every new inbound request, even over other apps. */
    private fun watchConnectionRequests() {
        requestScope.launch {
            engine.state.collect { snapshot ->
                val pending = if (snapshot.connectionsSuspended) {
                    emptyList()
                } else {
                    snapshot.contactGroups.filter { it.pendingIncoming }
                }
                val ids = pending.mapTo(HashSet()) { it.groupId }
                RequestPopup.sync(this@MithaqService, ids)
                val fresh = pending.filter { it.groupId !in knownRequests }
                knownRequests = ids
                fresh.forEach { person ->
                    RequestPopup.show(
                        context = this@MithaqService,
                        personId = person.groupId,
                        name = person.displayName,
                        dropOffer = person.dropOffer,
                        callbacks = RequestPopup.Callbacks(
                            onAllow = { engine.approvePerson(it) },
                            onReject = { engine.rejectPerson(it) },
                        ),
                    )
                }
            }
        }
    }

    /**
     * Posts one "changed their device" notification per key-change notice and
     * clears it once the contact acknowledges the notice. If notifications are
     * unavailable, the persistent list pill is shown instead.
     */
    private fun watchDeviceChanges() {
        requestScope.launch {
            engine.state.collect { snapshot ->
                val changed = snapshot.contacts.filter { it.rotationNotice != null }
                val activeIds = changed.mapTo(HashSet()) { it.contactId }
                val stale = knownDeviceAlerts.filter { it !in activeIds }
                stale.forEach { contactId ->
                    MithaqNotifier.cancelDeviceChanged(this@MithaqService, contactId)
                    knownDeviceAlerts.remove(contactId)
                }
                changed.forEach { contact ->
                    if (contact.rotationAlerted) return@forEach
                    val posted = MithaqNotifier.notifyDeviceChanged(
                        context = this@MithaqService,
                        contactId = contact.contactId,
                        displayName = contact.displayName,
                    )
                    if (posted) {
                        knownDeviceAlerts += contact.contactId
                        engine.markRotationAlerted(contact.contactId)
                    } else {
                        engine.markRotationAlerted(contact.contactId)
                        engine.showRotationPill(contact.contactId)
                    }
                }
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_STICKY

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onDestroy() {
        requestScope.cancel()
        RequestPopup.dismissAll(this)
        // The engine lives in the app process and outlives this service. When
        // the last client unbinds, drop its registrations too so a dead app is
        // not advertised or handed streams it can no longer read.
        applications.keys.toList().forEach { appId -> forgetApplication(appId) }
        super.onDestroy()
    }

    private inline fun deliver(
        appId: String,
        callback: IMithaqCallback,
        block: (IMithaqCallback) -> Unit,
    ) {
        try {
            block(callback)
        } catch (_: RemoteException) {
            // The application died; drop its registration immediately.
            forgetApplication(appId)
        } catch (_: RuntimeException) {
            // A malformed callback must never take down the shared service.
        }
    }
}
