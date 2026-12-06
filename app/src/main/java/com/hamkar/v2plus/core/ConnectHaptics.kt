package com.hamkar.v2plus.core

import android.content.Context
import android.media.AudioManager
import android.os.VibrationEffect
import android.os.Vibrator
import com.hamkar.v2plus.bg.VPNService
import com.hamkar.v2plus.core.log.AppLog

/**
 * Soft bass vibrations alongside the status sounds (owner order,
 * Dec 6, 2026): the felt twin of [ConnectSounds], driven by the
 * SAME exactly-once transition policy and the SAME choke points —
 *
 *  - [onBroadcastState] is called from
 *    [CoreBridge.broadcastConnectionState], right next to the
 *    sound hook, so every CONNECTED / DISCONNECTED broadcast
 *    (FAB, Auto Connect, QS tile, kill-switch reconnect) feeds
 *    both policies the identical event stream.
 *  - [onConnectFailed] is called from the same terminal failure
 *    funnels as the sound (CoreDispatcher's final start failure,
 *    SubscriptionFlows' terminal connect failures).
 *
 * This object owns a second [ConnectSoundPolicy] instance; fed
 * the same events in the same order, it reaches the same
 * decisions, so a transition the policy suppresses (duplicate
 * broadcast, idle disconnect, failure on a live tunnel) stays
 * silent AND vibration-free, and every sounded transition
 * vibrates exactly once with the matching [ConnectHapticPatterns]
 * pattern.
 *
 * Silent-mode choice (mirrors ConnectSounds): playback is
 * skipped while the ringer mode is SILENT — a fully silenced
 * phone stays fully quiet, felt alerts included. In VIBRATE and
 * NORMAL modes the haptic fires; that is what vibrate mode is
 * for. The gate is the same one the sounds use, checked the same
 * way.
 *
 * Amplitude control: minSdk 26 covers VibrationEffect waveform
 * amplitudes natively. Devices whose vibrator lacks amplitude
 * control fall back to the same timings without amplitudes
 * (on/off only); devices with no vibrator at all are a no-op.
 * Any failure is caught and logged — a vibration must never
 * affect the connect flow.
 */
object ConnectHaptics {

    private val policy = ConnectSoundPolicy()

    /** Playback seam for QA; null = the real Vibrator path. */
    @Volatile
    var playerOverride: ((Context, ConnectHapticPatterns.Pattern) -> Unit)? = null

    /** Feed every connection-state broadcast through the policy. */
    fun onBroadcastState(context: Context, state: String) {
        val sound = when (state) {
            VPNService.STATE_CONNECTED -> policy.onConnected()
            VPNService.STATE_DISCONNECTED -> policy.onDisconnected()
            else -> null
        } ?: return
        vibrate(context, ConnectHapticPatterns.forSound(sound))
    }

    /** A connect attempt reached a terminal failure. */
    fun onConnectFailed(context: Context) {
        val sound = policy.onConnectFailed() ?: return
        vibrate(context, ConnectHapticPatterns.forSound(sound))
    }

    private fun vibrate(context: Context, pattern: ConnectHapticPatterns.Pattern) {
        try {
            // The silent-mode gate applies to every playback path,
            // including the QA seam below (same rule as the sounds).
            val audio = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            if (audio?.ringerMode == AudioManager.RINGER_MODE_SILENT) return
            playerOverride?.let {
                it(context, pattern)
                return
            }
            val vibrator = context.getSystemService(Vibrator::class.java) ?: return
            if (!vibrator.hasVibrator()) return
            val effect = if (vibrator.hasAmplitudeControl()) {
                VibrationEffect.createWaveform(pattern.timings, pattern.amplitudes, -1)
            } else {
                // No amplitude control: same rhythm, on/off only.
                VibrationEffect.createWaveform(pattern.timings, -1)
            }
            vibrator.vibrate(effect)
        } catch (e: Exception) {
            // A vibration must never break the connect flow.
            AppLog.w("ConnectHaptics", "vibration failed: ${e.message}")
        }
    }

    /** QA hook: restore the pristine policy + real playback. */
    fun resetForTest() {
        policy.reset()
        playerOverride = null
    }
}
