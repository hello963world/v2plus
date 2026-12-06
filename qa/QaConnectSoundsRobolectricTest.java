import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.media.AudioManager;
import com.hamkar.v2plus.bg.VPNService;
import com.hamkar.v2plus.core.ConnectSoundPolicy;
import com.hamkar.v2plus.core.ConnectSounds;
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
 * Status-sound wiring (owner order Dec 5, 2026): the sounds hang
 * off the connect flow's real transitions — CoreBridge's broadcast
 * choke point and the failure funnels — via ConnectSounds, with a
 * recording player seam standing in for SoundPool. Pins:
 *  - broadcast -> sound mapping with exactly-once dedupe,
 *  - failure while idle sounds FAILED and swallows the teardown
 *    DISCONNECTED that follows it,
 *  - failure on a live tunnel stays silent (the drop sounds),
 *  - a fully silent ringer mutes every path.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36)
public class QaConnectSoundsRobolectricTest {

    private final List<ConnectSoundPolicy.Sound> played = new ArrayList<>();
    private Context ctx;
    private AudioManager audio;

    @Before
    public void setUp() {
        ctx = RuntimeEnvironment.getApplication();
        audio = (AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
        // Via the real API: ShadowAudioManager's own setter is
        // protected in Robolectric 4.18; the shadow intercepts this.
        audio.setRingerMode(AudioManager.RINGER_MODE_NORMAL);
        ConnectSounds.INSTANCE.resetForTest();
        played.clear();
        ConnectSounds.INSTANCE.setPlayerOverride(
            (Function2<Context, ConnectSoundPolicy.Sound, kotlin.Unit>)
                (c, s) -> {
                    played.add(s);
                    return kotlin.Unit.INSTANCE;
                });
    }

    @After
    public void tearDown() {
        ConnectSounds.INSTANCE.resetForTest();
        audio.setRingerMode(AudioManager.RINGER_MODE_NORMAL);
    }

    private void broadcast(String state) {
        ConnectSounds.INSTANCE.onBroadcastState(ctx, state);
    }

    @Test
    public void connectedBroadcast_playsOnce() {
        broadcast(VPNService.STATE_CONNECTED);
        broadcast(VPNService.STATE_CONNECTED);
        assertEquals(1, played.size());
        assertEquals(ConnectSoundPolicy.Sound.CONNECTED, played.get(0));
    }

    @Test
    public void disconnectAfterConnect_playsOnce() {
        broadcast(VPNService.STATE_CONNECTED);
        broadcast(VPNService.STATE_DISCONNECTED);
        broadcast(VPNService.STATE_DISCONNECTED);
        assertEquals(2, played.size());
        assertEquals(ConnectSoundPolicy.Sound.DISCONNECTED, played.get(1));
    }

    @Test
    public void disconnectWithoutConnect_isSilent() {
        broadcast(VPNService.STATE_DISCONNECTED);
        assertTrue(played.isEmpty());
    }

    @Test
    public void failureWhileIdle_playsFailed_teardownStaysSilent() {
        ConnectSounds.INSTANCE.onConnectFailed(ctx);
        broadcast(VPNService.STATE_DISCONNECTED);
        assertEquals(1, played.size());
        assertEquals(ConnectSoundPolicy.Sound.FAILED, played.get(0));
    }

    @Test
    public void failureWhileConnected_suppressed_dropSounds() {
        broadcast(VPNService.STATE_CONNECTED);
        ConnectSounds.INSTANCE.onConnectFailed(ctx);
        broadcast(VPNService.STATE_DISCONNECTED);
        assertEquals(2, played.size());
        assertEquals(ConnectSoundPolicy.Sound.CONNECTED, played.get(0));
        assertEquals(ConnectSoundPolicy.Sound.DISCONNECTED, played.get(1));
    }

    @Test
    public void silentRinger_mutesEverything() {
        audio.setRingerMode(AudioManager.RINGER_MODE_SILENT);
        broadcast(VPNService.STATE_CONNECTED);
        ConnectSounds.INSTANCE.onConnectFailed(ctx);
        broadcast(VPNService.STATE_DISCONNECTED);
        assertTrue("no sound may play while the ringer is silent",
            played.isEmpty());
    }
}
