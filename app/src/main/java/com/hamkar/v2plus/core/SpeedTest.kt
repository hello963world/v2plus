package com.hamkar.v2plus.core

import java.util.Locale

/**
 * Pure measurement core for the Cloudflare speed test
 * (speed.cloudflare.com/__down + /__up, the backend of
 * speed.cloudflare.com). No Android or network code lives here:
 * [SpeedTestRunner] feeds it byte counts and timestamps, and the
 * math below turns them into the numbers the UI shows. Everything
 * in this file is unit-tested on the JVM (SpeedTestCoreTest).
 *
 * Rates are decimal megabits per second (bytes * 8 / seconds / 1e6),
 * the unit speed.cloudflare.com itself reports.
 */
object SpeedTestMath {

    /** Throughput of [bytes] transferred over [elapsedMs]; 0 when undefined. */
    fun mbps(bytes: Long, elapsedMs: Long): Double {
        if (bytes <= 0 || elapsedMs <= 0) return 0.0
        return bytes * 8.0 / (elapsedMs / 1000.0) / 1_000_000.0
    }

    /** "8.2" below 100 Mbps, "812" at/above it; "0" for no measurement. */
    fun formatMbps(value: Double): String = when {
        value <= 0.0 -> "0"
        value < 100.0 -> String.format(Locale.US, "%.1f", value)
        else -> String.format(Locale.US, "%.0f", value)
    }

    /**
     * One-line result for the home test bar, e.g.
     * "↓ 42.3 Mbps · ↑ 11.8 Mbps · 96 ms". The upload segment is
     * omitted when the upload could not be measured, the latency
     * segment when the latency probe failed; latency is capped at
     * 999+ ms like the rest of the app.
     */
    fun formatResultLine(result: SpeedTestResult): String {
        val sb = StringBuilder()
        sb.append("↓ ").append(formatMbps(result.downloadMbps)).append(" Mbps")
        if (result.uploadMbps > 0.0) {
            sb.append(" · ↑ ").append(formatMbps(result.uploadMbps)).append(" Mbps")
        }
        if (result.latencyMs >= 0) {
            val ms = if (result.latencyMs > 999) "999+" else result.latencyMs.toString()
            sb.append(" · ").append(ms).append(" ms")
        }
        return sb.toString()
    }
}

/** One completed (or partially completed) transfer stage. */
data class SpeedStage(val bytes: Long, val durationMs: Long)

/**
 * Live-rate estimator over a running transfer. Feed it
 * (elapsedMs, cumulativeBytes) points; [currentMbps] measures the
 * rate between the first point at/after the ramp window and the
 * latest point, so the slow start (TCP/TLS ramp, first RTT) does
 * not drag the displayed rate down. Transfers shorter than the
 * ramp fall back to the whole-window rate.
 */
class ThroughputEstimator(private val rampMs: Long = DEFAULT_RAMP_MS) {

    private var startMs = -1L
    private var baseMs = -1L
    private var baseBytes = 0L
    private var lastMs = -1L
    private var lastBytes = 0L

    fun reset() {
        startMs = -1L
        baseMs = -1L
        baseBytes = 0L
        lastMs = -1L
        lastBytes = 0L
    }

    fun add(elapsedMs: Long, cumulativeBytes: Long) {
        if (startMs < 0L) {
            startMs = elapsedMs
            baseMs = elapsedMs
            baseBytes = cumulativeBytes
        }
        if (elapsedMs < lastMs) return // out-of-order point; ignore
        lastMs = elapsedMs
        lastBytes = cumulativeBytes
        if (baseMs - startMs < rampMs && elapsedMs - startMs >= rampMs) {
            // First point past the ramp becomes the new baseline.
            baseMs = elapsedMs
            baseBytes = cumulativeBytes
        }
    }

    fun currentMbps(): Double {
        if (startMs < 0L || lastMs <= baseMs) return 0.0
        return SpeedTestMath.mbps(lastBytes - baseBytes, lastMs - baseMs)
    }

    companion object {
        const val DEFAULT_RAMP_MS = 250L
    }
}

/**
 * Progressive stage plan, mirroring how speed.cloudflare.com
 * escalates payload sizes: start small (fast feedback, cheap on
 * slow links) and grow while stages finish quickly. A stage that
 * takes at least [STAGE_TARGET_MS] already carries enough bytes
 * for a stable estimate, so escalation stops there; hard byte caps
 * bound the total data a single test can consume.
 */
object SpeedTestPlan {

    val DOWNLOAD_SIZES_BYTES: List<Long> =
        listOf(100_000L, 1_000_000L, 5_000_000L, 10_000_000L, 25_000_000L)
    val UPLOAD_SIZES_BYTES: List<Long> =
        listOf(100_000L, 1_000_000L, 4_000_000L)

    /** Worst case one test downloads ~16 MB (the 25 MB stage only runs under the cap when earlier stages were tiny and fast, and the cap check below still applies). */
    const val MAX_DOWNLOAD_TOTAL_BYTES = 30_000_000L
    const val MAX_UPLOAD_TOTAL_BYTES = 5_500_000L

    /** A stage at least this long is a trustworthy measurement on its own. */
    const val STAGE_TARGET_MS = 1_200L

    fun nextDownloadSize(completed: List<SpeedStage>): Long? =
        nextSize(DOWNLOAD_SIZES_BYTES, MAX_DOWNLOAD_TOTAL_BYTES, completed)

    fun nextUploadSize(completed: List<SpeedStage>): Long? =
        nextSize(UPLOAD_SIZES_BYTES, MAX_UPLOAD_TOTAL_BYTES, completed)

    private fun nextSize(
        sizes: List<Long>,
        capBytes: Long,
        completed: List<SpeedStage>,
    ): Long? {
        val index = completed.size
        if (index >= sizes.size) return null
        val last = completed.lastOrNull() ?: return sizes[0]
        if (last.durationMs >= STAGE_TARGET_MS) return null
        val next = sizes[index]
        if (completed.sumOf { it.bytes } + next > capBytes) return null
        return next
    }

    /**
     * Final rate from the completed stages. The first stage is the
     * smallest and the most slow-start-dominated, so with two or
     * more stages it is discarded and the rest are aggregated
     * (total bytes / total time); a single stage stands as-is.
     */
    fun aggregateMbps(stages: List<SpeedStage>): Double {
        if (stages.isEmpty()) return 0.0
        val used = if (stages.size >= 2) stages.drop(1) else stages
        return SpeedTestMath.mbps(
            used.sumOf { it.bytes },
            used.sumOf { it.durationMs },
        )
    }
}

/** Immutable outcome of one full speed-test run. */
data class SpeedTestResult(
    /** DCS latency through the tunnel in ms, or -1 when the probe failed. */
    val latencyMs: Long,
    val downloadMbps: Double,
    /** 0.0 when the upload could not be measured (never fails the test). */
    val uploadMbps: Double,
    val downloadBytes: Long,
    val uploadBytes: Long,
)
