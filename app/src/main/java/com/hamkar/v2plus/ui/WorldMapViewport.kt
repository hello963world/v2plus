package com.hamkar.v2plus.ui

/**
 * Zoomable viewport over the [WorldProjection] unit world, for the
 * home map card. Pure JVM (no Android imports) so the transform and
 * the edge clamping are unit-testable without a device.
 *
 * A [Viewport] is a centre point in unit space plus a zoom factor
 * relative to the fit-inside (letterbox) transform the map has
 * always used: zoom 1 centred on (0.5, 0.5) reproduces that legacy
 * transform EXACTLY, so the full-world view is pixel-identical to
 * the pre-zoom map. [LOCATION_ZOOM] frames one country: at the map
 * card's aspect the visible window is ~90 degrees of longitude by
 * ~50 degrees of latitude — the selected country and its neighbours,
 * readable, with the capital anchor centred.
 *
 * The centre is always clamped so the visible rectangle stays
 * inside the world bounds (unit space 0..1 x 0..1): near an edge
 * (Wellington, Reykjavik) the anchor sits off-centre in the view
 * rather than the viewport sliding out over empty ocean padding.
 */
object WorldMapViewport {

    /** Zoom factor applied when a location is selected. */
    const val LOCATION_ZOOM = 4.0

    /** A viewport: unit-space centre + zoom relative to fit-inside. */
    data class Viewport(
        val centreX: Double,
        val centreY: Double,
        val zoom: Double,
    )

    /** The whole world, letterboxed — the map's resting state. */
    val FULL = Viewport(0.5, 0.5, 1.0)

    /** Fit-inside (letterbox) scale: px per unit-space x. */
    fun fitScale(viewW: Int, viewH: Int): Double {
        if (viewW == 0 || viewH == 0) return 0.0
        return minOf(
            viewW.toDouble() / 1.0,
            viewH.toDouble() / WorldProjection.WORLD_H,
        )
    }

    /**
     * Visible size in unit space at [zoom] for a view of
     * [viewW]x[viewH] px: [unitWidth, unitHeight]. At zoom 1 the
     * width is exactly 1 (the whole world across).
     */
    fun visibleSize(viewW: Int, viewH: Int, zoom: Double): DoubleArray {
        val fit = fitScale(viewW, viewH)
        if (fit == 0.0 || zoom <= 0.0) return doubleArrayOf(1.0, 1.0)
        return doubleArrayOf(
            viewW / (fit * zoom),
            viewH / (fit * WorldProjection.WORLD_H * zoom),
        )
    }

    /**
     * The viewport that centres the unit point ([unitX], [unitY]) at
     * [zoom], clamped so the visible rectangle never leaves the
     * world bounds. When the visible size covers the whole world on
     * an axis, the centre on that axis is 0.5.
     */
    fun target(unitX: Double, unitY: Double, zoom: Double, viewW: Int, viewH: Int): Viewport {
        val (vw, vh) = visibleSize(viewW, viewH, zoom)
        return Viewport(
            centreX = clampCentre(unitX, vw),
            centreY = clampCentre(unitY, vh),
            zoom = zoom,
        )
    }

    private fun clampCentre(anchor: Double, visible: Double): Double {
        if (visible >= 1.0) return 0.5
        val half = visible / 2.0
        return anchor.coerceIn(half, 1.0 - half)
    }

    /**
     * The visible rectangle of [vp] in unit space:
     * [left, top, right, bottom], always within 0..1 on both axes.
     */
    fun visibleRect(vp: Viewport, viewW: Int, viewH: Int): DoubleArray {
        val (vw, vh) = visibleSize(viewW, viewH, vp.zoom)
        return doubleArrayOf(
            vp.centreX - vw / 2.0,
            vp.centreY - vh / 2.0,
            vp.centreX + vw / 2.0,
            vp.centreY + vh / 2.0,
        )
    }

    /**
     * Projects a unit-space point to view pixels under [vp]. At
     * [FULL] this is the legacy letterbox transform:
     * px = (viewW - fit)/2 + ux*fit,
     * py = (viewH - fit*WORLD_H)/2 + uy*fit*WORLD_H.
     */
    fun project(
        vp: Viewport,
        viewW: Int,
        viewH: Int,
        unitX: Double,
        unitY: Double,
        out: FloatArray,
    ) {
        val fit = fitScale(viewW, viewH)
        val scale = fit * vp.zoom
        out[0] = (viewW / 2.0 + (unitX - vp.centreX) * scale).toFloat()
        out[1] = (viewH / 2.0 + (unitY - vp.centreY) * scale * WorldProjection.WORLD_H)
            .toFloat()
    }

    /** Linear interpolation between two viewports (animation path). */
    fun lerp(a: Viewport, b: Viewport, t: Double): Viewport = Viewport(
        centreX = a.centreX + (b.centreX - a.centreX) * t,
        centreY = a.centreY + (b.centreY - a.centreY) * t,
        zoom = a.zoom + (b.zoom - a.zoom) * t,
    )
}
