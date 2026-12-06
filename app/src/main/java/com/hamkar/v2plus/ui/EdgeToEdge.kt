package com.hamkar.v2plus.ui

import android.app.Activity
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.drawerlayout.widget.DrawerLayout

/**
 * Edge-to-edge handling for targetSdk 35/36, where the system no
 * longer fits content inside the status/navigation bars (and the
 * opt-out attribute is ignored at targetSdk 36).
 *
 * The window draws behind the system bars; the activity's root view
 * receives the system-bar insets as padding so toolbars, lists and
 * the FAB stay clear of the bars while backgrounds extend under
 * them. Call after setContentView().
 *
 * DrawerLayout roots are special: DrawerLayout ignores its own
 * padding when laying out children, so padding the root leaves the
 * toolbar under the status bar. For those, the insets are applied
 * to the children instead (see [applyDrawerEdgeToEdge]).
 */
fun Activity.applyEdgeToEdge() {
    WindowCompat.setDecorFitsSystemWindows(window, false)
    val content = findViewById<ViewGroup>(android.R.id.content)
    val root = content.getChildAt(0) ?: return
    if (root is DrawerLayout) {
        applyDrawerEdgeToEdge(root)
    } else {
        applyRootPadding(root)
    }
    ViewCompat.requestApplyInsets(root)
}

private fun applyRootPadding(root: View) {
    val initialLeft = root.paddingLeft
    val initialTop = root.paddingTop
    val initialRight = root.paddingRight
    val initialBottom = root.paddingBottom
    ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
        val bars = insets.systemBarInsets()
        view.setPadding(
            initialLeft + bars.left,
            initialTop + bars.top,
            initialRight + bars.right,
            initialBottom + bars.bottom,
        )
        insets
    }
}

/**
 * Applies system-bar insets to a [DrawerLayout]'s children:
 *
 * - Content children (no drawer gravity — the main content and the
 *   full-screen progress overlay in the main layouts) get the full
 *   insets as padding, so the AppBarLayout/toolbar clears the
 *   status bar and the FAB clears the navigation bar.
 * - Drawer children (e.g. NavigationView) get top/bottom insets so
 *   the drawer header clears the status bar and its footer clears
 *   the navigation bar, without shifting the drawer horizontally or
 *   affecting its slide behavior.
 *
 * The system-bar insets are then consumed so descendants that also
 * react to them (NavigationView's ScrimInsets handling, legacy
 * `fitsSystemWindows` views) don't apply them a second time. Other
 * inset types (e.g. IME) still dispatch normally.
 */
private fun applyDrawerEdgeToEdge(root: DrawerLayout) {
    data class ChildPadding(
        val view: View,
        val isDrawer: Boolean,
        val left: Int,
        val top: Int,
        val right: Int,
        val bottom: Int,
    )

    val children = (0 until root.childCount).map { index ->
        val child = root.getChildAt(index)
        val gravity = (child.layoutParams as? DrawerLayout.LayoutParams)?.gravity
            ?: Gravity.NO_GRAVITY
        ChildPadding(
            view = child,
            isDrawer = gravity != Gravity.NO_GRAVITY,
            left = child.paddingLeft,
            top = child.paddingTop,
            right = child.paddingRight,
            bottom = child.paddingBottom,
        )
    }
    ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
        val bars = insets.systemBarInsets()
        for (child in children) {
            if (child.isDrawer) {
                child.view.setPadding(
                    child.left,
                    child.top + bars.top,
                    child.right,
                    child.bottom + bars.bottom,
                )
            } else {
                child.view.setPadding(
                    child.left + bars.left,
                    child.top + bars.top,
                    child.right + bars.right,
                    child.bottom + bars.bottom,
                )
            }
        }
        WindowInsetsCompat.Builder(insets)
            .setInsets(SYSTEM_BAR_TYPES, Insets.NONE)
            .build()
    }
}

internal val SYSTEM_BAR_TYPES =
    WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()

private fun WindowInsetsCompat.systemBarInsets(): Insets = getInsets(SYSTEM_BAR_TYPES)
