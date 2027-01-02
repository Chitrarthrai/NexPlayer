package neel.nex.player;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.junit.Test;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/** Guard BW: Remote notification AG form on Android 12+
 *  too (was buried/gone there, present on 11), minimize
 *  repost clears dismissal, 13+ permission refusal logged,
 *  and a connecting attempt with TCP progress is never
 *  restarted at 1.5s (slow-phone TLS thrown away). */
public class RemoteBwGuardTest {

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

    private static final String MAIN =
            "src/main/java/neel/nex/player/";

    @Test public void agFormEveryVersion() throws Exception {
        for (int sdk : new int[]{24, 30, 31, 32, 33, 35}) {
            assertTrue("sdk " + sdk,
                    RemoteNotifyChunk.permanentSilent(sdk));
        }
        // Icon form split untouched: 12 MediaStyle, 13+ custom.
        assertTrue(RemoteNotifyChunk.useMediaStyle(32));
        assertFalse(RemoteNotifyChunk.useMediaStyle(33));
        String n = read(MAIN + "RemoteNotifyChunk.java");
        assertTrue(n.contains(".setOngoing(ag)"));
        assertTrue(n.contains("CATEGORY_TRANSPORT"));
        assertTrue(n.contains(".setSilent(!ag)"));
        assertTrue(n.contains("STATE_PLAYING"));
        assertTrue(n.contains("remote_session_ag"));
        assertTrue(n.contains("remote_session_bw"));
        assertFalse(n.contains("startForeground"));
    }

    @Test public void minimizeRepostsAndPermissionLogged()
            throws Exception {
        String g = read(MAIN + "RemoteGraceChunk.java");
        // CA/CB: slide sticks through minimize.
        assertTrue(g.contains(
                "RemoteNotifyChunk.show(ctx, tv, false)"));
        String n = read(MAIN + "RemoteNotifyChunk.java");
        assertTrue(n.contains("POST_NOTIFICATIONS denied"));
        // Pad close still cancels.
        assertTrue(g.contains("RemoteNotifyChunk.cancel(ctx)"));
    }

    @Test public void progressAttemptNeverRestarted()
            throws Exception {
        String u = read(MAIN + "RemoteUiChunk.java");
        assertFalse(u.contains("attemptProgress()"));
        // Every 1.5s restart gate is progress-aware.
        assertTrue(u.contains("&& !attemptTransportUp"));
        String i = read(MAIN + "RemoteIdentityChunk.java");
        assertFalse(i.contains("markTcpConnected()"));
        String s = read(MAIN + "RemoteSessionChunk.java");
        assertFalse(s.contains("boolean tcpConnected()"));
        // No AH keep-connected resurrection.
        assertFalse(u.contains("keepConnected"));
    }

    @Test public void version199() throws Exception {
        String gradle = read("build.gradle");
        assertTrue(gradle.contains("versionCode 230"));
        assertTrue(gradle.contains("'8.2.30'"));
    }
}
