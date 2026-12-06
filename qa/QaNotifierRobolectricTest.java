import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;

import android.app.Activity;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.TextView;
import com.hamkar.v2plus.R;
import com.hamkar.v2plus.ui.Notifier;
import java.util.concurrent.TimeUnit;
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
 * In-app notification redesign (owner spec, Dec 6, 2026): the
 * central Notifier banner replaces the bottom Toasts. Pins:
 *  - the banner attaches to the decorView at the TOP of the
 *    screen with the standard horizontal inset,
 *  - the fixed style: white surface, black text (both themes),
 *  - one Lucide icon per kind, tinted with the kind colour,
 *  - replace-in-place (no stacking, no overlap), identical
 *    repeats included,
 *  - auto-dismiss after the short window.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36)
public class QaNotifierRobolectricTest {

    private Activity activity;
    private ActivityController<Activity> controller;

    @Before
    public void setUp() {
        controller = Robolectric.buildActivity(Activity.class);
        activity = controller.get();
        activity.setTheme(R.style.Theme_V2PLUS);
        controller.create().start().resume().visible();
        Notifier.INSTANCE.resetForTest();
    }

    @After
    public void tearDown() {
        Notifier.INSTANCE.resetForTest();
        controller.pause().stop().destroy();
    }

    private View banner() {
        return activity.getWindow().getDecorView().findViewById(R.id.notifier_banner);
    }

    private int countBanners() {
        ViewGroup decor = (ViewGroup) activity.getWindow().getDecorView();
        int n = 0;
        for (int i = 0; i < decor.getChildCount(); i++) {
            if (decor.getChildAt(i).getId() == R.id.notifier_banner) n++;
        }
        return n;
    }

    @Test
    public void banner_showsAtTop_whiteSurfaceBlackText() {
        Notifier.INSTANCE.show(activity, Notifier.Kind.INFO, "Hello", false);
        ShadowLooper.idleMainLooper();
        View b = banner();
        assertNotNull("banner attached", b);
        assertTrue("banner hangs off the decorView",
                b.getParent() == activity.getWindow().getDecorView());
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) b.getLayoutParams();
        int marginH = activity.getResources()
                .getDimensionPixelSize(R.dimen.screen_padding_h);
        assertEquals("standard horizontal inset (start)", marginH, lp.leftMargin);
        assertEquals("standard horizontal inset (end)", marginH, lp.rightMargin);
        assertTrue("anchored at the top, just under the status bar",
                lp.topMargin >= (int) (8 * activity.getResources()
                        .getDisplayMetrics().density));

        GradientDrawable bg = (GradientDrawable) b.getBackground();
        assertEquals("surface is WHITE (owner spec)",
                Color.WHITE, bg.getColor().getDefaultColor());
        TextView text = b.findViewById(R.id.notifier_text);
        assertEquals("Hello", text.getText().toString());
        assertEquals("text is BLACK (owner spec)",
                Color.BLACK, text.getCurrentTextColor());
    }

    @Test
    public void icon_perKind_withKindTint() {
        Object[][] cases = {
            {Notifier.Kind.SUCCESS, R.drawable.ic_notify_success, Color.rgb(0x0F, 0x86, 0x6C)},
            {Notifier.Kind.ERROR, R.drawable.ic_notify_error, Color.rgb(0xDA, 0x39, 0x40)},
            {Notifier.Kind.INFO, R.drawable.ic_notify_info, Color.BLACK},
            {Notifier.Kind.UPDATE, R.drawable.ic_notify_update, Color.rgb(0x0F, 0x86, 0x6C)},
        };
        for (Object[] c : cases) {
            Notifier.INSTANCE.show(activity, (Notifier.Kind) c[0], "msg " + c[0], false);
            ShadowLooper.idleMainLooper();
            ImageView icon = banner().findViewById(R.id.notifier_icon);
            assertEquals("icon for " + c[0],
                    (int) c[1],
                    shadowOf(icon.getDrawable()).getCreatedFromResId());
            assertEquals("tint for " + c[0],
                    (int) c[2], icon.getImageTintList().getDefaultColor());
        }
    }

    @Test
    public void newNotification_replaces_noStacking() {
        Notifier.INSTANCE.show(activity, Notifier.Kind.INFO, "first", false);
        ShadowLooper.idleMainLooper();
        Notifier.INSTANCE.show(activity, Notifier.Kind.ERROR, "second", false);
        ShadowLooper.idleMainLooper();
        assertEquals("still exactly one banner", 1, countBanners());
        TextView text = banner().findViewById(R.id.notifier_text);
        assertEquals("latest message wins", "second", text.getText().toString());
        // Identical repeat: no second banner, no glitch.
        Notifier.INSTANCE.show(activity, Notifier.Kind.ERROR, "second", false);
        ShadowLooper.idleMainLooper();
        assertEquals(1, countBanners());
    }

    @Test
    public void autoDismiss_afterShortWindow() {
        Notifier.INSTANCE.show(activity, Notifier.Kind.INFO, "bye", false);
        ShadowLooper.idleMainLooper();
        assertNotNull(banner());
        ShadowLooper.idleMainLooper(
                Notifier.DISMISS_SHORT_MS + 1000, TimeUnit.MILLISECONDS);
        ShadowLooper.idleMainLooper();
        assertNull("banner removed after the dismiss window + exit",
                banner());
    }
}
