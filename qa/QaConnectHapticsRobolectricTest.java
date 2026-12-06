import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.media.AudioManager;
import com.hamkar.v2plus.bg.VPNService;
import com.hamkar.v2plus.core.ConnectHapticPatterns;
import com.hamkar.v2plus.core.ConnectHaptics;
import java.util.ArrayList;
import java.util.List;
import kotlin.jvm.functions.Function2;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

/**
 * Soft bass vibration wiring (owner order Dec 6, 2026): the mirror
 * of QaConnectSoundsRobolectricTest for ConnectHaptics. The
 * haptics hang off the same choke points as the sounds
 * (CoreBridge's broadcast point, the terminal failure funnels)
 * with their own ConnectSoundPolicy instance fed the identical
 * event stream, so the exactly-once and suppression rules must
 * hold identically: a transition that stays silent also stays
 * vibration-free. A recording player seam stands in for the
 * Vibrator.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36)
public class QaConnectHapticsRobolectricTest {

    private final List<ConnectHapticPatterns.Pattern> played = new ArrayList<>();
    private Context ctx;
    private AudioManager audio;

    @Before
    public void setUp() {
        ctx = RuntimeEnvironment.getApplication();
        audio = (AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
        audio.setRingerMode(AudioManager.RINGER_MODE_NORMAL);
        ConnectHaptics.INSTANCE.resetForTest();
        played.clear();
        ConnectHaptics.INSTANCE.setPlayerOverride(
            (Function2<Context, ConnectHapticPatterns.Pattern, kotlin.Unit>)
                (c, p) -> {
                    played.add(p);
                    return kotlin.Unit.INSTANCE;
                });
    }

    @After
    public void tearDown() {
        ConnectHaptics.INSTANCE.resetForTest();
        audio.setRingerMode(AudioManager.RINGER_MODE_NORMAL);
    }

    private void broadcast(String state) {
        ConnectHaptics.INSTANCE.onBroadcastState(ctx, state);
    }

    @Test
    public void connectedBroadcast_vibratesThump_once() {
        broadcast(VPNService.STATE_CONNECTED);
        broadcast(VPNService.STATE_CONNECTED);
        assertEquals(1, played.size());
        assertSame(ConnectHapticPatterns.INSTANCE.getCONNECTED(), played.get(0));
    }

    @Test
    public void disconnectAfterConnect_vibratesRelease_once() {
        broadcast(VPNService.STATE_CONNECTED);
        broadcast(VPNService.STATE_DISCONNECTED);
        broadcast(VPNService.STATE_DISCONNECTED);
        assertEquals(2, played.size());
        assertSame(ConnectHapticPatterns.INSTANCE.getDISCONNECTED(), played.get(1));
    }

    @Test
    public void disconnectWithoutConnect_isStill() {
        broadcast(VPNService.STATE_DISCONNECTED);
        assertTrue(played.isEmpty());
    }

    @Test
    public void failureWhileIdle_vibratesFailed_teardownStaysStill() {
        ConnectHaptics.INSTANCE.onConnectFailed(ctx);
        broadcast(VPNService.STATE_DISCONNECTED);
        assertEquals(1, played.size());
        assertSame(ConnectHapticPatterns.INSTANCE.getFAILED(), played.get(0));
    }

    @Test
    public void failureWhileConnected_suppressed_dropVibrates() {
        broadcast(VPNService.STATE_CONNECTED);
        ConnectHaptics.INSTANCE.onConnectFailed(ctx);
        broadcast(VPNService.STATE_DISCONNECTED);
        assertEquals(2, played.size());
        assertSame(ConnectHapticPatterns.INSTANCE.getCONNECTED(), played.get(0));
        assertSame(ConnectHapticPatterns.INSTANCE.getDISCONNECTED(), played.get(1));
    }

    @Test
    public void silentRinger_stillsEverything() {
        audio.setRingerMode(AudioManager.RINGER_MODE_SILENT);
        broadcast(VPNService.STATE_CONNECTED);
        ConnectHaptics.INSTANCE.onConnectFailed(ctx);
        broadcast(VPNService.STATE_DISCONNECTED);
        assertTrue("no vibration may fire while the ringer is silent",
            played.isEmpty());
    }
}
