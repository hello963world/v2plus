import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import android.app.Dialog;
import android.content.ClipboardManager;
import android.content.Context;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.ProgressBar;
import android.widget.TextView;
import androidx.recyclerview.widget.RecyclerView;
import com.google.android.material.button.MaterialButton;
import com.hamkar.v2plus.R;
import com.hamkar.v2plus.core.AppState;
import com.hamkar.v2plus.ui.ClipboardImportSheet;
import com.hamkar.v2plus.ui.EditTokenActivity;
import com.hamkar.v2plus.ui.LogActivity;
import com.hamkar.v2plus.ui.PerAppTunnelingActivity;
import com.hamkar.v2plus.ui.QrCodeActivity;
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
 * Click-crash hunt (secondary screens): launches every secondary
 * activity and fires its clickables — settings rows/switches,
 * per-app radios/search/menu, log actions, edit-token paste/save,
 * clipboard sheet, QR screen, updater sheet.
 *
 * Regression pinned here: PerAppTunnelingActivity typed its loading
 * view as android.widget.ProgressBar while both split layouts use a
 * Material CircularProgressIndicator (extends View, not ProgressBar),
 * so findViewById's checkcast crashed the screen on every open.
 * Settings rows likewise used app-namespace ids for the Preference
 * contract views (icon / widget_frame), so the switch widget was
 * never inflated into the row.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36)
public class QaClickSecondaryRobolectricTest {

    @Before
    public void resetState() {
        AppState.INSTANCE.setConfigs(new ArrayList<>());
        AppState.INSTANCE.setSelectedConfig(null);
        AppState.INSTANCE.setConnected(false);
        AppState.INSTANCE.setConnecting(false);
        AppState.INSTANCE.setKillSwitchBlocking(false);
    }

    private void idle() {
        ShadowLooper.idleMainLooper();
    }

    private void click(View v, String label) {
        assertNotNull("view exists: " + label, v);
        try {
            v.performClick();
        } catch (Throwable t) {
            throw new AssertionError("CLICK CRASH at " + label + ": " + t, t);
        }
        idle();
    }

    private View find(View root, String name) {
        int i = root.getContext().getResources()
            .getIdentifier(name, "id", root.getContext().getPackageName());
        return i == 0 ? null : root.findViewById(i);
    }

    // -- Per-app tunneling ------------------------------------------------

    @Test
    public void perAppLaunchesAndClicksDoNotCrash() {
        ActivityController<PerAppTunnelingActivity> c =
            Robolectric.buildActivity(PerAppTunnelingActivity.class);
        PerAppTunnelingActivity a = c.create().start().resume().visible().get();
        idle();
        View loading = a.findViewById(R.id.bypass_loading);
        assertNotNull("per-app loading indicator exists", loading);
        assertTrue(
            "bypass_loading must not be typed as a framework ProgressBar "
                + "(Material CircularProgressIndicator is not one)",
            !(loading instanceof ProgressBar)
                || loading.getClass().getName()
                    .contains("progressindicator"));
        EditText search = a.findViewById(R.id.bypass_search);
        assertNotNull(search);
        search.setText("telegram");
        idle();
        search.setText("");
        idle();
        // Menu actions: save + reset must be safe with an empty list.
        try {
            androidx.appcompat.view.menu.MenuBuilder menu =
                new androidx.appcompat.view.menu.MenuBuilder(a);
            a.getMenuInflater().inflate(R.menu.bypass_items_light, menu);
            android.view.MenuItem reset = menu.findItem(R.id.top_bypass_reset);
            assertNotNull("per-app reset menu item", reset);
            a.onOptionsItemSelected(reset);
            android.view.MenuItem save = menu.findItem(R.id.top_bypass_save);
            assertNotNull("per-app save menu item", save);
            a.onOptionsItemSelected(save);
        } catch (Throwable t) {
            throw new AssertionError("CLICK CRASH at per-app menu: " + t, t);
        }
        idle();
        c.pause().stop().destroy();
    }

    // -- Settings -----------------------------------------------------------

    @Test
    public void settingsLaunchesSwitchWidgetInflatedAndRowClickToggles() {
        ActivityController<SettingsActivity> c =
            Robolectric.buildActivity(SettingsActivity.class);
        SettingsActivity a = c.create().start().resume().visible().get();
        idle();
        RecyclerView list = null;
        View root = a.findViewById(R.id.fragment_settings);
        assertNotNull("settings fragment container", root);
        // The Preference RecyclerView is inside the fragment view.
        ViewGroup searchRoot = (ViewGroup) a.getWindow().getDecorView();
        list = findRecycler(searchRoot);
        assertNotNull("preference list", list);
        idle();
        // At least one row must carry an inflated widget (the switch)
        // inside the framework widget_frame — the regression where
        // @+id/widget_frame silently dropped every switch.
        boolean sawWidget = false;
        boolean sawSwitchRow = false;
        for (int i = 0; i < list.getChildCount(); i++) {
            View row = list.getChildAt(i);
            View frame = row.findViewById(android.R.id.widget_frame);
            if (frame instanceof ViewGroup
                && ((ViewGroup) frame).getChildCount() > 0) {
                sawWidget = true;
                // Clicking the switch row toggles without crashing.
                click(row, "settings switch row " + i);
                sawSwitchRow = true;
                break;
            }
        }
        assertTrue("a preference row has an inflated widget (switch)", sawWidget);
        assertTrue("switch row clicked", sawSwitchRow);
        c.pause().stop().destroy();
    }

