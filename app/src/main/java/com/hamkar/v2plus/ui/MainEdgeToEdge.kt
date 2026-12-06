package com.hamkar.v2plus.ui

import android.view.View
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.drawerlayout.widget.DrawerLayout
import com.hamkar.v2plus.R

/**
 * MainActivity's edge-to-edge variant.
 *
 * The shared [applyEdgeToEdge] pads the whole content container by
 * the status-bar inset, which pushes the Home hero down with it:
 * the hero gradient stopped at the status bar and the band above it
 * showed the flat window background (owner complaint, Dec 5, 2026).
 *
 * Here the container keeps the side and bottom insets but NOT the
 * top one. Instead the top inset is applied as padding to the three
 * surfaces that can sit at the top of the window:
 *
 * - the Home hero ([R.id.home_hero]) — its background is the hero
 *   gradient itself, and a view's background fills its padding box,
 *   so the gradient extends edge-to-edge behind the status bar and
 *   the notch while the hamburger disc (a child, laid out inside
 *   the padding) stays clear of them;
 * - the Locations header ([R.id.locations_header]) — same trick on
 *   its page-background root, so switching panels never moves the
 *   top edge;
 * - the connection progress indicator — its padded strip is backed
 *   by the page colour (set in the layouts), so the connecting
 *   state shows no transparent gap above the hero.
 *
 * The full-screen progress overlay and the drawer keep the shared
 * helper's treatment (full top inset), and the system-bar insets
 * are consumed exactly like the helper does, so descendants never
 * apply them twice. Call after setContentView().
 */
fun MainActivity.applyMainEdgeToEdge() {
    WindowCompat.setDecorFitsSystemWindows(window, false)
    val root = findViewById<DrawerLayout>(R.id.drawer_layout) ?: return
    val container = findViewById<View>(R.id.main_content)?.parent as? View ?: return
    val tops = listOfNotNull(
        findViewById<View>(R.id.home_hero),
        findViewById<View>(R.id.locations_header),
        findViewById<View>(R.id.conn_progress_indicator),
    ).map { TopInsetPadding(it) }
    val containerBase = PaddingSnapshot(container)
    val overlayBase = findViewById<View>(R.id.llProgressBar)?.let { PaddingSnapshot(it) }
    val drawerBase = findViewById<View>(R.id.nav_view)?.let { PaddingSnapshot(it) }
    ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
        val bars = insets.getInsets(SYSTEM_BAR_TYPES)
        // Container: sides + bottom only. The top inset moves to the
        // hero / locations header / progress indicator above, whose
        // backgrounds fill the band behind the status bar.
        container.setPadding(
            containerBase.left + bars.left,
            containerBase.top,
            containerBase.right + bars.right,
            containerBase.bottom + bars.bottom,
        )
        overlayBase?.apply(
            left = bars.left, top = bars.top, right = bars.right, bottom = 0,
        )
        drawerBase?.apply(
            left = 0, top = bars.top, right = 0, bottom = bars.bottom,
        )
        tops.forEach { it.applyTop(bars.top) }
        WindowInsetsCompat.Builder(insets)
            .setInsets(SYSTEM_BAR_TYPES, Insets.NONE)
            .build()
    }
    ViewCompat.requestApplyInsets(root)
}

/** A view's padding captured once, before any inset is applied. */
private class PaddingSnapshot(private val view: View) {
    val left = view.paddingLeft
    val top = view.paddingTop
    val right = view.paddingRight
    val bottom = view.paddingBottom

    /** Sets padding to the captured base plus the given additions. */
    fun apply(left: Int, top: Int, right: Int, bottom: Int) {
        view.setPadding(
            this.left + left,
            this.top + top,
            this.right + right,
            this.bottom + bottom,
        )
    }
}

/** Adds a variable top inset on top of a view's own top padding. */
private class TopInsetPadding(private val view: View) {
    private val baseTop = view.paddingTop

    fun applyTop(insetTop: Int) {
        view.setPadding(
            view.paddingLeft,
            baseTop + insetTop,
            view.paddingRight,
            view.paddingBottom,
        )
    }
}
