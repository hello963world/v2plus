package com.hamkar.v2plus.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Audit F2 contract: the local proxy must bind loopback by default.
 * Runs against SettingsStore's in-memory fallback (same code path as
 * the MMKV-backed store), like SettingsStorePersistenceTest.
 *
 *  - the default proxy address is 127.0.0.1:20800;
 *  - LAN sharing defaults OFF under its own storage key and
 *    round-trips;
 *  - effectiveProxyAddr() forces loopback (keeping the port) while
 *    sharing is off — including for a persisted legacy 0.0.0.0
 *    address — and passes the configured address through when on.
 */
class NetSecSettingsTest {

    @Test
    fun defaultProxyAddrIsLoopback() {
        assertEquals("127.0.0.1:20800", SettingsStore.DEFAULT_PROXY_ADDR)
    }

    @Test
    fun lanSharingKeyAndDefault() {
        assertEquals("AllowLanSharing", SettingsStore.KEY_ALLOW_LAN_SHARING)
        SettingsStore.remove(SettingsStore.KEY_ALLOW_LAN_SHARING)
        assertFalse(SettingsStore.allowLanSharing)
    }

    @Test
    fun lanSharingRoundTripsBothWays() {
        SettingsStore.allowLanSharing = true
        assertTrue(SettingsStore.allowLanSharing)
        SettingsStore.allowLanSharing = false
        assertFalse(SettingsStore.allowLanSharing)
    }

    @Test
    fun effectiveAddrForcesLoopbackWhileSharingOff() {
        SettingsStore.allowLanSharing = false
        // A legacy persisted LAN address must not widen the bind.
        SettingsStore.proxyAddr = "0.0.0.0:20800"
        assertEquals("127.0.0.1:20800", SettingsStore.effectiveProxyAddr())
        // The configured port is kept; only the host is forced.
        SettingsStore.proxyAddr = "192.168.1.5:1080"
        assertEquals("127.0.0.1:1080", SettingsStore.effectiveProxyAddr())
    }

    @Test
    fun effectiveAddrPassesConfiguredAddrWhileSharingOn() {
        SettingsStore.allowLanSharing = true
        SettingsStore.proxyAddr = "0.0.0.0:20800"
        assertEquals("0.0.0.0:20800", SettingsStore.effectiveProxyAddr())
        SettingsStore.proxyAddr = "192.168.1.5:1080"
        assertEquals("192.168.1.5:1080", SettingsStore.effectiveProxyAddr())
        // Restore the safe defaults for other suites sharing the store.
        SettingsStore.allowLanSharing = false
        SettingsStore.proxyAddr = SettingsStore.DEFAULT_PROXY_ADDR
    }
}
