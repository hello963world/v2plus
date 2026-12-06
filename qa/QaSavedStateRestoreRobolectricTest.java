import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import android.os.Bundle;
import android.os.Parcel;
import android.os.Parcelable;
import android.util.SparseArray;
import com.google.android.material.bottomnavigation.BottomNavigationView;
import com.hamkar.v2plus.R;
import com.hamkar.v2plus.ui.MainActivity;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.shadows.ShadowLooper;

/**
 * Regression test for the v1.2.10-beta.2 device crash (Redmi Note 14):
 *
 *   android.os.BadParcelableException: Parcelable protocol requires a
 *   Parcelable.Creator object called CREATOR on class u61
 *     at PhoneWindow.restoreHierarchyState
 *     -> Bundle.getSparseParcelableArray
 *
 * u61 was NavigationBarView$SavedState after R8 obfuscation: R8 had
 * tree-shaken the static CREATOR field of every widget SavedState
 * class (34 of them, including AbsSavedState), because only the
 * framework's parcel machinery reads that field, reflectively.
 *
 * Robolectric runs against UNobfuscated classes, so these tests pin
 * the behavioural/reflective contract that must hold; the release-dex
 * side of the regression (the field actually surviving R8 under the
 * exact name CREATOR) is gated by script/dex-check.py, which fails
 * the build if any *$SavedState class loses its CREATOR again.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36)
public class QaSavedStateRestoreRobolectricTest {

    /** The exact reflective contract the parcel machinery relies on. */
    @Test
    public void savedStateClassesDeclareStaticCreator() throws Exception {
        String[] classes = {
            "com.google.android.material.navigation.NavigationBarView$SavedState",
            "com.google.android.material.navigation.NavigationView$SavedState",
            "androidx.customview.view.AbsSavedState",
            "androidx.appcompat.widget.Toolbar$SavedState",
            "androidx.coordinatorlayout.widget.CoordinatorLayout$SavedState",
            "androidx.drawerlayout.widget.DrawerLayout$SavedState",
            "androidx.recyclerview.widget.RecyclerView$SavedState",
            "androidx.viewpager2.widget.ViewPager2$SavedState",
            "com.google.android.material.bottomsheet.BottomSheetBehavior$SavedState",
            "com.google.android.material.textfield.TextInputLayout$SavedState",
        };
        for (String name : classes) {
            Class<?> c = Class.forName(name);
            Field f = c.getDeclaredField("CREATOR");
            assertTrue(name + ".CREATOR must be static",
                    Modifier.isStatic(f.getModifiers()));
            assertTrue(name + ".CREATOR must be a Parcelable.Creator",
                    Parcelable.Creator.class.isAssignableFrom(f.getType()));
            f.setAccessible(true);
            assertNotNull(name + ".CREATOR must be initialized", f.get(null));
        }
    }

    /**
     * The device crash path, end to end: bottom-nav state saved into a
     * SparseArray inside a Bundle, the Bundle marshalled to raw bytes
     * (process death), unmarshalled, read back via
     * Bundle.getSparseParcelableArray, and restored into the view.
     */
    @Test
    public void bottomNavStateSurvivesBundleParcelRoundTrip() {
        ActivityController<MainActivity> ctl =
                Robolectric.buildActivity(MainActivity.class).setup();
        try {
            MainActivity activity = ctl.get();
            ShadowLooper.idleMainLooper();
            BottomNavigationView nav = activity.findViewById(R.id.bottom_nav);
            assertNotNull("bottom_nav must exist", nav);

            nav.setSelectedItemId(R.id.bottom_locations);
            assertEquals(R.id.bottom_locations, nav.getSelectedItemId());

            // The public dispatchers PhoneWindow itself uses; they call
            // the protected onSaveInstanceState/onRestoreInstanceState.
            SparseArray<Parcelable> hierarchy = new SparseArray<>();
            nav.saveHierarchyState(hierarchy);
            Parcelable state = hierarchy.get(R.id.bottom_nav);
            assertNotNull("bottom nav must save its state", state);
            assertEquals(
                    "com.google.android.material.navigation.NavigationBarView$SavedState",
                    state.getClass().getName());

            Bundle bundle = new Bundle();
            bundle.putSparseParcelableArray("android:viewHierarchyState", hierarchy);

            Parcel parcel = Parcel.obtain();
            bundle.writeToParcel(parcel, 0);
            byte[] bytes = parcel.marshall();
            parcel.recycle();

            Parcel parcel2 = Parcel.obtain();
            parcel2.unmarshall(bytes, 0, bytes.length);
            parcel2.setDataPosition(0);
            Bundle restoredBundle =
                    parcel2.readBundle(MainActivity.class.getClassLoader());
            parcel2.recycle();
            assertNotNull(restoredBundle);

            @SuppressWarnings("deprecation")
            SparseArray<Parcelable> restoredHierarchy =
                    restoredBundle.getSparseParcelableArray("android:viewHierarchyState");
            assertNotNull("view hierarchy must survive the round trip",
                    restoredHierarchy);
            Parcelable restoredState = restoredHierarchy.get(R.id.bottom_nav);
            assertNotNull("bottom nav state must survive the round trip",
                    restoredState);
            assertEquals(state.getClass(), restoredState.getClass());

            nav.setSelectedItemId(R.id.bottom_vpn);
            assertEquals(R.id.bottom_vpn, nav.getSelectedItemId());
            nav.restoreHierarchyState(restoredHierarchy);
            assertEquals("selection must be restored from the parcelled state",
                    R.id.bottom_locations, nav.getSelectedItemId());
        } finally {
            ctl.pause().stop().destroy();
        }
    }
}
