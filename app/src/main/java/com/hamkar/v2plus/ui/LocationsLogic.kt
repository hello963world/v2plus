package com.hamkar.v2plus.ui

import com.hamkar.v2plus.types.ServerConfig

/**
 * Pure presentation logic for the ExpressVPN-style VPN Locations
 * screen: Recommended/All tabs, search filtering, Fastest/Recent
 * sections, country grouping with expand/collapse, and ping quality.
 *
 * No Android dependencies so grouping/filtering is unit-testable on
 * the JVM (see LocationsLogicTest). The adapter supplies each
 * config's resolved country/brand text; indices always refer to
 * positions in AppState.configs so selection and ping updates keep
 * mapping to the real config even when a server appears in several
 * sections.
 */
object LocationsLogic {

    enum class Tab { RECOMMENDED, ALL }

    /** One config plus the display metadata grouping/search needs. */
    data class Entry(
        val index: Int,
        val config: ServerConfig,
        val countryName: String?,
        val searchText: String,
    )

    sealed class Row {
        /** Stable identity for DiffUtil/stable ids, unique per section. */
        abstract val key: String

        data class Header(
            val title: String,
            val trailing: String?,
        ) : Row() {
            override val key: String get() = "header:$title"
        }

        data class CountryHeader(
            val country: String,
            val count: Int,
            val expanded: Boolean,
            /** Representative config index (for the flag), -1 if none. */
            val flagIndex: Int,
        ) : Row() {
            override val key: String get() = "country:$country"
        }

        data class Server(
            val index: Int,
            val section: String,
        ) : Row() {
            override val key: String get() = "server:$section:$index"
        }

        data class Empty(val message: String) : Row() {
            override val key: String get() = "empty:$message"
        }
    }

    const val SECTION_FASTEST = "fastest"
    const val SECTION_RECENT = "recent"
    const val SECTION_POPULAR = "popular"
    const val SECTION_ALL = "all"
    const val SECTION_SEARCH = "search"
    const val SECTION_AUTO = "auto"

    const val OTHER_COUNTRY = "Other locations"
    const val FASTEST_LIMIT = 3
    const val RECENT_LIMIT = 3

    /** Ping quality label + signal bars, ExpressVPN style. */
    enum class Quality(val label: String, val bars: Int) {
        EXCELLENT("Excellent", 4),
        GOOD("Good", 3),
        FAIR("Fair", 2),
        POOR("Poor", 1),
        FAILED("Failed", 0),
        UNKNOWN("—", 0),
    }

    fun qualityLabel(pingVal: Long): String = qualityFor(pingVal).label

    fun qualityFor(pingVal: Long): Quality = when {
        pingVal < 0 -> Quality.FAILED
        pingVal == 0L -> Quality.UNKNOWN
        pingVal <= 100 -> Quality.EXCELLENT
        pingVal <= 200 -> Quality.GOOD
        pingVal <= 350 -> Quality.FAIR
        else -> Quality.POOR
    }

    /**
     * Build the row list for [tab]. [recentKeys] are
     * [com.hamkar.v2plus.data.RecentLocations] keys, most recent
     * first. [expandedCountries] controls country groups; in the All
     * tab groups default to expanded unless present in
     * [collapsedCountries]. A non-blank [query] overrides the tab
     * with a flat, ping-sorted result list.
     */
    fun buildRows(
        entries: List<Entry>,
        tab: Tab,
        query: String,
        recentKeys: List<String>,
        keyFor: (ServerConfig) -> String,
        expandedCountries: Set<String> = emptySet(),
        collapsedCountries: Set<String> = emptySet(),
        autoConnectName: String = "Auto Connect",
    ): List<Row> {
        val auto = entries.firstOrNull { it.config.name == autoConnectName }
        val servers = entries.filter { it.config.name != autoConnectName }

        val trimmed = query.trim()
        if (trimmed.isNotEmpty()) {
            val needle = trimmed.lowercase()
            val matches = servers
                .filter { it.searchText.lowercase().contains(needle) }
                .sortedWith(pingThenName)
            if (matches.isEmpty()) {
                return listOf(Row.Empty("No locations match \"$trimmed\""))
            }
            return listOf(Row.Header("Search results", "${matches.size}")) +
                matches.map { Row.Server(it.index, SECTION_SEARCH) }
        }

        if (servers.isEmpty()) {
            val rows = mutableListOf<Row>()
            if (auto != null) rows += Row.Server(auto.index, SECTION_AUTO)
            rows += Row.Empty("No locations yet — update your subscription")
            return rows
        }

        return when (tab) {
            Tab.RECOMMENDED -> buildRecommended(
                auto, servers, recentKeys, keyFor, expandedCountries,
            )
            Tab.ALL -> buildAll(auto, servers, collapsedCountries)
        }
    }

