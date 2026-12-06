package com.hamkar.v2plus.ui

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Real world geography for the home map card.
 *
 * Data source: Natural Earth 110m admin-0 countries (public domain,
 * https://www.naturalearthdata.com), with the Bahrain and Singapore
 * polygons taken from the Natural Earth 50m layer (both are absent as
 * polygons at 110m). Coastlines were simplified with Douglas-Peucker
 * (0.15 degrees; 0.02 for the two 50m micro polygons), quantized to
 * centidegrees and packed into `assets/world_map.bin` by
 * `script/gen_world_map.py`. Antarctica is omitted, as on most
 * stylized world maps; nothing south of 60 degrees S is included.
 *
 * Projection: equirectangular (plate carree). Longitude -180..180
 * maps linearly to x 0..1; latitude [WorldProjection.LAT_TOP] ..
 * [WorldProjection.LAT_BOTTOM] maps linearly to y 0..1. The SAME
 * projection is used for the landmass dots and for every marker, so a
 * marker always sits on its real location on the drawn landmass.
 *
 * Marker anchors are CAPITAL cities (see [ANCHORS]), e.g. Finland is
 * anchored at Helsinki (60.17N, 24.94E) and Sweden at Stockholm
 * (59.33N, 18.07E) — the cities a user means by "a server in Finland",
 * not the geometric centroid of the country polygon.
 *
 * This file is pure JVM (no Android imports) so the projection and the
 * point-in-polygon checks are unit-testable without a device.
 */
object WorldMapData {

    /** Geographic point, degrees. */
    data class LatLon(val lat: Double, val lon: Double)

    /**
     * One country's simplified outline. [polygons] is a list of
     * polygons; each polygon is a list of rings; each ring is a flat
     * [lon0, lat0, lon1, lat1, ...] array in degrees with the closing
     * point NOT repeated (ring wraps). The first ring of a polygon is
     * its exterior, later rings are holes.
     */
    class CountryShape(
        val iso3: String,
        val iso2: String?,
        val polygons: List<List<FloatArray>>,
    ) {
        /** [minLon, minLat, maxLon, maxLat] over all rings. */
        val bbox: FloatArray by lazy {
            var minLon = Float.MAX_VALUE
            var minLat = Float.MAX_VALUE
            var maxLon = -Float.MAX_VALUE
            var maxLat = -Float.MAX_VALUE
            for (poly in polygons) for (ring in poly) {
                var i = 0
                while (i < ring.size) {
                    val lon = ring[i]
                    val lat = ring[i + 1]
                    if (lon < minLon) minLon = lon
                    if (lon > maxLon) maxLon = lon
                    if (lat < minLat) minLat = lat
                    if (lat > maxLat) maxLat = lat
                    i += 2
                }
            }
            floatArrayOf(minLon, minLat, maxLon, maxLat)
        }
    }

    /** Decodes the binary format written by script/gen_world_map.py. */
    fun decode(bytes: ByteArray): List<CountryShape> {
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.BIG_ENDIAN)
        val magic = ByteArray(4)
        buf.get(magic)
        require(String(magic, Charsets.US_ASCII) == "WMAP") { "bad world map magic" }
        val version = buf.get().toInt()
        require(version == 1) { "unsupported world map version $version" }
        buf.get() // reserved
        val countryCount = buf.short.toInt() and 0xFFFF
        val out = ArrayList<CountryShape>(countryCount)
        val codeBuf = ByteArray(3)
        repeat(countryCount) {
            buf.get(codeBuf, 0, 3)
            val iso3 = String(codeBuf, 0, 3, Charsets.US_ASCII)
            buf.get(codeBuf, 0, 2)
            val iso2Raw = String(codeBuf, 0, 2, Charsets.US_ASCII)
            val polyCount = buf.short.toInt() and 0xFFFF
            val polygons = ArrayList<List<FloatArray>>(polyCount)
            repeat(polyCount) {
                val ringCount = buf.short.toInt() and 0xFFFF
                val rings = ArrayList<FloatArray>(ringCount)
                repeat(ringCount) {
                    val n = buf.short.toInt() and 0xFFFF
                    val ring = FloatArray(n * 2)
                    var i = 0
                    repeat(n) {
                        ring[i] = buf.short.toInt() / 100f
                        ring[i + 1] = buf.short.toInt() / 100f
                        i += 2
                    }
                    rings += ring
                }
                polygons += rings
            }
            out += CountryShape(iso3, iso2Raw.takeIf { it != "--" }, polygons)
        }
        return out
    }

    /** Even-odd point-in-polygon over all of the country's polygons. */
    fun contains(shape: CountryShape, lat: Double, lon: Double): Boolean {
        val b = shape.bbox
        if (lon < b[0] || lon > b[2] || lat < b[1] || lat > b[3]) return false
        for (poly in shape.polygons) {
            var inside = false
            for (ring in poly) {
                if (ringContains(ring, lat, lon)) inside = !inside
            }
            if (inside) return true
        }
        return false
    }

    /** The country whose polygon contains the point, or null (ocean). */
    fun countryAt(shapes: List<CountryShape>, lat: Double, lon: Double): CountryShape? =
        shapes.firstOrNull { contains(it, lat, lon) }

    private fun ringContains(ring: FloatArray, lat: Double, lon: Double): Boolean {
        var inside = false
        val n = ring.size / 2
        var j = n - 1
        for (i in 0 until n) {
            val xi = ring[i * 2].toDouble()
            val yi = ring[i * 2 + 1].toDouble()
            val xj = ring[j * 2].toDouble()
            val yj = ring[j * 2 + 1].toDouble()
            if ((yi > lat) != (yj > lat)) {
                val x = xi + (lat - yi) * (xj - xi) / (yj - yi)
                if (lon < x) inside = !inside
            }
            j = i
        }
        return inside
    }

    /**
     * Land dot grid in projected unit coordinates: samples the world
     * on a [stepDeg] grid (cell centres) and keeps the samples that
     * fall on land. Returns a flat [x0, y0, x1, y1, ...] array in
     * [WorldProjection] unit space, ready to be scaled to pixels.
     */
    fun generateDots(shapes: List<CountryShape>, stepDeg: Double = 1.5): FloatArray =
        generateDotGrid(shapes, stepDeg).all

    /**
     * The dot grid split by country: [all] is every land dot (the
     * muted base layer), [byIso2] holds each country's own dots
     * keyed by ISO alpha-2 — the set the map highlights in the accent
     * colour when that country is the selected location. Countries
     * whose Natural Earth feature carries no alpha-2 code contribute
     * to [all] only.
     */
    class DotGrid(
        val all: FloatArray,
        val byIso2: Map<String, FloatArray>,
    )

    /** One sampling pass producing both layers of the dot grid. */
    fun generateDotGrid(shapes: List<CountryShape>, stepDeg: Double = 1.5): DotGrid {
        val all = ArrayList<Float>(8192)
        val buckets = HashMap<String, ArrayList<Float>>()
        var lat = WorldProjection.LAT_TOP - stepDeg / 2
        while (lat > WorldProjection.LAT_BOTTOM) {
            var lon = -180.0 + stepDeg / 2
            while (lon < 180.0) {
                val shape = countryAt(shapes, lat, lon)
                if (shape != null) {
                    val x = WorldProjection.x(lon).toFloat()
                    val y = WorldProjection.y(lat).toFloat()
                    all += x
                    all += y
                    val iso2 = shape.iso2
                    if (iso2 != null) {
                        val bucket = buckets.getOrPut(iso2) { ArrayList() }
                        bucket += x
                        bucket += y
                    }
                }
                lon += stepDeg
            }
            lat -= stepDeg
        }
        return DotGrid(
            FloatArray(all.size) { all[it] },
            buckets.mapValues { (_, v) -> FloatArray(v.size) { v[it] } },
        )
    }

    /**
     * The country a marker anchor belongs to: the shape whose REAL
     * polygon contains the capital-city anchor for [iso2]. This is
     * the highlight resolution — Hong Kong resolves to China (its
     * anchor sits on China's polygon), micro-states resolve to the
     * 50m polygon that contains their capital. Returns null when the
     * code has no anchor (unknown country) or the anchor is not on
     * any decoded landmass: no highlight, never a guess.
     */
    fun shapeForAnchor(shapes: List<CountryShape>, iso2: String?): CountryShape? {
        val anchor = ANCHORS[iso2] ?: return null
        return countryAt(shapes, anchor.lat, anchor.lon)
    }

    /**
     * Capital-city anchors for every country the app can show, keyed
     * by ISO 3166-1 alpha-2 code (the code a flag emoji encodes).
     * Hong Kong's anchor sits on China's Natural Earth polygon (Hong
     * Kong is not a separate NE country feature).
     */
    val ANCHORS: Map<String, LatLon> = mapOf(
        "IR" to LatLon(35.69, 51.39),   // Tehran
        "DE" to LatLon(52.52, 13.40),   // Berlin
        "FR" to LatLon(48.85, 2.35),    // Paris
        "GB" to LatLon(51.51, -0.13),   // London
        "US" to LatLon(38.90, -77.04),  // Washington DC
        "NL" to LatLon(52.37, 4.90),    // Amsterdam
        "SE" to LatLon(59.33, 18.07),   // Stockholm
        "BE" to LatLon(50.85, 4.35),    // Brussels
        "TR" to LatLon(39.93, 32.86),   // Ankara
        "UA" to LatLon(50.45, 30.52),   // Kyiv
        "KZ" to LatLon(51.17, 71.43),   // Astana
        "AE" to LatLon(24.45, 54.38),   // Abu Dhabi
        "FI" to LatLon(60.17, 24.94),   // Helsinki
        "ES" to LatLon(40.42, -3.70),   // Madrid
        "RU" to LatLon(55.76, 37.62),   // Moscow
        "CA" to LatLon(45.42, -75.70),  // Ottawa
        "AU" to LatLon(-35.28, 149.13), // Canberra
        "AT" to LatLon(48.21, 16.37),   // Vienna
        "IT" to LatLon(41.90, 12.50),   // Rome
        "PT" to LatLon(38.72, -9.14),   // Lisbon
        "HK" to LatLon(22.32, 114.17),  // Hong Kong
        "LT" to LatLon(54.69, 25.28),   // Vilnius
        "CH" to LatLon(46.95, 7.45),    // Bern
        "EE" to LatLon(59.44, 24.75),   // Tallinn
        "GR" to LatLon(37.98, 23.73),   // Athens
        "BR" to LatLon(-15.79, -47.88), // Brasilia
        "BG" to LatLon(42.70, 23.32),   // Sofia
        "CZ" to LatLon(50.08, 14.44),   // Prague
        "DK" to LatLon(55.68, 12.57),   // Copenhagen
        "HU" to LatLon(47.50, 19.04),   // Budapest
        "IE" to LatLon(53.35, -6.26),   // Dublin
        "JP" to LatLon(35.68, 139.69),  // Tokyo
        "NO" to LatLon(59.91, 10.75),   // Oslo
        "RO" to LatLon(44.43, 26.10),   // Bucharest
        "RS" to LatLon(44.82, 20.46),   // Belgrade
        "SG" to LatLon(1.35, 103.82),   // Singapore
        "PL" to LatLon(52.23, 21.01),   // Warsaw
        "LV" to LatLon(56.95, 24.11),   // Riga
        "AM" to LatLon(40.19, 44.51),   // Yerevan
        "AR" to LatLon(-34.60, -58.38), // Buenos Aires
        "AZ" to LatLon(40.41, 49.87),   // Baku
        "BD" to LatLon(23.81, 90.41),   // Dhaka
        "BH" to LatLon(26.23, 50.59),   // Manama
        "CN" to LatLon(39.90, 116.40),  // Beijing
        "CO" to LatLon(4.71, -74.07),   // Bogota
        "CY" to LatLon(35.19, 33.38),   // Nicosia
        "EG" to LatLon(30.04, 31.24),   // Cairo
        "HR" to LatLon(45.81, 15.98),   // Zagreb
        "ID" to LatLon(-6.21, 106.85),  // Jakarta
        "IN" to LatLon(28.61, 77.21),   // New Delhi
        "IS" to LatLon(64.15, -21.94),  // Reykjavik
        "KR" to LatLon(37.57, 126.98),  // Seoul
        "LU" to LatLon(49.61, 6.13),    // Luxembourg
        "MD" to LatLon(47.01, 28.86),   // Chisinau
        "MX" to LatLon(19.43, -99.13),  // Mexico City
        "MY" to LatLon(3.14, 101.69),   // Kuala Lumpur
        "NZ" to LatLon(-41.29, 174.78), // Wellington
        "PE" to LatLon(-12.05, -77.04), // Lima
        "PH" to LatLon(14.60, 120.98),  // Manila
        "PK" to LatLon(33.69, 73.04),   // Islamabad
        "QA" to LatLon(25.29, 51.53),   // Doha
        "SA" to LatLon(24.71, 46.68),   // Riyadh
        "SK" to LatLon(48.15, 17.11),   // Bratislava
        "TH" to LatLon(13.76, 100.50),  // Bangkok
        "VN" to LatLon(21.03, 105.85),  // Hanoi
        "ZA" to LatLon(-25.75, 28.19),  // Pretoria
    )

    /** ISO alpha-2 code encoded by a flag emoji, or null. */
    fun isoFromFlagEmoji(emoji: String?): String? {
        if (emoji.isNullOrEmpty()) return null
        val codePoints = emoji.codePoints().toArray()
        if (codePoints.size != 2) return null
        val sb = StringBuilder(2)
        for (cp in codePoints) {
            if (cp !in 0x1F1E6..0x1F1FF) return null
            sb.append('A' + (cp - 0x1F1E6))
        }
        return sb.toString()
    }
}

/**
 * Equirectangular (plate carree) projection shared by the landmass
 * and the markers. Unit space: x in 0..1 across -180..180 longitude,
 * y in 0..1 across [LAT_TOP]..[LAT_BOTTOM] latitude.
 */
object WorldProjection {
    const val LAT_TOP = 84.0
    const val LAT_BOTTOM = -60.0

    /** Height of the projected world in unit space (width is 1). */
    const val WORLD_H = (LAT_TOP - LAT_BOTTOM) / 360.0

    fun x(lon: Double): Double = (lon + 180.0) / 360.0

    fun y(lat: Double): Double = (LAT_TOP - lat) / (LAT_TOP - LAT_BOTTOM)
}
