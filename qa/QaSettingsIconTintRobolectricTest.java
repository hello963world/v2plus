import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.content.res.ColorStateList;
import android.content.res.XmlResourceParser;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.VectorDrawable;
import android.util.TypedValue;
import android.view.ContextThemeWrapper;
import androidx.preference.Preference;
import androidx.vectordrawable.graphics.drawable.VectorDrawableCompat;
import com.hamkar.v2plus.R;
import com.hamkar.v2plus.core.AppState;
import com.hamkar.v2plus.data.SettingsStore;
import com.hamkar.v2plus.ui.SettingsActivity;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;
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
 * Regression suite for the latent stale-icon pattern left after the
 * Iran Direct fix (shape-alignment-fix): SettingsActivity picks the
 * pref XML (pref_settings_white/black) from AppState.isDarkMode into
 * the settings fragment's arguments at creation. After an in-settings
 * theme toggle + recreate(), the restored fragment keeps its ORIGINAL
 * arguments, so any row whose icon is a _black/_white pair resolved
 * through that XML keeps the wrong-theme (wrong-stroke) variant.
 *
 * Auto Connect (ic_auto_*), Kill Switch (ic_killswitch_*) and Version
 * (ic_core_*) were the remaining pairs in the pref XMLs. Both XMLs now
 * reference single vectors (ic_auto, ic_killswitch, ic_core) whose
 * root tint is ?attr/colorOnSurfaceVariant, so the icon resolves from
 * whichever theme is active when the fragment is (re)created —
 * fragment-argument staleness can no longer produce a wrong icon.
 *
 * The ic_route pair (Iran Direct) is intentionally not covered here;
 * it is owned by the shape-alignment-fix branch.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36)
public class QaSettingsIconTintRobolectricTest {

    private static final String[] FIXED_KEYS = {
        "autoConnect", "isKillSwitchEnabled", "appVersion"
    };
    private static final int[] FIXED_ICONS = {
        R.drawable.ic_auto, R.drawable.ic_killswitch, R.drawable.ic_core
    };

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

    private int resolveAttrColor(Context ctx, int attr) {
        TypedValue tv = new TypedValue();
        assertTrue("attr resolves", ctx.getTheme().resolveAttribute(attr, tv, true));
        return tv.data;
    }

    private int variantColor(boolean dark) {
        return resolveAttrColor(themed(dark),
            com.google.android.material.R.attr.colorOnSurfaceVariant);
    }

