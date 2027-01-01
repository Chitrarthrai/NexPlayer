package neel.nex.player;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.junit.Test;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/** Guard: F Remote Mode. Setup offers it with no storage
 *  permission, the app is then Remote + Settings only, the
 *  minimal Settings keeps theme / remote options / logs /
 *  About / switch-to-Regular (warning first), the mode is
 *  persisted and switches by clean restart, nothing is wiped
 *  in either direction (paired TVs carry, Cast/module data
 *  hidden not deleted), the Regular TV Remote toggle ends up
 *  on exactly when a paired TV exists, and the grace
 *  notification + QS tile keep working in both modes. */
public class RemoteModeGuardTest {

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

    private static String java(String name) throws Exception {
        return read("src/main/java/neel/nex/player/" + name);
    }

    @Test public void pureModeRules() {
        assertEquals(RemoteMode.REGULAR, RemoteMode.normalize(null));
        assertEquals(RemoteMode.REGULAR, RemoteMode.normalize(""));
        assertEquals(RemoteMode.REGULAR, RemoteMode.normalize("bogus"));
        assertEquals(RemoteMode.REGULAR, RemoteMode.normalize(RemoteMode.REGULAR));
        assertEquals(RemoteMode.REMOTE, RemoteMode.normalize(RemoteMode.REMOTE));
        // Regular toggle after switching back: on iff a TV is paired.
        assertTrue(RemoteMode.regularRemoteToggle(true));
        assertFalse(RemoteMode.regularRemoteToggle(false));
        // Remote Mode pill: Remote + Settings only.
        assertTrue(RemoteMode.tabVisibleInRemoteMode(BottomNav.REMOTE));
        assertTrue(RemoteMode.tabVisibleInRemoteMode(BottomNav.SETTINGS));
        assertFalse(RemoteMode.tabVisibleInRemoteMode(BottomNav.HOME));
        assertFalse(RemoteMode.tabVisibleInRemoteMode(BottomNav.VIDEOS));
        assertFalse(RemoteMode.tabVisibleInRemoteMode(BottomNav.NETWORK));
        assertFalse(RemoteMode.tabVisibleInRemoteMode(BottomNav.MODULES));
    }

    @Test public void setupChoiceNoStoragePermission() throws Exception {
        String layout = read("src/main/res/layout/activity_permissions.xml");
        assertTrue(layout.contains("@+id/cardRemote"));
        String perm = java("PermissionsActivity.java");
        assertTrue(perm.contains("R.id.cardRemote"));
        assertTrue(perm.contains("R.id.optRemote"));
        assertTrue(perm.contains("R.string.perm_remote_mode"));
        int branch = perm.indexOf("checked == R.id.optRemote");
        assertTrue(branch >= 0);
        String body = perm.substring(branch,
                perm.indexOf("checked == R.id.optSmb", branch));
        assertTrue(body.contains("finishSetupRemoteMode()"));
        assertTrue(body.contains("RemoteMode.restart(this)"));
        // No storage (or any) permission is requested on this path.
        assertFalse(body.contains("requestPermissions"));
        assertFalse(body.contains("MANAGE_APP_ALL_FILES"));
        assertFalse(body.contains("READ_MEDIA"));
        // Mode + Remote on + first-run-done commit together.
        String prefs = java("PrefsSettingsChunk.java");
        int fin = prefs.indexOf("finishSetupRemoteMode");
        String finBody = prefs.substring(fin, prefs.indexOf("\n    }", fin));
        assertTrue(finBody.contains("KEY_APP_MODE"));
        assertTrue(finBody.contains("KEY_REMOTE_TAB, true"));
        assertTrue(finBody.contains("KEY_FIRST_RUN, true"));
        assertTrue(finBody.contains(".commit()"));
    }

    @Test public void persistedModeCleanRestartNoWipe() throws Exception {
        String keys = java("PrefsKeysChunk.java");
        assertTrue(keys.contains("KEY_APP_MODE = \"app_mode\""));
        String prefs = java("PrefsSettingsChunk.java");
        assertTrue(prefs.contains("RemoteMode.normalize(safeString(sp, KEY_APP_MODE"));
        int set = prefs.indexOf("setAppModeAndRemoteTab");
        String setBody = prefs.substring(set, prefs.indexOf("\n    }", set));
        assertTrue(setBody.contains("KEY_APP_MODE"));
        assertTrue(setBody.contains("KEY_REMOTE_TAB"));
        assertTrue(setBody.contains(".commit()"));

        String mode = java("RemoteMode.java");
        // Clean restart: the AppIcons restart-task pattern.
        assertTrue(mode.contains("Intent.makeRestartActivityTask"));
        assertTrue(mode.contains("finishAffinity()"));
        assertTrue(mode.contains("Runtime.getRuntime().exit(0)"));
        // Warning before either switch; cancel changes nothing.
        assertTrue(mode.contains("remote_mode_to_regular_title"));
        assertTrue(mode.contains("remote_mode_to_remote_title"));
        assertTrue(mode.contains("setNegativeButton(android.R.string.cancel, null)"));
        // Toggle rule + paired TVs only read, never written.
        assertTrue(mode.contains("regularRemoteToggle(hasTv)"));
        assertTrue(mode.contains("RemoteStoreChunk.list(a)"));
        // No wipe in either direction, ever.
        assertFalse(mode.contains("wipeAll"));
        assertFalse(mode.contains("DataWipe"));
        assertFalse(mode.contains(".clear()"));
        assertFalse(mode.contains("setRemoteTabShown"));
    }

