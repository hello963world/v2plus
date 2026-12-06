package com.hamkar.v2plus.ui

import android.content.Context
import android.util.TypedValue
import androidx.annotation.AttrRes
import androidx.annotation.ColorInt
import com.hamkar.v2plus.R

/**
 * Status-bar icon appearance for MainActivity's edge-to-edge top.
 *
 * Since the hero gradient (Home) and the Locations header now draw
 * behind the status bar, the bar's icons sit on a surface whose
 * colour changes with the connection state and the visible panel.
 * The theme's static `windowLightStatusBar` cannot express that, so
 * MainActivity recomputes the appearance whenever the surface
 * changes: it resolves the surface's representative colour from the
 * active theme and picks dark or light icons by WCAG relative
 * luminance.
 *
 * The representative colour of a hero state is its gradient's
 * CENTER stop: the radial gradient is centred on the hero's bottom
 * edge with a 150%p radius, so the status-bar band (the top ~10% of
 * the hero) is dominated by the centre stop — the top-centre sits
 * almost exactly on it and the corners blend only slightly toward
 * the end stop. Verdicts for every shipped state/theme combination
 * are pinned by StatusBarAppearanceLogicTest.
 */
object StatusBarAppearanceLogic {

    /** Which surface sits behind the status bar. */
    enum class TopSurface { HERO_CONNECTED, HERO_OFF, HERO_BLOCKED, PANEL }

    /**
     * Theme attribute holding [surface]'s representative colour.
     * PANEL is the Locations header's background, which is the
     * theme's android:colorBackground.
     */
    @AttrRes
    fun topColorAttr(surface: TopSurface): Int = when (surface) {
        TopSurface.HERO_CONNECTED -> R.attr.heroGradientCenter
        TopSurface.HERO_OFF -> R.attr.heroGradientOffCenter
        TopSurface.HERO_BLOCKED -> R.attr.heroGradientBlockedCenter
        TopSurface.PANEL -> android.R.attr.colorBackground
    }

    /** WCAG relative luminance of an opaque sRGB colour, 0..1. */
    fun relativeLuminance(@ColorInt color: Int): Double {
        fun linear(channel: Int): Double {
            val s = channel / 255.0
            return if (s <= 0.03928) s / 12.92
            else Math.pow((s + 0.055) / 1.055, 2.4)
        }
        return 0.2126 * linear((color shr 16) and 0xFF) +
            0.7152 * linear((color shr 8) and 0xFF) +
            0.0722 * linear(color and 0xFF)
    }

    /** True when dark status-bar icons read better over [topColor]. */
    fun darkIconsFor(@ColorInt topColor: Int): Boolean =
        relativeLuminance(topColor) > LUMINANCE_THRESHOLD

    /** Above this luminance, dark icons win; below it, light icons. */
    const val LUMINANCE_THRESHOLD = 0.45
}

/** Resolves a colour theme attribute against this context's theme. */
@ColorInt
fun Context.resolveThemeColor(@AttrRes attr: Int): Int {
    val tv = TypedValue()
    theme.resolveAttribute(attr, tv, true)
    return tv.data
}
