package com.hamkar.v2plus.ui

import android.animation.Animator
import android.animation.ArgbEvaluator
import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.app.Activity
import android.app.ActivityOptions
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.TransitionDrawable
import android.provider.Settings
import android.util.TypedValue
import android.view.MotionEvent
import android.view.View
import android.view.animation.LinearInterpolator
import android.view.animation.PathInterpolator
import android.widget.EdgeEffect
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.DefaultItemAnimator
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.floatingactionbutton.FloatingActionButton
import com.hamkar.v2plus.R
import java.util.WeakHashMap

/**
 * Shared motion system for the app.
 *
 * Design goals:
 *  - transform/alpha only (cheap at 120 Hz, no layout thrash),
 *  - one token scale (see DUR_* below): panels and entrances get
 *    enough travel time to read as fluid on a 120 Hz display, micro
 *    feedback stays short; emphasized curves for travel, a shared
 *    spring for settles, a cosine curve for seamless loops,
 *  - every duration honours the system animator-duration scale, so a
 *    user who turned animations off (scale 0) gets instant state changes,
 *  - animators are always cancelled before a view/activity goes away.
 */
object Motion {

    /** Material "emphasized decelerate" approximation. */
    val emphasizedDecelerate = PathInterpolator(0.05f, 0.7f, 0.1f, 1f)

    /** Material "standard" curve for small state changes. */
    val standard = PathInterpolator(0.2f, 0f, 0f, 1f)

    /** Material "emphasized accelerate": exits leave slowly, then snap away. */
    val emphasizedAccelerate = PathInterpolator(0.3f, 0f, 0.8f, 0.15f)

    /**
     * Damped-spring curve shared by the connect button and press
     * feedback: settles at 1 with one small, chic overshoot. Defined
     * once here so every springy surface in the app feels identical
     * (ConnectButtonVisual previously carried its own copy).
     */
    val spring = android.view.animation.Interpolator { input ->
        val t = input.coerceIn(0f, 1f).toDouble()
        (1.0 - kotlin.math.exp(-5.2 * t) * kotlin.math.cos(10.5 * t)).toFloat()
    }

    /**
     * Cosine ease-in-out for INFINITE REVERSE loops (breathing /
     * pulse waves). A decelerate curve reversed every half-period
     * has a velocity kink at each turnaround — the visible "tick"
     * that made the loops feel mechanical. The cosine curve has
     * zero velocity at both ends, so a reversed loop is seamless.
     */
    val smoothLoop = android.view.animation.Interpolator { input ->
        val t = input.coerceIn(0f, 1f).toDouble()
        (0.5 - 0.5 * kotlin.math.cos(Math.PI * t)).toFloat()
    }

    // -- Motion tokens -------------------------------------------------------
    //
    // One duration scale for the whole app (base ms, before the
    // system animator scale is applied by duration()). The previous
    // system topped out at 250 ms with most transitions at 150-220 ms,
    // which read as stiff/dry on a 120 Hz panel: motion was over
    // before the eye could follow it. Panels now get a real travel
    // time (300 ms), entrances 340 ms, and only true micro-feedback
    // (press) stays under 150 ms. Nothing exceeds 450 ms.
    // res/values/motion.xml mirrors these values for the anim XMLs.

    /** Press feedback and other sub-150 ms micro-interactions. */
    const val DUR_MICRO = 120L

    /** Small fades: label crossfades, quick settles, item removals. */
    const val DUR_SHORT = 180L

    /** Standard content motion: visibility fades, tints, dialogs. */
    const val DUR_MEDIUM = 260L

    /** Panel switches (home <-> locations) and other large moves. */
    const val DUR_PANEL = 300L

    /** Entrances: first-show rises and staggered row arrivals. */
    const val DUR_ENTER = 340L

    /** Per-row stagger step for entrances (total capped by callers). */
    const val STAGGER_MS = 40L

