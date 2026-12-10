package com.iamfaizankhalid.mithaq.core.transport

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothSocket
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.ParcelUuid
import com.iamfaizankhalid.mithaq.core.contacts.Endpoint
import com.iamfaizankhalid.mithaq.core.device.DeviceKind
import java.io.InputStream
import java.security.MessageDigest
import java.io.OutputStream


/** A Bluetooth LE L2CAP stream with the same byte semantics as a TCP socket. */
class BleChannel(
    private val socket: BluetoothSocket,
    val psm: Int = 0,
) : DuplexChannel {
    override val input: InputStream get() = socket.inputStream
    override val output: OutputStream get() = socket.outputStream
    override val remoteEndpoint: Endpoint
        get() = Endpoint(socket.remoteDevice.address ?: "00:00:00:00:00:00", 0)

    @Volatile private var watchdog: Thread? = null

    override fun setReadTimeout(millis: Int) {
        timeoutStop()
        watchdog?.interrupt()
        watchdog = null
        if (millis <= 0) return
        val active = java.util.concurrent.atomic.AtomicBoolean(true)
        watchdog = Thread({
            val slept = runCatching { Thread.sleep(millis.toLong()) }.isSuccess
            if (slept && active.get()) runCatching { socket.close() }
        }, "mithaq-ble-timeout").apply {
            isDaemon = true
            start()
        }
        timeoutStop = { active.set(false) }
    }

    @Volatile private var timeoutStop: () -> Unit = {}

    override fun close() {
        timeoutStop()
        watchdog?.interrupt()
        watchdog = null
        runCatching { socket.close() }
    }
}

data class BlePeer(
    val mac: String,
    val name: String,
    val psm: Int,
    val tag: String,
    val kind: DeviceKind,
    val lastSeenEpochMs: Long,
)

/**
 * Bluetooth LE discovery and transport, used when there is no shared Wi-Fi.
 * Peers advertise the Mithaq service together with their L2CAP port; the
 * connection itself is an ordinary ordered byte stream. No pairing, account
 * or third-party service is involved.
 */
class BleTransport(private val context: Context, private val log: (String) -> Unit) {
    private val manager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
    private val adapter: BluetoothAdapter? get() = manager?.adapter
    private val peers = LinkedHashMap<String, BlePeer>()

    @Volatile private var server: android.bluetooth.BluetoothServerSocket? = null
    @Volatile private var advertising = false
    @Volatile private var scanning = false
    @Volatile private var running = false
    private var advertiser: android.bluetooth.le.BluetoothLeAdvertiser? = null
    private var scanner: android.bluetooth.le.BluetoothLeScanner? = null
    private var scanCallback: ScanCallback? = null
    private var advertiseCallback: AdvertiseCallback? = null
    @Volatile private var discoveryThread: Thread? = null

    /** Serialises advertising starts: two concurrent registrations fail on many chips. */
    private val advertiseLock = Any()
    @Volatile private var nextAdvertiseAttemptAt = 0L
    private var advertiseFailures = 0

    /** Coded-PHY scanning falls back per chip when extended scan is rejected. */
    @Volatile private var longRangeScanRejected = false

