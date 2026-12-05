package com.hamkar.v2plus.core

/**
 * Pure validation/normalization for user-editable settings.
 *
 * The settings screen previously saved any non-empty proxy address
 * verbatim, so a typo ("abc", "1.2.3.4:99999", "socks5://…") was
 * persisted and only surfaced later as a connect failure. Every
 * value is now validated at entry and again on read (self-healing
 * a bad value persisted by an older build).
 */
object SettingsValidation {

    /** Parsed local SOCKS listen address. */
    data class ProxyAddr(val host: String, val port: Int) {
        override fun toString(): String = "$host:$port"
    }

    /**
     * Parse "host:port" where host is an IPv4 literal or a hostname
     * (including the 0.0.0.0 / 127.0.0.1 listen forms) and port is
     * 1..65535. Returns null for anything else: missing/extra
     * colons, scheme or path, whitespace inside, empty labels,
     * out-of-range octets/port. IPv6 literals are rejected — the
     * dispatcher splits on ':' and the Go points bind host:port,
     * so an IPv6 listen address cannot work end to end today.
     */
    fun parseProxyAddr(raw: String?): ProxyAddr? {
        val value = raw?.trim().orEmpty()
        if (value.isEmpty()) return null
        if (value.any { it.isWhitespace() }) return null
        val parts = value.split(":")
        if (parts.size != 2) return null
        val host = parts[0]
        val portText = parts[1]
        if (!isValidHost(host)) return null
        if (portText.isEmpty() || !portText.all { it.isDigit() }) return null
        val port = portText.toIntOrNull() ?: return null
        if (port !in 1..65535) return null
        return ProxyAddr(host.lowercase(), port)
    }

    /** Normalized "host:port" or null when invalid. */
    fun normalizeProxyAddr(raw: String?): String? = parseProxyAddr(raw)?.toString()

    private fun isValidHost(host: String): Boolean {
        if (host.isEmpty() || host.length > 253) return false
        if (host.startsWith(".") || host.endsWith(".") || host.contains("..")) return false
        // IPv4 literal: four numeric labels, each 0..255.
        val labels = host.split(".")
        if (labels.all { it.isNotEmpty() && it.all { c -> c.isDigit() } }) {
            return labels.size == 4 && labels.all { (it.toIntOrNull() ?: -1) in 0..255 }
        }
        // Hostname: letters/digits/hyphens per label, no leading or
        // trailing hyphen.
        return labels.all { label ->
            label.isNotEmpty() && label.length <= 63 &&
                !label.startsWith("-") && !label.endsWith("-") &&
                label.all { it.isLetterOrDigit() || it == '-' }
        }
    }

    // -- DNS mode (subscription fetch resolver, see core/subscription.go) --

    const val DNS_ISP = 0
    const val DNS_GOOGLE = 1
    const val DNS_CLOUDFLARE = 2

    /** Clamp any persisted/entered value to a known DNS mode. */
    fun sanitizeDnsMode(mode: Int): Int =
        if (mode in DNS_ISP..DNS_CLOUDFLARE) mode else DNS_ISP

    fun dnsModeLabel(mode: Int): String = when (sanitizeDnsMode(mode)) {
        DNS_GOOGLE -> "Google (8.8.8.8)"
        DNS_CLOUDFLARE -> "Cloudflare (1.1.1.1)"
        else -> "ISP / system"
    }
}
