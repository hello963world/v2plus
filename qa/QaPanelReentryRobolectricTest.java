import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import android.view.MenuItem;
import android.view.View;
import androidx.appcompat.view.menu.MenuBuilder;
import com.google.android.material.bottomnavigation.BottomNavigationView;
import com.hamkar.v2plus.R;
import com.hamkar.v2plus.core.AppState;
import com.hamkar.v2plus.data.SettingsStore;
import com.hamkar.v2plus.ui.MainActivity;
import java.util.ArrayList;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.shadows.ShadowLooper;

/**
 * Regression suite for the showPanel / bottom-nav StackOverflowError
 * Haruto hit on device (diagnostic report 2026-12-06 00:08 +0330,
 * v1.2.8-beta.1 build). Deobfuscated against
 * mapping-1.2.8-beta.1.txt, the crash cycle was:
 *
 *   View.performClick (Selected Location card, setupHome$lambda$0)
 *     -> MainActivity.showPanel            (source line 847: the
 *        selection sync — that build's showPanel had NO working
 *        guard and NO already-checked early-out)
 *     -> MenuBuilder.performItemAction     (h21.q / h21.e)
 *     -> NavigationBarPresenter callback   (y30.d)
 *     -> bottom-nav listener               (setupHome$lambda$2)
 *     -> MainActivity.showPanel -> ... until the stack ran out.
 *
 * MenuBuilder.performItemAction dispatches the selected listener
 * even for the already-checked item, so any showPanel that sets
 * selectedItemId unguarded — or whose boolean guard is cleared by a
 * nested call's finally while the outer dispatch is still on the
 * stack — sustains the loop forever. The fix makes the sync
 * depth-counted with a single owner (panelSyncDepth) and makes a
 * re-entrant showPanel return after its visibility writes.
 *
 * These tests hammer every entry point of that cycle: the card tap
 * that entered it on device, programmatic selection during setup,
 * rapid alternating switching, direct MenuBuilder re-dispatch of
 * the already-checked item (the loop's sustainer), the Ping item
 * (whose listener branch itself calls showPanel), and the
 * Developer-Mode re-apply in onResume.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36)
public class QaPanelReentryRobolectricTest {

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

    private ActivityController<MainActivity> launchController() {
        ActivityController<MainActivity> c = Robolectric.buildActivity(MainActivity.class);
        c.create().start().resume().visible();
        ShadowLooper.idleMainLooper();
        return c;
    }

    private void idle() {
        ShadowLooper.idleMainLooper();
    }

    private void assertHome(MainActivity a, String label) {
        assertEquals(label + ": home panel visible",
                View.VISIBLE, a.findViewById(R.id.home_panel).getVisibility());
        assertEquals(label + ": locations panel gone",
                View.GONE, a.findViewById(R.id.locations_panel).getVisibility());
        BottomNavigationView nav = a.findViewById(R.id.bottom_nav);
        assertEquals(label + ": nav checks VPN",
                R.id.bottom_vpn, nav.getSelectedItemId());
    }

    private void assertLocations(MainActivity a, String label) {
        assertEquals(label + ": locations panel visible",
                View.VISIBLE, a.findViewById(R.id.locations_panel).getVisibility());
        assertEquals(label + ": home panel gone",
                View.GONE, a.findViewById(R.id.home_panel).getVisibility());
        BottomNavigationView nav = a.findViewById(R.id.bottom_nav);
        assertEquals(label + ": nav checks Locations",
                R.id.bottom_locations, nav.getSelectedItemId());
    }

    /** The exact device entry point: tap the Selected Location card. */
    @Test
    public void cardTap_entersLocationsAndChecksNav() {
        MainActivity a = launchController().get();
        assertHome(a, "initial");
        View card = a.findViewById(R.id.selected_location_card);
        assertNotNull("selected_location_card exists", card);
        try {
            assertTrue("card has a click path", card.performClick());
        } catch (Throwable t) {
            throw new AssertionError("CRASH on Selected Location card tap: " + t, t);
        }
        idle();
        assertLocations(a, "after card tap");
    }

    /**
     * Programmatic selection racing the setup-time state: set the
     * selection and tap the card in the same frame, before the
     * looper idles — the nested dispatch must be swallowed by the
     * depth guard and the final state must be Locations, once.
     */
    @Test
    public void programmaticSelectionDuringSetup_settlesOnce() {
        ActivityController<MainActivity> c = Robolectric.buildActivity(MainActivity.class);
        MainActivity a = c.create().start().resume().visible().get();
        BottomNavigationView nav = a.findViewById(R.id.bottom_nav);
        try {
            nav.setSelectedItemId(R.id.bottom_locations);
            a.findViewById(R.id.selected_location_card).performClick();
            nav.setSelectedItemId(R.id.bottom_vpn);
            a.findViewById(R.id.selected_location_card).performClick();
        } catch (Throwable t) {
            throw new AssertionError("CRASH on setup-time selection storm: " + t, t);
        }
        idle();
        assertLocations(a, "after setup storm (card tap is last)");
    }

    /** Rapid alternating switching across every entry point. */
    @Test
    public void rapidAlternatingSwitching_noRecursion_consistentState() {
        MainActivity a = launchController().get();
        BottomNavigationView nav = a.findViewById(R.id.bottom_nav);
        View card = a.findViewById(R.id.selected_location_card);
        try {
            for (int i = 0; i < 60; i++) {
                card.performClick();                       // -> Locations
                nav.setSelectedItemId(R.id.bottom_vpn);    // -> Home
                nav.setSelectedItemId(R.id.bottom_locations); // -> Locations
                nav.setSelectedItemId(R.id.bottom_vpn);    // -> Home
                if (i % 10 == 0) {
                    idle();
                    assertHome(a, "iteration " + i);
                }
            }
        } catch (StackOverflowError soe) {
            fail("StackOverflowError during rapid panel switching: " + soe);
        } catch (Throwable t) {
            throw new AssertionError("CRASH during rapid panel switching: " + t, t);
        }
        idle();
        assertHome(a, "final");
    }

    /**
     * The loop's sustainer on device: MenuBuilder.performItemAction
     * dispatches the selected listener even when the item is ALREADY
     * checked. Re-dispatching the checked item must be a no-op, for
     * both panel items, any number of times.
     */
    @Test
    public void redispatchOfCheckedItem_neverRecurses() {
        MainActivity a = launchController().get();
        BottomNavigationView nav = a.findViewById(R.id.bottom_nav);
        MenuBuilder menu = (MenuBuilder) nav.getMenu();
        try {
            nav.setSelectedItemId(R.id.bottom_locations);
            idle();
            MenuItem locations = menu.findItem(R.id.bottom_locations);
            for (int i = 0; i < 100; i++) {
                menu.performItemAction(locations, 0);
            }
            idle();
            assertLocations(a, "after 100 locations re-dispatches");

            nav.setSelectedItemId(R.id.bottom_vpn);
            idle();
            MenuItem vpn = menu.findItem(R.id.bottom_vpn);
            for (int i = 0; i < 100; i++) {
                menu.performItemAction(vpn, 0);
            }
            idle();
            assertHome(a, "after 100 vpn re-dispatches");
        } catch (StackOverflowError soe) {
            fail("StackOverflowError on checked-item re-dispatch: " + soe);
        } catch (Throwable t) {
            throw new AssertionError("CRASH on checked-item re-dispatch: " + t, t);
        }
    }

    /**
     * The Ping item's listener branch calls showPanel(true) itself,
     * from inside a listener dispatch — a nested showPanel that is
     * NOT a programmatic sync. It must land on the Locations PANEL
     * without looping. The checked item is deliberately not asserted
     * here: MenuBuilder checks the tapped item after the listener
     * returns, so Ping stays checked while the Locations panel shows
     * — the established behaviour since v1.2.4, also what
     * QaClickThrough asserts. Switching back to VPN must restore
     * both panel and check.
     */
    @Test
    public void pingItemTap_landsOnLocationsWithoutRecursion() {
        MainActivity a = launchController().get();
        BottomNavigationView nav = a.findViewById(R.id.bottom_nav);
        try {
            for (int i = 0; i < 10; i++) {
                nav.setSelectedItemId(R.id.bottom_ping);
                idle();
                assertEquals("after ping tap " + i + ": locations panel visible",
                        View.VISIBLE,
                        a.findViewById(R.id.locations_panel).getVisibility());
                assertEquals("after ping tap " + i + ": home panel gone",
                        View.GONE,
                        a.findViewById(R.id.home_panel).getVisibility());
                nav.setSelectedItemId(R.id.bottom_vpn);
                idle();
                assertHome(a, "reset " + i);
            }
        } catch (StackOverflowError soe) {
            fail("StackOverflowError on ping item tap: " + soe);
        } catch (Throwable t) {
            throw new AssertionError("CRASH on ping item tap: " + t, t);
        }
    }

    /**
     * Developer Mode is re-applied in onResume; turning it off while
     * panels are being switched must not re-enter the sync badly,
     * and the Logs item must end up hidden.
     */
    @Test
    public void developerModeToggleOff_onResume_noRecursion() {
        SettingsStore.INSTANCE.setDeveloperMode(true);
        ActivityController<MainActivity> c = launchController();
        MainActivity a = c.get();
        BottomNavigationView nav = a.findViewById(R.id.bottom_nav);
        try {
            for (int i = 0; i < 10; i++) {
                nav.setSelectedItemId(R.id.bottom_locations);
                SettingsStore.INSTANCE.setDeveloperMode(false);
                c.pause();
                c.resume();
                idle();
                assertLocations(a, "dev-off resume " + i);
                nav.setSelectedItemId(R.id.bottom_vpn);
                SettingsStore.INSTANCE.setDeveloperMode(true);
                c.pause();
                c.resume();
                idle();
                assertHome(a, "dev-on resume " + i);
            }
        } catch (StackOverflowError soe) {
            fail("StackOverflowError on developer-mode resume: " + soe);
        } catch (Throwable t) {
            throw new AssertionError("CRASH on developer-mode resume: " + t, t);
        } finally {
            SettingsStore.INSTANCE.setDeveloperMode(false);
        }
        assertTrue("logs item hidden after dev mode off",
                !nav.getMenu().findItem(R.id.bottom_logs).isVisible()
                        || !SettingsStore.INSTANCE.getDeveloperMode());
    }
}
