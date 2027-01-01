package com.makoa.browser.crash

import android.content.Context
import android.os.Build
import com.makoa.browser.BuildConfig
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Writes redacted crash/error reports to the app's external files dir
 * (Android/data/com.makoa.browser/files/), falling back to internal
 * storage when external storage is unavailable.
 */
object CrashLog {

    private const val MAX_LOG_BYTES = 512 * 1024
    private const val MAIN_LOG = "crashlog.txt"

    fun logDir(context: Context): File {
        val external = context.getExternalFilesDir(null)
        val dir = external ?: context.filesDir
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    /** Builds the full redacted report text for [throwable]. */
    fun buildReport(context: Context, thread: Thread, throwable: Throwable): String {
        val timestamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss Z", Locale.US).format(Date())
        val raw = buildString {
            appendLine("Makoa Browser crash report")
            appendLine("Time: $timestamp")
            appendLine("App: ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
            appendLine("Android: ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
            appendLine("Device: ${Build.MANUFACTURER} ${Build.MODEL}")
            appendLine("Thread: ${thread.name}")
            appendLine()
            appendLine(throwable.stackTraceToString())
        }
        return Redactor.redact(raw)
    }

    /**
     * Persists [report] as a timestamped file and appends it to the
     * rolling main log. Returns the timestamped file, or null on
     * failure (logging must never crash the crash path).
     */
    fun write(context: Context, report: String): File? {
        return try {
            val dir = logDir(context)
            val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
            val file = File(dir, "crash-$stamp.txt")
            file.writeText(report)

            val main = File(dir, MAIN_LOG)
            main.appendText(report)
            main.appendText("\n---\n")
            trimIfNeeded(main)
            file
        } catch (_: Throwable) {
            null
        }
    }

    /**
     * Appends a redacted one-line error (download/Tor/scraper
     * failures) to the rolling log. Callers pass messages without
     * URLs; Redactor strips any that slip through.
     */
    fun logError(context: Context, tag: String, message: String) {
        try {
            val stamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss Z", Locale.US)
                .format(Date())
            val line = Redactor.redact("[$stamp] [$tag] $message")
            val main = File(logDir(context), MAIN_LOG)
            main.appendText(line)
            main.appendText("\n")
            trimIfNeeded(main)
        } catch (_: Throwable) {
            // Logging must never crash the caller.
        }
    }

    private fun trimIfNeeded(file: File) {
        try {
            if (file.length() <= MAX_LOG_BYTES) return
            val text = file.readText()
            val keepFrom = text.length - MAX_LOG_BYTES / 2
            file.writeText("[older log entries trimmed]\n" + text.substring(keepFrom))
        } catch (_: Throwable) {
            // Best effort only.
        }
    }
}
