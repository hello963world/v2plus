package com.hamkar.v2plus.ui

import com.hamkar.v2plus.types.Country
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class FlagResolverTest {

    private val iran = Country(101, "Iran")
    private val germany = Country(102, "Germany")
    private val england = Country(103, "England")
    private val countries = mapOf(
        "🇮🇷" to iran,
        "🇩🇪" to germany,
        "🇬🇧" to england,
    )

    @Test
    fun resolve_leadingIranFlag_usesCompleteRegionalIndicatorPair() {
        val result = FlagResolver.resolve("🇮🇷 Tehran 01", countries)

        assertSame(iran, result.country)
        assertEquals("🇮🇷", result.emoji)
        assertEquals("Tehran 01", result.displayName)
    }

    @Test
    fun resolve_leadingGermanyFlag_stripsEmojiFromDisplayName() {
        val result = FlagResolver.resolve("🇩🇪 Frankfurt", countries)

        assertSame(germany, result.country)
        assertEquals("🇩🇪", result.emoji)
        assertEquals("Frankfurt", result.displayName)
    }

    @Test
    fun resolve_flagAfterWhitespaceAndPrefix_isFound() {
        val result = FlagResolver.resolve("  Premium 🇩🇪 Berlin", countries)

        assertSame(germany, result.country)
        assertEquals("Premium Berlin", result.displayName)
    }

    @Test
    fun resolve_noEmoji_fallsBackToCountryName() {
        val result = FlagResolver.resolve("Germany - Frankfurt 02", countries)

        assertSame(germany, result.country)
        assertNull(result.emoji)
        assertEquals("Germany - Frankfurt 02", result.displayName)
    }

    @Test
    fun resolve_noEmoji_fallsBackToCountryCodeAndAlias() {
        assertSame(germany, FlagResolver.resolve("[DE] Frankfurt", countries).country)
        assertSame(england, FlagResolver.resolve("United Kingdom London", countries).country)
    }

    @Test
    fun resolve_noCountrySignal_returnsUnknown() {
        val result = FlagResolver.resolve("Premium Server 01", countries)

        assertNull(result.country)
        assertNull(result.emoji)
        assertEquals("Premium Server 01", result.displayName)
    }

    @Test
    fun resolve_unsupportedFlag_isStrippedAndNameFallbackStillRuns() {
        val result = FlagResolver.resolve("🇯🇵 Germany relay", countries)

        assertSame(germany, result.country)
        assertEquals("🇯🇵", result.emoji)
        assertEquals("Germany relay", result.displayName)
    }
}