    // Settings.Global reads go through the content resolver (binder
    // IPC); duration() is called for every animation and row bind,
    // so cache the scale briefly. A changed system setting takes
    // effect within half a second, which is imperceptible.
    @Volatile
    private var cachedScale = 1f

    @Volatile
    private var cachedScaleAtMs = 0L

    fun animatorScale(context: Context): Float {
        val now = android.os.SystemClock.uptimeMillis()
        if (now - cachedScaleAtMs < 500L) return cachedScale
        cachedScaleAtMs = now
        cachedScale = try {
            Settings.Global.getFloat(
                context.contentResolver,
                Settings.Global.ANIMATOR_DURATION_SCALE,
                1f,
            )
        } catch (e: Exception) {
            1f
        }
        return cachedScale
    }

    fun animationsEnabled(context: Context): Boolean = animatorScale(context) > 0f

    /** Base duration scaled by the system animator-duration setting. */
    fun duration(context: Context, baseMs: Long): Long {
        val scale = animatorScale(context)
        return if (scale <= 0f) 0L else (baseMs * scale).toLong().coerceAtLeast(1L)
    }

    /**
     * Smooth-scroll treatment shared by the server, per-app and log lists:
     * tuned item animator, larger view cache + prefetch so flings do not
     * bind on the critical path, and a theme-coloured overscroll glow.
     *
     * Callers must give the RecyclerView a bounded height (match_parent /
     * weighted), never wrap_content inside a scroll container, or view
     * recycling is disabled and every row is inflated up front.
     */
    fun RecyclerView.configureSmoothMotion() {
        val ctx = context
        itemAnimator = DefaultItemAnimator().apply {
            addDuration = duration(ctx, DUR_MEDIUM)
            removeDuration = duration(ctx, DUR_SHORT)
            moveDuration = duration(ctx, DUR_PANEL)
            changeDuration = duration(ctx, DUR_SHORT)
            // Change animations rebind + crossfade the whole row;
            // ping/selection payload updates already animate the
            // changed views themselves, so the animator-level
            // crossfade only doubles bind/draw work per ping result.
            supportsChangeAnimations = false
        }
        setItemViewCacheSize(12)
        recycledViewPool.setMaxRecycledViews(0, 24)
        (layoutManager as? LinearLayoutManager)?.initialPrefetchItemCount = 6
        isNestedScrollingEnabled = true
        overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS

        val edgeColor = resolveThemeColor(ctx, com.google.android.material.R.attr.colorPrimary)
        edgeEffectFactory = object : RecyclerView.EdgeEffectFactory() {
            override fun createEdgeEffect(view: RecyclerView, direction: Int): EdgeEffect {
                return EdgeEffect(view.context).apply {
                    if (edgeColor != Color.TRANSPARENT) color = edgeColor
                }
            }
        }
    }

    private fun resolveThemeColor(context: Context, attr: Int): Int {
        val value = TypedValue()
        return if (context.theme.resolveAttribute(attr, value, true)) {
            if (value.resourceId != 0) {
                ContextCompat.getColor(context, value.resourceId)
            } else {
                value.data
            }
        } else {
            Color.TRANSPARENT
        }
    }

    /** Fade + gentle rise, used for the toolbar / test bar on launch. */
    fun View.animateIn(delayMs: Long = 0L, riseDp: Float = 12f) {
        val total = duration(context, DUR_ENTER)
        if (total == 0L) {
            alpha = 1f
            translationY = 0f
            return
        }
        animate().cancel()
        alpha = 0f
        translationY = riseDp * resources.displayMetrics.density
        animate()
            .alpha(1f)
            .translationY(0f)
            .setStartDelay(delayMs)
            .setDuration(total)
            .setInterpolator(emphasizedDecelerate)
            .start()
    }

