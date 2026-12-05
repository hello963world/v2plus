package com.hamkar.v2plus.core

/**
 * Minimum-interval gate for the startup subscription hash check.
 *
 * The check already runs at most once per process, but Android kills
 * background processes aggressively, so reopening the app repeatedly
 * fired a fresh HTTPS round-trip to the subscription endpoint every
 * cold start. Gating to one check per [MIN_INTERVAL_MS] across
 * process restarts removes that radio/battery churn while keeping
 * config changes visible within minutes. Pure logic, unit-tested.
 */
object HashCheckGate {

    const val MIN_INTERVAL_MS: Long = 5 * 60 * 1000L

    /**
     * True when a check may run now. [lastCheckMs] is the persisted
     * wall-clock time of the previous completed check (0 = never).
     * A clock that moved backwards (lastCheck in the future) does
     * not block forever: it allows the check.
     */
    fun shouldCheck(nowMs: Long, lastCheckMs: Long): Boolean {
        if (lastCheckMs <= 0L) return true
        val elapsed = nowMs - lastCheckMs
        return elapsed < 0L || elapsed >= MIN_INTERVAL_MS
    }
}
