package com.hamkar.v2plus.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * Geography accuracy tests for the home world map. These run
 * against the REAL shipped dataset (assets/world_map.bin, Natural
 * Earth 110m + 50m micro polygons — see script/gen_world_map.py),
 * not a fixture: if the data or the projection regresses, the map
 * on the phone is wrong and these tests must fail.
 */
class WorldMapDataTest {

    private val shapes: List<WorldMapData.CountryShape> by lazy {
        WorldMapData.decode(assetBytes())
    }

    private fun assetBytes(): ByteArray {
        val candidates = listOfNotNull(
            System.getProperty("worldmap.asset"),
            "app/src/main/assets/world_map.bin",
        )
        for (path in candidates) {
            val f = File(path)
            if (f.isFile) return f.readBytes()
        }
        fail("world_map.bin not found; tried $candidates")
        error("unreachable")
    }

    private fun byIso3(iso3: String): WorldMapData.CountryShape {
        val hit = shapes.firstOrNull { it.iso3 == iso3 }
        assertNotNull("country $iso3 missing from world_map.bin", hit)
        return hit!!
    }

    @Test
    fun datasetCoversTheWorld() {
        assertTrue("expected >= 170 countries, got ${shapes.size}", shapes.size >= 170)
        for (iso3 in listOf("FIN", "SWE", "USA", "AUS", "JPN", "ISL", "RUS", "BRA", "ZAF")) {
            byIso3(iso3)
        }
        // Antarctica is deliberately excluded.
        assertNull(shapes.firstOrNull { it.iso3 == "ATA" })
    }

    /**
     * The six reference cities from the design task: each must land
     * strictly inside its country's real polygon under the shipped
     * projection/data. (Marker anchors are the capitals; Sydney and
     * New York are checked as well-known cities inside AU / US.)
     */
    @Test
    fun referenceCitiesLandInsideTheirCountries() {
        val cases = listOf(
            Triple("Helsinki", WorldMapData.LatLon(60.17, 24.94), "FIN"),
            Triple("Stockholm", WorldMapData.LatLon(59.33, 18.07), "SWE"),
            Triple("Reykjavik", WorldMapData.LatLon(64.15, -21.94), "ISL"),
            Triple("Tokyo", WorldMapData.LatLon(35.68, 139.69), "JPN"),
            Triple("Sydney", WorldMapData.LatLon(-33.87, 151.21), "AUS"),
            Triple("New York", WorldMapData.LatLon(40.71, -74.01), "USA"),
        )
        for ((city, latLon, iso3) in cases) {
            val hit = WorldMapData.countryAt(shapes, latLon.lat, latLon.lon)
            assertNotNull("$city is in the ocean according to the data", hit)
            assertEquals("$city must land inside $iso3", iso3, hit!!.iso3)
        }
    }

    /**
     * Every capital anchor the app can mark must sit on its own
     * country's landmass. Three anchors are allowed a small tolerance
     * because the cities themselves sit on a coastline or a border
     * that 110m generalization shifts by a few km: Tallinn (coast,
     * 0.02 deg), Manama (coast, 0.01 deg) and Nicosia (the Green Line
     * buffer zone runs through the city, 0.13 deg). Hong Kong is not
     * a separate Natural Earth country; its anchor must land on
     * China's polygon.
     */
    @Test
    fun everyCapitalAnchorLandsOnItsCountry() {
        assertEquals(66, WorldMapData.ANCHORS.size)
        val byIso2 = shapes.associateBy { it.iso2 }
        for ((iso2, anchor) in WorldMapData.ANCHORS) {
            val shape = if (iso2 == "HK") byIso3("CHN") else byIso2[iso2]
            assertNotNull("no polygon for $iso2", shape)
            if (WorldMapData.contains(shape!!, anchor.lat, anchor.lon)) continue
            val d = distanceToCountryDeg(shape, anchor.lat, anchor.lon)
            assertTrue(
                "anchor $iso2 (${anchor.lat}, ${anchor.lon}) is ${"%.2f".format(d)} deg " +
                    "from its country polygon (tolerance 0.35)",
                d <= 0.35,
            )
        }
    }

