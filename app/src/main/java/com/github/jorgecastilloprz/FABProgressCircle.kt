package com.github.jorgecastilloprz

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import android.widget.FrameLayout
import com.hamkar.v2plus.R

/** Listener for progress completion, mirroring the original library's interface. */
interface FABProgressListener {
    fun onComplete()
}

/**
 * Vendored minimal replacement for the FABProgressCircle library
 * (com.github.jorgecastilloprz:FABProgressCircle), which is no longer
 * fetchable from JitPack. Draws a circular progress ring around the child
 * FAB. The app only hosts the view in its layout; the API surface kept here
 * matches the original library's public surface used by layouts/code.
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

    private var progressVisible = false
    private var arcAngle = 0f

    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeWidth = 3f * resources.displayMetrics.density
        // Telegram primary from the app theme (was the library's teal).
        val typed = context.obtainStyledAttributes(intArrayOf(androidx.appcompat.R.attr.colorPrimary))
        color = typed.getColor(0, 0xFF2481CC.toInt())
        typed.recycle()
    }
    private val ringBounds = RectF()

    private val spinRunnable = object : Runnable {
        override fun run() {
            arcAngle = (arcAngle + 10f) % 360f
            invalidate()
            if (progressVisible) postDelayed(this, 16L)
        }
    }

    init {
        setWillNotDraw(false)
        if (attrs != null) {
            val typed = context.obtainStyledAttributes(attrs, R.styleable.FABProgressCircle)
            reusable = typed.getBoolean(R.styleable.FABProgressCircle_reusable, false)
            typed.recycle()
        }
    }

    fun setRingColor(color: Int) {
        ringPaint.color = color
        invalidate()
    }

    fun attachListener(listener: FABProgressListener?) {
        this.listener = listener
    }

    fun showProgress() {
        if (progressVisible) return
        progressVisible = true
        removeCallbacks(spinRunnable)
        post(spinRunnable)
        invalidate()
    }

    fun hideProgress() {
        progressVisible = false
        removeCallbacks(spinRunnable)
        invalidate()
    }

    fun beginFinalAnimation() {
        hideProgress()
        listener?.onComplete()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (!progressVisible) return
        val child: View? = if (childCount > 0) getChildAt(0) else null
        val cx = width / 2f
        val cy = height / 2f
        val radius = (minOf(width, height) / 2f) - ringPaint.strokeWidth
        if (child != null && radius <= 0) return
        ringBounds.set(cx - radius, cy - radius, cx + radius, cy + radius)
        canvas.drawArc(ringBounds, arcAngle, 270f, false, ringPaint)
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(spinRunnable)
        super.onDetachedFromWindow()
    }
}
