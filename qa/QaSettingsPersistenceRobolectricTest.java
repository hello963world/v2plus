import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;
import androidx.appcompat.widget.SwitchCompat;
import androidx.preference.SwitchPreferenceCompat;
import androidx.recyclerview.widget.RecyclerView;
import com.hamkar.v2plus.R;
import com.hamkar.v2plus.core.AppState;
import com.hamkar.v2plus.data.SettingsStore;
import com.hamkar.v2plus.ui.SettingsActivity;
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
 * Regression suite for the v1.2.8 device bug "settings switches do
 * not save" (Iran Direct and Kill Switch named by the user).
 *
 * Root cause pinned here: the custom switch widget layout
 * (preference_widget_switch_express.xml) gave the SwitchCompat the
 * framework id @android:id/switch_widget, but
 * SwitchPreferenceCompat.onBindViewHolder looks the widget up by
 * androidx.preference.R.id.switchWidget. The lookup returned null,
 * so the preference never synced its checked state into the switch
 * (rows always showed the inflated default — "reverted") and never
 * attached its checked-change listener (taps on the switch itself
 * persisted nothing — "doesn't take effect").
 *
 * These tests drive the real screen: they locate each switch row by
 * its title, require the SwitchCompat to be findable by the
 * library's switchWidget id, require its checked state to mirror
 * SettingsStore (the persisted store) and AppState (what the config
 * builder / kill-switch consumer read), click the row, and require
 * all four to flip together — then recreate the activity and
 * require the toggled value to still be shown.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36)
public class QaSettingsPersistenceRobolectricTest {

    @Before
    public void resetState() {
        SettingsStore.INSTANCE.setIrDirectState(true);
        SettingsStore.INSTANCE.setKillSwitchEnabled(true);
        AppState.INSTANCE.setIrDirectState(true);
        AppState.INSTANCE.setKillSwitchEnabled(true);
        AppState.INSTANCE.setConfigs(new ArrayList<>());
        AppState.INSTANCE.setSelectedConfig(null);
        AppState.INSTANCE.setConnected(false);
        AppState.INSTANCE.setConnecting(false);
        AppState.INSTANCE.setKillSwitchBlocking(false);
    }

    private void idle() {
        ShadowLooper.idleMainLooper();
    }

    private int switchWidgetId(SettingsActivity a) {
        int id = a.getResources().getIdentifier(
            "switchWidget", "id", a.getPackageName());
        assertTrue(
            "switchWidget id must exist in the merged app resources", id != 0);
        return id;
    }

