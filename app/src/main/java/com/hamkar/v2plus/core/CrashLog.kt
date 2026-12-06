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
            // Structured record alongside the human-readable one:
            // thread, screen, the last ~50 user actions and the
            // stack, in a form the next launch can parse back and
            // the diagnostic report can quote verbatim.
            val record = com.hamkar.v2plus.core.uilog.CrashRecord(
                timeMs = System.currentTimeMillis(),
                thread = Thread.currentThread().name,
                screen = Breadcrumbs.currentScreen,
                exception = "$what: ${throwable.javaClass.simpleName}: ${throwable.message}",
                stack = trace.toString(),
                actions = com.hamkar.v2plus.core.uilog.UiLog.recentActions(50),
            )
            val full = entry + record.serialize() + "\n"
            if (file.exists() && file.length() > MAX_BYTES) {
                file.writeText(full)
            } else {
                file.appendText(full)
            }
            com.hamkar.v2plus.core.uilog.UiLog.setLastCrash(record)
        } catch (e: Exception) {
            Log.w(TAG, "could not write crash log", e)
        }
    }

    /**
     * The last crash block from crash.log itself (audit G5: this
     * file used to be write-only; the report instead searched the
     * AppLog tail for "UNCAUGHT" and could miss it). Bounded: only
     * the file tail is read and the block is capped.
     */
    fun readLastCrashBlock(maxChars: Int = 6000): String? {
        return try {
            val file = logFile ?: return null
            if (!file.exists() || file.length() == 0L) return null
            val tailBytes = 64 * 1024
            val text = file.inputStream().use { input ->
                val skip = (file.length() - tailBytes).coerceAtLeast(0)
                input.skip(skip)
                input.readBytes().toString(Charsets.UTF_8)
            }
            val structured = com.hamkar.v2plus.core.uilog.CrashRecord.lastIn(text)
            if (structured != null) {
                val sb = StringBuilder()
                sb.append(structured.headline()).append('\n')
                sb.append("actions before crash:\n")
                for (a in structured.actions) sb.append("  ").append(a).append('\n')
                sb.append("stack:\n").append(structured.stack)
                return sb.toString().take(maxChars)
            }
            // Legacy human-readable block: from the last "==== ".
            val idx = text.lastIndexOf("\n==== ")
            val block = if (idx >= 0) text.substring(idx + 1) else text
            block.take(maxChars).ifBlank { null }
        } catch (e: Exception) {
            null
        }
    }

    /**
     * Next-launch surfacing: if crash.log grew since the last
     * launch that reported it, load the last crash into [UiLog]
     * and log a headline line, so the crash is visible in this
     * session's log and report even if nobody opens crash.log.
     * A length marker file keeps this to once per crash.
     */
    fun surfacePreviousCrashIfNew() {
        try {
            val file = logFile ?: return
            if (!file.exists() || file.length() == 0L) return
            val marker = File(file.parentFile, "crash.reported")
            val reported = if (marker.exists()) {
                marker.readText().trim().toLongOrNull() ?: 0L
            } else 0L
            if (file.length() == reported) return
            val block = readLastCrashBlock() ?: return
            val parsed = com.hamkar.v2plus.core.uilog.CrashRecord.lastIn(
                file.inputStream().use { it.readBytes().toString(Charsets.UTF_8) }
            )
            if (parsed != null) {
                com.hamkar.v2plus.core.uilog.UiLog.setLastCrash(parsed)
                AppLog.w("Crash", "previous session crash: ${parsed.headline()}")
            } else {
                AppLog.w("Crash", "previous session crash recorded:\n$block")
            }
            marker.writeText(file.length().toString())
        } catch (e: Exception) {
            // Never break startup over crash bookkeeping.
        }
    }
}
