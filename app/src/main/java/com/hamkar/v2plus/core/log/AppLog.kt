package com.hamkar.v2plus.core.log

import android.content.Context
import android.os.Build
import android.util.Log
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList

enum class LogLevel(val letter: String, val priority: Int) {
    VERBOSE("V", Log.VERBOSE),
    DEBUG("D", Log.DEBUG),
    INFO("I", Log.INFO),
    WARN("W", Log.WARN),
    ERROR("E", Log.ERROR),
}

data class LogEntry(
    val timeMs: Long,
    val level: LogLevel,
    val tag: String,
    val thread: String,
    val message: String,
) {
    // Cached: the log viewer binds format() per row per scroll;
    // re-running SimpleDateFormat for the same entry is pure waste.
    @Transient
    private var formattedCache: String? = null

    fun format(): String {
        formattedCache?.let { return it }
        val stamp = STAMP_FORMAT.get()!!.format(Date(timeMs))
        return "$stamp ${level.letter}/$tag [$thread] $message"
            .also { formattedCache = it }
    }

    companion object {
        // ThreadLocal: format()/parse() run on every log line from
        // many threads (incl. the sing-box debug callback); a single
        // synchronized SimpleDateFormat serialized all of them.
        private val STAMP_FORMAT = object : ThreadLocal<SimpleDateFormat>() {
            override fun initialValue(): SimpleDateFormat =
                SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)
        }
        private val LINE_REGEX = Regex(
            """^(\d{4}-\d{2}-\d{2} \d{2}:\d{2}:\d{2}\.\d{3}) ([VDIWE])/(\S+) \[([^\]]*)] (.*)$"""
        )

        /** Parse a stored line back into an entry; null for stack-trace lines. */
        fun parse(line: String): LogEntry? {
            val m = LINE_REGEX.matchEntire(line) ?: return null
            val time = try {
                STAMP_FORMAT.get()!!.parse(m.groupValues[1])?.time ?: 0L
            } catch (e: Exception) {
                0L
            }
            val level = LogLevel.values().firstOrNull { it.letter == m.groupValues[2] }
                ?: LogLevel.INFO
            return LogEntry(time, level, m.groupValues[3], m.groupValues[4], m.groupValues[5])
        }
    }
}

/**
 * Advanced in-app logger.
 *
 * Leveled, millisecond-timestamped entries with tag + thread, kept in
 * a bounded in-memory ring buffer for the live viewer and appended to
 * rotating files under filesDir/logs (2 x 2 MiB) so the tail that
 * explains a crash survives process death and can be copied/shared
 * from the Logs screen. Every line is passed through [LogRedactor]
 * before storage, so tokens/UUIDs/passwords never reach disk, the
 * clipboard or a share sheet. Also mirrored to logcat.
 *
 * Thread-safe; never throws into callers.
 */
object AppLog {

    private const val RING_CAPACITY = 2000
    private const val RESTORE_LINES = 800

    private val lock = Any()
    private val ring = ArrayDeque<LogEntry>(RING_CAPACITY)
    private val listeners = CopyOnWriteArrayList<(LogEntry) -> Unit>()

    @Volatile
    private var store: LogFileStore? = null

    @Volatile
    private var initialized = false

    fun init(context: Context) {
        synchronized(lock) {
            if (initialized) return
            initialized = true
            val dir = File(context.filesDir, "logs")
            val s = LogFileStore(dir)
            s.open()
            store = s
        }
        // Restore the previous session's tail off the startup path:
        // reading + regex/date-parsing 800 lines on the main thread
        // in Application.onCreate delays first frame for a viewer
        // nobody has opened yet. Restored entries are older than
        // anything logged since, so they are prepended.
        Thread({
            try {
                val restored = store?.readTailLines(RESTORE_LINES)
                    ?.mapNotNull { LogEntry.parse(it) }
                    .orEmpty()
                if (restored.isNotEmpty()) {
                    synchronized(lock) {
                        val current = ring.toList()
                        ring.clear()
                        for (entry in restored) pushLocked(entry)
                        for (entry in current) pushLocked(entry)
                    }
                }
            } catch (e: Exception) {
                // ignore
            }
        }, "v2plus-log-restore").apply { isDaemon = true }.start()
        i(
            "AppLog",
            "session start: ${context.packageName} " +
                "Android ${Build.VERSION.RELEASE}/API ${Build.VERSION.SDK_INT} " +
                "${Build.MANUFACTURER} ${Build.MODEL} abi=${Build.SUPPORTED_ABIS.firstOrNull()}"
        )
    }

