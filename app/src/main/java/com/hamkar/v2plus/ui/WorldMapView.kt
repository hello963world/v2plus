package com.hamkar.v2plus.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.os.Handler
import android.os.Looper
import android.util.AttributeSet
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
 * The view also owns the projection-to-pixel transform, so the
 * selected server's pin (a sibling in the layout) can be placed on
 * the selected country's real capital-city anchor via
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

    /** Land dots in view pixels, rebuilt on size change. */
    private var pixelDots: FloatArray? = null
    private var dotRadius: Float = 1f

    init {
        WorldMapStore.ensureLoading(context) { postInvalidate() }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        rebuildPixelDots()
    }

    private fun rebuildPixelDots() {
        val unit = WorldMapStore.unitDots() ?: run {
            pixelDots = null
            return
        }
        val out = FloatArray(unit.size)
        val pt = FloatArray(2)
        var i = 0
        while (i < unit.size) {
            projectUnitPx(unit[i].toDouble(), unit[i + 1].toDouble(), pt)
            out[i] = pt[0]
            out[i + 1] = pt[1]
            i += 2
        }
        pixelDots = out
        // Dot spacing on screen: one grid step of the unit dots.
        dotRadius = (fitScale() * (WorldMapStore.DOT_STEP_DEG / 360.0) * 0.36)
            .toFloat().coerceAtLeast(0.75f)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val dots = pixelDots ?: run {
            // Data may have arrived after the last size change.
            rebuildPixelDots()
            pixelDots
        } ?: return
        var i = 0
        while (i < dots.size) {
            canvas.drawCircle(dots[i], dots[i + 1], dotRadius, dotPaint)
            i += 2
        }
    }

    /** Fit-inside (letterbox) scale: px per unit-space x. */
    private fun fitScale(): Double {
        if (width == 0 || height == 0) return 0.0
        return minOf(
            width.toDouble() / 1.0,
            height.toDouble() / WorldProjection.WORLD_H,
        )
    }

    /**
     * Projects a unit-space point to view pixels with the same
     * fit-inside transform the dots use. The projected world is
     * centred in the view; the margins are ocean (the card tint), so
     * the letterboxing is invisible.
     */
    fun projectUnitPx(unitX: Double, unitY: Double, out: FloatArray) {
        val scale = fitScale()
        val dx = (width - scale) / 2.0
        val dy = (height - scale * WorldProjection.WORLD_H) / 2.0
        out[0] = (dx + unitX * scale).toFloat()
        out[1] = (dy + unitY * scale * WorldProjection.WORLD_H).toFloat()
    }

    /** Projects a geographic point to view pixels. */
    fun projectPx(lat: Double, lon: Double, out: FloatArray) {
        projectUnitPx(WorldProjection.x(lon), WorldProjection.y(lat), out)
    }

    /**
     * Pixel position of the capital-city anchor for [iso2] (e.g.
     * "FI" -> Helsinki), in this view's coordinates. Returns false
     * when the country has no anchor or the view has no size yet.
     */
    fun anchorPointPx(iso2: String, out: FloatArray): Boolean {
        val anchor = WorldMapData.ANCHORS[iso2] ?: return false
        if (width == 0 || height == 0) return false
        projectPx(anchor.lat, anchor.lon, out)
        return true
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
    private var dots: FloatArray? = null

    @Volatile
    private var loading = false

    private val waiters = mutableListOf<() -> Unit>()

    fun unitDots(): FloatArray? = dots

    /** Kicks off the one-time load; [onReady] runs on the main thread. */
    fun ensureLoading(context: Context, onReady: () -> Unit) {
        if (dots != null) {
            onReady()
            return
        }
        synchronized(waiters) {
            if (dots != null) {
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
                WorldMapData.generateDots(WorldMapData.decode(bytes), DOT_STEP_DEG)
            } catch (t: Throwable) {
                null
            }
            if (loaded != null) dots = loaded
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
        dots?.let { return it }
        val bytes = context.applicationContext.assets.open(ASSET_NAME)
            .use { it.readBytes() }
        val loaded = WorldMapData.generateDots(WorldMapData.decode(bytes), DOT_STEP_DEG)
        dots = loaded
        return loaded
    }
}
