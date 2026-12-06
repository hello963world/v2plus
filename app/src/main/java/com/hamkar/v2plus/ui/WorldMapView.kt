package com.hamkar.v2plus.ui

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.os.Handler
import android.os.Looper
import android.util.AttributeSet
import android.util.TypedValue
import android.view.View
import java.util.concurrent.Executors

/**
 * Home map card background: the REAL world, drawn as a subtle dot
 * grid over Natural Earth coastlines (see [WorldMapData] for the
 * data source and the equirectangular projection). Dots are vector
 * circles scaled to the view, so the landmass stays crisp at any
 * density; the data ships in the APK (`assets/world_map.bin`, ~29
 * KB) and is decoded once per process — no tiles, no network.
 *
 * When a server is selected, the view zooms smoothly (Motion
 * tokens, transform only) to that country's capital anchor at
 * [WorldMapViewport.LOCATION_ZOOM] and renders the country's own
 * dots BOLD — full-strength theme accent, larger radius — over the
 * muted base grid, using the country's real polygon dot set (see
 * [WorldMapData.shapeForAnchor]). With no selection the resting
 * state is the whole world, pixel-identical to the pre-zoom map.
 * The zoom follows the SELECTED server, connected or not — the same
 * rule the pin has always used — so disconnecting keeps the zoom.
 *
 * The view also owns the projection-to-pixel transform (through the
 * CURRENT viewport, so it stays correct mid-animation), letting the
 * selected server's pin (a sibling in the layout) ride the zoom via
 * [anchorPointPx] instead of sitting at a fixed centre position.
 */