    /** Crossfade a label when its text actually changes. */
    fun TextView.setTextAnimated(newText: CharSequence) {
        if (text?.toString() == newText.toString()) return
        val total = duration(context, DUR_SHORT)
        if (total == 0L || !isShown) {
            text = newText
            alpha = 1f
            return
        }
        animate().cancel()
        animate()
            .alpha(0f)
            .setDuration(total / 2)
            .setInterpolator(standard)
            .withEndAction {
                text = newText
                animate()
                    .alpha(1f)
                    .setDuration(total / 2)
                    .setInterpolator(standard)
                    .start()
            }
            .start()
    }

    /** Fade/slide a view in or out without leaving it half-transparent. */
    fun View.setVisibleAnimated(visible: Boolean) {
        val total = duration(context, DUR_MEDIUM)
        animate().cancel()
        if (total == 0L) {
            visibility = if (visible) View.VISIBLE else View.GONE
            alpha = 1f
            translationY = 0f
            return
        }
        if (visible) {
            if (visibility != View.VISIBLE) {
                alpha = 0f
                translationY = 8f * resources.displayMetrics.density
                visibility = View.VISIBLE
            }
            animate()
                .alpha(1f)
                .translationY(0f)
                .setDuration(total)
                .setInterpolator(emphasizedDecelerate)
                .start()
        } else if (visibility == View.VISIBLE) {
            animate()
                .alpha(0f)
                .translationY(8f * resources.displayMetrics.density)
                .setDuration(total)
                .setInterpolator(emphasizedAccelerate)
                .withEndAction {
                    visibility = View.GONE
                    alpha = 1f
                    translationY = 0f
                }
                .start()
        }
    }

    /**
     * Panel-switch entrance (home <-> locations): the incoming panel
     * fades in while travelling a short distance from the side it
     * conceptually comes from — locations from the end side, home
     * back from the start side (mirrored in RTL). The outgoing panel
     * is already GONE (showPanel's synchronous visibility writes are
     * asserted by tests and by the bottom-nav sync), so this is a
     * Material "fade through": no hard content pop, the new panel
     * materialises with motion instead of snapping in. Transform /
     * alpha only; with animations disabled the panel is simply at
     * rest. Call ONLY when the panel actually changed visibility.
     */
    fun View.animatePanelIn(forward: Boolean) {
        val total = duration(context, DUR_PANEL)
        animate().cancel()
        if (total == 0L) {
            alpha = 1f
            translationX = 0f
            return
        }
        val rtl = layoutDirection == View.LAYOUT_DIRECTION_RTL
        var offset = 20f * resources.displayMetrics.density
        if (forward == rtl) offset = -offset
        alpha = 0f
        translationX = offset
        animate()
            .alpha(1f)
            .translationX(0f)
            .setDuration(total)
            .setInterpolator(emphasizedDecelerate)
            .start()
    }

    /**
     * Content-swap entrance for an already-visible container whose
     * contents were just replaced (locations tab switch): a shorter,
     * subtler version of the panel move — fade + 14 dp travel in
     * [direction] (+1 = from the end side, -1 = from the start side,
     * pre-orientation; RTL is resolved here).
     */
    fun View.animateContentIn(direction: Int) {
        val total = duration(context, DUR_MEDIUM)
        animate().cancel()
        if (total == 0L) {
            alpha = 1f
            translationX = 0f
            return
        }
        val rtl = layoutDirection == View.LAYOUT_DIRECTION_RTL
        var offset = 14f * resources.displayMetrics.density * direction
        if (rtl) offset = -offset
        alpha = 0f
        translationX = offset
        animate()
            .alpha(1f)
            .translationX(0f)
            .setDuration(total)
            .setInterpolator(emphasizedDecelerate)
            .start()
    }

    /**
     * Crossfade a view's background drawable to [newRes] (hero
     * gradient state changes): the old and new gradients blend over
     * DUR_PANEL instead of the previous instant setBackgroundResource
     * swap. With animations disabled the new background is set
     * directly. Draw-only — no layout, no transform.
     */
    fun View.crossfadeBackground(newRes: Int) {
        val total = duration(context, DUR_PANEL)
        val newDrawable = ContextCompat.getDrawable(context, newRes) ?: return
        val old = background
        if (total == 0L || old == null) {
            background = newDrawable
            return
        }
        val transition = TransitionDrawable(arrayOf(old, newDrawable))
        transition.isCrossFadeEnabled = true
        background = transition
        transition.startTransition(total.toInt())
    }

