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
        // CA/CB: armed pad session only; no one-shot,
        // no parked lease, no independent arm.
        assertFalse(g.contains("armFromExplicitInput"));
        assertFalse(n.contains("sendOneShot"));
        assertFalse(n.contains("connectDirect(tv)"));
        assertTrue(g.contains("controller.disconnect()"));
        assertTrue(g.contains("RemoteNotifyChunk.cancel(ctx)"));
        assertFalse(g.contains("startForeground"));
        assertFalse(n.contains("startForeground"));
    }

    @Test public void aiFastMediaProbeNoMiss()
            throws Exception {
        String n = read("src/main/java/neel/nex/player/"
                + "RemoteNotifyChunk.java");
        String u = read("src/main/java/neel/nex/player/"
                + "RemoteUiChunk.java");
        // Exact seq taps on the armed session, no probe
        // hold, no wake settle on media replay.
        assertTrue(n.contains("sendKeyCommand"));
        assertTrue(n.contains("tapSeq"));
        assertTrue(n.contains("skipWakeSettleOnce()"));
        assertTrue(u.contains("skipWakeSettle"));
        assertTrue(n.contains("sendPowerToggleExact(seq)"));
        assertTrue(n.contains("sendKeyExact(key, seq)"));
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
