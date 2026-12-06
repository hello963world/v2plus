package com.hamkar.v2plus.core

/**
 * Kill-switch decision logic, kept free of Android types so the state
 * machine can be unit-tested on the JVM (see CoreDispatcher for the
 * side effects: blocking TUN, reconnect loop, notifications).
 *
 * Semantics:
 *  - The user explicitly connecting sets intent; explicitly
 *    disconnecting (FAB, QS tile, turning the setting off while
 *    blocked) clears it. User intent always wins: a user disconnect
 *    never blocks traffic.
 *  - If the tunnel drops unexpectedly (core failure, external
 *    service stop, start failure) while intent is set and the kill
 *    switch is on, traffic is blocked with a blackhole TUN and a
 *    bounded reconnect loop runs. When attempts are exhausted the
 *    block stays up until the user disconnects — that is the point
 *    of a kill switch — but no further retries are made, so there
 *    is no crash/retry loop.
 *  - Revocation (onRevoke: user disabled the VPN in system settings
 *    or another VPN took over) cannot be blocked from inside the
 *    app: Android has already torn the TUN down and re-establishing
 *    one needs the permission that was just revoked. The hard
 *    guarantee there is Android's own Always-on VPN +
 *    "Block connections without VPN" system setting.
 *  - With the kill switch off, a drop is a clean teardown (the
 *    pre-existing behavior).
 *  - A server switch while connected first parks traffic on the
 *    blocking TUN. If that TUN is refused while the kill switch is
 *    on, the switch must fail closed (see [mayProceedWithSwitch]):
 *    the previous tunnel is still the active VPN interface at that
 *    point, so aborting the switch keeps the user protected.
 */
object KillSwitchPolicy {

    enum class Phase { Open, Connecting, Connected, Blocking, Stopping }

    enum class Event {
        UserConnect,
        UserDisconnect,
        TunnelUp,
        TunnelDropped,
        Revoked,
    }

    data class Decision(
        val phase: Phase,
        /** Establish (or keep) the blackhole TUN. */
        val blockTraffic: Boolean,
        /** Run the bounded reconnect loop while blocking. */
        val scheduleReconnect: Boolean,
        /** Tear everything down and stop the service. */
        val teardown: Boolean,
    )

    /** Reconnect attempts after a drop before staying blocked. */
    const val MAX_RECONNECT_ATTEMPTS = 5

    fun decide(
        phase: Phase,
        event: Event,
        killSwitchEnabled: Boolean,
        userIntentConnected: Boolean,
    ): Decision = when (event) {
        Event.UserConnect -> Decision(
            phase = Phase.Connecting,
            blockTraffic = false,
            scheduleReconnect = false,
            teardown = false,
        )

        Event.UserDisconnect -> Decision(
            phase = Phase.Open,
            blockTraffic = false,
            scheduleReconnect = false,
            teardown = true,
        )

        Event.TunnelUp -> Decision(
            phase = Phase.Connected,
            blockTraffic = false,
            scheduleReconnect = false,
            teardown = false,
        )

        Event.TunnelDropped -> when {
            // A drop we did not ask for, while the user still wants
            // the tunnel and the kill switch is on: block + retry.
            killSwitchEnabled && userIntentConnected &&
                phase != Phase.Open && phase != Phase.Stopping -> Decision(
                phase = Phase.Blocking,
                blockTraffic = true,
                scheduleReconnect = true,
                teardown = false,
            )
            // Kill switch off, no user intent, or already open:
            // clean teardown, traffic flows outside the tunnel.
            else -> Decision(
                phase = Phase.Open,
                blockTraffic = false,
                scheduleReconnect = false,
                teardown = true,
            )
        }

        Event.Revoked -> Decision(
            phase = Phase.Open,
            blockTraffic = false,
            scheduleReconnect = false,
            teardown = true,
        )
    }

    /**
     * Server-switch guard (audit F5): may a switch proceed?
     *
     * The switch wants to park traffic on the blocking TUN while
     * the old core comes down. With the kill switch OFF there is no
     * protection promise to keep, so the switch always proceeds.
     * With the kill switch ON it may only proceed when the blocking
     * TUN was actually established; a refusal aborts the switch
     * (fail closed) and the previous tunnel stays up.
     */
    fun mayProceedWithSwitch(
        killSwitchEnabled: Boolean,
        blockingTunEstablished: Boolean,
    ): Boolean = !killSwitchEnabled || blockingTunEstablished

    /**
     * Delay before reconnect attempt [attempt] (1-based), or null
     * when attempts are exhausted and the block simply stays up.
     * Backoff: 2s, 5s, 10s, 20s, 40s.
     */
    fun reconnectDelayMs(attempt: Int): Long? = when (attempt) {
        1 -> 2_000L
        2 -> 5_000L
        3 -> 10_000L
        4 -> 20_000L
        5 -> 40_000L
        else -> null
    }
}
