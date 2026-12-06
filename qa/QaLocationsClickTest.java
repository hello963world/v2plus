import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import android.view.View;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import com.google.android.material.bottomnavigation.BottomNavigationView;
import com.hamkar.v2plus.R;
import com.hamkar.v2plus.core.AppState;
import com.hamkar.v2plus.data.RecentLocations;
import com.hamkar.v2plus.data.SettingsStore;
import com.hamkar.v2plus.types.ServerConfig;
import com.hamkar.v2plus.ui.ConfigAdapter;
import com.hamkar.v2plus.ui.LocationsLogic;
import com.hamkar.v2plus.ui.MainActivity;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowLooper;

/**
 * Click-crash hunt, Locations edition (v1.2.7): exercises the real
 * ConfigAdapter interactions through an attached, laid-out
 * RecyclerView (holders created unattached report NO_POSITION, so
 * clicks must go through the real dispatch path) — search queries,
 * Recommended/All tab switches, country expand/collapse, server
 * selection on rows duplicated across sections, the Auto Connect
 * row, recent rows, ping payloads, empty states, and the bottom-nav
 * entry into Locations.
 *
 * Regression covered: MainActivity.showPanel() assigned
 * BottomNavigationView.selectedItemId, which synchronously
 * re-invokes the item-selected listener, whose branches call
 * showPanel() again — infinite recursion / StackOverflowError on
 * every Locations tab tap and on the Selected Location card.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36)
public class QaLocationsClickTest {

    private MainActivity launchMain() {
        ActivityController<MainActivity> c = Robolectric.buildActivity(MainActivity.class);
        MainActivity a = c.create().start().resume().visible().get();
        ShadowLooper.idleMainLooper();
        return a;
    }

    private List<ServerConfig> configs() {
        List<ServerConfig> list = new ArrayList<>();
        list.add(cfg("Auto Connect", 0));
        list.add(cfg("\uD83C\uDDE9\uD83C\uDDEA DE Frankfurt", 40));
        list.add(cfg("\uD83C\uDDE9\uD83C\uDDEA DE Berlin", 90));
        list.add(cfg("\uD83C\uDDFA\uD83C\uDDF8 US New York", 50));
        list.add(cfg("\uD83C\uDDEC\uD83C\uDDE7 GB London", 60));
        list.add(cfg("Mystery", -1));
        list.add(cfg("\uD83C\uDDEB\uD83C\uDDEE FI Helsinki", 0));
        return list;
    }

    private ServerConfig cfg(String name, long ping) {
        ServerConfig c = new ServerConfig(name, "{}-" + name);
        c.setPingVal(ping);
        return c;
    }

    private void installConfigs(List<ServerConfig> configs) {
        AppState.INSTANCE.setConfigs(new ArrayList<>(configs));
    }

    private RecyclerView attach(MainActivity a, ConfigAdapter adapter) {
        RecyclerView rv = new RecyclerView(a);
        rv.setLayoutManager(new LinearLayoutManager(a));
        rv.setAdapter(adapter);
        layout(rv);
        return rv;
    }

    private void layout(RecyclerView rv) {
        int spec = View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY);
        rv.measure(spec, View.MeasureSpec.makeMeasureSpec(2400, View.MeasureSpec.EXACTLY));
        rv.layout(0, 0, 1080, 2400);
        ShadowLooper.idleMainLooper();
    }

    /**
     * Scroll to [pos], lay out, and click the row's clickable body.
     * Returns false when the row has no clickable body (header/empty).
     */
    private boolean clickPosition(RecyclerView rv, ConfigAdapter adapter, int pos) {
        ((LinearLayoutManager) rv.getLayoutManager()).scrollToPosition(pos);
        layout(rv);
        RecyclerView.ViewHolder holder = rv.findViewHolderForAdapterPosition(pos);
        if (holder == null) return false;
        View body = holder.itemView.findViewById(R.id.config_body);
        if (body == null) {
            body = holder.itemView.findViewById(R.id.location_country_body);
        }
        if (body == null || !body.hasOnClickListeners()) return false;
        body.performClick();
        ShadowLooper.idleMainLooper();
        layout(rv);
        return true;
    }

    @Test
    public void locations_recommended_clickEveryRow_noCrash() {
        MainActivity a = launchMain();
        AppState.INSTANCE.setDarkMode(false);
        List<ServerConfig> configs = configs();
        installConfigs(configs);
        List<String> recent = Arrays.asList(
                RecentLocations.INSTANCE.keyFor(configs.get(3)),
                RecentLocations.INSTANCE.keyFor(configs.get(1)));
        ConfigAdapter adapter = new ConfigAdapter(configs, true, a);
        adapter.setLocationsPresentation(
                LocationsLogic.Tab.RECOMMENDED, "", recent);
        RecyclerView rv = attach(a, adapter);
        int clicks = 0;
        // Row count can grow when a country group is expanded by a
        // click; cap the walk so the loop always terminates.
        for (int pos = 0; pos < adapter.getItemCount() && pos < 40; pos++) {
            if (clickPosition(rv, adapter, pos)) clicks++;
        }
        assertTrue("expected clickable rows, got " + clicks, clicks >= 5);
        System.out.println("QA locations recommended clicks OK, rows="
                + adapter.getItemCount());
    }

    @Test
    public void locations_duplicateRowClick_selectsSameConfig() {
        MainActivity a = launchMain();
        AppState.INSTANCE.setDarkMode(false);
        List<ServerConfig> configs = configs();
        installConfigs(configs);
        // US New York (index 3) appears in Fastest and Recent.
        List<String> recent = Collections.singletonList(
                RecentLocations.INSTANCE.keyFor(configs.get(3)));
        ConfigAdapter adapter = new ConfigAdapter(configs, true, a);
        adapter.setLocationsPresentation(
                LocationsLogic.Tab.RECOMMENDED, "", recent);
        RecyclerView rv = attach(a, adapter);
        Set<Integer> selectedAfterClicks = new HashSet<>();
        int rowsSelecting3 = 0;
        for (int pos = 0; pos < adapter.getItemCount() && pos < 40; pos++) {
            int type = adapter.getItemViewType(pos);
            if (type != ConfigAdapter.VIEW_SERVER) continue;
            AppState.INSTANCE.setSelectedPos(-1);
            if (clickPosition(rv, adapter, pos)) {
                selectedAfterClicks.add(AppState.INSTANCE.getSelectedPos());
                if (AppState.INSTANCE.getSelectedPos() == 3) rowsSelecting3++;
            }
        }
        assertTrue("index 3 must be selectable from >=2 section rows, saw "
                + rowsSelecting3, rowsSelecting3 >= 2);
        assertTrue("no click may select an out-of-range index: "
                + selectedAfterClicks,
                selectedAfterClicks.stream().allMatch(i -> i >= 0 && i < configs.size()));
    }

    /**
     * Regression (beta.3 device report): the user browsed
     * Locations WHILE CONNECTED, tapped the "SE - Private" row
     * (the action log shows the tap landing on config_body), and
     * the selection never changed. Cause: onVpnConnected applies
     * setListClickable(false), and the adapter's row listener
     * returned early on !clickable — every Locations tap in the
     * connected state (the normal server-switching state) was
     * silently swallowed. Selection must apply in every state,
     * be persisted, and be movable by a second tap.
     */
    @Test
    public void locations_rowTapWhileListLocked_stillSelects() {
        MainActivity a = launchMain();
        AppState.INSTANCE.setDarkMode(false);
        List<ServerConfig> configs = configs();
        installConfigs(configs);
        // clickable=false is exactly the state onVpnConnected /
        // ping-all put the list into.
        ConfigAdapter adapter = new ConfigAdapter(configs, false, a);
        adapter.setLocationsPresentation(
                LocationsLogic.Tab.ALL, "", Collections.emptyList());
        RecyclerView rv = attach(a, adapter);
        Set<Integer> selectedByTaps = new HashSet<>();
        boolean persistedThree = false;
        for (int pos = 0; pos < adapter.getItemCount() && pos < 40; pos++) {
            if (adapter.getItemViewType(pos) != ConfigAdapter.VIEW_SERVER) continue;
            AppState.INSTANCE.setSelectedPos(-1);
            if (clickPosition(rv, adapter, pos)) {
                int selected = AppState.INSTANCE.getSelectedPos();
                assertTrue("tap on a server row while the list is locked "
                        + "must select a config, got " + selected, selected >= 0);
                selectedByTaps.add(selected);
                if (selected == 3) {
                    // Selection is the persisted connect target,
                    // not just adapter paint.
                    assertEquals(configs.get(3), AppState.INSTANCE.getSelectedConfig());
                    assertEquals(3, SettingsStore.INSTANCE.getSelectedPos());
                    persistedThree = true;
                }
            }
        }
        assertTrue("index 3 must be selectable while locked", persistedThree);
        assertTrue("selection must move between rows while locked, saw "
                + selectedByTaps, selectedByTaps.size() >= 4);
    }

    @Test
    public void locations_countryToggle_expandCollapse() {
        MainActivity a = launchMain();
        AppState.INSTANCE.setDarkMode(false);
        List<ServerConfig> configs = configs();
        installConfigs(configs);
        ConfigAdapter adapter = new ConfigAdapter(configs, true, a);
        adapter.setLocationsPresentation(
                LocationsLogic.Tab.RECOMMENDED, "", Collections.emptyList());
        RecyclerView rv = attach(a, adapter);
        int collapsedCount = adapter.getItemCount();
        int firstCountry = firstCountryPosition(adapter);
        assertTrue("a country header must exist", firstCountry >= 0);
        clickPosition(rv, adapter, firstCountry);
        assertTrue("expanding a country must add rows: " + collapsedCount
                        + " -> " + adapter.getItemCount(),
                adapter.getItemCount() > collapsedCount);
        clickPosition(rv, adapter, firstCountry);
        assertEquals("collapsing must restore the row count",
                collapsedCount, adapter.getItemCount());
        // All tab: groups start expanded; the same tap collapses.
        adapter.setLocationsPresentation(
                LocationsLogic.Tab.ALL, "", Collections.emptyList());
        layout(rv);
        int allCount = adapter.getItemCount();
        int firstCountryAll = firstCountryPosition(adapter);
        clickPosition(rv, adapter, firstCountryAll);
        assertTrue("All tab collapse must remove rows",
                adapter.getItemCount() < allCount);
    }

    private int firstCountryPosition(ConfigAdapter adapter) {
        for (int pos = 0; pos < adapter.getItemCount(); pos++) {
            if (adapter.getItemViewType(pos) == ConfigAdapter.VIEW_COUNTRY) {
                return pos;
            }
        }
        return -1;
    }

    @Test
    public void locations_search_clickMatchAndEmptyState() {
        MainActivity a = launchMain();
        AppState.INSTANCE.setDarkMode(false);
        List<ServerConfig> configs = configs();
        installConfigs(configs);
        ConfigAdapter adapter = new ConfigAdapter(configs, true, a);
        RecyclerView rv = attach(a, adapter);
        // Search "Frankfurt": header + one match; clicking selects 1.
        adapter.setLocationsPresentation(
                LocationsLogic.Tab.RECOMMENDED, "Frankfurt", Collections.emptyList());
        layout(rv);
        assertEquals(2, adapter.getItemCount());
        AppState.INSTANCE.setSelectedPos(-1);
        clickPosition(rv, adapter, 1);
        assertEquals(1, AppState.INSTANCE.getSelectedPos());
        // Search with no match: single Empty row, nothing clickable.
        adapter.setLocationsPresentation(
                LocationsLogic.Tab.RECOMMENDED, "zzzz", Collections.emptyList());
        layout(rv);
        assertEquals(1, adapter.getItemCount());
        assertEquals(ConfigAdapter.VIEW_EMPTY, adapter.getItemViewType(0));
        clickPosition(rv, adapter, 0);
        // Empty config list entirely: no crash binding/clicking.
        ConfigAdapter empty = new ConfigAdapter(new ArrayList<>(), true, a);
        empty.setLocationsPresentation(
                LocationsLogic.Tab.RECOMMENDED, "", Collections.emptyList());
        RecyclerView rv2 = attach(a, empty);
        for (int pos = 0; pos < empty.getItemCount(); pos++) {
            clickPosition(rv2, empty, pos);
        }
    }

    @Test
    public void locations_tabSwitchAndQueryWhileAttached() {
        MainActivity a = launchMain();
        AppState.INSTANCE.setDarkMode(false);
        List<ServerConfig> configs = configs();
        installConfigs(configs);
        ConfigAdapter adapter = new ConfigAdapter(configs, true, a);
        adapter.setLocationsPresentation(
                LocationsLogic.Tab.RECOMMENDED, "", Collections.emptyList());
        RecyclerView rv = attach(a, adapter);
        adapter.refreshLocations(configs, true,
                LocationsLogic.Tab.ALL, "", Collections.emptyList());
        layout(rv);
        adapter.refreshLocations(configs, true,
                LocationsLogic.Tab.ALL, "Berlin", Collections.emptyList());
        layout(rv);
        // Ping payload notify for an index shown in several sections.
        adapter.notifyConfigIndex(1, ConfigAdapter.PAYLOAD_PING);
        adapter.notifyConfigIndex(3, ConfigAdapter.PAYLOAD_SELECTION);
        ShadowLooper.idleMainLooper();
        layout(rv);
    }

    @Test
    public void locations_pingPayloadBind_noCrash() {
        MainActivity a = launchMain();
        AppState.INSTANCE.setDarkMode(true);
        List<ServerConfig> configs = configs();
        installConfigs(configs);
        ConfigAdapter adapter = new ConfigAdapter(configs, true, a);
        adapter.setLocationsPresentation(
                LocationsLogic.Tab.ALL, "", Collections.emptyList());
        RecyclerView rv = attach(a, adapter);
        for (int pos = 0; pos < adapter.getItemCount() && pos < 40; pos++) {
            ((LinearLayoutManager) rv.getLayoutManager()).scrollToPosition(pos);
            layout(rv);
            RecyclerView.ViewHolder holder = rv.findViewHolderForAdapterPosition(pos);
            if (holder == null) continue;
            if (!(holder instanceof ConfigAdapter.ServerHolder)) continue;
            try {
                adapter.onBindViewHolder((ConfigAdapter.Holder) holder, pos,
                        new ArrayList<>(Collections.singletonList(
                                (Object) ConfigAdapter.PAYLOAD_PING)));
                adapter.onBindViewHolder((ConfigAdapter.Holder) holder, pos,
                        new ArrayList<>(Collections.singletonList(
                                (Object) ConfigAdapter.PAYLOAD_SELECTION)));
            } catch (Throwable t) {
                fail("payload bind crashed at row " + pos + ": " + t);
            }
        }
    }

    /**
     * Regression: tapping the Locations bottom-nav item (and the
     * Selected Location card, which calls the same showPanel path)
     * recursed through BottomNavigationView.setSelectedItemId until
     * StackOverflowError.
     */
    @Test
    public void locations_bottomNavEntry_noStackOverflow() {
        MainActivity a = launchMain();
        BottomNavigationView nav = a.findViewById(R.id.bottom_nav);
        assertNotNull("bottom_nav must exist", nav);
        try {
            nav.getMenu().performIdentifierAction(R.id.bottom_locations, 0);
            ShadowLooper.idleMainLooper();
            assertEquals(R.id.bottom_locations, nav.getSelectedItemId());
            View card = a.findViewById(R.id.selected_location_card);
            if (card != null) {
                card.performClick();
                ShadowLooper.idleMainLooper();
            }
            nav.getMenu().performIdentifierAction(R.id.bottom_vpn, 0);
            ShadowLooper.idleMainLooper();
            assertEquals(R.id.bottom_vpn, nav.getSelectedItemId());
            nav.getMenu().performIdentifierAction(R.id.bottom_locations, 0);
            ShadowLooper.idleMainLooper();
            assertEquals(R.id.bottom_locations, nav.getSelectedItemId());
        } catch (StackOverflowError e) {
            fail("bottom-nav panel switch recursed: " + e);
        }
    }
}
