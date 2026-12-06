package com.hamkar.v2plus.core

import com.hamkar.v2plus.core.KillSwitchPolicy.Decision
import com.hamkar.v2plus.core.KillSwitchPolicy.Event
import com.hamkar.v2plus.core.KillSwitchPolicy.Phase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Kill-switch state machine expectations (QA). */
class KillSwitchPolicyTest {

    private fun decide(
        phase: Phase,
        event: Event,
        ks: Boolean = true,
        intent: Boolean = true,
    ): Decision = KillSwitchPolicy.decide(phase, event, ks, intent)

    @Test
    fun userConnect_goesConnectingWithoutBlock() {
        val d = decide(Phase.Open, Event.UserConnect)
        assertEquals(Phase.Connecting, d.phase)
        assertFalse(d.blockTraffic)
        assertFalse(d.teardown)
    }

    @Test
    fun tunnelUp_goesConnected() {
        val d = decide(Phase.Connecting, Event.TunnelUp)
        assertEquals(Phase.Connected, d.phase)
        assertFalse(d.blockTraffic)
    }

    @Test
    fun unexpectedDrop_ksOnIntent_blocksAndReconnects() {
        val d = decide(Phase.Connected, Event.TunnelDropped, ks = true, intent = true)
        assertEquals(Phase.Blocking, d.phase)
        assertTrue(d.blockTraffic)
        assertTrue(d.scheduleReconnect)
        assertFalse(d.teardown)
    }

    @Test
    fun dropWhileConnecting_ksOn_blocks() {
        val d = decide(Phase.Connecting, Event.TunnelDropped)
        assertEquals(Phase.Blocking, d.phase)
        assertTrue(d.blockTraffic)
    }

    @Test
    fun dropWhileBlocking_staysBlocking() {
        val d = decide(Phase.Blocking, Event.TunnelDropped)
        assertEquals(Phase.Blocking, d.phase)
        assertTrue(d.blockTraffic)
        assertTrue(d.scheduleReconnect)
    }

    @Test
    fun unexpectedDrop_ksOff_tearsDown() {
        val d = decide(Phase.Connected, Event.TunnelDropped, ks = false)
        assertEquals(Phase.Open, d.phase)
        assertFalse(d.blockTraffic)
        assertTrue(d.teardown)
    }

    @Test
    fun unexpectedDrop_noUserIntent_tearsDown() {
        val d = decide(Phase.Connected, Event.TunnelDropped, intent = false)
        assertEquals(Phase.Open, d.phase)
        assertTrue(d.teardown)
    }

    @Test
    fun dropWhileOpenOrStopping_neverBlocks() {
        for (phase in listOf(Phase.Open, Phase.Stopping)) {
            val d = decide(phase, Event.TunnelDropped)
            assertEquals(Phase.Open, d.phase)
            assertFalse("phase=$phase must not block", d.blockTraffic)
            assertTrue(d.teardown)
        }
    }

    @Test
    fun userDisconnect_alwaysReleases_evenWhileBlocking() {
        for (phase in Phase.values()) {
            val d = decide(phase, Event.UserDisconnect)
            assertEquals(Phase.Open, d.phase)
            assertFalse("phase=$phase", d.blockTraffic)
            assertFalse(d.scheduleReconnect)
            assertTrue(d.teardown)
        }
    }

    @Test
    fun revoked_alwaysTearsDown_neverBlocks() {
        for (phase in Phase.values()) {
            val d = decide(phase, Event.Revoked)
            assertEquals(Phase.Open, d.phase)
            assertFalse("phase=$phase", d.blockTraffic)
            assertTrue(d.teardown)
        }
    }

    // -- Server switch guard (audit F5: fail closed) ---------------

    @Test
    fun switch_ksOnBlockingRefused_aborts() {
        assertFalse(
            KillSwitchPolicy.mayProceedWithSwitch(
                killSwitchEnabled = true, blockingTunEstablished = false,
            ),
        )
    }

    @Test
    fun switch_ksOnBlockingHeld_proceeds() {
        assertTrue(
            KillSwitchPolicy.mayProceedWithSwitch(
                killSwitchEnabled = true, blockingTunEstablished = true,
            ),
        )
    }

    @Test
    fun switch_ksOff_proceedsRegardlessOfBlockingTun() {
        assertTrue(
            KillSwitchPolicy.mayProceedWithSwitch(
                killSwitchEnabled = false, blockingTunEstablished = false,
            ),
        )
        assertTrue(
            KillSwitchPolicy.mayProceedWithSwitch(
                killSwitchEnabled = false, blockingTunEstablished = true,
            ),
        )
    }

    @Test
    fun reconnectBackoff_boundedAtFiveAttempts() {
        assertEquals(5, KillSwitchPolicy.MAX_RECONNECT_ATTEMPTS)
        assertEquals(2_000L, KillSwitchPolicy.reconnectDelayMs(1))
        assertEquals(5_000L, KillSwitchPolicy.reconnectDelayMs(2))
        assertEquals(10_000L, KillSwitchPolicy.reconnectDelayMs(3))
        assertEquals(20_000L, KillSwitchPolicy.reconnectDelayMs(4))
        assertEquals(40_000L, KillSwitchPolicy.reconnectDelayMs(5))
        assertNull(KillSwitchPolicy.reconnectDelayMs(6))
        assertNull(KillSwitchPolicy.reconnectDelayMs(0))
        assertNull(KillSwitchPolicy.reconnectDelayMs(-1))
    }
}
