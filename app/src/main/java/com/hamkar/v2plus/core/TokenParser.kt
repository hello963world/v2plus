package com.hamkar.v2plus.core

import java.util.regex.Pattern

/**
 * A subscription token is exactly 32 hex characters.
 *
 * Import sources (deep link, QR code, clipboard, manual paste) rarely
 * carry the bare token: it arrives inside `v2plus://import/<token>`,
 * a `?token=` URL, or surrounding message text. [extract] therefore
 * finds a token anywhere in the input — but only as a standalone run:
 * a 32-hex substring of a longer hex string (a hash, a longer id) is
 * not a token and must not be silently truncated into one.
 */
object TokenParser {

    /** Whole-input token (after trimming). */
    private val exact: Pattern = Pattern.compile("[0-9a-fA-F]{32}")

    /**
     * Token not glued to other hex characters on either side. The
     * lookarounds reject 33+ hex runs while still allowing the token
     * to sit against punctuation (`import/<token>`, `token=<token>`,
     * `"<token>"`, `(<token>)`) or whitespace/newlines.
     */
    private val embedded: Pattern =
        Pattern.compile("(?<![0-9a-fA-F])[0-9a-fA-F]{32}(?![0-9a-fA-F])")

    /** True when [token] is exactly a 32-hex subscription token. */
    fun isValid(token: String?): Boolean =
        token != null && exact.matcher(token.trim()).matches()

    /**
     * Returns the first standalone token found in [text] (case
     * preserved), or an empty string when there is none.
     */
    fun extract(text: String?): String {
        if (text.isNullOrBlank()) return ""
        val trimmed = text.trim()
        if (exact.matcher(trimmed).matches()) return trimmed
        val matcher = embedded.matcher(text)
        return if (matcher.find()) matcher.group() else ""
    }
}
