import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import android.content.Intent;
import android.os.Looper;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.widget.EditText;
import androidx.appcompat.view.menu.MenuBuilder;
import androidx.core.view.GravityCompat;
import androidx.drawerlayout.widget.DrawerLayout;
import androidx.recyclerview.widget.RecyclerView;
import com.google.android.material.bottomnavigation.BottomNavigationView;
import com.google.android.material.navigation.NavigationView;
import com.hamkar.v2plus.R;
import com.hamkar.v2plus.core.AppState;
import com.hamkar.v2plus.data.SettingsStore;
import com.hamkar.v2plus.types.Country;
import com.hamkar.v2plus.types.ServerConfig;
import com.hamkar.v2plus.ui.ConfigAdapter;
import com.hamkar.v2plus.ui.MainActivity;
import com.hamkar.v2plus.ui.SubscriptionFlows;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.concurrent.TimeUnit;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.shadows.ShadowLooper;
import org.robolectric.shadows.ShadowToast;

/**
 * Click-through QA: launches the real MainActivity and clicks every
 * user-facing entry point — home cards/FAB/test bar, bottom
 * navigation, toolbar actions, drawer items, Locations tabs, search,
 * country expand/collapse and server rows — asserting no exception
 * and the expected panel/state change. This is the suite that would
 * have caught "crashes wherever you tap" before release: Robolectric
 * inflation tests alone never fire the listeners.
 *
 * Deliberately NOT clicked: drawer Exit (finishAffinity ends the
 * host) and Remove subscription (destructive confirm flow); both are
 * covered by menu-presence assertions in QaRobolectricTest.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36)
public class QaClickThroughRobolectricTest {

    @Before
    public void resetState() {
        AppState.INSTANCE.setConfigs(new ArrayList<>());
        AppState.INSTANCE.setSelectedConfig(null);
        AppState.INSTANCE.setSelectedPos(-1);
        AppState.INSTANCE.setConnected(false);
        AppState.INSTANCE.setConnecting(false);
        AppState.INSTANCE.setKillSwitchBlocking(false);
        AppState.INSTANCE.setUpdating(false);
        AppState.INSTANCE.setPinging(false);
    }

    private MainActivity launchMain() {
        ActivityController<MainActivity> c = Robolectric.buildActivity(MainActivity.class);
        MainActivity a = c.create().start().resume().visible().get();
        ShadowLooper.idleMainLooper();
        return a;
    }

    private void idle() {
        ShadowLooper.idleMainLooper();
    }

    private void idleFor(long ms) {
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(ms, TimeUnit.MILLISECONDS);
        ShadowLooper.idleMainLooper();
    }

    /** Click that fails the test with the entry-point label attached. */
    private void click(View v, String label) {
        assertNotNull("view exists: " + label, v);
        try {
            assertTrue("view has a click path (performClick): " + label, v.performClick());
        } catch (Throwable t) {
            throw new AssertionError("CLICK CRASH at " + label + ": " + t, t);
        }
        idle();
    }

    /**
     * Click for the locations segmented tabs. These are checkable
     * MaterialButtons inside a MaterialButtonToggleGroup with no
     * OnClickListener of their own: MaterialButton.performClick()
     * toggles the checked state (which is what switches the tab) but
     * returns View.performClick()'s result — false when no listener is
     * registered. So for tabs the click path is proven by the checked
     * state flipping, not by the return value.
     */
    private void clickTab(com.google.android.material.button.MaterialButton b, String label) {
        assertNotNull("view exists: " + label, b);
        try {
            b.performClick();
        } catch (Throwable t) {
            throw new AssertionError("CLICK CRASH at " + label + ": " + t, t);
        }
        idle();
        assertTrue("tab became checked after click: " + label, b.isChecked());
    }

    private void seedConfigs(MainActivity a) {
        HashMap<String, Country> countries = new HashMap<>();
        countries.put("🇩🇪", new Country(R.drawable.unknown_country, "Germany"));
        countries.put("🇳🇱", new Country(R.drawable.unknown_country, "Netherlands"));
        countries.put("🇮🇷", new Country(R.drawable.unknown_country, "Iran"));
        AppState.INSTANCE.setCountries(countries);
        ArrayList<ServerConfig> configs = new ArrayList<>();
        configs.add(server("🇩🇪 Frankfurt", 40));
        configs.add(server("🇩🇪 Berlin", 90));
        configs.add(server("🇳🇱 Amsterdam", 120));
        configs.add(server("🇮🇷 Tehran", 200));
        AppState.INSTANCE.setConfigs(configs);
        a.rebuildAdapter();
        idle();
    }

    private ServerConfig server(String name, long ping) {
        ServerConfig c = new ServerConfig(name, "{}");
        c.setPingVal(ping);
        c.setProto("vmess");
        return c;
    }

    private ConfigAdapter adapter(MainActivity a) {
        RecyclerView rv = a.findViewById(R.id.server_configs);
        assertNotNull("server_configs RecyclerView", rv);
        assertNotNull("adapter attached", rv.getAdapter());
        return (ConfigAdapter) rv.getAdapter();
    }

    /** Bind every adapter row through the real holder path. */
    private ArrayList<ConfigAdapter.Holder> bindAll(MainActivity a, ConfigAdapter adapter) {
        RecyclerView rv = a.findViewById(R.id.server_configs);
        ArrayList<ConfigAdapter.Holder> holders = new ArrayList<>();
        for (int i = 0; i < adapter.getItemCount(); i++) {
            ConfigAdapter.Holder h = adapter.onCreateViewHolder(rv, adapter.getItemViewType(i));
            adapter.onBindViewHolder(h, i);
            holders.add(h);
        }
        return holders;
    }

    // ---- Home ---------------------------------------------------------

    @Test
    public void homeClickables_switchPanelsAndStartActivities() {
        // Logs entry points are gated behind Developer Mode (1.2.9):
        // enable it so the bottom-nav Logs item exercised below is
        // visible, exactly as a user with the mode on would see it.
        SettingsStore.INSTANCE.setDeveloperMode(true);
        MainActivity a = launchMain();
        View home = a.findViewById(R.id.home_panel);
        View locations = a.findViewById(R.id.locations_panel);
        BottomNavigationView nav = a.findViewById(R.id.bottom_nav);
        assertNotNull(home);
        assertNotNull(locations);
        assertNotNull(nav);

        // Change / selected-location card -> Locations panel.
        click(a.findViewById(R.id.selected_location_card), "selected_location_card (Change)");
        assertEquals("locations panel visible after Change",
                View.VISIBLE, locations.getVisibility());
        assertEquals("home panel hidden after Change", View.GONE, home.getVisibility());
        assertEquals("bottom nav follows locations",
                R.id.bottom_locations, nav.getSelectedItemId());

        // Bottom nav: VPN -> home panel.
        nav.setSelectedItemId(R.id.bottom_vpn);
        idle();
        assertEquals("home visible after bottom_vpn", View.VISIBLE, home.getVisibility());
        assertEquals("locations hidden after bottom_vpn", View.GONE, locations.getVisibility());

        // Bottom nav: Locations -> locations panel.
        nav.setSelectedItemId(R.id.bottom_locations);
        idle();
        assertEquals(View.VISIBLE, locations.getVisibility());

        // Bottom nav: Ping (offline in Robolectric -> toast path only).
        nav.setSelectedItemId(R.id.bottom_ping);
        idle();
        assertEquals("ping keeps locations panel", View.VISIBLE, locations.getVisibility());
        assertFalse("activity alive after bottom_ping", a.isFinishing());

        // Bottom nav: Logs -> LogActivity intent (item not selected).
        nav.setSelectedItemId(R.id.bottom_logs);
        idle();
        Intent logs = Shadows.shadowOf(a).getNextStartedActivity();
        assertNotNull("bottom_logs starts an activity", logs);
        assertTrue("bottom_logs opens LogActivity",
                String.valueOf(logs.getComponent()).contains("LogActivity"));

        // Bottom nav: Profile -> SettingsActivity intent.
        nav.setSelectedItemId(R.id.bottom_profile);
        idle();
        Intent profile = Shadows.shadowOf(a).getNextStartedActivity();
        assertNotNull("bottom_profile starts an activity", profile);
        assertTrue("bottom_profile opens SettingsActivity",
                String.valueOf(profile.getComponent()).contains("SettingsActivity"));

        // Protocol card -> SettingsActivity.
        click(a.findViewById(R.id.home_protocol_card), "home_protocol_card");
        Intent proto = Shadows.shadowOf(a).getNextStartedActivity();
        assertNotNull("protocol card starts an activity", proto);
        assertTrue("protocol card opens SettingsActivity",
                String.valueOf(proto.getComponent()).contains("SettingsActivity"));

        // Connection-test bar while disconnected: guarded no-op.
        click(a.findViewById(R.id.layout_test), "layout_test (connection test, disconnected)");
        assertFalse(a.isFinishing());

        // Power FAB with no server selected: must not crash
        // (VPN-permission / core-unavailable / select-a-server paths).
        click(a.findViewById(R.id.fab), "fab (power, no server)");
        assertFalse("activity alive after fab click", a.isFinishing());
        System.out.println("QA click-through home OK");
    }

    // ---- Auto Connect gate (1.2.9) --------------------------------------

    @Test
    public void autoConnectGate_switchOff_refusesScan() {
        // The fastest-server scan is gated on the Settings switch
        // (SettingsStore.autoConnectEnabled, default off). With the
        // "Auto Connect" entry selected and the switch off,
        // connectSelected must refuse the scan: no connecting state,
        // guidance toast, and the activity left untouched. (The
        // switch-on path runs the native-core scan and is not
        // Robolectric-safe; it is the unchanged 1.2.8 code path.)
        SettingsStore.INSTANCE.setAutoConnectEnabled(false);
        MainActivity a = launchMain();
        ArrayList<ServerConfig> configs = new ArrayList<>();
        configs.add(new ServerConfig("Auto Connect", "[]"));
        configs.add(server("🇩🇪 Frankfurt", 40));
        AppState.INSTANCE.setConfigs(configs);
        AppState.INSTANCE.setSelectedPos(0);
        AppState.INSTANCE.setSelectedConfig(configs.get(0));
        AppState.INSTANCE.setSubToken("0123456789abcdef0123456789abcdef");

        SubscriptionFlows.INSTANCE.connectSelected(false);
        idle();

        assertFalse("gate off: not auto-connecting", AppState.INSTANCE.isAutoConnecting());
        assertFalse("gate off: not connecting", AppState.INSTANCE.isConnecting());
        assertFalse("gate off: not connected", AppState.INSTANCE.isConnected());
        String toast = ShadowToast.getTextOfLatestToast();
        assertNotNull("gate off: guidance toast shown", toast);
        assertTrue("gate off: toast explains the switch: " + toast,
                toast.contains("Auto Connect is off"));
        assertFalse("activity alive after gated connect", a.isFinishing());
        System.out.println("QA click-through auto-connect gate OK");
    }

    // ---- Toolbar --------------------------------------------------------

    @Test
    public void toolbarActions_noCrashAndStartActivities() {
        MainActivity a = launchMain();
        Menu menu = new MenuBuilder(a);
        assertTrue(a.onCreateOptionsMenu(menu));

        selectMenuItem(a, menu, R.id.top_update, "top_update (no token)");
        selectMenuItem(a, menu, R.id.top_ping, "top_ping (offline)");

        // Clipboard import with an empty clipboard -> import sheet.
        selectMenuItem(a, menu, R.id.top_clipboard, "top_clipboard (empty clipboard)");
        idle();

        selectMenuItem(a, menu, R.id.top_editsub, "top_editsub");
        Intent edit = Shadows.shadowOf(a).getNextStartedActivity();
        assertNotNull("top_editsub starts an activity", edit);
        assertTrue("top_editsub opens EditTokenActivity",
                String.valueOf(edit.getComponent()).contains("EditTokenActivity"));

        selectMenuItem(a, menu, R.id.top_qrcode, "top_qrcode");
        Intent qr = Shadows.shadowOf(a).getNextStartedActivity();
        assertNotNull("top_qrcode starts an activity", qr);
        assertTrue("top_qrcode opens QrCodeActivity",
                String.valueOf(qr.getComponent()).contains("QrCodeActivity"));
        System.out.println("QA click-through toolbar OK");
    }

    private void selectMenuItem(MainActivity a, Menu menu, int id, String label) {
        MenuItem item = menu.findItem(id);
        assertNotNull("menu item: " + label, item);
        try {
            assertTrue("handled: " + label, a.onOptionsItemSelected(item));
        } catch (Throwable t) {
            throw new AssertionError("CLICK CRASH at " + label + ": " + t, t);
        }
        idle();
    }

    // ---- Drawer ---------------------------------------------------------

    @Test
    public void drawerItems_startActivities() {
        // Drawer Logs item is gated behind Developer Mode (1.2.9);
        // see homeClickables_switchPanelsAndStartActivities.
        SettingsStore.INSTANCE.setDeveloperMode(true);
        MainActivity a = launchMain();
        DrawerLayout drawer = a.findViewById(R.id.drawer_layout);
        NavigationView navView = a.findViewById(R.id.nav_view);
        assertNotNull(drawer);
        assertNotNull(navView);
        drawer.openDrawer(GravityCompat.START);
        idleFor(500);
        // Note: DrawerLayout's open state does not settle under
        // Robolectric (no real layout pass/animation clock), so the
        // open state itself is not asserted; the item invocations
        // below are the click-through under test.

        assertDrawerOpens(a, navView, R.id.nav_settings, "SettingsActivity", "nav_settings");
        assertDrawerOpens(a, navView, R.id.nav_split, "PerAppTunnelingActivity", "nav_split");
        assertDrawerOpens(a, navView, R.id.nav_logs, "LogActivity", "nav_logs");

        // Dark-mode item itself is inert (its switch is the control).
        MenuItem dark = navView.getMenu().findItem(R.id.nav_darkmode);
        assertNotNull(dark);
        assertFalse("nav_darkmode item click is inert",
                a.onNavigationItemSelected(dark));

        // Software update check: network in Robolectric is fake/offline;
        // the call must return without crashing the main thread.
        MenuItem update = navView.getMenu().findItem(R.id.nav_app_update);
        assertNotNull(update);
        try {
            a.onNavigationItemSelected(update);
        } catch (Throwable t) {
            throw new AssertionError("CLICK CRASH at nav_app_update: " + t, t);
        }
        idle();
        assertFalse(a.isFinishing());
        System.out.println("QA click-through drawer OK");
    }

    private void assertDrawerOpens(MainActivity a, NavigationView navView, int id,
                                   String activityName, String label) {
        MenuItem item = navView.getMenu().findItem(id);
        assertNotNull("drawer item: " + label, item);
        try {
            assertTrue("handled: " + label, a.onNavigationItemSelected(item));
        } catch (Throwable t) {
            throw new AssertionError("CLICK CRASH at " + label + ": " + t, t);
        }
        idle();
        Intent intent = Shadows.shadowOf(a).getNextStartedActivity();
        assertNotNull(label + " starts an activity", intent);
        assertTrue(label + " opens " + activityName,
                String.valueOf(intent.getComponent()).contains(activityName));
    }

    @Test
    public void drawerThemeSwitch_togglesStoredMode() {
        MainActivity a = launchMain();
        NavigationView navView = a.findViewById(R.id.nav_view);
        MenuItem dark = navView.getMenu().findItem(R.id.nav_darkmode);
        assertNotNull(dark);
        assertNotNull("dark-mode switch action view", dark.getActionView());
        View switchView = dark.getActionView().findViewById(R.id.nav_theme_switch);
        boolean before = SettingsStore.INSTANCE.getDarkModeState();
        try {
            click(switchView, "nav_theme_switch");
        } catch (AssertionError e) {
            // performClick may return false for a Switch toggled via its
            // own listener path; state assertion below is the real check.
            if (SettingsStore.INSTANCE.getDarkModeState() == before) throw e;
        }
        idle();
        assertEquals("theme switch flips stored dark mode",
                !before, SettingsStore.INSTANCE.getDarkModeState());
        // Restore for other tests (same JVM): flip back via the store.
        SettingsStore.INSTANCE.setDarkModeState(before);
        AppState.INSTANCE.setDarkMode(before);
    }

    // ---- Locations --------------------------------------------------------

    @Test
    public void locations_tabsSearchExpandCollapseAndSelectServer() {
        MainActivity a = launchMain();
        seedConfigs(a);
        BottomNavigationView nav = a.findViewById(R.id.bottom_nav);
        nav.setSelectedItemId(R.id.bottom_locations);
        idle();

        ConfigAdapter adapter = adapter(a);
        int recommendedCount = adapter.getItemCount();
        assertTrue("recommended rows built (headers + servers), count=" + recommendedCount,
                recommendedCount >= 5);

        // Tab switch: Recommended -> All -> Recommended.
        clickTab(a.findViewById(R.id.tab_all), "tab_all");
        int allCount = adapter.getItemCount();
        assertTrue("all-tab rows built, count=" + allCount, allCount >= 5);
        clickTab(a.findViewById(R.id.tab_recommended), "tab_recommended");
        assertEquals("back to recommended rows", recommendedCount, adapter.getItemCount());
        clickTab(a.findViewById(R.id.tab_all), "tab_all again");

        // Expand/collapse a country group in the All tab.
        ArrayList<ConfigAdapter.Holder> holders = bindAll(a, adapter);
        ConfigAdapter.CountryHolder country = null;
        for (ConfigAdapter.Holder h : holders) {
            if (h instanceof ConfigAdapter.CountryHolder) {
                country = (ConfigAdapter.CountryHolder) h;
                break;
            }
        }
        assertNotNull("a country header row exists in All tab", country);
        int expandedCount = adapter.getItemCount();
        click(country.getBodyLayout(), "country header (collapse)");
        int collapsedCount = adapter.getItemCount();
        assertTrue("collapse hides group servers: " + expandedCount + " -> " + collapsedCount,
                collapsedCount < expandedCount);
        // Rebind (rows changed) and expand again.
        holders = bindAll(a, adapter);
        for (ConfigAdapter.Holder h : holders) {
            if (h instanceof ConfigAdapter.CountryHolder) {
                country = (ConfigAdapter.CountryHolder) h;
                break;
            }
        }
        click(country.getBodyLayout(), "country header (expand)");
        assertEquals("expand restores rows", expandedCount, adapter.getItemCount());

        // Search input: type a matching query (debounced 150 ms).
        EditText search = a.findViewById(R.id.locations_search);
        assertNotNull("locations_search", search);
        search.setText("Frankfurt");
        idleFor(400);
        assertEquals("search narrows to header + 1 server", 2, adapter.getItemCount());

        search.setText("zzzz-no-match");
        idleFor(400);
        assertEquals("no-match search shows a single empty row", 1, adapter.getItemCount());

        search.setText("");
        idleFor(400);
        assertEquals("clearing search restores All rows", expandedCount, adapter.getItemCount());

        // Select a server row: selection state must move to that config.
        holders = bindAll(a, adapter);
        ConfigAdapter.ServerHolder firstServer = null;
        ConfigAdapter.ServerHolder secondServer = null;
        for (ConfigAdapter.Holder h : holders) {
            if (h instanceof ConfigAdapter.ServerHolder) {
                if (firstServer == null) firstServer = (ConfigAdapter.ServerHolder) h;
                else if (secondServer == null) secondServer = (ConfigAdapter.ServerHolder) h;
            }
        }
        assertNotNull("server row exists", firstServer);
        click(firstServer.getBodyLayout(), "server row 1 (select)");
        int selected = AppState.INSTANCE.getSelectedPos();
        assertTrue("selection is a valid config index: " + selected,
                selected >= 0 && selected < AppState.INSTANCE.getConfigs().size());
        assertEquals("selectedConfig matches selectedPos",
                AppState.INSTANCE.getConfigs().get(selected),
                AppState.INSTANCE.getSelectedConfig());
        if (secondServer != null) {
            click(secondServer.getBodyLayout(), "server row 2 (select)");
            assertTrue("selection moves or stays valid",
                    AppState.INSTANCE.getSelectedPos() >= 0);
        }
        System.out.println("QA click-through locations OK, selectedPos="
                + AppState.INSTANCE.getSelectedPos());
    }

    // ---- Secondary screens -------------------------------------------------

    @Test
    public void editTokenScreen_buttonsNoCrash() throws Exception {
        Class<?> cls = Class.forName("com.hamkar.v2plus.ui.EditTokenActivity");
        @SuppressWarnings("unchecked")
        ActivityController<?> c = Robolectric.buildActivity((Class<android.app.Activity>) cls);
        android.app.Activity act = c.create().start().resume().visible().get();
        idle();
        View paste = act.findViewById(R.id.subedit_paste);
        View save = act.findViewById(R.id.subedit_save);
        assertNotNull("paste button", paste);
        assertNotNull("save button", save);
        try {
            paste.performClick();
            idle();
            save.performClick();
            idle();
        } catch (Throwable t) {
            throw new AssertionError("CLICK CRASH on EditToken buttons: " + t, t);
        }
        System.out.println("QA click-through edit-token OK, finishing=" + act.isFinishing());
        c.pause().stop().destroy();
    }

    @Test
    public void logScreen_chipsAndActionsNoCrash() throws Exception {
        Class<?> cls = Class.forName("com.hamkar.v2plus.ui.LogActivity");
        @SuppressWarnings("unchecked")
        ActivityController<?> c = Robolectric.buildActivity((Class<android.app.Activity>) cls);
        android.app.Activity act = c.create().start().resume().visible().get();
        idle();
        int[] ids = {R.id.chip_debug, R.id.chip_info, R.id.chip_warn, R.id.chip_error,
                R.id.chip_all, R.id.log_pause};
        for (int id : ids) {
            View v = act.findViewById(id);
            if (v == null) continue;
            try {
                v.performClick();
                idle();
            } catch (Throwable t) {
                throw new AssertionError("CLICK CRASH on LogActivity id " + id + ": " + t, t);
            }
        }
        EditText search = act.findViewById(R.id.log_search);
        if (search != null) {
            search.setText("vpn");
            idle();
            search.setText("");
            idle();
        }
        System.out.println("QA click-through logs OK");
        c.pause().stop().destroy();
    }
}