    fun supported(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q

    fun enabled(): Boolean = supported() &&
        runCatching { adapter?.isEnabled == true }.getOrDefault(false)

    fun isRunning(): Boolean = running

    fun canConnect(): Boolean = permitted(Manifest.permission.BLUETOOTH_CONNECT)
    fun canScan(): Boolean = permitted(Manifest.permission.BLUETOOTH_SCAN)
    fun canAdvertise(): Boolean = permitted(Manifest.permission.BLUETOOTH_ADVERTISE)

    fun start(accept: (BleChannel) -> Unit) {
        if (!enabled() || !canConnect() || !canAdvertise() || !canScan()) {
            log("bluetooth: unavailable (enabled=${enabled()}, connect=${canConnect()}, advertise=${canAdvertise()}, scan=${canScan()})")
            return
        }
        if (running) return
        running = true
        val listener = runCatching { adapter!!.listenUsingInsecureL2capChannel() }.getOrNull()
        if (listener == null) {
            log("bluetooth: could not open L2CAP service")
            running = false
            return
        }
        server = listener
        Thread({
            while (running) {
                try {
                    val client = listener.accept()
                    runCatching { accept(BleChannel(client, listener.psm)) }
                        .onFailure { runCatching { client.close() } }
                } catch (_: Exception) {
                    if (!running) break
                    runCatching { Thread.sleep(200) }
                }
            }
        }, "mithaq-ble-accept").apply {
            isDaemon = true
            start()
        }
        // Stay connectable at all times; refresh if a scan window displaced
        // the advertisement. Discovery runs in short bursts to leave room
        // for incoming connections.
        Thread({
            while (running) {
                if (!advertising) startAdvertising(listener.psm)
                runCatching { Thread.sleep(2_000) }
            }
        }, "mithaq-ble-advertise").apply {
            isDaemon = true
            start()
        }
        Thread({
            // The advertisement is registered once and kept alive; tearing it
            // down every scan cycle made some controllers (Xiaomi) fail with
            // TOO_MANY_ADVERTISERS and left the device invisible to peers.
            while (running) {
                startScanning()
                runCatching { Thread.sleep(5_000) }
                stopScanningOnly()
                val jitter = java.util.concurrent.ThreadLocalRandom.current().nextInt(0, 3_000)
                runCatching { Thread.sleep(4_000L + jitter) }
            }
        }, "mithaq-ble-scan").apply {
            isDaemon = true
            start()
        }
    }

    /**
     * Listing on coded PHY makes far-away devices visible; the standard 1M
     * setting stays as a fallback for chips that reject extended scanning.
     */
    private fun scanSettings(): ScanSettings {
        if (!longRangeScanRejected) {
            runCatching {
                return ScanSettings.Builder()
                    .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
                    .setLegacy(false)
                    .setPhy(ScanSettings.PHY_LE_ALL_SUPPORTED)
                    .build()
            }
        }
        return ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_POWER)
            .build()
    }

    fun startScanning() {
        if (scanning || !enabled() || !canScan()) return
        val leScanner = runCatching { adapter?.bluetoothLeScanner }.getOrNull() ?: return
        scanner = leScanner
        scanning = true
        val settings = scanSettings()
        val callback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                val data = result.scanRecord?.getManufacturerSpecificData(MANUFACTURER_ID)
                if (data == null || data.size < 2) return
                val psm = (data[0].toInt() and 0xff) or ((data[1].toInt() and 0xff) shl 8)
                if (psm <= 0) return
                val device = result.device ?: return
                val mac = runCatching { device.address }.getOrNull() ?: return
                if (data.size < 8) return
                val tag = data.copyOfRange(2, 10).joinToString("") { "%02x".format(it) }
                // Newer advertisements carry a one-byte device kind after the
                // tag. Older ones start the name right away, and ASCII names
                // never begin with a value below the enum size.
                val kindIndex = if (data.size > 10) data[10].toInt() and 0xff else -1
                val hasKind = kindIndex in DeviceKind.entries.indices
                val kind = if (hasKind) DeviceKind.entries[kindIndex] else DeviceKind.UNKNOWN
                val nameStart = if (hasKind) 11 else 10
                val advertised = if (data.size > nameStart) {
                    data.copyOfRange(nameStart, data.size).toString(Charsets.UTF_8).trim()
                } else {
                    ""
                }
                val name = advertised.ifEmpty {
                    runCatching { device.name }.getOrNull()?.takeIf { it.isNotBlank() }
                        ?: "Bluetooth device"
                }
                val peer = BlePeer(mac, name, psm, tag, kind, System.currentTimeMillis())
                val first = synchronized(peers) {
                    peers[mac] = peer
                    val known = peers.values.count { it.tag == tag }
                    known == 1
                }
                if (first) log("bluetooth: found $name")
            }

