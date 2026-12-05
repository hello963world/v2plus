package com.hamkar.v2plus.core

import java.util.Locale

/**
 * Pure logic for the VPN foreground-service notification: traffic
 * formatting and per-state title/text composition. Kept free of
 * Android types so it is unit-testable on the JVM; CoreDispatcher
 * owns the actual NotificationCompat building and lifecycle.
 */
object VpnNotification {

    /** Notification presentation states, mapped from dispatcher status. */
    enum class State { Connecting, Connected, Blocked, Error }

    /**
     * One traffic sample. Rates are bytes/second; totals are session
     * bytes. [available] is false when no stats source has produced
     * data yet (the notification then shows a plain "Connected").
     */
    data class Traffic(
        val uplinkRate: Long = 0,
        val downlinkRate: Long = 0,
        val uplinkTotal: Long = 0,
        val downlinkTotal: Long = 0,
        val available: Boolean = false,
    )

    /** Human-readable byte count: "0 B", "512 B", "1.5 KB", "2.3 MB", "4.1 GB". */
    fun formatBytes(bytes: Long): String {
        if (bytes < 0) return "0 B"
        if (bytes < 1024) return "$bytes B"
        val units = arrayOf("KB", "MB", "GB", "TB")
        var value = bytes.toDouble()
        var unit = -1
        while (value >= 1024.0 && unit < units.lastIndex) {
            value /= 1024.0
            unit++
        }
        // One decimal below 100, none above, so the text width stays
        // stable in the notification ("9.8 MB", "123 MB").
        val formatted = if (value < 100.0) {
            String.format(Locale.US, "%.1f", value)
        } else {
            String.format(Locale.US, "%.0f", value)
        }
        return "$formatted ${units[unit]}"
    }

    /** Human-readable rate: "0 B/s", "12.4 KB/s", "3.2 MB/s". */
    fun formatRate(bytesPerSecond: Long): String = formatBytes(bytesPerSecond) + "/s"

    /** Title: the selected config name (flag emoji kept), or the app name. */
    fun title(profileName: String): String =
        profileName.trim().ifEmpty { "V2PLUS" }

    /**
     * One-line content text per state. Connected shows live speeds
     * and session totals, e.g.
     * "↓ 3.2 MB/s  ↑ 128 KB/s  ·  ↓ 1.4 GB  ↑ 210 MB".
     */
    fun contentText(state: State, traffic: Traffic, errorMessage: String? = null): String =
        when (state) {
            State.Connecting -> "Connecting…"
            State.Blocked -> "Kill switch: tunnel dropped, traffic blocked"
            State.Error -> {
                val detail = errorMessage?.trim().orEmpty()
                if (detail.isEmpty()) "Connection failed" else "Connection failed: $detail"
            }
            State.Connected -> if (!traffic.available) {
                "Connected"
            } else {
                "↓ ${formatRate(traffic.downlinkRate)}  " +
                    "↑ ${formatRate(traffic.uplinkRate)}  ·  " +
                    "↓ ${formatBytes(traffic.downlinkTotal)}  " +
                    "↑ ${formatBytes(traffic.uplinkTotal)}"
            }
        }

    /** Expanded (big-text) body: speeds and totals on separate lines. */
    fun bigText(state: State, traffic: Traffic, errorMessage: String? = null): String =
        if (state == State.Connected && traffic.available) {
            "Download: ${formatRate(traffic.downlinkRate)} " +
                "(${formatBytes(traffic.downlinkTotal)} total)\n" +
                "Upload: ${formatRate(traffic.uplinkRate)} " +
                "(${formatBytes(traffic.uplinkTotal)} total)"
        } else {
            contentText(state, traffic, errorMessage)
        }

    /**
     * Rate from two cumulative counters. Counter resets (core
     * restart, device reboot) and non-positive intervals yield 0
     * instead of a bogus spike.
     */
    fun rateBetween(previousTotal: Long, currentTotal: Long, elapsedMs: Long): Long {
        if (elapsedMs <= 0 || currentTotal < previousTotal) return 0
        return (currentTotal - previousTotal) * 1000 / elapsedMs
    }
}
