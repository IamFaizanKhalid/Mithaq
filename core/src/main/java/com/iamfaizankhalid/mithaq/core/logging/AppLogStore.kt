package com.iamfaizankhalid.mithaq.core.logging

import android.content.Context
import java.io.File
import java.text.SimpleDateFormat
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Date
import java.util.Locale

/**
 * Keeps a rolling seven days of Mithaq's own engine log on disk so a user can
 * share diagnostic history after a problem. Files are plain UTF-8 text, one
 * per local calendar day, named `mithaq-YYYY-MM-DD.log`.
 */
object AppLogStore {
    private const val RETENTION_DAYS = 7L

    private val dayStamp = SimpleDateFormat("yyyy-MM-dd", Locale.US)
    private val lineStamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)
    private val dayName = DateTimeFormatter.ofPattern("yyyy-MM-dd", Locale.US)

    @Volatile
    private var lastPrunedDay = ""
    private var lastMessage: String? = null
    private var lastMessageAt = 0L

    @Synchronized
    fun append(context: Context, message: String) {
        runCatching {
            val now = System.currentTimeMillis()
            // Background checks repeat the same line every few seconds; keep
            // one per half-minute so a week of logs stays small enough to share.
            if (message == lastMessage && now - lastMessageAt < 30_000L) {
                lastMessageAt = now
                return
            }
            lastMessage = message
            lastMessageAt = now
            val dir = logDir(context)
            val date = dayStamp.format(Date(now))
            val file = File(dir, "mithaq-$date.log")
            file.appendText("${lineStamp.format(Date(now))}  $message\n")
            prune(dir)
        }
    }

    /** Existing logs, oldest first, limited to the retention window. */
    fun files(context: Context): List<File> {
        val dir = File(context.filesDir, "logs")
        val cutoff = cutoffDay()
        return dir.listFiles()
            .orEmpty()
            .filter { file ->
                file.isFile && file.name.startsWith("mithaq-") &&
                    file.name.endsWith(".log") &&
                    file.name.removePrefix("mithaq-").removeSuffix(".log") >= cutoff
            }
            .sortedBy { it.name }
    }

    private fun logDir(context: Context): File =
        File(context.filesDir, "logs").apply { mkdirs() }

    private fun cutoffDay(): String =
        LocalDate.now().minusDays(RETENTION_DAYS - 1).format(dayName)

    private fun prune(dir: File) {
        val today = LocalDate.now().format(dayName)
        if (today == lastPrunedDay) return
        lastPrunedDay = today
        val cutoff = cutoffDay()
        dir.listFiles()?.forEach { file ->
            if (!file.isFile || !file.name.startsWith("mithaq-") ||
                !file.name.endsWith(".log")
            ) {
                return@forEach
            }
            val date = file.name.removePrefix("mithaq-").removeSuffix(".log")
            if (date < cutoff) runCatching { file.delete() }
        }
    }
}
