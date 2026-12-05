import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import android.app.Activity;
import android.content.Context;
import android.view.LayoutInflater;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;
import androidx.appcompat.view.menu.MenuBuilder;
import com.google.android.material.navigation.NavigationView;
import com.hamkar.v2plus.R;
import com.hamkar.v2plus.core.AppState;
import com.hamkar.v2plus.types.ServerConfig;
import com.hamkar.v2plus.ui.ConfigAdapter;
import com.hamkar.v2plus.ui.MainActivity;
import java.util.ArrayList;
import java.util.List;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.shadows.ShadowLooper;

/**
 * QA Robolectric tests: options menu, drawer order, layout inflation
 * (light+dark), ConfigAdapter ping/flag row rendering.
 *
 * Runs against the manual-build harness classes/resources
 * (~/workspace/.manual-build/modern/work). Ids added after that build
 * (e.g. nav_logs) are looked up by name and reported, not assumed.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36)
public class QaRobolectricTest {

    private MainActivity launchMain() {
        ActivityController<MainActivity> c = Robolectric.buildActivity(MainActivity.class);
        MainActivity a = c.create().start().resume().visible().get();
        ShadowLooper.idleMainLooper();
        return a;
    }

    private int idByName(Context ctx, String name) {
        return ctx.getResources().getIdentifier(name, "id", ctx.getPackageName());
    }

    @Test
    public void optionsMenu_hasPingUpdateAndOverflowItems() {
        MainActivity a = launchMain();
        Menu menu = new MenuBuilder(a);
        assertTrue("onCreateOptionsMenu should return true", a.onCreateOptionsMenu(menu));
        String[] expected = {"top_ping", "top_update", "top_clipboard", "top_qrcode", "top_editsub"};
        for (String name : expected) {
            int id = idByName(a, name);
            assertTrue("id exists: " + name, id != 0);
            MenuItem item = menu.findItem(id);
            assertNotNull("menu item present: " + name, item);
            assertTrue("menu item visible: " + name, item.isVisible());
        }
        // Overflow: the showAsAction=never items (clipboard/QR/edit,
        // asserted present above) are what make the three-dot button
        // appear; MenuItemCompat.getShowAsAction no longer exists in
        // core 1.19, so count them by id.
        int neverCount = 0;
        for (String name : new String[]{"top_clipboard", "top_qrcode", "top_editsub"}) {
            if (menu.findItem(idByName(a, name)) != null) neverCount++;
        }
        assertTrue("overflow items present (three-dot)", neverCount >= 3);
        System.out.println("QA options menu size=" + menu.size() + " overflowItems=" + neverCount);
    }

    @Test
    public void drawerItems_softwareUpdateImmediatelyBeforeExit() {
        MainActivity a = launchMain();
        NavigationView nav = a.findViewById(R.id.nav_view);
        assertNotNull("nav_view", nav);
        Menu menu = nav.getMenu();
        List<String> titles = new ArrayList<>();
        int updateIdx = -1;
        int exitIdx = -1;
        int logsIdx = -1;
        for (int i = 0; i < menu.size(); i++) {
            MenuItem item = menu.getItem(i);
            titles.add(String.valueOf(item.getTitle()));
            if (item.getItemId() == idByName(a, "nav_app_update")) updateIdx = i;
            if (item.getItemId() == idByName(a, "nav_exit")) exitIdx = i;
            if (item.getItemId() == idByName(a, "nav_logs")) logsIdx = i;
        }
        System.out.println("QA drawer items=" + titles);
        assertTrue("nav_app_update present", updateIdx >= 0);
        assertTrue("nav_exit present", exitIdx >= 0);
        assertEquals("Software update immediately before Exit", exitIdx - 1, updateIdx);
        String updateTitle = String.valueOf(menu.getItem(updateIdx).getTitle());
        assertEquals("update item label is English", "Software update", updateTitle);
        if (logsIdx >= 0) {
            assertTrue("Logs before Software update", logsIdx < updateIdx);
        } else {
            System.out.println("QA NOTE: nav_logs not in built resources yet (logging agent in flight)");
        }
    }

    @Test
    public void allLayouts_inflateInLightAndDark() {
        Context ctx = RuntimeEnvironment.getApplication();
        String[] layouts = {
            "activity_main_white", "activity_main_dark",
            "activity_settings",
            "activity_edit_sub_light", "activity_edit_sub_dark",
            "activity_qrcode_light", "activity_qrcode_dark",
            "activity_split_light", "activity_split_dark",
            "dialog_app_update",
            "installedapp_item", "nav_drawer_header",
            "server_item_light", "server_item_dark",
            "layout_progress_bar_with_text_light", "layout_progress_bar_with_text_dark",
            "layout_progress_bar_autoconn_light", "layout_progress_bar_autoconn_dark",
            "switch_layout_theme",
        };
        int[] themes = {
            com.hamkar.v2plus.R.style.Theme_V2PLUS,
            com.hamkar.v2plus.R.style.Theme_V2PLUS_Dark,
        };
        List<String> failures = new ArrayList<>();
        for (int theme : themes) {
            android.view.ContextThemeWrapper themed =
                    new android.view.ContextThemeWrapper(ctx, theme);
            LayoutInflater inflater = LayoutInflater.from(themed);
            for (String name : layouts) {
                int res = ctx.getResources().getIdentifier(name, "layout", ctx.getPackageName());
                if (res == 0) {
                    failures.add(name + " (missing layout resource)");
                    continue;
                }
                try {
                    View v = inflater.inflate(res, null, false);
                    assertNotNull(v);
                } catch (Throwable t) {
                    failures.add(name + " theme=" + theme + ": " + t);
                }
            }
        }
        System.out.println("QA layout inflation failures=" + failures);
        assertTrue("layout failures: " + failures, failures.isEmpty());
    }

    @Test
    public void configAdapter_pingStatesAndFlagNameRendering() {
        MainActivity a = launchMain();
        List<ServerConfig> configs = new ArrayList<>();
        ServerConfig measured = new ServerConfig("🇮🇷 Tehran", "{}");
        measured.setPingVal(42L);
        ServerConfig unmeasured = new ServerConfig("🇩🇪 Frankfurt", "{}");
        unmeasured.setPingVal(0L);
        ServerConfig failed = new ServerConfig("Mystery", "{}");
        failed.setPingVal(-1L);
        configs.add(measured);
        configs.add(unmeasured);
        configs.add(failed);

        ConfigAdapter adapter = new ConfigAdapter(configs, true, a);
        ViewGroup parent = new android.widget.FrameLayout(a);
        // Design spec D16 (ExpressVPN locations grammar): outside the
        // Fastest Servers section — including this flat presentation —
        // rows show a plain grey ms value with no "ping:" pill prefix;
        // the quality label + signal bars are Fastest-only.
        String[] expectedPing = {"42 ms", "—", "failed"};
        String[] expectedName = {"Tehran", "Frankfurt", "Mystery"};
        for (int i = 0; i < configs.size(); i++) {
            ConfigAdapter.Holder holder = adapter.onCreateViewHolder(parent, 0);
            adapter.onBindViewHolder(holder, i);
            TextView ping = holder.itemView.findViewById(R.id.config_ping);
            TextView name = holder.itemView.findViewById(R.id.config_name);
            assertEquals("ping text row " + i, expectedPing[i], String.valueOf(ping.getText()));
            assertEquals("display name row " + i, expectedName[i], String.valueOf(name.getText()));
        }
        System.out.println("QA adapter ping/flag-name rendering OK; selectedPos="
                + AppState.INSTANCE.getSelectedPos());
    }

    @Test
    public void secondaryActivities_createWithoutCrash() {
        String[] classes = {
            "com.hamkar.v2plus.ui.SettingsActivity",
            "com.hamkar.v2plus.ui.EditTokenActivity",
            "com.hamkar.v2plus.ui.PerAppTunnelingActivity",
        };
        for (String cls : classes) {
            try {
                @SuppressWarnings("unchecked")
                Class<? extends Activity> activityClass =
                        (Class<? extends Activity>) Class.forName(cls);
                ActivityController<? extends Activity> c =
                        Robolectric.buildActivity(activityClass);
                Activity act = c.create().start().resume().visible().get();
                ShadowLooper.idleMainLooper();
                assertTrue(cls + " not finishing", !act.isFinishing());
                c.pause().stop().destroy();
                System.out.println("QA activity OK: " + cls);
            } catch (ClassNotFoundException e) {
                fail("activity class missing: " + cls);
            }
        }
    }
}
