import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import android.content.Context;
import android.content.res.Resources;
import android.graphics.drawable.AdaptiveIconDrawable;
import android.graphics.drawable.Drawable;
import android.provider.Settings;
import android.view.ContextThemeWrapper;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.TextView;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import com.google.android.material.floatingactionbutton.FloatingActionButton;
import com.hamkar.v2plus.core.AppState;
import com.hamkar.v2plus.types.ServerConfig;
import com.hamkar.v2plus.ui.ConfigAdapter;
import com.hamkar.v2plus.ui.MainActivity;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.shadows.ShadowLooper;

/**
 * Round-3 QA (user feedback on v1.2.4): no avatar/status text in the
 * main header, narrower drawer, staggered server-list entrance, flat
 * connect FAB with no shadow, datacenter/brand subtitle on server
 * rows, modern edit-token/clipboard layouts, realistic bottom-bar
 * ping formatting, and resolvable professional launcher-icon layers.
 *
 * New ids/classes are looked up dynamically/reflection so this file
 * compiles against an older manual-build harness and turns green once
 * integration refreshes classes/resources.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36)
public class QaRound3RobolectricTest {

    private Context app() {
        return RuntimeEnvironment.getApplication();
    }

    private int resId(Context ctx, String type, String name) {
        return ctx.getResources().getIdentifier(name, type, ctx.getPackageName());
    }

    private View inflate(Context ctx, String layout, int theme) {
        int id = resId(ctx, "layout", layout);
        assertTrue("layout resource exists: " + layout, id != 0);
        Context themed = new ContextThemeWrapper(ctx, theme);
        View view = LayoutInflater.from(themed).inflate(id, null, false);
        assertNotNull("inflated " + layout, view);
        return view;
    }

    private int theme(Context ctx, boolean dark) {
        int id = resId(ctx, "style", dark ? "Theme.V2PLUS.Dark" : "Theme.V2PLUS");
        assertTrue("app theme exists dark=" + dark, id != 0);
        return id;
    }

    private List<View> descendants(View root) {
        List<View> out = new ArrayList<>();
        collect(root, out);
        return out;
    }

    private void collect(View view, List<View> out) {
        out.add(view);
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                collect(group.getChildAt(i), out);
            }
        }
    }

    private View findByName(View root, String idName) {
        int id = resId(root.getContext(), "id", idName);
        return id == 0 ? null : root.findViewById(id);
    }

    @Test
    public void mainHeader_hasNoAvatarOrConnectionStatusText() {
        Context ctx = app();
        String[][] cases = {
            {"activity_main_white", "main_toolbar_white"},
            {"activity_main_dark", "main_toolbar_dark"},
        };
        for (int i = 0; i < cases.length; i++) {
            View root = inflate(ctx, cases[i][0], theme(ctx, i == 1));
            View toolbar = findByName(root, cases[i][1]);
            assertNotNull("toolbar " + cases[i][1], toolbar);

            assertTrue("header_status removed from " + cases[i][0],
                    findByName(root, "header_status") == null);
            assertTrue("header_avatar removed from " + cases[i][0],
                    findByName(root, "header_avatar") == null);

            for (View child : descendants(toolbar)) {
                if (child instanceof TextView) {
                    String text = String.valueOf(((TextView) child).getText()).trim();
                    String lower = text.toLowerCase(Locale.ROOT);
                    assertFalse("no connection status in header: " + text,
                            lower.equals("connected")
                                    || lower.equals("not connected")
                                    || lower.equals("connecting...")
                                    || lower.equals("connecting…")
                                    || lower.startsWith("connected ·"));
                    assertFalse("no V avatar glyph in header", text.equals("V"));
                }
            }
        }
    }

    @Test
    public void drawerWidthToken_isNarrowerThan320dp() {
        Context ctx = app();
        Resources res = ctx.getResources();
        int token = resId(ctx, "dimen", "drawer_width");
        assertTrue("drawer_width token exists", token != 0);
        float widthDp = res.getDimension(token) / res.getDisplayMetrics().density;
        System.out.println("QA round3 drawer_width=" + widthDp + "dp");
        assertTrue("drawer width <= 288dp, was " + widthDp, widthDp <= 288.5f);
        assertTrue("drawer width remains usable >= 256dp, was " + widthDp,
                widthDp >= 255.5f);

        for (int i = 0; i < 2; i++) {
            View root = inflate(ctx, i == 0 ? "activity_main_white" : "activity_main_dark",
                    theme(ctx, i == 1));
            View nav = findByName(root, "nav_view");
            assertNotNull("nav_view", nav);
            assertEquals("nav width uses drawer token",
                    res.getDimensionPixelSize(token), nav.getLayoutParams().width);
        }
    }

    @Test
    public void serverList_staggeredEntranceStartsRowsOffsetAndTransparent()
            throws Exception {
        Context ctx = new ContextThemeWrapper(app(), theme(app(), false));
        Settings.Global.putFloat(ctx.getContentResolver(),
                Settings.Global.ANIMATOR_DURATION_SCALE, 1f);

        RecyclerView list = new RecyclerView(ctx);
        list.setLayoutManager(new LinearLayoutManager(ctx));
        list.setAdapter(new RecyclerView.Adapter<RecyclerView.ViewHolder>() {
            @Override public RecyclerView.ViewHolder onCreateViewHolder(
                    ViewGroup parent, int viewType) {
                TextView row = new TextView(parent.getContext());
                row.setLayoutParams(new RecyclerView.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, 80));
                return new RecyclerView.ViewHolder(row) {};
            }

            @Override public void onBindViewHolder(
                    RecyclerView.ViewHolder holder, int position) {
                ((TextView) holder.itemView).setText("server " + position);
            }

            @Override public int getItemCount() {
                return 5;
            }
        });
        list.measure(
                View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(1000, View.MeasureSpec.EXACTLY));
        list.layout(0, 0, 400, 1000);
        assertTrue("rows laid out", list.getChildCount() >= 3);

        Class<?> motionClass;
        try {
            motionClass = Class.forName("com.hamkar.v2plus.ui.Motion");
        } catch (ClassNotFoundException e) {
            fail("Motion class missing");
            return;
        }
        Field instanceField = motionClass.getField("INSTANCE");
        Object motion = instanceField.get(null);
        Method staggered = null;
        for (Method method : motionClass.getMethods()) {
            if (method.getName().equals("animateRowsInStaggered")
                    && method.getParameterTypes().length == 1
                    && RecyclerView.class.isAssignableFrom(method.getParameterTypes()[0])) {
                staggered = method;
                break;
            }
        }
        assertNotNull("Motion.animateRowsInStaggered(RecyclerView) exists", staggered);
        staggered.invoke(motion, list);

        for (int i = 0; i < list.getChildCount(); i++) {
            View child = list.getChildAt(i);
            System.out.println("QA round3 stagger row=" + i
                    + " alpha=" + child.getAlpha()
                    + " translationY=" + child.getTranslationY());
            assertTrue("row starts transparent/fading in: " + i, child.getAlpha() < 1f);
            assertTrue("row starts offset for rise: " + i, child.getTranslationY() > 0f);
        }
    }

    @Test
    public void connectFab_hasZeroElevationAndNoShadowState() {
        Context ctx = app();
        // Runtime check: MainActivity installs the flat connect visual,
        // which must remove Material's pressed/hover shadow animator.
        ActivityController<MainActivity> controller =
                Robolectric.buildActivity(MainActivity.class);
        MainActivity activity = controller.create().start().resume().visible().get();
        ShadowLooper.idleMainLooper();
        View runtimeFab = findByName(activity.getWindow().getDecorView(), "fab");
        assertNotNull("runtime fab", runtimeFab);
        assertTrue("runtime FAB state-list animator removed",
                runtimeFab.getStateListAnimator() == null);
        assertEquals("runtime FAB elevation is 0", 0f, runtimeFab.getElevation(), 0.01f);
        assertEquals("runtime FAB translationZ is 0", 0f,
                runtimeFab.getTranslationZ(), 0.01f);
        controller.pause().stop().destroy();

        for (int i = 0; i < 2; i++) {
            View root = inflate(ctx, i == 0 ? "activity_main_white" : "activity_main_dark",
                    theme(ctx, i == 1));
            View fabView = findByName(root, "fab");
            assertNotNull("fab", fabView);
            assertTrue("fab is FloatingActionButton",
                    fabView instanceof FloatingActionButton);
            FloatingActionButton fab = (FloatingActionButton) fabView;

            assertEquals("FAB elevation is 0", 0f, fab.getElevation(), 0.01f);
            assertEquals("FAB compat elevation is 0", 0f, fab.getCompatElevation(), 0.01f);
            assertEquals("FAB translationZ is 0", 0f, fab.getTranslationZ(), 0.01f);
            assertEquals("FAB spot shadow transparent",
                    android.graphics.Color.TRANSPARENT, fab.getOutlineSpotShadowColor());
            assertEquals("FAB ambient shadow transparent",
                    android.graphics.Color.TRANSPARENT, fab.getOutlineAmbientShadowColor());

            View stage = findByName(root, "fabProgressCircle");
            if (stage != null) {
                assertEquals("FAB stage elevation is 0", 0f, stage.getElevation(), 0.01f);
                assertEquals("FAB stage translationZ is 0", 0f, stage.getTranslationZ(), 0.01f);
            }

            int elevationToken = resId(ctx, "dimen", "elevation_fab");
            if (elevationToken != 0) {
                assertEquals("elevation_fab token is 0dp", 0f,
                        ctx.getResources().getDimension(elevationToken), 0.01f);
            }
            for (String tokenName : new String[]{
                    "elevation_fab_hover", "elevation_fab_pressed"}) {
                int token = resId(ctx, "dimen", tokenName);
                if (token != 0) {
                    assertEquals(tokenName + " token is 0dp", 0f,
                            ctx.getResources().getDimension(token), 0.01f);
                }
            }
        }
    }

    private ConfigAdapter.Holder bindRow(MainActivity activity,
                                        List<ServerConfig> configs, int position) {
        ConfigAdapter adapter = new ConfigAdapter(configs, true, activity);
        ViewGroup parent = new android.widget.FrameLayout(activity);
        ConfigAdapter.Holder holder = adapter.onCreateViewHolder(parent, 0);
        adapter.onBindViewHolder(holder, position);
        return holder;
    }

    @Test
    public void serverRow_brandSubtitleForKnownProvider_hiddenForUnknown() {
        ActivityController<MainActivity> controller =
                Robolectric.buildActivity(MainActivity.class);
        MainActivity activity = controller.create().start().resume().visible().get();
        ShadowLooper.idleMainLooper();
        AppState.INSTANCE.setDarkMode(false);

        List<ServerConfig> configs = new ArrayList<>();
        configs.add(new ServerConfig("🇩🇪 DE Hetzner 1", "{}"));
        configs.add(new ServerConfig("🇫🇮 FI - Private",
                "{\"server\":\"fi1.cloudflare.com\"}"));
        configs.add(new ServerConfig("🇸🇪 SE - Private", "{}"));

        String[] expectedBrands = {"Hetzner", "Cloudflare", null};
        for (int i = 0; i < configs.size(); i++) {
            ConfigAdapter.Holder holder = bindRow(activity, configs, i);
            View brandRow = findByName(holder.itemView, "config_brand_row");
            View brandIcon = findByName(holder.itemView, "config_brand_icon");
            View group = findByName(holder.itemView, "config_group");
            assertNotNull("config_brand_row exists", brandRow);
            assertNotNull("config_brand_icon exists", brandIcon);
            assertNotNull("config_group exists", group);
            String label = group instanceof TextView
                    ? String.valueOf(((TextView) group).getText()).trim() : "";
            System.out.println("QA round3 brand row=" + i + " label=" + label
                    + " rowVisibility=" + brandRow.getVisibility());

            if (expectedBrands[i] == null) {
                assertTrue("unknown provider hides brand row or label",
                        brandRow.getVisibility() != View.VISIBLE || label.isEmpty());
            } else {
                assertEquals("known provider shows brand row",
                        View.VISIBLE, brandRow.getVisibility());
                assertTrue("brand label contains " + expectedBrands[i] + ": " + label,
                        label.toLowerCase(Locale.ROOT)
                                .contains(expectedBrands[i].toLowerCase(Locale.ROOT)));
                assertTrue("brand icon is ImageView", brandIcon instanceof ImageView);
                assertNotNull("brand icon drawable set",
                        ((ImageView) brandIcon).getDrawable());
            }
        }
        controller.pause().stop().destroy();
    }

    @Test
    public void editTokenAndClipboardLayouts_inflateWithModernControls() {
        Context ctx = app();
        String[] editLayouts = {"activity_edit_sub_light", "activity_edit_sub_dark"};
        for (int i = 0; i < editLayouts.length; i++) {
            View root = inflate(ctx, editLayouts[i], theme(ctx, i == 1));
            assertNotNull(editLayouts[i] + " token field",
                    findByName(root, "subedit_token"));
            assertNotNull(editLayouts[i] + " paste/clipboard control",
                    findByName(root, "subedit_paste"));
            assertNotNull(editLayouts[i] + " save control",
                    findByName(root, "subedit_save"));
        }

        for (int i = 0; i < 2; i++) {
            View sheet = inflate(ctx, "dialog_clipboard_import", theme(ctx, i == 1));
            boolean hasText = false;
            boolean hasAction = false;
            for (View child : descendants(sheet)) {
                if (child instanceof TextView
                        && !String.valueOf(((TextView) child).getText()).trim().isEmpty()) {
                    hasText = true;
                }
                if (child.isClickable()) hasAction = true;
            }
            assertTrue("clipboard sheet has explanatory text", hasText);
            assertTrue("clipboard sheet has an action", hasAction);
        }
    }

    private Object invokeBottomPingFormatter(long ms) throws Exception {
        String[] classNames = {
            "com.hamkar.v2plus.ui.SubscriptionFlows",
            "com.hamkar.v2plus.ui.ConnectionTestFormatter",
            "com.hamkar.v2plus.ui.BottomPingFormatter",
            "com.hamkar.v2plus.ui.PingFormatter",
            "com.hamkar.v2plus.core.ConnectionTestFormatter",
            "com.hamkar.v2plus.ui.MainActivity",
        };
        String[] methodNames = {
            "formatConnectionTest",
            "formatConnectionTestResult",
            "formatBottomPing",
            "connectionTestText",
            "formatPing",
        };
        for (String className : classNames) {
            Class<?> cls;
            try {
                cls = Class.forName(className);
            } catch (ClassNotFoundException e) {
                continue;
            }
            for (Method method : cls.getDeclaredMethods()) {
                boolean wanted = false;
                for (String methodName : methodNames) {
                    if (method.getName().equals(methodName)) wanted = true;
                }
                if (!wanted || method.getParameterTypes().length != 1) continue;
                Class<?> param = method.getParameterTypes()[0];
                if (param != long.class && param != Long.class
                        && param != int.class && param != Integer.class) {
                    continue;
                }
                method.setAccessible(true);
                Object receiver = null;
                if (!Modifier.isStatic(method.getModifiers())) {
                    try {
                        Field instance = cls.getField("INSTANCE");
                        receiver = instance.get(null);
                    } catch (NoSuchFieldException e) {
                        continue;
                    }
                }
                Object arg = (param == int.class || param == Integer.class)
                        ? (Object) (int) ms : (Object) ms;
                try {
                    return method.invoke(receiver, arg);
                } catch (InvocationTargetException e) {
                    throw new AssertionError("bottom ping formatter threw for " + ms,
                            e.getCause());
                }
            }
        }
        return null;
    }

    @Test
    public void bottomPingFormatting_realisticAndCapped() throws Exception {
        Object formatted42 = invokeBottomPingFormatter(42L);
        assertNotNull("pure bottom-ping formatter is exposed for testing", formatted42);
        String text42 = String.valueOf(formatted42);
        assertTrue("42ms formatting contains value/unit: " + text42,
                text42.contains("42") && text42.toLowerCase(Locale.ROOT).contains("ms"));

        String text5000 = String.valueOf(invokeBottomPingFormatter(5000L));
        Matcher matcher = Pattern.compile("(\\d+)\\s*ms").matcher(text5000);
        if (matcher.find()) {
            long shown = Long.parseLong(matcher.group(1));
            assertTrue("bottom ping capped, shown=" + shown + " text=" + text5000,
                    shown <= 999L);
        } else {
            assertFalse("bottom ping must not render raw 5000: " + text5000,
                    text5000.contains("5000"));
        }

        String failure = String.valueOf(invokeBottomPingFormatter(-1L))
                .toLowerCase(Locale.ROOT);
        assertTrue("bottom ping failure is clear: " + failure,
                failure.contains("fail") || failure.contains("error")
                        || failure.contains("not connected")
                        || failure.contains("unreachable"));
        System.out.println("QA round3 bottom ping 42=" + text42
                + " 5000=" + text5000 + " failure=" + failure);
    }

    @Test
    public void appIconResources_resolveAdaptiveLayersAndMonochrome() {
        Context ctx = app();
        Resources res = ctx.getResources();

        for (String name : new String[]{"ic_launcher", "ic_launcher_round"}) {
            int id = resId(ctx, "mipmap", name);
            assertTrue(name + " mipmap exists", id != 0);
            Drawable drawable = res.getDrawable(id, ctx.getTheme());
            assertNotNull(name + " resolves", drawable);
            assertTrue(name + " is adaptive icon, was " + drawable.getClass().getName(),
                    drawable instanceof AdaptiveIconDrawable);
            AdaptiveIconDrawable adaptive = (AdaptiveIconDrawable) drawable;
            assertNotNull(name + " background layer", adaptive.getBackground());
            assertNotNull(name + " foreground layer", adaptive.getForeground());
            assertNotNull(name + " monochrome layer", adaptive.getMonochrome());
        }

        for (String name : new String[]{
                "ic_launcher_background",
                "ic_launcher_foreground",
                "ic_launcher_monochrome"}) {
            int id = resId(ctx, "drawable", name);
            assertTrue(name + " drawable exists", id != 0);
            assertNotNull(name + " drawable resolves",
                    res.getDrawable(id, ctx.getTheme()));
        }
    }
}
