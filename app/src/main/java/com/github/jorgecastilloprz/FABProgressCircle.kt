package com.github.jorgecastilloprz

import android.animation.ArgbEvaluator
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import android.util.AttributeSet
import android.view.View
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import com.hamkar.v2plus.R
import kotlin.math.PI
import kotlin.math.sin

/** Listener for progress completion, mirroring the original library's interface. */
interface FABProgressListener {
    fun onComplete()
}

/** Visual states for the connect button hosted by [FABProgressCircle]. */
enum class ConnectButtonState {
    DISCONNECTED,
    CONNECTING,
    CONNECTED,
    BLOCKED,
}

/**
 * Connect-button stage.
 *
 * This started as a vendored minimal replacement for FABProgressCircle, but
 * now owns the complete flat visual treatment around the child FAB:
 * an Express-palette gradient disc, expanding connection rings, a breathing
 * connected ring and an amber kill-switch pulse. The stage is deliberately
 * larger than the 68dp button so those rings have room to expand without
 * moving the button itself.
 *
 * There is intentionally no shadow anywhere in this view: elevation and
 * translationZ are pinned to zero, outline shadow colours are transparent,
 * and none of the paints use a shadow layer. The only depth cue is the
 * alpha of the rings themselves.
 */
class FABProgressCircle @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : FrameLayout(context, attrs, defStyleAttr) {

    private var listener: FABProgressListener? = null

    /** Parsed for API parity; the ring is reusable by design in this version. */
    var reusable: Boolean = false
        private set

    private var state = ConnectButtonState.DISCONNECTED
    private var darkMode = false
    private var stateStartedAt = SystemClock.uptimeMillis()
    private var arcAngle = 0f
    private var gradientShift = 0f

    private var gradientStart = paletteFor(state, darkMode).first
    private var gradientEnd = paletteFor(state, darkMode).second
    private var ringColor = ringFor(state, darkMode)
    private var colorAnimator: ValueAnimator? = null

