package com.hamkar.v2plus.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File

/**
 * Zoom + highlight tests for the home world map (beta.5): the
 * viewport transform that centres the selected country, the edge
 * clamping that keeps the viewport inside the world, and the
 * highlight resolution that maps a marker anchor to the REAL
 * country polygon whose dots get the accent treatment.
 */
class WorldMapZoomTest {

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

    // The taller beta.5 map card on a ~1080px-wide phone.
    private val viewW = 1080
    private val viewH = 506

    private fun targetFor(iso2: String): WorldMapViewport.Viewport {
        val anchor = WorldMapData.ANCHORS.getValue(iso2)
        return WorldMapViewport.target(
            WorldProjection.x(anchor.lon),
            WorldProjection.y(anchor.lat),
            WorldMapViewport.LOCATION_ZOOM,
            viewW,
            viewH,
        )
    }

    private fun project(
        vp: WorldMapViewport.Viewport,
        lat: Double,
        lon: Double,
    ): FloatArray {
        val out = FloatArray(2)
        WorldMapViewport.project(
            vp, viewW, viewH,
            WorldProjection.x(lon), WorldProjection.y(lat), out,
        )
        return out
    }

    @Test
    fun fullViewportReproducesTheLegacyFitTransform() {
        // The pre-zoom map: letterboxed fit, centred. The FULL
        // viewport must reproduce it exactly or the resting map moves.
        val fit = minOf(viewW.toDouble(), viewH / WorldProjection.WORLD_H)
        for ((lat, lon) in listOf(
            60.17 to 24.94, -33.87 to 151.21, 0.0 to 0.0, 64.15 to -21.94,
        )) {
            val ux = WorldProjection.x(lon)
            val uy = WorldProjection.y(lat)
            val legacyX = (viewW - fit) / 2.0 + ux * fit
            val legacyY = (viewH - fit * WorldProjection.WORLD_H) / 2.0 +
                uy * fit * WorldProjection.WORLD_H
            val out = FloatArray(2)
            WorldMapViewport.project(
                WorldMapViewport.FULL, viewW, viewH, ux, uy, out,
            )
            assertEquals(legacyX, out[0].toDouble(), 0.01)
            assertEquals(legacyY, out[1].toDouble(), 0.01)
        }
    }

    @Test
    fun zoomCentresTheAnchorWhenNothingClamps() {
        // Helsinki and Stockholm sit far from the world edges: at
        // LOCATION_ZOOM both must land on the exact view centre.
        for (iso2 in listOf("FI", "SE")) {
            val anchor = WorldMapData.ANCHORS.getValue(iso2)
            val pt = project(targetFor(iso2), anchor.lat, anchor.lon)
            assertEquals("$iso2 anchor x", viewW / 2.0, pt[0].toDouble(), 0.5)
            assertEquals("$iso2 anchor y", viewH / 2.0, pt[1].toDouble(), 0.5)
        }
        // The visible window at zoom 4 is a regional frame: a
        // quarter of the world's width.
        val (vw, vh) = WorldMapViewport.visibleSize(
            viewW, viewH, WorldMapViewport.LOCATION_ZOOM,
        )
        assertEquals(0.25, vw, 1e-9)
        assertTrue("visible height $vh out of range", vh in 0.2..0.4)
    }

