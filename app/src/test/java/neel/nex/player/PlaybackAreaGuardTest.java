package neel.nex.player;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

import org.junit.Test;

/** Playback/SMB/DLNA/Cast/USB bug-hunt fixes: pure rules plus
 *  source guards for the lifecycle wiring that needs a device. */
public class PlaybackAreaGuardTest {
    static String src(String name) throws Exception {
        String base = "app/src/main/java/neel/nex/player/";
        File f = new File(base + name);
        if (!f.exists()) f = new File("src/main/java/neel/nex/player/" + name);
        return new String(Files.readAllBytes(f.toPath()),
                StandardCharsets.UTF_8).replace("\r\n", "\n");
    }

    static String manifest() throws Exception {
        File f = new File("app/src/main/AndroidManifest.xml");
        if (!f.exists()) f = new File("src/main/AndroidManifest.xml");
        return new String(Files.readAllBytes(f.toPath()),
                StandardCharsets.UTF_8);
    }

    @Test public void bengaliIsNotEnglish() {
        assertFalse(PlayerTrackMatchChunk.nameMatchesLang("Bengali", "en"));
        assertFalse(PlayerTrackMatchChunk.nameMatchesLang("Track 1 - [Bengali]", "en"));
        assertTrue(PlayerTrackMatchChunk.nameMatchesLang("English", "en"));
        assertTrue(PlayerTrackMatchChunk.nameMatchesLang("[eng]", "en"));
        assertTrue(PlayerTrackMatchChunk.nameMatchesLang("Track 2 - English", "en"));
        assertTrue(PlayerTrackMatchChunk.nameMatchesLang("Bengali", "bn"));
        assertFalse(PlayerTrackMatchChunk.nameMatchesLang("English", "bn"));
        // Unknown code never falls back to English needles.
        assertFalse(PlayerTrackMatchChunk.nameMatchesLang("English", "xx"));
    }

    @Test public void favouriteIdentityFoldsSmbSpelling() {
        assertEquals(Prefs.favoriteKeyForUri("smb://NAS/TV/"),
                Prefs.favoriteKeyForUri("smb://nas:445/tv/"));
        assertFalse(Prefs.favoriteKeyForUri("/storage/Movies")
                .equals(Prefs.favoriteKeyForUri("/storage/movies")));
    }

    @Test public void scanPruneNeedsProvenSlash24() {
        assertTrue(SmbClient.scanComplete("a|gw|1", "a|gw|1", true, true));
        assertFalse(SmbClient.scanComplete("a|gw|1", "a|gw|1", true, false));
        assertFalse(SmbClient.scanComplete("a|gw|1", "a|gw|2", true, true));
        assertTrue(SmbClient.isSlash24Netmask(0x00FFFFFF));
        assertTrue(SmbClient.isSlash24Netmask(0xFFFFFF00));
        assertFalse(SmbClient.isSlash24Netmask(0x0000FFFF)); // /16 LE
        assertFalse(SmbClient.isSlash24Netmask(0));
    }

    @Test public void castResolveTimeoutScalesOnlyForLocalCopy() {
        assertEquals(120_000L, CastVlcEngine.resolveTimeoutMs("smb", 4_000_000_000L));
        assertEquals(120_000L, CastVlcEngine.resolveTimeoutMs("http", 4_000_000_000L));
        assertTrue(CastVlcEngine.resolveTimeoutMs("content", 4_000_000_000L) > 120_000L);
        assertEquals(600_000L, CastVlcEngine.resolveTimeoutMs("content", 100_000_000_000L));
        assertEquals(120_000L, CastVlcEngine.resolveTimeoutMs("content", 0));
    }

    @Test public void castErrorDoesNotInvalidateLoadToken() {
        // 7.5.2: ERROR decoupled from load invalidation —
        // only select/load/stop/watchdog bump the token.
        CastStateMachine m = new CastStateMachine();
        assertTrue(m.transition(CastStateMachine.Event.START_DISCOVERY));
        assertTrue(m.transition(CastStateMachine.Event.DEVICE_SELECTED));
        assertTrue(m.transition(CastStateMachine.Event.LOAD));
        int token = m.loadToken();
        assertTrue(m.transition(CastStateMachine.Event.ERROR));
        assertEquals(token, m.loadToken());
    }

