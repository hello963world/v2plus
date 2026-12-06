import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Rect;
import android.graphics.drawable.Drawable;
import android.util.DisplayMetrics;
import android.view.View;
import com.github.jorgecastilloprz.ConnectButtonState;
import com.github.jorgecastilloprz.FABProgressCircle;
import com.google.android.material.floatingactionbutton.FloatingActionButton;
import com.hamkar.v2plus.R;
import com.hamkar.v2plus.ui.ConnectButtonVisual;
import com.hamkar.v2plus.ui.MainActivity;
import java.lang.reflect.Method;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.android.controller.ActivityController;

/**
 * Connect-button geometry gate (owner order Dec 5, 2026: "make the
 * connect button bigger, and why is its icon crooked?").
 *
 * Device evidence before the fix: the power glyph sat tilted -8 degrees
 * in the DISCONNECTED resting state (a deliberate restingRotation in
 * ConnectButtonVisual) and rocked +/-16 degrees while CONNECTING, so on
 * the phone the icon read as crooked. The vector itself is centred:
 * the Lucide power glyph's painted bbox centre is (12.04, 11.98) of its
 * 24-unit viewport (<= 0.06dp off at 40dp), so placement was never the
 * problem — rotation was.
 *
 * These tests pin, at a device-like density (xxhdpi, 360dp wide):
 *  - the disc size equals the home_power_size token and the icon box
 *    equals the home_power_icon_size token;
 *  - the icon's painted rect (ImageView draw matrix + the FAB's
 *    centring padding) is centred on the disc centre within 1dp on
 *    both axes;
 *  - the glyph rotation is exactly 0 in every resting state;
 *  - the disc size does not shift between states, and the disc centre
 *    coincides with the stage (ring) centre.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36, qualifiers = "w360dp-h640dp-xxhdpi")
public class QaConnectButtonRobolectricTest {

    private static final ConnectButtonState[] STATES = {
        ConnectButtonState.DISCONNECTED,
        ConnectButtonState.CONNECTING,
        ConnectButtonState.CONNECTED,
        ConnectButtonState.BLOCKED,
    };

    private float dp(Activity a, float px) {
        DisplayMetrics dm = a.getResources().getDisplayMetrics();
        return px / dm.density;
    }

    private float dimenDp(Activity a, int resId) {
        DisplayMetrics dm = a.getResources().getDisplayMetrics();
        return a.getResources().getDimension(resId) / dm.density;
    }

    private ActivityController<MainActivity> controller;
    private MainActivity activity;
    private FloatingActionButton fab;
    private FABProgressCircle stage;

    private void setUpActivity() {
        controller = Robolectric.buildActivity(MainActivity.class);
        activity = controller.create().start().resume().visible().get();
        fab = activity.findViewById(R.id.fab);
        stage = activity.findViewById(R.id.fabProgressCircle);
        assertNotNull("connect FAB present", fab);
        assertNotNull("connect stage present", stage);
        // Force a full layout pass so every view has real bounds.
        View root = activity.getWindow().getDecorView();
        root.measure(
                View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(2400, View.MeasureSpec.EXACTLY));
        root.layout(0, 0, root.getMeasuredWidth(), root.getMeasuredHeight());
    }

    private void tearDown() {
        if (controller != null) {
            controller.pause().stop().destroy();
            controller = null;
        }
    }

    /** Rotation of the TransformingPowerIcon wrapper, via its public getter. */
    private float iconRotationDegrees() throws Exception {
        Object icon = fab.getTag(R.id.motion_connect_icon);
        assertNotNull("transforming power icon installed", icon);
        Method m = icon.getClass().getMethod("getRotationDegrees");
        m.setAccessible(true);
        return (Float) m.invoke(icon);
    }

    /**
     * The rect the icon's viewport is actually painted into, in FAB view
     * coordinates: ImageView draws the drawable through its draw matrix,
     * so map the drawable's intrinsic rect through it (identity matrix +
     * CENTER scale type = intrinsic rect centred by gravity).
     */
    private Rect drawnIconRect() throws Exception {
        Drawable d = fab.getDrawable();
        assertNotNull("icon drawable present", d);
        java.lang.reflect.Field fw = android.widget.ImageView.class
                .getDeclaredField("mDrawableWidth");
        fw.setAccessible(true);
        java.lang.reflect.Field fh = android.widget.ImageView.class
                .getDeclaredField("mDrawableHeight");
        fh.setAccessible(true);
        java.lang.reflect.Field fm = android.widget.ImageView.class
                .getDeclaredField("mDrawMatrix");
        fm.setAccessible(true);
        int dw = fw.getInt(fab);
        int dh = fh.getInt(fab);
        android.graphics.Matrix matrix = (android.graphics.Matrix) fm.get(fab);
        android.graphics.RectF rf = new android.graphics.RectF(0, 0, dw, dh);
        if (matrix != null) {
            matrix.mapRect(rf);
        }
        // Material FAB centres the glyph with equal view padding (its
        // impl only sets the image matrix scale); ImageView.onDraw
        // translates by (paddingLeft, paddingTop) before applying the
        // matrix, so the painted rect is the mapped rect shifted by the
        // padding.
        rf.offset(fab.getPaddingLeft(), fab.getPaddingTop());
        System.out.println("CONNBTN drawableIntrinsic=" + dw + "x" + dh
                + " matrix=" + matrix + " scaleType=" + fab.getScaleType()
                + " padding=" + fab.getPaddingLeft() + "," + fab.getPaddingTop()
                + " mapped=" + rf);
        Rect out = new Rect();
        rf.round(out);
        return out;
    }

    private void setState(ConnectButtonState state) {
        ConnectButtonVisual.INSTANCE.setConnectVisualState(fab, state, false);
    }

    @Test
    public void discAndIconMatchTokens_iconCenteredOnDisc() throws Exception {
        setUpActivity();
        try {
            float discDp = dimenDp(activity, R.dimen.home_power_size);
            float iconDp = dimenDp(activity, R.dimen.home_power_icon_size);
            System.out.println("CONNBTN disc token=" + discDp + "dp icon token=" + iconDp
                    + "dp fab=" + fab.getWidth() + "x" + fab.getHeight() + "px ("
                    + dp(activity, fab.getWidth()) + "dp)");

            assertEquals("disc width == home_power_size token",
                    discDp, dp(activity, fab.getWidth()), 0.6f);
            assertEquals("disc height == home_power_size token",
                    discDp, dp(activity, fab.getHeight()), 0.6f);

            // Draw once so ImageView configures its draw matrix.
            Bitmap bmp = Bitmap.createBitmap(
                    Math.max(1, fab.getWidth()), Math.max(1, fab.getHeight()),
                    Bitmap.Config.ARGB_8888);
            fab.draw(new Canvas(bmp));
            Rect b = drawnIconRect();
            System.out.println("CONNBTN icon drawnRect=" + b + " fabCenter=("
                    + fab.getWidth() / 2f + "," + fab.getHeight() / 2f + ")");
            assertTrue("icon drawn rect configured", b.width() > 0 && b.height() > 0);
            assertEquals("icon box == home_power_icon_size token",
                    iconDp, dp(activity, b.width()), 0.6f);
            float offX = dp(activity, b.centerX() - fab.getWidth() / 2f);
            float offY = dp(activity, b.centerY() - fab.getHeight() / 2f);
            System.out.println("CONNBTN icon centre offset dp=(" + offX + "," + offY + ")");
            assertEquals("icon centred horizontally within 1dp", 0f, offX, 1.0f);
            assertEquals("icon centred vertically within 1dp", 0f, offY, 1.0f);
        } finally {
            tearDown();
        }
    }

    @Test
    public void iconHasNoTiltInAnyRestingState() throws Exception {
        setUpActivity();
        try {
            for (ConnectButtonState state : STATES) {
                setState(state);
                float rot = iconRotationDegrees();
                System.out.println("CONNBTN state=" + state + " rotation=" + rot);
                assertEquals("icon must not be tilted in state " + state, 0f, rot, 0.001f);
            }
        } finally {
            tearDown();
        }
    }

    @Test
    public void discSizeAndCentreStableAcrossStates() {
        setUpActivity();
        try {
            int w0 = -1;
            int h0 = -1;
            for (ConnectButtonState state : STATES) {
                setState(state);
                if (w0 < 0) {
                    w0 = fab.getWidth();
                    h0 = fab.getHeight();
                }
                assertEquals("disc width stable in " + state, w0, fab.getWidth());
                assertEquals("disc height stable in " + state, h0, fab.getHeight());
                // Disc centre must coincide with the stage centre (the
                // rings/disc gradient are drawn around the FAB centre).
                float fabCx = fab.getLeft() + fab.getWidth() / 2f;
                float fabCy = fab.getTop() + fab.getHeight() / 2f;
                float stageCx = stage.getWidth() / 2f;
                float stageCy = stage.getHeight() / 2f;
                System.out.println("CONNBTN state=" + state + " fabCentre=(" + fabCx + ","
                        + fabCy + ") stageCentre=(" + stageCx + "," + stageCy + ")");
                assertEquals("disc centred on stage X in " + state, stageCx, fabCx, 1f);
                assertEquals("disc centred on stage Y in " + state, stageCy, fabCy, 1f);
            }
        } finally {
            tearDown();
        }
    }
}
