package neel.nex.player;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.junit.Test;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/** Guard R/Q/S/T/U/V (7.7.7): custom centred icons every
 *  Android (<=12 simple PNG, emoji fallback), Q toggle,
 *  S full-width expanded cells + 20% thicker icons. */
public class RemotePqGuardTest {

    private static String read(String rel) throws Exception {
        for (String c : new String[]{rel, "app/" + rel, "../app/" + rel}) {
            File f = new File(c);
            if (f.isFile()) return new String(
                    Files.readAllBytes(f.toPath()),
                    StandardCharsets.UTF_8);
        }
        fail("cannot locate " + rel);
        return "";
    }

    @Test public void rHybridSplitAndEmojiOrder() throws Exception {
        assertEquals("\u26a1", RemoteNotifyChunk.EMOJI_POWER);
        assertEquals("\u25b6\ufe0f", RemoteNotifyChunk.EMOJI_PLAY);
        assertEquals("\ud83d\udd07", RemoteNotifyChunk.EMOJI_MUTE);
        assertTrue(RemoteNotifyChunk.useMediaStyle(30));
        assertTrue(RemoteNotifyChunk.useMediaStyle(32));
        assertFalse(RemoteNotifyChunk.useMediaStyle(33));
        assertFalse(RemoteNotifyChunk.useMediaStyle(35));
        String n = read("src/main/java/neel/nex/player/RemoteNotifyChunk.java");
        int power = n.indexOf("EMOJI_POWER,");
        int play = n.indexOf("EMOJI_PLAY,");
        int mute = n.indexOf("EMOJI_MUTE,");
        assertTrue(power >= 0 && power < play && play < mute);
        assertTrue(n.contains("setCustomContentView"));
        assertTrue(n.contains("setCustomBigContentView"));
        assertTrue(n.contains("emoji-fallback"));
        assertFalse(n.contains("app_icon_preview_nexremote"));
        assertTrue(n.contains("displayName(label)"));
        String compact = read(
                "src/main/res/layout/remote_notification_compact.xml");
        // Chevron reserve: Mute never clipped (7.7.2 bug).
        assertFalse(compact.contains("paddingEnd=\"56dp\"")); // CC full-width weighted cells
        String big = read(
                "src/main/res/layout/remote_notification_big.xml");
        assertTrue(big.indexOf("remoteNotifPower")
                < big.indexOf("remoteNotifPlayPause"));
        assertTrue(big.indexOf("remoteNotifPlayPause")
                < big.indexOf("remoteNotifMute"));
        // Equal centred cells, not right-heavy.
        assertEquals(3, big.split("layout_weight=\"1\"").length - 1);
        // 7.7.9 restored: decorated style inset compensation
        // -60dp + 34dp inner margins, 42dp buttons.
        assertTrue(big.contains("-60dp"));
        assertTrue(big.contains("34dp"));
        assertTrue(n.contains("DecoratedCustomViewStyle"));
        assertTrue(big.contains("layout_height=\"42dp\""));
        // T: mode row title=action, value=current mode.
        String modeStrings = read(
                "src/main/res/values/strings_remote_mode.xml");
        assertTrue(modeStrings.contains(
                "remote_mode_row\">Switch to Remote Mode"));
        assertTrue(modeStrings.contains(
                "remote_mode_row_value_regular\">Regular"));
        assertTrue(modeStrings.contains(
                "remote_mode_row_value_remote\">Remote"));
        assertTrue(modeStrings.contains(
                "remote_mode_switch_regular\">Switch to Regular mode"));
        // U: icons 15% thicker than 7.7.5 (1.72 -> 1.98).
        String thick = read(
                "src/main/res/drawable/ic_remote_notif_power.xml");
        assertTrue(thick.contains("strokeWidth=\"1.98\""));
        String muteIcon = read(
                "src/main/res/drawable/ic_remote_notif_mute.xml");
        assertTrue(muteIcon.contains("strokeWidth=\"1.98\""));
        assertTrue(muteIcon.contains("strokeWidth=\"1.81\""));
        String playIcon = read(
                "src/main/res/drawable/ic_remote_notif_play.xml");
        assertTrue(playIcon.contains("M7.0,4.2 L19.8,12 L7.0,19.8 Z"));
        // AA: <=12 MediaStyle; dead legacy layouts/PNGs removed.
        assertFalse(n.contains("remote_notification_big_legacy"));
        assertFalse(n.contains("remote_notification_compact_legacy"));
        assertFalse(n.contains("ic_remote_notif_power_png"));
        // V Apps flicker: generation bumped before cancel so a
        // cancelled animator cannot settle mid-reversal.
        // W: bars never hide at all (status part of the UI).
        String apps = read(
                "src/main/java/neel/nex/player/RemoteAppsChunk.java");
        int gen = apps.indexOf("animGen++;");
        int cancel = apps.indexOf("anim.cancel();");
        assertTrue(gen >= 0 && gen < cancel);
        assertFalse(apps.contains("setSystemBarsHidden"));
        // 7.8.4: flat solid backdrop, blur removed.
        assertFalse(apps.contains("captureSnapshot"));
        assertFalse(apps.contains("boxBlurPixels"));
        assertFalse(apps.contains("remoteAppsBlur"));
        assertTrue(apps.contains("remoteAppsBackdrop"));
        assertTrue(apps.contains("backdrop.setBackgroundColor(bg)"));
        // 7.7.9: body has no duplicate header/icon/NexRemote
        // line; app identity is NOT changed for this.
        for (String layout : new String[]{big, compact}) {
            assertFalse(layout.contains(
                    "app_icon_nexremote_rounded"));
            assertFalse(layout.contains(
                    "android:text=\"NexRemote\""));
        }
        // BQ: compact/lock form has no TV name text;
        // expanded view keeps the title.
        assertFalse(compact.contains("remoteNotifTitle"));
        assertTrue(big.contains("remoteNotifTitle"));
    }

    @Test public void qToggleBothModesSamePref() throws Exception {
        // CA/CB: Remote Notification toggle removed;
        // Instant Media Control one toggle both modes.
        String chunk = read("src/main/java/neel/nex/player/SettingsRemoteChunk.java");
        assertTrue(chunk.contains("wireInstantToggle(R.id.rowRemoteKeepReady)"));
        assertTrue(chunk.contains("setInstantMediaControl(on)"));
        assertFalse(chunk.contains("remoteNotifEnabled"));
        assertTrue(chunk.contains("ensureChannel(this, nm)"));
        String regular = read("src/main/java/neel/nex/player/SettingsActivity.java");
        assertTrue(regular.contains(
                "wireInstantToggle(R.id.rowRemoteKeepReadyRegular)"));
        String layout = read("src/main/res/layout/activity_settings.xml");
        assertTrue(layout.contains("rowRemoteKeepReadyRegular"));
        assertFalse(layout.contains("rowRemoteNotifRegular"));
        String notify = read("src/main/java/neel/nex/player/RemoteNotifyChunk.java");
        assertTrue(notify.contains("instantMediaControl()"));
        String prefs = read("src/main/java/neel/nex/player/Prefs.java");
        assertTrue(prefs.contains("KEY_REMOTE_KEEP_READY, false"));
        assertFalse(prefs.contains("remoteNotifEnabled"));
    }
}
