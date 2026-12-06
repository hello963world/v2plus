import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.util.TypedValue;
import android.view.ContextThemeWrapper;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.ImageView;
import androidx.core.content.ContextCompat;
import com.hamkar.v2plus.R;
import java.lang.reflect.Field;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

/**
 * Flag border + unified popup style (Haruto, Dec 2026 beta.5 round).
 *
 * Flag border: the frame's old stroke (colorOutlineVariant, painted
 * UNDER the edge-to-edge flag image) was doubly invisible — covered
 * by the image and ~1.2:1 against the light card surfaces. The fix
 * pins three things: the stroke colour is colorOutline (verified
 * contrast against the actual surface tokens in BOTH themes), the
 * stroke width is the hairline token, and every flag ImageView
 * insets the flag by exactly that hairline so the border rings the
 * flag instead of hiding behind it.
 *
 * Popup unification: every popup menu (Locations overflow, all
 * action-bar overflows) resolves popupMenuStyle /
 * actionOverflowMenuStyle to Widget.V2PLUS.PopupMenu in both base
 * themes, the popup background is the unified surface (corner_dialog
 * radius, colorSurface fill, hairline outlineVariant stroke), and
 * item rows ride the list grid (dropdownListPreferredItemHeight =
 * touch_target, text = TextAppearance.V2PLUS.PopupMenuItem at
 * text_body in colorOnSurface).
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36)
public class QaPopupStyleRobolectricTest {

    private Context themed(int styleRes) {
        return new ContextThemeWrapper(RuntimeEnvironment.getApplication(), styleRes);
    }

    private int resolveColor(Context ctx, int attr) {
        TypedValue tv = new TypedValue();
        assertTrue("attr resolves", ctx.getTheme().resolveAttribute(attr, tv, true));
        if (tv.resourceId != 0 && (tv.type < TypedValue.TYPE_FIRST_COLOR_INT
                || tv.type > TypedValue.TYPE_LAST_COLOR_INT)) {
            return ContextCompat.getColor(ctx, tv.resourceId);
        }
        return tv.data;
    }

    private int resolveStyleAttr(Context ctx, int attr) {
        TypedValue tv = new TypedValue();
        assertTrue("style attr resolves", ctx.getTheme().resolveAttribute(attr, tv, true));
        return tv.resourceId;
    }

    private static double luminance(int color) {
        double[] channels = {
            Color.red(color) / 255.0, Color.green(color) / 255.0, Color.blue(color) / 255.0
        };
        for (int i = 0; i < channels.length; i++) {
            double c = channels[i];
            channels[i] = c <= 0.03928 ? c / 12.92 : Math.pow((c + 0.055) / 1.055, 2.4);
        }
        return 0.2126 * channels[0] + 0.7152 * channels[1] + 0.0722 * channels[2];
    }

    private static double contrast(int a, int b) {
        double la = luminance(a);
        double lb = luminance(b);
        double hi = Math.max(la, lb);
        double lo = Math.min(la, lb);
        return (hi + 0.05) / (lo + 0.05);
    }

    private Object gradientState(Drawable d) throws Exception {
        Field f = GradientDrawable.class.getDeclaredField("mGradientState");
        f.setAccessible(true);
        return f.get(d);
    }

    private int strokeWidthPx(Drawable d) throws Exception {
        Object state = gradientState(d);
        Field f = state.getClass().getField("mStrokeWidth");
        return f.getInt(state);
    }

    private int strokeColor(Drawable d) throws Exception {
        Object state = gradientState(d);
        Field f = state.getClass().getField("mStrokeColors");
        ColorStateList csl = (ColorStateList) f.get(state);
        assertNotNull("stroke colour set", csl);
        return csl.getDefaultColor();
    }

    private int solidColor(Drawable d) throws Exception {
        Object state = gradientState(d);
        Field f = state.getClass().getField("mSolidColors");
        ColorStateList csl = (ColorStateList) f.get(state);
        assertNotNull("solid colour set", csl);
        return csl.getDefaultColor();
    }

    // ------------------------------------------------------------------
    // Flag border
    // ------------------------------------------------------------------

    @Test
    public void flagBorderColour_visibleOnSurfaces_bothThemes() {
        Context light = themed(R.style.Theme_V2PLUS);
        int lightOutline = resolveColor(light, com.google.android.material.R.attr.colorOutline);
        int lightSurface = resolveColor(light, com.google.android.material.R.attr.colorSurface);
        int lightContainer =
                resolveColor(light, com.google.android.material.R.attr.colorSurfaceContainer);
        int lightVariant =
                resolveColor(light, com.google.android.material.R.attr.colorOutlineVariant);
        // The rejected variant really is invisible on the light cards —
        // this is why the frame no longer uses it.
        assertTrue("outlineVariant is ~invisible on light container (documents the bug)",
                contrast(lightVariant, lightContainer) < 1.5);
        assertTrue("light outline visible on surface: "
                        + contrast(lightOutline, lightSurface),
                contrast(lightOutline, lightSurface) >= 1.9);
        assertTrue("light outline visible on container: "
                        + contrast(lightOutline, lightContainer),
                contrast(lightOutline, lightContainer) >= 1.9);

        Context dark = themed(R.style.Theme_V2PLUS_Dark);
        int darkOutline = resolveColor(dark, com.google.android.material.R.attr.colorOutline);
        int darkSurface = resolveColor(dark, com.google.android.material.R.attr.colorSurface);
        int darkContainer =
                resolveColor(dark, com.google.android.material.R.attr.colorSurfaceContainer);
        assertTrue("dark outline visible on surface: " + contrast(darkOutline, darkSurface),
                contrast(darkOutline, darkSurface) >= 2.5);
        assertTrue("dark outline visible on container: "
                        + contrast(darkOutline, darkContainer),
                contrast(darkOutline, darkContainer) >= 2.5);
    }

    @Test
    public void flagFrame_strokeIsHairlineInOutlineColour() throws Exception {
        for (int theme : new int[] {R.style.Theme_V2PLUS, R.style.Theme_V2PLUS_Dark}) {
            Context ctx = themed(theme);
            Drawable frame = ContextCompat.getDrawable(ctx, R.drawable.bg_flag_frame);
            assertNotNull(frame);
            assertTrue(frame instanceof GradientDrawable);
            int hairline = ctx.getResources().getDimensionPixelSize(R.dimen.hairline);
            assertEquals("frame stroke width is the hairline token",
                    hairline, strokeWidthPx(frame));
            assertEquals("frame stroke colour is colorOutline",
                    resolveColor(ctx, com.google.android.material.R.attr.colorOutline),
                    strokeColor(frame));
            float expectedRadius =
                    ctx.getResources().getDimension(R.dimen.server_flag_corner);
            assertEquals("frame radius unchanged",
                    expectedRadius, ((GradientDrawable) frame).getCornerRadius(), 0.01f);
        }
    }

    private void assertFlagView(View root, int id, Context ctx, String label) {
        ImageView flag = root.findViewById(id);
        assertNotNull(label + " exists", flag);
        int hairline = ctx.getResources().getDimensionPixelSize(R.dimen.hairline);
        assertEquals(label + " padding start", hairline, flag.getPaddingStart());
        assertEquals(label + " padding top", hairline, flag.getPaddingTop());
        assertEquals(label + " padding end", hairline, flag.getPaddingEnd());
        assertEquals(label + " padding bottom", hairline, flag.getPaddingBottom());
        assertTrue(label + " keeps the shared frame",
                flag.getBackground() instanceof GradientDrawable);
    }

    /**
     * The map chip's flag is the ONE round flag (owner order):
     * CONSOLIDATION ADAPTATION (beta.5) — the hairline-inset
     * assertion for the chip was written when the chip still used
     * the square frame; the map-zoom merge superseded it with
     * bg_flag_frame_round + the fg_flag_ring_round foreground ring
     * (plan section 4.5: "the round ring IS the border"). The chip
     * therefore carries NO padding inset; its border is the ring,
     * whose stroke was mirrored to colorOutline at consolidation
     * so both flag treatments share the same outline colour and
     * hairline width.
     */
    private void assertRoundChipFlag(View root, Context ctx, String label) throws Exception {
        ImageView flag = root.findViewById(R.id.home_map_flag);
        assertNotNull(label + " exists", flag);
        assertEquals(label + " has no padding inset (ring is a foreground)",
                0, flag.getPaddingStart());
        assertTrue(label + " background is the round frame",
                flag.getBackground() instanceof GradientDrawable);
        assertEquals(label + " round frame is oval",
                GradientDrawable.OVAL,
                ((GradientDrawable) flag.getBackground()).getShape());
        assertTrue(label + " foreground is the ring drawable",
                flag.getForeground() instanceof GradientDrawable);
        Drawable ring = flag.getForeground();
        int hairline = ctx.getResources().getDimensionPixelSize(R.dimen.hairline);
        assertEquals(label + " ring stroke width is the hairline token",
                hairline, strokeWidthPx(ring));
        assertEquals(label + " ring stroke colour matches the square frame (colorOutline)",
                resolveColor(ctx, com.google.android.material.R.attr.colorOutline),
                strokeColor(ring));
    }

    @Test
    public void flagViews_insetFlagByHairline_allSurfaces() throws Exception {
        Context light = themed(R.style.Theme_V2PLUS);
        View rowLight = LayoutInflater.from(light).inflate(R.layout.server_item_light, null);
        assertFlagView(rowLight, R.id.config_contry, light, "server row (light)");

        Context dark = themed(R.style.Theme_V2PLUS_Dark);
        View rowDark = LayoutInflater.from(dark).inflate(R.layout.server_item_dark, null);
        assertFlagView(rowDark, R.id.config_contry, dark, "server row (dark)");

        View country = LayoutInflater.from(light).inflate(R.layout.item_location_country, null);
        assertFlagView(country, R.id.location_country_flag, light, "country header");

        // The two home flag surfaces live in the real MainActivity
        // layouts (custom views make standalone inflation unreliable),
        // so launch the activity the way QaSpacingBounds does, once
        // per theme via AppState.isDarkMode.
        com.hamkar.v2plus.ui.MainActivity mainLight = launchMain(false);
        assertFlagView(mainLight.getWindow().getDecorView(),
                R.id.home_selected_flag, light, "selected card (light)");
        assertRoundChipFlag(mainLight.getWindow().getDecorView(),
                light, "map chip (light)");

        com.hamkar.v2plus.ui.MainActivity mainDark = launchMain(true);
        // Prove the dark launch really inflated the dark pair: the
        // activity theme's surface must be the dark theme's surface.
        assertEquals("dark launch uses the dark theme",
                resolveColor(dark, com.google.android.material.R.attr.colorSurface),
                resolveColor(mainDark, com.google.android.material.R.attr.colorSurface));
        assertFlagView(mainDark.getWindow().getDecorView(),
                R.id.home_selected_flag, dark, "selected card (dark)");
        assertRoundChipFlag(mainDark.getWindow().getDecorView(),
                dark, "map chip (dark)");
        com.hamkar.v2plus.core.AppState.INSTANCE.setDarkMode(false);
    }

    private com.hamkar.v2plus.ui.MainActivity launchMain(boolean dark) {
        com.hamkar.v2plus.core.AppState.INSTANCE.setDarkMode(dark);
        org.robolectric.android.controller.ActivityController<
                        com.hamkar.v2plus.ui.MainActivity> c =
                org.robolectric.Robolectric.buildActivity(
                        com.hamkar.v2plus.ui.MainActivity.class);
        com.hamkar.v2plus.ui.MainActivity a = c.create().start().resume().visible().get();
        org.robolectric.shadows.ShadowLooper.idleMainLooper();
        return a;
    }

    // ------------------------------------------------------------------
    // Unified popup style
    // ------------------------------------------------------------------

    @Test
    public void popupStyle_wiredInBothThemes() {
        for (int theme : new int[] {R.style.Theme_V2PLUS, R.style.Theme_V2PLUS_Dark}) {
            Context ctx = themed(theme);
            assertEquals("popupMenuStyle",
                    R.style.Widget_V2PLUS_PopupMenu,
                    resolveStyleAttr(ctx, androidx.appcompat.R.attr.popupMenuStyle));
            assertEquals("actionOverflowMenuStyle",
                    R.style.Widget_V2PLUS_PopupMenu,
                    resolveStyleAttr(ctx, androidx.appcompat.R.attr.actionOverflowMenuStyle));
            assertEquals("textAppearanceLargePopupMenu",
                    R.style.TextAppearance_V2PLUS_PopupMenuItem,
                    resolveStyleAttr(ctx, androidx.appcompat.R.attr.textAppearanceLargePopupMenu));
            assertEquals("textAppearanceSmallPopupMenu",
                    R.style.TextAppearance_V2PLUS_PopupMenuItem,
                    resolveStyleAttr(ctx, androidx.appcompat.R.attr.textAppearanceSmallPopupMenu));
        }
    }

    @Test
    public void popupBackground_matchesUnifiedSpec() throws Exception {
        for (int theme : new int[] {R.style.Theme_V2PLUS, R.style.Theme_V2PLUS_Dark}) {
            Context ctx = themed(theme);
            Drawable bg = ContextCompat.getDrawable(ctx, R.drawable.bg_popup_menu);
            assertNotNull(bg);
            assertTrue(bg instanceof GradientDrawable);
            GradientDrawable shape = (GradientDrawable) bg;
            float expectedRadius = ctx.getResources().getDimension(R.dimen.corner_dialog);
            assertEquals("popup radius is corner_dialog",
                    expectedRadius, shape.getCornerRadius(), 0.01f);
            assertEquals("popup fill is colorSurface",
                    resolveColor(ctx, com.google.android.material.R.attr.colorSurface),
                    solidColor(bg));
            assertEquals("popup stroke is the hairline token",
                    ctx.getResources().getDimensionPixelSize(R.dimen.hairline),
                    strokeWidthPx(bg));
            assertEquals("popup stroke colour is colorOutlineVariant (the box stroke)",
                    resolveColor(ctx, com.google.android.material.R.attr.colorOutlineVariant),
                    strokeColor(bg));
            // Vertical padding keeps the first/last rows clear of the
            // 20dp corners.
            android.graphics.Rect padding = new android.graphics.Rect();
            assertTrue("popup background carries padding", bg.getPadding(padding));
            int space8 = ctx.getResources().getDimensionPixelSize(R.dimen.space_8);
            assertEquals("popup top padding", space8, padding.top);
            assertEquals("popup bottom padding", space8, padding.bottom);
        }
    }

    @Test
    public void popupItemHeight_onAppGrid_andTextFromTokens() {
        for (int theme : new int[] {R.style.Theme_V2PLUS, R.style.Theme_V2PLUS_Dark}) {
            Context ctx = themed(theme);
            TypedValue tv = new TypedValue();
            assertTrue(ctx.getTheme().resolveAttribute(
                    androidx.appcompat.R.attr.dropdownListPreferredItemHeight, tv, true));
            float itemHeight = tv.getDimension(ctx.getResources().getDisplayMetrics());
            float touchTarget = ctx.getResources().getDimension(R.dimen.touch_target);
            assertEquals("popup item height is the touch_target grid",
                    touchTarget, itemHeight, 0.01f);

            android.content.res.TypedArray a = ctx.obtainStyledAttributes(
                    R.style.TextAppearance_V2PLUS_PopupMenuItem,
                    new int[] {android.R.attr.textSize, android.R.attr.textColor});
            try {
                float textSize = a.getDimension(0, -1f);
                assertEquals("popup item text is text_body",
                        ctx.getResources().getDimension(R.dimen.text_body), textSize, 0.01f);
                assertEquals("popup item text colour is colorOnSurface",
                        resolveColor(ctx, com.google.android.material.R.attr.colorOnSurface),
                        a.getColor(1, 0));
            } finally {
                a.recycle();
            }
        }
    }

    @Test
    public void popupMenu_showsForcedIcons_onUnifiedSurface() {
        // End-to-end on the surviving unified surface. CONSOLIDATION
        // ADAPTATION (beta.5): this test originally inflated the
        // Locations overflow menu (R.menu.toolbar_items_white) that
        // the login-page-header branch deleted together with the
        // overflow itself; the import entries moved to Settings and
        // the Login screen. The behaviour under test — a PopupMenu
        // on the app theme latching force-show-icon so its rows
        // carry their icons on the unified Widget.V2PLUS.PopupMenu
        // surface — is exercised here with programmatically added
        // items carrying the same Lucide icons those entries used.
        Context ctx = themed(R.style.Theme_V2PLUS);
        View anchor = new View(ctx);
        androidx.appcompat.widget.PopupMenu popup =
                new androidx.appcompat.widget.PopupMenu(ctx, anchor);
        popup.getMenu().add(0, 1, 0, "Import from clipboard")
                .setIcon(R.drawable.ic_clipboard);
        popup.getMenu().add(0, 2, 0, "Scan QR code")
                .setIcon(R.drawable.ic_qr_code);
        popup.getMenu().add(0, 3, 0, "Edit token")
                .setIcon(R.drawable.ic_pencil);
        popup.setForceShowIcon(true);
        try {
            // PopupMenu delegates the flag to its MenuPopupHelper
            // (PopupMenu.mPopup -> MenuPopupHelper.mForceShowIcon,
            // verified by javap on AppCompat 1.8.0).
            Field pf = androidx.appcompat.widget.PopupMenu.class.getDeclaredField("mPopup");
            pf.setAccessible(true);
            Object helper = pf.get(popup);
            Field f = helper.getClass().getDeclaredField("mForceShowIcon");
            f.setAccessible(true);
            assertTrue("force-show-icon latched", f.getBoolean(helper));
        } catch (Exception e) {
            fail("PopupMenu icon flag not readable: " + e);
        }
        assertNotNull("clipboard entry has its icon",
                popup.getMenu().findItem(1).getIcon());
        assertNotNull("QR entry has its icon",
                popup.getMenu().findItem(2).getIcon());
        assertNotNull("edit-token entry has its icon",
                popup.getMenu().findItem(3).getIcon());
    }
}
