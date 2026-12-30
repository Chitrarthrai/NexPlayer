package neel.nex.player;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.junit.Test;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/** Guard AI: AH keep-connected reverted exact (7.8.10
 *  disconnect/one-shot reconnect, no stale kept session);
 *  Play/Mute direct cached-host probe with no wake
 *  stimulus/settle/poll delay, queue+wake fallback never
 *  misses; Power two-phase safety kept. Cast neighbour
 *  untouched: wake stimulus gated on no Cast session,
 *  sender-nexwake. */
public class RemoteAiGuardTest {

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

    @Test public void aiAhRevertedDisconnectOneShot()
            throws Exception {
        String g = read("src/main/java/neel/nex/player/"
                + "RemoteGraceChunk.java");
        String n = read("src/main/java/neel/nex/player/"
                + "RemoteNotifyChunk.java");
        // No kept background session anywhere.
        assertFalse(g.contains("keptForNotification"));
        assertFalse(g.contains("adoptOneShot"));
        assertFalse(g.contains("onNotificationOff"));
        assertFalse(n.contains("keptForNotification"));
        assertFalse(n.contains("adoptOneShot"));
        // Leaving disconnects; one-shot pauses after.
        assertTrue(g.contains("controller.disconnect()"));
        assertTrue(n.contains("c.disconnect()"));
        assertTrue(n.contains("c.shutdown()"));
        assertFalse(g.contains("startForeground"));
        assertFalse(n.contains("startForeground"));
        // Pad close still cancels notification.
        assertTrue(g.contains("RemoteNotifyChunk.cancel(ctx)"));
    }

    @Test public void aiFastMediaProbeNoMiss()
            throws Exception {
        String n = read("src/main/java/neel/nex/player/"
                + "RemoteNotifyChunk.java");
        String u = read("src/main/java/neel/nex/player/"
                + "RemoteUiChunk.java");
        // Direct cached-host connect, held keys, live send.
        assertTrue(n.contains("c.connectDirect(tv)"));
        assertTrue(n.contains("oneShotPending"));
        assertTrue(n.contains("MEDIA_PROBE_MS = 1_500L"));
        assertTrue(n.contains("POLL_MS = 50L"));
        // Probe failure queues + wakes (never miss), no
        // 700ms wake settle on the media replay.
        assertTrue(n.contains("flushPendingQueued"));
        assertTrue(n.contains("skipWakeSettleOnce()"));
        assertTrue(u.contains("skipWakeSettle"));
        assertTrue(u.contains("connectDirect"));
        assertTrue(u.contains("!directConnect"));
        // Power two-phase probe kept.
        assertTrue(n.contains("2_500L"));
        assertTrue(n.contains(
                "oneShotKey == RemoteUiChunk.KEY_POWER"));
    }

    @Test public void aiCastNeighbourUntouched()
            throws Exception {
        String u = read("src/main/java/neel/nex/player/"
                + "RemoteUiChunk.java");
        assertTrue(u.contains(
                "CastHostState.get().hasSession()"));
        assertTrue(u.contains("castConnectWake"));
        String w = read("src/main/java/neel/nex/player/"
                + "RemoteWakeChunk.java");
        assertTrue(w.contains("sender-nexwake"));
    }
}
