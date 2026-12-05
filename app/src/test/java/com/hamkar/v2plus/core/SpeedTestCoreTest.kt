package com.hamkar.v2plus.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Unit tests for the pure Cloudflare speed-test measurement core
 * (SpeedTest.kt): throughput math, live-rate estimator, the
 * progressive stage plan and result formatting. No network here —
 * the runner feeds the same functions byte counts and timestamps
 * recorded from synthetic transfers.
 */
class SpeedTestCoreTest {

    private val eps = 1e-9

    // -- SpeedTestMath.mbps ---------------------------------------------------

    @Test
    fun mbps_basicRates() {
        // 1 MB in 1 s = 8 Mbps.
        assertEquals(8.0, SpeedTestMath.mbps(1_000_000L, 1_000L), eps)
        // 12.5 MB in 1 s = 100 Mbps.
        assertEquals(100.0, SpeedTestMath.mbps(12_500_000L, 1_000L), eps)
        // 100 KB in 250 ms = 3.2 Mbps.
        assertEquals(3.2, SpeedTestMath.mbps(100_000L, 250L), eps)
    }

    @Test
    fun mbps_undefinedInputsAreZero() {
        assertEquals(0.0, SpeedTestMath.mbps(0L, 1_000L), eps)
        assertEquals(0.0, SpeedTestMath.mbps(1_000L, 0L), eps)
        assertEquals(0.0, SpeedTestMath.mbps(-5L, 1_000L), eps)
        assertEquals(0.0, SpeedTestMath.mbps(1_000L, -5L), eps)
    }

    @Test
    fun formatMbps_precision() {
        assertEquals("0", SpeedTestMath.formatMbps(0.0))
        assertEquals("0", SpeedTestMath.formatMbps(-3.0))
        assertEquals("8.2", SpeedTestMath.formatMbps(8.24))
        assertEquals("42.3", SpeedTestMath.formatMbps(42.34))
        assertEquals("99.9", SpeedTestMath.formatMbps(99.94))
        assertEquals("812", SpeedTestMath.formatMbps(812.4))
        assertEquals("100", SpeedTestMath.formatMbps(100.0))
    }

    // -- ThroughputEstimator ----------------------------------------------------

    @Test
    fun estimator_discardsSlowStartRamp() {
        val est = ThroughputEstimator(rampMs = 250L)
        est.add(0L, 0L)
        est.add(100L, 50_000L) // ramp: slow start
        est.add(250L, 200_000L) // first point at the ramp edge -> baseline
        est.add(1_250L, 1_200_000L)
        // Rate measured from the baseline: 1 MB over 1 s = 8 Mbps,
        // NOT the whole-window 1.2 MB / 1.25 s = 7.68 Mbps.
        assertEquals(8.0, est.currentMbps(), eps)
    }

    @Test
    fun estimator_shortTransferUsesWholeWindow() {
        val est = ThroughputEstimator(rampMs = 250L)
        est.add(0L, 0L)
        est.add(100L, 80_000L) // ends before the ramp window closes
        assertEquals(6.4, est.currentMbps(), eps)
    }

    @Test
    fun estimator_noPointsOrSinglePointIsZero() {
        val est = ThroughputEstimator()
        assertEquals(0.0, est.currentMbps(), eps)
        est.add(0L, 10_000L)
        assertEquals(0.0, est.currentMbps(), eps)
        est.reset()
        assertEquals(0.0, est.currentMbps(), eps)
    }

    @Test
    fun estimator_ignoresOutOfOrderPoints() {
        val est = ThroughputEstimator(rampMs = 0L)
        est.add(0L, 0L)
        est.add(1_000L, 1_000_000L)
        est.add(500L, 10L) // stale point must not corrupt the rate
        assertEquals(8.0, est.currentMbps(), eps)
    }

    // -- SpeedTestPlan ------------------------------------------------------------

    @Test
    fun plan_downloadEscalatesWhileStagesAreFast() {
        assertEquals(100_000L, SpeedTestPlan.nextDownloadSize(emptyList()))
        assertEquals(
            1_000_000L,
            SpeedTestPlan.nextDownloadSize(listOf(SpeedStage(100_000L, 120L))),
        )
        assertEquals(
            5_000_000L,
            SpeedTestPlan.nextDownloadSize(
                listOf(SpeedStage(100_000L, 120L), SpeedStage(1_000_000L, 300L)),
            ),
        )
    }

