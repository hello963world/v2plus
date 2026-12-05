package com.hamkar.v2plus.data

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Developer Mode flag (Haruto: Logs is a developer surface and must
 * stay out of the bottom navigation until Developer Mode is on).
 *
 * The flag lives in [SettingsStore]; on the JVM the store runs on
 * its in-memory fallback, which these tests exercise the same way
 * the persisted MMKV path behaves (default, set, clear).
 */
class DeveloperModeTest {

    @After
    fun tearDown() {
        // Leave the shared in-memory store pristine for other suites.
        SettingsStore.remove(SettingsStore.KEY_DEVELOPER_MODE)
    }

    @Test
    fun developerMode_defaultsOff() {
        SettingsStore.remove(SettingsStore.KEY_DEVELOPER_MODE)
        assertFalse(SettingsStore.developerMode)
    }

    @Test
    fun developerMode_persistsOnAndOff() {
        SettingsStore.developerMode = true
        assertTrue(SettingsStore.developerMode)
        SettingsStore.developerMode = false
        assertFalse(SettingsStore.developerMode)
    }

    @Test
    fun developerMode_keysAreStable() {
        // The Settings screen binds its toggle by these names; the
        // settings-redesign work relies on them not changing.
        assertEquals("DeveloperMode", SettingsStore.KEY_DEVELOPER_MODE)
        assertEquals("developer_mode", SettingsStore.PREF_DEVELOPER_MODE)
    }
}