    @Test
    fun zoomClampsAtTheWorldEdges() {
        // Wellington (NZ, lon 174.78) and Reykjavik (lat 64.15) sit
        // near the projected world's right/top edges: the viewport
        // must stay inside the world and the anchor inside the view
        // (off-centre is correct there — out-of-world is not).
        for (iso2 in listOf("NZ", "IS")) {
            val vp = targetFor(iso2)
            val rect = WorldMapViewport.visibleRect(vp, viewW, viewH)
            assertTrue("$iso2 rect left ${rect[0]}", rect[0] >= -1e-9)
            assertTrue("$iso2 rect top ${rect[1]}", rect[1] >= -1e-9)
            assertTrue("$iso2 rect right ${rect[2]}", rect[2] <= 1.0 + 1e-9)
            assertTrue("$iso2 rect bottom ${rect[3]}", rect[3] <= 1.0 + 1e-9)
            val anchor = WorldMapData.ANCHORS.getValue(iso2)
            val pt = project(vp, anchor.lat, anchor.lon)
            assertTrue("$iso2 anchor x ${pt[0]} off-view", pt[0] in 0f..viewW.toFloat())
            assertTrue("$iso2 anchor y ${pt[1]} off-view", pt[1] in 0f..viewH.toFloat())
        }
        // NZ is clamped hard against the right edge: its anchor must
        // sit in the right-hand part of the view, not the centre.
        val nz = WorldMapData.ANCHORS.getValue("NZ")
        val pt = project(targetFor("NZ"), nz.lat, nz.lon)
        assertTrue("NZ anchor x ${pt[0]} should be right of centre", pt[0] > viewW * 0.75f)
    }

    @Test
    fun lerpInterpolatesCentreAndZoom() {
        val target = targetFor("FI")
        val start = WorldMapViewport.lerp(WorldMapViewport.FULL, target, 0.0)
        assertEquals(WorldMapViewport.FULL, start)
        val end = WorldMapViewport.lerp(WorldMapViewport.FULL, target, 1.0)
        assertEquals(target, end)
        val mid = WorldMapViewport.lerp(WorldMapViewport.FULL, target, 0.5)
        assertTrue(mid.zoom > 1.0 && mid.zoom < WorldMapViewport.LOCATION_ZOOM)
    }

    @Test
    fun highlightResolutionUsesTheRealPolygons() {
        assertEquals("FIN", WorldMapData.shapeForAnchor(shapes, "FI")?.iso3)
        assertEquals("SWE", WorldMapData.shapeForAnchor(shapes, "SE")?.iso3)
        // Hong Kong is not a Natural Earth country: its anchor sits
        // on China's polygon, so China is what highlights.
        assertEquals("CHN", WorldMapData.shapeForAnchor(shapes, "HK")?.iso3)
        // Unknown / missing codes: no highlight, no guess.
        assertNull(WorldMapData.shapeForAnchor(shapes, "XX"))
        assertNull(WorldMapData.shapeForAnchor(shapes, null))
        assertNull(WorldMapData.shapeForAnchor(shapes, ""))
    }

    @Test
    fun dotGridSplitsDotsByCountry() {
        val grid = WorldMapData.generateDotGrid(shapes, 1.5)
        val byIso3 = shapes.associateBy { it.iso3 }
        var bucketed = 0
        for ((iso2, dots) in grid.byIso2) {
            bucketed += dots.size / 2
            val shape = shapes.firstOrNull { it.iso2 == iso2 }
            assertNotNull("dots bucketed under unknown iso2 $iso2", shape)
            val b = shape!!.bbox
            var i = 0
            while (i < dots.size) {
                val lon = dots[i] * 360.0 - 180.0
                val lat = WorldProjection.LAT_TOP -
                    dots[i + 1] * (WorldProjection.LAT_TOP - WorldProjection.LAT_BOTTOM)
                assertTrue(
                    "$iso2 dot at $lat,$lon outside its bbox",
                    lon >= b[0] - 0.01 && lon <= b[2] + 0.01 &&
                        lat >= b[1] - 0.01 && lat <= b[3] + 0.01,
                )
                i += 2
            }
        }
        assertTrue("bucketed $bucketed of ${grid.all.size / 2}", bucketed <= grid.all.size / 2)
        // Finland and Sweden carry real dot sets (tens of dots at
        // the 1.5-degree step), not token single points.
        val fi = grid.byIso2["FI"]
        val se = grid.byIso2["SE"]
        assertNotNull(fi)
        assertNotNull(se)
        assertTrue("FI dots ${fi!!.size / 2}", fi.size / 2 >= 20)
        assertTrue("SE dots ${se!!.size / 2}", se.size / 2 >= 20)
        assertNotNull(byIso3["FIN"])
    }
}
