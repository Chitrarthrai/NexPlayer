package neel.nex.player;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.junit.Test;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/** CC guard: compact gaps + strong background survival.
 *  Neel decides when Instant ends; only explicit
 *  Back/slide/Stop/toggle/recents/force-stop disarms. */
public class RemoteCcGuardTest {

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

    private static String java(String n) throws Exception {
        return read("src/main/java/neel/nex/player/" + n);
    }

    @Test public void compactSpreadWeightedCells()
            throws Exception {
        String xml = read("src/main/res/layout/"
                + "remote_notification_compact.xml");
        assertTrue(xml.contains("72dp"));
        assertTrue(xml.contains("52dp"));
        assertTrue(xml.split("layout_weight=\"1\"").length >= 4);
        assertFalse(xml.contains("paddingEnd=\"56dp\""));
        assertFalse(xml.contains("<Space"));
        assertTrue(xml.contains("remoteNotifPower"));
        assertTrue(xml.contains("remoteNotifPlayPause"));
        assertTrue(xml.contains("remoteNotifMute"));
    }

    @Test public void persistedArmedCommitClearFirst()
            throws Exception {
        String g = java("RemoteGraceChunk.java");
        assertTrue(g.contains("KEY_ARMED"));
        assertTrue(g.contains(".commit()"));
        assertTrue(g.contains("restoreArmedIfNeeded"));
        assertTrue(g.contains("reviveIfArmed"));
        assertTrue(g.contains("setAndAllowWhileIdle"));
        assertFalse(g.contains("setExact"));
        int disarm = g.indexOf("static void disarm(");
        int clear = g.indexOf("clearPersistedArmed(ctx)",
                disarm);
        int cancel = g.indexOf("RemoteNotifyChunk.cancel",
                disarm);
        assertTrue(disarm >= 0 && clear > disarm
                && cancel > clear);
        assertTrue(g.contains("gate transient keep-alive"));
    }

    @Test public void stickyConnectedDeviceWatchdog()
            throws Exception {
        String svc = java("RemoteInstantService.java");
        assertTrue(svc.contains("return START_STICKY;"));
        assertTrue(svc.contains("restoreArmedIfNeeded"));
        assertTrue(svc.contains("onTimeout"));
        assertTrue(svc.contains(
                "FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE"));
        String man = read("src/main/AndroidManifest.xml");
        assertTrue(man.contains(
                "android:foregroundServiceType=\"connectedDevice\""));
        assertTrue(man.contains(
                "FOREGROUND_SERVICE_CONNECTED_DEVICE"));
        assertTrue(man.contains(
                "REQUEST_IGNORE_BATTERY_OPTIMIZATIONS"));
        assertTrue(man.contains("RemoteInstantWatchdogReceiver"));
        assertFalse(man.contains("shortService"));
        String wd = java("RemoteInstantWatchdogReceiver.java");
        assertTrue(wd.contains("reviveIfArmed"));
    }

    @Test public void batteryRequestOnEnableOnly()
            throws Exception {
        String s = java("SettingsRemoteChunk.java");
        assertTrue(s.contains("requestBatteryUnrestricted"));
        assertTrue(s.contains(
                "ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS"));
        assertTrue(s.contains("isIgnoringBatteryOptimizations"));
    }
}
