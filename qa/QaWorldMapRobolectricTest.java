import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.view.View;
import com.hamkar.v2plus.ui.WorldMapStore;
import com.hamkar.v2plus.ui.WorldMapView;
import java.util.ArrayList;
import java.util.List;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

/**
 * Render + placement checks for the real-geography home map
 * (WorldMapView / world_map.bin, Natural Earth data).
 *
 * The draw check counts drawCircle calls through a recording Canvas
 * (Robolectric does not rasterize into Bitmaps in this harness), and
 * verifies the land dots actually drawn include one at Helsinki's
 * projected position — i.e. the dots on screen are the real
 * coastlines in the same projection the pin uses.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36)
public class QaWorldMapRobolectricTest {

    static class CountingCanvas extends Canvas {
        final List<float[]> circles = new ArrayList<>();

        @Override
        public void drawCircle(float cx, float cy, float radius, Paint paint) {
            circles.add(new float[] {cx, cy, radius});
            super.drawCircle(cx, cy, radius, paint);
        }
    }

    private WorldMapView laidOutMap() {
        Context ctx = RuntimeEnvironment.getApplication();
        if (WorldMapStore.INSTANCE.loadBlocking(ctx) == null) {
            fail("world_map.bin failed to load from assets");
        }
        WorldMapView view = new WorldMapView(ctx);
        view.measure(
                View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(332, View.MeasureSpec.EXACTLY));
        view.layout(0, 0, 1080, 332);
        return view;
    }

    /** Canvas that also records each circle's paint colour. */
    static class ColourCanvas extends Canvas {
        final List<float[]> circles = new ArrayList<>();
        final List<Integer> colours = new ArrayList<>();

        @Override
        public void drawCircle(float cx, float cy, float radius, Paint paint) {
            circles.add(new float[] {cx, cy, radius});
            colours.add(paint.getColor());
            super.drawCircle(cx, cy, radius, paint);
        }
    }

    /** The taller beta.5 card (180dp) at the harness density. */
    private WorldMapView laidOutTallMap(String targetIso) {
        Context ctx = RuntimeEnvironment.getApplication();
        if (WorldMapStore.INSTANCE.loadBlocking(ctx) == null) {
            fail("world_map.bin failed to load from assets");
        }
        WorldMapView view = new WorldMapView(ctx);
        // Target set before layout: the cold-start path, where the
        // view snaps to the zoomed framing on its first size change.
        view.setTargetCountry(targetIso);
        view.measure(
                View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(506, View.MeasureSpec.EXACTLY));
        view.layout(0, 0, 1080, 506);
        return view;
    }

    private int expectedAccentColour(Context ctx) {
        // Mirrors WorldMapView.resolveAccentColor exactly, including
        // its fallback: the Robolectric application theme does not
        // carry the Material colorPrimary attr (activities set the
        // real theme in onCreate), so here the view's documented
        // fallback mint is what gets drawn.
        android.util.TypedValue value = new android.util.TypedValue();
        boolean resolved = ctx.getTheme().resolveAttribute(
                com.google.android.material.R.attr.colorPrimary, value, true);
        if (!resolved) {
            return 0xFF0F866C;
        }
        if (value.resourceId != 0) {
            return androidx.core.content.ContextCompat.getColor(ctx, value.resourceId);
        }
        return value.data;
    }

    @Test
    public void mapDrawsThousandsOfLandDots() {
        WorldMapView view = laidOutMap();
        CountingCanvas canvas = new CountingCanvas();
        view.draw(canvas);
        int dots = canvas.circles.size();
        assertTrue("expected thousands of land dots, drew " + dots, dots > 3000);
        // Dots must be spread over the whole world width, not a blob.
        float minX = Float.MAX_VALUE, maxX = -Float.MAX_VALUE;
        for (float[] c : canvas.circles) {
            minX = Math.min(minX, c[0]);
            maxX = Math.max(maxX, c[0]);
        }
        assertTrue("dots span only " + minX + ".." + maxX, maxX - minX > 800f);
    }

    @Test
    public void drawnDotsIncludeHelsinkiAndSydney() {
        WorldMapView view = laidOutMap();
        CountingCanvas canvas = new CountingCanvas();
        view.draw(canvas);
        float[] helsinki = new float[2];
        assertTrue(view.anchorPointPx("FI", helsinki));
        float[] sydney = new float[2];
        view.projectPx(-33.87, 151.21, sydney);
        boolean nearHelsinki = false, nearSydney = false;
        for (float[] c : canvas.circles) {
            if (Math.hypot(c[0] - helsinki[0], c[1] - helsinki[1]) < 12) {
                nearHelsinki = true;
            }
            if (Math.hypot(c[0] - sydney[0], c[1] - sydney[1]) < 12) {
                nearSydney = true;
            }
        }
        assertTrue("no land dot near Helsinki's anchor", nearHelsinki);
        assertTrue("no land dot near Sydney", nearSydney);
    }

    @Test
    public void anchorPlacementFollowsRealGeography() {
        WorldMapView view = laidOutMap();
        float[] fi = new float[2];
        float[] se = new float[2];
        float[] jp = new float[2];
        assertTrue(view.anchorPointPx("FI", fi));
        assertTrue(view.anchorPointPx("SE", se));
        assertTrue(view.anchorPointPx("JP", jp));
        // Stockholm is west of Helsinki; Tokyo is far east of both.
        assertTrue("Stockholm must be left of Helsinki", se[0] < fi[0]);
        assertTrue("Tokyo must be right of Helsinki", jp[0] > fi[0] + 200);
        // Helsinki must sit inside Finland's projected bounding box.
        float[] sw = new float[2];
        float[] ne = new float[2];
        view.projectPx(59.8, 19.1, sw);
        view.projectPx(70.1, 31.6, ne);
        assertTrue(fi[0] >= sw[0] && fi[0] <= ne[0]);
        assertTrue(fi[1] >= ne[1] && fi[1] <= sw[1]);
        // Unknown countries have no anchor.
        float[] out = new float[2];
        assertEquals(false, view.anchorPointPx("XX", out));
    }

    @Test
    public void zoomedMapCentresAnchorAndHighlightsCountry() {
        WorldMapView view = laidOutTallMap("FI");
        // The anchor is the centre of the zoomed framing.
        float[] fi = new float[2];
        assertTrue(view.anchorPointPx("FI", fi));
        assertTrue("anchor x " + fi[0] + " not centred", Math.abs(fi[0] - 540f) < 2f);
        assertTrue("anchor y " + fi[1] + " not centred", Math.abs(fi[1] - 253f) < 2f);

        ColourCanvas canvas = new ColourCanvas();
        view.draw(canvas);
        int total = canvas.circles.size();
        // Zoomed in: only the regional window's dots are drawn (the
        // full world draws > 3000), but the window is land-rich.
        assertTrue("zoomed draw count " + total, total > 100 && total < 3000);

        int accent = expectedAccentColour(view.getContext());
        int baseColour = 0x4D5E8C7B;
        float baseRadius = -1f;
        float accentRadius = -1f;
        boolean accentNearCentre = false;
        for (int i = 0; i < total; i++) {
            float[] c = canvas.circles.get(i);
            int colour = canvas.colours.get(i);
            if (colour == baseColour) {
                baseRadius = Math.max(baseRadius, c[2]);
            } else if (colour == accent) {
                accentRadius = Math.max(accentRadius, c[2]);
                if (Math.hypot(c[0] - 540f, c[1] - 253f) < 60) {
                    accentNearCentre = true;
                }
            }
        }
        assertTrue("no base dots drawn", baseRadius > 0f);
        assertTrue("no accent (highlight) dots drawn", accentRadius > 0f);
        assertTrue(
                "highlight dots must be larger: accent " + accentRadius
                        + " vs base " + baseRadius,
                accentRadius > baseRadius * 1.3f);
        assertTrue("no Finland dots near the centred anchor", accentNearCentre);
    }

    @Test
    public void unknownCountryKeepsTheFullWorld() {
        WorldMapView view = laidOutTallMap("XX");
        float[] out = new float[2];
        assertEquals(false, view.anchorPointPx("XX", out));
        ColourCanvas canvas = new ColourCanvas();
        view.draw(canvas);
        // No zoom, no highlight: the whole world's dots, base colour
        // only.
        assertTrue(
                "expected the full world, drew " + canvas.circles.size(),
                canvas.circles.size() > 3000);
        int accent = expectedAccentColour(view.getContext());
        for (int colour : canvas.colours) {
            assertTrue("unexpected highlight dot", colour != accent);
        }
    }
}
