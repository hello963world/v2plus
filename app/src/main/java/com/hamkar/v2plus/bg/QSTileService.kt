package com.hamkar.v2plus.bg

import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.hamkar.v2plus.core.AppState
import com.hamkar.v2plus.core.CoreBridge
import com.hamkar.v2plus.core.SelectionRestore
import com.hamkar.v2plus.ui.SubscriptionFlows

/**
 * Quick Settings tile: tap to connect/disconnect the selected config.
 * Mirrors the original: unavailable without a token, active while
 * connected or connecting.
 */
class QSTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        updateTileState()
    }

    override fun onClick() {
        super.onClick()
        if (AppState.isConnected || AppState.isKillSwitchBlocking) {
            // Explicit user disconnect; also releases a kill-switch
            // block (user intent always wins).
            CoreBridge.stopVpn(this)
            setTileState(Tile.STATE_INACTIVE)
            return
        }
        // Same restored selection as the UI, even if this process
        // was started by the tile without the main screen.
        val selected = SelectionRestore.restoreSelection()
        if (selected == null) {
            SubscriptionFlows.toast("لطفا از داخل برنامه یک کانفیگ انتخاب کنید")
            return
        }
        AppState.isConnecting = true
        setTileState(Tile.STATE_ACTIVE)
        SubscriptionFlows.connectSelected(fromTile = true)
    }

    private fun updateTileState() {
        val tile = qsTile ?: return
        tile.state = when {
            AppState.subToken.isEmpty() -> Tile.STATE_UNAVAILABLE
            AppState.isConnected || AppState.isConnecting ||
                AppState.isKillSwitchBlocking -> Tile.STATE_ACTIVE
            else -> Tile.STATE_INACTIVE
        }
        tile.updateTile()
    }

    private fun setTileState(state: Int) {
        val tile = qsTile ?: return
        tile.state = state
        tile.updateTile()
    }
}