    private val density = resources.displayMetrics.density
    private val discPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val highlightPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1f * density
        color = Color.WHITE
    }
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val arcPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeWidth = 3f * density
    }
    private val ringBounds = RectF()

    // Cached animator scale: Settings.Global.getFloat goes through
    // the content resolver (binder IPC) and must never run per frame.
    // Refreshed on attach and on every state change, which is when a
    // changed system setting would matter visually.
    private var cachedAnimatorScale = 1f

    // Cached gradient shader: allocating a LinearGradient on every
    // draw (60-120x/s while connected) is pure GC pressure.
    private var cachedShader: LinearGradient? = null
    private var shaderKey = Long.MIN_VALUE

    // Window visibility gates the frame loop (P2, perf audit
    // 2026-12-05): isAttachedToWindow stays true while the activity
    // is merely paused/stopped, so without this the breathing loop
    // kept invalidating for a window nobody could see.
    private var windowVisible = true

    private val frameRunnable = object : Runnable {
        override fun run() {
            if (!shouldAnimate()) return
            if (state == ConnectButtonState.CONNECTING) {
                arcAngle = (arcAngle + 7f) % 360f
                invalidate()
                postOnAnimation(this)
            } else {
                // Connected/blocked breathing is a slow alpha wave
                // (2.6 s / 1.8 s period, computed from elapsed time,
                // not accumulated per frame); redrawing it at full
                // vsync — or even 30 fps — forever keeps the GPU and
                // UI thread awake for the whole session and fights
                // list scrolling. ~4 fps samples the same wave and is
                // visually indistinguishable for motion this slow.
                invalidate()
                postDelayed(this, BREATH_FRAME_MS)
            }
        }
    }

    init {
        setWillNotDraw(false)
        clipChildren = false
        clipToPadding = false
        removeShadow()
        if (attrs != null) {
            val typed = context.obtainStyledAttributes(attrs, R.styleable.FABProgressCircle)
            reusable = typed.getBoolean(R.styleable.FABProgressCircle_reusable, false)
            typed.recycle()
        }
    }

    /** Pin every Android shadow source for this stage to zero/transparent. */
    private fun removeShadow() {
        elevation = 0f
        translationZ = 0f
        stateListAnimator = null
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            outlineSpotShadowColor = Color.TRANSPARENT
            outlineAmbientShadowColor = Color.TRANSPARENT
        }
    }

    fun setRingColor(color: Int) {
        ringColor = color
        arcPaint.color = color
        invalidate()
    }

    fun attachListener(listener: FABProgressListener?) {
        this.listener = listener
    }

    /**
     * Move the gradient/rings to [newState]. Colour changes are interpolated
     * (including a small diagonal gradient shift); the button shape itself
     * never changes. With system animations disabled this is instant and no
     * frame loop is started.
     */
    fun setConnectState(
        newState: ConnectButtonState,
        darkMode: Boolean,
        animate: Boolean = true,
    ) {
        val stateChanged = state != newState || this.darkMode != darkMode
        state = newState
        this.darkMode = darkMode
        if (stateChanged) stateStartedAt = SystemClock.uptimeMillis()

        val (targetStart, targetEnd) = paletteFor(newState, darkMode)
        val targetRing = ringFor(newState, darkMode)
        colorAnimator?.cancel()
        val total = scaledDuration(420L)
        if (!animate || total == 0L) {
            gradientStart = targetStart
            gradientEnd = targetEnd
            ringColor = targetRing
            gradientShift = shiftFor(newState)
        } else {
            val fromStart = gradientStart
            val fromEnd = gradientEnd
            val fromRing = ringColor
            val fromShift = gradientShift
            val evaluator = ArgbEvaluator()
            colorAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = total
                interpolator = PathInterpolator(0.05f, 0.7f, 0.1f, 1f)
                addUpdateListener { animator ->
                    val fraction = animator.animatedFraction
                    gradientStart = evaluator.evaluate(fraction, fromStart, targetStart) as Int
                    gradientEnd = evaluator.evaluate(fraction, fromEnd, targetEnd) as Int
                    ringColor = evaluator.evaluate(fraction, fromRing, targetRing) as Int
                    gradientShift = fromShift + (shiftFor(newState) - fromShift) * fraction
                    invalidate()
                }
            }.also { it.start() }
        }
        arcPaint.color = ringColor
        restartFrameLoop()
        invalidate()
    }

    fun showProgress() {
        setConnectState(ConnectButtonState.CONNECTING, darkMode)
    }

    fun hideProgress() {
        setConnectState(ConnectButtonState.DISCONNECTED, darkMode)
    }

    fun beginFinalAnimation() {
        setConnectState(ConnectButtonState.CONNECTED, darkMode)
        listener?.onComplete()
    }

    /** Cancel colour/frame animation without changing the visible state. */
    fun cancelConnectVisual() {
        colorAnimator?.cancel()
        colorAnimator = null
        removeCallbacks(frameRunnable)
    }

    private fun refreshAnimatorScale() {
        cachedAnimatorScale = try {
            Settings.Global.getFloat(
                context.contentResolver,
                Settings.Global.ANIMATOR_DURATION_SCALE,
                1f,
            )
        } catch (e: Exception) {
            1f
        }
    }

    private fun animatorScale(): Float = cachedAnimatorScale

    private fun scaledDuration(baseMs: Long): Long {
        val scale = animatorScale()
        return if (scale <= 0f) 0L else (baseMs * scale).toLong().coerceAtLeast(1L)
    }

    private fun shouldAnimate(): Boolean =
        isAttachedToWindow && windowVisible && animatorScale() > 0f &&
            state != ConnectButtonState.DISCONNECTED

    private fun restartFrameLoop() {
        refreshAnimatorScale()
        removeCallbacks(frameRunnable)
        if (shouldAnimate()) postOnAnimation(frameRunnable)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        removeShadow()
        restartFrameLoop()
    }

    /**
     * Pause the frame loop whenever the window leaves the screen
     * (activity paused/stopped, screen off) and resume it on return.
     * The colour animator is a bounded 420 ms transition started by
     * user-visible state changes, so it is left alone.
     */
    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        windowVisible = visibility == View.VISIBLE
        if (windowVisible) {
            restartFrameLoop()
        } else {
            removeCallbacks(frameRunnable)
        }
    }

    override fun onDetachedFromWindow() {
        cancelConnectVisual()
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val child: View? = if (childCount > 0) getChildAt(0) else null
        val centerX = if (child != null) (child.left + child.right) / 2f else width / 2f
        val centerY = if (child != null) (child.top + child.bottom) / 2f else height / 2f
        val childScale = child?.scaleX?.takeIf { it > 0f } ?: 1f
        val baseRadius = if (child != null) {
            minOf(child.width, child.height) / 2f * childScale
        } else {
            minOf(width, height) / 2f - 24f * density
        }
        if (baseRadius <= 0f) return

        drawStateRings(canvas, centerX, centerY, baseRadius)
        drawGradientDisc(canvas, centerX, centerY, baseRadius)
        if (state == ConnectButtonState.CONNECTING) {
            drawProgressArc(canvas, centerX, centerY, baseRadius)
        }
    }

    private fun drawGradientDisc(
        canvas: Canvas,
        centerX: Float,
        centerY: Float,
        radius: Float,
    ) {
        val shift = radius * gradientShift
        // Reuse the shader while geometry/colours are unchanged
        // (the common connected-breathing case).
        val key = (gradientStart.toLong() shl 32) or
            (gradientEnd.toLong() and 0xFFFFFFFFL) or
            ((centerX.toInt().toLong() + centerY.toInt() * 4096L +
                radius.toInt() * 16777216L + (shift * 64f).toInt()) shl 1)
        if (cachedShader == null || key != shaderKey) {
            shaderKey = key
            cachedShader = LinearGradient(
                centerX - radius + shift,
                centerY - radius,
                centerX + radius + shift,
                centerY + radius,
                gradientStart,
                gradientEnd,
                Shader.TileMode.CLAMP,
            )
        }
        discPaint.shader = cachedShader
        canvas.drawCircle(centerX, centerY, radius, discPaint)
        discPaint.shader = null

        // A hairline top-light edge, not a shadow: it keeps the flat disc
        // legible on both Express surfaces.
        highlightPaint.alpha = if (darkMode) 52 else 72
        canvas.drawCircle(centerX, centerY, radius - highlightPaint.strokeWidth / 2f, highlightPaint)
    }

    private fun drawStateRings(
        canvas: Canvas,
        centerX: Float,
        centerY: Float,
        baseRadius: Float,
    ) {
        val elapsed = (SystemClock.uptimeMillis() - stateStartedAt).coerceAtLeast(0L)
        when (state) {
            ConnectButtonState.DISCONNECTED -> {
                drawRing(canvas, centerX, centerY, baseRadius + 5f * density, 34, 1.5f)
            }
            ConnectButtonState.CONNECTING -> {
                // Three soft rings expand and fade in sequence.
                repeat(3) { index ->
                    val phase = ((elapsed / 1500f) + index / 3f) % 1f
                    val radius = baseRadius + (5f + 17f * phase) * density
                    val alpha = ((1f - phase) * 118f).toInt()
                    drawRing(canvas, centerX, centerY, radius, alpha, 2f)
                }
            }
            ConnectButtonState.CONNECTED -> {
                // Gentle alpha/radius breathing; no elevation or glow shadow.
                val wave = ((sin(elapsed / 2600f * 2f * PI) + 1.0) / 2.0).toFloat()
                drawRing(
                    canvas,
                    centerX,
                    centerY,
                    baseRadius + (6f + 4f * wave) * density,
                    (58f + 54f * wave).toInt(),
                    2f,
                )
                drawRing(canvas, centerX, centerY, baseRadius + 15f * density, 24, 1.5f)
            }
            ConnectButtonState.BLOCKED -> {
                val wave = ((sin(elapsed / 1800f * 2f * PI) + 1.0) / 2.0).toFloat()
                drawRing(
                    canvas,
                    centerX,
                    centerY,
                    baseRadius + (6f + 8f * wave) * density,
                    (72f + 82f * wave).toInt(),
                    2.5f,
                )
            }
        }
    }

    private fun drawRing(
        canvas: Canvas,
        centerX: Float,
        centerY: Float,
        radius: Float,
        alpha: Int,
        strokeDp: Float,
    ) {
        if (alpha <= 0) return
        ringPaint.color = ringColor
        ringPaint.alpha = alpha.coerceIn(0, 255)
        ringPaint.strokeWidth = strokeDp * density
        canvas.drawCircle(centerX, centerY, radius, ringPaint)
    }

    private fun drawProgressArc(
        canvas: Canvas,
        centerX: Float,
        centerY: Float,
        baseRadius: Float,
    ) {
        val radius = baseRadius + 5f * density
        arcPaint.color = ringColor
        arcPaint.alpha = 235
        ringBounds.set(centerX - radius, centerY - radius, centerX + radius, centerY + radius)
        canvas.drawArc(ringBounds, arcAngle - 90f, 250f, false, arcPaint)
    }

    private companion object {
        /** Connected/blocked breathing redraw interval: ~4 fps (P2). */
        const val BREATH_FRAME_MS = 250L
    }

    private fun shiftFor(state: ConnectButtonState): Float = when (state) {
        ConnectButtonState.DISCONNECTED -> -0.18f
        ConnectButtonState.CONNECTING -> 0.08f
        ConnectButtonState.CONNECTED -> 0.22f
        ConnectButtonState.BLOCKED -> 0f
    }

    private fun token(id: Int): Int = context.getColor(id)

    /** ExpressVPN-style: the power disc itself is white in every
     *  state; state colour lives in the rings and the power glyph. */
    private fun paletteFor(
        state: ConnectButtonState,
        dark: Boolean,
    ): Pair<Int, Int> = 0xFFFFFFFF.toInt() to 0xFFF4F1EA.toInt()

    private fun ringFor(state: ConnectButtonState, dark: Boolean): Int = when (state) {
        ConnectButtonState.DISCONNECTED -> token(
            if (dark) R.color.disconnected_color_dark else R.color.disconnected_color_light
        )
        ConnectButtonState.CONNECTING,
        ConnectButtonState.CONNECTED -> token(
            if (dark) R.color.connected_color_dark else R.color.connected_color_light
        )
        ConnectButtonState.BLOCKED -> 0xFFF59E0B.toInt()
    }
}
