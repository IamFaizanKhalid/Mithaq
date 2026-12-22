package com.iamfaizankhalid.mithaq

import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.content.FileProvider
import com.iamfaizankhalid.mithaq.core.logging.AppLogStore
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Bundles the seven-day engine logs into one text file and opens Share. */
internal object AppLogSharing {
    fun share(context: Context) {
        val file = buildShareFile(context)
        val uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.files",
            file,
        )
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, "Mithaq app logs")
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val chooser = Intent.createChooser(send, "Share app logs").apply {
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(chooser)
    }

    private fun buildShareFile(context: Context): File {
        val dir = File(context.cacheDir, "shared-logs").apply { mkdirs() }
        dir.listFiles()?.forEach { runCatching { it.delete() } }
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
        val out = File(dir, "mithaq-logs-$stamp.txt")
        out.bufferedWriter().use { writer ->
            writer.appendLine("Mithaq app logs")
            writer.appendLine("App: ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
            writer.appendLine("Device: ${Build.MANUFACTURER} ${Build.MODEL}")
            writer.appendLine("Android: ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT})")
            writer.appendLine(
                "Exported: " + SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date()),
            )
            writer.appendLine()
            val files = AppLogStore.files(context)
            if (files.isEmpty()) {
                writer.appendLine("(No logs recorded yet)")
            } else {
                files.forEach { file ->
                    writer.appendLine("===== ${file.name} =====")
                    runCatching { writer.write(file.readText()) }
                    writer.appendLine()
                }
            }
        }
        return out
    }
}
