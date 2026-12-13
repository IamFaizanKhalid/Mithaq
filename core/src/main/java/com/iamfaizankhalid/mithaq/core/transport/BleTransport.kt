package com.iamfaizankhalid.mithaq.core.transport

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothServerSocket
import android.bluetooth.BluetoothSocket
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.bluetooth.le.AdvertisingSet
import android.bluetooth.le.AdvertisingSetCallback
import android.bluetooth.le.AdvertisingSetParameters
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.ParcelUuid
import android.os.PowerManager
import com.iamfaizankhalid.mithaq.core.contacts.Endpoint
import com.iamfaizankhalid.mithaq.core.device.DeviceKind
import java.io.InputStream
import java.io.IOException
import java.security.MessageDigest
import java.io.OutputStream
import java.util.UUID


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
    /** Last received signal strength in dBm; closer is greater (less negative). */
    val rssi: Int = 0,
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
    private val powerManager = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
    private val peers = LinkedHashMap<String, BlePeer>()

    /**
     * Discovery only needs to be fast while somebody is actually looking at
     * Mithaq (adding a contact) or while a dial is in progress. A screen that
     * is merely on, with another app in front, is background.
     */
    @Volatile private var uiVisible = false
    @Volatile private var scanBoostUntil = 0L
    /**
     * MithaqDrop needs a continuous scan while the app is open so a phone held
     * close is noticed within a second instead of waiting for the next burst.
     */
    @Volatile private var dropMode = false
    /** Idle advertising uses a long interval and LOW_POWER mode to save radio time. */
    @Volatile private var advertiseLowPower = false

    @Volatile private var server: android.bluetooth.BluetoothServerSocket? = null
    @Volatile private var rfcommServer: BluetoothServerSocket? = null
    @Volatile private var advertising = false
    @Volatile private var scanning = false
    @Volatile private var running = false
    private var advertiser: android.bluetooth.le.BluetoothLeAdvertiser? = null
    private var scanner: android.bluetooth.le.BluetoothLeScanner? = null
    private var scanCallback: ScanCallback? = null
    private var advertiseCallback: AdvertiseCallback? = null
    private var advertiseSetCallback: AdvertisingSetCallback? = null
    @Volatile private var advertisingSet: AdvertisingSet? = null
    @Volatile private var discoveryThread: Thread? = null

    /** Extended advertising was refused; legacy advertising stays available. */
    @Volatile private var extendedAdvertiseRejected = false

    /** Serialises advertising starts: two concurrent registrations fail on many chips. */
    private val advertiseLock = Any()
    @Volatile private var nextAdvertiseAttemptAt = 0L
    private var advertiseFailures = 0

    /** Coded-PHY scanning falls back per chip when extended scan is rejected. */
    @Volatile private var longRangeScanRejected = false

    /**
     * Opt-in discovery range. Off means an ordinary power/1M advertisement and
     * a balanced 1M scan; on adds high transmit power and coded-PHY scanning.
     * It changes how far the device can be found, not transfer throughput.
     */
    @Volatile private var highPowerDiscovery = false

    fun setHighPowerDiscovery(enabled: Boolean) {
        if (highPowerDiscovery == enabled) return
        highPowerDiscovery = enabled
        if (running) {
            // Apply the new power on the next burst instead of leaving the old
            // advertisement live until some future restart.
            stopScanningOnly()
            stopAdvertisingOnly()
            nextAdvertiseAttemptAt = 0
        }
    }

    fun supported(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q

    /** The Mithaq window is in front; make peers appear immediately. */
    fun setUiVisible(visible: Boolean) {
        if (uiVisible == visible) return
        uiVisible = visible
        if (visible) requestScanBoost(30_000L)
    }

    /**
     * Continuous low-latency scanning while MithaqDrop is on and the app is in
     * front. Off restores the ordinary bursty background scan.
     */
    fun setDropMode(enabled: Boolean) {
        if (dropMode == enabled) return
        dropMode = enabled
        if (enabled) {
            requestScanBoost(30_000L)
            runCatching { startScanning(active = true) }
        } else {
            stopScanningOnly()
        }
    }

    fun isDropMode(): Boolean = dropMode

    /** Ask for a short burst of fast scanning while a connection is attempted. */
    fun requestScanBoost(durationMs: Long = 15_000L) {
        val until = System.currentTimeMillis() + durationMs
        if (until > scanBoostUntil) scanBoostUntil = until
        // A sleeping scan loop may be minutes away from its next burst.
        runCatching { startScanning(active = true) }
    }

    private fun userActive(): Boolean =
        System.currentTimeMillis() < scanBoostUntil ||
            (uiVisible && (powerManager?.isInteractive ?: true))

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
        // L2CAP CoC is the fast path. RFCOMM stays open beside it so a chip or
        // stack that refuses the CoC still has a working Bluetooth path.
        val l2cap = runCatching { adapter!!.listenUsingInsecureL2capChannel() }.getOrNull()
        val rfcomm = runCatching {
            adapter!!.listenUsingInsecureRfcommWithServiceRecord(RFCOMM_NAME, RFCOMM_UUID)
        }.getOrNull()
        if (l2cap == null && rfcomm == null) {
            log("bluetooth: could not open a Bluetooth service")
            return
        }
        running = true
        server = l2cap
        rfcommServer = rfcomm
        if (l2cap != null) {
            acceptLoop("mithaq-ble-accept", l2cap, l2cap.psm, accept)
        } else {
            log("bluetooth: L2CAP unavailable, using RFCOMM only")
        }
        if (rfcomm != null) {
            acceptLoop("mithaq-ble-rfcomm", rfcomm, 0, accept)
        }
        // An advertised PSM of 0 tells the caller that only RFCOMM is open.
        val advertisedPsm = l2cap?.psm ?: 0
        // Stay connectable at all times; refresh if a scan window displaced
        // the advertisement. Discovery runs in short bursts to leave room
        // for incoming connections.
        Thread({
            while (running) {
                // The advertisement is registered once and kept alive; tearing
                // it down every scan cycle made some controllers (Xiaomi) fail
                // with TOO_MANY_ADVERTISERS and left the device invisible.
                // Only a change between active and idle restarts it.
                if (advertising && advertiseLowPower == userActive()) {
                    stopAdvertisingOnly()
                    // Give the controller a moment so the restart is accepted.
                    runCatching { Thread.sleep(400) }
                }
                if (!advertising) startAdvertising(advertisedPsm)
                runCatching { Thread.sleep(2_000) }
            }
        }, "mithaq-ble-advertise").apply {
            isDaemon = true
            start()
        }
        Thread({
            // Discovery is bursty on purpose. While the phone is in use (or a
            // dial just started) scan half the time for quick sighting; while
            // it sleeps scan a couple of seconds a minute. Incoming connections
            // still arrive through the advertisement, so sleeping does not make
            // the device unreachable.
            //
            // MithaqDrop is the exception: while it is on and Mithaq is open,
            // scanning stays on with no gaps so a phone brought close is
            // noticed immediately.
            while (running) {
                if (dropMode) {
                    if (!scanning) startScanning(active = true)
                    prune()
                    runCatching { Thread.sleep(1_000L) }
                    continue
                }
                val active = userActive()
                startScanning(active)
                runCatching { Thread.sleep(if (active) 5_000L else 2_000L) }
                stopScanningOnly()
                val jitter = java.util.concurrent.ThreadLocalRandom.current().nextInt(0, 3_000)
                val pause = if (active) 4_000L + jitter else 55_000L + jitter * 2
                runCatching { Thread.sleep(pause) }
            }
        }, "mithaq-ble-scan").apply {
            isDaemon = true
            start()
        }
    }

    /**
     * One listener's accept loop. Both L2CAP and RFCOMM streams are ordered
     * byte streams, so they share [BleChannel]. A PSM of 0 marks RFCOMM.
     */
    private fun acceptLoop(
        name: String,
        listener: BluetoothServerSocket,
        psm: Int,
        accept: (BleChannel) -> Unit,
    ) {
        Thread({
            while (running) {
                try {
                    val client = listener.accept()
                    runCatching { accept(BleChannel(client, psm)) }
                        .onFailure { runCatching { client.close() } }
                } catch (_: Exception) {
                    if (!running) break
                    runCatching { Thread.sleep(200) }
                }
            }
        }, name).apply {
            isDaemon = true
            start()
        }
    }

    /**
     * High-power discovery listens on every PHY, including coded PHY, so
     * far-away devices are visible. The ordinary mode stays on the standard
     * 1M PHY at a balanced duty cycle to save battery, but still accepts
     * extended advertising reports. Chips that reject the extended scan fall
     * back to a legacy scan.
     */
    private fun scanSettings(active: Boolean): ScanSettings {
        if (!longRangeScanRejected) {
            runCatching {
                return ScanSettings.Builder()
                    .setScanMode(
                        when {
                            !active -> ScanSettings.SCAN_MODE_LOW_POWER
                            highPowerDiscovery -> ScanSettings.SCAN_MODE_LOW_LATENCY
                            else -> ScanSettings.SCAN_MODE_BALANCED
                        },
                    )
                    .setLegacy(false)
                    .setPhy(
                        if (highPowerDiscovery) {
                            ScanSettings.PHY_LE_ALL_SUPPORTED
                        } else {
                            android.bluetooth.BluetoothDevice.PHY_LE_1M
                        },
                    )
                    .build()
            }
        }
        return ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_POWER)
            .build()
    }

    fun startScanning(active: Boolean = userActive()) {
        if (scanning || !enabled() || !canScan()) return
        val leScanner = runCatching { adapter?.bluetoothLeScanner }.getOrNull() ?: return
        scanner = leScanner
        scanning = true
        val settings = scanSettings(active)
        val callback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                val data = result.scanRecord?.getManufacturerSpecificData(MANUFACTURER_ID)
                if (data == null || data.size < 2) return
                // 0 is not a valid L2CAP PSM: it means RFCOMM only.
                val psm = (data[0].toInt() and 0xff) or ((data[1].toInt() and 0xff) shl 8)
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
                val peer = BlePeer(
                    mac = mac,
                    name = name,
                    psm = psm,
                    tag = tag,
                    kind = kind,
                    lastSeenEpochMs = System.currentTimeMillis(),
                    rssi = result.rssi,
                )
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
        dropMode = false
        discoveryThread?.interrupt()
        discoveryThread = null
        stopScanningOnly()
        stopAdvertisingOnly()
        runCatching { server?.close() }
        server = null
        runCatching { rfcommServer?.close() }
        rfcommServer = null
    }

    fun peers(now: Long = System.currentTimeMillis(), ttlMs: Long = 30_000): List<BlePeer> =
        synchronized(peers) {
            peers.values.filter { now - it.lastSeenEpochMs <= ttlMs }
        }

    /**
     * The single strongest sighting, used by MithaqDrop. A short freshness
     * window is deliberate: an old sighting says nothing about how close the
     * phone is right now.
     */
    fun strongestPeer(
        maxAgeMs: Long = 4_000,
        minRssi: Int = -70,
    ): BlePeer? {
        val now = System.currentTimeMillis()
        return synchronized(peers) {
            peers.values
                .filter {
                    // 127 means the controller did not report a signal level;
                    // treating it as strength would make any phone look close.
                    it.rssi in -127..-1 &&
                        now - it.lastSeenEpochMs <= maxAgeMs &&
                        it.rssi >= minRssi
                }
                .maxByOrNull { it.rssi }
        }
    }

    /**
     * Drops sightings that no longer advertise. Android rotates BLE addresses,
     * so without this the map keeps growing while MithaqDrop scans non-stop.
     */
    fun prune(maxAgeMs: Long = 120_000) {
        val now = System.currentTimeMillis()
        synchronized(peers) {
            peers.entries.removeAll { now - it.value.lastSeenEpochMs > maxAgeMs }
        }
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
        // Scanning during an outbound connection is unreliable on some
        // controllers, so stop the current discovery burst while dialing.
        stopScanningOnly()
        var firstError: Exception? = null
        if (psm > 0) {
            try {
                return connect(psm, timeoutMs) { device.createInsecureL2capChannel(psm) }
            } catch (error: Exception) {
                firstError = error
                log("bluetooth: L2CAP failed (${error.message}), trying RFCOMM")
            }
        }
        try {
            return connect(0, timeoutMs) {
                device.createInsecureRfcommSocketToServiceRecord(RFCOMM_UUID)
            }
        } catch (error: Exception) {
            throw IOException("Bluetooth connection failed: ${error.message}", firstError ?: error)
        }
    }

    /** Creates, times out and connects one Bluetooth socket. */
    private fun connect(psm: Int, timeoutMs: Int, create: () -> BluetoothSocket): BleChannel {
        val socket = create()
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
        advertiseSetCallback?.let { cb -> runCatching { advertiser?.stopAdvertisingSet(cb) } }
        advertiseSetCallback = null
        advertisingSet = null
        advertising = false
    }

    private fun stopScanningOnly() {
        scanCallback?.let { cb -> runCatching { scanner?.stopScan(cb) } }
        scanCallback = null
        scanning = false
    }

    private fun advertisementData(psm: Int, maxNameBytes: Int): ByteArray {
        // A legacy advertisement leaves room for 24 data bytes after the
        // flags, UUID and manufacturer header: 2 psm + 8 tag + 1 kind + 13
        // name. Extended advertising carries the whole display name.
        val name = truncateUtf8(localName(), maxNameBytes)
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
            advertiseLowPower = !userActive()
            val now = System.currentTimeMillis()
            if (now < nextAdvertiseAttemptAt) return
            val leAdvertiser = runCatching { adapter?.bluetoothLeAdvertiser }.getOrNull() ?: return
            advertiser = leAdvertiser
            if (canUseExtendedAdvertising()) {
                startExtendedAdvertising(leAdvertiser, psm)
            } else {
                startLegacyAdvertising(leAdvertiser, psm)
            }
        }
    }

    private fun canUseExtendedAdvertising(): Boolean =
        !extendedAdvertiseRejected &&
            runCatching { adapter?.isLeExtendedAdvertisingSupported == true }.getOrDefault(false)

    /**
     * Extended advertising carries the whole display name instead of the 13
     * bytes a legacy advertisement allows. The primary advertisement stays on
     * 1M so it is connectable everywhere; data moves on the 2M secondary PHY
     * when the chip supports it.
     */
    private fun startExtendedAdvertising(
        leAdvertiser: android.bluetooth.le.BluetoothLeAdvertiser,
        psm: Int,
    ) {
        val secondary = if (adapter?.isLe2MPhySupported == true) {
            android.bluetooth.BluetoothDevice.PHY_LE_2M
        } else {
            android.bluetooth.BluetoothDevice.PHY_LE_1M
        }
        val params = runCatching {
            AdvertisingSetParameters.Builder()
                .setLegacyMode(false)
                .setConnectable(true)
                .setScannable(false)
                .setPrimaryPhy(android.bluetooth.BluetoothDevice.PHY_LE_1M)
                .setSecondaryPhy(secondary)
                .setTxPowerLevel(
                    if (highPowerDiscovery) {
                        AdvertisingSetParameters.TX_POWER_HIGH
                    } else {
                        AdvertisingSetParameters.TX_POWER_MEDIUM
                    },
                )
                .setInterval(
                    when {
                        advertiseLowPower -> AdvertisingSetParameters.INTERVAL_HIGH
                        highPowerDiscovery -> AdvertisingSetParameters.INTERVAL_LOW
                        else -> AdvertisingSetParameters.INTERVAL_MEDIUM
                    },
                )
                .build()
        }.getOrNull() ?: run {
            startLegacyAdvertising(leAdvertiser, psm)
            return
        }
        val data = runCatching {
            AdvertiseData.Builder()
                .setIncludeDeviceName(false)
                .addManufacturerData(
                    MANUFACTURER_ID,
                    advertisementData(psm, EXTENDED_NAME_BYTES),
                )
                .build()
        }.getOrNull() ?: run {
            startLegacyAdvertising(leAdvertiser, psm)
            return
        }
        lateinit var callback: AdvertisingSetCallback
        callback = object : AdvertisingSetCallback() {
            override fun onAdvertisingSetStarted(set: AdvertisingSet?, txPower: Int, status: Int) {
                if (advertiseSetCallback !== callback) return
                if (status == AdvertisingSetCallback.ADVERTISE_SUCCESS) {
                    advertisingSet = set
                    advertising = true
                    nextAdvertiseAttemptAt = 0
                    announce(psm, "extended")
                } else {
                    onExtendedAdvertiseFailure(status)
                }
            }

            override fun onAdvertisingEnabled(set: AdvertisingSet?, enable: Boolean, status: Int) {
                if (!enable && status != AdvertisingSetCallback.ADVERTISE_SUCCESS) {
                    onExtendedAdvertiseFailure(status)
                }
            }

            override fun onAdvertisingSetStopped(set: AdvertisingSet?) {
                if (advertiseSetCallback === callback) {
                    advertisingSet = null
                    advertising = false
                }
            }
        }
        advertiseSetCallback = callback
        runCatching { leAdvertiser.startAdvertisingSet(params, data, null, null, null, callback) }
            .onFailure {
                if (advertiseSetCallback === callback) advertiseSetCallback = null
                advertising = false
                extendedAdvertiseRejected = true
                nextAdvertiseAttemptAt = 0
                log("bluetooth: extended advertising unavailable (${it.message})")
            }
    }

    /** A refused extended advertisement falls back to the legacy format. */
    private fun onExtendedAdvertiseFailure(status: Int) {
        advertiseSetCallback = null
        advertisingSet = null
        advertising = false
        advertiseFailures++
        if (status == AdvertisingSetCallback.ADVERTISE_FAILED_FEATURE_UNSUPPORTED ||
            status == AdvertisingSetCallback.ADVERTISE_FAILED_DATA_TOO_LARGE
        ) {
            extendedAdvertiseRejected = true
            nextAdvertiseAttemptAt = 0
        } else {
            nextAdvertiseAttemptAt = System.currentTimeMillis() + ADVERTISE_RETRY_MS
        }
        if (advertiseFailures == 1 || advertiseFailures % 6 == 0) {
            log("bluetooth: advertise failed ($status)")
        }
    }

    private fun startLegacyAdvertising(
        leAdvertiser: android.bluetooth.le.BluetoothLeAdvertiser,
        psm: Int,
    ) {
        val settings = AdvertiseSettings.Builder()
            .setAdvertiseMode(
                if (advertiseLowPower) {
                    AdvertiseSettings.ADVERTISE_MODE_LOW_POWER
                } else {
                    AdvertiseSettings.ADVERTISE_MODE_BALANCED
                },
            )
            .setTxPowerLevel(
                if (highPowerDiscovery) {
                    AdvertiseSettings.ADVERTISE_TX_POWER_HIGH
                } else {
                    AdvertiseSettings.ADVERTISE_TX_POWER_MEDIUM
                },
            )
            .setConnectable(true)
            .setTimeout(0)
            .build()
        val data = AdvertiseData.Builder()
            .setIncludeDeviceName(false)
            .addManufacturerData(MANUFACTURER_ID, advertisementData(psm, LEGACY_NAME_BYTES))
            .build()
        lateinit var callback: AdvertiseCallback
        callback = object : AdvertiseCallback() {
            override fun onStartSuccess(settingsInEffect: AdvertiseSettings) {
                advertising = true
                nextAdvertiseAttemptAt = 0
                announce(psm, "legacy")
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

    private fun announce(psm: Int, how: String) {
        val channel = if (psm > 0) "L2CAP $psm" else "RFCOMM"
        if (advertiseFailures > 0) {
            advertiseFailures = 0
            log("bluetooth: advertising again on $channel ($how)")
        } else {
            log("bluetooth: advertising on $channel ($how)")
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
        private const val LEGACY_NAME_BYTES = 13
        private const val EXTENDED_NAME_BYTES = 48
        private const val RFCOMM_NAME = "Mithaq"
        private val RFCOMM_UUID: UUID = UUID.fromString("6d746871-0001-4d49-5448-415100000001")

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
