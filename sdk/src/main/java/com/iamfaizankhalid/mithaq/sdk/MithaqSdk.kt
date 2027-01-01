package com.iamfaizankhalid.mithaq.sdk

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.RemoteException
import org.json.JSONArray
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Stable, application-facing entry points into Mithaq.
 *
 * Only this module is part of the public Mithaq contract. Applications never
 * link against Mithaq's internal `:core` module.
 */
object MithaqSdk {
    /** Frozen at 1 for Mithaq v1. Bump only when the AIDL contract changes incompatibly. */
    const val API_VERSION: Int = 1

    const val SERVICE_ACTION: String = BuildConfig.SERVICE_ACTION
    const val SERVICE_PACKAGE: String = BuildConfig.SERVICE_PACKAGE
    const val SERVICE_CLASS: String = "com.iamfaizankhalid.mithaq.service.MithaqService"
    const val PERMISSION: String = BuildConfig.PERMISSION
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

    /** Used when connect() is called without an explicit timeout. */
    const val DEFAULT_CONNECT_TIMEOUT_MS: Long = 30_000L

    const val MIN_PORT: Int = 1
    const val MAX_PORT: Int = 65535

    @JvmStatic
    fun isValidPort(port: Int): Boolean = port in MIN_PORT..MAX_PORT
}

/** Status codes carried across AIDL; the SDK turns them into socket errors. */
internal object ConnectionIo {
    const val OK = 0
    const val EOF = 1
    const val TIMEOUT = 2
    const val CLOSED = 3
    const val RESET = 4
    const val UNKNOWN = 5
    const val BROKEN_PIPE = 6
}

internal object ConnectError {
    const val UNKNOWN_HOST = 1
    const val REFUSED = 2
    const val NO_ROUTE = 3
    const val TIMEOUT = 4
    const val SECURITY = 5
}

/** One Mithaq device in the public phonebook. IDs are addresses. */
data class Device(
    val id: String,
    val name: String,
    val kind: String? = null,
)

/** One approved contact, with the devices it has been linked to. */
data class Contact(
    val id: String,
    val name: String,
    val devices: List<Device>,
)

/**
 * An immutable snapshot of the approved contact book returned by [MithaqClient.contacts].
 * Use its lookups for consistent contact/device queries without another binder call.
 */
class ContactBook internal constructor(
    private val entries: List<Contact>,
) : List<Contact> by entries {
    fun contact(id: String): Contact? = entries.firstOrNull { it.id == id }

    fun devices(contactId: String): List<Device> = contact(contactId)?.devices.orEmpty()

    fun device(id: String): Device? =
        entries.asSequence().flatMap { it.devices.asSequence() }.firstOrNull { it.id == id }

    fun contactForDevice(deviceId: String): Contact? =
        entries.firstOrNull { contact -> contact.devices.any { it.id == deviceId } }
}

/**
 * Event callbacks delivered on a binder thread. Do not block in these methods;
 * hand work such as reading or writing to another thread.
 */
interface MithaqEvents {
    fun onServiceConnected() = Unit
    fun onServiceDisconnected() = Unit
    fun onApplicationState(state: Int) = Unit

    /** Reachability of an approved device changed. */
    fun onDeviceReachabilityChanged(deviceId: String, reachability: Int) = Unit

    /** An approved contact was added, changed or removed. */
    fun onContactChanged(contactId: String) = Unit
}

/**
 * Receives one accepted connection for a port registered with
 * [MithaqClient.listen]. Called on a binder thread; do not block here.
 */
