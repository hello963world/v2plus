package com.hamkar.v2plus.core

import android.content.Context
import android.os.Build
import android.util.Log
import com.hamkar.v2plus.core.log.AppLog
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Minimal crash diagnostics.
 *
 * Installs an uncaught-exception handler that appends the stack trace
 * (with device/app context) to `filesDir/crash.log` and then delegates
 * to the previous handler, so the process still dies exactly as it
 * would have — the only change is that the next launch (or a manual
 * pull of the file) can show *why*. Startup failures that are caught
 * and recovered from (e.g. the Go core failing to load) are recorded
 * through [record] as well.
 */
object CrashLog {

    private const val TAG = "V2PLUS-CrashLog"
    private const val FILE_NAME = "crash.log"
    private const val MAX_BYTES = 256 * 1024

    @Volatile
    private var logFile: File? = null

    fun install(context: Context) {
        logFile = File(context.filesDir, FILE_NAME)
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            AppLog.e(
                "Crash",
                "UNCAUGHT on thread ${thread.name} | ${contextLine()}",
                throwable,
            )
            AppLog.flush()
            record("uncaught on thread ${thread.name}", throwable)
            if (previous != null) {
                previous.uncaughtException(thread, throwable)
            } else {
                // No previous handler: preserve the default behavior.
                Log.e(TAG, "uncaught exception", throwable)
                android.os.Process.killProcess(android.os.Process.myPid())
            }
        }
    }

    /**
     * One-line state snapshot for a crash report: last screen, the
     * breadcrumb trail of recent taps, and the connection flags, so
     * a bare stack trace can be tied to what the user was doing.
     * Reads only volatile in-memory state; never throws.
     */
    fun contextLine(): String = try {
        "screen=${Breadcrumbs.currentScreen} " +
            "last=${Breadcrumbs.latest()} " +
            "trail=${Breadcrumbs.snapshot()} " +
            "connected=${AppState.isConnected} " +
            "connecting=${AppState.isConnecting} " +
            "blocking=${AppState.isKillSwitchBlocking} " +
            "updating=${AppState.isUpdating} " +
            "pinging=${AppState.isPinging} " +
            "coreAvailable=${AppState.coreAvailable} " +
            "selectedPos=${AppState.selectedPos} " +
            "configs=${AppState.configs.size} " +
            "dark=${AppState.isDarkMode}"
    } catch (e: Exception) {
        "unavailable"
    }

    /** Append one failure report; never throws. */
    fun record(what: String, throwable: Throwable) {
        AppLog.w("CrashLog", what, throwable)
        try {
            val file = logFile ?: return
            val trace = StringWriter().also { throwable.printStackTrace(PrintWriter(it)) }
            val stamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())
            val entry = buildString {
                append("==== ").append(stamp).append(' ').append(what).append('\n')
                append("context: ").append(contextLine()).append('\n')
                append("device: ").append(Build.MANUFACTURER).append(' ').append(Build.MODEL)
                append(" (").append(Build.DEVICE).append("), Android ")
                append(Build.VERSION.RELEASE).append(" / API ").append(Build.VERSION.SDK_INT)
                append(", abi ").append(Build.SUPPORTED_ABIS.joinToString(",")).append('\n')
                append(trace.toString()).append('\n')
            }
            if (file.exists() && file.length() > MAX_BYTES) {
                file.writeText(entry)
            } else {
                file.appendText(entry)
            }
        } catch (e: Exception) {
            Log.w(TAG, "could not write crash log", e)
        }
    }
}
