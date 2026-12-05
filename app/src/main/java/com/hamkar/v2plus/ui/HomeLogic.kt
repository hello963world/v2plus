package com.hamkar.v2plus.ui

/** Pure home-screen formatting (unit-testable, no Android deps). */
object HomeLogic {
    /** Elapsed seconds -> HH:MM:SS (hours may exceed 99). */
    fun formatElapsed(totalSeconds: Long): String {
        val s = totalSeconds.coerceAtLeast(0)
        return "%02d:%02d:%02d".format(s / 3600, (s % 3600) / 60, s % 60)
    }

    /**
     * Weekly protected time -> ExpressVPN-style compact value:
     * "<1h" under an hour, otherwise hours with at most one decimal
     * ("3h", "2.5h"); days fold into hours ("49h").
     */
    fun formatProtected(totalSeconds: Long): String {
        val s = totalSeconds.coerceAtLeast(0)
        if (s < 3600) return "<1h"
        val hours = s / 3600.0
        return if (hours % 1.0 == 0.0) "${hours.toLong()}h"
        else "%.1fh".format(hours)
    }

    /** Bytes -> compact human size, e.g. 1.4 GB. */
    fun formatBytes(bytes: Long): String {
        val b = bytes.coerceAtLeast(0).toDouble()
        val units = arrayOf("B", "KB", "MB", "GB", "TB")
        var value = b
        var unit = 0
        while (value >= 1024 && unit < units.lastIndex) {
            value /= 1024
            unit++
        }
        return if (unit == 0) "${value.toLong()} B"
        else "%.1f %s".format(value, units[unit])
    }
}

/**
 * ExpressVPN-style ping quality wording. Single source of truth:
 * delegates to [LocationsLogic.qualityFor] so a given ping maps to
 * the same label everywhere in the app (design spec D17 — the old
 * second table here, ≤80/≤180/≤350, disagreed with LocationsLogic's
 * ≤100/≤200/≤350).
 */
object PingQuality {
    fun qualityLabel(pingMs: Long): String = LocationsLogic.qualityLabel(pingMs)
}
