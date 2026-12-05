package com.hamkar.v2plus.core

import com.hamkar.v2plus.types.ServerConfig
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Before
import org.junit.Test

/**
 * Selection-restore expectations (QA).
 *
 * Regression context: on fresh open the highlighted server could not
 * connect ("select a server") because the connect cache diverged from
 * the persisted position. restoreSelection() must always return the
 * highlighted row and re-sync the cache.
 *
 * Note: SettingsStore persistence is best-effort here — without MMKV
 * native lib on the JVM, persistPos() failures are swallowed by
 * SelectionRestore itself, which these tests also exercise.
 */
class SelectionRestoreTest {

    private fun config(name: String) = ServerConfig(name, "{}")

    @Before
    fun setUp() {
        AppState.configs = arrayListOf(config("A"), config("B"), config("C"))
        AppState.selectedPos = 0
        AppState.selectedConfig = null
    }

    @After
    fun tearDown() {
        AppState.configs = arrayListOf()
        AppState.selectedPos = 0
        AppState.selectedConfig = null
    }

    @Test
    fun freshOpen_nullCache_restoresHighlightedServer() {
        AppState.selectedPos = 1
        AppState.selectedConfig = null
        val restored = SelectionRestore.restoreSelection()
        assertSame(AppState.configs[1], restored)
        assertSame(AppState.configs[1], AppState.selectedConfig)
        assertEquals(1, AppState.selectedPos)
    }

    @Test
    fun divergedCache_resyncsToHighlightedRow() {
        AppState.selectedPos = 2
        AppState.selectedConfig = AppState.configs[0]
        val restored = SelectionRestore.restoreSelection()
        assertSame(AppState.configs[2], restored)
        assertSame(AppState.configs[2], AppState.selectedConfig)
    }

    @Test
    fun staleIndexBeyondList_clampedToLast() {
        AppState.selectedPos = 99
        val restored = SelectionRestore.restoreSelection()
        assertSame(AppState.configs[2], restored)
        assertEquals(2, AppState.selectedPos)
    }

    @Test
    fun negativeIndex_clampedToFirst() {
        AppState.selectedPos = -5
        val restored = SelectionRestore.restoreSelection()
        assertSame(AppState.configs[0], restored)
        assertEquals(0, AppState.selectedPos)
    }

    @Test
    fun emptyList_returnsNullAndResets() {
        AppState.configs = arrayListOf()
        AppState.selectedPos = 3
        AppState.selectedConfig = config("ghost")
        assertNull(SelectionRestore.restoreSelection())
        assertNull(AppState.selectedConfig)
        assertEquals(0, AppState.selectedPos)
    }

    @Test
    @Suppress("UNCHECKED_CAST")
    fun nullEntryAtSelectedPos_skipsToFirstValid() {
        val withNull = arrayListOf<ServerConfig?>(null, config("B"), config("C"))
        AppState.configs = withNull as ArrayList<ServerConfig>
        AppState.selectedPos = 0
        val restored = SelectionRestore.restoreSelection()
        assertEquals("B", restored?.name)
        assertEquals(1, AppState.selectedPos)
    }

    @Test
    fun singleConfig_alwaysRestoresIt() {
        AppState.configs = arrayListOf(config("only"))
        AppState.selectedPos = 7
        assertEquals("only", SelectionRestore.restoreSelection()?.name)
        assertEquals(0, AppState.selectedPos)
    }
}
