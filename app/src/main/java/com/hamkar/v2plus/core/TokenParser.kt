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

    /**
     * Hard cap on input length for token extraction (~64 KB).
     *
     * The token is 32 characters; anything beyond a few KB is
     * wrapping text. Clipboard/deep-link input is unbounded, and
     * running the scan — or worse, laying the text out in an
     * EditText — over a multi-MB paste on the main thread can jank
     * or ANR the UI. Callers cap with [capInput] before use and
     * [extract] caps again internally as a backstop, so no entry
     * point can feed an unbounded string into the scan.
     */
    const val MAX_INPUT_CHARS: Int = 64 * 1024

    /** Truncates [text] to at most [MAX_INPUT_CHARS] characters. */
    fun capInput(text: String?): String =
        if (text == null || text.length <= MAX_INPUT_CHARS) {
            text.orEmpty()
        } else {
            text.substring(0, MAX_INPUT_CHARS)
        }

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
        val capped = capInput(text)
        val trimmed = capped.trim()
        if (exact.matcher(trimmed).matches()) return trimmed
        val matcher = embedded.matcher(capped)
        return if (matcher.find()) matcher.group() else ""
    }
}
