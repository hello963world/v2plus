import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.net.Uri;
import android.view.View;
import android.widget.EditText;
import android.widget.TextView;
import com.hamkar.v2plus.R;
import com.hamkar.v2plus.core.AppState;
import com.hamkar.v2plus.core.TokenParser;
import com.hamkar.v2plus.data.SettingsStore;
import com.hamkar.v2plus.ui.AppRelease;
import com.hamkar.v2plus.ui.AppUpdateState;
import com.hamkar.v2plus.ui.AppUpdater;
import com.hamkar.v2plus.ui.EditTokenActivity;
import com.hamkar.v2plus.ui.MainActivity;
import com.hamkar.v2plus.ui.QrCodeActivity;
import com.hamkar.v2plus.ui.SettingsActivity;
import com.hamkar.v2plus.ui.SubscriptionFlows;
import com.hamkar.v2plus.ui.UpdateChannel;
import java.io.File;
import java.io.FileOutputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.util.ArrayList;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowLooper;
import org.robolectric.shadows.ShadowToast;

/**
 * Regression suite for the 2026-12-05 flow audit fixes (flows the
 * click suites do not cover):
 *
 * - §1.1 Updater launched from Settings never got its
 *   permission-return / installer-return continuation, because the
 *   lifecycle callback filtered to MainActivity only. The sheet
 *   stayed on PermissionRequired and its primary button looped back
 *   into the system Settings. Fixed by running the continuation for
 *   the sheet-owning activity; MainActivity is kept as a control.
 * - §1.2 With verification moved off the main thread, Install only
 *   re-checks exists + size synchronously — which is what lets the
 *   §1.1 tests drive launchInstaller with a stand-in file.
 * - §9.2 Dark mode flipped in Settings left MainActivity rendering
 *   its creation-time theme; onResume now recreates on mismatch.
 * - §6.1 QS tile stuck on "Connecting…": connectSelected's
 *   no-selection early return now clears the connecting flags the
 *   tile set before calling it.
 * - §4.1 Unbounded clipboard paste into the token field is capped
 *   at ~64 KB before setText/extraction.
 * - §2.1 A non-QR gallery image decodes to the "No QR code found"
 *   toast without an exception escaping the decode thread.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36)
public class QaFlowFixesRobolectricTest {

    @Before
    public void resetState() throws Exception {
        // FileProvider caches its path strategy (with absolute root
        // dirs) in a static map keyed by authority. Robolectric gives
        // each test method a fresh data dir, so a strategy cached by
        // an earlier method points at a deleted cache root and
        // getUriForFile throws "Failed to find configured root".
        // (One data dir per process on a real device — test-only.)
        Field cache = androidx.core.content.FileProvider.class
            .getDeclaredField("sCache");
        cache.setAccessible(true);
        ((java.util.HashMap<?, ?>) cache.get(null)).clear();
        setUpdaterField("state", AppUpdateState.Idle.INSTANCE);
        setUpdaterField("awaitingInstallPermission", false);
        setUpdaterField("installerWasInFront", false);
        AppState.INSTANCE.setConfigs(new ArrayList<>());
        AppState.INSTANCE.setSelectedConfig(null);
        AppState.INSTANCE.setConnected(false);
        AppState.INSTANCE.setConnecting(false);
        AppState.INSTANCE.setAutoConnecting(false);
        AppState.INSTANCE.setKillSwitchBlocking(false);
        AppState.INSTANCE.setDarkMode(false);
        SettingsStore.INSTANCE.setDarkModeState(false);
    }

    private void idle() {
        ShadowLooper.idleMainLooper();
    }

    // -- AppUpdater internals (the flow state is deliberately private;
    //    the audit's test drives it to PermissionRequired directly) --

    private static void setUpdaterField(String name, Object value)
        throws Exception {
        Field f = AppUpdater.class.getDeclaredField(name);
        f.setAccessible(true);
        f.set(AppUpdater.INSTANCE, value);
    }

    private static Object updaterState() throws Exception {
        Field f = AppUpdater.class.getDeclaredField("state");
        f.setAccessible(true);
        return f.get(AppUpdater.INSTANCE);
    }

    private static AppRelease fakeRelease() {
        return new AppRelease(
            "v9.9.9", "9.9.9", "V2PLUS-9.9.9.apk", "", 16L,
            UpdateChannel.STABLE, "", "", "");
    }

    /** Writes the downloaded-APK stand-in launchInstaller checks for. */
    private static void writeDownloadedApk(Activity a, AppRelease release)
        throws Exception {
        File dir = new File(a.getCacheDir(), "updates");
        assertTrue(dir.isDirectory() || dir.mkdirs());
        File apk = new File(dir, release.getAssetName());
        try (FileOutputStream out = new FileOutputStream(apk)) {
            out.write(new byte[(int) release.getSizeBytes()]);
        }
        assertEquals(release.getSizeBytes(), apk.length());
    }

    /**
     * Shared §1.1 scenario: updater opened from {@code a}, driven to
     * PermissionRequired with the user "in" the system settings to
     * grant install permission; on return the grant must be consumed
     * and the installer launched.
     */
    private void assertResumeAfterGrantLaunchesInstaller(
        Activity a, ActivityController<?> c) throws Exception {
        AppUpdater.INSTANCE.check(a);
        idle();
        AppRelease release = fakeRelease();
        setUpdaterField(
            "state", new AppUpdateState.PermissionRequired(release, false));
        setUpdaterField("awaitingInstallPermission", true);
        writeDownloadedApk(a, release);
        Shadows.shadowOf(a.getPackageManager())
            .setCanRequestPackageInstalls(true);

        c.pause();
        idle();
        c.resume();
        idle();
        Intent started = Shadows.shadowOf(a).getNextStartedActivity();
        assertNotNull(
            "returning with the grant must launch the installer", started);
        assertEquals(Intent.ACTION_VIEW, started.getAction());
        assertEquals(
            "application/vnd.android.package-archive", started.getType());
        Object state = updaterState();
        assertTrue(
            "state must have consumed PermissionRequired via Ready "
                + "into Installing, was: " + state,
            state instanceof AppUpdateState.Installing);
    }

    @Test
    public void updaterFromSettings_resumeAfterGrantLaunchesInstaller()
        throws Exception {
        ActivityController<SettingsActivity> c =
            Robolectric.buildActivity(SettingsActivity.class);
        SettingsActivity a = c.create().start().resume().visible().get();
        idle();
        assertResumeAfterGrantLaunchesInstaller(a, c);
        c.pause().stop().destroy();
    }

    @Test
    public void updaterFromMainActivity_resumeAfterGrantLaunchesInstaller()
        throws Exception {
        ActivityController<MainActivity> c =
            Robolectric.buildActivity(MainActivity.class);
        MainActivity a = c.create().start().resume().visible().get();
        idle();
        assertResumeAfterGrantLaunchesInstaller(a, c);
        c.pause().stop().destroy();
    }

    // -- §9.2 theme guard -------------------------------------------------

    @Test
    public void mainActivityRecreatesWhenThemeFlippedInSettings() {
        ActivityController<MainActivity> c =
            Robolectric.buildActivity(MainActivity.class);
        MainActivity a = c.create().start().resume().visible().get();
        idle();
        assertFalse(a.isDestroyed());

        // Control: a plain pause/resume with no flip keeps the
        // instance (the guard must not recreate spuriously).
        c.pause();
        idle();
        c.resume();
        idle();
        assertFalse("no theme flip, no recreate", a.isDestroyed());

        // The Settings switch writes store + AppState, then the user
        // returns: MainActivity must recreate into the dark layout
        // instead of keeping its creation-time light one.
        SettingsStore.INSTANCE.setDarkModeState(true);
        AppState.INSTANCE.setDarkMode(true);
        c.pause();
        idle();
        c.resume();
        idle();
        assertTrue(
            "theme mismatch on resume must recreate MainActivity",
            a.isDestroyed());
        c.destroy();
    }

    // -- §6.1 QS tile flags -------------------------------------------------

    @Test
    public void connectSelectedWithNoSelectionClearsConnectingFlags() {
        // Tile tap preconditions: it set the flags and showed
        // "Connecting…" before calling connectSelected; the
        // selection then vanished (concurrent subscription import),
        // so restoreSelection() yields null inside the flow.
        AppState.INSTANCE.setConnecting(true);
        AppState.INSTANCE.setAutoConnecting(true);
        SubscriptionFlows.INSTANCE.connectSelected(true);
        assertFalse(
            "isConnecting must be cleared on the no-selection return",
            AppState.INSTANCE.isConnecting());
        assertFalse(
            "isAutoConnecting must be cleared on the no-selection return",
            AppState.INSTANCE.isAutoConnecting());
    }

    // -- §4.1 paste cap ------------------------------------------------------

    @Test
    public void pasteHugeClipboardIsCappedAndRejected() {
        ActivityController<EditTokenActivity> c =
            Robolectric.buildActivity(EditTokenActivity.class);
        EditTokenActivity a = c.create().start().resume().visible().get();
        idle();
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 200_000; i++) sb.append('x');
        ClipboardManager cm = (ClipboardManager)
            a.getSystemService(Context.CLIPBOARD_SERVICE);
        cm.setPrimaryClip(ClipData.newPlainText("blob", sb.toString()));

        View paste = a.findViewById(R.id.subedit_paste);
        assertNotNull(paste);
        paste.performClick();
        idle();

        EditText field = a.findViewById(R.id.subedit_token);
        assertTrue(
            "field content must be capped at ~64 KB, was "
                + field.getText().length(),
            field.getText().length() <= TokenParser.MAX_INPUT_CHARS);
        TextView status = a.findViewById(R.id.subedit_status);
        assertEquals(
            a.getString(R.string.token_invalid_format),
            status.getText().toString());
        c.pause().stop().destroy();
    }

    // -- §2.1 gallery decode ---------------------------------------------------

    @Test
    public void galleryImageWithoutQrToastsAndDoesNotCrash()
        throws Exception {
        Bitmap bmp = Bitmap.createBitmap(1600, 1200, Bitmap.Config.ARGB_8888);
        bmp.eraseColor(Color.rgb(120, 120, 120));
        File img = new File(
            Files.createTempDirectory("qr-gallery").toFile(), "plain.png");
        try (FileOutputStream out = new FileOutputStream(img)) {
            assertTrue(bmp.compress(Bitmap.CompressFormat.PNG, 100, out));
        }

        ActivityController<QrCodeActivity> c =
            Robolectric.buildActivity(QrCodeActivity.class);
        QrCodeActivity a = c.create().start().resume().visible().get();
        idle();

        Intent data = new Intent();
        data.setData(Uri.fromFile(img));
        Method m = QrCodeActivity.class.getDeclaredMethod(
            "onActivityResult", int.class, int.class, Intent.class);
        m.setAccessible(true);
        // REQUEST_GALLERY = 33 in QrCodeActivity's companion.
        m.invoke(a, 33, Activity.RESULT_OK, data);

        // Decode runs on a worker thread; wait for its message.
        // Since the notification redesign (Dec 6, 2026) the message
        // surfaces as the Notifier banner on the activity, not a
        // platform Toast.
        String bannerText = null;
        long deadline = System.currentTimeMillis() + 15_000;
        while (System.currentTimeMillis() < deadline) {
            ShadowLooper.idleMainLooper();
            View banner = a.getWindow().getDecorView()
                    .findViewById(com.hamkar.v2plus.R.id.notifier_banner);
            if (banner != null) {
                android.widget.TextView tv =
                        banner.findViewById(com.hamkar.v2plus.R.id.notifier_text);
                bannerText = tv.getText().toString();
                break;
            }
            Thread.sleep(50);
        }
        assertEquals("No QR code found in that image", bannerText);
        c.pause().stop().destroy();
    }
}
