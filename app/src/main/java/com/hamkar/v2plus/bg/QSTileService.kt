package com.hamkar.v2plus.bg

import android.net.VpnService
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.hamkar.v2plus.core.AppState
import com.hamkar.v2plus.core.CoreBridge
import com.hamkar.v2plus.core.SelectionRestore
import com.hamkar.v2plus.core.log.AppLog
import com.hamkar.v2plus.ui.SubscriptionFlows

/**
 * Quick Settings tile: tap to connect/disconnect the selected config.
 * Decisions live in [QSTilePolicy]; this class only maps them onto
 * Tile states and side effects. State is refreshed onStartListening
 * and whenever the connection state is broadcast (CoreBridge calls
 * TileService.requestListeningState), so the tile also tracks
 * kill-switch engagement while the QS panel is open.
 */
class QSTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        updateTileState()
    }

    override fun onClick() {
        super.onClick()
        // Same restored selection as the UI, even if this process
        // was started by the tile without the main screen.
        val selected = SelectionRestore.restoreSelection()
        val snapshot = snapshot(hasSelection = selected != null)
        val action = QSTilePolicy.tapAction(snapshot)
        AppLog.i(
            "Tile",
            "tap: action=$action state=${QSTilePolicy.stateLabel(snapshot)} " +
                "coreAvailable=${snapshot.coreAvailable}",
        )
        when (action) {
            QSTilePolicy.TapAction.Disconnect,
            QSTilePolicy.TapAction.CancelConnecting -> {
                // Explicit user disconnect; also releases a
                // kill-switch block (user intent always wins).
                AppState.isConnecting = false
                AppState.isAutoConnecting = false
                CoreBridge.stopVpn(this)
                setTileState(Tile.STATE_INACTIVE, "Disconnected")
            }
            QSTilePolicy.TapAction.OpenAppGuidance -> {
                SubscriptionFlows.toast(QSTilePolicy.guidanceMessage(snapshot))
                updateTileState()
            }
            QSTilePolicy.TapAction.Connect -> {
                AppState.isConnecting = true
                setTileState(Tile.STATE_ACTIVE, "Connecting…")
                SubscriptionFlows.connectSelected(fromTile = true)
            }
        }
    }

    private fun snapshot(hasSelection: Boolean): QSTilePolicy.Snapshot =
        QSTilePolicy.Snapshot(
            hasToken = AppState.subToken.isNotEmpty(),
            coreAvailable = AppState.coreAvailable,
            isConnected = AppState.isConnected,
            isConnecting = AppState.isConnecting,
            isAutoConnecting = AppState.isAutoConnecting,
            isKillSwitchBlocking = AppState.isKillSwitchBlocking,
            hasSelection = hasSelection,
            // prepare() == null means permission is already granted;
            // only an Activity can request it, never the tile.
            vpnPermissionGranted = try {
                VpnService.prepare(this) == null
            } catch (e: Exception) {
                false
            },
        )

    private fun updateTileState() {
        // Selection presence only affects the label here; avoid the
        // full restore (it can touch storage) on every listen.
        val snapshot = snapshot(hasSelection = AppState.selectedConfig != null)
        val state = when (QSTilePolicy.visual(snapshot)) {
            QSTilePolicy.TileVisual.Unavailable -> Tile.STATE_UNAVAILABLE
            QSTilePolicy.TileVisual.Active -> Tile.STATE_ACTIVE
            QSTilePolicy.TileVisual.Inactive -> Tile.STATE_INACTIVE
        }
        setTileState(state, QSTilePolicy.stateLabel(snapshot))
    }

    private fun setTileState(state: Int, label: String) {
        val tile = qsTile ?: return
        tile.state = state
        tile.label = "V2PLUS"
        // Android 10+ subtitle under the label; Android 11+
        // stateDescription for accessibility. Guarded so older
        // versions (minSdk 26) simply keep the label.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            tile.subtitle = label
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            tile.stateDescription = label
        }
        tile.updateTile()
    }
}
