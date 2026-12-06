package com.hamkar.v2plus.ui

import android.animation.ValueAnimator
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.Drawable
import android.os.Build
import android.view.MotionEvent
import android.view.animation.Interpolator
import com.github.jorgecastilloprz.ConnectButtonState
import com.google.android.material.floatingactionbutton.FloatingActionButton
import com.hamkar.v2plus.R

/**
 * Icon/press half of the connect-button redesign.
 *
 * The gradient disc and rings are drawn by FABProgressCircle behind the FAB;
 * this file makes the FAB itself completely flat and animates only the
 * Lucide power glyph (scale/alpha) plus a springy press response.
 * The circular button shape never morphs, and the glyph NEVER rotates:
 * a resting -8 degree tilt in the disconnected state (and the rocking
 * loops while connecting/blocked) made the icon look crooked on device
 * (owner report Dec 5, 2026) — the glyph's own geometry is centred
 * (painted bbox centre (12.04, 11.98) of its 24-unit viewport), so
 * rotation was the only defect. QaConnectButtonRobolectricTest pins
 * rotation == 0 in every resting state.
 */
object ConnectButtonVisual {

    private val iconKey = R.id.motion_connect_icon
    private val stateAnimatorKey = R.id.motion_connect_state_animator
    private val loopAnimatorKey = R.id.motion_connect_loop_animator
    private val pressAnimatorKey = R.id.motion_connect_press_animator

    private fun FloatingActionButton.iconColorFor(state: ConnectButtonState): Int = when (state) {
        // The glyph always sits on the white power disc — FABProgressCircle
        // paints the disc white in BOTH themes — so it must use the
        // on-white (light) state colours in both themes. The dark variants
        // are tuned for dark surfaces: connected_color_dark #54C24A on the
        // white disc is only ~2.3:1 and washes out in dark mode.
        ConnectButtonState.DISCONNECTED -> context.getColor(R.color.disconnected_color_light)
        ConnectButtonState.CONNECTING,
        ConnectButtonState.CONNECTED -> context.getColor(R.color.connected_color_light)
        ConnectButtonState.BLOCKED -> 0xFFD97706.toInt()
    }

    // The spring and emphasized curves live in Motion now (one shared
    // definition for the whole app); these aliases keep the call
    // sites below unchanged.
    private val emphasizedDecelerate = Motion.emphasizedDecelerate
    private val springInterpolator = Motion.spring

    /**
     * Install the flat visual once. Material's state-list animator is the
     * usual source of the unwanted pressed/hover shadow, so it is removed;
     * compat elevation, elevation, translationZ and outline shadow colours
     * are all pinned to zero/transparent in every state.
     */
    fun FloatingActionButton.installConnectVisual(initialState: ConnectButtonState) {
        removeConnectShadow()
        backgroundTintList = ColorStateList.valueOf(Color.TRANSPARENT)
        setRippleColor(ColorStateList.valueOf(0x33FFFFFF))
        imageTintList = ColorStateList.valueOf(iconColorFor(initialState))

        val current = drawable
        val icon = if (current is TransformingPowerIcon) {
            current
        } else {
            TransformingPowerIcon(current?.mutate()).also { setImageDrawable(it) }
        }
        setTag(iconKey, icon)
        setConnectVisualState(initialState, animate = false)
        installConnectPressFeedback()
    }

