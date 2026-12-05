import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.content.Intent;
import android.view.MenuItem;
import android.view.View;
import com.google.android.material.bottomnavigation.BottomNavigationView;
import com.google.android.material.navigation.NavigationView;
import com.hamkar.v2plus.R;
import com.hamkar.v2plus.core.AppState;
import com.hamkar.v2plus.data.SettingsStore;
import com.hamkar.v2plus.ui.MainActivity;
import java.util.ArrayList;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.shadows.ShadowLooper;

/**
 * Developer Mode gating (Haruto: Logs must not sit in the bottom
 * navigation; it appears only when Developer Mode is enabled).
 *
 * Asserts, against the real MainActivity:
 *  - flag OFF: bottom-nav Logs item, drawer Logs item and the
 *    Locations "Help and logs" shortcut are all hidden, the other
 *    bottom-nav items stay visible, and a (stale) drawer Logs tap
 *    does not open LogActivity;
 *  - flag ON: all three entry points are visible and the drawer
 *    Logs tap opens LogActivity;
 *  - flag turned OFF while MainActivity is paused (the Settings
 *    flow): on resume the Logs items hide again and the activity is
 *    left on a valid panel (Home visible, Logs not checked).
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36)
public class QaDeveloperModeRobolectricTest {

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
        SettingsStore.INSTANCE.setDeveloperMode(false);
    }

    @After
    public void tearDown() {
        SettingsStore.INSTANCE.setDeveloperMode(false);
    }

    private ActivityController<MainActivity> launchMain() {
        ActivityController<MainActivity> c = Robolectric.buildActivity(MainActivity.class);
        c.create().start().resume().visible();
        ShadowLooper.idleMainLooper();
        return c;
    }

    private BottomNavigationView bottomNav(MainActivity a) {
        BottomNavigationView nav = a.findViewById(R.id.bottom_nav);
        assertNotNull("bottom_nav present", nav);
        return nav;
    }

    private NavigationView drawer(MainActivity a) {
        NavigationView nv = a.findViewById(R.id.nav_view);
        assertNotNull("nav_view present", nv);
        return nv;
    }

    @Test
    public void developerModeOff_hidesLogsEverywhere() {
        SettingsStore.INSTANCE.setDeveloperMode(false);
        MainActivity a = launchMain().get();

        BottomNavigationView nav = bottomNav(a);
        MenuItem logs = nav.getMenu().findItem(R.id.bottom_logs);
        assertNotNull("bottom_logs item exists", logs);
        assertFalse("bottom_logs hidden when Developer Mode is off", logs.isVisible());
        assertTrue("bottom_vpn still visible",
                nav.getMenu().findItem(R.id.bottom_vpn).isVisible());
        assertTrue("bottom_locations still visible",
                nav.getMenu().findItem(R.id.bottom_locations).isVisible());
        assertTrue("bottom_ping still visible",
                nav.getMenu().findItem(R.id.bottom_ping).isVisible());
        assertTrue("bottom_profile still visible",
                nav.getMenu().findItem(R.id.bottom_profile).isVisible());

        MenuItem drawerLogs = drawer(a).getMenu().findItem(R.id.nav_logs);
        assertNotNull("nav_logs item exists", drawerLogs);
        assertFalse("nav_logs hidden when Developer Mode is off", drawerLogs.isVisible());

        View help = a.findViewById(R.id.locations_help);
        assertNotNull("locations_help present", help);
        assertEquals("locations_help gone when Developer Mode is off",
                View.GONE, help.getVisibility());
    }

    @Test
    public void developerModeOn_showsLogsEverywhere() {
        SettingsStore.INSTANCE.setDeveloperMode(true);
        MainActivity a = launchMain().get();

        assertTrue("bottom_logs visible when Developer Mode is on",
                bottomNav(a).getMenu().findItem(R.id.bottom_logs).isVisible());
        assertTrue("nav_logs visible when Developer Mode is on",
                drawer(a).getMenu().findItem(R.id.nav_logs).isVisible());
        assertEquals("locations_help visible when Developer Mode is on",
                View.VISIBLE, a.findViewById(R.id.locations_help).getVisibility());
    }

    @Test
    public void drawerLogsTap_isGuardedByDeveloperMode() {
        SettingsStore.INSTANCE.setDeveloperMode(false);
        MainActivity a = launchMain().get();
        MenuItem drawerLogs = drawer(a).getMenu().findItem(R.id.nav_logs);
        assertNotNull(drawerLogs);

        a.onNavigationItemSelected(drawerLogs);
        ShadowLooper.idleMainLooper();
        assertNull("drawer Logs tap must not open LogActivity when off",
                Shadows.shadowOf(a).getNextStartedActivity());

        SettingsStore.INSTANCE.setDeveloperMode(true);
        a.onNavigationItemSelected(drawerLogs);
        ShadowLooper.idleMainLooper();
        Intent started = Shadows.shadowOf(a).getNextStartedActivity();
        assertNotNull("drawer Logs tap opens an activity when on", started);
        assertTrue("drawer Logs tap opens LogActivity when on",
                String.valueOf(started.getComponent()).contains("LogActivity"));
    }

    @Test
    public void turningOffWhilePaused_hidesLogsAndLandsOnHome() {
        SettingsStore.INSTANCE.setDeveloperMode(true);
        ActivityController<MainActivity> c = launchMain();
        MainActivity a = c.get();
        assertTrue(bottomNav(a).getMenu().findItem(R.id.bottom_logs).isVisible());

        // Flip the flag the way Settings does, while MainActivity is
        // paused underneath, then come back to it.
        c.pause();
        ShadowLooper.idleMainLooper();
        SettingsStore.INSTANCE.setDeveloperMode(false);
        c.resume().visible();
        ShadowLooper.idleMainLooper();

        assertFalse("bottom_logs hidden after Developer Mode turned off",
                bottomNav(a).getMenu().findItem(R.id.bottom_logs).isVisible());
        assertFalse("nav_logs hidden after Developer Mode turned off",
                drawer(a).getMenu().findItem(R.id.nav_logs).isVisible());
        assertTrue("checked bottom item is not the hidden Logs item",
                bottomNav(a).getSelectedItemId() != R.id.bottom_logs);
        assertEquals("home panel is the visible fallback",
                View.VISIBLE, a.findViewById(R.id.home_panel).getVisibility());
    }
}
