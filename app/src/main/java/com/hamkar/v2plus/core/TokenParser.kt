package com.hamkar.v2plus.core

import java.util.regex.Pattern

/** A subscription token is exactly 32 hex characters, found anywhere in the input text. */
object TokenParser {

    private val pattern: Pattern = Pattern.compile("[0-9a-fA-F]{32}")

    /** Returns the first token found in [text], or an empty string when there is none. */
    fun extract(text: String?): String {
        if (text.isNullOrEmpty()) return ""
        val matcher = pattern.matcher(text)
        return if (matcher.find()) matcher.group() else ""
    }
}
