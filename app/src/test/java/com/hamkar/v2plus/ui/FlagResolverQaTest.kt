package com.hamkar.v2plus.ui

import com.hamkar.v2plus.types.Country
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * QA edge cases complementing FlagResolverTest.
 *
 * Regression context: ConfigAdapter used to take name.substring(0, 2)
 * as the flag emoji. A flag is TWO regional-indicator code points
 * (4 UTF-16 chars), so that never matched AppState.countries keys and
 * every server showed the unknown-country flag.
 */
class FlagResolverQaTest {

    private val iran = Country(101, "Iran")
    private val germany = Country(102, "Germany")
    private val countries = hashMapOf("🇮🇷" to iran, "🇩🇪" to germany)

    @Test
    fun flagMidName_resolvesAndCleansName() {
        val r = FlagResolver.resolve("Server 🇮🇷 02", countries)
        assertEquals(iran, r.country)
        assertEquals("Server 02", r.displayName)
        assertEquals("🇮🇷", r.emoji)
    }

    @Test
    fun lowercaseCode_isNotACountry() {
        // "in"/"us" as ordinary words must not become countries.
        val r = FlagResolver.resolve("log in us please", countries)
        assertNull(r.country)
        assertNull(r.emoji)
    }

    @Test
    fun singleRegionalIndicator_isNotAFlag() {
        val lone = "\uD83C\uDDE9" // half a flag (🇩 alone)
        val r = FlagResolver.resolve("$lone Server", countries)
        assertNull(r.emoji)
        assertNull(r.country)
    }

    @Test
    fun emptyAndBlankNames_areSafe() {
        assertNull(FlagResolver.resolve("", countries).country)
        assertEquals("", FlagResolver.resolve("", countries).displayName)
        assertNull(FlagResolver.resolve("   ", countries).country)
    }

    @Test
    fun flagOnlyName_displayNameEmpty() {
        val r = FlagResolver.resolve("🇩🇪", countries)
        assertEquals(germany, r.country)
        assertEquals("", r.displayName)
    }

    @Test
    fun unknownCountryName_noFalsePositive() {
        val r = FlagResolver.resolve("Mystery Server 01", countries)
        assertNull(r.country)
        assertEquals("Mystery Server 01", r.displayName)
    }
}
