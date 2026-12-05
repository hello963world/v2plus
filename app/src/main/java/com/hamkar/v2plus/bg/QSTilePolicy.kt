package com.hamkar.v2plus.bg

/**
 * Pure QS-tile decision logic (no Android types, JVM-testable).
 * QSTileService maps [TileVisual] onto android.service.quicksettings
 * Tile states and performs the side effects for [TapAction].
 */
object QSTilePolicy {

    enum class TileVisual { Unavailable, Inactive, Active }

    enum class TapAction {
        /** Connected or kill-switch blocked: explicit user disconnect. */
        Disconnect,

        /** A connect is already in flight: tap cancels it. */
        CancelConnecting,

        /** Start connecting the selected server. */
        Connect,

        /** Nothing to connect: guide the user into the app. */
        OpenAppGuidance,
    }

    data class Snapshot(
        val hasToken: Boolean,
        val coreAvailable: Boolean,
        val isConnected: Boolean,
        val isConnecting: Boolean,
        val isAutoConnecting: Boolean,
        val isKillSwitchBlocking: Boolean,
        val hasSelection: Boolean,
        val vpnPermissionGranted: Boolean,
    )

    fun visual(s: Snapshot): TileVisual = when {
        !s.hasToken -> TileVisual.Unavailable
        s.isConnected || s.isConnecting || s.isAutoConnecting ||
            s.isKillSwitchBlocking -> TileVisual.Active
        else -> TileVisual.Inactive
    }

    /** Short English state label for subtitle/stateDescription. */
    fun stateLabel(s: Snapshot): String = when {
        !s.hasToken -> "No subscription"
        s.isKillSwitchBlocking -> "Blocked (kill switch)"
        s.isConnected -> "Connected"
        s.isConnecting || s.isAutoConnecting -> "Connecting…"
        !s.coreAvailable -> "Core unavailable"
        !s.hasSelection -> "No server selected"
        else -> "Disconnected"
    }

    fun tapAction(s: Snapshot): TapAction = when {
        // User intent always wins, including releasing a block.
        s.isConnected || s.isKillSwitchBlocking -> TapAction.Disconnect
        // Never start a second connect on top of an in-flight one
        // (the old tile fell through and connected again); a tap
        // while connecting cancels instead.
        s.isConnecting || s.isAutoConnecting -> TapAction.CancelConnecting
        // Without a token, the core, a selection, or VPN permission
        // (which only an Activity can request) connecting from the
        // tile can only fail — or, with the native core missing,
        // throw UnsatisfiedLinkError and stick isConnecting on.
        !s.hasToken || !s.coreAvailable || !s.hasSelection ||
            !s.vpnPermissionGranted -> TapAction.OpenAppGuidance
        else -> TapAction.Connect
    }

    /** Guidance toast for [TapAction.OpenAppGuidance], most specific first. */
    fun guidanceMessage(s: Snapshot): String = when {
        !s.hasToken -> "Add your subscription token in the V2PLUS app first"
        !s.coreAvailable -> "VPN core unavailable — open the V2PLUS app"
        !s.vpnPermissionGranted ->
            "Open the V2PLUS app once to grant VPN permission"
        else -> "Please select a config in the app"
    }
}
