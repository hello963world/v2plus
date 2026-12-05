package com.hamkar.v2plus.core

import com.hamkar.v2plus.core.PingGate.Decision
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Ping-all coalescing/debounce expectations. */
class PingGateTest {

    @Test
    fun firstTrigger_runs() {
        val gate = PingGate()
        assertEquals(Decision.RUN, gate.tryAcquire(0L, explicit = false))
        assertTrue(gate.isInFlight())
    }

    @Test
    fun triggerDuringRun_coalesces_evenExplicit() {
        val gate = PingGate()
        gate.tryAcquire(0L, explicit = false)
        assertEquals(Decision.COALESCE_IN_FLIGHT, gate.tryAcquire(100L, explicit = false))
        assertEquals(Decision.COALESCE_IN_FLIGHT, gate.tryAcquire(200L, explicit = true))
    }

    @Test
    fun autoTriggerWithinInterval_debounced() {
        val gate = PingGate(minIntervalMs = 10_000L)
        gate.tryAcquire(1_000L, explicit = false)
        gate.finish()
        // Run finished instantly (all probes failed) — the spam case.
        assertEquals(Decision.DEBOUNCE, gate.tryAcquire(1_200L, explicit = false))
        assertEquals(Decision.DEBOUNCE, gate.tryAcquire(10_999L, explicit = false))
        assertFalse(gate.isInFlight())
    }

    @Test
    fun autoTriggerAfterInterval_runs() {
        val gate = PingGate(minIntervalMs = 10_000L)
        gate.tryAcquire(1_000L, explicit = false)
        gate.finish()
        assertEquals(Decision.RUN, gate.tryAcquire(11_000L, explicit = false))
    }

    @Test
    fun explicitTap_bypassesDebounce() {
        val gate = PingGate(minIntervalMs = 10_000L)
        gate.tryAcquire(1_000L, explicit = false)
        gate.finish()
        assertEquals(Decision.RUN, gate.tryAcquire(1_200L, explicit = true))
    }

    @Test
    fun explicitRun_stillDebouncesLaterAutoTriggers() {
        val gate = PingGate(minIntervalMs = 10_000L)
        gate.tryAcquire(5_000L, explicit = true)
        gate.finish()
        assertEquals(Decision.DEBOUNCE, gate.tryAcquire(6_000L, explicit = false))
        assertEquals(Decision.RUN, gate.tryAcquire(15_000L, explicit = false))
    }

    @Test
    fun finishWithoutRun_isHarmless() {
        val gate = PingGate()
        gate.finish()
        assertEquals(Decision.RUN, gate.tryAcquire(0L, explicit = false))
    }
}