    /**
     * Staggered one-by-one entrance for the rows currently laid out:
     * fade + gentle rise, ~50 ms apart, total capped so long lists
     * never feel slow. Transform/alpha only; honours animator scale.
     * Call after a list-content change (not on ping updates).
     */
    fun RecyclerView.animateRowsInStaggered() {
        if (!animationsEnabled(context)) return
        val rise = 18f * resources.displayMetrics.density
        val rowDuration = duration(context, DUR_ENTER)
        for (i in 0 until childCount) {
            val child = getChildAt(i)
            child.animate().cancel()
            child.alpha = 0f
            child.translationY = rise
            child.animate()
                .alpha(1f)
                .translationY(0f)
                .setStartDelay(minOf(i * STAGGER_MS, 320L))
                .setDuration(rowDuration)
                .setInterpolator(emphasizedDecelerate)
                .start()
        }
    }

    /** Small press/selection pulse on a list row (transform only). */
    fun View.pulse() {
        val total = duration(context, DUR_MEDIUM)
        if (total == 0L) return
        animate().cancel()
        scaleX = 0.985f
        scaleY = 0.985f
        animate()
            .scaleX(1f)
            .scaleY(1f)
            .setDuration(total)
            .setInterpolator(spring)
            .start()
    }

    private val fabTintAnimatorKey = R.id.motion_fab_tint_animator

    /**
     * FAB connect-state morph: background tint crossfades between the
     * connected/disconnected colours while Material's own show/hide
     * scale animation runs. Any in-flight tint animator is cancelled.
     */
    fun FloatingActionButton.animateState(tint: ColorStateList, show: Boolean) {
        (getTag(fabTintAnimatorKey) as? ValueAnimator)?.cancel()
        val total = duration(context, DUR_MEDIUM)
        val from = backgroundTintList?.defaultColor ?: Color.TRANSPARENT
        val to = tint.defaultColor
        if (total == 0L || from == to) {
            backgroundTintList = tint
        } else {
            val animator = ValueAnimator.ofObject(ArgbEvaluator(), from, to).apply {
                duration = total
                interpolator = standard
                addUpdateListener { backgroundTintList = ColorStateList.valueOf(it.animatedValue as Int) }
            }
            setTag(fabTintAnimatorKey, animator)
            animator.start()
        }
        if (show) {
            if (!isShown) {
                scaleX = 0.9f
                scaleY = 0.9f
                show()
            }
            // Subtle bounce on every show (connect/disconnect morph),
            // transform only, no shadow/elevation change. The settle
            // leg runs on the shared spring so the FAB lands with the
            // same soft overshoot as the connect glyph itself.
            animate().cancel()
            animate().scaleX(1.07f).scaleY(1.07f)
                .setDuration(duration(context, DUR_SHORT))
                .setInterpolator(emphasizedDecelerate)
                .withEndAction {
                    animate().scaleX(1f).scaleY(1f)
                        .setDuration(duration(context, DUR_MEDIUM))
                        .setInterpolator(spring)
                        .start()
                }
                .start()
        } else {
            hide()
        }
    }

    fun FloatingActionButton.cancelMotion() {
        replaceLoopAnimator(null)
        (getTag(fabTintAnimatorKey) as? ValueAnimator)?.cancel()
        setTag(fabTintAnimatorKey, null)
        animate().cancel()
    }

    /** Shared-axis style activity transition (fade + slight X shift). */
    fun Activity.startActivitySmooth(intent: Intent) {
        if (!animationsEnabled(this)) {
            startActivity(intent)
            return
        }
        val options = ActivityOptions.makeCustomAnimation(
            this,
            R.anim.activity_enter,
            R.anim.activity_exit,
        )
        startActivity(intent, options.toBundle())
    }

