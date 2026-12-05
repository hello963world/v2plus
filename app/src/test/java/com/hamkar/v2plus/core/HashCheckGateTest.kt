package com.hamkar.v2plus.core

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Startup hash-check minimum-interval gate expectations. */
class HashCheckGateTest {

    @Test
    fun neverChecked_runs() {
        assertTrue(HashCheckGate.shouldCheck(nowMs = 1_000_000L, lastCheckMs = 0L))
    }

    @Test
    fun withinInterval_skips() {
        val last = 1_000_000L
        assertFalse(HashCheckGate.shouldCheck(last + 1L, last))
        assertFalse(
            HashCheckGate.shouldCheck(last + HashCheckGate.MIN_INTERVAL_MS - 1L, last)
        )
    }

    @Test
    fun afterInterval_runs() {
        val last = 1_000_000L
        assertTrue(HashCheckGate.shouldCheck(last + HashCheckGate.MIN_INTERVAL_MS, last))
        assertTrue(HashCheckGate.shouldCheck(last + 24 * 60 * 60 * 1000L, last))
    }

    @Test
    fun clockMovedBackwards_runs() {
        assertTrue(HashCheckGate.shouldCheck(nowMs = 500L, lastCheckMs = 1_000_000L))
    }
}
