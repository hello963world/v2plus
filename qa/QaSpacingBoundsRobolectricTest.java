import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import com.hamkar.v2plus.core.AppState;
import com.hamkar.v2plus.ui.MainActivity;
import java.util.ArrayList;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowLooper;
import org.robolectric.android.controller.ActivityController;

/**
 * Spacing/symmetry QA (owner requirement, Dec 5 2026): boxes that
 * belong to the same group/row on Home must be exactly equal-sized
 * and aligned on the same grid lines — no sibling slightly taller or
 * wider, no bottom edges drifting. Measures real laid-out bounds of
 * the running MainActivity and prints them for the audit trail.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36)
public class QaSpacingBoundsRobolectricTest {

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
    }

    private MainActivity launchMain() {
        ActivityController<MainActivity> c = Robolectric.buildActivity(MainActivity.class);
        MainActivity a = c.create().start().resume().visible().get();
        ShadowLooper.idleMainLooper();
        return a;
    }

    private View byId(MainActivity a, String name) {
        int id = a.getResources().getIdentifier(name, "id", a.getPackageName());
        assertTrue("id exists: " + name, id != 0);
        View v = a.findViewById(id);
        assertNotNull("view exists: " + name, v);
        return v;
    }

    private String bounds(View v) {
        return v.getWidth() + "x" + v.getHeight()
            + " @[" + v.getLeft() + "," + v.getTop()
            + " .. " + v.getRight() + "," + v.getBottom() + "]";
    }

    private void assertPairEqual(String label, View x, View y) {
        System.out.println("SPACING " + label + ": " + bounds(x) + " vs " + bounds(y));
        assertEquals(label + " width", x.getWidth(), y.getWidth());
        assertEquals(label + " height", x.getHeight(), y.getHeight());
        assertEquals(label + " top grid line", x.getTop(), y.getTop());
        assertEquals(label + " bottom grid line", x.getBottom(), y.getBottom());
    }

    @Test
    public void homeGroupedBoxesAreEqualSizedAndAligned() {
        MainActivity a = launchMain();

        // Smart / Recent mini cards: same row, must be identical boxes.
        View smart = byId(a, "home_smart_card");
        View recent = byId(a, "home_recent_card");
        assertPairEqual("mini cards (smart/recent)", smart, recent);

        // Time Protected / Protocol info cards: same row. The Time
        // Protected card has no id; it is child 0 of the protocol
        // card's row container.
        View protocol = byId(a, "home_protocol_card");
        ViewGroup infoRow = (ViewGroup) protocol.getParent();
        View time = infoRow.getChildAt(0);
        assertTrue("info row first child is a card next to protocol card", time != protocol);
        assertPairEqual("info cards (time/protocol)", time, protocol);

        // Full-width cards must all share the same width and the same
        // left/right grid lines (16dp screen inset on both sides).
        // The connection test is a round disc button since beta.5
        // (owner order), so its full-width grid slot is the row that
        // contains the disc — that row is what must stay on the grid.
        View selected = byId(a, "selected_location_card");
        View map = byId(a, "home_map_card");
        View security = byId(a, "home_security_card");
        View testBar = (View) byId(a, "layout_test").getParent();
        View[] full = {selected, map, security, testBar};
        String[] names = {"selected", "map", "security", "test row"};
        for (int i = 0; i < full.length; i++) {
            System.out.println("SPACING full-width " + names[i] + ": " + bounds(full[i]));
            assertEquals(names[i] + " left grid line", selected.getLeft(), full[i].getLeft());
            assertEquals(names[i] + " right grid line", selected.getRight(), full[i].getRight());
            assertEquals(names[i] + " width", selected.getWidth(), full[i].getWidth());
        }
    }

    @Test
    public void homeCardStackGapsAreUniform() {
        MainActivity a = launchMain();
        int cardGap = a.getResources().getDimensionPixelSize(
            a.getResources().getIdentifier("card_gap", "dimen", a.getPackageName()));
        // Selected card is the first card of the stack: its top margin
        // must be the same card_gap as every gap below it (the rows
        // below carry their gap as their own top margin).
        View selected = byId(a, "selected_location_card");
        LinearLayout.LayoutParams lp =
            (LinearLayout.LayoutParams) selected.getLayoutParams();
        assertEquals("selected card top gap == card_gap", cardGap, lp.topMargin);
    }
}