    @Test
    fun plan_stopsAfterASlowEnoughStage() {
        // A stage that took >= STAGE_TARGET_MS is a full measurement.
        assertNull(
            SpeedTestPlan.nextDownloadSize(
                listOf(SpeedStage(100_000L, SpeedTestPlan.STAGE_TARGET_MS)),
            ),
        )
        assertNull(
            SpeedTestPlan.nextUploadSize(listOf(SpeedStage(100_000L, 2_000L))),
        )
    }

    @Test
    fun plan_respectsTotalByteCaps() {
        // Download: 100K + 1M + 5M + 10M = 16.1 MB; the 25 MB stage
        // would take the total past the 30 MB cap, so the plan ends.
        val stages = listOf(
            SpeedStage(100_000L, 10L),
            SpeedStage(1_000_000L, 10L),
            SpeedStage(5_000_000L, 10L),
            SpeedStage(10_000_000L, 10L),
        )
        assertNull(SpeedTestPlan.nextDownloadSize(stages))
        // Upload plan exhausts its size list (100K + 1M + 4M = 5.1 MB
        // stays under the 5.5 MB cap, then there is nothing left).
        assertEquals(100_000L, SpeedTestPlan.nextUploadSize(emptyList()))
        assertEquals(
            1_000_000L,
            SpeedTestPlan.nextUploadSize(listOf(SpeedStage(100_000L, 10L))),
        )
        assertEquals(
            4_000_000L,
            SpeedTestPlan.nextUploadSize(
                listOf(SpeedStage(100_000L, 10L), SpeedStage(1_000_000L, 10L)),
            ),
        )
        assertNull(
            SpeedTestPlan.nextUploadSize(
                listOf(
                    SpeedStage(100_000L, 10L),
                    SpeedStage(1_000_000L, 10L),
                    SpeedStage(4_000_000L, 10L),
                ),
            ),
        )
    }

    @Test
    fun plan_aggregateDropsFirstStageWhenMultiple() {
        assertEquals(0.0, SpeedTestPlan.aggregateMbps(emptyList()), eps)
        // Single stage stands as-is: 100 KB in 100 ms = 8 Mbps.
        assertEquals(
            8.0,
            SpeedTestPlan.aggregateMbps(listOf(SpeedStage(100_000L, 100L))),
            eps,
        )
        // Two stages: the small slow-start stage is discarded, so
        // the result is the second stage alone (1 MB in 200 ms).
        assertEquals(
            40.0,
            SpeedTestPlan.aggregateMbps(
                listOf(SpeedStage(100_000L, 100L), SpeedStage(1_000_000L, 200L)),
            ),
            eps,
        )
        // Three stages: drop only the first; aggregate the rest
        // (6 MB over 600 ms = 80 Mbps).
        assertEquals(
            80.0,
            SpeedTestPlan.aggregateMbps(
                listOf(
                    SpeedStage(100_000L, 900L),
                    SpeedStage(1_000_000L, 100L),
                    SpeedStage(5_000_000L, 500L),
                ),
            ),
            eps,
        )
    }

    // -- Result line ---------------------------------------------------------------

    @Test
    fun formatResultLine_fullAndPartial() {
        assertEquals(
            "↓ 42.3 Mbps · ↑ 11.8 Mbps · 96 ms",
            SpeedTestMath.formatResultLine(
                SpeedTestResult(
                    latencyMs = 96L,
                    downloadMbps = 42.34,
                    uploadMbps = 11.82,
                    downloadBytes = 6_000_000L,
                    uploadBytes = 1_000_000L,
                ),
            ),
        )
        // No upload measured and latency failed: both segments omitted.
        assertEquals(
            "↓ 8.0 Mbps",
            SpeedTestMath.formatResultLine(
                SpeedTestResult(
                    latencyMs = -1L,
                    downloadMbps = 8.0,
                    uploadMbps = 0.0,
                    downloadBytes = 100_000L,
                    uploadBytes = 0L,
                ),
            ),
        )
        // Latency caps at 999+ like the rest of the app.
        assertEquals(
            "↓ 8.0 Mbps · 999+ ms",
            SpeedTestMath.formatResultLine(
                SpeedTestResult(
                    latencyMs = 1_500L,
                    downloadMbps = 8.0,
                    uploadMbps = 0.0,
                    downloadBytes = 100_000L,
                    uploadBytes = 0L,
                ),
            ),
        )
    }
}
