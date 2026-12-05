package com.hamkar.v2plus.bg

import com.hamkar.v2plus.bg.QSTilePolicy.TapAction
import com.hamkar.v2plus.bg.QSTilePolicy.TileVisual
import org.junit.Assert.assertEquals
import org.junit.Test

/** QS tile visual state + tap decisions. */
class QSTilePolicyTest {

    private fun snapshot(
        hasToken: Boolean = true,
        coreAvailable: Boolean = true,
        isConnected: Boolean = false,
        isConnecting: Boolean = false,
        isAutoConnecting: Boolean = false,
        isKillSwitchBlocking: Boolean = false,
        hasSelection: Boolean = true,
        vpnPermissionGranted: Boolean = true,
    ) = QSTilePolicy.Snapshot(
        hasToken, coreAvailable, isConnected, isConnecting,
        isAutoConnecting, isKillSwitchBlocking, hasSelection,
        vpnPermissionGranted,
    )

    @Test
    fun visual_unavailableWithoutToken_activeWhenBusyOrBlocked() {
        assertEquals(TileVisual.Unavailable, QSTilePolicy.visual(snapshot(hasToken = false)))
        assertEquals(TileVisual.Inactive, QSTilePolicy.visual(snapshot()))
        assertEquals(TileVisual.Active, QSTilePolicy.visual(snapshot(isConnected = true)))
        assertEquals(TileVisual.Active, QSTilePolicy.visual(snapshot(isConnecting = true)))
        assertEquals(TileVisual.Active, QSTilePolicy.visual(snapshot(isAutoConnecting = true)))
        assertEquals(
            TileVisual.Active,
            QSTilePolicy.visual(snapshot(isKillSwitchBlocking = true)),
        )
    }

    @Test
    fun tap_connectedOrBlocked_disconnects() {
        assertEquals(TapAction.Disconnect, QSTilePolicy.tapAction(snapshot(isConnected = true)))
        assertEquals(
            TapAction.Disconnect,
            QSTilePolicy.tapAction(snapshot(isKillSwitchBlocking = true)),
        )
    }

    @Test
    fun tap_whileConnecting_cancels_neverDoubleConnects() {
        assertEquals(
            TapAction.CancelConnecting,
            QSTilePolicy.tapAction(snapshot(isConnecting = true)),
        )
        assertEquals(
            TapAction.CancelConnecting,
            QSTilePolicy.tapAction(snapshot(isAutoConnecting = true)),
        )
    }

    @Test
    fun tap_missingPrerequisites_guidesToApp() {
        assertEquals(
            TapAction.OpenAppGuidance,
            QSTilePolicy.tapAction(snapshot(hasToken = false)),
        )
        assertEquals(
            TapAction.OpenAppGuidance,
            QSTilePolicy.tapAction(snapshot(coreAvailable = false)),
        )
        assertEquals(
            TapAction.OpenAppGuidance,
            QSTilePolicy.tapAction(snapshot(hasSelection = false)),
        )
        assertEquals(
            TapAction.OpenAppGuidance,
            QSTilePolicy.tapAction(snapshot(vpnPermissionGranted = false)),
        )
    }

    @Test
    fun tap_ready_connects_andLabelsAreEnglish() {
        assertEquals(TapAction.Connect, QSTilePolicy.tapAction(snapshot()))
        assertEquals("Blocked (kill switch)", QSTilePolicy.stateLabel(snapshot(isKillSwitchBlocking = true)))
        assertEquals("Connecting…", QSTilePolicy.stateLabel(snapshot(isConnecting = true)))
        assertEquals("Disconnected", QSTilePolicy.stateLabel(snapshot()))
    }
}
