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
import android.provider.Settings
import android.util.AttributeSet
import android.view.View
import android.view.animation.LinearInterpolator
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import com.hamkar.v2plus.R
import com.hamkar.v2plus.ui.Motion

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
 *
 * Pulse mechanism (rebuilt Dec 5, 2026 — owner: the ring effect
 * "lags"): the rings are driven by ValueAnimators on the vsync path.
 * Before, CONNECTED/BLOCKED breathing was redrawn by a 250 ms
 * postDelayed loop, so the wave advanced in four visible steps per
 * second, and the CONNECTING arc accumulated +7 degrees per frame,
 * making its speed refresh-rate dependent and uneven whenever a
 * frame was missed. Now the breathing wave is a REVERSE loop on
 * Motion.smoothLoop (cosine: zero velocity at both turnarounds) and
 * the connecting rings/arc derive from animator fractions — only
 * ring radius/alpha values change per frame, never layout.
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
    private var arcAngle = 0f
    private var gradientShift = 0f

    // Pulse state, written only by the loop animators below and read
    // by onDraw: breathWave is the eased 0..1 breathing wave for the
    // CONNECTED/BLOCKED ring; connectPhase is the 0..1 cycle of the
    // expanding CONNECTING rings.
    private var breathWave = 0.5f
    private var connectPhase = 0f
    private var breathAnimator: ValueAnimator? = null
    private var connectAnimator: ValueAnimator? = null
    private var arcAnimator: ValueAnimator? = null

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

    // Window visibility gates the pulse loops: isAttachedToWindow
    // stays true while the activity is merely paused/stopped, so
    // without this the loops would keep running for a window nobody
    // can see.
    private var windowVisible = true

    /**
     * (Re)start the pulse loop matching [state]. All loops are
     * ValueAnimators, i.e. Choreographer/vsync-driven; durations go
     * through Motion.duration so the system animator scale applies
     * (scale 0 = no loop, rings rest at their mid-wave values).
     */
    private fun restartPulseLoops() {
        stopPulseLoops()
        if (!isAttachedToWindow || !windowVisible) return
        when (state) {
            ConnectButtonState.CONNECTING -> {
                val cycle = Motion.duration(context, RING_CYCLE_MS)
                if (cycle == 0L) {
                    connectPhase = 0f
                    arcAngle = 0f
                    return
                }
                connectAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
                    duration = cycle
                    repeatCount = ValueAnimator.INFINITE
                    interpolator = LinearInterpolator()
                    addUpdateListener {
                        connectPhase = it.animatedFraction
                        invalidate()
                    }
                }.also { it.start() }
                val spin = Motion.duration(context, ARC_SPIN_MS)
                if (spin > 0L) {
                    arcAnimator = ValueAnimator.ofFloat(0f, 360f).apply {
                        duration = spin
                        repeatCount = ValueAnimator.INFINITE
                        interpolator = LinearInterpolator()
                        addUpdateListener {
                            arcAngle = it.animatedValue as Float
                            invalidate()
                        }
                    }.also { it.start() }
                }
            }
            ConnectButtonState.CONNECTED,
            ConnectButtonState.BLOCKED -> {
                val half = Motion.duration(
                    context,
                    if (state == ConnectButtonState.CONNECTED) {
                        BREATH_HALF_MS
                    } else {
                        BLOCK_HALF_MS
                    },
                )
                if (half == 0L) {
                    breathWave = 0.5f
                    return
                }
                breathAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
                    duration = half
                    repeatCount = ValueAnimator.INFINITE
                    repeatMode = ValueAnimator.REVERSE
                    interpolator = Motion.smoothLoop
                    addUpdateListener {
                        breathWave = it.animatedFraction
                        invalidate()
                    }
                }.also { it.start() }
            }
            ConnectButtonState.DISCONNECTED -> Unit
        }
    }

    private fun stopPulseLoops() {
        breathAnimator?.cancel()
        breathAnimator = null
        connectAnimator?.cancel()
        connectAnimator = null
        arcAnimator?.cancel()
        arcAnimator = null
    }

    /** Current eased breathing wave (QA: QaPulseSmoothness). */
    fun ringWaveForTest(): Float = breathWave

    /** Current connecting-ring cycle phase (QA: QaPulseSmoothness). */
    fun connectPhaseForTest(): Float = connectPhase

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
     * pulse loop is started.
     */
    fun setConnectState(
        newState: ConnectButtonState,
        darkMode: Boolean,
        animate: Boolean = true,
    ) {
        state = newState
        this.darkMode = darkMode
        refreshAnimatorScale()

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
        restartPulseLoops()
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

    /** Cancel colour/pulse animation without changing the visible state. */
    fun cancelConnectVisual() {
        colorAnimator?.cancel()
        colorAnimator = null
        stopPulseLoops()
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

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        removeShadow()
        refreshAnimatorScale()
        restartPulseLoops()
    }

    /**
     * Pause the pulse loops whenever the window leaves the screen
     * (activity paused/stopped, screen off) and resume them on
     * return. The colour animator is a bounded 420 ms transition
     * started by user-visible state changes, so it is left alone.
     */
    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        windowVisible = visibility == View.VISIBLE
        if (windowVisible) {
            restartPulseLoops()
        } else {
            stopPulseLoops()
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
        when (state) {
            ConnectButtonState.DISCONNECTED -> {
                drawRing(canvas, centerX, centerY, baseRadius + 5f * density, 34, 1.5f)
            }
            ConnectButtonState.CONNECTING -> {
                // Three soft rings expand and fade in sequence,
                // phased by the vsync cycle animator.
                repeat(3) { index ->
                    val phase = (connectPhase + index / 3f) % 1f
                    val radius = baseRadius + (5f + 17f * phase) * density
                    val alpha = ((1f - phase) * 118f).toInt()
                    drawRing(canvas, centerX, centerY, radius, alpha, 2f)
                }
            }
            ConnectButtonState.CONNECTED -> {
                // Gentle alpha/radius breathing on the eased wave;
                // no elevation or glow shadow.
                val wave = breathWave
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
                val wave = breathWave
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
        /** Expanding-ring cycle while CONNECTING (matches the old
         *  elapsed-time phase period). */
        const val RING_CYCLE_MS = 1500L

        /** Progress-arc revolution while CONNECTING. */
        const val ARC_SPIN_MS = 1100L

        /** Breathing half-periods: full wave = 2x half, matching the
         *  old sine periods (2.6 s connected, 1.8 s blocked). */
        const val BREATH_HALF_MS = 1300L
        const val BLOCK_HALF_MS = 900L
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
