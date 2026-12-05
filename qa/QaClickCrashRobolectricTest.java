import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import android.content.Context;
import android.view.Menu;
import android.view.View;
import android.widget.EditText;
import android.widget.TextView;
import androidx.appcompat.view.menu.MenuBuilder;
import androidx.recyclerview.widget.RecyclerView;
import com.google.android.material.bottomnavigation.BottomNavigationView;
import com.google.android.material.button.MaterialButtonToggleGroup;
import com.google.android.material.navigation.NavigationView;
import com.hamkar.v2plus.R;
import com.hamkar.v2plus.core.AppState;
import com.hamkar.v2plus.data.SettingsStore;
import com.hamkar.v2plus.types.ServerConfig;
import java.util.ArrayList;
import java.util.concurrent.TimeUnit;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.shadows.ShadowLooper;
import com.hamkar.v2plus.ui.MainActivity;

/**
 * Click-crash hunt (home): exercises EVERY clickable on the home
 * screen in the states a user actually hits them — power disc,
 * Change card, protocol/session cards, connection-test bar, bottom
 * navigation (all five items), toolbar actions, drawer items and
 * theme switch, locations tabs/search, and server/country rows —
 * including null states (no token, no selection, core unavailable,
 * offline, connected, kill-switch blocking). Any exception escaping
 * a click handler fails the test with the click named.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36)
public class QaClickCrashRobolectricTest {

    private ActivityController<MainActivity> controller;
    private MainActivity activity;

    private int id(String name) {
        return activity.getResources().getIdentifier(name, "id", activity.getPackageName());
    }

    private View view(String name) {
        int i = id(name);
        return i == 0 ? null : activity.findViewById(i);
    }

    private void click(String name) {
        View v = view(name);
        assertNotNull("clickable exists: " + name, v);
        try {
            assertTrue("clickable is clickable: " + name,
                    v.isClickable() || v.hasOnClickListeners());
            v.performClick();
            ShadowLooper.idleMainLooper();
        } catch (Throwable t) {
            fail("CLICK CRASH on " + name + ": " + t);
        }
    }

    private void seedConfigs(boolean withToken) {
        ArrayList<ServerConfig> list = new ArrayList<>();
        list.add(new ServerConfig("Auto Connect", "[]"));
        ServerConfig de = new ServerConfig("\uD83C\uDDE9\uD83C\uDDEA Germany - Frankfurt", "[{}]");
        de.setPingVal(42);
        de.setProto("vless");
        ServerConfig nl = new ServerConfig("\uD83C\uDDF3\uD83C\uDDF1 Netherlands - Amsterdam", "[{}]");
        nl.setPingVal(87);
        nl.setProto("trojan");
        ServerConfig de2 = new ServerConfig("\uD83C\uDDE9\uD83C\uDDEA Germany - Berlin", "[{}]");
        de2.setPingVal(-1);
        list.add(de);
        list.add(nl);
        list.add(de2);
        AppState.INSTANCE.setConfigs(list);
        AppState.INSTANCE.setSelectedPos(1);
        AppState.INSTANCE.setSelectedConfig(de);
        AppState.INSTANCE.setSubToken(withToken ? "0123456789abcdef0123456789abcdef" : "");
        AppState.INSTANCE.setCoreAvailable(false);
        AppState.INSTANCE.setConnected(false);
        AppState.INSTANCE.setConnecting(false);
        AppState.INSTANCE.setAutoConnecting(false);
        AppState.INSTANCE.setUpdating(false);
        AppState.INSTANCE.setPinging(false);
        AppState.INSTANCE.setKillSwitchBlocking(false);
    }

    private MainActivity launch() {
        controller = Robolectric.buildActivity(MainActivity.class);
        activity = controller.create().start().resume().visible().get();
        ShadowLooper.idleMainLooper();
        return activity;
    }

    @Test
    public void powerDisc_clickInEveryGuardState() {
        seedConfigs(false);
        launch();
        // No token: must toast, not crash.
        click("fab");
        // Token set but core unavailable: must toast, not crash.
        AppState.INSTANCE.setSubToken("0123456789abcdef0123456789abcdef");
        click("fab");
        // Kill-switch blocking: FAB tap is the disconnect path.
        AppState.INSTANCE.setKillSwitchBlocking(true);
        click("fab");
        AppState.INSTANCE.setKillSwitchBlocking(false);
        // Connected: FAB tap disconnects (broadcast path).
        AppState.INSTANCE.setConnected(true);
        click("fab");
        AppState.INSTANCE.setConnected(false);
        // Nothing selected at all.
        AppState.INSTANCE.setSelectedConfig(null);
        AppState.INSTANCE.setSelectedPos(0);
        click("fab");
    }

    @Test
    public void homeCards_andConnectionTestBar_click() {
        seedConfigs(true);
        launch();
        // Protocol card: opens Settings (intent recorded by Robolectric).
        click("home_protocol_card");
        // Session card has no action; tapping it must be a harmless no-op.
        View sessionValue = view("home_session_value");
        assertNotNull(sessionValue);
        View card = (View) sessionValue.getParent().getParent();
        card.performClick();
        ShadowLooper.idleMainLooper();
        // Connection-test bar while disconnected: guarded no-op.
        click("layout_test");
        // While "connected": runs the connection test flow.
        AppState.INSTANCE.setConnected(true);
        click("layout_test");
        AppState.INSTANCE.setConnected(false);
        // Change card LAST: switches to the locations panel (this is
        // the showPanel path that StackOverflowed on 1.2.7 classes).
        click("selected_location_card");
        View locations = view("locations_panel");
        assertNotNull(locations);
        assertEquals("locations panel visible after Change", View.VISIBLE, locations.getVisibility());
    }

    @Test
    public void bottomNavigation_allFiveItems() {
        seedConfigs(true);
        // Logs entry points are gated behind Developer Mode (1.2.9):
        // enable it so the bottom_logs item exercised below is
        // visible, exactly as a user with the mode on would see it.
        SettingsStore.INSTANCE.setDeveloperMode(true);
        launch();
        BottomNavigationView nav = (BottomNavigationView) view("bottom_nav");
        assertNotNull(nav);
        String[] items = {"bottom_locations", "bottom_ping", "bottom_logs",
                "bottom_profile", "bottom_vpn"};
        for (String name : items) {
            int itemId = id(name);
            assertTrue("bottom item exists: " + name, itemId != 0);
            try {
                nav.setSelectedItemId(itemId);
                ShadowLooper.idleMainLooper();
            } catch (Throwable t) {
                fail("BOTTOM NAV CRASH on " + name + ": " + t);
            }
        }
        // And back to locations via the item view itself (real tap path).
        View itemView = nav.findViewById(id("bottom_locations"));
        if (itemView != null) {
            itemView.performClick();
            ShadowLooper.idleMainLooper();
        }
        assertEquals(View.VISIBLE, view("locations_panel").getVisibility());
    }

    @Test
    public void toolbarActions_all() {
        seedConfigs(false);
        launch();
        Menu menu = new MenuBuilder(activity);
        assertTrue(activity.onCreateOptionsMenu(menu));
        String[] items = {"top_update", "top_ping", "top_clipboard", "top_qrcode", "top_editsub"};
        for (String name : items) {
            int itemId = id(name);
            assertTrue("toolbar item exists: " + name, itemId != 0);
            try {
                activity.onOptionsItemSelected(menu.findItem(itemId));
                ShadowLooper.idleMainLooper();
            } catch (Throwable t) {
                fail("TOOLBAR CRASH on " + name + ": " + t);
            }
        }
    }

    @Test
    public void drawerItems_all() {
        seedConfigs(true);
        // Drawer Logs item is gated behind Developer Mode (1.2.9);
        // see bottomNavigation_allFiveItems.
        SettingsStore.INSTANCE.setDeveloperMode(true);
        launch();
        NavigationView nav = (NavigationView) view("nav_view");
        assertNotNull(nav);
        Menu menu = nav.getMenu();
        String[] items = {"nav_settings", "nav_split", "nav_logs", "nav_app_update", "nav_darkmode",
                "nav_traffic", "nav_date", "nav_token"};
        for (String name : items) {
            int itemId = id(name);
            assertTrue("drawer item exists: " + name, itemId != 0);
            try {
                activity.onNavigationItemSelected(menu.findItem(itemId));
                ShadowLooper.idleMainLooper();
            } catch (Throwable t) {
                fail("DRAWER CRASH on " + name + ": " + t);
            }
        }
        // Theme switch inside the dark-mode drawer item: toggles and
        // recreates the activity; must not crash.
        try {
            android.view.MenuItem darkItem = menu.findItem(id("nav_darkmode"));
            View action = darkItem == null ? null : darkItem.getActionView();
            View sw = action == null ? null : action.findViewById(id("nav_theme_switch"));
            if (sw != null) {
                sw.performClick();
                ShadowLooper.idleMainLooper();
            } else {
                System.out.println("QA NOTE: theme switch action view not inflated in harness");
            }
        } catch (Throwable t) {
            fail("DRAWER CRASH on theme switch: " + t);
        }
        // Remove subscription (wipes state) — then exit last.
        try {
            activity.onNavigationItemSelected(menu.findItem(id("nav_rmsub")));
            ShadowLooper.idleMainLooper();
            activity.onNavigationItemSelected(menu.findItem(id("nav_exit")));
            ShadowLooper.idleMainLooper();
        } catch (Throwable t) {
            fail("DRAWER CRASH on rmsub/exit: " + t);
        }
    }

    @Test
    public void locationsTabsSearchAndRows_click() {
        seedConfigs(true);
        launch();
        // Go to locations WITHOUT the bottom-nav listener: on 1.2.7
        // classes showPanel() recurses into StackOverflowError (see
        // bottomNavigation_allFiveItems), which would mask every
        // locations click below. Detach the listener and flip panel
        // visibility directly — the post-fix end state.
        BottomNavigationView nav = (BottomNavigationView) view("bottom_nav");
        nav.setOnItemSelectedListener(null);
        nav.setSelectedItemId(id("bottom_locations"));
        view("home_panel").setVisibility(View.GONE);
        view("locations_panel").setVisibility(View.VISIBLE);
        ShadowLooper.idleMainLooper();

        // Tabs: All, then Recommended again.
        MaterialButtonToggleGroup tabs =
                (MaterialButtonToggleGroup) view("locations_tabs");
        assertNotNull("locations_tabs", tabs);
        try {
            tabs.check(id("tab_all"));
            ShadowLooper.idleMainLooper();
            tabs.check(id("tab_recommended"));
            ShadowLooper.idleMainLooper();
        } catch (Throwable t) {
            fail("TAB CRASH: " + t);
        }

        // Search typing (debounced rebuild) incl. a no-match query.
        EditText search = (EditText) view("locations_search");
        assertNotNull("locations_search", search);
        search.setText("Germ");
        ShadowLooper.idleMainLooper(300, TimeUnit.MILLISECONDS);
        search.setText("zzz-no-match");
        ShadowLooper.idleMainLooper(300, TimeUnit.MILLISECONDS);
        search.setText("");
        ShadowLooper.idleMainLooper(300, TimeUnit.MILLISECONDS);

        // Row clicks: every laid-out child of the RecyclerView.
        RecyclerView rv = (RecyclerView) view("server_configs");
        assertNotNull(rv);
        rv.measure(
                View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(1920, View.MeasureSpec.EXACTLY));
        rv.layout(0, 0, 1080, 1920);
        ShadowLooper.idleMainLooper();
        int clicked = 0;
        for (int i = 0; i < rv.getChildCount(); i++) {
            View child = rv.getChildAt(i);
            View body = firstClickable(child);
            if (body == null) continue;
            try {
                body.performClick();
                ShadowLooper.idleMainLooper();
                clicked++;
            } catch (Throwable t) {
                fail("ROW CRASH at child " + i + " (" + child.getClass().getSimpleName() + "): " + t);
            }
        }
        assertTrue("at least one row was clicked", clicked > 0);
        // Country headers again after re-layout (expand/collapse toggles).
        rv.layout(0, 0, 1080, 1920);
        ShadowLooper.idleMainLooper();
        for (int i = 0; i < rv.getChildCount(); i++) {
            View body = firstClickable(rv.getChildAt(i));
            if (body != null) {
                body.performClick();
                ShadowLooper.idleMainLooper();
            }
        }
    }

    private View firstClickable(View v) {
        if (v.hasOnClickListeners()) return v;
        if (v instanceof android.view.ViewGroup) {
            android.view.ViewGroup g = (android.view.ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                View r = firstClickable(g.getChildAt(i));
                if (r != null) return r;
            }
        }
        return null;
    }
}
