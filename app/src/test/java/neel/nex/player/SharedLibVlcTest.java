package neel.nex.player;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/** Shared LibVLC prewarm guards: version-stamped font cache
 *  (TV 7.0.2 fix) and prewarm must not freeze creation-time
 *  prefs before the first real caller. */
public class SharedLibVlcTest {
    @Test public void optionsKeyTracksCreationPrefs() {
        String base = SharedLibVlc.optionsKey(
                1500, "medium", false, false, "");
        assertEquals(base, SharedLibVlc.optionsKey(
                1500, "medium", false, false, null));
        assertNotEquals(base, SharedLibVlc.optionsKey(
                1500, "medium", false, true, ""));
        assertNotEquals(base, SharedLibVlc.optionsKey(
                3000, "medium", false, false, ""));
        assertNotEquals(base, SharedLibVlc.optionsKey(
                1500, "large", false, false, ""));
        assertNotEquals(base, SharedLibVlc.optionsKey(
                1500, "medium", true, false, ""));
        assertNotEquals(base, SharedLibVlc.optionsKey(
                1500, "medium", false, false, "--foo"));
    }

    @Test public void stampMustMatchThisVersion() {
        assertTrue(SharedLibVlc.stampMatches("7.0.0/110", "7.0.0/110"));
        assertTrue(SharedLibVlc.stampMatches(" 7.0.0/110\n", "7.0.0/110"));
        assertFalse(SharedLibVlc.stampMatches("6.0.4/109", "7.0.0/110"));
        assertFalse(SharedLibVlc.stampMatches(null, "7.0.0/110"));
        assertFalse(SharedLibVlc.stampMatches("", "7.0.0/110"));
        // An unreadable version never counts as current.
        assertFalse(SharedLibVlc.stampMatches("unknown", "unknown"));
    }

    @Test public void stampOnlyOnEndedClipAndChangedCache() {
        assertTrue(SharedLibVlc.shouldStamp(true, "", "3|100|5"));
        assertTrue(SharedLibVlc.shouldStamp(true, "3|100|5", "4|200|9"));
        // Failed clip, unchanged stale cache, or no cache after:
        // never stamped, so the next launch retries.
        assertFalse(SharedLibVlc.shouldStamp(false, "", "3|100|5"));
        assertFalse(SharedLibVlc.shouldStamp(true, "3|100|5", "3|100|5"));
        assertFalse(SharedLibVlc.shouldStamp(true, "", ""));
        assertFalse(SharedLibVlc.shouldStamp(true, "", null));
    }

    @Test public void prewarmStampAndFreezeGuardWiring() throws Exception {
        String src = read("SharedLibVlc.java");
        // Skip the clip only when cache AND this version's
        // stamp are present; stamp only a cache that exists
        // after the clip (a failed clip retries next launch);
        // an unknown version is never stamped.
        assertTrue(src.contains("boolean cache = fontCachePresent(app);"));
        assertTrue(src.contains("boolean stamped = fontStampCurrent(app);"));
        assertTrue(src.contains("if (cache && stamped) return;"));
        assertTrue(src.contains("\"font-prewarm-stamp\""));
        assertTrue(src.contains("shouldStamp(clipEnded, cacheBefore,"));
        assertTrue(src.contains("boolean clipEnded = playTinyClip(app, lib);"));
        assertTrue(src.contains(
                "\"unknown\".equals(appVersion(app))"));
        // Prewarm stays at background priority (deliberate:
        // it must not compete with startup); its
        // timing/cache/stamp state is logged.
        assertTrue(src.contains("THREAD_PRIORITY_BACKGROUND"));
        assertTrue(src.contains("vlc prewarm get "));
        // Once handed out, frozen options are detected and
        // logged once per changed set — never recreated under
        // live browse/DLNA/cast objects.
        assertTrue(src.contains("staleLoggedKey"));
        assertTrue(src.contains("shared libvlc options stale"));
        // Prewarm must not hand the instance out; recreation
        // for changed prefs only before first real use and
        // never while the prewarm clip is playing.
        assertTrue(src.contains("!handedOut && !prewarmActive"));
        assertTrue(src.contains("prewarmActive = true;"));
        assertTrue(src.contains("prewarmActive = false;"));
    }

    private static String read(String name) throws Exception {
        File f = new File("app/src/main/java/neel/nex/player/" + name);
        if (!f.isFile()) f = new File("src/main/java/neel/nex/player/" + name);
        return new String(Files.readAllBytes(f.toPath()),
                StandardCharsets.UTF_8);
    }
}
