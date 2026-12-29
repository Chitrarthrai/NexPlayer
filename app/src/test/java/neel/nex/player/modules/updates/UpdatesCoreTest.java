package neel.nex.player.modules.updates;

import static org.junit.Assert.*;

import java.util.HashMap;
import java.util.Map;

import org.junit.Test;

public class UpdatesCoreTest {
    static final class MapStore implements UpdateState.Store {
        final Map<String, Object> m = new HashMap<>();
        @Override public String get(String k) { Object v = m.get(k); return v instanceof String ? (String) v : ""; }
        @Override public long getLong(String k) { Object v = m.get(k); return v instanceof Long ? (Long) v : 0L; }
        @Override public void put(String k, String v) { m.put(k, v); }
        @Override public void putLong(String k, long v) { m.put(k, v); }
        @Override public void remove(String... ks) { for (String k : ks) m.remove(k); }
        int putAllCalls;
        @Override public void putAll(Map<String, String> strings,
                Map<String, Long> longs) {
            putAllCalls++;
            m.putAll(strings);
            m.putAll(longs);
        }
    }

    private static UpdateCheck.Result result(boolean ok, String tag) {
        UpdateCheck.Result r = new UpdateCheck.Result();
        r.ok = ok;
        r.tag = tag;
        r.releaseUrl = "https://github.com/OverhaulxNeel/NexPlayer/releases/tag/" + tag;
        r.apkName = "NexPlayer-" + tag + ".apk";
        r.apkUrl = "https://github.com/OverhaulxNeel/NexPlayer/releases/download/v9/NexPlayer.apk";
        r.apkSize = 1234;
        return r;
    }

    // --- ported from the app's UpdateCheckerTest ---
    @Test public void newerVersionWins() {
        assertTrue(UpdateCheck.compareVersions("v4.5.3", "4.5.2") > 0);
        assertTrue(UpdateCheck.compareVersions("4.10", "4.9") > 0);
        assertTrue(UpdateCheck.compareVersions("v5", "4.9.9") > 0);
    }

    @Test public void equalOrOlderDoesNotWin() {
        assertEquals(0, UpdateCheck.compareVersions("v4.5.3", "4.5.3"));
        assertTrue(UpdateCheck.compareVersions("v4.5.2", "4.5.3") < 0);
        assertEquals(0, UpdateCheck.compareVersions("4.5", "4.5.0"));
    }

    @Test public void changelogMarkdownCleaned() {
        String out = UpdateCheck.cleanChangelog(
                "## Notes\n- **Fixed** thing\n- [link](https://example.com)");
        assertTrue(out.contains("Notes"));
        assertTrue(out.contains("\u2022 Fixed thing"));
        assertTrue(out.contains("link"));
    }

    // --- new ---
    /** B-10: only this repo's GitHub release-download asset URL is
     *  taken; any other HTTPS host (or http) is ignored. */
    @Test public void parsePicksPinnedApkAssetOnly() {
        String pinned = "https://github.com/OverhaulxNeel/NexPlayer"
                + "/releases/download/v5.2.0/b.apk";
        String both = "{\"tag_name\":\"v5.2.0\",\"html_url\":\"https://github.com/r\",\"body\":\"n\","
                + "\"assets\":[{\"name\":\"a.apk\",\"browser_download_url\":\"https://e/a.apk\",\"size\":5},"
                + "{\"name\":\"b.apk\",\"browser_download_url\":\"" + pinned + "\",\"size\":7}]}";
        UpdateCheck.Result r = UpdateCheck.parse(both);
        assertTrue(r.ok);
        assertEquals("v5.2.0", r.tag);
        assertEquals(pinned, r.apkUrl);
        assertEquals(7, r.apkSize);
        // html_url outside this repo falls back to the releases page.
        assertEquals(UpdateCheck.RELEASES_PAGE, r.releaseUrl);
        String httpOnly = "{\"tag_name\":\"v5.2.0\",\"assets\":[{\"name\":\"a.apk\","
                + "\"browser_download_url\":\"http://e/a.apk\",\"size\":5}]}";
        UpdateCheck.Result h = UpdateCheck.parse(httpOnly);
        assertTrue(h.ok);
        assertNull(h.apkUrl);
    }

    @Test public void dailyCheckSkipsCheckedDay() {
        UpdateState s = new UpdateState(new MapStore());
        s.setCheckDay("2026-12-18");
        final int[] calls = {0};
        Boolean out = DailyCheck.run(s, "2026-12-18", "5.1.0", v -> { calls[0]++; return result(true, "v9"); });
        assertNull(out);
        assertEquals(0, calls[0]);
    }

