import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.hamkar.v2plus.core.AppState;
import com.hamkar.v2plus.core.uilog.LayoutAudit;
import com.hamkar.v2plus.data.SettingsStore;
import com.hamkar.v2plus.ui.MainActivity;
import java.util.ArrayList;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowLooper;

/**
 * FE-3 (frontend review 2026-12-05): the diagnostic UI layer —
 * LayoutAudit scheduling and the UiTouchLogger tap capture — must
 * run only while Developer Mode is on.
 *
 * Asserts against the real MainApplication install path:
 *  - flag OFF: launching MainActivity does NOT wrap the window
 *    callback with the tap logger, and LayoutAudit.schedule is a
 *    no-op returning false;
 *  - flag ON: the window callback IS wrapped and
 *    LayoutAudit.schedule schedules (returns true);
 *  - live toggle: turning the flag ON while MainActivity exists
 *    installs the tap logger at the next resume, no restart.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36)
public class QaDiagnosticsGateRobolectricTest {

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

    private boolean tapLoggerInstalled(MainActivity a) {
        return a.getWindow().getCallback().getClass().getName()
                .contains("UiTouchLogger");
    }

    @Test
    public void developerModeOff_noAuditScheduled_noTapLogger() {
        SettingsStore.INSTANCE.setDeveloperMode(false);
        MainActivity a = launchMain().get();

        assertFalse("tap logger must not be installed while Developer Mode is off",
                tapLoggerInstalled(a));
        assertFalse("LayoutAudit.schedule must be a no-op while Developer Mode is off",
                LayoutAudit.INSTANCE.schedule(a, "MainActivity"));
    }

    @Test
    public void developerModeOn_auditScheduled_tapLoggerInstalled() {
        SettingsStore.INSTANCE.setDeveloperMode(true);
        MainActivity a = launchMain().get();

        assertTrue("tap logger must be installed while Developer Mode is on",
                tapLoggerInstalled(a));
        assertTrue("LayoutAudit.schedule must schedule while Developer Mode is on",
                LayoutAudit.INSTANCE.schedule(a, "MainActivity"));
    }

    @Test
    public void toggleOn_atNextResume_installsTapLoggerWithoutRestart() {
        SettingsStore.INSTANCE.setDeveloperMode(false);
        ActivityController<MainActivity> c = launchMain();
        MainActivity a = c.get();
        assertFalse("precondition: not installed while off", tapLoggerInstalled(a));

        SettingsStore.INSTANCE.setDeveloperMode(true);
        c.pause().resume();
        ShadowLooper.idleMainLooper();

        assertTrue("tap logger installs at the first resume after toggling on",
                tapLoggerInstalled(a));
    }
}
