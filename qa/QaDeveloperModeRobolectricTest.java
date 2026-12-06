import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.content.Intent;
import android.view.MenuItem;
import android.view.View;
import com.google.android.material.bottomnavigation.BottomNavigationView;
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
 *  - flag OFF: the bottom-nav Logs item is hidden, the other
 *    bottom-nav items stay visible (the drawer and the Locations
 *    "Help and logs" shortcut that used to share this gate are
 *    deleted with the beta.5 header rework);
 *  - flag ON: the bottom-nav Logs item is visible;
 *  - flag turned OFF while MainActivity is paused (the Settings
 *    flow): on resume the Logs item hides again and the activity is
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

    }

    @Test
    public void developerModeOn_showsLogsEverywhere() {
        SettingsStore.INSTANCE.setDeveloperMode(true);
        MainActivity a = launchMain().get();

        assertTrue("bottom_logs visible when Developer Mode is on",
                bottomNav(a).getMenu().findItem(R.id.bottom_logs).isVisible());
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
        assertTrue("checked bottom item is not the hidden Logs item",
                bottomNav(a).getSelectedItemId() != R.id.bottom_logs);
        assertEquals("home panel is the visible fallback",
                View.VISIBLE, a.findViewById(R.id.home_panel).getVisibility());
    }
}
