package com.hamkar.v2plus.core

/**
 * Which status sound (if any) each connect-flow transition earns,
 * kept free of Android types so the mapping is unit-testable on the
 * JVM (playback lives in [ConnectSounds]).
 *
 * The rule is exactly one sound per user-perceived transition:
 *
 *  - into CONNECTED (from any non-connected state) -> CONNECTED.
 *    Duplicate CONNECTED broadcasts for the same tunnel are silent.
 *  - out of CONNECTED -> DISCONNECTED. A DISCONNECTED broadcast
 *    that does not follow a connection (idle stop, teardown after
 *    a failed start, kill-switch bookkeeping) is silent — the
 *    FAILED sound already covered that outcome.
 *  - a connect failure while NOT connected -> FAILED, and the
 *    state stays "not connected", so the teardown DISCONNECTED
 *    broadcast that follows a failed start stays silent.
 *  - a failure while CONNECTED (e.g. a live-tunnel reload error)
 *    earns no FAILED sound: the tunnel's own drop, signalled by
 *    the DISCONNECTED broadcast right after, is the one sound for
 *    that event.
 *
 * A kill-switch drop + successful reconnect therefore plays the
 * honest pair (DISCONNECTED, then CONNECTED) — the tunnel really
 * did go away and come back.
 */
class ConnectSoundPolicy {

    enum class Sound { CONNECTED, DISCONNECTED, FAILED }

    private var connected = false

    @Synchronized
    fun onConnected(): Sound? {
        if (connected) return null
        connected = true
        return Sound.CONNECTED
    }

    @Synchronized
    fun onDisconnected(): Sound? {
        if (!connected) return null
        connected = false
        return Sound.DISCONNECTED
    }

    @Synchronized
    fun onConnectFailed(): Sound? {
        if (connected) return null
        return Sound.FAILED
    }

    /** Test hook: forget any tracked connection (fresh process). */
    @Synchronized
    fun reset() {
        connected = false
    }
}
