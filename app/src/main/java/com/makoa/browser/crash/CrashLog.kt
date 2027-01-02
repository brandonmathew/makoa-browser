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

    // Dedupe: identical consecutive lines within 60s are logged
    // once (device log had ~10 min of repeated Tor-paused lines
    // drowning the sequence that mattered).
    private var lastLineKey: String? = null
    private var lastLineAtMs = 0L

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
            // Redact here too, not only in callers: a future
            // caller must not be able to write raw URLs to disk.
            val safe = Redactor.redact(report)
            val dir = logDir(context)
            val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
            val file = File(dir, "crash-$stamp.txt")
            file.writeText(safe)

            val main = File(dir, MAIN_LOG)
            main.appendText(safe)
            main.appendText("\n---\n")
            trimIfNeeded(main)
            pruneCrashFiles(dir)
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
        synchronized(this) {
            val key = "$tag|$message"
            val now = System.currentTimeMillis()
            if (key == lastLineKey && now - lastLineAtMs < 60_000) {
                return
            }
            lastLineKey = key
            lastLineAtMs = now
        }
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

    /** Redacted rolling log text for copy/share from Diagnostics. */
    fun readMainLog(context: Context): String = try {
        val main = File(logDir(context), MAIN_LOG)
        if (main.exists()) Redactor.redact(main.readText()) else ""
    } catch (_: Throwable) {
        ""
    }

    /** Total bytes of crash/log files in the log directory. */
    fun logBytes(context: Context): Long = try {
        logDir(context).listFiles()
            ?.filter { it.isFile && it.name.endsWith(".txt") }
            ?.sumOf { it.length() } ?: 0L
    } catch (_: Throwable) {
        0L
    }

    /**
     * Most recent crash file name + date, or null. Name/date only:
     * diagnostics never surfaces report contents in the UI list.
     */
    fun lastCrashSummary(context: Context): String? = try {
        val latest = logDir(context).listFiles()
            ?.filter { it.isFile && it.name.startsWith("crash-") }
            ?.maxByOrNull { it.lastModified() }
        latest?.let {
            val date = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US)
                .format(Date(it.lastModified()))
            "${it.name} · $date"
        }
    } catch (_: Throwable) {
        null
    }

    /** Deletes rolling + per-crash logs. Returns files deleted. */
    fun clearLogs(context: Context): Int = try {
        logDir(context).listFiles()
            ?.filter {
                it.isFile && (it.name == MAIN_LOG ||
                    it.name.startsWith("crash-"))
            }
            ?.count { it.delete() } ?: 0
    } catch (_: Throwable) {
        0
    }

    /** Keep the newest 10 per-crash files; unbounded before. */
    private fun pruneCrashFiles(dir: File) {
        try {
            val crashes = dir.listFiles()
                ?.filter { it.isFile && it.name.startsWith("crash-") }
                ?.sortedByDescending { it.lastModified() }
                ?: return
            crashes.drop(10).forEach { it.delete() }
        } catch (_: Throwable) {
            // Best effort only.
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
