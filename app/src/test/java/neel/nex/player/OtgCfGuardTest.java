package neel.nex.player;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.junit.Test;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/** CF guard: OTG removal (incl. during a Remote->Regular
 *  mode-switch restart) must never crash the app. Stale USB
 *  callbacks die with their registration, Browser/Setup
 *  ignore dead screens, and a vanished local source in the
 *  player saves once + honest error, never repeat-one. */
public class OtgCfGuardTest {

    private static String java(String n) throws Exception {
        String rel = "src/main/java/neel/nex/player/" + n;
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

    @Test public void gateClosesOnce() {
        UsbStorageMonitor.Gate g = new UsbStorageMonitor.Gate();
        assertTrue(g.isActive());
        assertTrue(g.close());
        assertFalse(g.isActive());
        assertFalse(g.close());
        UsbStorageMonitor.Gate g2 = new UsbStorageMonitor.Gate();
        assertTrue(g2.generation > g.generation);
    }

    @Test public void unregisterCancelsDelayedAndExecutor()
            throws Exception {
        String m = java("UsbStorageMonitor.java");
        assertTrue(m.contains("reg.gate.close()"));
        assertTrue(m.contains("removeCallbacksAndMessages(reg.token)"));
        assertTrue(m.contains("reg.token, delay"));
        assertTrue(m.contains("reg.executor.shutdownNow()"));
        assertTrue(m.contains("unregisterStorageVolumeCallback"));
        // Enumeration + listener delivery survive Throwable.
        assertTrue(m.contains("NexLog.survived(\"usb enumerate\""));
        assertTrue(m.contains("NexLog.survived(\"usb listener\""));
        assertFalse(m.contains("catch (Exception ignored)"));
    }

    @Test public void browserAndSetupDeadScreenGuards()
            throws Exception {
        String b = java("BrowserActivity.java");
        assertTrue(b.contains("usbRemovedHandled"));
        assertTrue(b.contains("isFinishing() || isDestroyed()"));
        String s = java("SetupWizardActivity.java");
        assertTrue(s.contains(
                "if (isFinishing() || isDestroyed()) return;"));
        assertTrue(s.contains("NexLog.survived(\"setup refresh\""));
    }

    @Test public void vanishedLocalSourceDetection() {
        assertTrue(PlayerStartChunk.localSourceVanished(
                "/storage/NOPE-OTG/movie.mkv"));
        assertTrue(PlayerStartChunk.localSourceVanished(
                "file:///storage/NOPE-OTG/movie.mkv"));
        assertFalse(PlayerStartChunk.localSourceVanished(null));
        assertFalse(PlayerStartChunk.localSourceVanished(""));
        assertFalse(PlayerStartChunk.localSourceVanished(
                "smb://server/share/movie.mkv"));
        assertFalse(PlayerStartChunk.localSourceVanished(
                "https://example.com/movie.mkv"));
        assertFalse(PlayerStartChunk.localSourceVanished(
                "content://media/external/video/1"));
    }

    @Test public void playerDispatchAndVanishedGuards()
            throws Exception {
        String p = java("PlayerStartChunk.java");
        assertTrue(p.contains(
                "NexLog.survived(\"player event dispatch\""));
        assertTrue(p.contains("handleVanishedSource()"));
        assertTrue(p.contains("vanishedHandled"));
        // Vanished check runs before repeat-one replay.
        assertTrue(p.indexOf("handleVanishedSource()) break")
                < p.indexOf("Repeat one: replay"));
    }

    @Test public void modeSwitchBreadcrumbsAndVersion()
            throws Exception {
        String r = java("RemoteMode.java");
        assertTrue(r.contains("mode switch start to="));
        assertTrue(r.contains("mode switch saved, restarting"));
        String rel = "build.gradle";
        String g = null;
        for (String c : new String[]{rel, "app/" + rel}) {
            File f = new File(c);
            if (f.isFile()) g = new String(
                    Files.readAllBytes(f.toPath()),
                    StandardCharsets.UTF_8);
        }
        assertTrue(g != null && g.contains("versionCode 223"));
        assertTrue(g.contains("'8.2.23'"));
    }
}
