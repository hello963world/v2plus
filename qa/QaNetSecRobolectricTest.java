import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import androidx.appcompat.app.AlertDialog;
import com.hamkar.v2plus.core.AppState;
import com.hamkar.v2plus.data.SettingsStore;
import com.hamkar.v2plus.ui.MainActivity;
import java.util.ArrayList;
import java.util.List;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowDialog;
import org.robolectric.shadows.ShadowLooper;

/**
 * Regression suite for the 2026-12-05 backend security fixes:
 *
 * - F4: a v2plus:// deep link must not silently replace the saved
 *   subscription. MainActivity.confirmReplaceSubscription shows the
 *   confirmation dialog; Replace resolves true, Cancel and dialog
 *   dismissal resolve false, and the decision fires exactly once.
 * - F2: the effective proxy bind is loopback unless the user turned
 *   LAN sharing on (store-level contract, also unit-tested; here it
 *   is verified against the real activity/store wiring).
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36)
public class QaNetSecRobolectricTest {

    @Before
    public void resetState() {
        AppState.INSTANCE.setSubToken("");
        SettingsStore.INSTANCE.setAllowLanSharing(false);
        SettingsStore.INSTANCE.setProxyAddr(SettingsStore.DEFAULT_PROXY_ADDR);
    }

    private void idle() {
        ShadowLooper.idleMainLooper();
    }

    private MainActivity createActivity() {
        ActivityController<MainActivity> controller =
            Robolectric.buildActivity(MainActivity.class);
        MainActivity activity = controller.create().start().resume().get();
        idle();
        return activity;
    }

    /** Kotlin Function1<Boolean, Unit> sink backed by a list. */
    private static kotlin.jvm.functions.Function1<Boolean, kotlin.Unit> recorder(
        List<Boolean> decisions) {
        return value -> {
            decisions.add(value);
            return kotlin.Unit.INSTANCE;
        };
    }

    private static AlertDialog latestDialog() {
        // MainActivity shows an AppCompat AlertDialog; ShadowDialog
        // tracks every android.app.Dialog (AppCompat included).
        return (AlertDialog) ShadowDialog.getLatestDialog();
    }

    @Test
    public void replaceDialogCancelKeepsSubscription() {
        MainActivity activity = createActivity();
        List<Boolean> decisions = new ArrayList<>();
        activity.confirmReplaceSubscription(recorder(decisions));
        idle();

        AlertDialog dialog = latestDialog();
        assertNotNull("replace confirmation dialog must be shown", dialog);
        assertTrue(dialog.isShowing());

        dialog.getButton(AlertDialog.BUTTON_NEGATIVE).performClick();
        idle();
        assertEquals(1, decisions.size());
        assertFalse(decisions.get(0));
    }

    @Test
    public void replaceDialogReplaceConfirmsOnce() {
        MainActivity activity = createActivity();
        List<Boolean> decisions = new ArrayList<>();
        activity.confirmReplaceSubscription(recorder(decisions));
        idle();

        AlertDialog dialog = latestDialog();
        assertNotNull(dialog);
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        idle();
        // A late dismissal must not deliver a second decision.
        dialog.cancel();
        idle();
        assertEquals(1, decisions.size());
        assertTrue(decisions.get(0));
    }

    @Test
    public void replaceDialogDismissalKeepsSubscription() {
        MainActivity activity = createActivity();
        List<Boolean> decisions = new ArrayList<>();
        activity.confirmReplaceSubscription(recorder(decisions));
        idle();

        AlertDialog dialog = latestDialog();
        assertNotNull(dialog);
        dialog.cancel();
        idle();
        assertEquals(1, decisions.size());
        assertFalse(decisions.get(0));
    }

    @Test
    public void effectiveBindIsLoopbackByDefault() {
        createActivity();
        SettingsStore.INSTANCE.setProxyAddr("0.0.0.0:20800");
        assertFalse(SettingsStore.INSTANCE.getAllowLanSharing());
        assertEquals("127.0.0.1:20800", SettingsStore.INSTANCE.effectiveProxyAddr());

        SettingsStore.INSTANCE.setAllowLanSharing(true);
        assertEquals("0.0.0.0:20800", SettingsStore.INSTANCE.effectiveProxyAddr());
    }
}
