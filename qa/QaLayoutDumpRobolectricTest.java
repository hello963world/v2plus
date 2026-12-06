import android.view.View;
import android.view.ViewGroup;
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
 * Diagnostic dump (auditor-tune investigation): prints the MainActivity
 * home hierarchy with LayoutAudit-style paths and laid-out bounds, in
 * the empty/disconnected state and in a connected state, so the
 * device-reported sibling_overlap pair
 * root/0/1/0/1/0/1/2/0/0/5/0/1 vs root/0/1/0/1/0/1/2/0/0/5/0/2
 * can be identified exactly. Identification result: the pair is the
 * map card's centred pin (home_map_pin) and its server label chip
 * (home_map_chip) — designed layers of the D6 map card, now exempted
 * in LayoutAuditor by id. The LogActivity dump doubles as the
 * regression test for the squeezed-to-0px log_clear button.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36)
public class QaLayoutDumpRobolectricTest {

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

    private String idName(View v) {
        try {
            if (v.getId() == View.NO_ID) return "";
            return v.getResources().getResourceEntryName(v.getId());
        } catch (Exception e) {
            return "?";
        }
    }

    private void walk(View v, String path, StringBuilder sb) {
        sb.append(path)
          .append(" ").append(v.getClass().getSimpleName())
          .append("[").append(idName(v)).append("]")
          .append(" vis=").append(v.getVisibility())
          .append(" shown=").append(v.isShown())
          .append(" bounds=").append(v.getLeft()).append(",").append(v.getTop())
          .append(" ").append(v.getWidth()).append("x").append(v.getHeight())
          .append(" elev=").append(v.getElevation())
          .append("\n");
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                walk(g.getChildAt(i), path + "/" + i, sb);
            }
        }
    }

    private void dump(String label, MainActivity a) {
        View decor = a.getWindow().getDecorView();
        // Force a full measure/layout at a phone-like size (1080x2400).
        int w = View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY);
        int h = View.MeasureSpec.makeMeasureSpec(2400, View.MeasureSpec.EXACTLY);
        decor.measure(w, h);
        decor.layout(0, 0, 1080, 2400);
        StringBuilder sb = new StringBuilder();
        sb.append("===== DUMP ").append(label).append(" =====\n");
        walk(decor, "root", sb);
        System.out.println(sb.toString());
    }

    @Test
    @Config(sdk = 36, qualifiers = "w360dp-h853dp-xxhdpi")
    public void dumpLogBar() {
        ActivityController<com.hamkar.v2plus.ui.LogActivity> c =
                Robolectric.buildActivity(com.hamkar.v2plus.ui.LogActivity.class);
        c.create().start().resume().visible();
        ShadowLooper.idleMainLooper();
        com.hamkar.v2plus.ui.LogActivity a = c.get();
        View decor = a.getWindow().getDecorView();
        System.out.println("DISPLAY density=" + a.getResources().getDisplayMetrics().density
                + " decorSize=" + decor.getWidth() + "x" + decor.getHeight());
        int w = View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY);
        int h = View.MeasureSpec.makeMeasureSpec(2400, View.MeasureSpec.EXACTLY);
        decor.measure(w, h);
        decor.layout(0, 0, 1080, 2400);
        StringBuilder sb = new StringBuilder();
        sb.append("===== DUMP LogActivity =====\n");
        walk(decor, "root", sb);
        System.out.println(sb.toString());
        View clear = a.findViewById(com.hamkar.v2plus.R.id.log_clear);
        System.out.println("LOG_CLEAR width=" + clear.getWidth()
                + " height=" + clear.getHeight()
                + " vis=" + clear.getVisibility() + " shown=" + clear.isShown());
        // Regression for the device report (2026-12-06): at phone
        // width/density the old single-row bar squeezed log_clear to
        // 0px. The two-row weighted bar must give it a real width.
        org.junit.Assert.assertTrue(
                "log_clear must have a usable width, was " + clear.getWidth(),
                clear.getWidth() >= 200);
        for (int id : new int[]{com.hamkar.v2plus.R.id.log_pause,
                com.hamkar.v2plus.R.id.log_copy_report,
                com.hamkar.v2plus.R.id.log_share}) {
            View b = a.findViewById(id);
            org.junit.Assert.assertTrue("bar button width " + b.getWidth(),
                    b.getWidth() >= 200);
        }
        c.pause().stop().destroy();
    }

    @Test
    public void dumpHomeStates() {
        ActivityController<MainActivity> c = Robolectric.buildActivity(MainActivity.class);
        c.create().start().resume().visible();
        ShadowLooper.idleMainLooper();
        MainActivity a = c.get();
        // The device sibling_overlap pair resolves to these two ids:
        // root/0/1/0/1/0/1/2/0/0/5/0/1 = home_map_pin (centred pin),
        // root/0/1/0/1/0/1/2/0/0/5/0/2 = home_map_chip (server label),
        // both inside home_map_card's FrameLayout.
        org.junit.Assert.assertNotNull("home_map_pin id resolves",
                a.findViewById(com.hamkar.v2plus.R.id.home_map_pin));
        org.junit.Assert.assertNotNull("home_map_chip id resolves",
                a.findViewById(com.hamkar.v2plus.R.id.home_map_chip));
        dump("disconnected-empty", a);

        AppState.INSTANCE.setConnected(true);
        c.pause();
        ShadowLooper.idleMainLooper();
        c.resume();
        ShadowLooper.idleMainLooper();
        dump("connected-flag", a);
        c.pause().stop().destroy();
    }
}
