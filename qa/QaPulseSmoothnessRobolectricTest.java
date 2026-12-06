import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import android.animation.ValueAnimator;
import android.view.View;
import android.view.animation.LinearInterpolator;
import com.github.jorgecastilloprz.ConnectButtonState;
import com.github.jorgecastilloprz.FABProgressCircle;
import com.hamkar.v2plus.R;
import com.hamkar.v2plus.ui.MainActivity;
import com.hamkar.v2plus.ui.Motion;
import java.lang.reflect.Field;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.shadows.ShadowLooper;

/**
 * Pulse smoothness gate (owner report Dec 5, 2026: the ring effect
 * around the connect button "lags").
 *
 * Before the fix, FABProgressCircle redrew its CONNECTED/BLOCKED
 * breathing wave from a 250 ms postDelayed loop — the wave advanced
 * in ~0.3-sized steps four times a second — and accumulated the
 * CONNECTING arc angle per frame (+7 deg), so its speed depended
 * on the refresh rate. The rings are now driven by vsync
 * ValueAnimators: breathing is an INFINITE REVERSE loop on
 * Motion.smoothLoop (cosine, zero velocity at both turnarounds),
 * the connecting phase/arc are linear INFINITE animators whose
 * fractions the framework computes from frame times.
 *
 * Why this gate asserts mechanism + curve math instead of sampling
 * frames: Robolectric's shadows resolve ValueAnimators to their
 * terminal state as soon as the main looper idles (verified with a
 * plain ofFloat animator in this harness: after start()+idle it
 * reports animatedValue 1.0 and isRunning false), so intermediate
 * animator values cannot be observed here. What CAN be pinned —
 * and what regressed before — is the driving mechanism and the
 * curve's per-frame slope bound, which together determine the
 * on-device frame behaviour:
 *  - loops exist as INFINITE ValueAnimators with the right
 *    durations / repeat modes / interpolators, and stop (null)
 *    when the state leaves them;
 *  - the breathing curve is the symmetric cosine whose steepest
 *    16 ms step moves the wave by < 0.025 (the old 250 ms loop
 *    stepped by up to ~0.29);
 *  - no Runnable frame loop remains in the class;
 *  - animating never requests layout or changes the stage size
 *    (radius/alpha only).
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36, qualifiers = "w360dp-h640dp-xxhdpi")
public class QaPulseSmoothnessRobolectricTest {

    private ActivityController<MainActivity> controller;
    private FABProgressCircle stage;

    private void setUpActivity() {
        controller = Robolectric.buildActivity(MainActivity.class);
        MainActivity activity = controller.create().start().resume().visible().get();
        // Motion durations scale by the system animator scale,
        // which is unset (= 0) under Robolectric: with it, every
        // loop duration collapses to 0. Set it to 1 and expire
        // Motion's cache (the QaMotionRobolectricTest setup).
        android.provider.Settings.Global.putFloat(
                activity.getContentResolver(),
                android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1f);
        try {
            Field at = Motion.INSTANCE.getClass()
                    .getDeclaredField("cachedScaleAtMs");
            at.setAccessible(true);
            at.setLong(Motion.INSTANCE, 0L);
        } catch (Exception e) {
            throw new AssertionError("cannot expire Motion scale cache", e);
        }
        stage = activity.findViewById(R.id.fabProgressCircle);
        assertNotNull("connect stage present", stage);
        View root = activity.getWindow().getDecorView();
        root.measure(
                View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(2400, View.MeasureSpec.EXACTLY));
        root.layout(0, 0, root.getMeasuredWidth(), root.getMeasuredHeight());
        ShadowLooper.idleMainLooper();
    }

    private void tearDown() {
        if (controller != null) {
            controller.pause().stop().destroy();
            controller = null;
        }
    }

    private ValueAnimator animator(String field) throws Exception {
        Field f = FABProgressCircle.class.getDeclaredField(field);
        f.setAccessible(true);
        return (ValueAnimator) f.get(stage);
    }

    @Test
    public void connectedLoop_isCosineVsyncAnimator() throws Exception {
        setUpActivity();
        try {
            int widthBefore = stage.getWidth();
            int heightBefore = stage.getHeight();
            Object paramsBefore = stage.getLayoutParams();

            stage.setConnectState(ConnectButtonState.CONNECTED, false, false);
            ShadowLooper.idleMainLooper();

            ValueAnimator breath = animator("breathAnimator");
            assertNotNull("CONNECTED drives a breathing animator", breath);
            assertEquals("breath half-period (full cycle 2.6 s)",
                    1300L, breath.getDuration());
            // ShadowValueAnimator rewrites INFINITE to 1 so test
            // animations terminate; getActualRepeatCount() reports
            // what production code actually set.
            assertEquals(ValueAnimator.INFINITE,
                    org.robolectric.Shadows.shadowOf(breath)
                            .getActualRepeatCount());
            assertEquals(ValueAnimator.REVERSE, breath.getRepeatMode());
            assertSame("breathing rides Motion.smoothLoop",
                    Motion.INSTANCE.getSmoothLoop(), breath.getInterpolator());
            assertNull("no connecting animator while connected",
                    animator("connectAnimator"));

            // Curve math: symmetric cosine, and the steepest 16 ms
            // frame step of the wave stays tiny. Sampling the wave
            // over one 1300 ms half-period at 60 fps:
            android.animation.TimeInterpolator loop = breath.getInterpolator();
            for (float t = 0f; t <= 1.0f; t += 0.05f) {
                assertEquals("cosine loop symmetric at " + t, 1f,
                        loop.getInterpolation(t) + loop.getInterpolation(1f - t),
                        0.002f);
            }
            float maxStep = 0f;
            float prev = loop.getInterpolation(0f);
            int steps = (int) (1300f / 16f);
            for (int i = 1; i <= steps; i++) {
                float v = loop.getInterpolation(i * 16f / 1300f);
                maxStep = Math.max(maxStep, Math.abs(v - prev));
                prev = v;
            }
            System.out.println("PULSE breath maxPerFrameStep=" + maxStep);
            assertTrue("per-frame wave step must stay smooth (was ~0.29"
                    + " in 250 ms steps): " + maxStep, maxStep <= 0.025f);

            float wave = stage.ringWaveForTest();
            assertTrue("wave in [0,1]: " + wave, wave >= 0f && wave <= 1f);

            // Radius/alpha only: the pulse must never thrash layout.
            assertFalse("pulse never requests layout", stage.isLayoutRequested());
            assertEquals("stage width unchanged", widthBefore, stage.getWidth());
            assertEquals("stage height unchanged", heightBefore, stage.getHeight());
            assertTrue("layout params object unchanged",
                    paramsBefore == stage.getLayoutParams());
        } finally {
            tearDown();
        }
    }

    @Test
    public void connectingLoops_areLinearVsyncAnimators() throws Exception {
        setUpActivity();
        try {
            stage.setConnectState(ConnectButtonState.CONNECTING, false, false);
            ShadowLooper.idleMainLooper();

            ValueAnimator connect = animator("connectAnimator");
            assertNotNull("CONNECTING drives a phase animator", connect);
            assertEquals("ring cycle", 1500L, connect.getDuration());
            assertEquals(ValueAnimator.INFINITE,
                    org.robolectric.Shadows.shadowOf(connect)
                            .getActualRepeatCount());
            assertTrue("phase is linear (constant angular velocity)",
                    connect.getInterpolator() instanceof LinearInterpolator);

            ValueAnimator arc = animator("arcAnimator");
            assertNotNull("CONNECTING drives an arc animator", arc);
            assertEquals("arc spin", 1100L, arc.getDuration());
            assertEquals(ValueAnimator.INFINITE,
                    org.robolectric.Shadows.shadowOf(arc)
                            .getActualRepeatCount());
            assertTrue(arc.getInterpolator() instanceof LinearInterpolator);

            assertNull("no breathing animator while connecting",
                    animator("breathAnimator"));
            float phase = stage.connectPhaseForTest();
            assertTrue("phase in [0,1]: " + phase, phase >= 0f && phase <= 1f);
            assertFalse("pulse never requests layout", stage.isLayoutRequested());
        } finally {
            tearDown();
        }
    }

    @Test
    public void leavingStates_stopsAllLoops() throws Exception {
        setUpActivity();
        try {
            stage.setConnectState(ConnectButtonState.CONNECTED, false, false);
            assertNotNull(animator("breathAnimator"));
            stage.setConnectState(ConnectButtonState.DISCONNECTED, false, false);
            ShadowLooper.idleMainLooper();
            assertNull("breath loop stopped", animator("breathAnimator"));
            assertNull("connect loop stopped", animator("connectAnimator"));
            assertNull("arc loop stopped", animator("arcAnimator"));
        } finally {
            tearDown();
        }
    }

    @Test
    public void noSteppedRunnableLoopRemains() {
        // The laggy mechanism was a self-reposting Runnable frame
        // loop; pin its absence so it cannot quietly return.
        for (Field f : FABProgressCircle.class.getDeclaredFields()) {
            assertFalse("old frame loop field is gone: " + f.getName(),
                    f.getName().equals("frameRunnable"));
            assertFalse("no Runnable field may drive the rings: " + f.getName(),
                    Runnable.class.isAssignableFrom(f.getType()));
        }
    }
}
