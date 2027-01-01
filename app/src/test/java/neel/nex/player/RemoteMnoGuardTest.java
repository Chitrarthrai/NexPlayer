package neel.nex.player;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.junit.Test;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/** Guard M/N/O (7.7.2 solo). */
public class RemoteMnoGuardTest {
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

    @Test public void mModeIdentity() throws Exception {
        assertEquals(".LauncherNexRemote",
                AppIcons.desiredComponent(true, AppIcons.AURORA_DARK));
        assertEquals(".LauncherAuroraDark",
                AppIcons.desiredComponent(false, AppIcons.AURORA_DARK));
        assertEquals(".LauncherDefault",
                AppIcons.desiredComponent(false, "bogus"));
        String manifest = read("src/main/AndroidManifest.xml");
        assertTrue(manifest.contains(".LauncherNexRemote"));
        assertTrue(manifest.contains("@string/app_name_nexremote"));
        assertTrue(manifest.contains("@mipmap/ic_launcher_nexremote"));
        assertTrue(read("src/main/res/values/strings.xml")
                .contains(">NexRemote<"));
        assertTrue(read("src/main/java/neel/nex/player/RemoteMode.java")
                .contains("AppIcons.setAlias(a, AppIcons.current(a))"));
        assertTrue(read("src/main/java/neel/nex/player/PermissionsActivity.java")
                .contains("AppIcons.setAlias(this, AppIcons.current(this))"));
        // Picker choices unchanged: NexRemote is not a 6th choice.
        assertEquals(5, AppIcons.VALUES.length);
    }

    @Test public void nNotificationShape() throws Exception {
        assertEquals("Neel's TV.",
                RemoteNotifyChunk.displayName("Neel's TV"));
        assertEquals("Neel's TV.",
                RemoteNotifyChunk.displayName("Neel's TV."));
        String n = read("src/main/java/neel/nex/player/RemoteNotifyChunk.java");
        assertFalse(n.contains("remote_grace_notif_title"));
        assertFalse(n.contains("tap to"));
        assertTrue(n.contains("EMOJI_PLAY"));
        String play = read(
                "src/main/res/drawable/ic_remote_notif_play.xml");
        assertFalse(play.contains("M16.5"));
    }

    @Test public void oAndroid11Fallback() throws Exception {
        assertTrue(RemoteNotifyChunk.useMediaStyle(30));
        assertTrue(RemoteNotifyChunk.useMediaStyle(32));
        assertFalse(RemoteNotifyChunk.useMediaStyle(33)); // V PNG legacy
        String n = read("src/main/java/neel/nex/player/RemoteNotifyChunk.java");
        assertTrue(n.contains("remote_session_bw")); // BW escape
        assertTrue(n.contains("getImportance()"));
        assertTrue(n.contains("EMOJI_POWER"));
        assertTrue(n.contains("NexLog.survived(\"remote notification"));
        // Pad-close cancel kept as-is (Neel).
        assertTrue(read("src/main/java/neel/nex/player/RemoteGraceChunk.java")
                .contains("RemoteNotifyChunk.cancel(ctx)"));
    }
}
