package com.hamkar.v2plus.core

import com.hamkar.v2plus.data.SettingsStore
import com.hamkar.v2plus.types.ServerConfig

/**
 * Single source of truth for "which server is selected".
 *
 * The persisted selection is [AppState.selectedPos] (MMKV
 * "SelectedPos") into [AppState.configs]; the list UI highlights
 * that row. [AppState.selectedConfig] is only a cache of
 * `configs[selectedPos]` for the connect paths. The two used to
 * diverge: hydration set the cache with a first-entry fallback but
 * left a stale [AppState.selectedPos] untouched, and a stale index
 * (list shrank after a subscription update, a null entry from
 * deserialization, hydration interrupted) could leave the cache
 * null or pointing at a different server than the highlighted row.
 * The user then saw a server selected on fresh open, yet connect
 * said "select a server" until they tapped another row and back
 * (the tap re-synced both fields).
 *
 * [restoreSelection] re-derives the cache from the persisted
 * position, clamps a stale position into range (persisting the
 * correction), and returns the config the UI shows as selected.
 * It is called at startup hydration and again at every connect
 * entry point (FAB, QS tile — Auto Connect included, since it is
 * reached through the same selection), so connect validation can
 * never disagree with the highlighted row. Returns null only
 * when there are no configs at all.
 */
object SelectionRestore {

    fun restoreSelection(): ServerConfig? {
        val configs = AppState.configs
        if (configs.isEmpty()) {
            AppState.selectedConfig = null
            if (AppState.selectedPos != 0) {
                AppState.selectedPos = 0
                persistPos(0)
            }
            return null
        }

        var pos = AppState.selectedPos.coerceIn(0, configs.lastIndex)
        // A deserialized list can contain null entries despite the
        // non-null element type; never select one.
        @Suppress("SENSELESS_COMPARISON")
        if (configs[pos] == null) {
            @Suppress("SENSELESS_COMPARISON")
            val firstValid = configs.indexOfFirst { it != null }
            if (firstValid < 0) {
                AppState.selectedConfig = null
                return null
            }
            pos = firstValid
        }

        if (pos != AppState.selectedPos) {
            AppState.selectedPos = pos
            persistPos(pos)
        }
        val selected = configs[pos]
        AppState.selectedConfig = selected
        return selected
    }

    private fun persistPos(pos: Int) {
        try {
            SettingsStore.selectedPos = pos
        } catch (e: Exception) {
            // Persistence is best-effort; in-memory state is already fixed.
        }
    }
}
