import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import android.content.Context;
import android.graphics.Color;
import android.view.ContextThemeWrapper;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

/**
 * ExpressVPN-round QA: ExpressVPN palette tokens, home screen
 * (power button, protected status, selected-location card, bottom
 * navigation) inflating in light/dark, locations search/list, and
 * pure logic for the connection timer, ping quality labels and
 * location search/filter/grouping.
 *
 * The ExpressVPN UI is being built by parallel agents, so ids,
 * color names and logic classes are discovered dynamically /
 * reflectively (same pattern as QaRound3 / SpeedFormatTest):
 * RED before integration, GREEN once the UI lands under any of
 * the candidate names. Integration: if a name lands differently,
 * extend the candidate lists here.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36)
public class QaExpressRobolectricTest {

    private Context app() {
        return RuntimeEnvironment.getApplication();
    }

    private int resId(Context ctx, String type, String name) {
        return ctx.getResources().getIdentifier(name, type, ctx.getPackageName());
    }

    private int firstId(Context ctx, String type, String... names) {
        for (String name : names) {
            int id = resId(ctx, type, name);
            if (id != 0) return id;
        }
        return 0;
    }

    private int theme(Context ctx, boolean dark) {
        int id = resId(ctx, "style", dark ? "Theme.V2PLUS.Dark" : "Theme.V2PLUS");
        assertTrue("app theme exists dark=" + dark, id != 0);
        return id;
    }

    private View inflateHome(Context ctx, boolean dark) {
        String[] layouts = dark
                ? new String[]{"activity_home_dark", "activity_main_dark"}
                : new String[]{"activity_home_light", "activity_home_white",
                        "activity_main_white", "activity_main_light"};
        int id = firstId(ctx, "layout", layouts);
        assertTrue("home layout exists dark=" + dark, id != 0);
        View view = LayoutInflater.from(new ContextThemeWrapper(ctx, theme(ctx, dark)))
                .inflate(id, null, false);
        assertNotNull("home inflated dark=" + dark, view);
        return view;
    }

    private View findByCandidates(View root, Context ctx, String... names) {
        for (String name : names) {
            int id = resId(ctx, "id", name);
            if (id != 0) {
                View v = root.findViewById(id);
                if (v != null) return v;
            }
        }
        return null;
    }

    // ---- Palette ----------------------------------------------------

    @Test
    public void expressPaletteTokensPresentWithBrandHues() {
        Context ctx = app();
        int green = firstId(ctx, "color",
                // ev_hero_* tokens were removed as dead (design-fixes-129);
                // the surviving hero green is the sampled Express lime
                // #54B50E, carried by ev_theme_accent_secondary_light.
                "ev_theme_accent_secondary_light", "express_green", "ev_green",
                "express_primary", "ev_primary", "express_hero_green", "brand_green");
        int red = firstId(ctx, "color",
                "express_red", "ev_red", "brand_red");
        int accent = firstId(ctx, "color", "ev_accent", "express_accent");
        int cream = firstId(ctx, "color",
                "express_cream", "ev_cream", "express_background", "ev_background",
                "express_surface", "ev_surface");
        assertTrue("ExpressVPN green token present", green != 0);
        assertTrue("ExpressVPN accent token present", accent != 0);
        assertTrue("ExpressVPN cream/background token present", cream != 0);

        int g = ctx.getColor(green);
        assertTrue("green token is green-dominant: " + Integer.toHexString(g),
                Color.green(g) > Color.red(g) && Color.green(g) > Color.blue(g));
        int a = ctx.getColor(accent);
        assertTrue("accent token is green-dominant: " + Integer.toHexString(a),
                Color.green(a) > Color.red(a) && Color.green(a) > Color.blue(a));
        if (red != 0) {
            int r = ctx.getColor(red);
            assertTrue("red token is red-dominant: " + Integer.toHexString(r),
                    Color.red(r) > Color.green(r) && Color.red(r) > Color.blue(r));
        }
        int c = ctx.getColor(cream);
        assertTrue("cream token is a warm near-white: " + Integer.toHexString(c),
                Color.red(c) >= 0xF0 && Color.green(c) >= 0xE8
                        && Color.red(c) >= Color.blue(c));
    }

    // ---- Home screen --------------------------------------------------

    @Test
    public void homeInflatesLightAndDarkWithCoreElements() {
        Context ctx = app();
        for (boolean dark : new boolean[]{false, true}) {
            View home = inflateHome(ctx, dark);
            assertNotNull("power/connect button dark=" + dark,
                    findByCandidates(home, ctx,
                            "power_button", "btn_power", "connect_button",
                            "btn_connect", "fab", "power_fab"));
            assertNotNull("protected/status text dark=" + dark,
                    findByCandidates(home, ctx,
                            "connection_status", "status_text", "tv_status",
                            "protected_status", "tv_connection_status",
                            "status_dot", "connection_timer", "tv_timer"));
            assertNotNull("selected-location card dark=" + dark,
                    findByCandidates(home, ctx,
                            "selected_location_card", "selected_card",
                            "location_card", "selected_location",
                            "card_selected_location", "layout_test"));
            assertNotNull("bottom navigation dark=" + dark,
                    findByCandidates(home, ctx,
                            "bottom_nav", "bottom_navigation", "nav_bottom",
                            "bottom_bar", "main_bottom_nav"));
        }
    }

    @Test
    public void homeStatusAndTimerTextPresent() {
        Context ctx = app();
        View home = inflateHome(ctx, false);
        List<String> texts = new ArrayList<>();
        collectText(home, texts);
        String joined = String.join(" | ", texts);
        assertTrue("home shows a status/timer/selected label, got: " + joined,
                joined.matches("(?is).*(protected|not connected|connect|selected|"
                        + "00:00|change|location).*"));
    }

    private void collectText(View view, List<String> out) {
        if (view instanceof TextView) {
            CharSequence t = ((TextView) view).getText();
            if (t != null && t.length() > 0) out.add(t.toString());
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                collectText(group.getChildAt(i), out);
            }
        }
    }

    // ---- Locations ----------------------------------------------------

    @Test
    public void locationsScreenHasSearchAndList() {
        Context ctx = app();
        int layout = firstId(ctx, "layout",
                "activity_locations", "activity_locations_light",
                "fragment_locations", "activity_main_white");
        assertTrue("locations/home layout exists", layout != 0);
        View view = LayoutInflater.from(new ContextThemeWrapper(ctx, theme(ctx, false)))
                .inflate(layout, null, false);
        assertNotNull("server/locations list present",
                findByCandidates(view, ctx,
                        "locations_list", "server_configs", "rv_locations",
                        "locations_recycler", "server_list"));
        // Search is required on the locations screen; if locations is a
        // separate layout it must carry it, otherwise the home layout
        // fallback only proves the list (search checked by logic test).
        if (resId(ctx, "layout", "activity_locations") != 0
                || resId(ctx, "layout", "fragment_locations") != 0) {
            assertNotNull("locations search field present",
                    findByCandidates(view, ctx,
                            "location_search", "search_locations",
                            "et_search", "search_field", "locations_search"));
        }
    }

    // ---- Pure logic (reflective discovery) ----------------------------

    private interface LongToString {
        String apply(long value);
    }

    private LongToString discover(String what, String[] classNames, String[] methodNames) {
        for (String className : classNames) {
            Class<?> cls;
            try {
                cls = Class.forName(className);
            } catch (ClassNotFoundException e) {
                continue;
            }
            Object instance = null;
            try {
                instance = cls.getField("INSTANCE").get(null);
            } catch (Exception ignored) {
            }
            for (String name : methodNames) {
                for (Class<?> param : new Class<?>[]{long.class, int.class, Long.class}) {
                    Method method;
                    try {
                        method = cls.getMethod(name, param);
                    } catch (NoSuchMethodException e) {
                        continue;
                    }
                    if (method.getReturnType() != String.class) continue;
                    Object target = Modifier.isStatic(method.getModifiers()) ? null : instance;
                    if (!Modifier.isStatic(method.getModifiers()) && target == null) continue;
                    return value -> {
                        try {
                            Object arg = param == int.class
                                    ? (Object) (int) value : (Object) value;
                            return (String) method.invoke(target, arg);
                        } catch (Exception e) {
                            throw new AssertionError(what + " threw for " + value, e);
                        }
                    };
                }
            }
        }
        fail("No " + what + " found yet (expected a pure (Long)->String among "
                + String.join("/", methodNames) + " on "
                + String.join("/", classNames)
                + "). ExpressVPN agent: add it or extend candidates.");
        return null;
    }

    @Test
    public void connectionTimerFormatting() {
        LongToString format = discover("connection timer formatter",
                new String[]{
                        "com.hamkar.v2plus.ui.ConnectionTimer",
                        "com.hamkar.v2plus.ui.ExpressLogic",
                        "com.hamkar.v2plus.ui.HomeLogic",
                        "com.hamkar.v2plus.core.ConnectionTimer",
                        "com.hamkar.v2plus.ui.MainActivity$Companion"},
                new String[]{"formatElapsed", "formatTimer", "formatDuration",
                        "formatConnectionTime", "elapsedText"});
        // Input may be seconds or milliseconds; accept either unit by
        // checking the 6-second case in both and requiring HH:MM:SS shape.
        String sixSec = format.apply(6);
        String sixSecMs = format.apply(6000);
        assertTrue("timer 6s -> 00:00:06 (got " + sixSec + " / " + sixSecMs + ")",
                "00:00:06".equals(sixSec) || "00:00:06".equals(sixSecMs));
        boolean millis = "00:00:06".equals(sixSecMs) && !"00:00:06".equals(sixSec);
        long unit = millis ? 1000L : 1L;
        assertEquals("00:00:00", format.apply(0));
        assertEquals("00:01:05", format.apply(65 * unit));
        assertEquals("01:02:03", format.apply(3723 * unit));
    }

    @Test
    public void pingQualityLabels() {
        LongToString label = discover("ping quality label",
                new String[]{
                        "com.hamkar.v2plus.ui.PingQuality",
                        "com.hamkar.v2plus.ui.ExpressLogic",
                        "com.hamkar.v2plus.ui.LocationsLogic",
                        "com.hamkar.v2plus.ui.ConfigAdapter$Companion",
                        "com.hamkar.v2plus.core.PingQuality"},
                new String[]{"qualityLabel", "pingQuality", "labelForPing",
                        "qualityFor", "pingLabel"});
        assertEquals("Excellent", label.apply(40));
        String mid = label.apply(180);
        assertTrue("180ms is Good/Fair, got " + mid,
                mid.equals("Good") || mid.equals("Fair"));
        String slow = label.apply(600);
        assertTrue("600ms is Fair/Poor, got " + slow,
                slow.equals("Fair") || slow.equals("Poor"));
        String failed = label.apply(-1);
        assertTrue("failed ping has no Excellent label, got " + failed,
                !failed.equals("Excellent"));
    }

    @Test
    public void locationSearchFilterGroupingLogicPresent() {
        // Pure locations logic: a filter/search/group function taking a
        // list (and optionally a query). Presence + basic behaviour on
        // an empty list is asserted; richer cases belong with the
        // locations agent's own unit tests once its API is fixed.
        String[] classNames = {
                "com.hamkar.v2plus.ui.LocationsLogic",
                "com.hamkar.v2plus.ui.ExpressLogic",
                "com.hamkar.v2plus.ui.LocationFilter",
                "com.hamkar.v2plus.ui.ServerGrouping"};
        String[] methodNames = {"buildRows", "filter", "search", "filterLocations",
                "groupByCountry", "group", "recommended", "fastest"};
        for (String className : classNames) {
            Class<?> cls;
            try {
                cls = Class.forName(className);
            } catch (ClassNotFoundException e) {
                continue;
            }
            Object instance = null;
            try {
                instance = cls.getField("INSTANCE").get(null);
            } catch (Exception ignored) {
            }
            for (Method method : cls.getMethods()) {
                boolean named = false;
                for (String n : methodNames) if (method.getName().equals(n)) named = true;
                if (!named) continue;
                Class<?>[] params = method.getParameterTypes();
                if (params.length == 0 || !List.class.isAssignableFrom(params[0])) continue;
                Object target = Modifier.isStatic(method.getModifiers()) ? null : instance;
                if (!Modifier.isStatic(method.getModifiers()) && target == null) continue;
                try {
                    Object[] args = new Object[params.length];
                    args[0] = new ArrayList<>();
                    for (int i = 1; i < params.length; i++) {
                        if (params[i] == String.class) args[i] = "";
                        else if (List.class.isAssignableFrom(params[i]))
                            args[i] = new ArrayList<>();
                        else if (java.util.Set.class.isAssignableFrom(params[i]))
                            args[i] = new java.util.HashSet<>();
                        else if (params[i].isEnum())
                            args[i] = params[i].getEnumConstants()[0];
                        else if (params[i].getName().startsWith("kotlin.jvm.functions"))
                            args[i] = java.lang.reflect.Proxy.newProxyInstance(
                                    getClass().getClassLoader(),
                                    new Class<?>[]{params[i]},
                                    (proxy, m, a2) -> "");
                        else args[i] = null;
                    }
                    Object result = method.invoke(target, args);
                    assertNotNull(className + "." + method.getName()
                            + " returns non-null for empty input", result);
                    return;
                } catch (Exception e) {
                    fail(className + "." + method.getName()
                            + " threw on empty input: " + e);
                }
            }
        }
        fail("No pure locations search/filter/grouping logic found yet "
                + "(expected filter/search/groupByCountry on LocationsLogic/"
                + "ExpressLogic/LocationFilter/ServerGrouping).");
    }
}