    @Test public void dailyCheckClearsWhenCaughtUp() {
        UpdateState s = new UpdateState(new MapStore());
        s.setCheckDay("2026-12-18");
        s.saveRelease(result(true, "5.1.0"));
        final int[] cleaned = {0};
        Boolean out = DailyCheck.run(s, "2026-12-18", "5.1.0", v -> { fail("no fetch"); return null; },
                () -> cleaned[0]++);
        assertEquals(Boolean.FALSE, out);
        assertEquals("", s.tag());
        // Review fix: the installed update's APK file goes too.
        assertEquals(1, cleaned[0]);
    }

    @Test public void dailyCheckNewerSetsAttention() {
        UpdateState s = new UpdateState(new MapStore());
        Boolean out = DailyCheck.run(s, "2026-12-18", "5.1.0", v -> result(true, "v5.2.0"));
        assertEquals(Boolean.TRUE, out);
        assertEquals("2026-12-18", s.checkDay());
        assertEquals("v5.2.0", s.tag());
        assertEquals(1234, s.apkSize());
    }

    @Test public void dailyCheckFailureLeavesDayUnmarked() {
        UpdateState s = new UpdateState(new MapStore());
        s.setCheckDay("2026-12-17");
        Boolean out = DailyCheck.run(s, "2026-12-18", "5.1.0", v -> result(false, null));
        assertNull(out);
        assertEquals("2026-12-17", s.checkDay());
    }

    @Test public void assetUrlPin() {
        assertTrue(UpdateCheck.assetUrlAllowed(
                "https://github.com/OverhaulxNeel/NexPlayer/releases/download/v1/a.apk"));
        assertFalse(UpdateCheck.assetUrlAllowed("https://e/a.apk"));
        assertFalse(UpdateCheck.assetUrlAllowed(
                "https://github.com/Other/NexPlayer/releases/download/v1/a.apk"));
        assertFalse(UpdateCheck.assetUrlAllowed(
                "https://github.com.evil.example/OverhaulxNeel/NexPlayer/releases/download/v1/a.apk"));
        assertFalse(UpdateCheck.assetUrlAllowed(
                "https://user@github.com/OverhaulxNeel/NexPlayer/releases/download/v1/a.apk"));
        assertFalse(UpdateCheck.assetUrlAllowed(
                "https://github.com:8443/OverhaulxNeel/NexPlayer/releases/download/v1/a.apk"));
        assertFalse(UpdateCheck.assetUrlAllowed(
                "http://github.com/OverhaulxNeel/NexPlayer/releases/download/v1/a.apk"));
        assertFalse(UpdateCheck.assetUrlAllowed(null));
        // Stored-state re-pin: a tampered prefs URL reads back empty.
        UpdateState s = new UpdateState(new MapStore());
        UpdateCheck.Result bad = result(true, "v9");
        bad.apkUrl = "https://e/a.apk";
        s.saveRelease(bad);
        assertEquals("", s.apkUrl());
    }

    @Test public void hopRefusesHttp() {
        assertFalse(UpdateDownloader.hopAllowed("http://x"));
        assertFalse(UpdateDownloader.hopAllowed(null));
        assertTrue(UpdateDownloader.hopAllowed("https://objects.githubusercontent.com/github-production-release-asset/x"));
    }

    @Test public void capBounds() {
        assertEquals(11_048_576L, UpdateDownloader.cap(10_000_000L));
        assertEquals(314_572_800L, UpdateDownloader.cap(0));
        assertEquals(314_572_800L, UpdateDownloader.cap(900_000_000L));
    }

    @Test public void sizeMustMatch() {
        assertTrue(UpdateDownloader.sizeOk(5, 5));
        assertFalse(UpdateDownloader.sizeOk(4, 5));
        assertTrue(UpdateDownloader.sizeOk(7, 0));
        assertFalse(UpdateDownloader.sizeOk(0, 0));
    }

    /** D10: a release save is ONE batch, never six separate
     *  edits a kill could split across two releases. */
    @Test public void saveReleaseIsOneBatch() {
        MapStore store = new MapStore();
        UpdateState s = new UpdateState(store);
        s.saveRelease(result(true, "v9.0.0"));
        assertEquals(1, store.putAllCalls);
        assertEquals("v9.0.0", s.tag());
        assertEquals(1234, s.apkSize());
    }
}
