import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import android.view.View;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.view.WindowInsetsControllerCompat;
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
 * Edge-to-edge top treatment (owner complaint, Dec 5, 2026): the
 * hero gradient stopped below the status bar because the shared
 * applyEdgeToEdge padded the whole content container by the
 * status-bar inset. MainActivity now uses applyMainEdgeToEdge:
 * the container takes no top inset, and the hero / Locations
 * header take it as their own padding, so their backgrounds fill
 * the band behind the status bar and notch while their content
 * stays clear of it. (The connection progress indicator that used
 * to be the third padded surface was removed by owner order,
 * Dec 5, 2026.)
 *
 * Also covers the status-bar icon appearance: it follows the
 * surface behind the bar (hero state on Home, page background on
 * Locations) via StatusBarAppearanceLogic.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36)
public class QaEdgeToEdgeRobolectricTest {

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
        AppState.INSTANCE.setDarkMode(false);
        SettingsStore.INSTANCE.setDeveloperMode(false);
    }

    private ActivityController<MainActivity> launch() {
        ActivityController<MainActivity> c =
            Robolectric.buildActivity(MainActivity.class);
        c.create().start().resume().visible();
        ShadowLooper.idleMainLooper();
        return c;
    }

    private boolean containsProgressIndicator(View v) {
        if (v instanceof com.google.android.material.progressindicator
                .LinearProgressIndicator) {
            return true;
        }
        if (v instanceof android.view.ViewGroup) {
            android.view.ViewGroup g = (android.view.ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                if (containsProgressIndicator(g.getChildAt(i))) return true;
            }
        }
        return false;
    }

    private boolean lightStatusBars(MainActivity a) {
        return new WindowInsetsControllerCompat(a.getWindow(), a.getWindow().getDecorView())
            .isAppearanceLightStatusBars();
    }

    @Test
    public void insets_topGoesToHeroAndHeader_notToContainer() {
        MainActivity a = launch().get();
        View root = a.findViewById(R.id.drawer_layout);
        assertNotNull(root);
        WindowInsetsCompat insets = new WindowInsetsCompat.Builder()
            .setInsets(
                WindowInsetsCompat.Type.systemBars(),
                Insets.of(0, 63, 0, 42))
            .build();
        ViewCompat.dispatchApplyWindowInsets(root, insets);
        ShadowLooper.idleMainLooper();

        // The two top surfaces take the status-bar inset as their
        // own padding: backgrounds extend, content clears the bar.
        assertEquals(63, a.findViewById(R.id.home_hero).getPaddingTop());
        assertEquals(63, a.findViewById(R.id.locations_header).getPaddingTop());
        // The progress line above the header is gone (owner order):
        // no LinearProgressIndicator anywhere in the main hierarchy.
        assertFalse("no LinearProgressIndicator in the main tree",
            containsProgressIndicator(root));
        // The content container itself must NOT be pushed down —
        // that was the original defect — but keeps the bottom inset
        // so the bottom navigation clears the gesture bar.
        View container = (View) a.findViewById(R.id.main_content).getParent();
        assertEquals(0, container.getPaddingTop());
        assertEquals(42, container.getPaddingBottom());
    }

    @Test
    public void appearance_disconnectedLight_darkIcons() {
        // Disconnected hero centre stop #B4BBBF is pale: dark icons.
        MainActivity a = launch().get();
        assertTrue(lightStatusBars(a));
    }

    @Test
    public void appearance_connectedLight_lightIcons() {
        // Connected hero centre stop #3CAE7E is a mid green: the
        // theme's static windowLightStatusBar=true would leave dark
        // icons on it; the state-driven appearance must flip.
        AppState.INSTANCE.setConnected(true);
        MainActivity a = launch().get();
        assertFalse(lightStatusBars(a));
    }

    @Test
    public void appearance_locationsPanel_restoresPageAppearance() {
        // Connected on Home (light icons), then switch to Locations:
        // the page background #F8F8EE sits behind the bar, so dark
        // icons must come back — no stale hero treatment, and the
        // top edge treatment is shared between panels.
        AppState.INSTANCE.setConnected(true);
        MainActivity a = launch().get();
        assertFalse(lightStatusBars(a));
        BottomNavigationView nav = a.findViewById(R.id.bottom_nav);
        nav.setSelectedItemId(R.id.bottom_locations);
        ShadowLooper.idleMainLooper();
        assertTrue(lightStatusBars(a));
    }
}
