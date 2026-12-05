package com.hamkar.v2plus.ui

/** Pure home-screen formatting (unit-testable, no Android deps). */
object HomeLogic {
    /** Elapsed seconds -> HH:MM:SS (hours may exceed 99). */
    fun formatElapsed(totalSeconds: Long): String {
        val s = totalSeconds.coerceAtLeast(0)
        return "%02d:%02d:%02d".format(s / 3600, (s % 3600) / 60, s % 60)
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

/** ExpressVPN-style ping quality wording. */
object PingQuality {
    fun qualityLabel(pingMs: Long): String = when {
        pingMs < 0 -> "Unavailable"
        pingMs <= 80 -> "Excellent"
        pingMs <= 180 -> "Good"
        pingMs <= 350 -> "Fair"
        else -> "Poor"
    }
}
