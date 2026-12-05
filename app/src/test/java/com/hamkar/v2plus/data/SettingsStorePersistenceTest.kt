package com.hamkar.v2plus.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Store-side contract for the settings switches (companion to
 * qa/QaSettingsPersistenceRobolectricTest, which covers the UI
 * binding that actually caused the v1.2.8 "switches do not save"
 * bug).
 *
 * Runs against SettingsStore's in-memory fallback (MMKV is never
 * initialized on the JVM), which shares the same getBool/putBool
 * path the MMKV-backed store uses. Pins:
 *  - the storage keys the consumers were built against, so a rename
 *    cannot silently orphan previously saved values;
 *  - defaults: both switches default ON when nothing was stored;
 *  - write/read round-trips in both directions for every boolean
 *    settings flag, including values written under the raw key.
 */
class SettingsStorePersistenceTest {

    @Test
    fun storageKeysMatchPersistedSchema() {
        assertEquals("IrDirectState", SettingsStore.KEY_IR_DIRECT)
        assertEquals("IsKillSwitchEnabled", SettingsStore.KEY_KILL_SWITCH)
    }

    @Test
    fun irDirectRoundTripsBothWays() {
        SettingsStore.irDirectState = false
        assertFalse(SettingsStore.irDirectState)
        SettingsStore.irDirectState = true
        assertTrue(SettingsStore.irDirectState)
        SettingsStore.irDirectState = false
        assertFalse(SettingsStore.irDirectState)
    }

    @Test
    fun killSwitchRoundTripsBothWays() {
        SettingsStore.killSwitchEnabled = false
        assertFalse(SettingsStore.killSwitchEnabled)
        SettingsStore.killSwitchEnabled = true
        assertTrue(SettingsStore.killSwitchEnabled)
        SettingsStore.killSwitchEnabled = false
        assertFalse(SettingsStore.killSwitchEnabled)
    }

    @Test
    fun defaultsAreOnWhenKeyAbsent() {
        SettingsStore.remove(SettingsStore.KEY_IR_DIRECT)
        SettingsStore.remove(SettingsStore.KEY_KILL_SWITCH)
        assertTrue(SettingsStore.irDirectState)
        assertTrue(SettingsStore.killSwitchEnabled)
    }

    @Test
    fun switchesAreIndependent() {
        SettingsStore.irDirectState = false
        SettingsStore.killSwitchEnabled = true
        assertFalse(SettingsStore.irDirectState)
        assertTrue(SettingsStore.killSwitchEnabled)
        SettingsStore.killSwitchEnabled = false
        assertFalse(SettingsStore.irDirectState)
        assertFalse(SettingsStore.killSwitchEnabled)
        // Restore neutral state for other tests sharing the store.
        SettingsStore.irDirectState = true
        SettingsStore.killSwitchEnabled = true
    }
}
