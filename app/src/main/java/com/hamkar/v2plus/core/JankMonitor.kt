package com.hamkar.v2plus.core

import android.view.Choreographer
import com.hamkar.v2plus.core.uilog.FrameStats
import com.hamkar.v2plus.core.uilog.UiLog

/**
 * Per-screen frame-time monitor (60 fps budget).
 *
 * Successor of the v1.2.4 jank logger. Frames are attributed to
 * the current screen/panel (set via [setScreen] on activity resume
 * and panel switches), aggregated by [FrameStats] against the
 * 16.7 ms vsync budget, and summarised — fps, p50/p90/p99, worst,
 * dropped/long/severe counts — into [UiLog] whenever a screen is
 * left or sampling stops, so the diagnostic report gains a real
 * FRAMES section. A single freeze over 250 ms is logged
 * immediately.
 *
 * Battery contract (kept from v1.2.4, audit G4): the Choreographer
 * callback is NOT perpetual. Sampling runs only while an activity
 * is in the foreground, and only for the first [MAX_RUN_MS] after
 * each resume / screen change — the windows where startup, panel
 * switches and scroll-start jank actually happen. Backgrounding
 * the app stops the callback immediately via [stop].
 */
object JankMonitor {

    private const val MAX_RUN_MS = 60_000L

    private var running = false
    private var windowStartedAtMs = 0L
    private var lastFrameNs = 0L

    private var currentScreen: String = "unknown"
    private var current: FrameStats = FrameStats(currentScreen)
    private val session: FrameStats = FrameStats("SESSION")

    private val callback = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            if (!running) return
            if (lastFrameNs != 0L) {
                val frameMs = (frameTimeNanos - lastFrameNs) / 1_000_000L
                val nowMs = System.currentTimeMillis()
                if (current.add(frameMs, nowMs)) {
                    UiLog.severeFrame(currentScreen, frameMs)
                }
                session.add(frameMs, nowMs)
            }
            lastFrameNs = frameTimeNanos
            if (System.currentTimeMillis() - windowStartedAtMs >= MAX_RUN_MS) {
                // Window over: flush and stop until the next
                // resume / screen change re-arms sampling.
                stop()
                return
            }
            Choreographer.getInstance().postFrameCallback(this)
        }
    }

    /** Attribute subsequent frames to [screen]; flushes the old screen. */
    fun setScreen(screen: String) {
        if (screen == currentScreen && running) return
        flushCurrent()
        currentScreen = screen
        current = FrameStats(screen)
        if (running) {
            // A screen change is exactly when jank matters:
            // re-arm a fresh sampling window.
            windowStartedAtMs = System.currentTimeMillis()
            lastFrameNs = 0L
        }
    }

    fun start() {
        if (running) return
        // Under Robolectric's paused looper a perpetual frame callback
        // never lets the main looper go idle; frame timing is
        // meaningless there anyway.
        if (android.os.Build.FINGERPRINT?.contains("robolectric") == true) return
        running = true
        windowStartedAtMs = System.currentTimeMillis()
        lastFrameNs = 0L
        Choreographer.getInstance().postFrameCallback(callback)
    }

    fun stop() {
        if (!running) return
        running = false
        Choreographer.getInstance().removeFrameCallback(callback)
        flushCurrent()
    }

    private fun flushCurrent() {
        if (current.frames > 0) {
            UiLog.frameSummary(current)
            current = FrameStats(currentScreen)
        }
    }

    /** Session-wide aggregate, for the report's FRAMES section. */
    fun sessionSummaryLine(): String = session.summaryLine()
}
