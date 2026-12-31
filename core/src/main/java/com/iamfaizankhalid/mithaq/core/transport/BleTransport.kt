package com.iamfaizankhalid.mithaq.core.transport

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothServerSocket
import android.bluetooth.BluetoothSocket
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.bluetooth.le.ScanCallback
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
     * Recent reports per tag, bounded by time rather than a fixed count. A
     * single BLE report can jump by 10 dB because of multipath, which made a
     * distant phone look close for a moment. A median over the last second
     * follows a hand that is actually moving while ignoring those spikes, and
     * it works whether the peer advertises every 100 ms or every second.
     */
    private val rssiSamples = HashMap<String, java.util.ArrayDeque<RssiSample>>()
    /** Timestamp of the last "found" line per tag, to keep logging quiet. */
    private val sightingLogged = HashMap<String, Long>()
    private data class RssiSample(val rssi: Int, val at: Long)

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
    @Volatile private var server: android.bluetooth.BluetoothServerSocket? = null
    @Volatile private var rfcommServer: BluetoothServerSocket? = null
    @Volatile private var advertising = false
    @Volatile private var scanning = false
    @Volatile private var running = false
    private var advertiser: android.bluetooth.le.BluetoothLeAdvertiser? = null
    private var scanner: android.bluetooth.le.BluetoothLeScanner? = null
    private var scanCallback: ScanCallback? = null
    private var advertiseCallback: AdvertiseCallback? = null
    @Volatile private var discoveryThread: Thread? = null
    @Volatile private var advertisePsm = 0

    /** Serialises advertising starts: two concurrent registrations fail on many chips. */
    private val advertiseLock = Any()
    @Volatile private var nextAdvertiseAttemptAt = 0L
    private var advertiseFailures = 0

    /** Rate-limits repeated radio-state failures while the adapter stays unusable. */
    @Volatile private var lastUnavailableLogAt = 0L
    @Volatile private var lastUnavailableSummary = ""
    private val limitedLogAt = java.util.concurrent.ConcurrentHashMap<String, Long>()

    private fun logLimited(key: String, intervalMs: Long, message: () -> String) {
        val now = System.currentTimeMillis()
        val previous = limitedLogAt[key]
        if (previous != null && now - previous < intervalMs) return
        limitedLogAt[key] = now
        log(message())
    }

    private fun logUnavailable() {
        val now = System.currentTimeMillis()
        val summary = "enabled=${enabled()}, connect=${canConnect()}, " +
            "advertise=${canAdvertise()}, scan=${canScan()}"
        if (summary == lastUnavailableSummary &&
            now - lastUnavailableLogAt < UNAVAILABLE_LOG_INTERVAL_MS
        ) {
            return
        }
        lastUnavailableSummary = summary
        lastUnavailableLogAt = now
        log("bluetooth: unavailable ($summary)")
    }

    /**
     * Scan requests arrive from the UI, the Drop tick and the discovery loop.
     * All of them funnel through one lock so a scan is never started twice
     * (which leaves a leaked scanner and halves the radio time), and so a
     * stop cannot race a start. [scanKey] is the configuration the running
     * scan was started with; a changed key means the scan must be restarted.
     */
    private val scanLock = Any()
    private var scanKey = -1
    @Volatile private var scanSuppressedUntil = 0L
    /**
     * Bumped whenever the radio configuration changes. The scan and advertise
     * loops sleep in short slices and return early when this moves, so a mode
     * change applies within a frame without monitor wait/notify plumbing.
     */
    @Volatile private var radioChanged = 0L
    /** Configuration of the live advertising set, used to restart on change. */
    @Volatile private var advertiseKey = -1
    private var advertiseGeneration = 0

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
        // Apply the new power immediately instead of leaving the old
        // advertisement live until some future restart.
        wakeScan()
        wakeAdvertise()
    }

    fun supported(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q

    /** The Mithaq window is in front; make peers appear immediately. */
    fun setUiVisible(visible: Boolean) {
        if (uiVisible == visible) return
        uiVisible = visible
        if (visible) requestScanBoost(30_000L)
        // The advertising mode depends on whether the screen is in use.
        wakeAdvertise()
        wakeScan()
    }

    /**
     * Continuous low-latency scanning while MithaqDrop is on and the app is in
     * front. Off restores the ordinary bursty background scan. The scan and
     * advertise loops own the radio; this only asks them to re-evaluate, so a
     * mode change can never race a scan start or leak a callback.
     */
    fun setDropMode(enabled: Boolean) {
        if (dropMode == enabled) return
        dropMode = enabled
        if (enabled) requestScanBoost(30_000L)
        wakeScan()
        wakeAdvertise()
    }

    fun isDropMode(): Boolean = dropMode

    /** Ask for a short burst of fast scanning while a connection is attempted. */
    fun requestScanBoost(durationMs: Long = 15_000L) {
        val until = System.currentTimeMillis() + durationMs
        if (until > scanBoostUntil) scanBoostUntil = until
        // A sleeping scan loop may be minutes away from its next burst.
        wakeScan()
    }

    /** Stop scanning briefly; some controllers drop a connection if a scan is active. */
    private fun pauseScanning(durationMs: Long) {
        scanSuppressedUntil = System.currentTimeMillis() + durationMs
        stopScanningOnly()
        wakeScan()
    }

    private fun wakeScan() = wakeRadio()

    private fun wakeAdvertise() = wakeRadio()

    private fun wakeRadio() {
        radioChanged++
    }

    /** Sleeps in short slices, returning early when the radio config changes. */
    private fun pauseFor(timeoutMs: Long) {
        val start = radioChanged
        val deadline = System.currentTimeMillis() + timeoutMs
        while (running && radioChanged == start) {
            val left = deadline - System.currentTimeMillis()
            if (left <= 0) break
            runCatching { Thread.sleep(minOf(left, 100L)) }
        }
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

    fun canStart(): Boolean =
        enabled() && canConnect() && canAdvertise() && canScan()

    /** Opens the Bluetooth listeners. Safe to call repeatedly; returns false when unavailable. */
    fun start(accept: (BleChannel) -> Unit): Boolean {
        if (!canStart()) {
            logUnavailable()
            return false
        }
        if (running) return true
        // L2CAP CoC is the fast path. RFCOMM stays open beside it so a chip or
        // stack that refuses the CoC still has a working Bluetooth path.
        val l2cap = runCatching { adapter!!.listenUsingInsecureL2capChannel() }.getOrNull()
        val rfcomm = runCatching {
            adapter!!.listenUsingInsecureRfcommWithServiceRecord(RFCOMM_NAME, RFCOMM_UUID)
        }.getOrNull()
        if (l2cap == null && rfcomm == null) {
            logLimited("open-failed", UNAVAILABLE_LOG_INTERVAL_MS) {
                "bluetooth: could not open a Bluetooth service"
            }
            return false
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
        advertisePsm = l2cap?.psm ?: 0
        val advertisedPsm = advertisePsm
        // Stay connectable at all times; refresh if a scan window displaced
        // the advertisement. Discovery runs in short bursts to leave room
        // for incoming connections.
        Thread({
            while (running) {
                // The advertisement is registered once and kept alive; tearing
                // it down every scan cycle made some controllers (Xiaomi) fail
                // with TOO_MANY_ADVERTISERS and left the device invisible. It
                // is only restarted when its settings actually need to change,
                // and the loop is woken when they do.
                if (advertising && advertiseKey != desiredAdvertiseKey(advertisedPsm)) {
                    stopAdvertisingOnly()
                    // Give the controller a moment so the restart is accepted.
                    pauseFor(250L)
                }
                if (!advertising) startAdvertising(advertisedPsm)
                pauseFor(500L)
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
                if (System.currentTimeMillis() < scanSuppressedUntil) {
                    pauseFor(250L)
                    continue
                }
                if (dropMode) {
                    ensureScan(active = true)
                    prune()
                    pauseFor(500L)
                    continue
                }
                val active = userActive()
                ensureScan(active)
                pauseFor(if (active) 5_000L else 2_000L)
                // Drop mode may have been switched on during the burst; let
                // the next iteration take over without a stop/start gap.
                if (dropMode || System.currentTimeMillis() < scanSuppressedUntil) continue
                stopScanningOnly()
                val jitter = java.util.concurrent.ThreadLocalRandom.current().nextInt(0, 3_000)
                val pause = if (active) 4_000L + jitter else 55_000L + jitter * 2
                pauseFor(pause)
            }
        }, "mithaq-ble-scan").apply {
            isDaemon = true
            discoveryThread = this
            start()
        }
        return true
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
                            // Drop must follow a hand moving closer or away
                            // without the gaps a balanced scan inserts.
                            dropMode || highPowerDiscovery -> ScanSettings.SCAN_MODE_LOW_LATENCY
                            else -> ScanSettings.SCAN_MODE_BALANCED
                        },
                    )
                    .setLegacy(false)
                    // Legacy advertisements are always on 1M. Scanning every
                    // PHY made some controllers alternate away from 1M and
                    // miss a nearby peer for seconds.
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
            .setScanMode(if (active) ScanSettings.SCAN_MODE_LOW_LATENCY else ScanSettings.SCAN_MODE_LOW_POWER)
            .build()
    }

    /**
     * Identity of the scan configuration. The live scan is restarted when this
     * changes, which is the only way Android applies a new scan mode or PHY.
     */
    private fun scanKeyFor(active: Boolean): Int {
        val mode = when {
            !active -> 0
            dropMode || highPowerDiscovery -> 2
            else -> 1
        }
        val phy = if (highPowerDiscovery) 1 else 0
        val legacy = if (longRangeScanRejected) 1 else 0
        return mode or (phy shl 4) or (legacy shl 8)
    }

    /** Makes the running scan match the requested configuration. */
    private fun ensureScan(active: Boolean) {
        // A stopped transport must stay stopped even if a connection attempt
        // that started earlier asks for a scan.
        if (!running || !enabled() || !canScan()) return
        val key = scanKeyFor(active)
        synchronized(scanLock) {
            if (scanning && scanKey == key) return
            stopScanLocked()
            startScanLocked(active, key)
        }
    }

    fun startScanning(active: Boolean = userActive()) =
        ensureScan(if (dropMode) true else active)

    private fun startScanLocked(active: Boolean, key: Int) {
        val leScanner = runCatching { adapter?.bluetoothLeScanner }.getOrNull() ?: return
        scanner = leScanner
        val settings = scanSettings(active)
        lateinit var callback: ScanCallback
        callback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                val data = result.scanRecord?.getManufacturerSpecificData(MANUFACTURER_ID)
                if (data == null || data.size < 2) return
                // 0 is not a valid L2CAP PSM: it means RFCOMM only.
                val psm = (data[0].toInt() and 0xff) or ((data[1].toInt() and 0xff) shl 8)
                val device = result.device ?: return
                val mac = runCatching { device.address }.getOrNull() ?: return
                if (data.size < 8) return
                val tag = data.copyOfRange(2, 10).joinToString("") { "%02x".format(it) }
                // Samsung controllers can report the phone's own advertisement
                // back through the scan callback; never list or dial ourselves.
                if (tag == localTag()) return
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
                val now = System.currentTimeMillis()
                val filteredRssi = synchronized(rssiSamples) {
                    val samples = rssiSamples.getOrPut(tag) { java.util.ArrayDeque() }
                    samples.addLast(RssiSample(result.rssi, now))
                    while (samples.isNotEmpty() && now - samples.first.at > RSSI_WINDOW_MS) {
                        samples.removeFirst()
                    }
                    while (samples.size > RSSI_MAX_SAMPLES) samples.removeFirst()
                    samples.map { it.rssi }.sorted()[samples.size / 2]
                }
                val peer = BlePeer(
                    mac = mac,
                    name = name,
                    psm = psm,
                    tag = tag,
                    kind = kind,
                    lastSeenEpochMs = now,
                    rssi = filteredRssi,
                )
                val report = synchronized(peers) {
                    peers[mac] = peer
                    val last = sightingLogged[tag] ?: 0L
                    if (now - last >= SIGHTING_LOG_MS) {
                        sightingLogged[tag] = now
                        true
                    } else {
                        false
                    }
                }
                if (report) log("bluetooth: found $name")
            }

            override fun onScanFailed(errorCode: Int) {
                synchronized(scanLock) {
                    // A stale callback must not tear down the scan that
                    // replaced it.
                    if (scanCallback !== callback) return
                    scanCallback = null
                    scanning = false
                    scanKey = -1
                }
                logLimited("scan-failed-$errorCode", UNAVAILABLE_LOG_INTERVAL_MS) {
                    "bluetooth: scan failed ($errorCode)"
                }
                // Some chips reject extended/coded scanning; retry with the
                // ordinary 1M settings on the next burst.
                if (!longRangeScanRejected) {
                    longRangeScanRejected = true
                    log("bluetooth: long-range scanning unavailable, using standard scan")
                }
                wakeScan()
            }
        }
        // No hardware scan filter: many phones (Samsung in particular) exhaust
        // their limited filter slots with system BLE apps, and the controller
        // then silently blocks our filter, so we never see Mithaq adverts. The
        // callback filters on the manufacturer id in software instead.
        scanCallback = callback
        scanKey = key
        scanning = true
        runCatching { leScanner.startScan(emptyList(), settings, callback) }
            .onSuccess {
                logLimited("scanning", 60_000L) { "bluetooth: scanning" }
            }
            .onFailure {
                logLimited("scan-unavailable", UNAVAILABLE_LOG_INTERVAL_MS) {
                    "bluetooth: scan unavailable (${it.message})"
                }
                if (scanCallback === callback) {
                    scanCallback = null
                    scanning = false
                    scanKey = -1
                }
                longRangeScanRejected = true
            }
    }

    fun stop() {
        running = false
        dropMode = false
        wakeScan()
        wakeAdvertise()
        discoveryThread?.interrupt()
        discoveryThread = null
        stopScanningOnly()
        stopAdvertisingOnly()
        runCatching { server?.close() }
        server = null
        runCatching { rfcommServer?.close() }
        rfcommServer = null
    }

    fun peers(now: Long = System.currentTimeMillis(), ttlMs: Long = 30_000): List<BlePeer> {
        val local = localTag()
        return synchronized(peers) {
            peers.values.filter { now - it.lastSeenEpochMs <= ttlMs && it.tag != local }
        }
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
        val local = localTag()
        return synchronized(peers) {
            peers.values
                .filter {
                    // 127 means the controller did not report a signal level;
                    // treating it as strength would make any phone look close.
                    it.tag != local &&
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
        synchronized(rssiSamples) {
            val live = synchronized(peers) { peers.values.mapTo(HashSet()) { it.tag } }
            rssiSamples.keys.retainAll(live)
        }
        synchronized(peers) {
            val live = peers.values.mapTo(HashSet()) { it.tag }
            sightingLogged.keys.retainAll(live)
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
        // controllers, so pause discovery while dialing.
        pauseScanning(15_000L)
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
        synchronized(advertiseLock) {
            // Any callback that is still in flight is now stale and must not
            // report a live advertisement.
            advertiseGeneration++
            advertiseCallback?.let { cb -> runCatching { advertiser?.stopAdvertising(cb) } }
            advertiseCallback = null
            advertising = false
            advertiseKey = -1
        }
    }

    private fun stopScanLocked() {
        scanCallback?.let { cb -> runCatching { scanner?.stopScan(cb) } }
        scanCallback = null
        scanning = false
        scanKey = -1
    }

    private fun stopScanningOnly() {
        synchronized(scanLock) { stopScanLocked() }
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

    /**
     * Identity of the live advertisement's settings. The advertise loop
     * restarts the set only when this changes, so ordinary mode and Drop mode
     * cannot fight over the single advertiser slot.
     */
    private fun desiredAdvertiseKey(psm: Int): Int {
        val mode = when {
            dropMode -> 2
            !userActive() -> 0
            else -> 1
        }
        val power = if (highPowerDiscovery || dropMode) 1 else 0
        return psm or (mode shl 16) or (power shl 20)
    }

    private fun startAdvertising(psm: Int) {
        if (!canAdvertise()) return
        synchronized(advertiseLock) {
            if (advertising) return
            if (System.currentTimeMillis() < nextAdvertiseAttemptAt) return
            val leAdvertiser = runCatching { adapter?.bluetoothLeAdvertiser }.getOrNull() ?: return
            advertiser = leAdvertiser
            startLegacyAdvertising(leAdvertiser, psm)
        }
    }

    /**
     * Legacy advertising is the only format Mithaq uses. Extended advertising
     * moves the manufacturer data into an auxiliary packet, and some scanners
     * (the Galaxy A07 among them) never fetch it, so the phone looks invisible
     * even at touching distance. Legacy keeps the payload in the primary
     * packet that every scanner receives; the advertised name is only a hint
     * and is truncated, while the full name arrives over the authenticated
     * connection.
     */
    private fun startLegacyAdvertising(
        leAdvertiser: android.bluetooth.le.BluetoothLeAdvertiser,
        psm: Int,
    ) {
        val key = desiredAdvertiseKey(psm)
        val generation = advertiseGeneration
        val settings = AdvertiseSettings.Builder()
            .setAdvertiseMode(
                when {
                    // A Drop session is short and deliberate: use the fastest
                    // advertisement interval so the other phone sees movement
                    // immediately instead of on the next slow advertising
                    // event.
                    dropMode -> AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY
                    !userActive() -> AdvertiseSettings.ADVERTISE_MODE_LOW_POWER
                    else -> AdvertiseSettings.ADVERTISE_MODE_BALANCED
                },
            )
            .setTxPowerLevel(
                if (highPowerDiscovery || dropMode) {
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
                synchronized(advertiseLock) {
                    // A stop may have raced this success; never resurrect a
                    // set the caller already tore down.
                    if (generation != advertiseGeneration || advertiseCallback !== callback) {
                        runCatching { leAdvertiser.stopAdvertising(callback) }
                        return
                    }
                    advertising = true
                    advertiseKey = key
                    nextAdvertiseAttemptAt = 0
                }
                announce(psm, "legacy")
            }

            override fun onStartFailure(errorCode: Int) {
                synchronized(advertiseLock) {
                    if (generation != advertiseGeneration || advertiseCallback !== callback) return
                    advertising = false
                    advertiseCallback = null
                    advertiseKey = -1
                    advertiseFailures++
                    nextAdvertiseAttemptAt = System.currentTimeMillis() + ADVERTISE_RETRY_MS
                }
                if (advertiseFailures == 1 || advertiseFailures % 6 == 0) {
                    log("bluetooth: advertise failed ($errorCode)")
                }
            }
        }
        advertiseCallback = callback
        runCatching { leAdvertiser.startAdvertising(settings, data, callback) }
            .onFailure { onAdvertiseStartFailure(callback, it) }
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

    private fun onAdvertiseStartFailure(callback: AdvertiseCallback, error: Throwable) {
        synchronized(advertiseLock) {
            if (advertiseCallback !== callback) return
            advertiseCallback = null
            advertising = false
            advertiseKey = -1
            advertiseFailures++
            nextAdvertiseAttemptAt = System.currentTimeMillis() + ADVERTISE_RETRY_MS
        }
        if (advertiseFailures == 1 || advertiseFailures % 6 == 0) {
            log("bluetooth: advertise unavailable (${error.message})")
        }
    }

    fun permitted(permission: String): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
            context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

    companion object {
        private const val UNAVAILABLE_LOG_INTERVAL_MS = 5 * 60_000L

        private const val MANUFACTURER_ID = 0x1234
        private const val ADVERTISE_RETRY_MS = 15_000L
        private const val LEGACY_NAME_BYTES = 13
        private const val RSSI_WINDOW_MS = 1_500L
        private const val RSSI_MAX_SAMPLES = 15
        private const val SIGHTING_LOG_MS = 5_000L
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