    fun FloatingActionButton.setConnectVisualState(
        state: ConnectButtonState,
        animate: Boolean = true,
    ) {
        removeConnectShadow()
        backgroundTintList = ColorStateList.valueOf(Color.TRANSPARENT)
        // White disc (ExpressVPN-style): glyph carries the state colour.
        imageTintList = ColorStateList.valueOf(iconColorFor(state))
        val icon = connectIcon() ?: return

        cancelAnimator(stateAnimatorKey)
        cancelAnimator(loopAnimatorKey)
        val total = if (animate) Motion.duration(context, 520) else 0L
        if (total == 0L) {
            icon.rotationDegrees = restingRotation(state)
            icon.iconScale = 1f
            icon.iconAlpha = 255
            scaleX = 1f
            scaleY = 1f
            alpha = 1f
            invalidate()
            startStateLoop(state)
            return
        }

        val fromRotation = icon.rotationDegrees
        val fromIconScale = icon.iconScale
        val fromButtonScale = scaleX
        val targetRotation = restingRotation(state)
        val dipScale = when (state) {
            ConnectButtonState.CONNECTED -> 0.94f
            ConnectButtonState.CONNECTING -> 0.97f
            ConnectButtonState.BLOCKED -> 0.96f
            ConnectButtonState.DISCONNECTED -> 1.03f
        }
        val animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = total
            interpolator = springInterpolator
            addUpdateListener { valueAnimator ->
                val fraction = valueAnimator.animatedFraction
                icon.rotationDegrees =
                    fromRotation + (targetRotation - fromRotation) * fraction
                icon.iconScale = fromIconScale + (1f - fromIconScale) * fraction
                val buttonScale = dipScale + (1f - dipScale) * fraction
                // Blend from wherever a press/previous transition left us.
                val blended = fromButtonScale + (buttonScale - fromButtonScale) *
                    minOf(1f, fraction * 1.6f)
                scaleX = blended
                scaleY = blended
                invalidate()
            }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: android.animation.Animator) {
                    if (getTag(stateAnimatorKey) === this@apply) {
                        setTag(stateAnimatorKey, null)
                        scaleX = 1f
                        scaleY = 1f
                        icon.rotationDegrees = targetRotation
                        icon.iconScale = 1f
                        startStateLoop(state)
                    }
                }