            override fun onScanFailed(errorCode: Int) {
                log("bluetooth: scan failed ($errorCode)")
                scanning = false
                // Some chips reject extended/coded scanning; retry with the
                // ordinary 1M settings on the next burst.
                if (!longRangeScanRejected) {
                    longRangeScanRejected = true
                    log("bluetooth: long-range scanning unavailable, using standard scan")
                }
            }
        }
        scanCallback = callback
        val filters = listOf(
            ScanFilter.Builder().setManufacturerData(MANUFACTURER_ID, byteArrayOf()).build(),
        )
        runCatching { leScanner.startScan(filters, settings, callback) }
            .onSuccess { log("bluetooth: scanning") }
            .onFailure {
                log("bluetooth: scan unavailable (${it.message})")
                scanning = false
                longRangeScanRejected = true
            }
    }

    fun stop() {
        running = false
        discoveryThread?.interrupt()
        discoveryThread = null
        stopScanningOnly()
        stopAdvertisingOnly()
        runCatching { server?.close() }
        server = null
    }

    fun peers(now: Long = System.currentTimeMillis(), ttlMs: Long = 30_000): List<BlePeer> =
        synchronized(peers) {
            peers.values.filter { now - it.lastSeenEpochMs <= ttlMs }
        }

    fun psmFor(mac: String): Int? = synchronized(peers) { peers[mac]?.psm }

    /**
     * Android rotates BLE addresses for privacy, so the same device can be
     * seen under several addresses. Always dial the freshest sighting that
     * matches the advertised channel and name.
     */
    fun freshest(tag: String, maxAgeMs: Long = 30_000): BlePeer? {
        val now = System.currentTimeMillis()
        return synchronized(peers) {
            peers.values
                .filter { it.tag == tag && now - it.lastSeenEpochMs <= maxAgeMs }
                .maxByOrNull { it.lastSeenEpochMs }
        }
    }

    fun nameFor(mac: String): String = synchronized(peers) { peers[mac]?.name } ?: "Bluetooth device"

    fun dial(mac: String, psm: Int, timeoutMs: Int = 4_000): BleChannel {
        require(supported()) { "Bluetooth LE needs Android 10 or newer" }
        require(canConnect()) { "Bluetooth permission is required" }
        val device = adapter!!.getRemoteDevice(mac)
        runCatching { adapter!!.cancelDiscovery() }
        // Scanning during an outbound LE connection is unreliable on some
        // controllers, so stop the current discovery burst while dialing.
        stopScanningOnly()
        val socket = device.createInsecureL2capChannel(psm)
        val connected = java.util.concurrent.atomic.AtomicBoolean(false)
        val guard = Thread({
            runCatching { Thread.sleep(timeoutMs.toLong()) }
            if (!connected.get()) runCatching { socket.close() }
        }, "mithaq-ble-connect").apply {
            isDaemon = true
            start()
        }
        try {
            socket.connect()
            connected.set(true)
        } catch (error: Exception) {
            runCatching { socket.close() }
            throw error
        } finally {
            guard.interrupt()
        }
        return BleChannel(socket, psm)
    }

    private fun stopAdvertisingOnly() {
        advertiseCallback?.let { cb -> runCatching { advertiser?.stopAdvertising(cb) } }
        advertiseCallback = null
        advertising = false
    }

    private fun stopScanningOnly() {
        scanCallback?.let { cb -> runCatching { scanner?.stopScan(cb) } }
        scanCallback = null
        scanning = false
    }

    private fun advertisementData(psm: Int): ByteArray {
        // Legacy advertising leaves room for 24 data bytes after the flags,
        // UUID and manufacturer header: 2 psm + 8 tag + 1 kind + 13 name.
        val name = truncateUtf8(localName(), 13)
        val kind = localKind().ordinal.toByte()
        return byteArrayOf((psm and 0xff).toByte(), ((psm shr 8) and 0xff).toByte()) +
            tagBytes(localTag()) + byteArrayOf(kind) + name
    }

    /** Truncates on a character boundary so the name stays valid UTF-8. */
    private fun truncateUtf8(value: String, maxBytes: Int): ByteArray {
        var used = 0
        val builder = StringBuilder()
        for (char in value) {
            val size = char.toString().toByteArray(Charsets.UTF_8).size
            if (used + size > maxBytes) break
            builder.append(char)
            used += size
        }
        return builder.toString().toByteArray(Charsets.UTF_8)
    }

    private var nameProvider: () -> String = { "Mithaq" }
    private var tagProvider: () -> String = { "" }
    private var kindProvider: () -> DeviceKind = { DeviceKind.UNKNOWN }

    fun setLocalNameProvider(provider: () -> String) {
        nameProvider = provider
    }

    fun setLocalTagProvider(provider: () -> String) {
        tagProvider = provider
    }

    fun setLocalKindProvider(provider: () -> DeviceKind) {
        kindProvider = provider
    }

    private fun localName(): String = runCatching { nameProvider() }.getOrDefault("Mithaq")
    private fun localTag(): String = runCatching { tagProvider() }.getOrDefault("")
    private fun localKind(): DeviceKind =
        runCatching { kindProvider() }.getOrDefault(DeviceKind.UNKNOWN)

    private fun startAdvertising(psm: Int) {
        if (!canAdvertise()) return
        synchronized(advertiseLock) {
            if (advertising) return
            val now = System.currentTimeMillis()
            if (now < nextAdvertiseAttemptAt) return
            val leAdvertiser = runCatching { adapter?.bluetoothLeAdvertiser }.getOrNull() ?: return
            advertiser = leAdvertiser
            val builder = AdvertiseSettings.Builder()
                .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_BALANCED)
                .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_HIGH)
                .setConnectable(true)
                .setTimeout(0)
            val settings = builder.build()
            val data = AdvertiseData.Builder()
                .setIncludeDeviceName(false)
                .addManufacturerData(MANUFACTURER_ID, advertisementData(psm))
                .build()
            lateinit var callback: AdvertiseCallback
            callback = object : AdvertiseCallback() {
                override fun onStartSuccess(settingsInEffect: AdvertiseSettings) {
                    advertising = true
                    nextAdvertiseAttemptAt = 0
                    if (advertiseFailures > 0) {
                        advertiseFailures = 0
                        log("bluetooth: advertising again on L2CAP $psm")
                    } else {
                        log("bluetooth: advertising on L2CAP $psm")
                    }
                }

                override fun onStartFailure(errorCode: Int) {
                    // Only this attempt's failure may clear the flag.
                    if (advertiseCallback !== callback) return
                    advertising = false
                    advertiseCallback = null
                    advertiseFailures++
                    runCatching { leAdvertiser.stopAdvertising(callback) }
                    nextAdvertiseAttemptAt = System.currentTimeMillis() + ADVERTISE_RETRY_MS
                    if (advertiseFailures == 1 || advertiseFailures % 6 == 0) {
                        log("bluetooth: advertise failed ($errorCode)")
                    }
                }
            }
            advertiseCallback = callback
            runCatching { leAdvertiser.startAdvertising(settings, data, callback) }
                .onFailure {
                    onAdvertiseStartFailure(leAdvertiser, callback, it)
                }
        }
    }

    private fun onAdvertiseStartFailure(
        leAdvertiser: android.bluetooth.le.BluetoothLeAdvertiser,
        callback: AdvertiseCallback,
        error: Throwable,
    ) {
        if (advertiseCallback === callback) advertiseCallback = null
        advertising = false
        advertiseFailures++
        nextAdvertiseAttemptAt = System.currentTimeMillis() + ADVERTISE_RETRY_MS
        if (advertiseFailures == 1 || advertiseFailures % 6 == 0) {
            log("bluetooth: advertise unavailable (${error.message})")
        }
    }

    fun permitted(permission: String): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
            context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

    companion object {
        private const val MANUFACTURER_ID = 0x1234
        private const val ADVERTISE_RETRY_MS = 15_000L
        

        /** Stable 8-byte identity tag for advertisements; rotates with the key. */
        fun tagFor(publicKey: ByteArray): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(publicKey)
            return digest.copyOf(8).joinToString("") { "%02x".format(it) }
        }

        private fun tagBytes(tag: String): ByteArray {
            if (tag.length < 16) return ByteArray(8)
            return ByteArray(8) { index ->
                tag.substring(index * 2, index * 2 + 2).toInt(16).toByte()
            }
        }
    }
}
