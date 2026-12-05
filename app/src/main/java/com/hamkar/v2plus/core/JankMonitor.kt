package com.hamkar.v2plus.core

import android.view.Choreographer
import com.hamkar.v2plus.core.log.AppLog

/**
 * Frame-time monitor for graphical-freeze reports: logs (throttled)
 * when a frame takes over [JANK_THRESHOLD_MS], so a shared
 * diagnostic report shows when/where the UI froze instead of only
 * "it hangs". Summary counts are logged on stop.
 */
object JankMonitor {

    private const val JANK_THRESHOLD_MS = 48L
    private const val LOG_THROTTLE_MS = 5_000L

    // A perpetual frame callback keeps vsync (and the UI thread)
    // waking every frame for the whole session, preventing idle
    // refresh-rate drop and costing battery. Sample the first
    // minute after each resume — where startup/scroll jank shows —
    // then stop until the next resume.
    private const val MAX_RUN_MS = 60_000L

    private var running = false
    private var startedAtMs = 0L
    private var lastFrameNs = 0L
    private var lastLogMs = 0L
    private var frames = 0
    private var jankFrames = 0
    private var worstMs = 0L

    private val callback = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            if (!running) return
            if (lastFrameNs != 0L) {
                val frameMs = (frameTimeNanos - lastFrameNs) / 1_000_000L
                frames++
                if (frameMs > worstMs) worstMs = frameMs
                if (frameMs >= JANK_THRESHOLD_MS) {
                    jankFrames++
                    val nowMs = System.currentTimeMillis()
                    if (nowMs - lastLogMs >= LOG_THROTTLE_MS) {
                        lastLogMs = nowMs
                        AppLog.w(
                            "Jank",
                            "slow frame ${frameMs}ms " +
                                "(jank=$jankFrames/$frames worst=${worstMs}ms)"
                        )
                    }
                }
            }
            lastFrameNs = frameTimeNanos
            if (System.currentTimeMillis() - startedAtMs >= MAX_RUN_MS) {
                stop()
                return
            }
            Choreographer.getInstance().postFrameCallback(this)
        }
    }

    fun start() {
        if (running) return
        // Under Robolectric's paused looper a perpetual frame callback
        // never lets the main looper go idle (ActivityController.visible
        // spins forever); frame timing is meaningless there anyway.
        if (android.os.Build.FINGERPRINT?.contains("robolectric") == true) return
        running = true
        startedAtMs = System.currentTimeMillis()
        lastFrameNs = 0L
        frames = 0
        jankFrames = 0
        worstMs = 0L
        Choreographer.getInstance().postFrameCallback(callback)
    }

    fun stop() {
        if (!running) return
        running = false
        Choreographer.getInstance().removeFrameCallback(callback)
        if (frames > 0) {
            AppLog.i(
                "Jank",
                "frame summary: frames=$frames jank(>=${JANK_THRESHOLD_MS}ms)=$jankFrames " +
                    "worst=${worstMs}ms"
            )
        }
    }
}
