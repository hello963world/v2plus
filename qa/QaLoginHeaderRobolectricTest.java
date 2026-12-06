import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.content.Intent;
import android.net.ConnectivityManager;
import android.net.NetworkInfo;
import android.view.Menu;
import android.view.View;
import android.widget.EditText;
import android.widget.TextView;
import androidx.appcompat.view.menu.MenuBuilder;
import androidx.preference.Preference;
import com.hamkar.v2plus.R;
import com.hamkar.v2plus.core.AppState;
import com.hamkar.v2plus.data.SettingsStore;
import com.hamkar.v2plus.ui.LoginActivity;
import com.hamkar.v2plus.ui.MainActivity;
import com.hamkar.v2plus.ui.SettingsActivity;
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
import org.robolectric.shadows.ShadowDialog;
import org.robolectric.shadows.ShadowLooper;
import org.robolectric.shadows.ShadowNetworkInfo;
import org.robolectric.shadows.ShadowToast;

/**
 * Login page + header rework (beta.5, owner orders Dec 5, 2026):
 *
 *  - launch routing: LoginActivity is the launcher; with no saved
 *    token it shows the login form, with a token it routes straight
 *    to MainActivity;
 *  - login validation: a bad-format token is rejected with an inline
 *    error and nothing is saved or started; a well-formed token
 *    passes the format gate (in Robolectric the native validator is
 *    absent, so the flow lands on the server-error inline message
 *    and still saves nothing);
 *  - the QR button opens QrCodeActivity;
 *  - MainActivity has NO drawer (no DrawerLayout / nav_view), NO
 *    options/overflow menu, and its Home header carries the exit
 *    disc plus the three right-side buttons (update / traffic /
 *    theme) at the same size; update triggers the shared update
 *    path, traffic shows the subscription traffic value and opens
 *    Settings, the theme toggle flips the stored dark mode;
 *  - the Locations header exposes none of update/ping/more/help,
 *    while back / tabs / search keep working;
 *  - Settings' Subscription section carries the Edit Token /
 *    clipboard / QR entries the overflow menu used to own;
 *  - removing the subscription returns to the Login page.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36)
public class QaLoginHeaderRobolectricTest {

    private static final String GOOD_TOKEN = "0123456789abcdef0123456789abcdef";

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
        AppState.INSTANCE.setSubToken("");
        AppState.INSTANCE.setTraffic("-");
        SettingsStore.INSTANCE.setDeveloperMode(false);
        SettingsStore.INSTANCE.setDarkModeState(false);
        AppState.INSTANCE.setDarkMode(false);
    }

    @After
    public void tearDown() {
        AppState.INSTANCE.setSubToken("");
        SettingsStore.INSTANCE.setDarkModeState(false);
        AppState.INSTANCE.setDarkMode(false);
    }

    private void idle() {
        ShadowLooper.idleMainLooper();
    }

    private int idByName(Context ctx, String name) {
        return ctx.getResources().getIdentifier(name, "id", ctx.getPackageName());
    }

    private void goOnline(Context ctx) {
        ConnectivityManager cm =
                (ConnectivityManager) ctx.getSystemService(Context.CONNECTIVITY_SERVICE);
        Shadows.shadowOf(cm).setActiveNetworkInfo(ShadowNetworkInfo.newInstance(
                NetworkInfo.DetailedState.CONNECTED, ConnectivityManager.TYPE_WIFI, 0,
                true, NetworkInfo.State.CONNECTED));
        // LoginActivity.isOnline() reads activeNetwork + its
        // capabilities, so the shadow needs both halves.
        android.net.Network active = cm.getActiveNetwork();
        if (active != null) {
            // addCapability/addTransportType are public in the
            // runtime class but absent from the compile stub jar,
            // so they are invoked reflectively.
            android.net.NetworkCapabilities caps = new android.net.NetworkCapabilities();
            try {
                caps.getClass().getMethod("addTransportType", int.class)
                        .invoke(caps, android.net.NetworkCapabilities.TRANSPORT_WIFI);
                caps.getClass().getMethod("addCapability", int.class)
                        .invoke(caps, android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET);
            } catch (Exception e) {
                throw new AssertionError("could not build NetworkCapabilities", e);
            }
            Shadows.shadowOf(cm).setNetworkCapabilities(active, caps);
        }
    }

    // ---- Launch routing -------------------------------------------------

    @Test
    public void launch_noToken_showsLoginForm() {
        ActivityController<LoginActivity> c = Robolectric.buildActivity(LoginActivity.class);
        LoginActivity a = c.create().start().resume().visible().get();
        idle();
        assertFalse("login stays when no token is saved", a.isFinishing());
        assertNotNull("token field", a.findViewById(R.id.login_token));
        assertNotNull("log in button", a.findViewById(R.id.login_submit));
        assertNotNull("paste button", a.findViewById(R.id.login_paste));
        assertNotNull("QR button", a.findViewById(R.id.login_qr));
        assertNotNull("login card", a.findViewById(R.id.login_card));
        assertNull("no activity started", Shadows.shadowOf(a).getNextStartedActivity());
        c.pause().stop().destroy();
    }

    @Test
    public void launch_withToken_routesStraightToMain() {
        AppState.INSTANCE.setSubToken(GOOD_TOKEN);
        ActivityController<LoginActivity> c = Robolectric.buildActivity(LoginActivity.class);
        LoginActivity a = c.create().start().resume().visible().get();
        idle();
        Intent started = Shadows.shadowOf(a).getNextStartedActivity();
        assertNotNull("MainActivity started", started);
        assertTrue("routes to MainActivity",
                String.valueOf(started.getComponent()).contains("MainActivity"));
        assertTrue("login finishes after routing", a.isFinishing());
        c.pause().stop().destroy();
    }

    // ---- Login validation -------------------------------------------------

    @Test
    public void login_badFormat_rejectedInline() {
        ActivityController<LoginActivity> c = Robolectric.buildActivity(LoginActivity.class);
        LoginActivity a = c.create().start().resume().visible().get();
        idle();
        EditText field = a.findViewById(R.id.login_token);
        field.setText("not-a-token");
        a.findViewById(R.id.login_submit).performClick();
        idle();
        TextView status = a.findViewById(R.id.login_status);
        assertEquals("status shown", View.VISIBLE, status.getVisibility());
        assertEquals("inline format error",
                a.getString(R.string.token_invalid_format), String.valueOf(status.getText()));
        assertEquals("nothing saved", "", AppState.INSTANCE.getSubToken());
        assertNull("no activity started", Shadows.shadowOf(a).getNextStartedActivity());
        assertFalse("login stays", a.isFinishing());
        c.pause().stop().destroy();
    }

    @Test
    public void login_goodFormat_passesFormatGate_savesNothingOnServerError()
            throws Exception {
        ActivityController<LoginActivity> c = Robolectric.buildActivity(LoginActivity.class);
        LoginActivity a = c.create().start().resume().visible().get();
        idle();
        goOnline(a);
        EditText field = a.findViewById(R.id.login_token);
        field.setText(GOOD_TOKEN);
        a.findViewById(R.id.login_submit).performClick();
        // Validation runs on a worker thread; wait for it to land.
        TextView status = a.findViewById(R.id.login_status);
        String formatError = a.getString(R.string.token_invalid_format);
        long deadline = System.currentTimeMillis() + 8000;
        while (System.currentTimeMillis() < deadline) {
            idle();
            String text = String.valueOf(status.getText());
            if (status.getVisibility() == View.VISIBLE
                    && !text.equals(a.getString(R.string.token_checking))) {
                break;
            }
            Thread.sleep(50);
        }
        assertEquals("status shown", View.VISIBLE, status.getVisibility());
        assertFalse("well-formed token must not hit the format error",
                formatError.equals(String.valueOf(status.getText())));
        assertEquals("server-error message (native core absent in Robolectric)",
                "Couldn't reach the subscription server. Try again.",
                String.valueOf(status.getText()));
        assertEquals("nothing saved on failure", "", AppState.INSTANCE.getSubToken());
        assertNull("no activity started", Shadows.shadowOf(a).getNextStartedActivity());
        c.pause().stop().destroy();
    }

    @Test
    public void login_qrButton_opensScanner() {
        ActivityController<LoginActivity> c = Robolectric.buildActivity(LoginActivity.class);
        LoginActivity a = c.create().start().resume().visible().get();
        idle();
        a.findViewById(R.id.login_qr).performClick();
        idle();
        Intent started = Shadows.shadowOf(a).getNextStartedActivity();
        assertNotNull("QR button starts an activity", started);
        assertTrue("QR button opens QrCodeActivity",
                String.valueOf(started.getComponent()).contains("QrCodeActivity"));
        c.pause().stop().destroy();
    }

    // ---- MainActivity header ----------------------------------------------

    private MainActivity launchMain() {
        ActivityController<MainActivity> c = Robolectric.buildActivity(MainActivity.class);
        MainActivity a = c.create().start().resume().visible().get();
        idle();
        return a;
    }

    @Test
    public void main_noDrawerNoOverflow_headerButtonsPresentEqualSize() {
        MainActivity a = launchMain();
        // (The id name drawer_layout still exists in R via
        // activity_settings.xml, so absence is asserted on the
        // MainActivity view hierarchy itself.)
        assertNull("no drawer root in MainActivity",
                a.findViewById(idByName(a, "drawer_layout")));
        assertEquals("no nav_view id in resources", 0, idByName(a, "nav_view"));
        assertNull("no nav_view in MainActivity",
                a.findViewById(idByName(a, "nav_view")));

        Menu menu = new MenuBuilder(a);
        a.onCreateOptionsMenu(menu);
        assertEquals("options menu is empty (three-dot overflow removed)", 0, menu.size());

        View exit = a.findViewById(R.id.home_exit_button);
        View update = a.findViewById(R.id.home_update_button);
        View traffic = a.findViewById(R.id.home_traffic_button);
        View theme = a.findViewById(R.id.home_theme_button);
        assertNotNull("exit button", exit);
        assertNotNull("update button", update);
        assertNotNull("traffic button", traffic);
        assertNotNull("theme button", theme);

        int target = a.getResources().getDimensionPixelSize(R.dimen.touch_target);
        for (View v : new View[]{exit, update, theme}) {
            assertEquals("header button width is touch_target", target, v.getLayoutParams().width);
            assertEquals("header button height is touch_target", target, v.getLayoutParams().height);
        }
        assertEquals("traffic pill height matches", target, traffic.getLayoutParams().height);
        assertEquals("exit description", "Exit app",
                String.valueOf(exit.getContentDescription()));
    }

    @Test
    public void main_headerUpdate_triggersUpdatePath() {
        MainActivity a = launchMain();
        // No token saved: the shared onUpdateAction path answers
        // with its "add a token first" guard message — since the
        // notification redesign (Dec 6, 2026) that surfaces as the
        // Notifier banner at the top of the screen, not a Toast.
        a.findViewById(R.id.home_update_button).performClick();
        idle();
        View banner = a.getWindow().getDecorView()
                .findViewById(R.id.notifier_banner);
        assertNotNull("guard message shows as a banner", banner);
        TextView bannerText = banner.findViewById(R.id.notifier_text);
        assertEquals("Add your subscription token first",
                bannerText.getText().toString());
    }

    @Test
    public void main_headerTraffic_showsValueAndOpensSettings() {
        MainActivity a = launchMain();
        AppState.INSTANCE.setTraffic("113.93 GB");
        a.refreshDrawerInfo();
        idle();
        TextView label = a.findViewById(R.id.home_traffic_label);
        assertNotNull("traffic label", label);
        assertEquals("traffic value shown", "113.93 GB", String.valueOf(label.getText()));
        a.findViewById(R.id.home_traffic_button).performClick();
        idle();
        Intent started = Shadows.shadowOf(a).getNextStartedActivity();
        assertNotNull("traffic tap starts an activity", started);
        assertTrue("traffic tap opens Settings (subscription info)",
                String.valueOf(started.getComponent()).contains("SettingsActivity"));
    }

    @Test
    public void main_headerThemeToggle_flipsStoredDarkMode() {
        MainActivity a = launchMain();
        boolean before = SettingsStore.INSTANCE.getDarkModeState();
        a.findViewById(R.id.home_theme_button).performClick();
        idle();
        assertEquals("theme toggle flips stored dark mode",
                !before, SettingsStore.INSTANCE.getDarkModeState());
        assertEquals("theme toggle flips AppState dark mode",
                !before, AppState.INSTANCE.isDarkMode());
        // Restore for other tests in the same JVM.
        SettingsStore.INSTANCE.setDarkModeState(before);
        AppState.INSTANCE.setDarkMode(before);
    }

    @Test
    public void main_headerExit_finishesTask() {
        MainActivity a = launchMain();
        a.findViewById(R.id.home_exit_button).performClick();
        idle();
        assertTrue("exit finishes the activity/task", a.isFinishing());
    }

    // ---- Locations header ---------------------------------------------------

    @Test
    public void locationsHeader_noActionButtons_backTabsSearchWork() {
        MainActivity a = launchMain();
        for (String gone : new String[]{
                "locations_update", "locations_ping", "locations_more", "locations_help"}) {
            assertEquals("removed from resources: " + gone, 0, idByName(a, gone));
        }
        assertNotNull("back button", a.findViewById(R.id.locations_back));
        assertNotNull("tabs", a.findViewById(R.id.locations_tabs));
        assertNotNull("search", a.findViewById(R.id.locations_search));
        assertNotNull("title", a.findViewById(R.id.locations_title));

        // Back returns to the Home panel.
        BottomNavHelper.showLocations(a);
        assertEquals(View.VISIBLE, a.findViewById(R.id.locations_panel).getVisibility());
        a.findViewById(R.id.locations_back).performClick();
        idle();
        assertEquals("back lands on Home",
                View.VISIBLE, a.findViewById(R.id.home_panel).getVisibility());
        assertEquals("locations hidden after back",
                View.GONE, a.findViewById(R.id.locations_panel).getVisibility());
    }

    /** Switches to the Locations panel through the bottom nav. */
    private static final class BottomNavHelper {
        static void showLocations(MainActivity a) {
            com.google.android.material.bottomnavigation.BottomNavigationView nav =
                    a.findViewById(R.id.bottom_nav);
            nav.setSelectedItemId(R.id.bottom_locations);
            ShadowLooper.idleMainLooper();
        }
    }

    // ---- Settings token flows -----------------------------------------------

    @Test
    public void settings_subscriptionSection_hasTokenFlows() {
        ActivityController<SettingsActivity> c =
                Robolectric.buildActivity(SettingsActivity.class);
        SettingsActivity a = c.create().start().resume().visible().get();
        idle();
        SettingsActivity.SettingsFragment fragment =
                (SettingsActivity.SettingsFragment) a.getSupportFragmentManager()
                        .findFragmentById(R.id.fragment_settings);
        assertNotNull("settings fragment", fragment);
        Preference edit = fragment.findPreference("editToken");
        Preference clipboard = fragment.findPreference("importClipboard");
        Preference qr = fragment.findPreference("importQr");
        assertNotNull("Edit Token entry (reachable without the overflow)", edit);
        assertNotNull("Import from clipboard entry", clipboard);
        assertNotNull("Scan QR code entry", qr);

        edit.performClick();
        idle();
        Intent editIntent = Shadows.shadowOf(a).getNextStartedActivity();
        assertNotNull("Edit Token starts an activity", editIntent);
        assertTrue("Edit Token opens EditTokenActivity",
                String.valueOf(editIntent.getComponent()).contains("EditTokenActivity"));

        qr.performClick();
        idle();
        Intent qrIntent = Shadows.shadowOf(a).getNextStartedActivity();
        assertNotNull("QR entry starts an activity", qrIntent);
        assertTrue("QR entry opens QrCodeActivity",
                String.valueOf(qrIntent.getComponent()).contains("QrCodeActivity"));
        c.pause().stop().destroy();
    }

    // ---- Remove subscription --------------------------------------------------

    @Test
    public void removeSubscription_returnsToLogin() {
        AppState.INSTANCE.setSubToken(GOOD_TOKEN);
        MainActivity a = launchMain();
        a.showExpiredDialog();
        idle();
        // AppCompat dialogs register with ShadowDialog, not
        // ShadowAlertDialog (same pattern as QaNetSecRobolectricTest).
        androidx.appcompat.app.AlertDialog dialog =
                (androidx.appcompat.app.AlertDialog) ShadowDialog.getLatestDialog();
        assertNotNull("expired dialog shown", dialog);
        dialog.getButton(android.content.DialogInterface.BUTTON_NEGATIVE).performClick();
        idle();
        assertEquals("token cleared", "", AppState.INSTANCE.getSubToken());
        Intent started = Shadows.shadowOf(a).getNextStartedActivity();
        assertNotNull("an activity is started after removal", started);
        assertTrue("removal returns to the Login page",
                String.valueOf(started.getComponent()).contains("LoginActivity"));
        assertTrue("main finishes after removal", a.isFinishing());
    }
}