class WorldMapView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : View(context, attrs, defStyleAttr) {

    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        // Same translucent teal the old hand-drawn bg_world_map
        // vector used (#4D5E8C7B), so the card's look is unchanged —
        // only the geography became real.
        color = 0x4D5E8C7B
        style = Paint.Style.FILL
    }

    private val highlightPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        // Full-strength theme accent (colorPrimary): the selected
        // country reads BOLD against the muted base grid.
        color = resolveAccentColor()
        style = Paint.Style.FILL
    }

    /** Land dots in view pixels, rebuilt on size/viewport change. */
    private var pixelDots: FloatArray? = null

    /** The highlighted country's dots in view pixels, if any. */
    private var highlightPixelDots: FloatArray? = null
    private var dotRadius: Float = 1f

    /** Current (possibly mid-animation) viewport. */
    private var viewport: WorldMapViewport.Viewport = WorldMapViewport.FULL

    /** ISO alpha-2 of the country the viewport targets, if any. */
    private var targetIso: String? = null

    /** Target requested before the view had a size; snapped on layout. */
    private var pendingSnap = false

    private var viewportAnimator: ValueAnimator? = null

    /**
     * Invoked on every animation frame (and on an instant snap) so
     * the owner can re-place the pin through [anchorPointPx] while
     * the zoom moves.
     */
    var onViewportChanged: (() -> Unit)? = null

    init {
        WorldMapStore.ensureLoading(context) { postInvalidate() }
    }

    private fun resolveAccentColor(): Int {
        // Same resolution Motion uses for its theme colours.
        val value = TypedValue()
        if (context.theme.resolveAttribute(
                com.google.android.material.R.attr.colorPrimary, value, true,
            )
        ) {
            if (value.resourceId != 0) {
                return androidx.core.content.ContextCompat.getColor(
                    context, value.resourceId,
                )
            }
            return value.data
        }
        // Full-strength ExpressVPN mint, the light theme primary.
        return 0xFF0F866C.toInt()
    }

    /**
     * Aim the map at [iso2]'s country (its capital anchor): zoom in
     * smoothly and highlight that country's dots. A null or unknown
     * code returns the map to the full world with no highlight.
     * Repeating the current target is a no-op, so per-event callers
     * (refreshHome) never restart a running zoom.
     */
    fun setTargetCountry(iso2: String?) {
        if (iso2 == targetIso && !pendingSnap) return
        targetIso = iso2
        if (width == 0 || height == 0) {
            pendingSnap = true
            return
        }
        animateViewportTo(targetViewportFor(iso2))
    }

    private fun targetViewportFor(iso2: String?): WorldMapViewport.Viewport {
        val anchor = WorldMapData.ANCHORS[iso2] ?: return WorldMapViewport.FULL
        return WorldMapViewport.target(
            WorldProjection.x(anchor.lon),
            WorldProjection.y(anchor.lat),
            WorldMapViewport.LOCATION_ZOOM,
            width,
            height,
        )
    }

    private fun animateViewportTo(target: WorldMapViewport.Viewport) {
        viewportAnimator?.cancel()
        val total = Motion.duration(context, Motion.DUR_PANEL)
        if (total == 0L || viewport == target) {
            viewport = target
            rebuildPixelDots()
            invalidate()
            onViewportChanged?.invoke()
            return
        }
        val start = viewport
        viewportAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = total
            interpolator = Motion.emphasizedDecelerate
            addUpdateListener { anim ->
                viewport = WorldMapViewport.lerp(
                    start, target, (anim.animatedValue as Float).toDouble(),
                )
                rebuildPixelDots()
                invalidate()
                onViewportChanged?.invoke()
            }
            start()
        }
    }

    override fun onDetachedFromWindow() {
        viewportAnimator?.cancel()
        viewportAnimator = null
        super.onDetachedFromWindow()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (pendingSnap || targetIso != null || viewport != WorldMapViewport.FULL) {
            // (Re)clamp the target for the new size and snap to it:
            // a resize mid-zoom (rotation, display-size change) lands
            // on the correct final framing instead of a stale one.
            viewportAnimator?.cancel()
            viewport = targetViewportFor(targetIso)
            pendingSnap = false
        }
        rebuildPixelDots()
    }

    private fun rebuildPixelDots() {
        val unit = WorldMapStore.unitDots() ?: run {
            pixelDots = null
            highlightPixelDots = null
            return
        }
        pixelDots = projectAll(unit)
        highlightPixelDots =
            WorldMapStore.highlightDotsUnit(targetIso)?.let { projectAll(it) }
        // Dot spacing on screen: one grid step of the unit dots,
        // scaled by the effective (fit x zoom) transform.
        val effScale = fitScale() * viewport.zoom
        dotRadius = (effScale * (WorldMapStore.DOT_STEP_DEG / 360.0) * 0.36)
            .toFloat().coerceAtLeast(0.75f)
    }

    private fun projectAll(unit: FloatArray): FloatArray {
        val out = FloatArray(unit.size)
        val pt = FloatArray(2)
        var i = 0
        while (i < unit.size) {
            projectUnitPx(unit[i].toDouble(), unit[i + 1].toDouble(), pt)
            out[i] = pt[0]
            out[i + 1] = pt[1]
            i += 2
        }
        return out
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val dots = pixelDots ?: run {
            // Data may have arrived after the last size change.
            rebuildPixelDots()
            pixelDots
        } ?: return
        drawDots(canvas, dots, dotRadius, dotPaint)
        highlightPixelDots?.let {
            drawDots(canvas, it, dotRadius * HIGHLIGHT_RADIUS_FACTOR, highlightPaint)
        }
    }

    /** Draws [dots], skipping any outside the view (zoom culling). */
    private fun drawDots(canvas: Canvas, dots: FloatArray, radius: Float, paint: Paint) {
        val w = width.toFloat()
        val h = height.toFloat()
        var i = 0
        while (i < dots.size) {
            val x = dots[i]
            val y = dots[i + 1]
            if (x >= -radius && x <= w + radius && y >= -radius && y <= h + radius) {
                canvas.drawCircle(x, y, radius, paint)
            }
            i += 2
        }
    }

    /** Fit-inside (letterbox) scale: px per unit-space x. */
    private fun fitScale(): Double = WorldMapViewport.fitScale(width, height)

    /**
     * Projects a unit-space point to view pixels through the current
     * viewport — the same transform the dots use, so the pin stays
     * glued to its anchor at every zoom, including mid-animation.
     */
    fun projectUnitPx(unitX: Double, unitY: Double, out: FloatArray) {
        WorldMapViewport.project(viewport, width, height, unitX, unitY, out)
    }

    /** Projects a geographic point to view pixels. */
    fun projectPx(lat: Double, lon: Double, out: FloatArray) {
        projectUnitPx(WorldProjection.x(lon), WorldProjection.y(lat), out)
    }

    /**
     * Pixel position of the capital-city anchor for [iso2] (e.g.
     * "FI" -> Helsinki), in this view's coordinates, through the
     * current viewport. Returns false when the country has no
     * anchor or the view has no size yet.
     */
    fun anchorPointPx(iso2: String, out: FloatArray): Boolean {
        val anchor = WorldMapData.ANCHORS[iso2] ?: return false
        if (width == 0 || height == 0) return false
        projectPx(anchor.lat, anchor.lon, out)
        return true
    }

    private companion object {
        /** Highlight dots are drawn at 1.5x the base dot radius. */
        const val HIGHLIGHT_RADIUS_FACTOR = 1.5f
    }
}

