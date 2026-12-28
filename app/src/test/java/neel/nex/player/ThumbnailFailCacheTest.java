package neel.nex.player;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** Negative cache for thumbnail loads: a failed frame load is
 *  not retried on every row bind until the TTL passes; a
 *  success clears the entry at once. */
public class ThumbnailFailCacheTest {
    @Test public void failureSuppressesUntilTtl() {
        String key = "smb://host/share/e01.mkv|user";
        ThumbnailLoader.noteLoadSuccess(key);
        assertFalse(ThumbnailLoader.recentlyFailed(key, 1_000_000L));
        ThumbnailLoader.noteLoadFailure(key, 1_000_000L);
        assertTrue(ThumbnailLoader.recentlyFailed(key, 1_000_001L));
        assertTrue(ThumbnailLoader.recentlyFailed(
                key, 1_000_000L + ThumbnailLoader.FAIL_TTL_MS - 1));
        assertFalse(ThumbnailLoader.recentlyFailed(
                key, 1_000_000L + ThumbnailLoader.FAIL_TTL_MS));
    }

    @Test public void successClearsFailure() {
        String key = "smb://host/share/e02.mkv|user";
        ThumbnailLoader.noteLoadFailure(key, 2_000_000L);
        ThumbnailLoader.noteLoadSuccess(key);
        assertFalse(ThumbnailLoader.recentlyFailed(key, 2_000_001L));
    }

    @Test public void networkDiskFrameAgeBound() {
        long now = 30L * 24 * 60 * 60_000L;
        // Local frames: mtime is in the key, no age bound.
        assertTrue(ThumbnailLoader.diskCacheUsable(false, 1L, now));
        // Network frames: fresh within a week, then regenerated
        // (a same-size replaced file must not inherit forever).
        assertTrue(ThumbnailLoader.diskCacheUsable(true, now - 60_000L, now));
        assertFalse(ThumbnailLoader.diskCacheUsable(
                true, now - 8L * 24 * 60 * 60_000L, now));
        assertFalse(ThumbnailLoader.diskCacheUsable(true, 0L, now));
    }
}
