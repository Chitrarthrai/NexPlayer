package neel.nex.player;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.junit.Test;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/** Guard AG: Android <=11 notification permanent + silent
 *  + lock-screen public, no foreground service. BW: same
 *  form on 12+ too (MediaStyle 12, custom 13+ icons). */
public class RemoteAgGuardTest {

    private static String read(String rel) throws Exception {
        for (String c : new String[]{rel, "app/" + rel,
                "../app/" + rel}) {
            File f = new File(c);
            if (f.isFile()) return new String(
                    Files.readAllBytes(f.toPath()),
                    StandardCharsets.UTF_8);
        }
        fail("cannot locate " + rel);
        return "";
    }

    @Test public void agSplitAtAndroid11() {
        assertTrue(RemoteNotifyChunk.permanentSilent(24));
        assertTrue(RemoteNotifyChunk.permanentSilent(30));
        // BW: 12+ gets the AG form too, not buried.
        assertTrue(RemoteNotifyChunk.permanentSilent(31));
        assertTrue(RemoteNotifyChunk.permanentSilent(32));
        assertTrue(RemoteNotifyChunk.permanentSilent(33));
        // AA split untouched: 12 MediaStyle, 13+ custom.
        assertTrue(RemoteNotifyChunk.useMediaStyle(32));
        assertFalse(RemoteNotifyChunk.useMediaStyle(33));
    }

    @Test public void agSilentOngoingPublicPlaying()
            throws Exception {
        String n = read("src/main/java/neel/nex/player/"
                + "RemoteNotifyChunk.java");
        assertTrue(n.contains("remote_session_ag"));
        assertTrue(n.contains(
                "NotificationManager.IMPORTANCE_DEFAULT"));
        assertTrue(n.contains("ch.setSound(null, null)"));
        assertTrue(n.contains("ch.enableVibration(false)"));
        assertTrue(n.contains("setLockscreenVisibility("));
        assertTrue(n.contains(".setOngoing(ag)"));
        assertTrue(n.contains(".setSilent(!ag)"));
        assertTrue(n.contains("VISIBILITY_PUBLIC"));
        assertTrue(n.contains("STATE_PLAYING"));
        // Paused/status only as the non-AG fallback shape.
        assertTrue(n.contains("STATE_PAUSED"));
        assertTrue(n.contains("CATEGORY_STATUS"));
        // No foreground service / app-active chip, ever.
        assertFalse(n.contains("startForeground"));
        assertFalse(n.contains("FOREGROUND_SERVICE"));
        // Pad close still cancels + releases the session.
        assertTrue(n.contains("nm.cancel(NOTIF_ID)"));
        assertTrue(n.contains("mediaSession.release()"));
    }
}