    private fun buildRecommended(
        auto: Entry?,
        servers: List<Entry>,
        recentKeys: List<String>,
        keyFor: (ServerConfig) -> String,
        expandedCountries: Set<String>,
    ): List<Row> {
        val rows = mutableListOf<Row>()

        // Fastest Servers: Auto Connect first (it picks the fastest),
        // then the lowest measured pings. Unmeasured servers only
        // fill the section when nothing has been pinged yet.
        rows += Row.Header("Fastest Servers", "Top $FASTEST_LIMIT (Rating)")
        if (auto != null) rows += Row.Server(auto.index, SECTION_FASTEST)
        val measured = servers.filter { it.config.pingVal > 0 }
            .sortedWith(pingThenName)
        val fastest = (measured.ifEmpty { servers.sortedWith(pingThenName) })
            .take(FASTEST_LIMIT)
        rows += fastest.map { Row.Server(it.index, SECTION_FASTEST) }

        // Recent Locations: last used, most recent first.
        val byKey = servers.associateBy { keyFor(it.config) }
        val recent = recentKeys.mapNotNull { byKey[it] }
            .distinctBy { it.index }
            .take(RECENT_LIMIT)
        if (recent.isNotEmpty()) {
            rows += Row.Header("Recent Locations", "Last $RECENT_LIMIT")
            rows += recent.map { Row.Server(it.index, SECTION_RECENT) }
        }

        // Most Popular: every location grouped by country, collapsed
        // until expanded (reference behaviour).
        rows += Row.Header("Most Popular", null)
        rows += countryRows(servers, SECTION_POPULAR) { country ->
            country in expandedCountries
        }
        return rows
    }

    private fun buildAll(
        auto: Entry?,
        servers: List<Entry>,
        collapsedCountries: Set<String>,
    ): List<Row> {
        val rows = mutableListOf<Row>()
        if (auto != null) rows += Row.Server(auto.index, SECTION_AUTO)
        rows += Row.Header("All Locations", "${servers.size}")
        rows += countryRows(servers, SECTION_ALL) { country ->
            country !in collapsedCountries
        }
        return rows
    }

    private fun countryRows(
        servers: List<Entry>,
        section: String,
        isExpanded: (String) -> Boolean,
    ): List<Row> {
        val groups = servers.groupBy { it.countryName ?: OTHER_COUNTRY }
        // Countries ordered by their best measured ping, then name;
        // "Other locations" always last.
        val ordered = groups.entries.sortedWith(
            compareBy<Map.Entry<String, List<Entry>>> {
                if (it.key == OTHER_COUNTRY) 1 else 0
            }.thenBy { entry ->
                entry.value.map { it.config.pingVal }
                    .filter { it > 0 }.minOrNull() ?: Long.MAX_VALUE
            }.thenBy { it.key.lowercase() },
        )
        val rows = mutableListOf<Row>()
        for ((country, members) in ordered) {
            val sorted = members.sortedWith(pingThenName)
            val expanded = isExpanded(country)
            rows += Row.CountryHeader(
                country = country,
                count = sorted.size,
                expanded = expanded,
                flagIndex = sorted.firstOrNull()?.index ?: -1,
            )
            if (expanded) {
                rows += sorted.map { Row.Server(it.index, section) }
            }
        }
        return rows
    }

    /** Measured pings first (ascending), then failed/unmeasured, then name. */
    private val pingThenName = compareBy<Entry> {
        when {
            it.config.pingVal > 0 -> 0
            it.config.pingVal == 0L -> 1
            else -> 2
        }
    }.thenBy {
        if (it.config.pingVal > 0) it.config.pingVal else Long.MAX_VALUE
    }.thenBy { it.config.name.lowercase() }
}
