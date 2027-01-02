package neel.nex.player;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import org.junit.Test;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
/** Guard BY (Ricca half): opt-in Instant Media Control FGS. */
public class RemoteByGuardTest {
    private static String read(String rel) throws Exception {
        for (String c : new String[]{rel, "app/" + rel, "../app/" + rel}) {
            File f = new File(c);
            if (f.isFile()) return new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
        }
        fail("cannot locate " + rel); return "";
    }
    @Test public void version202() throws Exception {
        String g = read("build.gradle");
        assertTrue(g.contains("versionCode 230"));
        assertTrue(g.contains("'8.2.30'"));
    }
    @Test public void optInDefaultOffBothModes() throws Exception {
        String prefs = read("src/main/java/neel/nex/player/Prefs.java");
        assertTrue(prefs.contains("KEY_REMOTE_KEEP_READY, false"));
        String settings = read("src/main/java/neel/nex/player/SettingsRemoteChunk.java");
        assertTrue(settings.contains("wireInstantToggle(R.id.rowRemoteKeepReady)"));
        String regular = read("src/main/java/neel/nex/player/SettingsActivity.java");
        assertTrue(regular.contains("wireInstantToggle(R.id.rowRemoteKeepReadyRegular)"));
    }
    @Test public void connectedDeviceServiceOwnsNotif() throws Exception {
        String m = read("src/main/AndroidManifest.xml");
        assertTrue(m.contains("FOREGROUND_SERVICE_CONNECTED_DEVICE"));
        assertTrue(m.contains("RemoteInstantService"));
        assertTrue(m.contains("foregroundServiceType=\"connectedDevice\""));
        String svc = read("src/main/java/neel/nex/player/RemoteInstantService.java");
        assertTrue(svc.contains("FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE"));
        assertTrue(svc.contains("RemoteNotifyChunk.NOTIF_ID"));
        assertTrue(svc.contains("buildForService"));
        assertFalse(svc.contains(".wake("));
        assertFalse(svc.contains("sendKey"));
    }
    @Test public void leaveKeepsSessionOnlyWhenOptedIn() throws Exception {
        String grace = read("src/main/java/neel/nex/player/RemoteGraceChunk.java");
        assertTrue(grace.contains("if (armed && instantEnabled(ctx))"));
        assertTrue(grace.contains("controller.disconnect()"));
        String notify = read("src/main/java/neel/nex/player/RemoteNotifyChunk.java");
        assertTrue(notify.contains("ACTION_STOP_INSTANT"));
        assertTrue(notify.contains("sendPowerToggleExact(seq)"));
    }
}
