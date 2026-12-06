package com.hamkar.v2plus.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TokenParserTest {

    private val token = "0123456789abcdef0123456789abcdef"
    private val other = "fedcba9876543210fedcba9876543210"

    @Test
    fun exactToken() {
        assertEquals(token, TokenParser.extract(token))
        assertTrue(TokenParser.isValid(token))
    }

    @Test
    fun whitespaceTrimmed() {
        assertEquals(token, TokenParser.extract("  $token\n"))
        assertEquals(token, TokenParser.extract("\t$token "))
        assertTrue(TokenParser.isValid(" $token "))
    }

    @Test
    fun uppercasePreserved() {
        val upper = token.uppercase()
        assertEquals(upper, TokenParser.extract(upper))
        assertTrue(TokenParser.isValid(upper))
    }

    @Test
    fun deepLink() {
        assertEquals(token, TokenParser.extract("v2plus://import/$token"))
        assertEquals(token, TokenParser.extract("v2plus://import/$token?ref=share"))
        assertEquals(token, TokenParser.extract("v2plus://$token"))
    }

    @Test
    fun urlQueryParam() {
        assertEquals(token, TokenParser.extract("https://example.com/sub?token=$token&x=1"))
    }

    @Test
    fun surroundingText() {
        assertEquals(token, TokenParser.extract("Your token is $token please keep it safe"))
        assertEquals(token, TokenParser.extract("token:$token"))
        assertEquals(token, TokenParser.extract("($token)"))
        assertEquals(token, TokenParser.extract("\"$token\""))
        assertEquals(token, TokenParser.extract("line one\n$token\nline three"))
    }

    @Test
    fun firstTokenWins() {
        assertEquals(token, TokenParser.extract("$token $other"))
    }

    @Test
    fun emptyAndNull() {
        assertEquals("", TokenParser.extract(null))
        assertEquals("", TokenParser.extract(""))
        assertEquals("", TokenParser.extract("   "))
        assertFalse(TokenParser.isValid(null))
        assertFalse(TokenParser.isValid(""))
    }

    @Test
    fun wrongLengthRejected() {
        assertEquals("", TokenParser.extract(token.dropLast(1))) // 31 hex
        assertEquals("", TokenParser.extract(token + "a")) // 33 hex run
        assertFalse(TokenParser.isValid(token.dropLast(1)))
        assertFalse(TokenParser.isValid(token + "a"))
    }

    @Test
    fun longerHexStringNotTruncated() {
        // A 64-hex hash must not yield its first 32 chars as a token.
        assertEquals("", TokenParser.extract(token + other))
        assertEquals("", TokenParser.extract("a".repeat(64)))
    }

    @Test
    fun nonHexRejected() {
        assertEquals("", TokenParser.extract("zzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzz"))
        assertEquals("", TokenParser.extract("no token here"))
        assertFalse(TokenParser.isValid("g".repeat(32)))
    }

    @Test
    fun tokenAfterLongerHexRunStillFound() {
        assertEquals(other, TokenParser.extract("${"a".repeat(40)} $other"))
    }

    @Test
    fun capInputTruncatesToLimit() {
        val huge = "x".repeat(TokenParser.MAX_INPUT_CHARS + 5000)
        assertEquals(TokenParser.MAX_INPUT_CHARS, TokenParser.capInput(huge).length)
        assertEquals("", TokenParser.capInput(null))
        assertEquals("abc", TokenParser.capInput("abc"))
    }

    @Test
    fun extractOfHugeNonTokenInputIsEmpty() {
        // A multi-MB clipboard blob must scan as "no token", bounded
        // by the cap, not by the payload size.
        assertEquals("", TokenParser.extract("x".repeat(1_000_000)))
        assertEquals("", TokenParser.extract("a".repeat(1_000_000)))
    }

    @Test
    fun extractFindsTokenWithinCapOfHugeInput() {
        val padded = "see $token " + "x".repeat(200_000)
        assertEquals(token, TokenParser.extract(padded))
    }

    @Test
    fun extractIgnoresTokenBeyondCap() {
        // Defence-in-depth trade-off, pinned: a token buried past
        // the ~64 KB cap is not extracted (real imports carry the
        // token within a few KB of wrapping text at most).
        val buried = "x".repeat(TokenParser.MAX_INPUT_CHARS + 100) + " " + token
        assertEquals("", TokenParser.extract(buried))
    }
}
