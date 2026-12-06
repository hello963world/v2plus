package com.hamkar.v2plus.ui

import com.hamkar.v2plus.R
import com.hamkar.v2plus.core.AppState
import com.hamkar.v2plus.core.SpeedTestMath
import com.hamkar.v2plus.core.SpeedTestResult
import com.hamkar.v2plus.core.SpeedTestRunner

/**
 * Drives the home connection test (the round layout_test disc
 * button + the tv_test_state text beside it) as a Cloudflare speed
 * test. Behaviour, matching the control's existing UX: it is inert
 * while disconnected (the text already reads "Not connected"), and
 * while connected a tap runs the test THROUGH the tunnel via the
 * local SOCKS upstream — so it measures the VPN path. A second
 * tap while running cancels.
 *
 * Text states:
 *  - idle:     "Test speed"
 *  - running:  "Measuring latency…" then "Download · 24.6 Mbps ·
 *              tap to stop" / "Upload · …"
 *  - done:     "↓ 42.3 Mbps · ↑ 11.8 Mbps · 96 ms"
 *  - failed:   "Speed test failed · tap to retry"
 *  - cancelled: back to idle (only while still connected)
 */
object SpeedTestController {

    @Volatile
    private var runner: SpeedTestRunner? = null

    @Volatile
    private var running = false

    fun onBarClicked() {
        if (running) {
            cancel()
            return
        }
        // Same gate as the old DCS bar: no tunnel, no test. The bar
        // text already explains ("Not connected").
        if (!AppState.isConnected) return
        start()
    }

    /** Stops a running test (tap-again, or the tunnel went away). */
    fun cancel() {
        runner?.cancel()
    }

    /**
     * Called from MainActivity.onVpnDisconnected: the tunnel the
     * test measures is gone, so cancel instead of reporting a
     * spurious failure over the "Not connected" text.
     */
    fun onDisconnected() {
        runner?.cancel()
    }

    private fun start() {
        val test = SpeedTestRunner(AppState.proxyAddr)
        runner = test
        running = true
        setBarText { it.getString(R.string.speed_test_latency) }
        Thread {
            test.run(object : SpeedTestRunner.Listener {
                override fun onProgress(phase: SpeedTestRunner.Phase, mbps: Double) {
                    setBarText { context ->
                        val label = context.getString(
                            if (phase == SpeedTestRunner.Phase.DOWNLOAD) {
                                R.string.speed_test_download
                            } else {
                                R.string.speed_test_upload
                            }
                        )
                        "$label · ${SpeedTestMath.formatMbps(mbps)} Mbps · " +
                            context.getString(R.string.speed_test_tap_stop)
                    }
                }

                override fun onComplete(result: SpeedTestResult) {
                    finish()
                    setBarText { SpeedTestMath.formatResultLine(result) }
                }

                override fun onFailed(reason: String) {
                    finish()
                    setBarText { it.getString(R.string.speed_test_failed) }
                }

                override fun onCancelled() {
                    finish()
                    // Only restore the idle label when the bar is
                    // still ours to write: after a disconnect the
                    // activity already showed "Not connected".
                    if (AppState.isConnected) {
                        setBarText { it.getString(R.string.speed_test_idle) }
                    }
                }
            })
        }.start()
    }

    private fun finish() {
        running = false
        runner = null
    }

    private fun setBarText(build: (android.content.Context) -> String) {
        SubscriptionFlows.runOnUi {
            val view = AppState.tvTestState ?: return@runOnUi
            // A late progress/result update must not resurrect test
            // text over the disconnected state.
            if (!AppState.isConnected && !running) return@runOnUi
            val text = build(view.context)
            view.text = text
            // The disc itself is the clickable element: give TalkBack
            // the same single label as the visible text instead of a
            // blob of child texts (audit F11).
            AppState.layoutTest?.contentDescription = text
        }
    }
}
