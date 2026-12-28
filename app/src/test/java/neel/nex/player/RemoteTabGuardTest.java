package neel.nex.player;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.junit.Test;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/** Guard: TV Remote tab mirrors the Modules tab toggle.
 *  Default off, Settings switch glides the cell in/out by the
 *  same per-tab weight animation (siblings re-position), a
 *  hidden Remote tab can never be opened or stranded on, the
 *  tab sits second (Home -> Remote -> Videos -> Network ->
 *  Modules -> Settings), and turning the toggle off resets
 *  paired TVs + identity. */
public class RemoteTabGuardTest {

    private static String read(String rel) throws Exception {
        String[] candidates = {rel, "app/" + rel, "../app/" + rel};
        for (String c : candidates) {
            File f = new File(c);
            if (f.isFile()) return new String(Files.readAllBytes(f.toPath()),
                    StandardCharsets.UTF_8);
        }
        fail("cannot locate " + rel);
        return "";
    }

    @Test public void defaultOffAndSettingsRow() throws Exception {
        String prefs = read("src/main/java/neel/nex/player/Prefs.java");
        assertTrue(prefs.contains("remoteTabShown()"));
        assertTrue(prefs.contains("KEY_REMOTE_TAB, false"));
        String settings = read(
                "src/main/java/neel/nex/player/SettingsActivity.java");
        assertTrue(settings.contains("R.id.rowRemoteTab"));
        assertTrue(settings.contains("BottomNav.setRemoteTabShown"));
        String layout = read("src/main/res/layout/activity_settings.xml");
        assertTrue(layout.indexOf("rowModulesTab")
                < layout.indexOf("rowRemoteTab"));
    }

    @Test public void glideAndHiddenGuards() throws Exception {
        String nav = read("src/main/java/neel/nex/player/BottomNav.java");
        assertTrue(nav.contains("HOME = 0, REMOTE = 1, VIDEOS = 2, NETWORK = 3, MODULES = 4, SETTINGS = 5"));
        assertTrue(nav.contains("applyTabWeight(jelly, REMOTE, remoteShown)"));
        assertTrue(nav.contains("animateTabToggle(a, REMOTE, shown)"));
        assertTrue(nav.contains("to == REMOTE && !remoteTabShown(a)"));
        assertTrue(nav.contains("active == REMOTE && !remoteShown"));
        assertTrue(nav.contains("new RemoteActivity.class")
                || nav.contains("RemoteActivity.class"));
        String bar = read("src/main/res/layout/view_bottom_nav.xml");
        assertTrue(bar.indexOf("navHome") < bar.indexOf("navRemote"));
        assertTrue(bar.indexOf("navRemote") < bar.indexOf("navVideos"));
        assertTrue(bar.indexOf("navVideos") < bar.indexOf("navNetwork"));
        assertTrue(bar.indexOf("navNetwork") < bar.indexOf("navModules"));
        assertTrue(bar.indexOf("navModules") < bar.indexOf("navSettings"));
        // Approved capsule icon, slightly bigger than 24dp glyphs.
        assertTrue(bar.contains("navRemoteIcon\" android:layout_width=\"26dp\""));
        assertTrue(bar.contains("@drawable/ic_remote"));
    }

    @Test public void pageShellNoFakeControls() throws Exception {
        String manifest = read("src/main/AndroidManifest.xml");
        assertTrue(manifest.contains(".RemoteActivity"));
        String page = read(
                "src/main/java/neel/nex/player/RemoteActivity.java");
        assertTrue(page.contains("BottomNav.attach(this, BottomNav.REMOTE)"));
        String layout = read("src/main/res/layout/activity_remote.xml");
        assertTrue(layout.contains("@layout/view_bottom_nav"));
        // Real controls exist and route through the controller:
        // the pad chunk never touches protocol chunks directly.
        String pad = read(
                "src/main/java/neel/nex/player/RemotePadChunk.java");
        assertTrue(pad.contains("controller().sendKey"));
        assertFalse(pad.contains("RemoteSessionChunk"));
        assertFalse(pad.contains("RemotePairingChunk"));
    }

    @Test public void toggleOffWipesStoreAndIdentity() throws Exception {
        String nav = read("src/main/java/neel/nex/player/BottomNav.java");
        int off = nav.indexOf("setRemoteTabShown");
        String body = nav.substring(off, nav.indexOf("animateTabToggle", off));
        assertTrue(body.contains("RemoteUiChunk.shutdownActive()"));
        assertTrue(body.contains("RemoteStoreChunk.wipeAll(a)"));
        String store = read(
                "src/main/java/neel/nex/player/RemoteStoreChunk.java");
        assertTrue(store.contains("RemoteIdentityChunk.wipeAll(ctx)"));
        assertTrue(store.contains("SecretStore.seal"));
        assertTrue(store.contains("SecretStore.isSealed"));
    }
}
