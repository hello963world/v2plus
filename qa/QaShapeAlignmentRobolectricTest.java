import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.content.res.ColorStateList;
import android.content.res.XmlResourceParser;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.VectorDrawable;
import android.util.TypedValue;
import android.view.ContextThemeWrapper;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import androidx.preference.Preference;
import androidx.vectordrawable.graphics.drawable.VectorDrawableCompat;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.button.MaterialButtonToggleGroup;
import com.google.android.material.textfield.TextInputEditText;
import com.google.android.material.textfield.TextInputLayout;
import com.hamkar.v2plus.R;
import com.hamkar.v2plus.core.AppState;
import com.hamkar.v2plus.data.SettingsStore;
import com.hamkar.v2plus.ui.SettingsActivity;
import java.util.ArrayList;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowLooper;

/**
 * Regression suite for the 2026-12-05 beta.3 device complaints about
 * shape / alignment / icon tint (beta.4 shape-alignment-fix branch):
 *
 * 1. Locations tab buttons rendered square-cornered inside the round
 *    segment track: MaterialButtonToggleGroup rewrites each child's
 *    shape model, forcing the INNER corners to the group's
 *    innerCornerSize, which defaulted to 0. The layout now sets
 *    app:innerCornerSize="@dimen/corner_pill", so every segment keeps
 *    the pill radius on all four corners, checked and unchecked, in
 *    both themes — the same radius as the track itself.
 * 2. Locations search text sat off-centre (baseline measured BELOW
 *    the field's bottom edge): the EditText had a fixed 48dp height,
 *    smaller than the filled box's natural single-line height, while
 *    the app's other search fields (Logs, Per-App) use wrap_content.
 *    The EditText is now wrap_content with the 48dp design height as
 *    the TextInputLayout's minHeight, and its measured geometry is
 *    asserted identical to the Logs search field's.
 * 3. Battery + Iran Direct icons rendered with white strokes on the
 *    light settings card: the battery row used ic_power (hardcoded
 *    #FFFFFFFF stroke, correct only for the FAB glyph / notification
 *    icon) and the Iran Direct row used an ic_route_black/white pair
 *    chosen by a pref-XML picked once at fragment creation — after an
 *    in-settings theme toggle + recreate, the restored fragment kept
 *    the stale XML, so the white variant survived onto the light
 *    card. Both rows now use single vectors whose root tint is
 *    ?attr/colorOnSurfaceVariant (ic_power_settings, ic_route), and
 *    both pref XMLs reference the same ic_route.
 * 4. Thin stray lines on boxes: the hairline token was 1dp = 2.8125px
 *    at the phone's density, so every card/drawable stroke and
 *    divider anti-aliased into an uneven fringe. The token is now
 *    1px (whole pixels at any density); every box outline already
 *    draws from this single token in ?attr/colorOutlineVariant.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36)
public class QaShapeAlignmentRobolectricTest {

    @Before
    public void resetState() {
        AppState.INSTANCE.setDarkMode(false);
        SettingsStore.INSTANCE.setDarkModeState(false);
        AppState.INSTANCE.setConfigs(new ArrayList<>());
        AppState.INSTANCE.setSelectedConfig(null);
        AppState.INSTANCE.setConnected(false);
        AppState.INSTANCE.setConnecting(false);
    }

    private Context themed(boolean dark) {
        return new ContextThemeWrapper(
            RuntimeEnvironment.getApplication(),
            dark ? R.style.Theme_V2PLUS_Dark : R.style.Theme_V2PLUS);
    }

    private View inflateMeasured(Context ctx, int layout) {
        View root = LayoutInflater.from(ctx).inflate(layout, null, false);
        root.measure(
            View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
        root.layout(0, 0, root.getMeasuredWidth(), root.getMeasuredHeight());
        return root;
    }

    private int resolveAttrColor(Context ctx, int attr) {
        TypedValue tv = new TypedValue();
        assertTrue("attr resolves", ctx.getTheme().resolveAttribute(attr, tv, true));
        return tv.data;
    }

    // ---- 1. tab shapes -------------------------------------------------

    private void assertPillCorners(MaterialButton b, float pill, String label) {
        RectF bounds = new RectF(0, 0, Math.max(b.getWidth(), 1), Math.max(b.getHeight(), 1));
        assertEquals(label + " topLeft", pill,
            b.getShapeAppearanceModel().getTopLeftCornerSize().getCornerSize(bounds), 0.6f);
        assertEquals(label + " topRight", pill,
            b.getShapeAppearanceModel().getTopRightCornerSize().getCornerSize(bounds), 0.6f);
        assertEquals(label + " bottomRight", pill,
            b.getShapeAppearanceModel().getBottomRightCornerSize().getCornerSize(bounds), 0.6f);
        assertEquals(label + " bottomLeft", pill,
            b.getShapeAppearanceModel().getBottomLeftCornerSize().getCornerSize(bounds), 0.6f);
    }

    @Test
    public void tabButtonsArePillOnAllCornersInBothThemesAndStates() {
        for (boolean dark : new boolean[] {false, true}) {
            Context ctx = themed(dark);
            View root = inflateMeasured(ctx, R.layout.layout_locations_header);
            MaterialButtonToggleGroup group =
                (MaterialButtonToggleGroup) root.findViewById(R.id.locations_tabs);
            float pill = ctx.getResources().getDimension(R.dimen.corner_pill);
            assertNotNull("innerCornerSize set", group.getInnerCornerSize());
            RectF gb = new RectF(0, 0, Math.max(group.getWidth(), 1), Math.max(group.getHeight(), 1));
            assertEquals("group innerCornerSize is the pill token", pill,
                group.getInnerCornerSize().getCornerSize(gb), 0.6f);
            MaterialButton rec = (MaterialButton) root.findViewById(R.id.tab_recommended);
            MaterialButton all = (MaterialButton) root.findViewById(R.id.tab_all);
            // Default state: Recommended checked.
            assertPillCorners(rec, pill, "dark=" + dark + " recommended(checked)");
            assertPillCorners(all, pill, "dark=" + dark + " all(unchecked)");
            // Flip the selection: corners must not change with state.
            group.check(R.id.tab_all);
            assertPillCorners(rec, pill, "dark=" + dark + " recommended(unchecked)");
            assertPillCorners(all, pill, "dark=" + dark + " all(checked)");
        }
    }

    // ---- 2. search alignment -------------------------------------------

    @Test
    public void locationsSearchGeometryMatchesLogsSearch() {
        for (boolean dark : new boolean[] {false, true}) {
            Context ctx = themed(dark);
            View header = inflateMeasured(ctx, R.layout.layout_locations_header);
            TextInputEditText loc =
                (TextInputEditText) header.findViewById(R.id.locations_search);
            assertNotNull("placeholder hint present", loc.getHint());
            assertEquals("no fixed height squeeze",
                ViewGroup.LayoutParams.WRAP_CONTENT, loc.getLayoutParams().height);
            assertTrue("baseline inside the field (was 56 in a 48px box)",
                loc.getBaseline() < loc.getHeight());
            View logs = inflateMeasured(ctx, R.layout.activity_logs);
            EditText log = (EditText) logs.findViewById(R.id.log_search);
            assertEquals("same top inset as Logs search",
                log.getPaddingTop(), loc.getPaddingTop());
            assertEquals("same bottom inset as Logs search",
                log.getPaddingBottom(), loc.getPaddingBottom());
            assertEquals("same baseline as Logs search",
                log.getBaseline(), loc.getBaseline());
            // The 48dp design height survives as the layout's minimum.
            View til = (View) loc.getParent();
            while (til != null && !(til instanceof TextInputLayout)) {
                til = (View) til.getParent();
            }
            assertNotNull("TextInputLayout parent", til);
            assertEquals("TIL minHeight is the search height token",
                (int) ctx.getResources().getDimension(R.dimen.locations_search_height),
                til.getMinimumHeight());
        }
    }

    // ---- 3. icon tints ---------------------------------------------------

    // The framework VectorDrawable exposes no public tint getter (only
    // setTintList is in the SDK surface); the resolved tint lives in
    // the constant state's mTint field, read reflectively here.
    // VectorDrawableCompat's accessor is tried first for compat
    // instances. Verified against ic_settings (known-good tinted icon)
    // and ic_power (untinted control, mTint == null).
    private ColorStateList tintListOf(Drawable d) {
        for (String m : new String[] {"getTintList", "getSupportTintList"}) {
            try {
                Object r = d.getClass().getMethod(m).invoke(d);
                if (r instanceof ColorStateList) return (ColorStateList) r;
            } catch (Exception ignored) {
                // fall through to the state field
            }
        }
        try {
            Object state = d.getConstantState();
            Class<?> k = state.getClass();
            while (k != null) {
                try {
                    java.lang.reflect.Field f = k.getDeclaredField("mTint");
                    f.setAccessible(true);
                    Object r = f.get(state);
                    if (r instanceof ColorStateList) return (ColorStateList) r;
                } catch (NoSuchFieldException ignored) {
                    // try the superclass
                }
                k = k.getSuperclass();
            }
        } catch (Exception ignored) {
            // no readable tint state
        }
        return null;
    }

    private void assertTintedFromTheme(Drawable d, int expectedColor, String label) {
        assertNotNull(label + " drawable", d);
        assertTrue(label + " is a vector drawable",
            d instanceof VectorDrawable || d instanceof VectorDrawableCompat);
        ColorStateList tint = tintListOf(d);
        assertNotNull(label + " carries a theme tint (was hardcoded white)", tint);
        assertEquals(label + " tint is colorOnSurfaceVariant of the active theme",
            expectedColor, tint.getDefaultColor());
    }

    @Test
    public void settingsIconsResolveFromThemeInBothThemes() throws Exception {
        int lightVariant = resolveAttrColor(themed(false),
            com.google.android.material.R.attr.colorOnSurfaceVariant);
        int darkVariant = resolveAttrColor(themed(true),
            com.google.android.material.R.attr.colorOnSurfaceVariant);
        assertTrue("themes actually differ", lightVariant != darkVariant);
        // Direct drawable checks under both theme wrappers.
        for (boolean dark : new boolean[] {false, true}) {
            Context ctx = themed(dark);
            int expected = dark ? darkVariant : lightVariant;
            assertTintedFromTheme(
                ctx.getDrawable(R.drawable.ic_route), expected, "ic_route dark=" + dark);
            assertTintedFromTheme(
                ctx.getDrawable(R.drawable.ic_power_settings), expected,
                "ic_power_settings dark=" + dark);
        }
        // End-to-end on the real Settings screen, both themes: the
        // Iran Direct and Battery rows must show the theme-tinted icons.
        for (boolean dark : new boolean[] {false, true}) {
            AppState.INSTANCE.setDarkMode(dark);
            SettingsStore.INSTANCE.setDarkModeState(dark);
            ActivityController<SettingsActivity> c =
                Robolectric.buildActivity(SettingsActivity.class);
            SettingsActivity a = c.create().start().resume().visible().get();
            ShadowLooper.idleMainLooper();
            SettingsActivity.SettingsFragment f =
                (SettingsActivity.SettingsFragment) a
                    .getSupportFragmentManager()
                    .findFragmentById(R.id.fragment_settings);
            assertNotNull("settings fragment", f);
            int expected = dark ? darkVariant : lightVariant;
            Preference iran = f.findPreference("isIrDirect");
            assertNotNull("Iran Direct preference", iran);
            assertTintedFromTheme(iran.getIcon(), expected, "Iran Direct icon dark=" + dark);
            Preference battery = f.findPreference("batteryOptimization");
            assertNotNull("Battery preference", battery);
            assertTintedFromTheme(battery.getIcon(), expected, "Battery icon dark=" + dark);
            c.pause().stop().destroy();
        }
    }

    @Test
    public void bothPrefXmlsUseTheSingleTintedRouteIcon() throws Exception {
        // The stale-fragment failure mode is only impossible if BOTH
        // pref XMLs reference the same theme-tinted drawable.
        for (int xml : new int[] {R.xml.pref_settings_white, R.xml.pref_settings_black}) {
            XmlResourceParser p =
                RuntimeEnvironment.getApplication().getResources().getXml(xml);
            int routeIcon = 0;
            int event;
            while ((event = p.next()) != XmlResourceParser.END_DOCUMENT) {
                if (event == XmlResourceParser.START_TAG) {
                    String key = p.getAttributeValue(
                        "http://schemas.android.com/apk/res/android", "key");
                    if ("isIrDirect".equals(key)) {
                        routeIcon = p.getAttributeResourceValue(
                            "http://schemas.android.com/apk/res/android", "icon", 0);
                    }
                }
            }
            p.close();
            assertEquals("pref xml " + xml + " Iran Direct icon",
                R.drawable.ic_route, routeIcon);
        }
    }

    // ---- 4. hairline -----------------------------------------------------

    @Test
    public void hairlineTokenIsOnePhysicalPixel() {
        Context ctx = RuntimeEnvironment.getApplication();
        // 1px resolves to exactly one pixel at any density; 1dp was
        // 2.8125px on the target phone and fringed.
        assertEquals(1.0f, ctx.getResources().getDimension(R.dimen.hairline), 0.001f);
    }
}
