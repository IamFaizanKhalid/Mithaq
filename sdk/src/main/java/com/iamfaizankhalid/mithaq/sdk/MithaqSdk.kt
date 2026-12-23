package com.iamfaizankhalid.mithaq.sdk

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Handler
import android.os.IBinder
import android.os.Looper

/**
 * Stable, application-facing entry points into Mithaq.
 *
 * Only this module is part of the public Mithaq contract. Applications never
 * link against Mithaq's internal `:core` module.
 */
object MithaqSdk {
    /** Frozen at 1 for Mithaq v1. Bump only when the AIDL contract changes incompatibly. */
    const val API_VERSION: Int = 1

    const val SERVICE_ACTION: String = "com.iamfaizankhalid.mithaq.SERVICE"
    const val SERVICE_PACKAGE: String = "com.iamfaizankhalid.mithaq"
    const val SERVICE_CLASS: String = "com.iamfaizankhalid.mithaq.service.MithaqService"
    const val PERMISSION: String = "com.iamfaizankhalid.mithaq.permission.ACCESS_SERVICE"
    const val EXTRA_TAB: String = "com.iamfaizankhalid.mithaq.extra.TAB"
    const val TAB_APPS: String = "apps"

    const val APP_STATE_REGISTERED: Int = 0
    const val APP_STATE_UNAVAILABLE: Int = 1
    const val APP_STATE_PENDING: Int = 2
    /** Approved app, but Mithaq's universal shutdown switch stopped connections. */
    const val APP_STATE_SUSPENDED: Int = 3

    const val REACHABILITY_UNKNOWN: Int = 0
    const val REACHABILITY_UNREACHABLE: Int = 1
    const val REACHABILITY_CONNECTING: Int = 2
    const val REACHABILITY_REACHABLE: Int = 3

    /** 0 = no live connection, 1 = direct (local or Iroh), 2 = through a relay. */
    const val CONNECTION_TYPE_NONE: Int = 0
    const val CONNECTION_TYPE_DIRECT: Int = 1
    const val CONNECTION_TYPE_RELAYED: Int = 2

    const val STREAM_UNKNOWN: Int = -1
    const val STREAM_CLOSED: Int = -2
}

/** Callbacks delivered on a binder thread. Do not block in these methods. */
interface MithaqEvents {
    fun onServiceConnected(service: IMithaqService)
    fun onServiceDisconnected()
    fun onApplicationState(state: Int) = Unit
    fun onIncomingStream(streamId: Int, appId: String, contactId: String, streamName: String) = Unit
    fun onStreamClosed(streamId: Int, reason: String?) = Unit
    fun onContactChanged(contactId: String, reachability: Int) = Unit

    /**
     * The connection type changed. React to this instead of caching the value
     * from registration: Iroh can move between relayed and direct mid-session.
     */
    fun onConnectionTypeChanged(contactId: String, type: Int) = Unit
}

/** Opens Mithaq on its Apps tab so the user can approve this application. */
fun openMithaqAppAccess(context: Context) {
    val intent = context.packageManager
        .getLaunchIntentForPackage(MithaqSdk.SERVICE_PACKAGE)
        ?.putExtra(MithaqSdk.EXTRA_TAB, MithaqSdk.TAB_APPS)
        ?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        ?: return
    context.startActivity(intent)
}

/**
 * Small binding helper. It owns the callback stub and the service connection;
 * the caller is responsible for registering its application after connection.
 */
class MithaqClient(
    context: Context,
    private val events: MithaqEvents,
) {
    private val appContext = context.applicationContext

    @Volatile
    var service: IMithaqService? = null
        private set

    private val callback = object : IMithaqCallback.Stub() {
        override fun onServiceStateChanged(state: Int) {
            events.onApplicationState(state)
        }

        override fun onIncomingStream(
            streamId: Int,
            appId: String?,
            contactId: String?,
            streamName: String?,
        ) {
            events.onIncomingStream(
                streamId,
                appId.orEmpty(),
                contactId.orEmpty(),
                streamName.orEmpty(),
            )
        }

        override fun onStreamClosed(streamId: Int, reason: String?) {
            events.onStreamClosed(streamId, reason)
        }

        override fun onContactChanged(contactId: String?, reachability: Int) {
            events.onContactChanged(contactId.orEmpty(), reachability)
        }

        override fun onConnectionTypeChanged(contactId: String?, type: Int) {
            events.onConnectionTypeChanged(contactId.orEmpty(), type)
        }
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val rebind = object : Runnable {
        override fun run() {
            if (closed || service != null) return
            bind()
            mainHandler.postDelayed(this, REBIND_INTERVAL_MS)
        }
    }

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            val bound = IMithaqService.Stub.asInterface(binder)
            service = bound
            events.onServiceConnected(bound)
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            service = null
            bound = false
            events.onServiceDisconnected()
            scheduleRebind()
        }

        override fun onBindingDied(name: ComponentName?) {
            service = null
            bound = false
            scheduleRebind()
        }

        override fun onNullBinding(name: ComponentName?) {
            service = null
            bound = false
            events.onServiceDisconnected()
            scheduleRebind()
        }
    }

    @Volatile
    private var bound = false

    @Volatile
    private var closed = false

    private fun scheduleRebind() {
        if (closed) return
        mainHandler.removeCallbacks(rebind)
        mainHandler.postDelayed(rebind, REBIND_INTERVAL_MS)
    }

    fun bind(): Boolean {
        closed = false
        if (bound) return true
        val intent = Intent(MithaqSdk.SERVICE_ACTION).apply {
            setClassName(MithaqSdk.SERVICE_PACKAGE, MithaqSdk.SERVICE_CLASS)
        }
        // Keep Mithaq alive for messages even when this app is backgrounded.
        // The service starts its own low-priority foreground notification.
        runCatching { appContext.startForegroundService(intent) }
        bound = runCatching {
            appContext.bindService(intent, connection, Context.BIND_AUTO_CREATE)
        }.getOrDefault(false)
        if (!bound) scheduleRebind()
        return bound
    }

    fun unbind() {
        closed = true
        mainHandler.removeCallbacks(rebind)
        if (!bound) return
        bound = false
        service = null
        runCatching { appContext.unbindService(connection) }
    }

    private companion object {
        const val REBIND_INTERVAL_MS = 2_000L
    }

    fun register(protocolVersion: Int, discoverable: Boolean): Boolean {
        val boundService = service ?: return false
        return runCatching {
            boundService.registerApplication(protocolVersion, discoverable, callback)
            true
        }.getOrDefault(false)
    }

    fun unregister() {
        runCatching { service?.unregisterApplication() }
    }

    fun applicationState(): Int =
        service?.let { runCatching { it.getApplicationState() }.getOrDefault(MithaqSdk.APP_STATE_UNAVAILABLE) }
            ?: MithaqSdk.APP_STATE_UNAVAILABLE
}
