package neel.nex.player;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.junit.Test;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/** CL guard: exact 8.2.7 Remote pairing/connect restore. */
public class RemoteChGuardTest {
    private static String read(String rel) throws Exception {
        String[] c = {rel, "app/" + rel, "../app/" + rel};
        for (String p : c) {
            File f = new File(p);
            if (f.isFile()) return new String(
                    Files.readAllBytes(f.toPath()),
                    StandardCharsets.UTF_8);
        }
        fail("cannot locate " + rel);
        return "";
    }

    @Test public void coPocketPairingNoProbe()
            throws Exception {
        String u = read("src/main/java/neel/nex/player/"
                + "RemoteUiChunk.java");
        assertFalse(u.contains("PAIR_CLOSE_GRACE_MS"));
        assertFalse(u.contains("PROBE_CLOSE_GRACE_MS"));
        assertFalse(u.contains("PROBE_OVERALL_MS"));
        assertFalse(u.contains("probePairedSession"));
        assertFalse(u.contains("awaitPairGrace"));
        int finish = u.indexOf("pin = p.finish(code)");
        int close = u.indexOf("p.closeSync();", finish);
        int save = u.indexOf("commitPairedIdentity(", close);
        int paired = u.indexOf("cb.onPaired(pinHex)", save);
        assertTrue(finish > 0 && close > finish
                && save > close && paired > save);
        assertFalse(u.contains("pairingActive")); // CQ removed
        assertFalse(u.contains("pairingOwner")); // CQ removed
        assertFalse(u.contains("cleanAttempt"));
        assertFalse(u.contains("powerRestartArmed"));
        assertFalse(u.contains("probeRetryable"));
        assertFalse(u.contains("remote_pair_probe_failed"));
        assertFalse(u.contains("remote_pair_commit_failed"));
        String g = read("src/main/java/neel/nex/player/"
                + "RemoteGraceChunk.java");
        String n = read("src/main/java/neel/nex/player/"
                + "RemoteNotifyChunk.java");
        String sl = read("src/main/java/neel/nex/player/"
                + "RemoteSleepChunk.java");
        assertFalse(g.contains("pairingActive")); // CQ
        assertFalse(n.contains("pairingActive"));
        assertFalse(sl.contains("pairingActive"));
        assertFalse(sl.contains("suspendForPairing"));
    }

    @Test public void version213() throws Exception {
        String g = read("build.gradle");
        assertTrue(g.contains("versionCode 230"));
        assertTrue(g.contains("'8.2.30'"));
    }
}
