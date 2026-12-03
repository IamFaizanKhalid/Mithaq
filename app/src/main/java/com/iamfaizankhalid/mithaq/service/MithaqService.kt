package com.iamfaizankhalid.mithaq.service

import android.app.Service
import android.content.Intent
import android.os.Binder
import android.os.IBinder
import android.os.RemoteException
import com.iamfaizankhalid.mithaq.core.MithaqAppCallback
import com.iamfaizankhalid.mithaq.core.MithaqEngine
import com.iamfaizankhalid.mithaq.sdk.IMithaqCallback
import com.iamfaizankhalid.mithaq.sdk.IMithaqService
import com.iamfaizankhalid.mithaq.sdk.MithaqSdk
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

    private val engine: MithaqEngine by lazy { MithaqEngine.get(this) }
    private val applications = ConcurrentHashMap<String, BoundApplication>()
    private val registeredUids = ConcurrentHashMap<Int, String>()
    private val streamOwners = ConcurrentHashMap<Int, String>()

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

    private fun callingApproved(): Boolean {
        val appId = callingAppId() ?: return false
        return engine.isApplicationApproved(appId)
    }

    private inline fun <T> gated(denied: T, block: () -> T): T =
        if (callingApproved()) block() else denied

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
            appId: String?,
            protocolVersion: Int,
            discoverable: Boolean,
            callback: IMithaqCallback?,
        ) {
            if (appId.isNullOrBlank() || callback == null) return
            val uid = Binder.getCallingUid()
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
                        streamOwners.remove(streamId)
                        deliver(appId, callback) { it.onStreamClosed(streamId, reason) }
                    }

                    override fun onContactChanged(contactId: String, reachability: Int) {
                        deliver(appId, callback) { it.onContactChanged(contactId, reachability) }
                    }
                },
            )
            if (engine.applicationState(appId) == MithaqEngine.STATE_PENDING) {
                MithaqNotifier.notifyAccessRequest(this@MithaqService, appId)
            }
        }

        override fun unregisterApplication(appId: String?) {
            if (appId.isNullOrBlank()) return
            if (callingAppId() != appId) return
            forgetApplication(appId)
        }

        override fun getApplicationState(appId: String?): Int =
            engine.applicationState(appId.orEmpty())

        override fun getContactId(): String = gated("") { engine.identity.contactId }

        override fun getDisplayName(): String = gated("") { engine.displayName() }

        override fun setDisplayName(displayName: String?) {
            if (!callingApproved()) return
            engine.setDisplayName(displayName.orEmpty())
        }

        override fun getInviteCode(): String = gated("") { engine.inviteCode() }

        override fun addContact(inviteCode: String?): Int = gated(MithaqSdk.ADD_CONTACT_INVALID) {
            when (val result = engine.addContact(inviteCode.orEmpty())) {
                is com.iamfaizankhalid.mithaq.core.contacts.AddContactResult.Added ->
                    MithaqSdk.ADD_CONTACT_ADDED
                is com.iamfaizankhalid.mithaq.core.contacts.AddContactResult.AlreadyExists ->
                    MithaqSdk.ADD_CONTACT_ALREADY_PRESENT
                is com.iamfaizankhalid.mithaq.core.contacts.AddContactResult.Invalid ->
                    MithaqSdk.ADD_CONTACT_INVALID
            }
        }

        override fun removeContact(contactId: String?) {
            if (!callingApproved()) return
            engine.removeContact(contactId.orEmpty())
        }

        override fun setContactBlocked(contactId: String?, blocked: Boolean) {
            if (!callingApproved()) return
            engine.setBlocked(contactId.orEmpty(), blocked)
        }

        override fun approveContact(contactId: String?) {
            if (!callingApproved()) return
            engine.approveContact(contactId.orEmpty())
        }

        override fun denyContact(contactId: String?) {
            if (!callingApproved()) return
            engine.denyContact(contactId.orEmpty())
        }

        override fun listContacts(): String = gated("[]") { engine.contactsJson() }

        override fun scan(timeoutMs: Long) {
            if (!callingApproved()) return
            engine.scan(timeoutMs.coerceIn(500, 10_000))
        }

        override fun listDiscovered(): String = gated("[]") { engine.discoveredJson() }

        override fun isDiscoverable(): Boolean = gated(false) { engine.isDiscoverable() }

        override fun setDiscoverable(visible: Boolean) {
            if (!callingApproved()) return
            engine.setDiscoverable(visible)
        }

        override fun addContactFromNearby(contactId: String?): String =
            gated("") { engine.addNearby(contactId.orEmpty()) }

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

        override fun openStream(
            appId: String?,
            contactId: String?,
            streamName: String?,
        ): Int {
            if (appId.isNullOrBlank() || contactId.isNullOrBlank()) return MithaqSdk.STREAM_UNKNOWN
            if (appId != callingAppId() || !callingApproved()) return MithaqSdk.STREAM_UNKNOWN
            val streamId = runBlocking {
                withTimeoutOrNull(20_000) {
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
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_STICKY

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onDestroy() {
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