    @Suppress("DEPRECATION")
    fun Activity.startActivityForResultSmooth(intent: Intent, requestCode: Int) {
        if (!animationsEnabled(this)) {
            startActivityForResult(intent, requestCode)
            return
        }
        val options = ActivityOptions.makeCustomAnimation(
            this,
            R.anim.activity_enter,
            R.anim.activity_exit,
        )
        startActivityForResult(intent, requestCode, options.toBundle())
    }

    /** Apply the shared window animation to a secondary activity. */
    fun Activity.applyWindowMotion() {
        if (animationsEnabled(this)) {
            window.setWindowAnimations(R.style.Animation_V2PLUS_Window)
        }
    }

    @Suppress("DEPRECATION")
    fun Activity.finishSmooth() {
        finish()
        if (animationsEnabled(this)) {
            overridePendingTransition(R.anim.activity_pop_enter, R.anim.activity_pop_exit)
        }
    }

    // -- toolbar / FAB button animations -------------------------------------
    //
    // Loop animators (spin/pulse) are tracked per view so a state change
    // or onDestroy can always cancel them; WeakHashMap avoids leaking
    // toolbar action views across recreates.

    private val loopAnimators = WeakHashMap<View, Animator>()

    private fun View.replaceLoopAnimator(animator: Animator?) {
        loopAnimators.remove(this)?.cancel()
        if (animator != null) loopAnimators[this] = animator
    }

    /** Cancel any spin/pulse loop and reset transform to rest state. */
    fun View.cancelButtonMotion() {
        replaceLoopAnimator(null)
        animate().cancel()
        rotation = 0f
        scaleX = 1f
        scaleY = 1f
        alpha = 1f
        translationX = 0f
    }

    /**
     * Subscription-update button: continuous refresh-icon rotation while
     * the update runs. With animations disabled the icon simply dims.
     */
    fun View.startIconSpin() {
        val total = duration(context, 900)
        animate().cancel()
        if (total == 0L) {
            alpha = 0.55f
            return
        }
        alpha = 1f
        val spin = ObjectAnimator.ofFloat(this, View.ROTATION, rotation % 360f, rotation % 360f + 360f).apply {
            duration = total
            interpolator = LinearInterpolator()
            repeatCount = ObjectAnimator.INFINITE
        }
        replaceLoopAnimator(spin)
        spin.start()
    }

    /**
     * Stop the update spin: settle rotation to a full turn, then a small
     * success pop (scale) or a subtle error shake. [success] null = plain
     * settle (e.g. coalesced/debounced run).
     */
    fun View.stopIconSpin(success: Boolean?) {
        replaceLoopAnimator(null)
        val total = duration(context, DUR_MEDIUM)
        alpha = 1f
        if (total == 0L) {
            rotation = 0f
            return
        }
        val target = (Math.ceil((rotation % 360f) / 360.0) * 360.0).toFloat()
            .let { if (it == rotation % 360f) it + 360f else it }
        animate().cancel()
        animate().rotation(target).setDuration(total)
            .setInterpolator(emphasizedDecelerate)
            .withEndAction {
                rotation = 0f
                when (success) {
                    true -> successPop()
                    false -> errorShake()
                    null -> Unit
                }
            }.start()
    }

    /** Brief scale pop signalling success (check-morph substitute). */
    fun View.successPop() {
        val total = duration(context, DUR_MEDIUM)
        if (total == 0L) return
        animate().cancel()
        scaleX = 1f; scaleY = 1f
        animate().scaleX(1.18f).scaleY(1.18f).setDuration(total / 2)
            .setInterpolator(emphasizedDecelerate)
            .withEndAction {
                animate().scaleX(1f).scaleY(1f).setDuration(total / 2)
                    .setInterpolator(spring).start()
            }.start()
    }

