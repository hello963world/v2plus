package com.hamkar.v2plus.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Status-bar appearance expectations (QA).
 *
 * The colour pins are the exact hex values shipped in
 * res/values/themes.xml (heroGradient*Center stops for both
 * themes, android:colorBackground for the panel surface), so a
 * future palette change that flips a verdict fails here first and
 * forces a deliberate re-check of icon legibility.
 */
class StatusBarAppearanceLogicTest {

    private fun darkIcons(hex: Int): Boolean =
        StatusBarAppearanceLogic.darkIconsFor(0xFF000000.toInt() or hex)

    @Test
    fun luminance_extremes() {
        assertEquals(
            0.0,
            StatusBarAppearanceLogic.relativeLuminance(0xFF000000.toInt()),
            1e-9,
        )
        assertEquals(
            1.0,
            StatusBarAppearanceLogic.relativeLuminance(0xFFFFFFFF.toInt()),
            1e-9,
        )
        assertTrue(StatusBarAppearanceLogic.darkIconsFor(0xFFFFFFFF.toInt()))
        assertFalse(StatusBarAppearanceLogic.darkIconsFor(0xFF000000.toInt()))
    }

    // Light theme hero states (themes.xml, Theme_V2PLUS).
    @Test
    fun lightTheme_heroStates() {
        // Connected green #3CAE7E: light icons read on the mid green.
        assertFalse(darkIcons(0x3CAE7E))
        // Disconnected grey #B4BBBF: dark icons read on the pale grey.
        assertTrue(darkIcons(0xB4BBBF))
        // Blocked amber #D97706: light icons read on the deep amber.
        assertFalse(darkIcons(0xD97706))
    }

    // Dark theme hero states (themes.xml, Theme_V2PLUS_Dark).
    @Test
    fun darkTheme_heroStates() {
        assertFalse(darkIcons(0x1E7A4F))
        assertFalse(darkIcons(0x394146))
        assertFalse(darkIcons(0xB45309))
    }

    // Panel surface = android:colorBackground of each theme.
    @Test
    fun panelSurfaces() {
        assertTrue(darkIcons(0xF8F8EE))
        assertFalse(darkIcons(0x0B1512))
    }

    @Test
    fun surfaceAttrMapping() {
        assertEquals(
            com.hamkar.v2plus.R.attr.heroGradientCenter,
            StatusBarAppearanceLogic.topColorAttr(
                StatusBarAppearanceLogic.TopSurface.HERO_CONNECTED
            ),
        )
        assertEquals(
            com.hamkar.v2plus.R.attr.heroGradientOffCenter,
            StatusBarAppearanceLogic.topColorAttr(
                StatusBarAppearanceLogic.TopSurface.HERO_OFF
            ),
        )
        assertEquals(
            com.hamkar.v2plus.R.attr.heroGradientBlockedCenter,
            StatusBarAppearanceLogic.topColorAttr(
                StatusBarAppearanceLogic.TopSurface.HERO_BLOCKED
            ),
        )
        assertEquals(
            android.R.attr.colorBackground,
            StatusBarAppearanceLogic.topColorAttr(
                StatusBarAppearanceLogic.TopSurface.PANEL
            ),
        )
    }
}