    private RecyclerView findRecycler(View v) {
        if (v instanceof RecyclerView) return (RecyclerView) v;
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                RecyclerView r = findRecycler(g.getChildAt(i));
                if (r != null) return r;
            }
        }
        return null;
    }

    // -- Logs -----------------------------------------------------------------

    @Test
    public void logsActionsDoNotCrash() {
        ActivityController<LogActivity> c =
            Robolectric.buildActivity(LogActivity.class);
        LogActivity a = c.create().start().resume().visible().get();
        idle();
        MaterialButton pause = a.findViewById(R.id.log_pause);
        click(pause, "logs pause");
        assertEquals("Resume", pause.getText().toString());
        click(pause, "logs resume");
        assertEquals("Pause", pause.getText().toString());
        click(a.findViewById(R.id.log_clear), "logs clear");
        click(a.findViewById(R.id.log_copy_report), "logs copy report");
        // Level chips: check each filter chip.
        int[] chips = {R.id.chip_debug, R.id.chip_info, R.id.chip_warn,
            R.id.chip_error, R.id.chip_all};
        for (int chip : chips) {
            View v = a.findViewById(chip);
            if (v != null) click(v, "logs chip " + chip);
        }
        EditText search = a.findViewById(R.id.log_search);
        assertNotNull(search);
        search.setText("vpn");
        idle();
        c.pause().stop().destroy();
    }

    // -- Edit token -------------------------------------------------------------

    @Test
    public void editTokenPasteAndSaveClicksDoNotCrash() {
        ActivityController<EditTokenActivity> c =
            Robolectric.buildActivity(EditTokenActivity.class);
        EditTokenActivity a = c.create().start().resume().visible().get();
        idle();
        // Empty clipboard: paste shows the empty-clipboard status.
        ClipboardManager cm = (ClipboardManager) a
            .getSystemService(Context.CLIPBOARD_SERVICE);
        cm.clearPrimaryClip();
        click(a.findViewById(R.id.subedit_paste), "edit-token paste (empty)");
        TextView status = a.findViewById(R.id.subedit_status);
        assertNotNull(status);
        assertEquals(View.VISIBLE, status.getVisibility());
        // Invalid token: save shows the format error, no crash, no finish.
        EditText token = a.findViewById(R.id.subedit_token);
        token.setText("not-a-token");
        click(a.findViewById(R.id.subedit_save), "edit-token save (invalid)");
        assertTrue("activity still open after invalid save", !a.isFinishing());
        c.pause().stop().destroy();
    }

    // -- QR ---------------------------------------------------------------------

    @Test
    public void qrLaunchesWithoutCameraPermission() {
        ActivityController<QrCodeActivity> c =
            Robolectric.buildActivity(QrCodeActivity.class);
        QrCodeActivity a = c.create().start().resume().visible().get();
        idle();
        assertNotNull(a.findViewById(R.id.activity_main_previewView));
        c.pause().stop().destroy();
    }

    // -- Clipboard sheet -----------------------------------------------------------

    @Test
    public void clipboardSheetShowsAndCancelDismisses() {
        ActivityController<EditTokenActivity> c =
            Robolectric.buildActivity(EditTokenActivity.class);
        EditTokenActivity a = c.create().start().resume().visible().get();
        idle();
        ClipboardImportSheet.INSTANCE.show(a, "");
        idle();
        Dialog d = ShadowDialog.getLatestDialog();
        assertNotNull("clipboard sheet dialog", d);
        assertTrue(d.isShowing());
        View cancel = d.findViewById(R.id.clipboard_import_cancel);
        click(cancel, "clipboard sheet cancel");
        ClipboardImportSheet.INSTANCE.show(
            a, "0123456789abcdef0123456789abcdef");
        idle();
        Dialog d2 = ShadowDialog.getLatestDialog();
        assertNotNull(d2);
        View preview = d2.findViewById(R.id.clipboard_import_preview);
        assertNotNull(preview);
        assertTrue("token preview is masked",
            !((TextView) preview).getText().toString()
                .contains("0123456789abcdef0123456789abcdef"));
        click(d2.findViewById(R.id.clipboard_import_cancel),
            "clipboard sheet cancel (token)");
        c.pause().stop().destroy();
    }

    // -- Updater sheet ---------------------------------------------------------------

    @Test
    public void updaterSheetOpensAndPrimaryClickDoesNotCrash() {
        ActivityController<EditTokenActivity> c =
            Robolectric.buildActivity(EditTokenActivity.class);
        EditTokenActivity a = c.create().start().resume().visible().get();
        idle();
        com.hamkar.v2plus.ui.AppUpdater.INSTANCE.check(a);
        idle();
        Dialog d = ShadowDialog.getLatestDialog();
        assertNotNull("updater sheet dialog", d);
        View primary = d.findViewById(R.id.update_primary);
        assertNotNull(primary);
        click(primary, "updater primary (checking state)");
        c.pause().stop().destroy();
    }
}
