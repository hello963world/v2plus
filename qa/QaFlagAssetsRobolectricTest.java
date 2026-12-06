import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.view.ContextThemeWrapper;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.ImageView;
import androidx.core.content.ContextCompat;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

/**
 * Square high-quality flags (Haruto, Dec 2026 — supersedes the 4:3
 * flag round): every bundled flag must be a SQUARE drawable rendered
 * large enough to stay crisp in the largest flag box (44dp) at the
 * highest density (xxxhdpi = 176px), and every flag box in the
 * layouts must itself be square so the flag fills it edge-to-edge.
 *
 * Regression guard for the old set: 68x68 circular-cropped PNGs in
 * drawable/ (mdpi), centre-cropped into 44x33 boxes — small, cropped
 * and blurry on real devices.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36)
public class QaFlagAssetsRobolectricTest {

    // The country set shipped by MainApplication.buildCountries().
    private static final String[] CODES = {
        "ir", "de", "fr", "gb", "us", "nl", "se", "be", "tr", "ua",
        "kz", "ae", "fi", "es", "ru", "ca", "au", "at", "it", "pt",
        "hk", "lt", "ch", "ee", "gr", "br", "bg", "cz", "dk", "hu",
        "ie", "jp", "no", "ro", "rs", "sg", "pl", "lv", "am", "ar",
        "az", "bd", "bh", "cn", "co", "cy", "eg", "hr", "id", "in",
        "is", "kr", "lu", "md", "mx", "my", "nz", "pe", "ph", "pk",
        "qa", "sa", "sk", "th", "vn", "za",
    };

    // 44dp (largest flag box) at xxxhdpi (4.0) = 176px. A flag source
    // smaller than this is upscaled on flagship-density screens.
    private static final int MIN_FLAG_PX = 176;

    private Context app() {
        return RuntimeEnvironment.getApplication();
    }

    private int resId(Context ctx, String type, String name) {
        return ctx.getResources().getIdentifier(name, type, ctx.getPackageName());
    }

    private void assertSquareHighResFlag(Context ctx, String name) {
        int id = resId(ctx, "drawable", name);
        assertTrue("flag drawable exists: " + name, id != 0);
        Drawable d = ContextCompat.getDrawable(ctx, id);
        assertNotNull("flag drawable loads: " + name, d);
        int w;
        int h;
        if (d instanceof BitmapDrawable
                && ((BitmapDrawable) d).getBitmap() != null) {
            Bitmap b = ((BitmapDrawable) d).getBitmap();
            w = b.getWidth();
            h = b.getHeight();
        } else {
            w = d.getIntrinsicWidth();
            h = d.getIntrinsicHeight();
        }
        assertEquals("flag is square (width): " + name, w, h);
        assertTrue(
                "flag is high resolution: " + name + " is " + w + "px, need >= "
                        + MIN_FLAG_PX + "px",
                w >= MIN_FLAG_PX);
    }

    @Test
    public void allBundledFlagsAreSquareAndHighResolution() {
        Context ctx = app();
        for (String code : CODES) {
            assertSquareHighResFlag(ctx, "region_icon_" + code);
        }
        assertSquareHighResFlag(ctx, "unknown_country");
        System.out.println(
                "QA flag assets OK: " + (CODES.length + 1)
                        + " square flags >= " + MIN_FLAG_PX + "px");
    }

    @Test
    public void flagBoxesAreSquare() {
        Context ctx = app();
        String[][] pairs = {
            {"server_flag_size", "server_flag_height"},
            {"home_flag_size", "home_flag_height"},
            {"home_map_flag_size", "home_map_flag_height"},
        };
        for (String[] pair : pairs) {
            int wId = resId(ctx, "dimen", pair[0]);
            int hId = resId(ctx, "dimen", pair[1]);
            assertTrue("dimen exists: " + pair[0], wId != 0);
            assertTrue("dimen exists: " + pair[1], hId != 0);
            int w = ctx.getResources().getDimensionPixelSize(wId);
            int h = ctx.getResources().getDimensionPixelSize(hId);
            assertEquals(
                    "flag box is square: " + pair[0] + " vs " + pair[1], w, h);
            assertTrue("flag box has a real size: " + pair[0], w > 0);
        }
    }

    @Test
    public void flagViewsInRowsAreSquareCenterCrop() {
        Context ctx = app();
        int themeId = resId(ctx, "style", "Theme.V2PLUS");
        assertTrue("app theme exists", themeId != 0);
        Context themed = new ContextThemeWrapper(ctx, themeId);
        LayoutInflater inflater = LayoutInflater.from(themed);

        int serverItem = resId(ctx, "layout", "server_item_light");
        View row = inflater.inflate(serverItem, null, false);
        ImageView rowFlag = row.findViewById(resId(ctx, "id", "config_contry"));
        assertNotNull("server row flag view", rowFlag);
        assertEquals("server row flag box is square",
                rowFlag.getLayoutParams().width, rowFlag.getLayoutParams().height);
        assertEquals("server row flag fills its box",
                ImageView.ScaleType.CENTER_CROP, rowFlag.getScaleType());

        int countryItem = resId(ctx, "layout", "item_location_country");
        View header = inflater.inflate(countryItem, null, false);
        ImageView headerFlag =
                header.findViewById(resId(ctx, "id", "location_country_flag"));
        assertNotNull("country header flag view", headerFlag);
        assertEquals("country header flag box is square",
                headerFlag.getLayoutParams().width,
                headerFlag.getLayoutParams().height);
        assertEquals("country header flag fills its box",
                ImageView.ScaleType.CENTER_CROP, headerFlag.getScaleType());
    }
}