    @Test public void routingAndTwoTabNav() throws Exception {
        String main = java("MainActivity.java");
        assertTrue(main.contains("prefs.remoteMode()"));
        assertTrue(main.contains("RemoteActivity.class"));
        assertTrue(main.contains("HomeActivity.class"));
        assertTrue(main.contains("WelcomeActivity.class"));
        // Modules never wake in Remote Mode.
        assertTrue(main.contains("if (!prefs.remoteMode()) ModuleAppEvents.appStarted(this)"));

        String nav = java("BottomNav.java");
        assertTrue(nav.contains("RemoteMode.tabVisibleInRemoteMode(tab)"));
        assertTrue(nav.contains("if (new Prefs(ctx).remoteMode()) return !ProfileLock.on();"));
        // Home cell gone in Remote Mode, exact from first frame.
        assertTrue(nav.contains("jelly.setTabWeight(HOME, homeShown ? 1f : 0f)"));
        assertTrue(nav.contains("jelly.setTabSelectable(HOME, homeShown)"));
        // Remote list is the retained root tab in Remote Mode.
        assertTrue(nav.contains("int root = RemoteMode.isRemote(a) ? REMOTE : HOME"));
        // Stranded pages land on the mode's root, not a hidden tab.
        assertTrue(nav.contains("go(a, active, fallback)"));
    }

    @Test public void minimalSettingsBothDirections() throws Exception {
        String remote = read("src/main/res/layout/activity_settings_remote.xml");
        for (String id : new String[]{"rowSwitchRegular", "themeWhite",
                "themeDark", "themeDimm", "themeSystem", "rowRemotePaired",
                "rowRemoteWake", "rowRemoteKeepReady", "rowRemoteTile",
                "rowVerboseRemote", "rowAboutRemote"}) {
            assertTrue(id, remote.contains("@+id/" + id));
        }
        assertTrue(remote.contains("@layout/view_bottom_nav"));
        // No regular clutter: storage/SMB/player/library/modules/Cast.
        for (String id : new String[]{"rowHw", "rowLang", "rowSmb1",
                "rowSetup", "rowAdvanced", "rowModulesTab", "rowVideosTab",
                "rowRemoteTab", "rowIcons", "rowHistory", "btnCast"}) {
            assertFalse(id, remote.contains("@+id/" + id));
        }
        String regular = read("src/main/res/layout/activity_settings.xml");
        assertTrue(regular.contains("@+id/rowRemoteMode"));

        String settings = java("SettingsActivity.java")
                + java("SettingsRemoteChunk.java");
        assertTrue(settings.contains("R.layout.activity_settings_remote"));
        assertTrue(settings.contains("RemoteMode.confirmSwitch(SettingsRemoteChunk.this, false)"));
        assertTrue(settings.contains("RemoteMode.confirmSwitch(SettingsActivity.this, true)"));
        // Remote options are real behaviours, not fake toggles.
        assertTrue(settings.contains("requestAddTileService"));
        assertTrue(settings.contains("RemoteTileService.class"));
        assertTrue(settings.contains("POST_NOTIFICATIONS"));
        assertTrue(settings.contains("AboutActivity.class"));
        assertTrue(settings.contains("prefs.setVerboseLogs(on)"));
    }

    @Test public void hiddenNotDeletedGates() throws Exception {
        String mode = java("RemoteMode.java");
        assertTrue(mode.contains("a instanceof RemoteActivity"));
        assertTrue(mode.contains("a instanceof SettingsActivity"));
        assertTrue(mode.contains("a instanceof AboutActivity"));
        assertTrue(java("ThemedActivity.java").contains("RemoteMode.blocks(this)"));
        assertTrue(java("OpenWithActivity.java").contains("RemoteMode.isRemote(this)"));
        assertTrue(java("PlayerActivity.java").contains("RemoteMode.isRemote(this)"));
        assertTrue(java("CastDisplaysActivity.java").contains("RemoteMode.isRemote(this)"));
        // About never opens the hidden Updates module in Remote Mode.
        assertTrue(java("AboutActivity.java").contains("!RemoteMode.isRemote(this)"));
        // No libVLC warm-up for a TV remote.
        assertTrue(java("NexPlayerApp.java")
                .contains("if (!prefs.remoteMode()) SharedLibVlc.prewarmAsync(this)"));
    }

    @Test public void notificationAndTileBothModes() throws Exception {
        // All three gate on the one mode-aware check, so the
        // grace notification and QS tile work in both modes.
        assertTrue(java("RemoteTileService.java")
                .contains("BottomNav.remoteTabShown(this)"));
        assertTrue(java("RemoteBootReceiver.java")
                .contains("BottomNav.remoteTabShown(context)"));
        // G: grace FGS deleted; plain notification receiver gates instead.
        assertTrue(java("RemoteNotifyChunk.java")
                .contains("BottomNav.remoteTabShown"));
        assertTrue(java("RemoteActivity.java")
                .contains("BottomNav.remoteTabShown(this)"));
    }
}