fun interface MithaqConnectionListener {
    fun onConnection(connection: Connection)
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

private const val MAX_WRITE_CHUNK = 32 * 1024
private const val MAX_READ_CHUNK = 64 * 1024

/**
 * A blocking, ordered, duplicate-free byte stream to one device.
 *
 * One reader and one writer may run at the same time. Bytes are delivered in
 * order with receiver-window backpressure; a path change between Wi-Fi,
 * Bluetooth or Iroh does not interrupt the stream. Errors follow standard
 * Java socket meanings: [UnknownHostException], [ConnectException],
 * [NoRouteToHostException], [SocketTimeoutException], [SocketException] and
 * plain EOF (`read` returns `-1`).
 */
class Connection internal constructor(
    private val service: IMithaqService,
    val deviceId: String,
    /** Destination port selected by the peer, 1..65535. */
    val port: Int,
    internal val handle: Int,
    private val owner: ConnectionOwner,
) : Closeable {
    private companion object {
        const val OPEN = 0
        const val CLOSED = 1
        const val RESET = 2
    }

    private val state = AtomicInteger(OPEN)
    private val outputShutdown = AtomicBoolean(false)
    private val inputShutdown = AtomicBoolean(false)
    private val inputAdapter: InputStream by lazy { ConnectionInputStream(this) }
    private val outputAdapter: OutputStream by lazy { ConnectionOutputStream(this) }

    /** Read timeout in milliseconds; 0 means wait indefinitely. */
    @Volatile
    var readTimeoutMs: Long = 0L
        set(value) {
            require(value >= 0L) { "readTimeoutMs must not be negative" }
            field = value
        }

    val isClosed: Boolean get() = state.get() != OPEN
    val isInputShutdown: Boolean get() = state.get() != OPEN || inputShutdown.get()
    val isOutputShutdown: Boolean get() = state.get() != OPEN || outputShutdown.get()

    internal fun markReset() {
        if (state.compareAndSet(OPEN, RESET)) {
            owner.connectionReset(handle, this)
        }
    }

    private fun stateException(): SocketException? = when (state.get()) {
        CLOSED -> SocketException("Socket closed")
        RESET -> SocketException("Connection reset")
        else -> null
    }

    private fun remoteException(error: RemoteException): SocketException {
        markReset()
        return SocketException("Connection reset").apply { initCause(error) }
    }

    private fun closedOrReset(status: Int): SocketException = when {
        state.get() == CLOSED || status == ConnectionIo.CLOSED -> SocketException("Socket closed")
        status == ConnectionIo.BROKEN_PIPE -> SocketException("Broken pipe")
        else -> {
            markReset()
            SocketException("Connection reset")
        }
    }

    private fun checkReadable() {
        stateException()?.let { throw it }
    }

    private fun checkWritable() {
        stateException()?.let { throw it }
        if (outputShutdown.get()) throw SocketException("Broken pipe")
    }

    /**
     * Reads up to [length] bytes, blocking until at least one byte arrives,
     * the peer half-closes (returns -1 after buffered bytes are consumed), the
     * timeout expires, or the connection closes/resets. A timeout never
     * consumes data.
     */
    @JvmOverloads
    fun read(
        buffer: ByteArray,
        offset: Int = 0,
        length: Int = buffer.size - offset,
        timeoutMs: Long = readTimeoutMs,
    ): Int {
        if (offset < 0 || length < 0 || offset + length > buffer.size) {
            throw IndexOutOfBoundsException("offset=$offset length=$length size=${buffer.size}")
        }
        if (length == 0) return 0
        checkReadable()
        if (inputShutdown.get()) return -1
        val timeout = timeoutMs.coerceAtLeast(0L)
        val result = try {
            service.readConnection(handle, minOf(length, MAX_READ_CHUNK), timeout)
        } catch (error: RemoteException) {
            throw remoteException(error)
        }
        when (result.status) {
            ConnectionIo.OK -> {
                val data = result.data
                if (data == null || data.isEmpty()) return 0
                val count = minOf(length, data.size)
                System.arraycopy(data, 0, buffer, offset, count)
                return count
            }
            ConnectionIo.EOF -> return -1
            ConnectionIo.TIMEOUT -> throw SocketTimeoutException("Read timed out")
            else -> throw closedOrReset(result.status)
        }
    }

    /** Reads one byte, or returns -1 on EOF. */
    @JvmOverloads
    fun read(timeoutMs: Long = readTimeoutMs): Int {
        val one = ByteArray(1)
        val count = read(one, 0, 1, timeoutMs)
        return if (count < 0) -1 else one[0].toInt() and 0xff
    }

    /**
     * Writes all bytes, blocking while the peer's receive window is full.
     * Never silently drops bytes; after reset or output shutdown it throws
     * `SocketException("Broken pipe")`.
     */
    @JvmOverloads
    fun write(data: ByteArray, offset: Int = 0, length: Int = data.size - offset) {
        if (offset < 0 || length < 0 || offset + length > data.size) {
            throw IndexOutOfBoundsException("offset=$offset length=$length size=${data.size}")
        }
        checkWritable()
        if (length == 0) return
        var position = offset
        val end = offset + length
        while (position < end) {
            val count = minOf(MAX_WRITE_CHUNK, end - position)
            val chunk = data.copyOfRange(position, position + count)
            val status = try {
                service.writeConnection(handle, chunk)
            } catch (error: RemoteException) {
                throw remoteException(error)
            }
            if (status != ConnectionIo.OK) throw closedOrReset(status)
            position += count
        }
    }

    /** Flushes buffered bytes; writes are already handed to Mithaq. */
    fun flush() {
        stateException()?.let { throw it }
    }

    /** Best-effort count of bytes that can be read without blocking. */
    fun available(): Int {
        if (state.get() != OPEN || inputShutdown.get()) return 0
        return try {
            service.available(handle).coerceAtLeast(0)
        } catch (_: RemoteException) {
            markReset()
            0
        }
    }

    /**
     * Half-close: says no more bytes will be written while still allowing
     * reads. Prior accepted writes are delivered before the peer sees EOF.
     */
    fun shutdownOutput() {
        stateException()?.let { throw it }
        if (!outputShutdown.compareAndSet(false, true)) return
        val status = try {
            service.shutdownOutput(handle)
        } catch (error: RemoteException) {
            throw remoteException(error)
        }
        if (status != ConnectionIo.OK) throw closedOrReset(status)
    }

    /**
     * Discards buffered and future inbound bytes. Local reads return EOF and
     * writing remains possible.
     */
    fun shutdownInput() {
        stateException()?.let { throw it }
        if (!inputShutdown.compareAndSet(false, true)) return
        val status = try {
            service.shutdownInput(handle)
        } catch (error: RemoteException) {
            throw remoteException(error)
        }
        if (status != ConnectionIo.OK) throw closedOrReset(status)
    }

    /**
     * Full graceful close. Idempotent; wakes blocked reads and writes and
     * delivers already-accepted writes plus FIN before closing. Does not reset
     * the peer merely because received bytes were left unread.
     */
    override fun close() {
        val previous = state.getAndSet(CLOSED)
        if (previous == CLOSED) return
        owner.connectionClosed(handle, this)
        if (previous == OPEN) {
            runCatching { service.closeConnection(handle) }
        }
    }

    fun getInputStream(): InputStream = inputAdapter
    fun getOutputStream(): OutputStream = outputAdapter

    internal fun writeOne(value: Int) = write(byteArrayOf((value and 0xff).toByte()))

    internal fun readOne(timeoutMs: Long): Int {
        checkReadable()
        if (inputShutdown.get()) return -1
        val result = try {
            service.readConnection(handle, 1, timeoutMs.coerceAtLeast(0L))
        } catch (error: RemoteException) {
            throw remoteException(error)
        }
        return when (result.status) {
            ConnectionIo.OK -> result.data?.firstOrNull()?.let { it.toInt() and 0xff } ?: -1
            ConnectionIo.EOF -> -1
            ConnectionIo.TIMEOUT -> throw SocketTimeoutException("Read timed out")
            else -> throw closedOrReset(result.status)
        }
    }

    internal fun availableFromStream(): Int = available()
}

internal interface ConnectionOwner {
    fun connectionClosed(handle: Int, connection: Connection)
    fun connectionReset(handle: Int, connection: Connection)
}

private class ConnectionInputStream(private val connection: Connection) : InputStream() {
    override fun read(): Int = connection.readOne(connection.readTimeoutMs)

    override fun read(b: ByteArray): Int = read(b, 0, b.size)

    override fun read(b: ByteArray, off: Int, len: Int): Int =
        connection.read(b, off, len, connection.readTimeoutMs)

    override fun available(): Int = connection.availableFromStream()

    /** Half-closes this direction; the connection can still be written. */
    override fun close() {
        try {
            connection.shutdownInput()
        } catch (_: SocketException) {
            // Closing an already reset or closed socket is a no-op.
        }
    }
}

private class ConnectionOutputStream(private val connection: Connection) : OutputStream() {
    override fun write(b: Int) = connection.writeOne(b)

    override fun write(b: ByteArray) = write(b, 0, b.size)

    override fun write(b: ByteArray, off: Int, len: Int) = connection.write(b, off, len)

    override fun flush() = connection.flush()

    /** Half-closes output, sending FIN after all bytes written so far. */
    override fun close() {
        try {
            connection.shutdownOutput()
        } catch (_: SocketException) {
            // Closing an already reset or closed socket is a no-op.
        }
    }
}

/**
 * Small binding helper. It owns the callback stub and service connection and
 * implements the blocking socket-equivalent connection API.
 */
class MithaqClient @JvmOverloads constructor(
    context: Context,
    private val events: MithaqEvents = object : MithaqEvents {},
) : ConnectionOwner {
    private val appContext: Context = context.applicationContext
    private val connections = ConcurrentHashMap<Int, Connection>()

    /** Guards registration and the local port table. */
    private val lifecycleLock = Any()
    private val listenerBindings = HashMap<Int, PortListener>()

    @Volatile
    private var boundService: IMithaqService? = null

    @Volatile
    private var registered = false

    @Volatile
    private var shouldRegister = false

    /** Wakes callers waiting for the asynchronous service connection. */
    private val serviceWaitLock = Object()

    private inner class PortListener(
        val port: Int,
        val listener: MithaqConnectionListener,
    ) : Closeable {
        override fun close() {
            val service = synchronized(lifecycleLock) {
                if (listenerBindings[port] !== this) return
                listenerBindings.remove(port)
                boundService
            }
            runCatching { service?.closePort(port) }
        }
    }

    private val callback = object : IMithaqCallback.Stub() {
        override fun onServiceStateChanged(state: Int) {
            events.onApplicationState(state)
        }

        override fun onIncomingConnection(handle: Int, deviceId: String?, port: Int) {
            val binding = synchronized(lifecycleLock) { listenerBindings[port] }
            val service = boundService
            if (binding == null || service == null) {
                runCatching { service?.closeConnection(handle) }
                return
            }
            val connection = Connection(service, deviceId.orEmpty(), port, handle, this@MithaqClient)
            if (connections.putIfAbsent(handle, connection) != null) {
                connection.markReset()
                return
            }
            try {
                binding.listener.onConnection(connection)
            } catch (_: Exception) {
                runCatching { connection.close() }
            }
        }

        override fun onConnectionReset(handle: Int) {
            connections[handle]?.markReset()
        }

        override fun onDeviceReachabilityChanged(deviceId: String?, reachability: Int) {
            events.onDeviceReachabilityChanged(deviceId.orEmpty(), reachability)
        }

        override fun onContactChanged(contactId: String?) {
            events.onContactChanged(contactId.orEmpty())
        }
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val rebind = object : Runnable {
        override fun run() {
            if (closed || boundService != null) return
            bind()
            mainHandler.postDelayed(this, REBIND_INTERVAL_MS)
        }
    }

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            val bound = IMithaqService.Stub.asInterface(binder)
            boundService = bound
            synchronized(serviceWaitLock) { serviceWaitLock.notifyAll() }
            val shouldRegisterNow = synchronized(lifecycleLock) {
                shouldRegister && !closed
            }
            if (shouldRegisterNow) registerWith(bound, throwOnFailure = false)
            events.onServiceConnected()
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            handleServiceLost(rebindNow = true)
        }

        override fun onBindingDied(name: ComponentName?) {
            handleServiceLost(rebindNow = true)
        }

        override fun onNullBinding(name: ComponentName?) {
            handleServiceLost(rebindNow = true)
        }
    }

    @Volatile
    private var bound = false

    @Volatile
    private var closed = false

    private fun handleServiceLost(rebindNow: Boolean) {
        synchronized(lifecycleLock) {
            listenerBindings.clear()
            registered = false
        }
        boundService = null
        bound = false
        resetAllConnections()
        synchronized(serviceWaitLock) { serviceWaitLock.notifyAll() }
        events.onServiceDisconnected()
        if (rebindNow) scheduleRebind()
    }

    private fun scheduleRebind() {
        if (closed) return
        mainHandler.removeCallbacks(rebind)
        mainHandler.postDelayed(rebind, REBIND_INTERVAL_MS)
    }

    private fun resetAllConnections() {
        connections.keys.toList().forEach { handle ->
            connections[handle]?.markReset()
        }
        connections.clear()
    }

    override fun connectionClosed(handle: Int, connection: Connection) {
        connections.remove(handle, connection)
    }

    override fun connectionReset(handle: Int, connection: Connection) {
        connections.remove(handle, connection)
    }

    /** True while the service binder is connected and usable immediately. */
    internal val isServiceConnected: Boolean get() = boundService != null

    /** Blocks until the service binder is connected or [timeoutMs] expires. */
    internal fun awaitService(timeoutMs: Long): IMithaqService {
        val deadline = System.currentTimeMillis() + timeoutMs.coerceAtLeast(0L)
        synchronized(serviceWaitLock) {
            while (true) {
                boundService?.let { return it }
                val remaining = deadline - System.currentTimeMillis()
                if (remaining <= 0L) {
                    throw SocketTimeoutException("Mithaq service is not connected")
                }
                serviceWaitLock.wait(remaining)
            }
        }
    }

    /**
     * Binds to Mithaq and registers this application as soon as the service is
     * connected. Registration is automatic, so outbound-only and HTTP-only
     * applications receive application-state, device-reachability and contact-book events
     * without opening a listener.
     */
    fun bind(): Boolean {
        synchronized(lifecycleLock) {
            closed = false
            shouldRegister = true
        }
        if (bound) {
            boundService?.let { registerWith(it, throwOnFailure = false) }
            return true
        }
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

    /**
     * Unregisters the application, closes its ports and resets live
     * connections before unbinding from Mithaq. Call [bind] to use the client
     * again.
     */
    fun unbind() {
        closed = true
        mainHandler.removeCallbacks(rebind)
        unregister()
        boundService = null
        synchronized(serviceWaitLock) { serviceWaitLock.notifyAll() }
        if (!bound) return
        bound = false
        runCatching { appContext.unbindService(connection) }
    }

    private fun registerWith(service: IMithaqService, throwOnFailure: Boolean): Boolean {
        synchronized(lifecycleLock) {
            if (registered) return true
            return try {
                service.registerApplication(callback)
                registered = true
                true
            } catch (error: RemoteException) {
                if (throwOnFailure) {
                    throw IllegalStateException("Mithaq service is not connected", error)
                }
                false
            }
        }
    }

    /**
     * Registers the application callback with Mithaq. Binding registers
     * automatically; call this only to re-register after [unregister] while
     * the same client remains bound. Idempotent.
     *
     * Throws [IllegalStateException] if the service is not connected.
     */
    fun register() {
        synchronized(lifecycleLock) {
            shouldRegister = true
            val service = boundService
                ?: throw IllegalStateException("Mithaq service is not connected")
            registerWith(service, throwOnFailure = true)
        }
    }

    /**
     * Opens [port] for incoming connections and registers this application's
     * callback if needed. Multiple different ports may be open at once; a port
     * can have only one listener. Closing the returned handle stops accepting
     * new connections on that port while live connections continue.
     *
     * Throws [IllegalStateException] if the service is not connected or the
     * port already has a listener. Requires the user's approval in Mithaq;
     * until then Mithaq holds the listener closed and refuses arrivals.
     */
    fun listen(port: Int, listener: MithaqConnectionListener): Closeable {
        requirePort(port)
        synchronized(lifecycleLock) {
            val service = boundService
                ?: throw IllegalStateException("Mithaq service is not connected")
            check(!listenerBindings.containsKey(port)) {
                "Port $port already has a listener"
            }
            shouldRegister = true
            registerWith(service, throwOnFailure = true)
            val binding = PortListener(port, listener)
            listenerBindings[port] = binding
            val opened = try {
                service.listen(port)
            } catch (error: RemoteException) {
                listenerBindings.remove(port, binding)
                throw IllegalStateException("Mithaq service is not connected", error)
            }
            if (!opened) {
                listenerBindings.remove(port, binding)
                throw IllegalStateException("Mithaq did not open port $port")
            }
            return binding
        }
    }

    /** Removes registration, closes all ports and resets live connections. */
    fun unregister() {
        val service = synchronized(lifecycleLock) {
            listenerBindings.clear()
            registered = false
            shouldRegister = false
            boundService
        }
        runCatching { service?.unregisterApplication() }
        resetAllConnections()
    }

    fun applicationState(): Int {
        val service = boundService ?: return MithaqSdk.APP_STATE_UNAVAILABLE
        return runCatching { service.applicationState }
            .getOrDefault(MithaqSdk.APP_STATE_UNAVAILABLE)
    }

    /** This device's Mithaq device ID, or empty when unavailable or not approved. */
    fun deviceId(): String {
        val service = boundService ?: return ""
        return runCatching { service.deviceId }.getOrDefault("")
    }

    /** This device's Mithaq display name, or empty when unavailable or not approved. */
    fun deviceName(): String {
        val service = boundService ?: return ""
        return runCatching { service.deviceName }.getOrDefault("")
    }

    /**
     * Dials a numeric [port] on [deviceId]. Devices are addressed like hosts;
     * the calling package is this application's isolated namespace. A port
     * with no listener on the peer refuses the connection.
     */
    @JvmOverloads
    fun connect(
        deviceId: String,
        port: Int,
        timeoutMs: Long = MithaqSdk.DEFAULT_CONNECT_TIMEOUT_MS,
    ): Connection {
        requirePort(port)
        require(timeoutMs > 0L) { "timeoutMs must be positive" }
        val service = boundService ?: throw ConnectException("Mithaq service is not connected")
        if (!registered) {
            synchronized(lifecycleLock) { shouldRegister = true }
            if (!registerWith(service, throwOnFailure = false)) {
                throw ConnectException("Mithaq service is not connected")
            }
        }
        val result = try {
            service.connect(deviceId, port, timeoutMs)
        } catch (error: RemoteException) {
            throw ConnectException("Mithaq service is not connected").apply { initCause(error) }
        }
        when (result.status) {
            ConnectionIo.OK -> {
                val connection = Connection(service, deviceId, port, result.handle, this)
                connections[result.handle] = connection
                return connection
            }
            ConnectError.UNKNOWN_HOST -> throw UnknownHostException(deviceId)
            ConnectError.REFUSED -> throw ConnectException("Connection refused")
            ConnectError.NO_ROUTE -> throw NoRouteToHostException("No route to host")
            ConnectError.TIMEOUT -> throw SocketTimeoutException("Connect timed out")
            ConnectError.SECURITY -> throw SecurityException("Application is not allowed to connect")
            else -> throw ConnectException("Connection failed")
        }
    }

    /** One immutable snapshot of the approved contact book. */
    fun contacts(): ContactBook {
        val service = boundService ?: return ContactBook(emptyList())
        val json = runCatching { service.listContacts() }.getOrDefault("[]")
        return parseContacts(json)
    }

    /**
     * Asks Mithaq to try reaching [deviceId] and returns the currently known
     * reachability state. The probe result arrives later through
     * [MithaqEvents.onDeviceReachabilityChanged].
     */
    fun refreshReachability(deviceId: String): Int {
        val service = boundService ?: return MithaqSdk.REACHABILITY_UNKNOWN
        return runCatching { service.refreshReachability(deviceId) }
            .getOrDefault(MithaqSdk.REACHABILITY_UNKNOWN)
    }

    /** Last known reachability state; performs no network work. */
    fun reachability(deviceId: String): Int {
        val service = boundService ?: return MithaqSdk.REACHABILITY_UNKNOWN
        return runCatching { service.getReachability(deviceId) }
            .getOrDefault(MithaqSdk.REACHABILITY_UNKNOWN)
    }

    private fun parseContacts(json: String): ContactBook {
        val array = runCatching { JSONArray(json) }.getOrNull() ?: return ContactBook(emptyList())
        val result = ArrayList<Contact>(array.length())
        for (i in 0 until array.length()) {
            val group = array.optJSONObject(i) ?: continue
            val id = group.optString("id")
            if (id.isBlank()) continue
            val devices = ArrayList<Device>()
            val deviceArray = group.optJSONArray("devices") ?: JSONArray()
            for (j in 0 until deviceArray.length()) {
                val item = deviceArray.optJSONObject(j) ?: continue
                val deviceId = item.optString("id")
                if (deviceId.isBlank()) continue
                val kind = if (item.has("kind") && !item.isNull("kind")) {
                    item.optString("kind").ifBlank { null }
                } else {
                    null
                }
                devices += Device(
                    id = deviceId,
                    name = item.optString("name").ifBlank { deviceId.take(10) },
                    kind = kind,
                )
            }
            result += Contact(
                id = id,
                name = group.optString("name").ifBlank { id },
                devices = devices,
            )
        }
        return ContactBook(result)
    }

    private fun requirePort(port: Int) {
        require(MithaqSdk.isValidPort(port)) { "port must be in ${MithaqSdk.MIN_PORT}..${MithaqSdk.MAX_PORT}" }
    }

    private companion object {
        const val REBIND_INTERVAL_MS = 2_000L
    }
}
