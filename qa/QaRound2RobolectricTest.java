import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import android.app.Notification;
import android.content.Context;
import android.text.TextUtils;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;
import androidx.core.content.ContextCompat;
import com.google.android.material.card.MaterialCardView;
import com.hamkar.v2plus.R;
import com.hamkar.v2plus.bg.VPNService;
import com.hamkar.v2plus.core.AppState;
import com.hamkar.v2plus.core.CoreDispatcher;
import com.hamkar.v2plus.types.ServerConfig;
import com.hamkar.v2plus.ui.ConfigAdapter;
import com.hamkar.v2plus.ui.MainActivity;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.android.controller.ServiceController;
import org.robolectric.shadows.ShadowLooper;
import org.robolectric.shadows.ShadowService;

/**
 * Round-2 QA (user feedback on v1.2.3): server name must stay on one
 * line, the select-check beside configs is removed (selection shown
 * by tint), ping numbers must not display absurdly high, and the
 * foreground notification must show the config name with Disconnect
 * and Stop actions plus upload/download speeds.
 *
 * Written before the fixes landed: row/notification/ping-cap tests
 * are expected RED on v1.2.3 code and GREEN at integration.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36)
public class QaRound2RobolectricTest {

    private MainActivity launchMain() {
        ActivityController<MainActivity> c = Robolectric.buildActivity(MainActivity.class);
        MainActivity a = c.create().start().resume().visible().get();
        ShadowLooper.idleMainLooper();
        return a;
    }

    private ConfigAdapter.Holder bindRow(MainActivity a, List<ServerConfig> configs, int pos) {
        ConfigAdapter adapter = new ConfigAdapter(configs, true, a);
        ViewGroup parent = new android.widget.FrameLayout(a);
        ConfigAdapter.Holder holder = adapter.onCreateViewHolder(parent, 0);
        adapter.onBindViewHolder(holder, pos);
        return holder;
    }

    private List<ServerConfig> twoConfigs() {
        List<ServerConfig> configs = new ArrayList<>();
        ServerConfig first = new ServerConfig(
                "🇫🇮 FI - Private 2 ( در مصرف صرفه جویی کنید ) very long name", "{}");
        first.setPingVal(42L);
        ServerConfig second = new ServerConfig("🇸🇪 SE - Private", "{}");
        second.setPingVal(87L);
        configs.add(first);
        configs.add(second);
        return configs;
    }

    @Test
    public void serverRow_nameSingleLineEllipsized() {
        MainActivity a = launchMain();
        AppState.INSTANCE.setDarkMode(false);
        ConfigAdapter.Holder holder = bindRow(a, twoConfigs(), 0);
        TextView name = holder.itemView.findViewById(R.id.config_name);
        assertNotNull("config_name", name);
        assertEquals("server name must be single-line", 1, name.getMaxLines());
        assertEquals("server name must ellipsize at end",
                TextUtils.TruncateAt.END, name.getEllipsize());
    }

    @Test
    public void serverRow_noSelectCheck_selectionShownByTint() {
        MainActivity a = launchMain();
        AppState.INSTANCE.setDarkMode(false);
        int previousSelected = AppState.INSTANCE.getSelectedPos();
        try {
            AppState.INSTANCE.setSelectedPos(0);
            List<ServerConfig> configs = twoConfigs();

            ConfigAdapter.Holder selected = bindRow(a, configs, 0);
            View check = selected.itemView.findViewById(
                    a.getResources().getIdentifier("config_check", "id", a.getPackageName()));
            assertTrue("select-check must be absent or not visible on selected row",
                    check == null || check.getVisibility() != View.VISIBLE);

            ConfigAdapter.Holder unselected = bindRow(a, configs, 1);
            MaterialCardView selectedCard = (MaterialCardView) selected.itemView;
            MaterialCardView unselectedCard = (MaterialCardView) unselected.itemView;
            int selectedBg = selectedCard.getCardBackgroundColor().getDefaultColor();
            int unselectedBg = unselectedCard.getCardBackgroundColor().getDefaultColor();
            assertNotEquals("selection tint must differ from unselected background",
                    unselectedBg, selectedBg);
            int expectedTint = ContextCompat.getColor(a,
                    a.getResources().getIdentifier(
                            "selectedConfBgLight", "color", a.getPackageName()));
            assertEquals("selected row uses selection tint color", expectedTint, selectedBg);
        } finally {
            AppState.INSTANCE.setSelectedPos(previousSelected);
        }
    }

    @Test
    public void serverRow_pingDisplayNotAbsurdlyHigh() {
        MainActivity a = launchMain();
        AppState.INSTANCE.setDarkMode(false);
        List<ServerConfig> configs = twoConfigs();
        // A raw probe value far above any real RTT (user: numbers shown
        // very high; previously max ~100ms). Display must cap/scale it,
        // never render the raw thousands.
        configs.get(0).setPingVal(5000L);
        ConfigAdapter.Holder holder = bindRow(a, configs, 0);
        TextView ping = holder.itemView.findViewById(R.id.config_ping);
        String text = String.valueOf(ping.getText());
        Matcher m = Pattern.compile("(\\d+)\\s*ms").matcher(text);
        if (m.find()) {
            long shown = Long.parseLong(m.group(1));
            assertTrue("ping display capped (shown=" + shown + " text=" + text + ")",
                    shown <= 999L);
        } else {
            // Non-numeric rendering (e.g. ">999ms" handled above, or a
            // timeout label) is acceptable; raw 5000 is not.
            assertTrue("ping text must not contain raw 5000: " + text,
                    !text.contains("5000"));
        }
        System.out.println("QA round2 ping display for raw 5000: " + text);
    }

    @Test
    public void notification_titleIsConfigName_withDisconnectAndStopActionsAndSpeeds() {
        ServiceController<VPNService> controller = Robolectric.buildService(VPNService.class);
        VPNService service = controller.create().get();
        CoreDispatcher dispatcher = service.getDispatcher();
        dispatcher.setProfileName("🇫🇮 FI - Private 2");
        dispatcher.ensureForeground(false);
        ShadowLooper.idleMainLooper();

        ShadowService shadow = Shadows.shadowOf(service);
        Notification notification = shadow.getLastForegroundNotification();
        assertNotNull("foreground notification posted", notification);

        CharSequence title = notification.extras.getCharSequence(Notification.EXTRA_TITLE);
        assertEquals("notification title is the config name",
                "🇫🇮 FI - Private 2", String.valueOf(title));

        assertNotNull("notification has actions", notification.actions);
        List<String> actionTitles = new ArrayList<>();
        for (Notification.Action action : notification.actions) {
            actionTitles.add(String.valueOf(action.title));
        }
        System.out.println("QA round2 notification actions=" + actionTitles);
        boolean hasDisconnect = false;
        boolean hasStop = false;
        for (String t : actionTitles) {
            if (t.equalsIgnoreCase("Disconnect")) hasDisconnect = true;
            if (t.equalsIgnoreCase("Stop")) hasStop = true;
        }
        assertTrue("Disconnect action present: " + actionTitles, hasDisconnect);
        assertTrue("Stop action present: " + actionTitles, hasStop);

        CharSequence text = notification.extras.getCharSequence(Notification.EXTRA_TEXT);
        CharSequence bigText = notification.extras.getCharSequence(Notification.EXTRA_BIG_TEXT);
        String body = String.valueOf(text) + " " + String.valueOf(bigText);
        System.out.println("QA round2 notification body=" + body);
        // ensureForeground before tunnel start shows the Connecting
        // state; speeds appear once Connected (formatting is covered
        // by VpnNotificationTest/SpeedFormatTest unit tests).
        assertTrue("notification shows speeds or connecting state: " + body,
                body.contains("/s") || body.contains("Connecting"));
        controller.destroy();
    }
}
