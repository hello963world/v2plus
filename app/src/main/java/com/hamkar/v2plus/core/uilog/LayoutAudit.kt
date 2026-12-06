package com.hamkar.v2plus.core.uilog

import android.app.Activity
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.appcompat.widget.Toolbar

/**
 * Post-layout visual audit: after a screen becomes visible and
 * settles, walk its view hierarchy once, flatten it into
 * [ViewNodeSnapshot]s and let the pure [LayoutAuditor] judge it.
 *
 * This is how a *rendered* defect — a doubled header, an extra
 * shadow, a clipped card — becomes a log line a reader can act on
 * without ever seeing the screen. The audit runs at most once per
 * screen-show (plus once after a panel switch) and de-duplicates
 * through [UiLog], so it never spams the log or the UI thread:
 * one tree walk of a settled hierarchy, well under a millisecond
 * for this app's screens.
 *
 * FE-3: scheduling is gated behind Developer Mode ([DiagnosticsGate]);
 * for normal users this walk never runs at all.
 */
object LayoutAudit {

    /** Design scale: flat tokens are 0dp, home cards 2dp; 8dp is slack. */
    private const val MAX_ELEVATION_DP = 8f

    private const val SETTLE_MS = 350L

    /**
     * Schedules the post-layout walk. Returns true when a walk was
     * actually scheduled. FE-3: no-op (returns false) unless
     * Developer Mode is on — see [DiagnosticsGate].
     */
    fun schedule(activity: Activity, screen: String): Boolean {
        try {
            if (!DiagnosticsGate.enabled()) return false
            val decor = activity.window?.decorView ?: return false
            decor.postDelayed({
                try {
                    if (activity.isFinishing || activity.isDestroyed) return@postDelayed
                    run(activity, screen)
                } catch (e: Exception) {
                    // An audit must never break the screen it audits.
                }
            }, SETTLE_MS)
            return true
        } catch (e: Exception) {
            // ignore
            return false
        }
    }

    fun run(activity: Activity, screen: String) {
        val root = activity.window?.decorView as? ViewGroup ?: return
        val density = activity.resources.displayMetrics.density
        val nodes = ArrayList<ViewNodeSnapshot>()
        walk(root, "root", nodes, cardDepth = -1)
        val anomalies = LayoutAuditor.audit(
            screen, nodes, maxElevationPx = MAX_ELEVATION_DP * density,
        )
        for (anomaly in anomalies) UiLog.anomaly(anomaly)
    }

    private fun walk(
        view: View,
        path: String,
        out: MutableList<ViewNodeSnapshot>,
        cardDepth: Int,
    ) {
        val parent = view.parent as? View
        val isCard = view.javaClass.simpleName.contains("CardView")
        out += ViewNodeSnapshot(
            path = path,
            className = view.javaClass.simpleName,
            idName = idName(view),
            text = (view as? TextView)?.text?.toString().orEmpty(),
            visible = view.visibility == View.VISIBLE && view.isShown,
            left = view.left,
            top = view.top,
            width = view.width,
            height = view.height,
            parentWidth = parent?.width ?: 0,
            parentHeight = parent?.height ?: 0,
            parentClassName = parent?.javaClass?.simpleName.orEmpty(),
            elevationPx = view.elevation,
            isCard = isCard,
            cardAncestorDepth = cardDepth,
            headerRole = isHeaderRole(view),
        )
        if (view is ViewGroup) {
            val childCardDepth = when {
                isCard && view.elevation > 0f -> 0
                cardDepth >= 0 -> cardDepth + 1
                else -> -1
            }
            for (i in 0 until view.childCount) {
                walk(view.getChildAt(i), "$path/$i", out, childCardDepth)
            }
        }
    }

    private fun isHeaderRole(view: View): Boolean {
        if (view is Toolbar) return true
        val id = idName(view).lowercase()
        if (id.contains("toolbar")) return true
        // A screen's header block: id says header/appbar and it sits
        // in the top quarter of its parent (headers live at the top).
        if ((id.contains("header") || id.contains("appbar")) &&
            view.parent != null &&
            (view.parent as? View)?.height?.let { it == 0 || view.top < it / 4 } == true
        ) return true
        // A title TextView inside a toolbar/header container counts.
        if (view is TextView && id.contains("title")) {
            var p = view.parent as? View
            while (p != null) {
                if (p is Toolbar) return true
                val pid = idName(p).lowercase()
                if (pid.contains("header") || pid.contains("appbar")) return true
                p = p.parent as? View
            }
        }
        return false
    }

    fun idName(view: View): String {
        return try {
            if (view.id == View.NO_ID) "" else view.resources.getResourceEntryName(view.id)
        } catch (e: Exception) {
            ""
        }
    }
}
