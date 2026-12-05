package com.hamkar.v2plus.ui

import com.hamkar.v2plus.data.RecentLocations
import com.hamkar.v2plus.types.ServerConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LocationsLogicTest {

    private fun entry(
        index: Int,
        name: String,
        country: String?,
        ping: Long,
        brand: String = "",
    ): LocationsLogic.Entry {
        val config = ServerConfig(name, "{}-$index").apply { pingVal = ping }
        return LocationsLogic.Entry(
            index = index,
            config = config,
            countryName = country,
            searchText = "$name ${country.orEmpty()} $brand",
        )
    }

    private fun entries() = listOf(
        entry(0, "Auto Connect", null, 0),
        entry(1, "DE Frankfurt", "Germany", 40, "Hetzner"),
        entry(2, "DE Berlin", "Germany", 90),
        entry(3, "US New York", "United States", 120),
        entry(4, "GB London", "United Kingdom", 60),
        entry(5, "Mystery", null, -1),
        entry(6, "FI Helsinki", "Finland", 0),
    )

    private fun serverIndices(rows: List<LocationsLogic.Row>, section: String) =
        rows.filterIsInstance<LocationsLogic.Row.Server>()
            .filter { it.section == section }
            .map { it.index }

    @Test
    fun recommended_fastestRecentPopularSections() {
        val list = entries()
        val recent = listOf(
            RecentLocations.keyFor(list[3].config),
            RecentLocations.keyFor(list[1].config),
        )
        val rows = LocationsLogic.buildRows(
            list, LocationsLogic.Tab.RECOMMENDED, "", recent,
            keyFor = { RecentLocations.keyFor(it) },
        )
        val headers = rows.filterIsInstance<LocationsLogic.Row.Header>()
            .map { it.title }
        assertEquals(
            listOf("Fastest Servers", "Recent Locations", "Most Popular"),
            headers,
        )
        // Auto Connect first, then lowest measured pings.
        assertEquals(
            listOf(0, 1, 4, 2),
            serverIndices(rows, LocationsLogic.SECTION_FASTEST),
        )
        assertEquals(
            listOf(3, 1),
            serverIndices(rows, LocationsLogic.SECTION_RECENT),
        )
        // Popular groups collapsed by default.
        assertTrue(serverIndices(rows, LocationsLogic.SECTION_POPULAR).isEmpty())
        val countries = rows.filterIsInstance<LocationsLogic.Row.CountryHeader>()
        assertEquals("Other locations", countries.last().country)
        assertEquals(2, countries.first { it.country == "Germany" }.count)
    }

    @Test
    fun recommended_expandedCountryShowsServers() {
        val rows = LocationsLogic.buildRows(
            entries(), LocationsLogic.Tab.RECOMMENDED, "", emptyList(),
            keyFor = { RecentLocations.keyFor(it) },
            expandedCountries = setOf("Germany"),
        )
        assertEquals(
            listOf(1, 2),
            serverIndices(rows, LocationsLogic.SECTION_POPULAR),
        )
        // No recent section when nothing was used yet.
        assertTrue(
            rows.filterIsInstance<LocationsLogic.Row.Header>()
                .none { it.title == "Recent Locations" },
        )
    }

    @Test
    fun all_groupedExpandedByDefault_collapseWorks() {
        val rows = LocationsLogic.buildRows(
            entries(), LocationsLogic.Tab.ALL, "", emptyList(),
            keyFor = { RecentLocations.keyFor(it) },
            collapsedCountries = setOf("Germany"),
        )
        val all = serverIndices(rows, LocationsLogic.SECTION_ALL)
        assertTrue(3 in all && 4 in all && 6 in all)
        assertTrue(1 !in all && 2 !in all)
        // Auto Connect pinned above the groups.
        assertEquals(0, (rows.first() as LocationsLogic.Row.Server).index)
    }

    @Test
    fun search_filtersByNameCountryBrand_sortedByPing() {
        val byCountry = LocationsLogic.buildRows(
            entries(), LocationsLogic.Tab.RECOMMENDED, "germany", emptyList(),
            keyFor = { RecentLocations.keyFor(it) },
        )
        assertEquals(
            listOf(1, 2),
            serverIndices(byCountry, LocationsLogic.SECTION_SEARCH),
        )
        val byBrand = LocationsLogic.buildRows(
            entries(), LocationsLogic.Tab.ALL, "hetzner", emptyList(),
            keyFor = { RecentLocations.keyFor(it) },
        )
        assertEquals(
            listOf(1),
            serverIndices(byBrand, LocationsLogic.SECTION_SEARCH),
        )
        val none = LocationsLogic.buildRows(
            entries(), LocationsLogic.Tab.ALL, "atlantis", emptyList(),
            keyFor = { RecentLocations.keyFor(it) },
        )
        assertTrue(none.single() is LocationsLogic.Row.Empty)
    }

    @Test
    fun quality_thresholdsAndBars() {
        assertEquals(LocationsLogic.Quality.EXCELLENT, LocationsLogic.qualityFor(42))
        assertEquals(4, LocationsLogic.qualityFor(100).bars)
        assertEquals(LocationsLogic.Quality.GOOD, LocationsLogic.qualityFor(150))
        assertEquals(LocationsLogic.Quality.FAIR, LocationsLogic.qualityFor(300))
        assertEquals(LocationsLogic.Quality.POOR, LocationsLogic.qualityFor(900))
        assertEquals(LocationsLogic.Quality.FAILED, LocationsLogic.qualityFor(-1))
        assertEquals(LocationsLogic.Quality.UNKNOWN, LocationsLogic.qualityFor(0))
    }

    @Test
    fun recentLocations_recordEncodeDecode() {
        val a = ServerConfig("A", "{}")
        val b = ServerConfig("B", "{}")
        var keys = RecentLocations.record(emptyList(), RecentLocations.keyFor(a))
        keys = RecentLocations.record(keys, RecentLocations.keyFor(b))
        keys = RecentLocations.record(keys, RecentLocations.keyFor(a))
        assertEquals(
            listOf(RecentLocations.keyFor(a), RecentLocations.keyFor(b)),
            keys,
        )
        assertEquals(keys, RecentLocations.decode(RecentLocations.encode(keys)))
        assertEquals(emptyList<String>(), RecentLocations.decode(null))
    }

    @Test
    fun duplicateSections_fastestAndRecentShareIndex() {
        // Regression (click-through QA defect 1): a fast server that
        // was also recently used must appear as a selectable server
        // row in BOTH sections, carrying the same config index.
        val list = entries()
        val rows = LocationsLogic.buildRows(
            list, LocationsLogic.Tab.RECOMMENDED, "",
            listOf(RecentLocations.keyFor(list[1].config)),
            keyFor = { RecentLocations.keyFor(it) },
        )
        // Index 1 (DE Frankfurt, 40 ms) is the fastest measured and
        // the recorded recent location.
        assertEquals(listOf(1), serverIndices(rows, LocationsLogic.SECTION_FASTEST)
            .filter { it == 1 })
        assertEquals(listOf(1), serverIndices(rows, LocationsLogic.SECTION_RECENT))
    }

    @Test
    fun countryExpandCollapse_changesRowCount() {
        // Regression (click-through QA defect 2): expanding a
        // collapsed country group must add its server rows, and
        // collapsing must remove them again.
        val list = entries()
        val collapsed = LocationsLogic.buildRows(
            list, LocationsLogic.Tab.RECOMMENDED, "", emptyList(),
            keyFor = { RecentLocations.keyFor(it) },
        )
        val expanded = LocationsLogic.buildRows(
            list, LocationsLogic.Tab.RECOMMENDED, "", emptyList(),
            keyFor = { RecentLocations.keyFor(it) },
            expandedCountries = setOf("Germany"),
        )
        assertTrue(
            "expand must add rows: ${collapsed.size} -> ${expanded.size}",
            expanded.size > collapsed.size,
        )
        assertEquals(
            listOf(1, 2),
            serverIndices(expanded, LocationsLogic.SECTION_POPULAR),
        )
        assertEquals(
            emptyList<Int>(),
            serverIndices(collapsed, LocationsLogic.SECTION_POPULAR),
        )
    }

    @Test
    fun searchNoMatch_singleEmptyRow() {
        // Regression (click-through QA defect 3): a search with no
        // matches yields exactly one row — the empty-state row.
        val rows = LocationsLogic.buildRows(
            entries(), LocationsLogic.Tab.RECOMMENDED, "zzzz-no-match",
            emptyList(), keyFor = { RecentLocations.keyFor(it) },
        )
        assertEquals(1, rows.size)
        assertTrue(rows.single() is LocationsLogic.Row.Empty)
    }

    @Test
    fun emptyList_autoConnectPlusEmptyRow() {
        val rows = LocationsLogic.buildRows(
            listOf(entry(0, "Auto Connect", null, 0)),
            LocationsLogic.Tab.RECOMMENDED, "", emptyList(),
            keyFor = { RecentLocations.keyFor(it) },
        )
        assertEquals(2, rows.size)
        assertTrue(rows[1] is LocationsLogic.Row.Empty)
    }
}
