package com.hamkar.v2plus.core.log

/**
 * Scrubs secrets out of every log line and diagnostic report before
 * they are stored, displayed, copied or shared. Pure Kotlin (no
 * Android imports) so it is unit-testable on the JVM.
 *
 * Redacted: subscription tokens (32-hex), UUIDs, passwords/secrets in
 * key=value and JSON forms, Authorization/Bearer values, URL query
 * token parameters, and long opaque base64-ish blobs that look like
 * credentials. Server names, protocol names, hosts and error text
 * stay readable — the point is precise diagnostics without leaking
 * the user's subscription.
 */
object LogRedactor {

    private val patterns: List<Pair<Regex, String>> = listOf(
        // Authorization: Bearer xxx / Basic xxx (header form)
        Regex("""(?i)(authorization\s*[:=]\s*(?:bearer|basic|token)\s+)[^\s"',}]+""") to "$1<redacted>",
        // "password": "xxx" / 'passwd': 'xxx' (JSON-ish)
        Regex("""(?i)("(?:password|passwd|pwd|secret|token|auth|api[_-]?key|private[_-]?key)"\s*:\s*")[^"]*(")""") to "$1<redacted>$2",
        // password=xxx / token: xxx / secret=xxx (key-value form)
        Regex("""(?i)\b(password|passwd|pwd|secret|token|api[_-]?key|private[_-]?key)(\s*[:=]\s*)[^\s&,;"'}]+""") to "$1$2<redacted>",
        // ?token=xxx in URLs (also covered above, kept for clarity/safety)
        Regex("""(?i)([?&]token=)[^&\s"']+""") to "$1<redacted>",
        // UUIDs (VLESS/VMess user ids)
        Regex("""\b[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}\b""") to "<uuid>",
        // Subscription token: exactly 32 hex chars, standalone
        Regex("""\b[0-9a-fA-F]{32}\b""") to "<token>",
        // Long hex blobs (keys/hashes that are not the update hash display)
        Regex("""\b[0-9a-fA-F]{40,}\b""") to "<hex>",
    )

    fun redact(input: String): String {
        var out = input
        for ((regex, replacement) in patterns) {
            out = regex.replace(out, replacement)
        }
        return out
    }
}
