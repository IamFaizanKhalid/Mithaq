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

    /** Used when connect() is called without an explicit timeout. */
    const val DEFAULT_CONNECT_TIMEOUT_MS: Long = 30_000L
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
    val available: Boolean = false,
)

/** One approved contact, with the devices it has been linked to. */
data class Contact(
    val id: String,
    val name: String,
    val devices: List<Device>,
)

/**
 * Event callbacks delivered on a binder thread. Do not block in these methods;
 * hand work such as reading or writing to another thread.
 */
interface MithaqEvents {
    fun onServiceConnected() = Unit
    fun onServiceDisconnected() = Unit
    fun onApplicationState(state: Int) = Unit

    /**
     * A peer connected while this application was listening. The returned
     * [Connection] is already open for reading and writing.
     */
    fun onConnectionAccepted(connection: Connection) = Unit

    /** Reachability of an approved device changed. */
    fun onContactChanged(deviceId: String, reachability: Int) = Unit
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

    @Volatile
    private var boundService: IMithaqService? = null

    @Volatile
    private var registered = false

    @Volatile
    private var listening = false

    private val callback = object : IMithaqCallback.Stub() {
        override fun onServiceStateChanged(state: Int) {
            events.onApplicationState(state)
        }

        override fun onIncomingConnection(handle: Int, deviceId: String?) {
            val service = boundService ?: return
            val connection = Connection(service, deviceId.orEmpty(), handle, this@MithaqClient)
            val existing = connections.putIfAbsent(handle, connection)
            if (existing != null) {
                connection.markReset()
                return
            }
            events.onConnectionAccepted(connection)
        }

        override fun onConnectionReset(handle: Int) {
            connections[handle]?.markReset()
        }

        override fun onContactChanged(deviceId: String?, reachability: Int) {
            events.onContactChanged(deviceId.orEmpty(), reachability)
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
        boundService = null
        bound = false
        registered = false
        listening = false
        resetAllConnections()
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
        boundService = null
        registered = false
        listening = false
        resetAllConnections()
        if (!bound) return
        bound = false
        runCatching { appContext.unbindService(connection) }
    }

    /**
     * Registers this application, delivers events and opens its port for
     * incoming connections. Requires the user's approval in Mithaq.
     */
    fun listen(): Boolean {
        val service = boundService ?: return false
        return runCatching {
            service.registerApplication(callback)
            registered = true
            listening = true
            true
        }.getOrDefault(false)
    }

    /** Stops accepting new incoming connections; live connections continue. */
    fun stopListening() {
        val service = boundService ?: return
        runCatching { service.stopListening() }
        listening = false
    }

    /** Re-opens the port for a registered application. */
    fun startListening(): Boolean {
        val service = boundService ?: return false
        if (!registered) return listen()
        return runCatching {
            service.startListening()
            listening = true
            true
        }.getOrDefault(false)
    }

    val isListening: Boolean get() = registered && listening

    /** Removes registration and resets this application's live connections. */
    fun unregister() {
        runCatching { boundService?.unregisterApplication() }
        registered = false
        listening = false
        resetAllConnections()
    }

    fun applicationState(): Int {
        val service = boundService ?: return MithaqSdk.APP_STATE_UNAVAILABLE
        return runCatching { service.applicationState }
            .getOrDefault(MithaqSdk.APP_STATE_UNAVAILABLE)
    }

    fun contactId(): String {
        val service = boundService ?: return ""
        return runCatching { service.contactId }.getOrDefault("")
    }

    fun displayName(): String {
        val service = boundService ?: return ""
        return runCatching { service.displayName }.getOrDefault("")
    }

    /**
     * Dials an application port on [deviceId]. Devices are addressed like
     * hosts; the calling package is the implicit port.
     */
    @JvmOverloads
    fun connect(
        deviceId: String,
        timeoutMs: Long = MithaqSdk.DEFAULT_CONNECT_TIMEOUT_MS,
    ): Connection {
        require(timeoutMs > 0L) { "timeoutMs must be positive" }
        val service = boundService ?: throw ConnectException("Mithaq service is not connected")
        val result = try {
            service.connect(deviceId, timeoutMs)
        } catch (error: RemoteException) {
            throw ConnectException("Mithaq service is not connected").apply { initCause(error) }
        }
        when (result.status) {
            ConnectionIo.OK -> {
                val connection = Connection(service, deviceId, result.handle, this)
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

    /** Approved contacts and their devices. */
    fun contacts(): List<Contact> {
        val service = boundService ?: return emptyList()
        val json = runCatching { service.listContacts() }.getOrDefault("[]")
        return parseContacts(json)
    }

    fun contact(id: String): Contact? = contacts().firstOrNull { it.id == id }

    fun requestReachability(deviceId: String): Int {
        val service = boundService ?: return MithaqSdk.REACHABILITY_UNKNOWN
        return runCatching { service.requestReachability(deviceId) }
            .getOrDefault(MithaqSdk.REACHABILITY_UNKNOWN)
    }

    fun reachability(deviceId: String): Int {
        val service = boundService ?: return MithaqSdk.REACHABILITY_UNKNOWN
        return runCatching { service.getReachability(deviceId) }
            .getOrDefault(MithaqSdk.REACHABILITY_UNKNOWN)
    }

    private fun parseContacts(json: String): List<Contact> {
        val array = runCatching { JSONArray(json) }.getOrNull() ?: return emptyList()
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
                    available = item.optBoolean("available", false),
                )
            }
            result += Contact(
                id = id,
                name = group.optString("name").ifBlank { id },
                devices = devices,
            )
        }
        return result
    }

    private companion object {
        const val REBIND_INTERVAL_MS = 2_000L
    }
}
