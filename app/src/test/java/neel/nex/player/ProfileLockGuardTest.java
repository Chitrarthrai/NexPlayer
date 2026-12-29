package neel.nex.player;

import static org.junit.Assert.*;

import org.junit.Test;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

import neel.nex.player.modules.host.ModuleHost;

/** Every way around a running profile, pinned where it is closed. */
public class ProfileLockGuardTest {
    private static String src(String name) throws Exception {
        File f = new File("src/main/java/neel/nex/player/" + name + ".java");
        if (!f.exists()) f = new File("app/" + f.getPath());
        return new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8).replace("\r\n", "\n");
    }

    private static void has(String file, String text) throws Exception {
        assertTrue(file + ": " + text, src(file).contains(text));
    }

    @Test public void everyDoorIsClosed() throws Exception {
        has("NexPlayerApp", "ProfileLock.init(this)");
        has("ThemedActivity", "ProfileLock.blocks(this)");
        has("OpenWithActivity", "if (ProfileLock.on())");
        has("PlayerActivity", "ProfileLock.allowsPlayer(playUri, vaultPlayback)");
        has("ItemSource", "all = ProfileLock.filter(all)");
        has("VideoIndex", "return ProfileLock.filter(out)");
        has("HomeOpenChunk", "ProfileLock.showsFolder(uri)");
        has("SelectionManager", "if (ProfileLock.on()) return false;");
        has("BottomNav", "if (tab == MODULES || tab == SETTINGS || tab == REMOTE) return false;");
        for (String f : new String[]{"HistoryStore", "TrackPrefs", "FolderAudioPrefs", "FolderSubtitlePrefs"})
            has(f, "if (ProfileLock.on()) return true;");
    }

    /** Filtering before the modules would let one add rows back. */
    @Test public void profileFilterRunsAfterModules() throws Exception {
        String s = src("ItemSource");
        assertTrue(s.indexOf("all = applyModules(all)") < s.indexOf("all = ProfileLock.filter(all)"));
    }

    /** The owner's position is saved before recording is switched off. */
    @Test public void playbackStopsBeforeTheSwitch() throws Exception {
        String s = src("ProfileLock");
        assertTrue(s.indexOf("        stopPlayback();\n        active = r;") > 0);
    }

    /** The tile, notification keys and kept session of the TV Remote. */
    @Test public void remoteStopsWithAProfile() throws Exception {
        has("BottomNav", "return !ProfileLock.on() && new Prefs(ctx).remoteTabShown();");
        has("RemoteTileService", "!BottomNav.remoteTabShown(this)");
        has("RemoteGraceChunk", "if (!BottomNav.remoteTabShown(ctx)) return false;");
        has("ProfileLock", "        active = r;\n        stopRemote(a);");
    }

    /** What a guest plays, casts or fails to open leaves the owner's data alone. */
    @Test public void profilesLeaveNoTrace() throws Exception {
        String lock = src("ProfileLock");
        String end = lock.substring(lock.indexOf("static void end(Activity a)"));
        assertTrue(end.indexOf("stopPlayback();") > 0);
        assertTrue(end.indexOf("stopPlayback();") < end.indexOf("active = null;"));
        has("CastPlaybackService", "if (ProfileLock.on()) historyKey = \"\";");
        has("BrowserSignInChunk", "&& !ProfileLock.on()) {");
        has("SmbSharesChunk", "!shares.isEmpty() && !ProfileLock.on()");
        has("SmbScanChunk", "if (ProfileLock.on()) return; // 7.6");
        has("SecUtil", "if (ProfileLock.on()) return; // 7.6");
    }

    @Test public void deletingARefusedPrivacyModuleWipesIt() throws Exception {
        has("ModuleLoader", "name.equals(ProfileLock.MODULE_ID + \".nx\")) ProfileLock.wipe(c);");
        File m = new File("tools/pack-privacy-nx.sh");
        if (!m.exists()) m = new File("../" + m.getPath());
        assertTrue(new String(Files.readAllBytes(m.toPath()), StandardCharsets.UTF_8)
                .contains(ProfileLock.MODULE_ID));
    }

    @Test public void unofficialModulesGetNothing() {
        HostBridge b = new HostBridge("x", java.util.Arrays.asList("profile-lock"), false);
        android.content.Context c = null;
        assertTrue(b.profiles(c).isEmpty());
        assertNotNull(b.saveProfile(c, new ModuleHost.Profile("a", "A", null, null, false)));
        assertFalse(b.deleteProfile(c, "a"));
        assertFalse(b.hasProfilePin(c));
        assertNotNull(b.startProfile(null, "a"));
        try { assertTrue(src("HostBridge").contains(
                "return official && permissions.contains(ProfileLock.PERMISSION);")); }
        catch (Exception e) { throw new AssertionError(e); }
    }

    /** A saved PIN would be offered to whoever holds the phone. */
    @Test public void pinStaysOutOfPasswordManagers() throws Exception {
        has("ProfileUi", "getAutofillType() { return View.AUTOFILL_TYPE_NONE; }");
    }
}
