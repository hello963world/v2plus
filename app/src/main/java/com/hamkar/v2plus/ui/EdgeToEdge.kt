package com.hamkar.v2plus.ui

import android.app.Activity
import android.view.View
import android.view.ViewGroup
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat

/**
 * Edge-to-edge handling for targetSdk 35/36, where the system no
 * longer fits content inside the status/navigation bars (and the
 * opt-out attribute is ignored at targetSdk 36).
 *
 * The window draws behind the system bars; the activity's root view
 * receives the system-bar insets as padding so toolbars, lists and
 * the FAB stay clear of the bars while backgrounds extend under
 * them. Call after setContentView().
 */
fun Activity.applyEdgeToEdge() {
    WindowCompat.setDecorFitsSystemWindows(window, false)
    val content = findViewById<ViewGroup>(android.R.id.content)
    val root = content.getChildAt(0) ?: return
    val initialLeft = root.paddingLeft
    val initialTop = root.paddingTop
    val initialRight = root.paddingRight
    val initialBottom = root.paddingBottom
    ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
        val bars = insets.getInsets(
            WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
        )
        view.setPadding(
            initialLeft + bars.left,
            initialTop + bars.top,
            initialRight + bars.right,
            initialBottom + bars.bottom,
        )
        insets
    }
    ViewCompat.requestApplyInsets(root)
}
