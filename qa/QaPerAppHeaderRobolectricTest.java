import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import android.view.View;
import androidx.appcompat.widget.Toolbar;
import com.hamkar.v2plus.R;
import com.hamkar.v2plus.core.uilog.LayoutAudit;
import com.hamkar.v2plus.core.uilog.UiLog;
import com.hamkar.v2plus.ui.PerAppTunnelingActivity;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.shadows.ShadowLooper;

/**
 * Regression suite for the duplicate_header false positive Haruto's
 * phone reported on every Per-App Tunneling open (beta.3 diagnostic
 * report):
 *
 *   UI_ANOMALY kind=duplicate_header screen=PerAppTunnelingActivity
 *   count=2 headers=...[bypass_toolbar_light]'',
 *                     ...[header_view]''
 *
 * The screen is NOT double-headed: bypass_toolbar_* is the only
 * title bar (title "Per App Tunneling", Up affordance, save/reset
 * menu), and header_view is a sub-header block whose entire content
 * is the "Search apps" input. The layout auditor counted any
 * header-id block as a title header; LayoutAuditor now only counts
 * header units that actually render a title (see UiLogLogicTest
 * auditorIgnoresToolbarPlusSearchOnlyHeaderBlock /
 * auditorFlagsToolbarPlusTitledHeaderBlock for the pure rule).
 *
 * This suite runs the REAL audit walk over the REAL inflated
 * Per-App hierarchy and asserts no duplicate_header is recorded.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36)
public class QaPerAppHeaderRobolectricTest {

    @Test
    public void perAppScreen_toolbarPlusSearchBlock_noDuplicateHeader() {
        ActivityController<PerAppTunnelingActivity> c =
                Robolectric.buildActivity(PerAppTunnelingActivity.class);
        PerAppTunnelingActivity act = c.create().start().resume().visible().get();
        ShadowLooper.idleMainLooper();

        View toolbar = act.findViewById(R.id.bypass_toolbar_light);
        if (toolbar == null) toolbar = act.findViewById(R.id.bypass_toolbar_dark);
        View headerView = act.findViewById(R.id.header_view);
        assertNotNull("toolbar present", toolbar);
        assertNotNull("header_view present", headerView);
        assertNotNull("search field inside header_view",
                act.findViewById(R.id.bypass_search));
        assertTrue("toolbar carries the screen's only title",
                String.valueOf(((Toolbar) toolbar).getTitle())
                        .contains("Per App Tunneling"));

        // Give the hierarchy device-like geometry so the audit walk
        // sees the same sizes/positions it sees on the phone (the
        // header rules only consider views with real extents).
        View decor = act.getWindow().getDecorView();
        decor.measure(
                View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(2400, View.MeasureSpec.EXACTLY));
        decor.layout(0, 0, 1080, 2400);
        assertTrue("toolbar laid out", toolbar.getWidth() > 0);
        assertTrue("header_view laid out", headerView.getWidth() > 0);

        LayoutAudit.INSTANCE.run(act, "PerAppHeaderTest");
        String anomalies = UiLog.INSTANCE.anomaliesSection();
        assertFalse("toolbar + search-only header block must not be "
                        + "flagged as a doubled header; anomalies were:\n" + anomalies,
                anomalies.contains("kind=duplicate_header screen=PerAppHeaderTest"));

        c.pause().stop().destroy();
    }
}
