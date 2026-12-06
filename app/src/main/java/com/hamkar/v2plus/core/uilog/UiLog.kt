package com.hamkar.v2plus.core.uilog

import com.hamkar.v2plus.core.Breadcrumbs
import com.hamkar.v2plus.core.log.AppLog
import com.hamkar.v2plus.core.log.LogRedactor

/**
 * Runtime store for the advanced UI logging system.
 *
 * Every entry also goes through [AppLog] (so it lands in the
 * rotating files and the live Logs viewer, redacted as always),
 * and a bounded in-memory copy is kept per category so
 * [com.hamkar.v2plus.core.log.DiagnosticReport] can emit compact
 * ACTIONS / FRAMES / UI_ANOMALIES / LAST_CRASH sections without
 * re-scanning the whole log.
 *
 * Nothing here ever throws into callers: a logging failure must
 * never become a UI failure.
 */
object UiLog {

    const val TAG_ACTION = "Action"
    const val TAG_FRAMES = "Frames"
    const val TAG_ANOMALY = "UiAudit"

    private const val MAX_ACTIONS = 300
    private const val MAX_FRAME_SUMMARIES = 60
    private const val MAX_ANOMALIES = 200

    /** Report sections show only the tail of each ring. */
    private const val REPORT_ACTIONS = 50
    private const val REPORT_ANOMALIES = 50

    private val actions = BoundedRing<String>(MAX_ACTIONS)
    private val frameSummaries = BoundedRing<String>(MAX_FRAME_SUMMARIES)
    private val anomalies = BoundedRing<String>(MAX_ANOMALIES)
    private val dedup = AnomalyDedup()

    @Volatile
    var currentScreen: String = "unknown"
        private set

    @Volatile
    private var lastCrash: CrashRecord? = null

    // Session identity (audit G6): a short id minted once per
    // process plus a monotonic elapsed clock, so a reader can
    // reconstruct one session's timeline across the new channels
    // even after wall-clock changes or process restarts.
    @Volatile
    var sessionId: String = "s-unknown"
        private set

    @Volatile
    private var sessionStartElapsedMs: Long = 0L

    fun init() {
        try {
            sessionStartElapsedMs = android.os.SystemClock.elapsedRealtime()
            sessionId = "s-" + java.lang.Long.toString(
                System.currentTimeMillis(), 36
            ).takeLast(6)
            AppLog.i(TAG_ACTION, "session=$sessionId start")
        } catch (e: Exception) {
            // ignore
        }
    }

    /** "+12.3s" since session start, for prefixing new-channel lines. */
    fun elapsedTag(): String {
        val elapsed = android.os.SystemClock.elapsedRealtime() - sessionStartElapsedMs
        return "[$sessionId +${elapsed / 1000}.${(elapsed % 1000) / 100}s]"
    }

    /** A user act or lifecycle event: `kind` + free-form `detail`. */
    fun action(kind: String, detail: String) {
        try {
            val line = "${elapsedTag()} $kind $detail".trim()
            actions.push(line)
            Breadcrumbs.record(kind)
            AppLog.i(TAG_ACTION, LogRedactor.redact(line))
        } catch (e: Exception) {
            // Never throw into a click/lifecycle handler.
        }
    }

    fun recentActions(limit: Int = REPORT_ACTIONS): List<String> =
        actions.snapshot().takeLast(limit)

    /** Called when a screen/panel becomes the foreground one. */
    fun enterScreen(screen: String) {
        try {
            currentScreen = screen
            dedup.reset()
        } catch (e: Exception) {
            // ignore
        }
    }

    fun frameSummary(stats: FrameStats) {
        try {
            val line = "${elapsedTag()} ${stats.summaryLine()}"
            frameSummaries.push(line)
            AppLog.i(TAG_FRAMES, line)
        } catch (e: Exception) {
            // ignore
        }
    }

    /** Immediate entry for a single severe freeze (>250 ms). */
    fun severeFrame(screen: String, frameMs: Long) {
        try {
            AppLog.w(TAG_FRAMES, "${elapsedTag()} FREEZE ${frameMs}ms screen=$screen")
        } catch (e: Exception) {
            // ignore
        }
    }

    fun anomaly(anomaly: UiAnomaly) {
        try {
            if (!dedup.shouldLog(anomaly.key())) return
            val line = "${elapsedTag()} ${anomaly.line()}"
            anomalies.push(line)
            AppLog.w(TAG_ANOMALY, line)
        } catch (e: Exception) {
            // ignore
        }
    }

    fun setLastCrash(record: CrashRecord) {
        lastCrash = record
    }

    fun lastCrash(): CrashRecord? = lastCrash

    // ---- Diagnostic report sections (bounded, redacted) ----

    fun actionsSection(): String {
        val lines = recentActions(REPORT_ACTIONS)
        return if (lines.isEmpty()) "(none recorded)\n"
        else lines.joinToString("\n") { LogRedactor.redact(it) } + "\n"
    }

    fun framesSection(): String {
        val lines = frameSummaries.snapshot()
        return if (lines.isEmpty()) "(none recorded)\n"
        else lines.joinToString("\n") + "\n"
    }

    fun anomaliesSection(): String {
        val lines = anomalies.snapshot().takeLast(REPORT_ANOMALIES)
        return if (lines.isEmpty()) "(none recorded)\n"
        else lines.joinToString("\n") { LogRedactor.redact(it) } + "\n"
    }

    fun crashSection(): String {
        val record = lastCrash ?: return "(none recorded)\n"
        val sb = StringBuilder()
        sb.append(record.headline()).append('\n')
        sb.append("actions before crash:\n")
        for (action in record.actions) sb.append("  ").append(action).append('\n')
        sb.append("stack:\n").append(record.stack).append('\n')
        return LogRedactor.redact(sb.toString())
    }
}
