package com.iamfaizankhalid.mithaq.service

import android.app.Service
import android.content.Intent
import android.os.Binder
import android.os.IBinder
import android.os.RemoteException
import com.iamfaizankhalid.mithaq.core.MithaqAppCallback
import com.iamfaizankhalid.mithaq.core.MithaqConnectError
import com.iamfaizankhalid.mithaq.core.MithaqConnectException
import com.iamfaizankhalid.mithaq.core.MithaqEngine
import com.iamfaizankhalid.mithaq.sdk.IMithaqCallback
import com.iamfaizankhalid.mithaq.sdk.IMithaqService
import com.iamfaizankhalid.mithaq.sdk.MithaqResult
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
        const val IO_OK = 0
        const val IO_CLOSED = 3
        const val IO_RESET = 4
        const val IO_UNKNOWN = 5
        const val MAX_CONNECT_TIMEOUT_MS = 120_000L
    }

    private val engine: MithaqEngine by lazy { MithaqEngine.get(this) }
    private val applications = ConcurrentHashMap<String, BoundApplication>()
    private val handleRecords = ConcurrentHashMap<Int, HandleRecord>()
    private val requestScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var knownRequests: Set<String> = emptySet()
    private val knownDeviceAlerts = HashSet<String>()

    /** Owner and final state for one connection handle. */
    private class HandleRecord(val appId: String) {
        @Volatile
        var terminal: Int = IO_OK

        @Synchronized
        fun markReset() {
            if (terminal == IO_OK) terminal = IO_RESET
        }

        @Synchronized
        fun markClosed() {
            if (terminal == IO_OK) terminal = IO_CLOSED
        }
    }

    private inner class BoundApplication(
        val appId: String,
        val uid: Int,
        val callback: IMithaqCallback,
    ) {
        val deathRecipient = IBinder.DeathRecipient {
            applications.remove(appId, this)
            engine.unregisterApplication(appId)
            handleRecords.entries.removeIf { it.value.appId == appId }
        }

        fun attach() {
            runCatching { callback.asBinder().linkToDeath(deathRecipient, 0) }
        }

        fun detach() {
            runCatching { callback.asBinder().unlinkToDeath(deathRecipient, 0) }
        }
    }

    /** Identity comes from the OS, never from a caller-supplied string. */
    private fun callingPackage(): String? =
        packageManager.getPackagesForUid(Binder.getCallingUid())?.firstOrNull()

    private fun approved(appId: String?): Boolean =
        appId != null && engine.isApplicationApproved(appId)

    /** Identity, phonebook and reachability close when the app unregisters. */
    private fun registeredAndApproved(appId: String?): Boolean =
        appId != null && applications[appId] != null && approved(appId)

    private fun forgetApplication(appId: String) {
        applications.remove(appId)?.detach()
        // Engine reset callbacks are not delivered after the registration is
        // gone; the client marks its local connections reset on unbind.
        engine.unregisterApplication(appId)
        handleRecords.entries.removeIf { it.value.appId == appId }
        MithaqNotifier.cancelAccess(this, appId)
    }

    private fun recordFailure(record: HandleRecord, status: Int) {
        when (status) {
            IO_RESET, IO_UNKNOWN -> record.markReset()
            IO_CLOSED -> record.markClosed()
        }
    }

    private val binder = object : IMithaqService.Stub() {
        override fun getApiVersion(): Int = MithaqSdk.API_VERSION

        override fun registerApplication(callback: IMithaqCallback?) {
            if (callback == null) return
            val uid = Binder.getCallingUid()
            val appId = callingPackage() ?: return
            applications.remove(appId)?.detach()
            val bound = BoundApplication(appId, uid, callback)
            bound.attach()
            applications[appId] = bound
            engine.registerApplication(
                appId = appId,
                callback = object : MithaqAppCallback {
                    override fun onServiceState(state: Int) {
                        deliver(appId, callback) { it.onServiceStateChanged(state) }
                    }

                    override fun onIncomingConnection(
                        handleId: Int,
                        deviceId: String,
                        port: Int,
                    ) {
                        if (!engine.isApplicationApproved(appId) || applications[appId] == null) {
                            engine.closeStream(handleId)
                            return
                        }
                        handleRecords[handleId] = HandleRecord(appId)
                        deliver(appId, callback) {
                            it.onIncomingConnection(handleId, deviceId, port)
                        }
                    }

                    override fun onConnectionReset(handleId: Int) {
                        handleRecords[handleId]?.markReset()
                        deliver(appId, callback) { it.onConnectionReset(handleId) }
                    }

                    override fun onDeviceChanged(deviceId: String, reachability: Int) {
                        if (!engine.isApplicationApproved(appId)) return
                        if (!engine.isPublicDevice(deviceId)) return
                        deliver(appId, callback) { it.onDeviceChanged(deviceId, reachability) }
                    }

                    override fun onContactChanged(contactId: String) {
                        if (!engine.isApplicationApproved(appId)) return
                        deliver(appId, callback) { it.onContactChanged(contactId) }
                    }

                    override fun onConnectionTypeChanged(contactId: String, type: Int) = Unit
                },
            )
            if (engine.applicationState(appId) == MithaqEngine.STATE_PENDING) {
                MithaqNotifier.notifyAccessRequest(this@MithaqService, appId)
            }
        }

        override fun unregisterApplication() {
            val appId = callingPackage() ?: return
            forgetApplication(appId)
        }

        override fun getApplicationState(): Int {
            val appId = callingPackage() ?: return MithaqSdk.APP_STATE_UNAVAILABLE
            if (applications[appId] == null) return MithaqSdk.APP_STATE_UNAVAILABLE
            return engine.applicationState(appId)
        }

        override fun getDeviceId(): String =
            if (registeredAndApproved(callingPackage())) engine.identity.contactId else ""

        override fun getDisplayName(): String =
            if (registeredAndApproved(callingPackage())) engine.displayName() else ""

        override fun listContacts(): String {
            val appId = callingPackage() ?: return "[]"
            if (!registeredAndApproved(appId)) return "[]"
            return engine.publicContactsJson()
        }

        override fun getContactId(deviceId: String?): String {
            val appId = callingPackage() ?: return ""
            if (!registeredAndApproved(appId)) return ""
            return engine.publicContactIdOf(deviceId.orEmpty()).orEmpty()
        }

        override fun requestReachability(deviceId: String?): Int {
            val appId = callingPackage() ?: return MithaqSdk.REACHABILITY_UNKNOWN
            if (!registeredAndApproved(appId)) return MithaqSdk.REACHABILITY_UNKNOWN
            val id = deviceId.orEmpty()
            if (!engine.isPublicDevice(id)) return MithaqSdk.REACHABILITY_UNKNOWN
            engine.requestReachability(id)
            return engine.reachability(id)
        }

        override fun getReachability(deviceId: String?): Int {
            val appId = callingPackage() ?: return MithaqSdk.REACHABILITY_UNKNOWN
            if (!registeredAndApproved(appId)) return MithaqSdk.REACHABILITY_UNKNOWN
            val id = deviceId.orEmpty()
            if (!engine.isPublicDevice(id)) return MithaqSdk.REACHABILITY_UNKNOWN
            return engine.reachability(id)
        }

        override fun listen(port: Int): Boolean {
            val appId = callingPackage() ?: return false
            if (applications[appId] == null) return false
            if (port !in 1..65535) return false
            return runCatching { engine.listen(appId, port) }.getOrDefault(false)
        }

        override fun closePort(port: Int) {
            val appId = callingPackage() ?: return
            if (applications[appId] == null) return
            if (port !in 1..65535) return
            engine.closePort(appId, port)
        }

        override fun connect(deviceId: String?, port: Int, timeoutMs: Long): MithaqResult {
            val appId = callingPackage() ?: return MithaqResult(MithaqConnectError.SECURITY, -1, null)
            if (!approved(appId)) return MithaqResult(MithaqConnectError.SECURITY, -1, null)
            if (port !in 1..65535) return MithaqResult(MithaqConnectError.REFUSED, -1, null)
            val target = deviceId.orEmpty()
            val timeout = timeoutMs.coerceIn(1L, MAX_CONNECT_TIMEOUT_MS)
            val handle = try {
                runBlocking { engine.connect(appId, target, port, timeout) }
            } catch (error: MithaqConnectException) {
                return MithaqResult(error.code, -1, null)
            } catch (_: SecurityException) {
                return MithaqResult(MithaqConnectError.SECURITY, -1, null)
            } catch (_: Exception) {
                return MithaqResult(MithaqConnectError.NO_ROUTE, -1, null)
            }
            handleRecords[handle] = HandleRecord(appId)
            return MithaqResult(IO_OK, handle, null)
        }

        override fun readConnection(handle: Int, maxBytes: Int, timeoutMs: Long): MithaqResult {
            val appId = callingPackage() ?: return MithaqResult(IO_UNKNOWN, 0, null)
            val record = handleRecords[handle] ?: return MithaqResult(IO_UNKNOWN, 0, null)
            if (record.appId != appId) return MithaqResult(IO_UNKNOWN, 0, null)
            val terminal = record.terminal
            if (terminal != IO_OK) return MithaqResult(terminal, 0, null)
            if (!engine.isApplicationApproved(appId)) {
                record.markReset()
                return MithaqResult(IO_RESET, 0, null)
            }
            val result = engine.readConnection(
                handleId = handle,
                appId = appId,
                maxBytes = maxBytes.coerceIn(1, 64 * 1024),
                timeoutMs = timeoutMs.coerceAtLeast(0L),
            )
            if (result.status != IO_OK) recordFailure(record, result.status)
            return MithaqResult(result.status, 0, result.data)
        }

        override fun writeConnection(handle: Int, data: ByteArray?): Int {
            val appId = callingPackage() ?: return IO_UNKNOWN
            val record = handleRecords[handle] ?: return IO_UNKNOWN
            if (record.appId != appId) return IO_UNKNOWN
            val terminal = record.terminal
            if (terminal != IO_OK) return terminal
            if (!engine.isApplicationApproved(appId)) {
                record.markReset()
                return IO_RESET
            }
            val bytes = data ?: return IO_UNKNOWN
            if (bytes.size > 256 * 1024) return IO_UNKNOWN
            val status = engine.writeConnection(handle, appId, bytes)
            recordFailure(record, status)
            return status
        }

        override fun shutdownOutput(handle: Int): Int {
            val appId = callingPackage() ?: return IO_UNKNOWN
            val record = handleRecords[handle] ?: return IO_UNKNOWN
            if (record.appId != appId) return IO_UNKNOWN
            val terminal = record.terminal
            if (terminal != IO_OK) return terminal
            if (!engine.isApplicationApproved(appId)) {
                record.markReset()
                return IO_RESET
            }
            val status = engine.shutdownConnectionOutput(handle, appId)
            recordFailure(record, status)
            return status
        }

        override fun shutdownInput(handle: Int): Int {
            val appId = callingPackage() ?: return IO_UNKNOWN
            val record = handleRecords[handle] ?: return IO_UNKNOWN
            if (record.appId != appId) return IO_UNKNOWN
            val terminal = record.terminal
            if (terminal != IO_OK) return terminal
            if (!engine.isApplicationApproved(appId)) {
                record.markReset()
                return IO_RESET
            }
            val status = engine.shutdownConnectionInput(handle, appId)
            recordFailure(record, status)
            return status
        }

        override fun closeConnection(handle: Int) {
            val appId = callingPackage() ?: return
            val record = handleRecords[handle] ?: return
            if (record.appId != appId) return
            if (record.terminal == IO_OK) {
                engine.closeConnection(handle, appId)
                record.markClosed()
            }
        }

        override fun available(handle: Int): Int {
            val appId = callingPackage() ?: return -1
            val record = handleRecords[handle] ?: return -1
            if (record.appId != appId) return -1
            if (record.terminal != IO_OK) return 0
            if (!engine.isApplicationApproved(appId)) return 0
            return engine.availableConnection(handle, appId)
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
                    snapshot.contacts.filter { it.pendingIncoming }
                }
                val ids = pending.mapTo(HashSet()) { it.localContactId }
                RequestPopup.sync(this@MithaqService, ids)
                val fresh = pending.filter { it.localContactId !in knownRequests }
                knownRequests = ids
                fresh.forEach { contact ->
                    RequestPopup.show(
                        context = this@MithaqService,
                        localContactId = contact.localContactId,
                        name = contact.displayName,
                        dropOffer = contact.dropOffer,
                        callbacks = RequestPopup.Callbacks(
                            onAllow = { engine.approveContact(it) },
                            onReject = { engine.rejectContact(it) },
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
                val changed = snapshot.devices.filter { it.rotationNotice != null }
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
        if (applications[appId]?.callback !== callback) return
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
