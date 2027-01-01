package neel.nex.player;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.junit.Test;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/** BY guards: FGS lease, fast-cold, enqueue-at-tap. */
public class RemoteControlCoreByGuardTest {

    private static String read(String rel) throws Exception {
        String[] c = {rel, "app/" + rel, "../app/" + rel};
        for (String x : c) {
            File f = new File(x);
            if (f.isFile()) return new String(
                    Files.readAllBytes(f.toPath()),
                    StandardCharsets.UTF_8);
        }
        fail("cannot locate " + rel);
        return "";
    }

    @Test public void fgsLeaseNoTimeExpiry() {
        RemoteControlCore core = new RemoteControlCore();
        core.arm(1_000L);
        core.markReady(1_000L);
        core.setPadSessionHeld(true, 1_000L);
        core.noteInbound(3_600_000L);
        assertTrue(core.leaseAlive(3_600_000L));
        assertEquals(RemoteControlCore.LeaseDecision.HOLD,
                core.leaseDecision(3_600_000L));
    }

    @Test public void disarmedLeaseStopsNoParked() {
        RemoteControlCore core = new RemoteControlCore();
        core.markReady(1_000L);
        core.dispatchNow(core.newCommand("tv",
                RemoteControlCore.Kind.KEY, 85, 3, null,
                0, 0, 1_000L, "test", null), 1_000L);
        core.noteInbound(200_000L);
        assertFalse(core.leaseAlive(200_000L));
        assertEquals(
                RemoteControlCore.LeaseDecision.STOP,
                core.leaseDecision(200_000L));
    }

    @Test public void suspectUnderFgsStillReconnects() {
        RemoteControlCore core = new RemoteControlCore();
        core.arm(1_000L);
        core.markReady(1_000L);
        core.setPadSessionHeld(true, 1_000L);
        assertTrue(core.suspect(9_000L));
        assertFalse(core.leaseAlive(9_000L));
        assertEquals(RemoteControlCore.LeaseDecision
                        .RECONNECT_SUSPECT,
                core.leaseDecision(9_000L));
    }

    @Test public void deadlinesAndBackoff() {
        assertEquals(2_500L, RemoteControlCore
                .phaseDeadlineMs(
                        RemoteControlCore.Phase.TCP, false));
        assertEquals(3_000L, RemoteControlCore
                .phaseDeadlineMs(
                        RemoteControlCore.Phase.TLS, false));
        assertEquals(20_000L, RemoteControlCore
                .phaseDeadlineMs(
                        RemoteControlCore.Phase.TCP, true));
        assertTrue(RemoteControlCore.backoffMs(0) < 500L);
        assertTrue(RemoteControlCore.backoffMs(3) >= 2_000L);
        assertEquals(400L,
                RemoteControlCore.wakeEscalationMs());
    }

    @Test public void enqueueAtTapNoProbeHold()
            throws Exception {
        String n = read("src/main/java/neel/nex/player/"
                + "RemoteNotifyChunk.java");
        assertTrue(n.contains("sendKeyCommand"));
        assertFalse(n.contains("MEDIA_PROBE_MS);"));
        assertFalse(n.contains("sendOneShot"));
    }

    @Test public void sslCacheInvalidation()
            throws Exception {
        String i = read("src/main/java/neel/nex/player/"
                + "RemoteIdentityChunk.java");
        assertFalse(i.contains("sslContextFor"));
        assertFalse(i.contains("SSL_CACHE"));
        assertFalse(i.contains("invalidateSslCache"));
    }

    @Test public void logRedactedLease() {
        RemoteControlCore core = new RemoteControlCore();
        RemoteControlCore.Command c = core.newCommand(
                "tv", RemoteControlCore.Kind.TEXT, 0, 3,
                "secret typed", 0, 0, 1_000L, "test", null);
        String line = core.logLine(c,
                RemoteControlCore.Outcome.WRITTEN,
                1_100L, 0, 100L);
        assertFalse(line.contains("secret"));
        assertTrue(line.contains("lease="));
    }
}
