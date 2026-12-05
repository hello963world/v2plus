package com.hamkar.v2plus.ui

import com.hamkar.v2plus.types.Country

/**
 * Resolves the country flag for a server display name.
 *
 * A flag emoji is a pair of regional-indicator code points
 * (U+1F1E6..U+1F1FF). Each code point is a UTF-16 surrogate pair, so a
 * complete flag occupies four [Char]s — taking `substring(0, 2)` only
 * captures the first regional indicator and can never match the keys in
 * the country map. This resolver scans by code point instead, accepts a
 * flag anywhere in the name, removes it from the displayed text, and
 * falls back to a country-name/code match when no usable emoji exists.
 */
object FlagResolver {

    data class Result(
        val country: Country?,
        val displayName: String,
        val emoji: String?,
    )

    private const val REGIONAL_INDICATOR_FIRST = 0x1F1E6
    private const val REGIONAL_INDICATOR_LAST = 0x1F1FF

    private val aliases = mapOf(
        "GB" to listOf("United Kingdom", "Great Britain", "Britain", "UK"),
        "US" to listOf("United States", "America"),
        "AE" to listOf("United Arab Emirates", "Emirates"),
        "KR" to listOf("Korea"),
        "CZ" to listOf("Czechia"),
        "HK" to listOf("Hongkong"),
    )

    fun resolve(name: String, countries: Map<String, Country>): Result {
        val flag = findFlagEmoji(name)
        if (flag != null) {
            val displayName = cleanDisplayName(
                name.removeRange(flag.first, flag.last + 1),
            )
            val country = countries[flag.emoji]
            if (country != null) {
                return Result(country, displayName, flag.emoji)
            }
            // A valid but unsupported flag should not leak into the row
            // text; still try the remaining name/code fallback below.
            return Result(matchCountry(displayName, countries), displayName, flag.emoji)
        }

        return Result(matchCountry(name, countries), name.trim(), null)
    }

    private data class FlagMatch(val first: Int, val last: Int, val emoji: String)

    private fun findFlagEmoji(name: String): FlagMatch? {
        var index = 0
        while (index < name.length) {
            val firstCodePoint = Character.codePointAt(name, index)
            val firstLength = Character.charCount(firstCodePoint)
            if (firstCodePoint in REGIONAL_INDICATOR_FIRST..REGIONAL_INDICATOR_LAST) {
                val secondIndex = index + firstLength
                if (secondIndex < name.length) {
                    val secondCodePoint = Character.codePointAt(name, secondIndex)
                    if (secondCodePoint in REGIONAL_INDICATOR_FIRST..REGIONAL_INDICATOR_LAST) {
                        val endExclusive = secondIndex + Character.charCount(secondCodePoint)
                        return FlagMatch(
                            first = index,
                            last = endExclusive - 1,
                            emoji = name.substring(index, endExclusive),
                        )
                    }
                }
            }
            index += firstLength
        }
        return null
    }

    private fun matchCountry(name: String, countries: Map<String, Country>): Country? {
        data class Candidate(val country: Country, val matchLength: Int, val start: Int)

        val candidates = mutableListOf<Candidate>()
        for ((emoji, country) in countries) {
            val code = countryCode(emoji) ?: continue
            val names = listOf(country.name) + aliases[code].orEmpty()
            for (candidateName in names) {
                val match = Regex(
                    "(?<![A-Za-z])" + Regex.escape(candidateName) + "(?![A-Za-z])",
                    RegexOption.IGNORE_CASE,
                ).find(name)
                if (match != null) {
                    candidates += Candidate(country, candidateName.length, match.range.first)
                }
            }

            // Codes are deliberately case-sensitive: server names use
            // tokens such as "DE", "[DE]" or "DE-01", while matching a
            // lowercase code would turn ordinary words ("in", "us")
            // into false country matches.
            val codeMatch = Regex("(?<![A-Za-z])" + Regex.escape(code) + "(?![A-Za-z])")
                .find(name)
            if (codeMatch != null) {
                candidates += Candidate(country, code.length, codeMatch.range.first)
            }
        }

        // Prefer the most specific (longest) textual match; use the
        // earliest occurrence only to break ties deterministically.
        return candidates
            .sortedWith(compareByDescending<Candidate> { it.matchLength }.thenBy { it.start })
            .firstOrNull()
            ?.country
    }

    private fun countryCode(emoji: String): String? {
        val codePoints = emoji.codePoints().toArray()
        if (codePoints.size != 2 || codePoints.any {
                it !in REGIONAL_INDICATOR_FIRST..REGIONAL_INDICATOR_LAST
            }
        ) {
            return null
        }
        return codePoints
            .map { ('A'.code + (it - REGIONAL_INDICATOR_FIRST)).toChar() }
            .joinToString("")
    }

    private fun cleanDisplayName(name: String): String = name
        .replace(Regex("\\s+"), " ")
        .trim()
        .trim('-', '|', '•', '·', ':', '/', '\\')
        .trim()
}
