package com.hamkar.v2plus.core

/**
 * Coalescing/debounce gate for ping-all runs (pure logic, unit-tested).
 *
 * Device evidence (v1.2.2): ping-all fired 8 times in 11 seconds. Every
 * probe failed instantly, so each run finished in ~200 ms, the in-flight
 * guard released, and the next trigger started a fresh run — with no
 * completion log the user had no feedback and kept re-triggering.
 *
 * Rules:
 *  - At most one run in flight; a trigger during a run coalesces into it
 *    (the running run already measures the current list).
 *  - Automatic triggers are debounced: at most one run start per
 *    [minIntervalMs], measured from the previous run's start.
 *  - An explicit user tap bypasses the debounce interval (but still
 *    coalesces into an in-flight run instead of starting a parallel one).
 */
class PingGate(private val minIntervalMs: Long = DEFAULT_MIN_INTERVAL_MS) {

    enum class Decision { RUN, COALESCE_IN_FLIGHT, DEBOUNCE }

    private var inFlight = false
    private var lastStartMs = Long.MIN_VALUE

    @Synchronized
    fun tryAcquire(nowMs: Long, explicit: Boolean): Decision {
        if (inFlight) return Decision.COALESCE_IN_FLIGHT
        if (!explicit && lastStartMs != Long.MIN_VALUE &&
            nowMs - lastStartMs < minIntervalMs
        ) {
            return Decision.DEBOUNCE
        }
        inFlight = true
        lastStartMs = nowMs
        return Decision.RUN
    }

    /** Releases the gate; called when a run finishes or is cancelled. */
    @Synchronized
    fun finish() {
        inFlight = false
    }

    @Synchronized
    fun isInFlight(): Boolean = inFlight

    companion object {
        const val DEFAULT_MIN_INTERVAL_MS = 10_000L
    }
}