    // The framework VectorDrawable exposes no public tint getter; the
    // resolved tint lives in the constant state's mTint field, read
    // reflectively here (same helper as QaShapeAlignmentRobolectricTest).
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
        assertNotNull(label + " carries a theme tint (was a hardcoded black/white pair)", tint);
        assertEquals(label + " tint is colorOnSurfaceVariant of the active theme",
            expectedColor, tint.getDefaultColor());
    }

    // ---- 1. both pref XMLs reference the single tinted drawables -------

    private Map<String, Integer> iconsByKey(int xml) throws Exception {
        Map<String, Integer> out = new HashMap<>();
        XmlResourceParser p =
            RuntimeEnvironment.getApplication().getResources().getXml(xml);
        int event;
        while ((event = p.next()) != XmlResourceParser.END_DOCUMENT) {
            if (event == XmlResourceParser.START_TAG) {
                String key = p.getAttributeValue(
                    "http://schemas.android.com/apk/res/android", "key");
                if (key != null) {
                    out.put(key, p.getAttributeResourceValue(
                        "http://schemas.android.com/apk/res/android", "icon", 0));
                }
            }
        }
        p.close();
        return out;
    }

    @Test
    public void bothPrefXmlsReferenceTheSingleTintedIcons() throws Exception {
        for (int xml : new int[] {R.xml.pref_settings_white, R.xml.pref_settings_black}) {
            Map<String, Integer> icons = iconsByKey(xml);
            for (int i = 0; i < FIXED_KEYS.length; i++) {
                assertEquals("pref xml " + xml + " icon for " + FIXED_KEYS[i],
                    FIXED_ICONS[i], (int) icons.getOrDefault(FIXED_KEYS[i], 0));
            }
        }
    }

    // ---- 2. the single drawables tint from the active theme ------------

    @Test
    public void fixedDrawablesResolveTintFromActiveTheme() {
        int lightVariant = variantColor(false);
        int darkVariant = variantColor(true);
        assertTrue("themes actually differ", lightVariant != darkVariant);
        for (boolean dark : new boolean[] {false, true}) {
            Context ctx = themed(dark);
            int expected = dark ? darkVariant : lightVariant;
            for (int i = 0; i < FIXED_ICONS.length; i++) {
                assertTintedFromTheme(ctx.getDrawable(FIXED_ICONS[i]), expected,
                    "drawable " + FIXED_ICONS[i] + " dark=" + dark);
            }
        }
    }

    // ---- 3. stale fragment arguments after toggle + recreate -----------

    private SettingsActivity.SettingsFragment settingsFragment(SettingsActivity a) {
        SettingsActivity.SettingsFragment f =
            (SettingsActivity.SettingsFragment) a
                .getSupportFragmentManager()
                .findFragmentById(R.id.fragment_settings);
        assertNotNull("settings fragment", f);
        return f;
    }

    private void assertFixedRowIcons(SettingsActivity.SettingsFragment f,
                                     int expectedColor, String label) {
        for (String key : FIXED_KEYS) {
            Preference pref = f.findPreference(key);
            assertNotNull(label + " preference " + key, pref);
            assertTintedFromTheme(pref.getIcon(), expectedColor,
                label + " icon " + key);
        }
    }

    /**
     * The device failure mode, reproduced: start in one theme, toggle
     * the theme inside Settings, recreate(). The restored fragment
     * keeps the ORIGINAL pref-XML argument (asserted, so the stale
     * precondition is proven, not assumed), yet every fixed row's icon
     * must still tint from the NEW active theme.
     */
    private void staleArgumentsScenario(boolean startDark) {
        boolean endDark = !startDark;
        int startXml = startDark ? R.xml.pref_settings_black : R.xml.pref_settings_white;
        AppState.INSTANCE.setDarkMode(startDark);
        SettingsStore.INSTANCE.setDarkModeState(startDark);
        ActivityController<SettingsActivity> c =
            Robolectric.buildActivity(SettingsActivity.class);
        SettingsActivity a = c.create().start().resume().visible().get();
        ShadowLooper.idleMainLooper();
        SettingsActivity.SettingsFragment f = settingsFragment(a);
        assertEquals("precondition: fragment created with the start theme's XML",
            startXml,
            f.requireArguments().getInt(
                SettingsActivity.SettingsFragment.ARG_XML_RES, 0));
        assertFixedRowIcons(f, variantColor(startDark), "before toggle");

        // In-settings theme toggle, then the recreate it triggers.
        AppState.INSTANCE.setDarkMode(endDark);
        SettingsStore.INSTANCE.setDarkModeState(endDark);
        c.recreate();
        ShadowLooper.idleMainLooper();

        SettingsActivity a2 = c.get();
        SettingsActivity.SettingsFragment f2 = settingsFragment(a2);
        assertEquals("stale arguments reproduced: restored fragment keeps "
                + "the ORIGINAL pref XML after recreate",
            startXml,
            f2.requireArguments().getInt(
                SettingsActivity.SettingsFragment.ARG_XML_RES, 0));
        assertFixedRowIcons(f2, variantColor(endDark),
            "after toggle+recreate (stale args, active theme dark=" + endDark + ")");
        c.pause().stop().destroy();
    }

    @Test
    public void staleLightArgumentsAfterToggleToDark() {
        staleArgumentsScenario(false);
    }

    @Test
    public void staleDarkArgumentsAfterToggleToLight() {
        staleArgumentsScenario(true);
    }
}