    private RecyclerView findList(SettingsActivity a) {
        RecyclerView list = findRecycler(
            (ViewGroup) a.getWindow().getDecorView());
        assertNotNull("preference list", list);
        return list;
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

    /** The bound row view whose title contains {@code needle}. */
    private View rowByTitle(RecyclerView list, String needle) {
        View row = boundRowByTitle(list, needle);
        if (row != null) return row;
        // The emulated viewport is small (320x389): a RecyclerView
        // only binds the rows that fit on screen, and the
        // professional Settings layout has 21 rows in 8 sections.
        // On a real phone the user scrolls the row into view; here
        // we lay the list out tall enough to bind every row, then
        // look again. No assertion depends on this — it only makes
        // the rows reachable, exactly like scrolling does.
        int w = list.getWidth() > 0 ? list.getWidth() : 1080;
        list.measure(
            View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(10000, View.MeasureSpec.AT_MOST));
        list.layout(0, 0, w, 10000);
        idle();
        return boundRowByTitle(list, needle);
    }

    /**
     * Run the equivalent of the next display frame: a measure/layout
     * pass over the list. On a real phone the frame after a tap
     * rebinds the changed row, and SwitchPreferenceCompat syncs the
     * switch widget during that rebind. Robolectric's paused
     * environment never runs that traversal on its own — after a
     * click the preference model, the store and the consumer all
     * flip immediately, but the bound row keeps the pre-click widget
     * state until a layout pass rebinds it (verified by probe:
     * widget flips to the new value on the first layout after the
     * click, in a freshly bound row view). No assertion depends on
     * this — it only makes the post-click widget state observable,
     * exactly like the next frame does on device.
     */
    private void nextFrame(RecyclerView list) {
        idle();
        int w = list.getWidth() > 0 ? list.getWidth() : 1080;
        list.measure(
            View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(10000, View.MeasureSpec.AT_MOST));
        list.layout(0, 0, w, 10000);
        idle();
    }

    private View boundRowByTitle(RecyclerView list, String needle) {
        for (int i = 0; i < list.getChildCount(); i++) {
            View row = list.getChildAt(i);
            TextView title = row.findViewById(android.R.id.title);
            if (title != null && title.getText() != null
                && title.getText().toString().contains(needle)) {
                return row;
            }
        }
        return null;
    }

    private SwitchCompat switchIn(SettingsActivity a, View row, String label) {
        View v = row.findViewById(switchWidgetId(a));
        assertNotNull(
            label + ": SwitchPreferenceCompat must find its switch by "
                + "R.id.switchWidget — a null here means the widget "
                + "layout uses the wrong id and the preference can "
                + "neither display nor persist the value",
            v);
        assertTrue(label + ": switch widget is a SwitchCompat",
            v instanceof SwitchCompat);
        return (SwitchCompat) v;
    }

    private SwitchPreferenceCompat preference(
        SettingsActivity a, String key) {
        SettingsActivity.SettingsFragment f =
            (SettingsActivity.SettingsFragment) a
                .getSupportFragmentManager()
                .findFragmentById(R.id.fragment_settings);
        assertNotNull("settings fragment", f);
        SwitchPreferenceCompat p = f.findPreference(key);
        assertNotNull("preference " + key, p);
        return p;
    }

    private SettingsActivity launch() {
        ActivityController<SettingsActivity> c =
            Robolectric.buildActivity(SettingsActivity.class);
        SettingsActivity a = c.create().start().resume().visible().get();
        idle();
        return a;
    }

    @Test
    public void switchesBindToStoredValues() {
        // Store says OFF for Iran Direct before the screen opens: the
        // switch must render OFF (the v1.2.8 bug rendered the
        // inflated default regardless of the stored value).
        SettingsStore.INSTANCE.setIrDirectState(false);
        AppState.INSTANCE.setIrDirectState(false);
        SettingsActivity a = launch();
        RecyclerView list = findList(a);

        View irRow = rowByTitle(list, "Iran Direct");
        assertNotNull("Iran Direct row", irRow);
        SwitchCompat irSwitch = switchIn(a, irRow, "Iran Direct");
        assertFalse("Iran Direct switch mirrors stored OFF",
            irSwitch.isChecked());
        assertFalse("Iran Direct preference mirrors stored OFF",
            preference(a, "isIrDirect").isChecked());

        View ksRow = rowByTitle(list, "Kill Switch");
        assertNotNull("Kill switch row", ksRow);
        SwitchCompat ksSwitch = switchIn(a, ksRow, "Kill switch");
        assertTrue("Kill switch switch mirrors stored ON",
            ksSwitch.isChecked());
        assertTrue("Kill switch preference mirrors stored ON",
            preference(a, "isKillSwitchEnabled").isChecked());
    }

    @Test
    public void rowClickTogglesStoreConsumerAndWidgetTogether() {
        SettingsActivity a = launch();
        RecyclerView list = findList(a);

        // --- Iran Direct: ON -> OFF -> ON ---
        View irRow = rowByTitle(list, "Iran Direct");
        assertNotNull("Iran Direct row", irRow);
        try {
            irRow.performClick();
        } catch (Throwable t) {
            fail("CLICK CRASH at Iran Direct row: " + t);
        }
        idle();
        assertFalse("store persisted Iran Direct OFF",
            SettingsStore.INSTANCE.getIrDirectState());
        assertFalse("consumer (AppState) sees Iran Direct OFF",
            AppState.INSTANCE.getIrDirectState());
        assertFalse("preference checked OFF",
            preference(a, "isIrDirect").isChecked());
        nextFrame(list);
        irRow = rowByTitle(list, "Iran Direct");
        assertNotNull("Iran Direct row after frame", irRow);
        assertFalse("switch widget shows OFF after toggle",
            switchIn(a, irRow, "Iran Direct").isChecked());

        irRow.performClick();
        idle();
        assertTrue("store persisted Iran Direct back ON",
            SettingsStore.INSTANCE.getIrDirectState());
        assertTrue("consumer (AppState) sees Iran Direct ON",
            AppState.INSTANCE.getIrDirectState());
        nextFrame(list);
        irRow = rowByTitle(list, "Iran Direct");
        assertNotNull("Iran Direct row after second frame", irRow);
        assertTrue("switch widget shows ON after second toggle",
            switchIn(a, irRow, "Iran Direct").isChecked());

        // --- Kill switch: ON -> OFF ---
        View ksRow = rowByTitle(list, "Kill Switch");
        assertNotNull("Kill switch row", ksRow);
        ksRow.performClick();
        idle();
        assertFalse("store persisted Kill Switch OFF",
            SettingsStore.INSTANCE.getKillSwitchEnabled());
        assertFalse("consumer (AppState) sees Kill Switch OFF",
            AppState.INSTANCE.getKillSwitchEnabled());
        assertFalse("preference checked OFF",
            preference(a, "isKillSwitchEnabled").isChecked());
        nextFrame(list);
        ksRow = rowByTitle(list, "Kill Switch");
        assertNotNull("Kill switch row after frame", ksRow);
        assertFalse("switch widget shows OFF after toggle",
            switchIn(a, ksRow, "Kill switch").isChecked());
    }

    @Test
    public void toggledValueSurvivesActivityRecreate() {
        SettingsActivity a = launch();
        RecyclerView list = findList(a);
        View irRow = rowByTitle(list, "Iran Direct");
        assertNotNull("Iran Direct row", irRow);
        irRow.performClick();
        idle();
        assertFalse(SettingsStore.INSTANCE.getIrDirectState());

        // Leave Settings and come back: the switch must still be OFF
        // (this is the exact "I toggled it and it reverted" flow).
        SettingsActivity b = launch();
        RecyclerView list2 = findList(b);
        View irRow2 = rowByTitle(list2, "Iran Direct");
        assertNotNull("Iran Direct row after recreate", irRow2);
        assertFalse("switch still OFF after leaving and returning",
            switchIn(b, irRow2, "Iran Direct").isChecked());
        assertEquals("store unchanged by recreation", false,
            SettingsStore.INSTANCE.getIrDirectState());
    }
}
