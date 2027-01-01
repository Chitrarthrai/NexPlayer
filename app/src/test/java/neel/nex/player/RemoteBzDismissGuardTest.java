package neel.nex.player;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.junit.Test;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/** BZ: sliding the Remote notification away must never
 *  kill pairing. Root cause was BY SSL cache aliasing:
 *  cached PinningTrust held the pin array connect()
 *  zeroes in finally, so reconnect pin-mismatched. */
public class RemoteBzDismissGuardTest {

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

    private static String main(String name) throws Exception {
        return read("src/main/java/neel/nex/player/" + name);
    }

    @Test public void pinTrustClonesNeverAliases()
            throws Exception {
        String id = main("RemoteIdentityChunk.java");
        // CM: GitHub identity exact — no SSL cache to
        // alias; connectPinned clones before connect().
        assertFalse(id.contains("SSL_CACHE"));
        assertTrue(id.contains("pinSha256.clone()"));
    }

    @Test public void dismissStopsSessionOnly()
            throws Exception {
        String core = main("RemoteControlCore.java");
        assertTrue(core.contains("onNotificationDismissed"));
        assertTrue(core.contains("LeaseMode.OFF"));
        String ui = main("RemoteUiChunk.java");
        int i = ui.lastIndexOf("void onNotificationDismissed()");
        assertTrue(i >= 0);
        String body = ui.substring(i, i + 600);
        assertTrue(body.contains("disconnect()"));
        assertFalse(body.contains("forgetPin("));
        assertFalse(body.contains("wipeAll("));
        String grace = main("RemoteGraceChunk.java");
        int g = grace.indexOf("onNotificationDismissed");
        assertTrue(g >= 0);
        String gbody = grace.substring(g, g + 700);
        assertFalse(gbody.contains("clearHolder"));
        assertFalse(gbody.contains("teardown"));
        String notify = main("RemoteNotifyChunk.java");
        int n = notify.indexOf("static void onDismissed");
        String nbody = notify.substring(n, n + 600);
        assertFalse(nbody.contains("forgetPin("));
        assertFalse(nbody.contains("wipeAll("));
    }

    @Test public void forgetPathStillSeparate()
            throws Exception {
        String id = main("RemoteIdentityChunk.java");
        assertTrue(id.contains("static void forgetPin"));
        assertTrue(id.contains("static boolean wipeAll"));
    }

    @Test public void coreDismissDecisionStop() {
        RemoteControlCore core = new RemoteControlCore();
        core.setPadSessionHeld(true, 1_000L);
        assertEquals(RemoteControlCore.LeaseDecision.STOP,
                core.onNotificationDismissed(2_000L));
        assertEquals(RemoteControlCore.LeaseMode.OFF,
                core.leaseMode());
        assertFalse(core.leaseAlive(2_000L));
    }
}
