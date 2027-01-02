package neel.nex.player;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.junit.Test;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/** Guard A/D/G/H/I (7.7.0 Ricca half). */
public class RemoteAlphabetGuardTest {

    private static String read(String rel) throws Exception {
        String[] candidates = {rel, "app/" + rel, "../app/" + rel};
        for (String c : candidates) {
            File f = new File(c);
            if (f.isFile()) return new String(
                    Files.readAllBytes(f.toPath()),
                    StandardCharsets.UTF_8);
        }
        fail("cannot locate " + rel);
        return "";
    }

    @Test public void aNotificationThreeFixedButtons() throws Exception {
        String n = read("src/main/java/neel/nex/player/RemoteNotifyChunk.java");
        assertTrue(n.contains("KEY_POWER"));
        assertTrue(n.contains("KEY_PLAY_PAUSE"));
        assertTrue(n.contains("KEY_MUTE"));
        assertFalse(n.contains("KEY_VOLUME_UP"));
        assertFalse(n.contains("KEY_VOLUME_DOWN"));
        // P: emoji standard actions, no custom layout/fade.
        assertTrue(n.contains("EMOJI_POWER"));
        assertFalse(n.contains("RemoteViews compact"));
        assertFalse(n.contains("vol_up"));
        assertFalse(n.contains("vol_down"));
    }

    @Test public void gNoForegroundService() throws Exception {
        String manifest = read("src/main/AndroidManifest.xml");
        // BY: G reversed only behind opt-in Keep-ready
        // (default off, RemoteByGuardTest).
        assertFalse(manifest.contains("RemoteSessionService"));
        assertTrue(manifest.contains("RemoteInstantService"));
        assertTrue(manifest.contains("RemoteActionReceiver"));
        String grace = read("src/main/java/neel/nex/player/RemoteGraceChunk.java");
        assertFalse(grace.contains("startForegroundService"));
        // G disconnect-on-leave (AI reverted AH
        // keep-connected exact): pause disconnects, holder
        // retains controller/TV for instant return.
        assertFalse(grace.contains("keptForNotification"));
        assertTrue(grace.contains("controller.disconnect()"));
        assertTrue(grace.contains("paused = true"));
    }

    @Test public void hWakeupForAnyQueuedInput() throws Exception {
        String ui = read("src/main/java/neel/nex/player/RemoteUiChunk.java");
        assertTrue(ui.contains("WAKEUP first for queued non-Power input"));
        assertFalse(ui.contains("if (powerQueued && !s.sendKey(KEY_WAKEUP"));
        assertTrue(ui.contains("attemptStartedElapsed"));
    }

    @Test public void dAppsFullscreenStatusBar() throws Exception {
        // D/K fullscreen frost, W form: blur extends under
        // the status bar/notch and the bars are never hidden
        // (hiding letterboxed the notch black, 1366).
        String apps = read("src/main/java/neel/nex/player/RemoteAppsChunk.java");
        assertTrue(apps.contains("extendOverlayToEdges()"));
        assertFalse(apps.contains("setSystemBarsHidden"));
    }

    @Test public void iListPowerRemovedCi() throws Exception {
        String layout = read("src/main/res/layout/item_remote_tv.xml");
        assertFalse(layout.contains("remoteTvPower"));
        String list = read("src/main/java/neel/nex/player/RemoteListChunk.java");
        assertFalse(list.contains("powerTv"));
        assertTrue(list.contains("host.openRemote(tv)"));
        String act = read("src/main/java/neel/nex/player/RemoteActivity.java");
        assertFalse(act.contains("public boolean powerTv"));
    }
}
