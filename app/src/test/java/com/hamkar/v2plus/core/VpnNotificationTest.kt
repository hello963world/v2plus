package com.hamkar.v2plus.core

import org.junit.Assert.assertEquals
import org.junit.Test

class VpnNotificationTest {

    @Test
    fun formatBytesScales() {
        assertEquals("0 B", VpnNotification.formatBytes(0))
        assertEquals("512 B", VpnNotification.formatBytes(512))
        assertEquals("1.0 KB", VpnNotification.formatBytes(1024))
        assertEquals("1.5 KB", VpnNotification.formatBytes(1536))
        assertEquals("9.8 MB", VpnNotification.formatBytes(10_276_044))
        assertEquals("123 MB", VpnNotification.formatBytes(129_000_000))
        assertEquals("1.4 GB", VpnNotification.formatBytes(1_503_238_554))
        assertEquals("0 B", VpnNotification.formatBytes(-5))
    }

    @Test
    fun formatRateAppendsPerSecond() {
        assertEquals("0 B/s", VpnNotification.formatRate(0))
        assertEquals("128 KB/s", VpnNotification.formatRate(131_072))
        assertEquals("3.2 MB/s", VpnNotification.formatRate(3_355_443))
    }

    @Test
    fun titleFallsBackToAppName() {
        assertEquals("🇫🇮 FI - Private", VpnNotification.title("🇫🇮 FI - Private"))
        assertEquals("V2PLUS", VpnNotification.title(""))
        assertEquals("V2PLUS", VpnNotification.title("   "))
    }

    @Test
    fun connectedTextShowsSpeedsAndTotals() {
        val traffic = VpnNotification.Traffic(
            uplinkRate = 131_072,
            downlinkRate = 3_355_443,
            uplinkTotal = 220_200_960,
            downlinkTotal = 1_503_238_554,
            available = true,
        )
        assertEquals(
            "↓ 3.2 MB/s  ↑ 128 KB/s  ·  ↓ 1.4 GB  ↑ 210 MB",
            VpnNotification.contentText(VpnNotification.State.Connected, traffic),
        )
        assertEquals(
            "Download: 3.2 MB/s (1.4 GB total)\nUpload: 128 KB/s (210 MB total)",
            VpnNotification.bigText(VpnNotification.State.Connected, traffic),
        )
    }

    @Test
    fun connectedWithoutStatsIsPlain() {
        assertEquals(
            "Connected",
            VpnNotification.contentText(
                VpnNotification.State.Connected, VpnNotification.Traffic()
            ),
        )
    }

    @Test
    fun stateTexts() {
        val none = VpnNotification.Traffic()
        assertEquals(
            "Connecting…",
            VpnNotification.contentText(VpnNotification.State.Connecting, none),
        )
        assertEquals(
            "Kill switch: tunnel dropped, traffic blocked",
            VpnNotification.contentText(VpnNotification.State.Blocked, none),
        )
        assertEquals(
            "Connection failed: invalid config",
            VpnNotification.contentText(VpnNotification.State.Error, none, "invalid config"),
        )
        assertEquals(
            "Connection failed",
            VpnNotification.contentText(VpnNotification.State.Error, none, null),
        )
    }

    @Test
    fun rateBetweenHandlesResetsAndBadIntervals() {
        assertEquals(1000L, VpnNotification.rateBetween(0, 1000, 1000))
        assertEquals(2000L, VpnNotification.rateBetween(5000, 7000, 1000))
        assertEquals(0L, VpnNotification.rateBetween(7000, 100, 1000))
        assertEquals(0L, VpnNotification.rateBetween(0, 1000, 0))
        assertEquals(0L, VpnNotification.rateBetween(0, 1000, -10))
    }
}
