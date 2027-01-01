package com.makoa.browser.crash

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.os.Process
import kotlin.system.exitProcess

/**
 * Installs the uncaught-exception handler. Must be the first thing
 * the Application does, before Tor/Gecko/UI initialization, so early
 * startup crashes are captured too.
 */
object CrashHandler {

    const val EXTRA_REPORT = "com.makoa.browser.extra.CRASH_REPORT"
    private const val MAX_REPORT_EXTRA_CHARS = 8_000

    @Volatile
    private var installed = false

    fun install(context: Context) {
        if (installed) return
        installed = true
        val appContext = context.applicationContext
        val previous = Thread.getDefaultUncaughtExceptionHandler()

        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            try {
                val report = CrashLog.buildReport(appContext, thread, throwable)
                CrashLog.write(appContext, report)
                if (!isCrashProcess(appContext)) {
                    launchCrashScreen(appContext, report)
                }
            } catch (_: Throwable) {
                // Never let the crash path throw.
            }
            // Hand off to the platform handler when there is one so
            // the process still dies the normal way; otherwise exit.
            if (previous != null) {
                previous.uncaughtException(thread, throwable)
            } else {
                Process.killProcess(Process.myPid())
                exitProcess(1)
            }
        }
    }

    private fun launchCrashScreen(context: Context, report: String) {
        val intent = Intent(context, CrashActivity::class.java).apply {
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_CLEAR_TASK or
                    Intent.FLAG_ACTIVITY_NO_ANIMATION,
            )
            putExtra(EXTRA_REPORT, report.take(MAX_REPORT_EXTRA_CHARS))
        }
        context.startActivity(intent)
    }

    private fun isCrashProcess(context: Context): Boolean {
        return try {
            val manager = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
            val pid = Process.myPid()
            val name = manager.runningAppProcesses
                ?.firstOrNull { it.pid == pid }
                ?.processName
            name?.endsWith(":crash") == true
        } catch (_: Throwable) {
            false
        }
    }
}
