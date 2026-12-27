package com.iamfaizankhalid.mithaq.core.session

import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * In-memory connection and byte counters for the connection test.
 *
 * These are derived only from work the engine already does: dial outcomes,
 * active transport changes and bytes crossing an existing channel. Nothing
 * here starts a probe, timer or background job, and nothing is persisted.
 */
class TransportMetrics(
    private val clock: () -> Long = System::currentTimeMillis,
) {
    data class Snapshot(
        val transport: PeerTransport,
        val attempts: Long,
        val successes: Long,
        val failures: Long,
        val bytesSent: Long,
        val bytesReceived: Long,
    )

    data class PathChange(
        val contactId: String,
        val from: PeerTransport,
        val to: PeerTransport,
        val failover: Boolean,
        val atEpochMs: Long,
    )

    private class Counters {
        val attempts = AtomicLong()
        val successes = AtomicLong()
        val failures = AtomicLong()
        val bytesSent = AtomicLong()
        val bytesReceived = AtomicLong()
    }

    private val counters = ConcurrentHashMap<PeerTransport, Counters>()
    private val pathChangeCount = AtomicLong()
    private val failoverCount = AtomicLong()
    private val lastChange = AtomicReference<PathChange?>(null)

    private fun counters(transport: PeerTransport): Counters =
        counters.computeIfAbsent(transport) { Counters() }

    fun noteAttempt(transport: PeerTransport) {
        counters(transport).attempts.incrementAndGet()
    }

    /** Moves an attempt recorded under a provisional transport to the one that answered. */
    internal fun reclassifyAttempt(from: PeerTransport, to: PeerTransport) {
        if (from == to) return
        counters(from).attempts.decrementAndGet()
        counters(to).attempts.incrementAndGet()
    }

    fun noteSuccess(transport: PeerTransport) {
        counters(transport).successes.incrementAndGet()
    }

    fun noteFailure(transport: PeerTransport) {
        counters(transport).failures.incrementAndGet()
    }

    fun noteBytesSent(transport: PeerTransport, bytes: Long) {
        if (bytes > 0L) counters(transport).bytesSent.addAndGet(bytes)
    }

    fun noteBytesReceived(transport: PeerTransport, bytes: Long) {
        if (bytes > 0L) counters(transport).bytesReceived.addAndGet(bytes)
    }

    /** The active path switched from one transport to another. */
    fun notePathChange(contactId: String, from: PeerTransport, to: PeerTransport) {
        if (from == to) return
        pathChangeCount.incrementAndGet()
        lastChange.set(PathChange(contactId, from, to, failover = false, atEpochMs = clock()))
    }

    /** The active link died and a warm standby took over. */
    fun noteFailover(contactId: String, from: PeerTransport, to: PeerTransport) {
        failoverCount.incrementAndGet()
        if (from != to) pathChangeCount.incrementAndGet()
        lastChange.set(PathChange(contactId, from, to, failover = true, atEpochMs = clock()))
    }

    fun snapshots(): List<Snapshot> =
        PeerTransport.entries.map { transport ->
            val c = counters[transport] ?: Counters()
            Snapshot(
                transport = transport,
                attempts = c.attempts.get(),
                successes = c.successes.get(),
                failures = c.failures.get(),
                bytesSent = c.bytesSent.get(),
                bytesReceived = c.bytesReceived.get(),
            )
        }

    fun pathChanges(): Long = pathChangeCount.get()

    fun failovers(): Long = failoverCount.get()

    fun lastPathChange(): PathChange? = lastChange.get()
}

/** Human-readable formatting for [TransportMetrics], shared with tests. */
object TransportMetricsFormat {
    fun bytes(value: Long): String = when {
        value < 1_024L -> "$value B"
        value < 1_024L * 1_024L -> String.format(java.util.Locale.US, "%.1f KB", value / 1_024.0)
        value < 1_024L * 1_024L * 1_024L ->
            String.format(java.util.Locale.US, "%.1f MB", value / (1_024.0 * 1_024.0))
        else -> String.format(java.util.Locale.US, "%.1f GB", value / (1_024.0 * 1_024.0 * 1_024.0))
    }

    /** Transports that had at least one dial attempt: "Wi-Fi 2 ok, 1 failed, 3 tries". */
    fun connectionCounts(snapshots: List<TransportMetrics.Snapshot>): String =
        snapshots.filter { it.attempts > 0L }.joinToString(" · ") { snapshot ->
            "${snapshot.transport.label} ${snapshot.successes} ok, " +
                "${snapshot.failures} failed, ${snapshot.attempts} tries"
        }

    /** Transports that carried at least one byte: "Wi-Fi sent 12 KB, received 3 MB". */
    fun byteCounts(snapshots: List<TransportMetrics.Snapshot>): String =
        snapshots.filter { it.bytesSent > 0L || it.bytesReceived > 0L }.joinToString(" · ") { snapshot ->
            "${snapshot.transport.label} sent ${bytes(snapshot.bytesSent)}, " +
                "received ${bytes(snapshot.bytesReceived)}"
        }

    /** Relative or remaining duration, rounded up to the next second. */
    fun duration(ms: Long): String {
        val seconds = ((ms.coerceAtLeast(0L) + 999L) / 1_000L)
        return when {
            seconds < 60L -> "${seconds}s"
            seconds < 3_600L -> {
                val minutes = seconds / 60L
                val rest = seconds % 60L
                if (rest == 0L) "${minutes}m" else "${minutes}m ${rest}s"
            }
            else -> {
                val hours = seconds / 3_600L
                val minutes = (seconds % 3_600L) / 60L
                if (minutes == 0L) "${hours}h" else "${hours}h ${minutes}m"
            }
        }
    }

    /** Summary of path switches and failovers, with the latest switch. */
    fun pathChanges(
        changes: Long,
        failovers: Long,
        last: TransportMetrics.PathChange?,
    ): String {
        if (changes == 0L && failovers == 0L) return "No path changes yet"
        return buildString {
            append(changes)
            append(if (changes == 1L) " change" else " changes")
            if (failovers > 0L) {
                append(" · ")
                append(failovers)
                append(if (failovers == 1L) " failover" else " failovers")
            }
            if (last != null) {
                append(" · last ")
                append(last.from.label)
                append(" → ")
                append(last.to.label)
                if (last.failover) append(" (failover)")
            }
        }
    }
}

/** Counts bytes read from an existing transport channel without changing its behaviour. */
internal class CountingInputStream(
    private val delegate: InputStream,
    private val metrics: TransportMetrics,
    private val transport: () -> PeerTransport,
) : InputStream() {
    override fun read(): Int {
        val value = delegate.read()
        if (value >= 0) metrics.noteBytesReceived(transport(), 1L)
        return value
    }

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        val count = delegate.read(b, off, len)
        if (count > 0) metrics.noteBytesReceived(transport(), count.toLong())
        return count
    }

    override fun available(): Int = delegate.available()

    override fun close() = delegate.close()
}

/** Counts bytes written to an existing transport channel without changing its behaviour. */
internal class CountingOutputStream(
    private val delegate: OutputStream,
    private val metrics: TransportMetrics,
    private val transport: () -> PeerTransport,
) : OutputStream() {
    override fun write(b: Int) {
        delegate.write(b)
        metrics.noteBytesSent(transport(), 1L)
    }

    override fun write(b: ByteArray, off: Int, len: Int) {
        delegate.write(b, off, len)
        if (len > 0) metrics.noteBytesSent(transport(), len.toLong())
    }

    override fun flush() = delegate.flush()

    override fun close() = delegate.close()
}