    @Test public void externalSubtitleCaseInsensitive() {
        assertTrue(PlaybackClickChunk.startsWithIgnoreCase("movie.en.SRT", "Movie"));
        assertTrue(PlaybackClickChunk.isSubtitle("Movie.EN.SRT"));
        assertFalse(PlaybackClickChunk.isSubtitle(null));
        assertFalse(PlaybackClickChunk.startsWithIgnoreCase("Other.srt", "Movie"));
    }

    @Test public void usbGetDirectoryGuardedApi30() throws Exception {
        String s = src("UsbStorageMonitor.java");
        assertTrue(s.contains("SDK_INT >= Build.VERSION_CODES.R"));
        assertTrue(s.contains("MEDIA_MOUNTED_READ_ONLY"));
    }

    @Test public void guestSaveServerIsNoOp() throws Exception {
        String s = src("PrefsServersChunk.java");
        int i = s.indexOf("saveServerLocked");
        assertTrue(s.substring(i, i + 900).contains("user == null || user.isEmpty()"));
    }

    @Test public void caseRenameProvesDistinctBeforeOverwrite() throws Exception {
        String s = src("FileOps.java");
        // Local and SMB both re-check destination after moving
        // the source aside, and refuse when it still exists.
        assertTrue(s.contains("if (dst.exists()) {\n                    tmp.renameTo(src);"));
        assertTrue(s.contains("distinct = dst.exists();"));
    }

    @Test public void partialListingNeverSilentSuccess() throws Exception {
        assertTrue(src("VlcSmbBrowseChunk.java")
                .contains("if (!finished) lastTruncated = true;"));
        assertTrue(src("LanMedia.java").contains("if (!finished) return null;"));
    }

    @Test public void historyFlushReloadsAndZeroSaveIgnored() throws Exception {
        String s = src("HistoryStore.java");
        int i = s.indexOf("public void flush()");
        String flush = s.substring(i, s.indexOf("private void save", i));
        assertTrue(flush.indexOf("load();") < flush.indexOf("commitHistoryJson"));
        assertTrue(s.contains("positionMs <= 0) return;"));
    }

    @Test public void videoAudioFocusAndBufferingWatchdogWired() throws Exception {
        String focus = src("PlayerAudioFocus.java");
        assertTrue(focus.contains("AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK"));
        assertTrue(focus.contains("ACTION_AUDIO_BECOMING_NOISY"));
        assertTrue(src("PlayerStartChunk.java").contains("requestVideoAudioFocus();"));
        assertTrue(src("PlayerStartChunk.java").contains("armBufferingWatchdog();"));
        assertTrue(src("PlayerLifecycleChunk.java").contains("abandonVideoAudioFocus();"));
    }

    @Test public void dlnaMulticastLockAndStartChecked() throws Exception {
        String s = src("LanMedia.java");
        assertTrue(s.contains("createMulticastLock(\"nexplayer-dlna\")"));
        assertTrue(s.contains("if (!discoverer.start())"));
        assertTrue(s.contains("releaseMulticastLock();"));
    }

    @Test public void castWatchdogAndDiscoveryGeneration() throws Exception {
        String s = src("CastVlcEngine.java");
        assertTrue(s.contains("startLoadTimeout(loadToken, true);"));
        assertTrue(s.contains("discoveryGeneration"));
        assertTrue(s.contains("resolve-timeout"));
    }

    @Test public void aspectSpeedRecreation() throws Exception {
        String m = manifest();
        assertTrue(m.contains("density|fontScale|uiMode|locale|layoutDirection"));
        String a = src("PlayerActivity.java");
        assertTrue(a.contains("onSaveInstanceState"));
        assertTrue(a.contains("nex_aspect_index"));
        assertTrue(a.contains("nex_playback_rate"));
        // Rate re-applied on engine rebuild.
        assertTrue(src("PlayerStartChunk.java").contains("player.setRate(playbackRate)"));
    }
}