    fun v(tag: String, message: String) = log(LogLevel.VERBOSE, tag, message, null)
    fun d(tag: String, message: String) = log(LogLevel.DEBUG, tag, message, null)
    fun i(tag: String, message: String) = log(LogLevel.INFO, tag, message, null)
    fun w(tag: String, message: String, throwable: Throwable? = null) =
        log(LogLevel.WARN, tag, message, throwable)
    fun e(tag: String, message: String, throwable: Throwable? = null) =
        log(LogLevel.ERROR, tag, message, throwable)

    fun log(level: LogLevel, tag: String, message: String, throwable: Throwable? = null) {
        try {
            val full = if (throwable == null) {
                message
            } else {
                val trace = StringWriter().also { throwable.printStackTrace(PrintWriter(it)) }
                "$message\n$trace"
            }
            val entry = LogEntry(
                timeMs = System.currentTimeMillis(),
                level = level,
                tag = tag,
                thread = Thread.currentThread().name,
                message = LogRedactor.redact(full),
            )
            synchronized(lock) {
                pushLocked(entry)
                store?.append(entry.format())
                if (level.priority >= Log.WARN) store?.flush()
            }
            Log.println(level.priority, tag, entry.message)
            for (listener in listeners) {
                try {
                    listener(entry)
                } catch (e: Exception) {
                    // A broken viewer must not break logging.
                }
            }
        } catch (e: Exception) {
            // Logging must never crash the app.
        }
    }

    private fun pushLocked(entry: LogEntry) {
        if (ring.size >= RING_CAPACITY) ring.removeFirst()
        ring.addLast(entry)
    }

    fun snapshot(): List<LogEntry> = synchronized(lock) { ring.toList() }

    fun addListener(listener: (LogEntry) -> Unit) {
        listeners.add(listener)
    }

    fun removeListener(listener: (LogEntry) -> Unit) {
        listeners.remove(listener)
    }

    fun flush() {
        store?.flush()
    }

    fun clear() {
        synchronized(lock) {
            ring.clear()
            store?.clear()
        }
        i("AppLog", "logs cleared by user")
    }

    /** Everything stored on disk (both rotation files), redacted. */
    fun exportText(): String {
        val text = store?.readAll().orEmpty()
        // Lines were already redacted at write time (see log());
        // re-redacting the whole ~4 MiB text here held several
        // full-size copies in memory for zero benefit (audit C3).
        return if (text.isNotEmpty()) {
            text
        } else {
            snapshot().joinToString("\n") { it.format() }
        }
    }

    /** Most recent uncaught-crash block from the stored log, if any. */
    fun lastCrashText(): String? {
        // Bounded tail, not exportText(): reading + redacting both
        // rotation files whole (~4 MiB, 7 regex passes) just to find
        // the last crash block is wasteful; a crash worth reporting
        // is in the recent tail by definition.
        val text = store?.readTailLines(RESTORE_LINES)
            ?.joinToString("\n")
            ?.let { LogRedactor.redact(it) }
            ?: snapshot().joinToString("\n") { it.format() }
        val marker = "UNCAUGHT"
        val idx = text.lastIndexOf(marker)
        if (idx < 0) return null
        val start = text.lastIndexOf('\n', idx).let { if (it < 0) 0 else it + 1 }
        return text.substring(start).take(6000)
    }
}
