import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.assertFalse;

import androidx.appcompat.app.AlertDialog;
import androidx.preference.Preference;
import com.hamkar.v2plus.MainApplication;
import com.hamkar.v2plus.R;
import com.hamkar.v2plus.core.AppState;
import com.hamkar.v2plus.data.SettingsStore;
import com.hamkar.v2plus.types.ServerConfig;
import com.hamkar.v2plus.ui.SettingsActivity;
import java.util.ArrayList;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.shadows.ShadowDialog;
import org.robolectric.shadows.ShadowLooper;

/**
 * Drawer-absorption suite (beta.5): the navigation drawer is being
 * deleted; every destination it had must be reachable from Settings.
 * This suite pins the migrated rows on the real Settings screen:
 * the Subscription section carries the drawer's info group (traffic
 * + expiry on subscriptionInfo, the token, the selected server)
 * with live store values, Remove subscription performs the exact
 * drawer removal semantics, the About section ends with an Exit row,
 * and the pre-existing rows the drawer also pointed at (per-app
 * tunneling, dev-gated Logs, software update, version) are present.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36)
public class QaSettingsAbsorbRobolectricTest {

    private static final String TOKEN = "0123456789abcdef0123456789abcdef";

    @Before
    public void seedSubscription() {
        ArrayList<ServerConfig> configs = new ArrayList<>();
        configs.add(new ServerConfig(MainApplication.AUTO_CONNECT_NAME, "[]"));
        ServerConfig se = new ServerConfig("SE - Private", "[]");
        configs.add(se);
        SettingsStore.INSTANCE.setSubToken(TOKEN);
        SettingsStore.INSTANCE.setTraffic("113.93 GB");
        SettingsStore.INSTANCE.setEndDate("9999/09/09");
        SettingsStore.INSTANCE.setConfigs(configs);
        SettingsStore.INSTANCE.setSelectedPos(1);
        SettingsStore.INSTANCE.setDeveloperMode(false);
        SettingsStore.INSTANCE.setDarkModeState(false);
        AppState.INSTANCE.setSubToken(TOKEN);
        AppState.INSTANCE.setTraffic("113.93 GB");
        AppState.INSTANCE.setEndDate("9999/09/09");
        AppState.INSTANCE.setConfigs(configs);
        AppState.INSTANCE.setSelectedPos(1);
        AppState.INSTANCE.setSelectedConfig(se);
        AppState.INSTANCE.setDarkMode(false);
        AppState.INSTANCE.setConnected(false);
        AppState.INSTANCE.setConnecting(false);
    }

    private void idle() {
        ShadowLooper.idleMainLooper();
    }

    private SettingsActivity.SettingsFragment fragment(SettingsActivity a) {
        return (SettingsActivity.SettingsFragment)
            a.getSupportFragmentManager().findFragmentById(R.id.fragment_settings);
    }

    private SettingsActivity launch() {
        ActivityController<SettingsActivity> c =
            Robolectric.buildActivity(SettingsActivity.class);
        SettingsActivity a = c.setup().get();
        idle();
        return a;
    }

    private Preference pref(SettingsActivity a, String key) {
        return fragment(a).findPreference(key);
    }

    @Test
    public void migratedRowsExist_light() {
        SettingsActivity a = launch();
        assertNotNull("selectedServer", pref(a, "selectedServer"));
        assertNotNull("subscriptionToken", pref(a, "subscriptionToken"));
        assertNotNull("removeSubscription", pref(a, "removeSubscription"));
        assertNotNull("exitApp", pref(a, "exitApp"));
        // Rows the drawer also pointed at, already in Settings.
        assertNotNull("perAppTunneling", pref(a, "perAppTunneling"));
        assertNotNull("viewLogs", pref(a, "viewLogs"));
        assertNotNull("softwareUpdate", pref(a, "softwareUpdate"));
        assertNotNull("appVersion", pref(a, "appVersion"));
        assertEquals("Exit", String.valueOf(pref(a, "exitApp").getTitle()));
    }

    @Test
    public void migratedRowsExist_dark() {
        SettingsStore.INSTANCE.setDarkModeState(true);
        AppState.INSTANCE.setDarkMode(true);
        SettingsActivity a = launch();
        assertNotNull("selectedServer (dark)", pref(a, "selectedServer"));
        assertNotNull("subscriptionToken (dark)", pref(a, "subscriptionToken"));
        assertNotNull("removeSubscription (dark)", pref(a, "removeSubscription"));
        assertNotNull("exitApp (dark)", pref(a, "exitApp"));
    }

    @Test
    public void subscriptionRowsShowLiveValues() {
        SettingsActivity a = launch();
        assertEquals(
            "Traffic: 113.93 GB · Expires: 9999/09/09",
            String.valueOf(pref(a, "subscriptionInfo").getSummary()));
        assertEquals(
            TOKEN, String.valueOf(pref(a, "subscriptionToken").getSummary()));
        assertEquals(
            "SE - Private", String.valueOf(pref(a, "selectedServer").getSummary()));
    }

    @Test
    public void logsRowFollowsDeveloperMode() {
        SettingsActivity off = launch();
        assertFalse(
            "Logs hidden while Developer Mode is off",
            pref(off, "viewLogs").isVisible());

        SettingsStore.INSTANCE.setDeveloperMode(true);
        SettingsActivity on = launch();
        assertTrue(
            "Logs visible once Developer Mode is on",
            pref(on, "viewLogs").isVisible());
    }

    @Test
    public void removeSubscriptionClearsEverything() {
        SettingsActivity a = launch();
        pref(a, "removeSubscription").performClick();
        idle();
        AlertDialog dialog = (AlertDialog) ShadowDialog.getLatestDialog();
        assertNotNull("removal asks for confirmation first", dialog);
        assertTrue(dialog.isShowing());
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        idle();

        String token = SettingsStore.INSTANCE.getSubToken();
        assertTrue("token removed", token == null || token.isEmpty());
        ArrayList<ServerConfig> configs = SettingsStore.INSTANCE.getConfigs();
        assertNotNull(configs);
        assertEquals("config list reset to the Auto Connect entry",
            1, configs.size());
        assertEquals(MainApplication.AUTO_CONNECT_NAME, configs.get(0).getName());
        assertEquals("-", SettingsStore.INSTANCE.getTraffic());
        assertEquals("-", SettingsStore.INSTANCE.getEndDate());
        // The section's info rows refresh to the empty state.
        assertEquals("No subscription added",
            String.valueOf(pref(a, "subscriptionInfo").getSummary()));
        assertEquals("Not set",
            String.valueOf(pref(a, "subscriptionToken").getSummary()));
        assertEquals("—",
            String.valueOf(pref(a, "selectedServer").getSummary()));
    }

    @Test
    public void removeSubscriptionCancelKeepsEverything() {
        SettingsActivity a = launch();
        pref(a, "removeSubscription").performClick();
        idle();
        AlertDialog dialog = (AlertDialog) ShadowDialog.getLatestDialog();
        assertNotNull(dialog);
        dialog.getButton(AlertDialog.BUTTON_NEGATIVE).performClick();
        idle();
        assertEquals(TOKEN, SettingsStore.INSTANCE.getSubToken());
        assertEquals(2, SettingsStore.INSTANCE.getConfigs().size());
    }

    @Test
    public void exitRowFinishesTheTask() {
        ActivityController<SettingsActivity> c =
            Robolectric.buildActivity(SettingsActivity.class);
        SettingsActivity a = c.setup().get();
        idle();
        pref(a, "exitApp").performClick();
        idle();
        assertTrue("Exit finishes the task (finishAffinity)",
            a.isFinishing());
    }
}
