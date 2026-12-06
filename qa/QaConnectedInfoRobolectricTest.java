import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import android.content.Intent;
import android.view.View;
import android.widget.ImageView;
import android.widget.TextView;
import com.hamkar.v2plus.R;
import com.hamkar.v2plus.bg.VPNService;
import com.hamkar.v2plus.core.AppState;
import com.hamkar.v2plus.types.ServerConfig;
import com.hamkar.v2plus.ui.MainActivity;
import com.hamkar.v2plus.ui.ServerEndpointInfo;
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
 * Connected server info on the home Selected card (beta.5, owner
 * order Dec 5, 2026: "server destination IPs and logos are not
 * displayed when connected") + the round speed-test button
 * ("the speed test button must be round like the button above it").
 *
 * Pins:
 *  - a selected server shows its brand logo + label on the card in
 *    every state (endpoint host as fallback when no brand resolves);
 *  - while connected, the card additionally shows the server IP —
 *    the endpoint's resolved address, obtained through the
 *    ServerEndpointInfo seam, which these tests replace with a
 *    fixture (no real DNS);
 *  - the card's height is identical disconnected vs connected (the
 *    IP row is always laid out, only its visibility flips);
 *  - disconnect clears the stored IP and hides the row again;
 *  - the speed-test control is a round disc: touch_target across,
 *    width == height, with the state/result text beside it (not
 *    inside it), and the row it sits in keeps the card grid width.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36, qualifiers = "w360dp-h640dp-xxhdpi")
public class QaConnectedInfoRobolectricTest {

    private static final String FIXTURE_IP = "203.0.113.7";

    private ServerEndpointInfo.HostResolver originalResolver;
    private ActivityController<MainActivity> controller;
    private MainActivity activity;

    private ServerConfig hetzner() {
        ServerConfig c = new ServerConfig(
                "🇩🇪 DE - Hetzner",
                "[{\"address\":\"de1.your-server.de\",\"port\":443}]");
        c.setProto("xray+vmess");
        return c;
    }

    private ServerConfig anonymous() {
        ServerConfig c = new ServerConfig(
                "Mystery",
                "[{\"address\":\"node42.example.org\",\"port\":8443}]");
        c.setProto("singbox+vless");
        return c;
    }

    @Before
    public void setUp() {
        originalResolver = ServerEndpointInfo.INSTANCE.getHostResolver();
        // Fixture DNS: every host resolves to the fixture address.
        ServerEndpointInfo.INSTANCE.setHostResolver(host -> FIXTURE_IP);
        AppState.INSTANCE.setConnected(false);
        AppState.INSTANCE.setConnecting(false);
        AppState.INSTANCE.setAutoConnecting(false);
        AppState.INSTANCE.setKillSwitchBlocking(false);
        AppState.INSTANCE.setConnectedServerIp(null);
        AppState.INSTANCE.setConnectedServerIpHost(null);
    }

    @After
    public void tearDown() {
        ServerEndpointInfo.INSTANCE.setHostResolver(originalResolver);
        AppState.INSTANCE.setConnected(false);
        AppState.INSTANCE.setConnectedServerIp(null);
        AppState.INSTANCE.setConnectedServerIpHost(null);
        if (controller != null) {
            controller.pause().stop().destroy();
            controller = null;
            activity = null;
        }
    }

    private MainActivity launch(ServerConfig selected) {
        ArrayList<ServerConfig> configs = new ArrayList<>();
        if (selected != null) {
            configs.add(selected);
            AppState.INSTANCE.setSelectedConfig(selected);
            AppState.INSTANCE.setSelectedPos(0);
        } else {
            AppState.INSTANCE.setSelectedConfig(null);
            AppState.INSTANCE.setSelectedPos(0);
        }
        AppState.INSTANCE.setConfigs(configs);
        controller = Robolectric.buildActivity(MainActivity.class);
        activity = controller.create().start().resume().visible().get();
        ShadowLooper.idleMainLooper();
        return activity;
    }

    private View brandRow() {
        return activity.findViewById(R.id.home_selected_brand_row);
    }

    private View ipRow() {
        return activity.findViewById(R.id.home_selected_ip_row);
    }