/**
 * Process-wide cache for the decoded geography: asset read, polygon
 * decode and dot generation happen once, off the main thread, and
 * every [WorldMapView] instance (light + dark layouts, recreations)
 * shares the result. Any failure leaves the map empty instead of
 * crashing the home screen.
 */
object WorldMapStore {
    const val DOT_STEP_DEG = 1.5

    private const val ASSET_NAME = "world_map.bin"

    private val executor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "v2plus-worldmap").apply { isDaemon = true }
    }
    private val mainHandler = Handler(Looper.getMainLooper())

    @Volatile
    private var shapes: List<WorldMapData.CountryShape>? = null

    @Volatile
    private var dotGrid: WorldMapData.DotGrid? = null

    @Volatile
    private var loading = false

    private val waiters = mutableListOf<() -> Unit>()

    fun unitDots(): FloatArray? = dotGrid?.all

    /**
     * Unit dots of the country a marker anchor belongs to (see
     * [WorldMapData.shapeForAnchor]) — the highlight set for [iso2],
     * or null when the country is unknown or data is not loaded yet.
     */
    fun highlightDotsUnit(iso2: String?): FloatArray? {
        val decoded = shapes ?: return null
        val grid = dotGrid ?: return null
        val shape = WorldMapData.shapeForAnchor(decoded, iso2) ?: return null
        val key = shape.iso2 ?: return null
        return grid.byIso2[key]
    }

    /** Kicks off the one-time load; [onReady] runs on the main thread. */
    fun ensureLoading(context: Context, onReady: () -> Unit) {
        if (dotGrid != null) {
            onReady()
            return
        }
        synchronized(waiters) {
            if (dotGrid != null) {
                onReady()
                return
            }
            waiters += onReady
            if (loading) return
            loading = true
        }
        val appContext = context.applicationContext
        executor.execute {
            val loaded = try {
                val bytes = appContext.assets.open(ASSET_NAME).use { it.readBytes() }
                val decoded = WorldMapData.decode(bytes)
                decoded to WorldMapData.generateDotGrid(decoded, DOT_STEP_DEG)
            } catch (t: Throwable) {
                null
            }
            if (loaded != null) {
                shapes = loaded.first
                dotGrid = loaded.second
            }
            val callbacks: List<() -> Unit>
            synchronized(waiters) {
                callbacks = waiters.toList()
                waiters.clear()
                loading = false
            }
            if (callbacks.isNotEmpty()) {
                mainHandler.post { callbacks.forEach { it() } }
            }
        }
    }

    /** Blocking load for tests; returns the unit dots or null. */
    fun loadBlocking(context: Context): FloatArray? {
        dotGrid?.let { return it.all }
        val bytes = context.applicationContext.assets.open(ASSET_NAME)
            .use { it.readBytes() }
        val decoded = WorldMapData.decode(bytes)
        shapes = decoded
        val loaded = WorldMapData.generateDotGrid(decoded, DOT_STEP_DEG)
        dotGrid = loaded
        return loaded.all
    }
}
