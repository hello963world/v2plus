package com.hamkar.v2plus.ui

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.content.res.ColorStateList
import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.hamkar.v2plus.R
import com.hamkar.v2plus.core.log.AppLog
import java.util.WeakHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The app's ONE in-app notification component (owner redesign,
 * Dec 6, 2026) — replaces the scattered bottom Toasts:
 *
 *  - Position: TOP of the screen, attached to the foreground
 *    activity's decorView, below the status bar, inset by the
 *    standard screen_padding_h on both sides.
 *  - Look (owner's fixed spec, both themes): WHITE surface,
 *    BLACK text, corner_card radius, hairline edge + 6dp
 *    elevation — the banner carries its own style and does not
 *    follow the app theme.
 *  - Icon per kind (Lucide): SUCCESS check-circle in the Mint
 *    accent, ERROR alert-circle in the brand red, INFO info in
 *    black, UPDATE refresh in Mint.
 *  - Motion: slide-down + fade in on Motion tokens
 *    (DUR_MEDIUM / emphasizedDecelerate), fade/slide out
 *    (DUR_SHORT / emphasizedAccelerate); the system animator
 *    scale is honoured via Motion.duration, so reduced-motion
 *    users get instant state changes.
 *  - Lifetime: auto-dismiss after 2.6 s (short) / 4.2 s (long).
 *    ONE banner per activity: a new notification REPLACES the
 *    visible one in place (icon + text swap, timer restarted) —
 *    nothing stacks, nothing overlaps. Repeating the identical
 *    message just extends its timer without re-animating.
 *
 * Callers pass any Context: an Activity context banners on that
 * activity; application/service contexts banner on the tracked
 * foreground activity when the app is in the foreground; with no
 * activity available (app backgrounded) it falls back to a
 * platform Toast with the same text — the only Toast left in the
 * app, kept inside this component.
 *
 * The Android status-bar VPN notification is NOT touched by this
 * component; it belongs to the service and stays as-is.
 */
object Notifier {

    enum class Kind(
        val iconRes: Int,
        val iconColor: Int,
    ) {
        SUCCESS(R.drawable.ic_notify_success, Color.rgb(0x0F, 0x86, 0x6C)),
        ERROR(R.drawable.ic_notify_error, Color.rgb(0xDA, 0x39, 0x40)),
        INFO(R.drawable.ic_notify_info, Color.BLACK),
        UPDATE(R.drawable.ic_notify_update, Color.rgb(0x0F, 0x86, 0x6C)),
    }

    const val DISMISS_SHORT_MS = 2600L
    const val DISMISS_LONG_MS = 4200L

    private val mainHandler = Handler(Looper.getMainLooper())

    private class BannerState(
        val banner: View,
        val icon: ImageView,
        val text: TextView,
        var kind: Kind,
        var message: String,
        var dismiss: Runnable? = null,
    )

    private val states = WeakHashMap<Activity, BannerState>()
    private val trackingRegistered = AtomicBoolean(false)

    @Volatile
    private var foregroundActivity: Activity? = null

    fun show(context: Context, kind: Kind, message: String, long: Boolean = false) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post { show(context, kind, message, long) }
            return
        }
        try {
            ensureTracking(context)
            val activity = context.findActivity() ?: foregroundActivity
            if (activity == null || activity.isFinishing || activity.isDestroyed) {
                Toast.makeText(
                    context, message,
                    if (long) Toast.LENGTH_LONG else Toast.LENGTH_SHORT,
                ).show()
                return
            }
            showOnActivity(activity, kind, message, long)
        } catch (e: Exception) {
            // A notification must never break the flow that raised it.
            AppLog.w("Notifier", "show failed: ${e.message}")
        }
    }

    private fun showOnActivity(activity: Activity, kind: Kind, message: String, long: Boolean) {
        val decor = activity.window?.decorView as? ViewGroup ?: return
        val existing = states[activity]
        if (existing != null && existing.banner.parent === decor) {
            // Replace in place: swap content, restart the timer.
            existing.dismiss?.let { mainHandler.removeCallbacks(it) }
            val identical = existing.kind == kind && existing.message == message
            existing.kind = kind
            existing.message = message
            bind(existing, kind, message)
            if (!identical) {
                existing.banner.animate().cancel()
                existing.banner.alpha = 0.35f
                existing.banner.translationY = -6f * activity.resources.displayMetrics.density
                existing.banner.animate()
                    .alpha(1f)
                    .translationY(0f)
                    .setDuration(Motion.duration(activity, Motion.DUR_SHORT))
                    .setInterpolator(Motion.emphasizedDecelerate)
                    .start()
            }
            scheduleDismiss(activity, existing, long)
            return
        }

        val banner = LayoutInflater.from(activity)
            .inflate(R.layout.view_notifier_banner, decor, false)
        val state = BannerState(
            banner = banner,
            icon = banner.findViewById(R.id.notifier_icon),
            text = banner.findViewById(R.id.notifier_text),
            kind = kind,
            message = message,
        )
        bind(state, kind, message)
        val density = activity.resources.displayMetrics.density
        val marginH = activity.resources.getDimensionPixelSize(R.dimen.screen_padding_h)
        val insetTop = ViewCompat.getRootWindowInsets(decor)
            ?.getInsets(WindowInsetsCompat.Type.statusBars())?.top ?: 0
        val params = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.TOP,
        ).apply {
            leftMargin = marginH
            rightMargin = marginH
            topMargin = insetTop + (8f * density).toInt()
        }
        decor.addView(banner, params)
        states[activity] = state
        // Slide-down entry once the height is known.
        banner.post {
            val enterMs = Motion.duration(activity, Motion.DUR_MEDIUM)
            if (enterMs <= 0L) {
                banner.alpha = 1f
                banner.translationY = 0f
            } else {
                banner.alpha = 0f
                banner.translationY = -banner.height.toFloat()
                banner.animate()
                    .alpha(1f)
                    .translationY(0f)
                    .setDuration(enterMs)
                    .setInterpolator(Motion.emphasizedDecelerate)
                    .start()
            }
        }
        scheduleDismiss(activity, state, long)
    }

    private fun bind(state: BannerState, kind: Kind, message: String) {
        state.icon.setImageResource(kind.iconRes)
        state.icon.imageTintList = ColorStateList.valueOf(kind.iconColor)
        state.text.text = message
        state.banner.contentDescription = message
    }

    private fun scheduleDismiss(activity: Activity, state: BannerState, long: Boolean) {
        val dismiss = Runnable { dismiss(activity, state) }
        state.dismiss = dismiss
        mainHandler.postDelayed(dismiss, if (long) DISMISS_LONG_MS else DISMISS_SHORT_MS)
    }

    private fun dismiss(activity: Activity, state: BannerState) {
        if (states[activity] !== state) return
        states.remove(activity)
        val banner = state.banner
        val exitMs = Motion.duration(activity, Motion.DUR_SHORT)
        if (exitMs <= 0L || banner.parent == null) {
            (banner.parent as? ViewGroup)?.removeView(banner)
            return
        }
        banner.animate()
            .alpha(0f)
            .translationY(-banner.height / 2f)
            .setDuration(exitMs)
            .setInterpolator(Motion.emphasizedAccelerate)
            .withEndAction { (banner.parent as? ViewGroup)?.removeView(banner) }
            .start()
    }

    /** QA hook: drop every banner + tracked state immediately. */
    fun resetForTest() {
        mainHandler.removeCallbacksAndMessages(null)
        for ((activity, state) in states.entries.toList()) {
            (state.banner.parent as? ViewGroup)?.removeView(state.banner)
            states.remove(activity)
        }
        foregroundActivity = null
    }

    private fun Context.findActivity(): Activity? {
        var ctx: Context? = this
        while (ctx is ContextWrapper) {
            if (ctx is Activity) return ctx
            ctx = ctx.baseContext
        }
        return null
    }

    private fun ensureTracking(context: Context) {
        if (!trackingRegistered.compareAndSet(false, true)) return
        val app = context.applicationContext as? Application ?: return
        app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityResumed(activity: Activity) {
                foregroundActivity = activity
            }

            override fun onActivityPaused(activity: Activity) {
                if (foregroundActivity === activity) foregroundActivity = null
            }

            override fun onActivityDestroyed(activity: Activity) {
                states[activity]?.dismiss?.let { mainHandler.removeCallbacks(it) }
                states.remove(activity)
                if (foregroundActivity === activity) foregroundActivity = null
            }

            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
            override fun onActivityStarted(activity: Activity) = Unit
            override fun onActivityStopped(activity: Activity) = Unit
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
        })
    }
}