    /** Subtle horizontal shake signalling failure. */
    fun View.errorShake() {
        val total = duration(context, DUR_PANEL)
        if (total == 0L) return
        val amp = 3f * resources.displayMetrics.density
        animate().cancel()
        ObjectAnimator.ofFloat(
            this, View.TRANSLATION_X, 0f, -amp, amp, -amp * 0.6f, amp * 0.6f, 0f,
        ).apply {
            duration = total
            interpolator = standard
        }.start()
    }

    /**
     * Ping button: gentle scale/alpha pulse wave while ping-all runs,
     * synced by the caller to PingGate in-flight state.
     */
    fun View.startPulseLoop() {
        val total = duration(context, 560)
        animate().cancel()
        if (total == 0L) {
            alpha = 0.55f
            return
        }
        alpha = 1f
        val pulse = ObjectAnimator.ofFloat(this, View.SCALE_X, 1f, 1.14f).apply {
            duration = total
            interpolator = smoothLoop
            repeatCount = ObjectAnimator.INFINITE
            repeatMode = ObjectAnimator.REVERSE
            addUpdateListener {
                val v = it.animatedValue as Float
                scaleY = v
                alpha = 1f - (v - 1f) * 1.4f
            }
        }
        replaceLoopAnimator(pulse)
        pulse.start()
    }

    /** Stop the ping pulse and settle; success pop / error shake as above. */
    fun View.stopPulseLoop(success: Boolean?) {
        replaceLoopAnimator(null)
        val total = duration(context, DUR_SHORT)
        alpha = 1f
        if (total == 0L) {
            scaleX = 1f; scaleY = 1f
            return
        }
        animate().cancel()
        animate().scaleX(1f).scaleY(1f).alpha(1f).setDuration(total)
            .setInterpolator(emphasizedDecelerate)
            .withEndAction {
                when (success) {
                    true -> successPop()
                    false -> errorShake()
                    null -> Unit
                }
            }.start()
    }

    /**
     * Connect FAB press feedback: scale down on press, spring back on
     * release/cancel. Returns false from the touch listener so click
     * handling is never blocked.
     */
    fun View.installPressFeedback() {
        setOnTouchListener { view, event ->
            val total = duration(view.context, DUR_MICRO)
            if (total > 0L) {
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> view.animate().cancel().let {
                        view.animate().scaleX(0.93f).scaleY(0.93f)
                            .setDuration(total).setInterpolator(standard).start()
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL ->
                        view.animate().scaleX(1f).scaleY(1f)
                            .setDuration(duration(view.context, DUR_MEDIUM))
                            .setInterpolator(spring).start()
                }
            }
            false
        }
    }

    /** Connecting FAB: soft breathing pulse under the progress ring. */
    fun FloatingActionButton.startConnectingPulse() {
        val total = duration(context, 720)
        if (total == 0L) return
        val pulse = ObjectAnimator.ofFloat(this, View.SCALE_X, 1f, 1.06f).apply {
            duration = total
            interpolator = smoothLoop
            repeatCount = ObjectAnimator.INFINITE
            repeatMode = ObjectAnimator.REVERSE
            addUpdateListener { scaleY = it.animatedValue as Float }
        }
        replaceLoopAnimator(pulse)
        pulse.start()
    }

    /** Kill-switch blocked FAB: slower, deeper pulse (distinct state). */
    fun FloatingActionButton.startBlockedPulse() {
        val total = duration(context, 980)
        if (total == 0L) return
        val pulse = ObjectAnimator.ofFloat(this, View.ALPHA, 1f, 0.72f).apply {
            duration = total
            interpolator = smoothLoop
            repeatCount = ObjectAnimator.INFINITE
            repeatMode = ObjectAnimator.REVERSE
        }
        replaceLoopAnimator(pulse)
        pulse.start()
    }

    fun FloatingActionButton.stopLoopPulse() {
        replaceLoopAnimator(null)
        animate().cancel()
        scaleX = 1f; scaleY = 1f; alpha = 1f
    }
}
