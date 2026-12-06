package com.hamkar.v2plus.core

import com.hamkar.v2plus.core.ConnectSoundPolicy.Sound
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * The status-sound mapping (owner order Dec 5, 2026): exactly one
 * sound per user-perceived connect transition; duplicates and
 * bookkeeping broadcasts stay silent.
 */
class ConnectSoundPolicyTest {

    @Test
    fun connect_playsConnected_once() {
        val p = ConnectSoundPolicy()
        assertEquals(Sound.CONNECTED, p.onConnected())
        assertNull("duplicate CONNECTED broadcast is silent", p.onConnected())
    }

    @Test
    fun disconnect_afterConnect_playsDisconnected_once() {
        val p = ConnectSoundPolicy()
        p.onConnected()
        assertEquals(Sound.DISCONNECTED, p.onDisconnected())
        assertNull("second DISCONNECTED broadcast is silent", p.onDisconnected())
    }

    @Test
    fun disconnect_withoutConnect_isSilent() {
        val p = ConnectSoundPolicy()
        assertNull(p.onDisconnected())
    }

    @Test
    fun failure_whileIdle_playsFailed_andFollowingDisconnectIsSilent() {
        val p = ConnectSoundPolicy()
        assertEquals(Sound.FAILED, p.onConnectFailed())
        // The failed start's teardown broadcasts DISCONNECTED next;
        // the outcome was already sounded as FAILED.
        assertNull(p.onDisconnected())
    }

    @Test
    fun failure_whileConnected_isSuppressed_dropBroadcastSounds() {
        val p = ConnectSoundPolicy()
        p.onConnected()
        assertNull(
            "reload failure on a live tunnel earns no FAILED sound",
            p.onConnectFailed(),
        )
        assertEquals(
            "the drop itself is the one sound for that event",
            Sound.DISCONNECTED,
            p.onDisconnected(),
        )
    }

    @Test
    fun killSwitchDropAndReconnect_playsTheHonestPair() {
        val p = ConnectSoundPolicy()
        assertEquals(Sound.CONNECTED, p.onConnected())
        assertEquals(Sound.DISCONNECTED, p.onDisconnected())
        assertEquals(Sound.CONNECTED, p.onConnected())
        assertEquals(Sound.DISCONNECTED, p.onDisconnected())
    }

    @Test
    fun repeatedFailures_eachTerminalAttemptSounds() {
        val p = ConnectSoundPolicy()
        assertEquals(Sound.FAILED, p.onConnectFailed())
        assertEquals(Sound.FAILED, p.onConnectFailed())
    }

    @Test
    fun reset_forgetsTheConnection() {
        val p = ConnectSoundPolicy()
        p.onConnected()
        p.reset()
        assertNull(p.onDisconnected())
        assertEquals(Sound.CONNECTED, p.onConnected())
    }
}
