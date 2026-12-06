import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import android.app.Activity;
import android.content.Context;
import android.provider.Settings;
import android.view.View;
import android.view.animation.Interpolator;
import com.hamkar.v2plus.R;
import com.hamkar.v2plus.ui.Motion;
import java.time.Duration;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowSystemClock;

/**
 * Motion-system contract tests (animation-smoothness overhaul,
 * beta.3 feedback: motion felt stiff/dry at 120 Hz).
 *
 * Pins the token scale (panels get real travel time, nothing is a
 * 0 ms snap, nothing exceeds 450 ms), the res/code token mirror,
 * the shapes of the shared easing curves (fast-start decelerate,
 * slow-start accelerate, spring overshoot + settle, kink-free
 * cosine loop), and the reduced-motion contract: every duration
 * routes through the system animator-duration scale.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36)
public class QaMotionRobolectricTest {

    private Context context() {
        return RuntimeEnvironment.getApplication();
    }

    @Test
    public void tokenOrderingAndRanges() {
        assertTrue("micro must be positive", Motion.DUR_MICRO > 0);
        assertTrue(Motion.DUR_MICRO < Motion.DUR_SHORT);
        assertTrue(Motion.DUR_SHORT < Motion.DUR_MEDIUM);
        assertTrue(Motion.DUR_MEDIUM < Motion.DUR_PANEL);
        assertTrue(Motion.DUR_PANEL <= Motion.DUR_ENTER);
        assertTrue("panel travel must be in the 200-350ms fluid band",
                Motion.DUR_PANEL >= 200 && Motion.DUR_PANEL <= 350);
        assertTrue("nothing sluggish over 450ms", Motion.DUR_ENTER <= 450);
        assertTrue("stagger step is a small fraction of a row entrance",
                Motion.STAGGER_MS > 0 && Motion.STAGGER_MS < Motion.DUR_ENTER / 4);
    }

    @Test
    public void resourceTokensMirrorCodeTokens() {
        Context ctx = context();
        assertEquals(Motion.DUR_MICRO,
                ctx.getResources().getInteger(R.integer.motion_duration_micro));
        assertEquals(Motion.DUR_SHORT,
                ctx.getResources().getInteger(R.integer.motion_duration_short));
        assertEquals(Motion.DUR_MEDIUM,
                ctx.getResources().getInteger(R.integer.motion_duration_medium));
        assertEquals(Motion.DUR_PANEL,
                ctx.getResources().getInteger(R.integer.motion_duration_panel));
        assertEquals(Motion.DUR_ENTER,
                ctx.getResources().getInteger(R.integer.motion_duration_long));
        assertEquals(Motion.STAGGER_MS,
                ctx.getResources().getInteger(R.integer.motion_stagger));
    }

    private void assertEndpointsAndMonotonic(Interpolator i, String name) {
        assertEquals(name + " starts at 0", 0f, i.getInterpolation(0f), 0.001f);
        assertEquals(name + " ends at 1", 1f, i.getInterpolation(1f), 0.001f);
        float prev = 0f;
        for (int s = 1; s <= 20; s++) {
            float v = i.getInterpolation(s / 20f);
            assertTrue(name + " must be monotonic (step " + s + ")", v >= prev - 0.0001f);
            prev = v;
        }
    }

    @Test
    public void emphasizedDecelerateIsFastStart() {
        Interpolator i = Motion.INSTANCE.getEmphasizedDecelerate();
        assertEndpointsAndMonotonic(i, "emphasizedDecelerate");
        assertTrue("decelerate covers most distance early",
                i.getInterpolation(0.25f) > 0.55f);
        assertTrue(i.getInterpolation(0.5f) > 0.8f);
    }

    @Test
    public void emphasizedAccelerateIsSlowStart() {
        Interpolator i = Motion.INSTANCE.getEmphasizedAccelerate();
        assertEndpointsAndMonotonic(i, "emphasizedAccelerate");
        assertTrue("accelerate barely moves early",
                i.getInterpolation(0.25f) < 0.2f);
        assertTrue(i.getInterpolation(0.5f) < 0.35f);
    }

    @Test
    public void standardCurveShape() {
        assertEndpointsAndMonotonic(Motion.INSTANCE.getStandard(), "standard");
    }

    @Test
    public void springOvershootsOnceAndSettles() {
        Interpolator spring = Motion.INSTANCE.getSpring();
        assertEquals(0f, spring.getInterpolation(0f), 0.001f);
        assertTrue("spring must overshoot past 1 mid-flight",
                spring.getInterpolation(0.35f) > 1.05f);
        assertEquals("spring settles at 1", 1f, spring.getInterpolation(1f), 0.01f);
    }

    @Test
    public void smoothLoopIsSymmetricCosine() {
        Interpolator loop = Motion.INSTANCE.getSmoothLoop();
        assertEquals(0f, loop.getInterpolation(0f), 0.001f);
        assertEquals(0.5f, loop.getInterpolation(0.5f), 0.001f);
        assertEquals(1f, loop.getInterpolation(1f), 0.001f);
        // Symmetry is what makes an INFINITE REVERSE loop seamless:
        // velocity approaches zero identically at both turnarounds.
        for (float t = 0f; t <= 1.0f; t += 0.1f) {
            assertEquals("cosine loop symmetric at " + t, 1f,
                    loop.getInterpolation(t) + loop.getInterpolation(1f - t), 0.001f);
        }
    }

    private void setAnimatorScale(float scale) {
        Settings.Global.putFloat(context().getContentResolver(),
                Settings.Global.ANIMATOR_DURATION_SCALE, scale);
        // Motion caches the scale for 500 ms of uptime. Robolectric's
        // shadow clock does not advance uptimeMillis on its own, so
        // expire the cache directly (test-only reach into the
        // singleton) and advance the shadow clock for good measure.
        try {
            java.lang.reflect.Field at =
                    Motion.INSTANCE.getClass().getDeclaredField("cachedScaleAtMs");
            at.setAccessible(true);
            at.setLong(Motion.INSTANCE, 0L);
        } catch (Exception e) {
            throw new AssertionError("cannot expire Motion scale cache", e);
        }
        ShadowSystemClock.advanceBy(Duration.ofMillis(600));
    }

    @Test
    public void durationHonoursAnimatorScale() {
        setAnimatorScale(1f);
        assertEquals(Motion.DUR_PANEL, Motion.INSTANCE.duration(context(), Motion.DUR_PANEL));
        assertTrue(Motion.INSTANCE.animationsEnabled(context()));

        setAnimatorScale(0.5f);
        assertEquals(Motion.DUR_PANEL / 2,
                Motion.INSTANCE.duration(context(), Motion.DUR_PANEL));

        setAnimatorScale(0f);
        assertEquals("reduced motion: durations collapse to zero",
                0L, Motion.INSTANCE.duration(context(), Motion.DUR_PANEL));
        assertTrue("reduced motion: animations report disabled",
                !Motion.INSTANCE.animationsEnabled(context()));

        setAnimatorScale(1f);
    }

    @Test
    public void panelInRespectsReducedMotion() {
        Activity activity = Robolectric.buildActivity(Activity.class)
                .create().start().resume().get();
        View panel = new View(activity);

        setAnimatorScale(0f);
        panel.setAlpha(0.3f);
        panel.setTranslationX(9f);
        Motion.INSTANCE.animatePanelIn(panel, true);
        assertEquals("scale 0: panel is at rest immediately", 1f, panel.getAlpha(), 0.001f);
        assertEquals(0f, panel.getTranslationX(), 0.001f);

        setAnimatorScale(1f);
        Motion.INSTANCE.animatePanelIn(panel, true);
        float density = panel.getResources().getDisplayMetrics().density;
        assertEquals("scale 1: entrance starts transparent", 0f, panel.getAlpha(), 0.001f);
        assertEquals("forward panel starts offset from the end side",
                20f * density, panel.getTranslationX(), 0.01f);

        Motion.INSTANCE.animatePanelIn(panel, false);
        assertEquals("backward panel starts offset from the start side",
                -20f * density, panel.getTranslationX(), 0.01f);
        org.robolectric.shadows.ShadowLooper.idleMainLooper();
        setAnimatorScale(1f);
    }

    @Test
    public void contentInStartsOffsetByDirection() {
        Activity activity = Robolectric.buildActivity(Activity.class)
                .create().start().resume().get();
        View content = new View(activity);
        setAnimatorScale(1f);
        float density = content.getResources().getDisplayMetrics().density;
        Motion.INSTANCE.animateContentIn(content, 1);
        assertEquals(0f, content.getAlpha(), 0.001f);
        assertEquals(14f * density, content.getTranslationX(), 0.01f);
        Motion.INSTANCE.animateContentIn(content, -1);
        assertEquals(-14f * density, content.getTranslationX(), 0.01f);
        org.robolectric.shadows.ShadowLooper.idleMainLooper();
    }
}