    private int measureCardHeight() {
        View card = activity.findViewById(R.id.selected_location_card);
        int w = View.MeasureSpec.makeMeasureSpec(1000, View.MeasureSpec.EXACTLY);
        int h = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED);
        card.measure(w, h);
        return card.getMeasuredHeight();
    }

    /** The resolver runs on a background thread; pump until it publishes. */
    private void awaitPublishedIp() throws Exception {
        long deadline = System.currentTimeMillis() + 5000;
        while (System.currentTimeMillis() < deadline) {
            ShadowLooper.idleMainLooper();
            if (AppState.INSTANCE.getConnectedServerIp() != null) {
                ShadowLooper.idleMainLooper();
                return;
            }
            Thread.sleep(25);
        }
        fail("connected server IP was not resolved/published in time");
    }

    @Test
    public void selectedCardShowsBrandAndHostFallbackWhileDisconnected() {
        launch(hetzner());
        assertEquals("brand row visible", View.VISIBLE, brandRow().getVisibility());
        TextView brand = activity.findViewById(R.id.home_selected_brand);
        assertEquals("Hetzner", brand.getText().toString());
        assertNotNull("brand icon bound",
                ((ImageView) activity.findViewById(R.id.home_selected_brand_icon)).getDrawable());
        // IP row is laid out but invisible while disconnected.
        assertEquals("ip row reserved-invisible", View.INVISIBLE, ipRow().getVisibility());
        TextView ip = activity.findViewById(R.id.home_selected_ip);
        assertEquals("", ip.getText().toString());
    }

    @Test
    public void selectedCardFallsBackToEndpointHostWhenBrandUnknown() {
        launch(anonymous());
        assertEquals("brand row visible via host fallback",
                View.VISIBLE, brandRow().getVisibility());
        TextView brand = activity.findViewById(R.id.home_selected_brand);
        assertEquals("node42.example.org", brand.getText().toString());
    }

    @Test
    public void noServerSelectedHidesBrandRow() {
        launch(null);
        assertEquals("brand row gone with no server",
                View.GONE, brandRow().getVisibility());
        assertEquals("ip row still reserved-invisible",
                View.INVISIBLE, ipRow().getVisibility());
    }

    @Test
    public void connectedCardShowsResolvedServerIpAndKeepsCardHeight() throws Exception {
        launch(hetzner());
        int disconnectedHeight = measureCardHeight();
        assertEquals(View.INVISIBLE, ipRow().getVisibility());

        // Flip to connected through the real broadcast path.
        Intent connected = new Intent(VPNService.ACTION_CONNECTION_INFO)
                .setPackage(activity.getPackageName())
                .putExtra(VPNService.EXTRA_STATE, VPNService.STATE_CONNECTED);
        activity.sendBroadcast(connected);
        ShadowLooper.idleMainLooper();
        assertTrue("broadcast marked us connected", AppState.INSTANCE.isConnected());

        awaitPublishedIp();
        assertEquals(FIXTURE_IP, AppState.INSTANCE.getConnectedServerIp());
        assertEquals("de1.your-server.de", AppState.INSTANCE.getConnectedServerIpHost());
        assertEquals("ip row visible while connected",
                View.VISIBLE, ipRow().getVisibility());
        TextView ip = activity.findViewById(R.id.home_selected_ip);
        assertTrue("ip text carries the resolved address, got: " + ip.getText(),
                ip.getText().toString().contains(FIXTURE_IP));
        assertEquals("card height must not jump between states",
                disconnectedHeight, measureCardHeight());
    }

    @Test
    public void disconnectClearsServerIp() throws Exception {
        AppState.INSTANCE.setConnected(true);
        launch(hetzner());
        awaitPublishedIp();
        assertEquals(View.VISIBLE, ipRow().getVisibility());

        Intent disconnected = new Intent(VPNService.ACTION_CONNECTION_INFO)
                .setPackage(activity.getPackageName())
                .putExtra(VPNService.EXTRA_STATE, VPNService.STATE_DISCONNECTED);
        activity.sendBroadcast(disconnected);
        ShadowLooper.idleMainLooper();

        assertNull("stored ip cleared on disconnect",
                AppState.INSTANCE.getConnectedServerIp());
        assertNull("stored ip host cleared on disconnect",
                AppState.INSTANCE.getConnectedServerIpHost());
        assertEquals("ip row back to reserved-invisible",
                View.INVISIBLE, ipRow().getVisibility());
    }

    @Test
    public void speedTestControlIsARoundDiscWithTextBesideIt() {
        launch(hetzner());
        View disc = activity.findViewById(R.id.layout_test);
        assertNotNull("speed test control present", disc);
        int touchPx = activity.getResources()
                .getDimensionPixelSize(R.dimen.touch_target);
        assertEquals("disc diameter token (width)", touchPx, disc.getLayoutParams().width);
        assertEquals("disc diameter token (height)", touchPx, disc.getLayoutParams().height);
        assertEquals("disc is round: laid-out width == height",
                disc.getWidth(), disc.getHeight());
        assertEquals("disc laid-out size is the token", touchPx, disc.getWidth());
        assertNotNull("disc has the round disc background", disc.getBackground());
        // The gauge glyph sits centred inside the disc.
        assertTrue("disc is a container for the glyph",
                disc instanceof android.view.ViewGroup);
        android.view.ViewGroup group = (android.view.ViewGroup) disc;
        assertEquals("one glyph child", 1, group.getChildCount());
        assertTrue("glyph is an ImageView", group.getChildAt(0) instanceof ImageView);
        // Results text keeps its home beside the disc, in the same row.
        TextView state = activity.findViewById(R.id.tv_test_state);
        assertNotNull("state/result text present", state);
        assertEquals("text is a sibling of the disc, not inside it",
                disc.getParent(), state.getParent());
        // The row keeps the full-width card grid.
        View card = activity.findViewById(R.id.selected_location_card);
        assertEquals("test row spans the card grid width",
                card.getWidth(), ((View) disc.getParent()).getWidth());
        // A tap while disconnected is inert and must not crash.
        assertTrue("disc is clickable", disc.performClick());
    }
}
