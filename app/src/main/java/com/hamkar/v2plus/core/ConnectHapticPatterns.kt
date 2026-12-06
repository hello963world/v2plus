package com.hamkar.v2plus.core

/**
 * Soft bass vibration patterns that accompany the status sounds
 * (owner order, Dec 6, 2026), kept free of Android types so the
 * definitions are unit-testable on the JVM (playback lives in
 * [ConnectHaptics]).
 *
 * Waveform semantics (VibrationEffect.createWaveform): timings[i]
 * is the duration of segment i in milliseconds and amplitudes[i]
 * its strength, 0 = off, 255 = maximum. Segment 0 is the leading
 * delay and is 0 everywhere, so each pattern starts the instant
 * its transition fires.
 *
 * All amplitudes stay at or below [MAX_AMPLITUDE] (~38% of full
 * scale): these are felt, not heard — a low thump in the hand or
 * through a table, never a buzz-saw rattle.
 *
 *  - CONNECTED: one long low pulse (220 ms @ 88) — a single bass
 *    thump, the "weight" of the tunnel landing.
 *  - DISCONNECTED: two short, fainter pulses (60 ms @ 64, 70 ms
 *    gap, 60 ms @ 64) — a soft double-tap "release", clearly
 *    lighter and shorter than the connect thump.
 *  - FAILED: three short pulses (50 ms @ 80, 60 ms gaps) — a
 *    distinct triple rhythm, still capped soft, that reads as
 *    "something needs attention" without alarming.
 */
object ConnectHapticPatterns {

    /** Hard cap for every on-segment amplitude in every pattern. */
    const val MAX_AMPLITUDE = 96

    class Pattern(val timings: LongArray, val amplitudes: IntArray)

    val CONNECTED = Pattern(
        timings = longArrayOf(0, 220),
        amplitudes = intArrayOf(0, 88),
    )

    val DISCONNECTED = Pattern(
        timings = longArrayOf(0, 60, 70, 60),
        amplitudes = intArrayOf(0, 64, 0, 64),
    )

    val FAILED = Pattern(
        timings = longArrayOf(0, 50, 60, 50, 60, 50),
        amplitudes = intArrayOf(0, 80, 0, 80, 0, 80),
    )

    /** The pattern that accompanies each status sound, 1:1. */
    fun forSound(sound: ConnectSoundPolicy.Sound): Pattern = when (sound) {
        ConnectSoundPolicy.Sound.CONNECTED -> CONNECTED
        ConnectSoundPolicy.Sound.DISCONNECTED -> DISCONNECTED
        ConnectSoundPolicy.Sound.FAILED -> FAILED
    }
}