                override fun onAnimationCancel(animation: android.animation.Animator) {
                    if (getTag(stateAnimatorKey) === this@apply) {
                        setTag(stateAnimatorKey, null)
                    }
                }
            })
        }
        setTag(stateAnimatorKey, animator)
        animator.start()
    }

    /** Cancel every connect-button animator and restore the resting glyph. */
    fun FloatingActionButton.cancelConnectVisual() {
        cancelAnimator(stateAnimatorKey)
        cancelAnimator(loopAnimatorKey)
        cancelAnimator(pressAnimatorKey)
        animate().cancel()
        scaleX = 1f
        scaleY = 1f
        alpha = 1f
        connectIcon()?.apply {
            rotationDegrees = 0f
            iconScale = 1f
            iconAlpha = 255
        }
        removeConnectShadow()
        invalidate()
    }

    private fun FloatingActionButton.startStateLoop(state: ConnectButtonState) {
        if (state != ConnectButtonState.CONNECTING && state != ConnectButtonState.BLOCKED) return
        val icon = connectIcon() ?: return
        // Same mechanism as the stage rings: a REVERSE loop on the
        // cosine smoothLoop curve (zero velocity at both turnarounds),
        // so the glyph swell has no per-cycle tick. Half-periods keep
        // the old full-cycle lengths (1_150 ms connecting — one swell
        // per cycle now instead of two sine oscillations — and
        // 1_700 ms blocked).
        val halfPeriod = Motion.duration(
            context,
            if (state == ConnectButtonState.CONNECTING) 575L else 850L,
        )
        if (halfPeriod == 0L) return
        val animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = halfPeriod
            repeatCount = ValueAnimator.INFINITE
            repeatMode = ValueAnimator.REVERSE
            interpolator = Motion.smoothLoop
            addUpdateListener { valueAnimator ->
                val wave = valueAnimator.animatedFraction
                when (state) {
                    ConnectButtonState.CONNECTING -> {
                        // Scale-only pulse: the glyph must never tilt
                        // (owner order); the expanding rings are drawn
                        // by the stage behind it.
                        icon.iconScale = 1f + wave * 0.035f
                        icon.iconAlpha = 255
                    }
                    ConnectButtonState.BLOCKED -> {
                        icon.iconScale = 1f + wave * 0.045f
                        icon.iconAlpha = (205f + wave * 50f).toInt()
                    }
                    else -> Unit
                }
                invalidate()
            }
        }
        setTag(loopAnimatorKey, animator)
        animator.start()
    }

    private fun FloatingActionButton.installConnectPressFeedback() {
        setOnTouchListener { view, event ->
            val fab = view as FloatingActionButton
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> fab.animatePressScale(0.93f, 130L, emphasizedDecelerate)
                MotionEvent.ACTION_UP,
                MotionEvent.ACTION_CANCEL -> fab.animatePressScale(1f, 420L, springInterpolator)
            }
            false
        }
    }

    private fun FloatingActionButton.animatePressScale(
        target: Float,
        baseDurationMs: Long,
        interpolator: Interpolator,
    ) {
        cancelAnimator(pressAnimatorKey)
        val total = Motion.duration(context, baseDurationMs)
        if (total == 0L) {
            scaleX = target
            scaleY = target
            return
        }
        val from = scaleX
        val animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = total
            this.interpolator = interpolator
            addUpdateListener { valueAnimator ->
                val scale = from + (target - from) * valueAnimator.animatedFraction
                scaleX = scale
                scaleY = scale
            }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: android.animation.Animator) {
                    if (getTag(pressAnimatorKey) === this@apply) {
                        setTag(pressAnimatorKey, null)
                        scaleX = target
                        scaleY = target
                    }
                }
            })
        }
        setTag(pressAnimatorKey, animator)
        animator.start()
    }

    private fun FloatingActionButton.removeConnectShadow() {
        stateListAnimator = null
        compatElevation = 0f
        elevation = 0f
        translationZ = 0f
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            outlineSpotShadowColor = Color.TRANSPARENT
            outlineAmbientShadowColor = Color.TRANSPARENT
        }
    }

    private fun FloatingActionButton.connectIcon(): TransformingPowerIcon? {
        (getTag(iconKey) as? TransformingPowerIcon)?.let { return it }
        val current = drawable ?: return null
        if (current is TransformingPowerIcon) {
            setTag(iconKey, current)
            return current
        }
        return TransformingPowerIcon(current.mutate()).also {
            setImageDrawable(it)
            setTag(iconKey, it)
        }
    }

    private fun FloatingActionButton.cancelAnimator(key: Int) {
        val animator = getTag(key) as? ValueAnimator
        // Clear first: Animator.cancel() also fires onAnimationEnd, and
        // that callback must not resurrect a superseded state/loop.
        setTag(key, null)
        animator?.cancel()
    }

    /**
     * The glyph's resting rotation is 0 in EVERY state (owner order
     * Dec 5, 2026). DISCONNECTED previously rested at -8 degrees, which
     * read as a crooked icon on the phone; the state animator still
     * eases any in-flight rotation back to this value.
     */
    private fun restingRotation(state: ConnectButtonState): Float = 0f

    /**
     * Delegating drawable that rotates/scales only the Lucide power glyph.
     * The FAB and its circular gradient stay perfectly stable.
     */
    private class TransformingPowerIcon(
        private val base: Drawable?,
    ) : Drawable() {
        var rotationDegrees: Float = 0f
            set(value) {
                field = value
                invalidateSelf()
            }
        var iconScale: Float = 1f
            set(value) {
                field = value
                invalidateSelf()
            }
        var iconAlpha: Int = 255
            set(value) {
                field = value.coerceIn(0, 255)
                invalidateSelf()
            }

        override fun draw(canvas: Canvas) {
            val drawable = base ?: return
            drawable.bounds = bounds
            drawable.alpha = iconAlpha
            val save = canvas.save()
            canvas.rotate(rotationDegrees, bounds.exactCenterX(), bounds.exactCenterY())
            canvas.scale(iconScale, iconScale, bounds.exactCenterX(), bounds.exactCenterY())
            drawable.draw(canvas)
            canvas.restoreToCount(save)
        }

        override fun onBoundsChange(bounds: Rect) {
            super.onBoundsChange(bounds)
            base?.bounds = bounds
        }

        override fun setAlpha(alpha: Int) {
            iconAlpha = alpha
        }

        override fun getAlpha(): Int = iconAlpha

        override fun setColorFilter(colorFilter: ColorFilter?) {
            base?.colorFilter = colorFilter
            invalidateSelf()
        }

        @Deprecated("Deprecated in Java")
        override fun getOpacity(): Int = PixelFormat.TRANSLUCENT

        override fun getIntrinsicWidth(): Int = base?.intrinsicWidth ?: -1
        override fun getIntrinsicHeight(): Int = base?.intrinsicHeight ?: -1
    }
}
