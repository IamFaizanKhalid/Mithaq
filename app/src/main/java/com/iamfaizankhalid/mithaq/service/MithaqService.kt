package com.iamfaizankhalid.mithaq.service

import android.app.Service
import android.content.Intent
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
 */
class MithaqService : Service() {

    private val engine: MithaqEngine by lazy { MithaqEngine.get(this) }
    private val applications = ConcurrentHashMap<String, BoundApplication>()

    private inner class BoundApplication(
        val appId: String,
        val callback: IMithaqCallback,
    ) {
        val deathRecipient = IBinder.DeathRecipient {
            applications.remove(appId)
            engine.unregisterApplication(appId)
        }

        fun attach() {
            runCatching { callback.asBinder().linkToDeath(deathRecipient, 0) }
        }

        fun detach() {
            runCatching { callback.asBinder().unlinkToDeath(deathRecipient, 0) }
        }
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
            applications.remove(appId)?.detach()
            val bound = BoundApplication(appId, callback)
            bound.attach()
            applications[appId] = bound
            engine.registerApplication(
                appId = appId,
                protocolVersion = protocolVersion,
                discoverable = discoverable,
                callback = object : MithaqAppCallback {
                    override fun onServiceState(state: Int) {
                        deliver(callback) { it.onServiceStateChanged(state) }
                    }

                    override fun onIncomingStream(
                        streamId: Int,
                        appId: String,
                        contactId: String,
                        streamName: String,
                    ) {
                        deliver(callback) {
                            it.onIncomingStream(streamId, appId, contactId, streamName)
                        }
                    }

                    override fun onStreamClosed(streamId: Int, reason: String?) {
                        deliver(callback) { it.onStreamClosed(streamId, reason) }
                    }

                    override fun onContactChanged(contactId: String, reachability: Int) {
                        deliver(callback) { it.onContactChanged(contactId, reachability) }
                    }
                },
            )
        }

        override fun unregisterApplication(appId: String?) {
            if (appId.isNullOrBlank()) return
            applications.remove(appId)?.detach()
            engine.unregisterApplication(appId)
        }

        override fun getApplicationState(appId: String?): Int =
            engine.applicationState(appId.orEmpty())

        override fun getContactId(): String = engine.identity.contactId

        override fun getDisplayName(): String = engine.displayName()

        override fun setDisplayName(displayName: String?) {
            engine.setDisplayName(displayName.orEmpty())
        }

        override fun getInviteCode(): String = engine.inviteCode()

        override fun addContact(inviteCode: String?): Int {
            return when (val result = engine.addContact(inviteCode.orEmpty())) {
                is com.iamfaizankhalid.mithaq.core.contacts.AddContactResult.Added ->
                    MithaqSdk.ADD_CONTACT_ADDED
                is com.iamfaizankhalid.mithaq.core.contacts.AddContactResult.AlreadyExists ->
                    MithaqSdk.ADD_CONTACT_ALREADY_PRESENT
                is com.iamfaizankhalid.mithaq.core.contacts.AddContactResult.Invalid ->
                    MithaqSdk.ADD_CONTACT_INVALID
            }
        }

        override fun removeContact(contactId: String?) {
            engine.removeContact(contactId.orEmpty())
        }

        override fun setContactBlocked(contactId: String?, blocked: Boolean) {
            engine.setBlocked(contactId.orEmpty(), blocked)
        }

        override fun approveContact(contactId: String?) {
            engine.approveContact(contactId.orEmpty())
        }

        override fun denyContact(contactId: String?) {
            engine.denyContact(contactId.orEmpty())
        }

        override fun listContacts(): String = engine.contactsJson()

        override fun scan(timeoutMs: Long) {
            engine.scan(timeoutMs.coerceIn(500, 10_000))
        }

        override fun listDiscovered(): String = engine.discoveredJson()

        override fun isDiscoverable(): Boolean = engine.isDiscoverable()

        override fun setDiscoverable(visible: Boolean) {
            engine.setDiscoverable(visible)
        }

        override fun addContactFromNearby(contactId: String?): String =
            engine.addNearby(contactId.orEmpty())

        override fun requestReachability(contactId: String?): Int {
            val id = contactId.orEmpty()
            engine.requestReachability(id)
            return engine.reachability(id)
        }

        override fun getReachability(contactId: String?): Int =
            engine.reachability(contactId.orEmpty())

        override fun openStream(
            appId: String?,
            contactId: String?,
            streamName: String?,
        ): Int {
            if (appId.isNullOrBlank() || contactId.isNullOrBlank()) return MithaqSdk.STREAM_UNKNOWN
            return runBlocking {
                withTimeoutOrNull(20_000) {
                    runCatching {
                        engine.openStream(appId, contactId, streamName.orEmpty())
                    }.getOrNull()
                }
            } ?: MithaqSdk.STREAM_UNKNOWN
        }

        override fun writeStream(streamId: Int, data: ByteArray?): Int {
            if (data == null) return MithaqSdk.STREAM_UNKNOWN
            return engine.writeStream(streamId, data)
        }

        override fun readStream(streamId: Int, maxBytes: Int, timeoutMs: Long): ByteArray? =
            engine.readStream(streamId, maxBytes, timeoutMs.coerceIn(0, 30_000))

        override fun closeStream(streamId: Int) {
            engine.closeStream(streamId)
        }
    }

    override fun onCreate() {
        super.onCreate()
        engine.start()
    }

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onDestroy() {
        // The engine lives in the app process and outlives this service. When
        // the last client unbinds, drop its registrations too so a dead app is
        // not advertised or handed streams it can no longer read.
        applications.keys.toList().forEach { appId ->
            applications.remove(appId)?.detach()
            engine.unregisterApplication(appId)
        }
        super.onDestroy()
    }

    private inline fun deliver(callback: IMithaqCallback, block: (IMithaqCallback) -> Unit) {
        try {
            block(callback)
        } catch (_: RemoteException) {
            // The application died; binder death cleanup removes it.
        } catch (_: RuntimeException) {
            // A malformed callback must never take down the shared service.
        }
    }
}
