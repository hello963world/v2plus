package com.hamkar.v2plus.core

import com.hamkar.v2plus.core.ConnectSoundPolicy.Sound
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The soft bass vibration patterns (owner order Dec 6, 2026):
 * three definitions that are pairwise distinct in rhythm, every
 * amplitude capped low, and a 1:1 mapping from the status sounds
 * so the felt alert always matches the heard one.
 */
class ConnectHapticsTest {

    private fun onSegments(p: ConnectHapticPatterns.Pattern): List<Pair<Long, Int>> =
        p.timings.indices
            .filter { p.amplitudes[it] > 0 }
            .map { p.timings[it] to p.amplitudes[it] }

    @Test
    fun patterns_arePairwiseDistinct() {
        val all = listOf(
            ConnectHapticPatterns.CONNECTED,
            ConnectHapticPatterns.DISCONNECTED,
            ConnectHapticPatterns.FAILED,
        )
        for (i in all.indices) {
            for (j in i + 1 until all.size) {
                assertFalse(
                    "patterns $i and $j must differ in rhythm or strength",
                    all[i].timings.contentEquals(all[j].timings) &&
                        all[i].amplitudes.contentEquals(all[j].amplitudes),
                )
            }
        }
    }

    @Test
    fun amplitudes_cappedLow_offSegmentsSilent() {
        for (p in listOf(
            ConnectHapticPatterns.CONNECTED,
            ConnectHapticPatterns.DISCONNECTED,
            ConnectHapticPatterns.FAILED,
        )) {
            assertEquals("timings/amplitudes stay parallel",
                p.timings.size, p.amplitudes.size)
            assertEquals("no leading delay", 0L, p.timings[0])
            for (i in p.amplitudes.indices) {
                assertTrue("amplitude ${p.amplitudes[i]} above the soft cap",
                    p.amplitudes[i] in 0..ConnectHapticPatterns.MAX_AMPLITUDE)
                if (p.amplitudes[i] == 0) {
                    assertTrue("off-segment index must be even (alternating waveform)",
                        i % 2 == 0)
                } else {
                    assertTrue("on-segment must have a real duration",
                        p.timings[i] > 0)
                }
            }
        }
        assertTrue("the cap itself stays soft (<= 40% of full scale)",
            ConnectHapticPatterns.MAX_AMPLITUDE <= 102)
    }

    @Test
    fun connected_isOneLongThump_longerThanAnyOtherSegment() {
        val connected = onSegments(ConnectHapticPatterns.CONNECTED)
        assertEquals("connect is a single pulse", 1, connected.size)
        val longestOther = listOf(
            ConnectHapticPatterns.DISCONNECTED,
            ConnectHapticPatterns.FAILED,
        ).flatMap { onSegments(it) }.maxOf { it.first }
        assertTrue("connect thump (${connected[0].first} ms) outlasts any other pulse ($longestOther ms)",
            connected[0].first > longestOther)
    }

    @Test
    fun disconnected_isTwoSoftPulses_failedIsThree() {
        assertEquals(2, onSegments(ConnectHapticPatterns.DISCONNECTED).size)
        assertEquals(3, onSegments(ConnectHapticPatterns.FAILED).size)
        val disconnectPeak = onSegments(ConnectHapticPatterns.DISCONNECTED).maxOf { it.second }
        val connectedPeak = onSegments(ConnectHapticPatterns.CONNECTED).maxOf { it.second }
        assertTrue("disconnect is fainter than the connect thump",
            disconnectPeak < connectedPeak)
    }

    @Test
    fun forSound_mapsEachSoundToItsOwnPattern() {
        assertSame(ConnectHapticPatterns.CONNECTED,
            ConnectHapticPatterns.forSound(Sound.CONNECTED))
        assertSame(ConnectHapticPatterns.DISCONNECTED,
            ConnectHapticPatterns.forSound(Sound.DISCONNECTED))
        assertSame(ConnectHapticPatterns.FAILED,
            ConnectHapticPatterns.forSound(Sound.FAILED))
    }
}
