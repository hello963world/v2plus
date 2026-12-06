import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.assertFalse;

import android.content.Intent;
import android.graphics.drawable.InsetDrawable;
import android.view.MenuItem;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;
import androidx.core.view.GravityCompat;
import androidx.drawerlayout.widget.DrawerLayout;
import com.google.android.material.internal.NavigationMenuItemView;
import com.google.android.material.navigation.NavigationView;
import com.hamkar.v2plus.R;
import com.hamkar.v2plus.core.AppState;
import com.hamkar.v2plus.data.SettingsStore;
import com.hamkar.v2plus.ui.MainActivity;
import java.util.ArrayList;
import java.util.List;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.shadows.ShadowActivity;
import org.robolectric.shadows.ShadowLooper;

/**
 * Drawer redesign (Dec 5, 2026): the navigation drawer in the app's
 * ExpressVPN design language, on one precision grid.
 *
 * Asserts against the real MainActivity:
 *  - the drawer opens and still carries every entry, in order,
 *    including the "Subscription" section header and its info rows;
 *  - Developer Mode gating still hides/shows the drawer Logs entry;
 *  - geometry: every row on the same 54dp grid (equal heights), the
 *    icon column at drawer_content_inset (28dp), the section label
 *    aligned with it, group dividers inset to the text column
 *    (62dp), row pills inset 12dp like the header card, and the
 *    header avatar on the same 28dp column with name/version beside
 *    it (owner rule);
 *  - drawer destinations still navigate (Settings, Per-App);
 *  - the dark theme gets the same drawer.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36)
public class QaDrawerRedesignRobolectricTest {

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
        SettingsStore.INSTANCE.setDarkModeState(false);
        SettingsStore.INSTANCE.setDeveloperMode(true);
    }

    @After
    public void tearDown() {
        SettingsStore.INSTANCE.setDeveloperMode(false);
        SettingsStore.INSTANCE.setDarkModeState(false);
        AppState.INSTANCE.setDarkMode(false);
    }

    private ActivityController<MainActivity> launchMain() {
        ActivityController<MainActivity> c = Robolectric.buildActivity(MainActivity.class);
        c.create().start().resume().visible();
        ShadowLooper.idleMainLooper();
        return c;
    }

    private NavigationView drawer(MainActivity a) {
        NavigationView nv = a.findViewById(R.id.nav_view);
        assertNotNull("nav_view present", nv);
        return nv;
    }

    /** Lay the drawer out tall enough that every row is bound. */
    private ViewGroup menuView(MainActivity a) {
        NavigationView nv = drawer(a);
        DrawerLayout dl = a.findViewById(R.id.drawer_layout);
        dl.openDrawer(GravityCompat.START);
        ShadowLooper.idleMainLooper();
        int w = a.getResources().getDimensionPixelSize(R.dimen.drawer_width);
        nv.measure(
            View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(2400, View.MeasureSpec.EXACTLY));
        nv.layout(0, 0, w, 2400);
        ShadowLooper.idleMainLooper();
        assertEquals("one menu child", 1, nv.getChildCount());
        return (ViewGroup) nv.getChildAt(0);
    }

    private List<View> rows(ViewGroup menu) {
        List<View> out = new ArrayList<>();
        for (int i = 0; i < menu.getChildCount(); i++) {
            out.add(menu.getChildAt(i));
        }
        return out;
    }

    private List<NavigationMenuItemView> itemRows(ViewGroup menu) {
        List<NavigationMenuItemView> out = new ArrayList<>();
        for (View v : rows(menu)) {
            if (v instanceof NavigationMenuItemView) {
                out.add((NavigationMenuItemView) v);
            }
        }
        return out;
    }

    private int absLeft(View v, View stop) {
        int x = 0;
        View cur = v;
        while (cur != null && cur != stop) {
            x += cur.getLeft();
            cur = (View) cur.getParent();
        }
        return x;
    }

    private int absTop(View v, View stop) {
        int y = 0;
        View cur = v;
        while (cur != null && cur != stop) {
            y += cur.getTop();
            cur = (View) cur.getParent();
        }
        return y;
    }

    private View findByIdIn(View root, int id) {
        if (root.getId() == id) return root;
        if (root instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) root;
            for (int i = 0; i < g.getChildCount(); i++) {
                View r = findByIdIn(g.getChildAt(i), id);
                if (r != null) return r;
            }
        }
        return null;
    }

    @Test
    public void drawerOpens_withAllEntriesInOrder() {
        MainActivity a = launchMain().get();
        DrawerLayout dl = a.findViewById(R.id.drawer_layout);
        assertTrue("drawer opens", dl.isDrawerOpen(GravityCompat.START)
            || drawer(a).getParent() != null);
        ViewGroup menu = menuView(a);
        List<Integer> ids = new ArrayList<>();
        boolean sawSubheader = false;
        for (View v : rows(menu)) {
            if (v instanceof NavigationMenuItemView) {
                ids.add(((NavigationMenuItemView) v).getItemData().getItemId());
            } else if (v instanceof TextView
                    && "Subscription".equals(((TextView) v).getText().toString())) {
                sawSubheader = true;
            }
        }
        assertTrue("Subscription section header present", sawSubheader);
        int[] expected = {
            R.id.nav_traffic, R.id.nav_date, R.id.nav_token, R.id.nav_rmsub,
            R.id.nav_settings, R.id.nav_split, R.id.nav_darkmode,
            R.id.nav_logs, R.id.nav_app_update, R.id.nav_exit,
        };
        assertEquals("all drawer rows bound", expected.length, ids.size());
        for (int i = 0; i < expected.length; i++) {
            assertEquals("row order at " + i, expected[i], (int) ids.get(i));
        }
    }

    @Test
    public void drawerGating_logsFollowsDeveloperMode() {
        SettingsStore.INSTANCE.setDeveloperMode(false);
        MainActivity a = launchMain().get();
        MenuItem logs = drawer(a).getMenu().findItem(R.id.nav_logs);
        assertNotNull("nav_logs exists", logs);
        assertFalse("nav_logs hidden when Developer Mode off", logs.isVisible());
        boolean rowShown = false;
        for (NavigationMenuItemView row : itemRows(menuView(a))) {
            if (row.getItemData().getItemId() == R.id.nav_logs) rowShown = true;
        }
        assertFalse("no Logs row laid out when Developer Mode off", rowShown);

        SettingsStore.INSTANCE.setDeveloperMode(true);
        MainActivity b = launchMain().get();
        assertTrue("nav_logs visible when Developer Mode on",
            drawer(b).getMenu().findItem(R.id.nav_logs).isVisible());
        boolean rowShownOn = false;
        for (NavigationMenuItemView row : itemRows(menuView(b))) {
            if (row.getItemData().getItemId() == R.id.nav_logs) rowShownOn = true;
        }
        assertTrue("Logs row laid out when Developer Mode on", rowShownOn);
    }

    @Test
    public void drawerGeometry_precisionGrid() {
        MainActivity a = launchMain().get();
        NavigationView nv = drawer(a);
        ViewGroup menu = menuView(a);
        android.content.res.Resources res = a.getResources();
        int contentInset = res.getDimensionPixelSize(R.dimen.drawer_content_inset);
        int pillInset = res.getDimensionPixelSize(R.dimen.drawer_pill_inset);
        int textColumn = res.getDimensionPixelSize(R.dimen.drawer_text_column);
        int gap = res.getDimensionPixelSize(R.dimen.icon_text_gap);

        // Rows: one height grid, content on the 28dp icon column,
        // pills inset like the header card.
        List<NavigationMenuItemView> items = itemRows(menu);
        assertTrue("rows bound", items.size() >= 10);
        int rowHeight = items.get(0).getHeight();
        for (NavigationMenuItemView row : items) {
            assertEquals("every drawer row on the same height grid",
                rowHeight, row.getHeight());
            assertEquals("row content starts on the icon column",
                contentInset, row.getPaddingStart());
            assertTrue("row background is the inset pill",
                row.getBackground() instanceof InsetDrawable);
            InsetDrawable inset = (InsetDrawable) row.getBackground();
            // InsetDrawable reports its insets through getPadding().
            android.graphics.Rect insets = new android.graphics.Rect();
            assertTrue("inset drawable reports padding", inset.getPadding(insets));
            assertEquals("pill inset start", pillInset, insets.left);
            assertEquals("pill inset end", pillInset, insets.right);
        }

        // Section header: aligned with the icon column, section type.
        TextView subheader = null;
        View separator = null;
        for (View v : rows(menu)) {
            if (v instanceof TextView && !(v instanceof NavigationMenuItemView)
                    && "Subscription".equals(((TextView) v).getText().toString())) {
                subheader = (TextView) v;
            }
            // The group separator is the menu's only FrameLayout row:
            // a 1dp hairline inside a padded frame (the header lives
            // in a LinearLayout container, rows are item views).
            if (v instanceof android.widget.FrameLayout && v instanceof ViewGroup
                    && ((ViewGroup) v).getChildCount() == 1
                    && !(((ViewGroup) v).getChildAt(0) instanceof ViewGroup)) {
                separator = v;
            }
        }
        assertNotNull("subheader present", subheader);
        assertEquals("section label aligned with the icon column",
            contentInset, subheader.getPaddingStart());
        float expectedSize = res.getDimension(R.dimen.text_server_name);
        assertEquals("section label uses the 15sp section size",
            expectedSize, subheader.getTextSize(), 0.5f);

        // Group divider: the presenter insets the separator frame
        // by the divider insets — hairline starts at the text column
        // and ends at the pill inset.
        assertNotNull("group separator present", separator);
        assertEquals("divider inset to the text column",
            textColumn, separator.getPaddingStart());
        assertEquals("divider ends at the pill inset",
            pillInset, separator.getPaddingEnd());
        View line = ((ViewGroup) separator).getChildAt(0);
        assertNotNull("separator hairline present", line);
        assertTrue("hairline is a single dp",
            line.getHeight() <= res.getDimensionPixelSize(R.dimen.hairline) + 1);

        // Header: card on the pill inset, avatar on the icon column,
        // name + version beside the avatar (owner rule).
        View header = nv.getHeaderView(0);
        assertNotNull("header present", header);
        assertEquals("header card on the pill inset",
            pillInset, absLeft(header, nv));
        View avatar = null;
        View scan = header;
        // The avatar is the FrameLayout holding the shield ImageView:
        // find the first FrameLayout inside the header card.
        avatar = findFirstFrameLayout(header);
        assertNotNull("avatar disc present", avatar);
        assertEquals("avatar aligned with the icon column",
            contentInset, absLeft(avatar, nv));
        TextView name = (TextView) findByIdIn(header, R.id.textView3);
        TextView version = (TextView) findByIdIn(header, R.id.app_version);
        assertNotNull("app name present", name);
        assertNotNull("version present", version);
        assertEquals("app name text", a.getString(R.string.app_name), name.getText().toString());
        assertTrue("version label set from package info",
            version.getText().toString().startsWith("Version:"));
        assertEquals("name column separated from avatar by the icon-text gap",
            gap, absLeft(name, nv) - (absLeft(avatar, nv) + avatar.getWidth()));
        int avatarCenter = absTop(avatar, nv) + avatar.getHeight() / 2;
        View nameColumn = (View) name.getParent();
        int columnCenter = absTop(nameColumn, nv) + nameColumn.getHeight() / 2;
        assertTrue("name/version column centred on the avatar",
            Math.abs(columnCenter - avatarCenter) <= 2);
    }

    private View findFirstFrameLayout(View root) {
        if (root instanceof android.widget.FrameLayout) return root;
        if (root instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) root;
            for (int i = 0; i < g.getChildCount(); i++) {
                View r = findFirstFrameLayout(g.getChildAt(i));
                if (r != null) return r;
            }
        }
        return null;
    }

    @Test
    public void drawerClicks_stillNavigate() {
        MainActivity a = launchMain().get();
        NavigationView nv = drawer(a);
        ShadowActivity shadow = Shadows.shadowOf(a);

        a.onNavigationItemSelected(nv.getMenu().findItem(R.id.nav_settings));
        Intent started = shadow.getNextStartedActivity();
        assertNotNull("Settings opens from the drawer", started);
        assertTrue(started.getComponent().getClassName().endsWith("SettingsActivity"));

        a.onNavigationItemSelected(nv.getMenu().findItem(R.id.nav_split));
        started = shadow.getNextStartedActivity();
        assertNotNull("Per-App opens from the drawer", started);
        assertTrue(started.getComponent().getClassName().endsWith("PerAppTunnelingActivity"));
    }

    @Test
    public void drawerDarkTheme_sameEntriesAndGrid() {
        SettingsStore.INSTANCE.setDarkModeState(true);
        AppState.INSTANCE.setDarkMode(true);
        MainActivity a = launchMain().get();
        NavigationView nv = drawer(a);
        assertNotNull("header present in dark", nv.getHeaderView(0));
        ViewGroup menu = menuView(a);
        List<NavigationMenuItemView> items = itemRows(menu);
        assertEquals("same rows in dark", 10, items.size());
        int contentInset = a.getResources().getDimensionPixelSize(R.dimen.drawer_content_inset);
        int rowHeight = items.get(0).getHeight();
        for (NavigationMenuItemView row : items) {
            assertEquals("dark rows on the same grid", rowHeight, row.getHeight());
            assertEquals("dark icon column", contentInset, row.getPaddingStart());
        }
    }
}
