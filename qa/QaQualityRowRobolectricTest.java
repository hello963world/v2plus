import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import android.view.View;
import android.view.ViewGroup;
import androidx.recyclerview.widget.RecyclerView;
import com.google.android.material.bottomnavigation.BottomNavigationView;
import com.hamkar.v2plus.R;
import com.hamkar.v2plus.core.AppState;
import com.hamkar.v2plus.data.SettingsStore;
import com.hamkar.v2plus.types.ServerConfig;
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
import org.robolectric.shadows.ShadowLooper;

/**
 * Regression for the beta.4 device report (session s-bhvn7v):
 *   UI_ANOMALY visible_zero_size MainActivity
 *     root/0/1/0/1/0/1/2/1/1/6/0/0/2/1 LinearLayout 0x0
 *     root/0/1/0/1/0/1/2/1/1/7/0/0/2/1 LinearLayout 0x0
 * A layout dump resolved both paths to the ping-quality row
 * (config_quality + config_signal container) inside server rows of
 * the locations RecyclerView. Cause: bindPing set the row's two
 * children GONE outside the Fastest section but left the
 * wrap_content row itself VISIBLE, so it measured 0x0 while shown.
 * The fix toggles config_quality_row with its children (the
 * bindBrand precedent). This test pins both directions: flat
 * sections must bind the row GONE (never a visible 0x0), and the
 * Fastest/Recommended section must still show it with real size.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36)
public class QaQualityRowRobolectricTest {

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
        SettingsStore.INSTANCE.setDeveloperMode(true);
    }

    private ServerConfig cfg(String name, long ping) {
        ServerConfig c = new ServerConfig(name, "{}-" + name);
        c.setPingVal(ping);
        return c;
    }

    private MainActivity launchWithConfigs(ActivityController<MainActivity> c) {
        List<ServerConfig> list = new ArrayList<>();
        list.add(cfg("Auto Connect", 0));
        list.add(cfg("\uD83C\uDDE9\uD83C\uDDEA DE Frankfurt", 40));
        list.add(cfg("\uD83C\uDDE9\uD83C\uDDEA DE Berlin", 90));
        list.add(cfg("\uD83C\uDDFA\uD83C\uDDF8 US New York", 50));
        list.add(cfg("\uD83C\uDDEC\uD83C\uDDE7 GB London", 60));
        list.add(cfg("Mystery", -1));
        list.add(cfg("\uD83C\uDDEB\uD83C\uDDEE FI Helsinki", 0));
        AppState.INSTANCE.setConfigs(new ArrayList<>(list));
        MainActivity a = c.create().start().resume().visible().get();
        ShadowLooper.idleMainLooper();
        BottomNavigationView nav = a.findViewById(R.id.bottom_nav);
        nav.getMenu().performIdentifierAction(R.id.bottom_locations, 0);
        ShadowLooper.idleMainLooper();
        return a;
    }

    private void forceLayout(MainActivity a) {
        View decor = a.getWindow().getDecorView();
        int w = View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY);
        int h = View.MeasureSpec.makeMeasureSpec(2400, View.MeasureSpec.EXACTLY);
        decor.measure(w, h);
        decor.layout(0, 0, 1080, 2400);
    }

    private void collectQualityRows(View v, List<View> out) {
        if (v.getId() == R.id.config_quality_row) out.add(v);
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                collectQualityRows(g.getChildAt(i), out);
            }
        }
    }

    private List<View> qualityRows(MainActivity a) {
        RecyclerView rv = a.findViewById(R.id.server_configs);
        List<View> out = new ArrayList<>();
        collectQualityRows(rv, out);
        return out;
    }

    @Test
    public void flatSection_qualityRowGone_neverVisibleZeroSize() {
        ActivityController<MainActivity> c = Robolectric.buildActivity(MainActivity.class);
        MainActivity a = launchWithConfigs(c);
        View tabAll = a.findViewById(R.id.tab_all);
        tabAll.performClick();
        ShadowLooper.idleMainLooper();
        forceLayout(a);
        List<View> rows = qualityRows(a);
        assertTrue("expected bound server rows in All Locations, got " + rows.size(),
                rows.size() >= 2);
        for (View row : rows) {
            assertEquals("quality row must be GONE in flat sections "
                    + "(a VISIBLE 0x0 row is the device anomaly)",
                    View.GONE, row.getVisibility());
        }
        c.pause().stop().destroy();
    }

    @Test
    public void fastestSection_qualityRowVisibleWithRealSize() {
        ActivityController<MainActivity> c = Robolectric.buildActivity(MainActivity.class);
        MainActivity a = launchWithConfigs(c);
        View tabRecommended = a.findViewById(R.id.tab_recommended);
        tabRecommended.performClick();
        ShadowLooper.idleMainLooper();
        forceLayout(a);
        List<View> rows = qualityRows(a);
        assertTrue("expected bound server rows in Recommended, got " + rows.size(),
                rows.size() >= 1);
        int visibleSized = 0;
        for (View row : rows) {
            if (row.getVisibility() == View.VISIBLE
                    && row.getWidth() > 0 && row.getHeight() > 0) {
                visibleSized++;
            }
        }
        assertTrue("Fastest section must still show sized quality rows, got "
                + visibleSized + " of " + rows.size(), visibleSized >= 1);
        c.pause().stop().destroy();
    }
}
