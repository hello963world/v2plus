package com.hamkar.v2plus.core

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.SoundPool
import com.hamkar.v2plus.R
import com.hamkar.v2plus.bg.VPNService
import com.hamkar.v2plus.core.log.AppLog

/**
 * Soft status sounds for connect outcomes (owner order, Dec 5,
 * 2026): a gentle two-note rise when the tunnel comes up, a soft
 * fall when it goes down, one low muted tone when a connect fails.
 * The tones are small generated WAVs in res/raw (sine bursts with
 * soft attack/decay envelopes, peaks kept well under full scale),
 * played through SoundPool at half volume.
 *
 * Hooks are the connect flow's REAL state transitions, never UI
 * taps:
 *  - [onBroadcastState] is called from
 *    [CoreBridge.broadcastConnectionState] — the single choke point
 *    every CONNECTED / DISCONNECTED broadcast passes through, so
 *    FAB connects, Auto Connect, QS-tile connects and kill-switch
 *    reconnects are all covered by the same state machine.
 *  - [onConnectFailed] is called from the flow's failure funnels:
 *    CoreDispatcher's final start failure (next to the error
 *    toast) and SubscriptionFlows' terminal connect failures.
 * [ConnectSoundPolicy] dedupes, so each outcome sounds exactly
 * once.
 *
 * Stream choice: USAGE_NOTIFICATION / STREAM_NOTIFICATION. That
 * stream's volume follows the notification/ringer volume, and the
 * system silences it in silent mode; on top of that, playback is
 * explicitly skipped while the ringer mode is SILENT, so a fully
 * silenced phone never chimes. (Vibrate mode is left to the
 * stream's own system behaviour.)
 */
object ConnectSounds {

    private val policy = ConnectSoundPolicy()

    private var pool: SoundPool? = null
    private var soundIds: Map<ConnectSoundPolicy.Sound, Int> = emptyMap()
    private var loaded = false

    /** Playback seam for QA; null = the real SoundPool path. */
    @Volatile
    var playerOverride: ((Context, ConnectSoundPolicy.Sound) -> Unit)? = null

    /** Feed every connection-state broadcast through the policy. */
    fun onBroadcastState(context: Context, state: String) {
        val sound = when (state) {
            VPNService.STATE_CONNECTED -> policy.onConnected()
            VPNService.STATE_DISCONNECTED -> policy.onDisconnected()
            else -> null
        } ?: return
        play(context, sound)
    }

    /** A connect attempt reached a terminal failure. */
    fun onConnectFailed(context: Context) {
        val sound = policy.onConnectFailed() ?: return
        play(context, sound)
    }

    private fun play(context: Context, sound: ConnectSoundPolicy.Sound) {
        try {
            // The silent-mode gate applies to every playback path,
            // including the QA seam below.
            val audio = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            if (audio?.ringerMode == AudioManager.RINGER_MODE_SILENT) return
            playerOverride?.let {
                it(context, sound)
                return
            }
            val appCtx = context.applicationContext
            val sp = ensurePool(appCtx) ?: return
            val id = soundIds[sound] ?: return
            if (!loaded) return
            sp.play(id, PLAY_VOLUME, PLAY_VOLUME, 1, 0, 1f)
        } catch (e: Exception) {
            // A sound must never break the connect flow.
            AppLog.w("ConnectSounds", "playback failed for $sound: ${e.message}")
        }
    }

    private fun ensurePool(appCtx: Context): SoundPool? {
        pool?.let { return it }
        val attrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_NOTIFICATION)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .setLegacyStreamType(AudioManager.STREAM_NOTIFICATION)
            .build()
        val sp = SoundPool.Builder()
            .setMaxStreams(2)
            .setAudioAttributes(attrs)
            .build()
        val ids = mapOf(
            ConnectSoundPolicy.Sound.CONNECTED to sp.load(appCtx, R.raw.snd_connected, 1),
            ConnectSoundPolicy.Sound.DISCONNECTED to sp.load(appCtx, R.raw.snd_disconnected, 1),
            ConnectSoundPolicy.Sound.FAILED to sp.load(appCtx, R.raw.snd_failed, 1),
        )
        sp.setOnLoadCompleteListener { _, _, status -> if (status == 0) loaded = true }
        soundIds = ids
        pool = sp
        return sp
    }

    /** QA hook: restore the pristine policy + real playback. */
    fun resetForTest() {
        policy.reset()
        playerOverride = null
    }

    private const val PLAY_VOLUME = 0.5f
}