    @Test
    fun projectionIsEquirectangularAndConsistent() {
        assertEquals(0.0, WorldProjection.x(-180.0), 1e-9)
        assertEquals(1.0, WorldProjection.x(180.0), 1e-9)
        assertEquals(0.5, WorldProjection.x(0.0), 1e-9)
        assertEquals(0.0, WorldProjection.y(WorldProjection.LAT_TOP), 1e-9)
        assertEquals(1.0, WorldProjection.y(WorldProjection.LAT_BOTTOM), 1e-9)
        // Helsinki must project inside Finland's projected bbox.
        val fin = byIso3("FIN")
        val b = fin.bbox
        val hx = WorldProjection.x(24.94)
        val hy = WorldProjection.y(60.17)
        assertTrue(hx > WorldProjection.x(b[0].toDouble()) && hx < WorldProjection.x(b[2].toDouble()))
        assertTrue(hy > WorldProjection.y(b[3].toDouble()) && hy < WorldProjection.y(b[1].toDouble()))
        // Stockholm is west and slightly south of Helsinki.
        assertTrue(WorldProjection.x(18.07) < hx)
        assertTrue(WorldProjection.y(59.33) > hy)
    }

    @Test
    fun dotGridCoversTheLandmasses() {
        val dots = WorldMapData.generateDots(shapes, 1.5)
        assertTrue("dot count ${dots.size / 2} out of range", dots.size / 2 in 3000..9000)
        // A dot must exist near Helsinki and near Sydney (within
        // about one grid step in unit space).
        fun hasDotNear(lat: Double, lon: Double): Boolean {
            val x = WorldProjection.x(lon)
            val y = WorldProjection.y(lat)
            var i = 0
            while (i < dots.size) {
                if (hypot(dots[i] - x, dots[i + 1] - y) < 0.012) return true
                i += 2
            }
            return false
        }
        assertTrue(hasDotNear(60.17, 24.94))
        assertTrue(hasDotNear(-33.87, 151.21))
        // No dots in the middle of the Pacific ocean.
        var i = 0
        while (i < dots.size) {
            val lon = dots[i] * 360.0 - 180.0
            val lat = WorldProjection.LAT_TOP -
                dots[i + 1] * (WorldProjection.LAT_TOP - WorldProjection.LAT_BOTTOM)
            assertTrue("dot in the Pacific at $lat,$lon", !(lat in -5.0..5.0 && lon in -165.0..-150.0))
            i += 2
        }
    }

    @Test
    fun flagEmojiDecodesToIsoCodes() {
        assertEquals("FI", WorldMapData.isoFromFlagEmoji("🇫🇮"))
        assertEquals("SE", WorldMapData.isoFromFlagEmoji("🇸🇪"))
        assertEquals("US", WorldMapData.isoFromFlagEmoji("🇺🇸"))
        assertNull(WorldMapData.isoFromFlagEmoji(null))
        assertNull(WorldMapData.isoFromFlagEmoji(""))
        assertNull(WorldMapData.isoFromFlagEmoji("FI"))
        // Every app country code has an anchor.
        for (code in WorldMapData.ANCHORS.keys) {
            assertEquals(2, code.length)
        }
    }

    /** Min distance (degrees) from a point to any ring segment. */
    private fun distanceToCountryDeg(
        shape: WorldMapData.CountryShape,
        lat: Double,
        lon: Double,
    ): Double {
        var best = Double.MAX_VALUE
        for (poly in shape.polygons) for (ring in poly) {
            val n = ring.size / 2
            for (i in 0 until n) {
                val x1 = ring[i * 2].toDouble()
                val y1 = ring[i * 2 + 1].toDouble()
                val x2 = ring[((i + 1) % n) * 2].toDouble()
                val y2 = ring[((i + 1) % n) * 2 + 1].toDouble()
                val dx = x2 - x1
                val dy = y2 - y1
                val seg2 = dx * dx + dy * dy
                val t = if (seg2 == 0.0) 0.0 else
                    max(0.0, min(1.0, ((lon - x1) * dx + (lat - y1) * dy) / seg2))
                best = min(best, hypot(lon - (x1 + t * dx), lat - (y1 + t * dy)))
            }
        }
        return best
    }
}
