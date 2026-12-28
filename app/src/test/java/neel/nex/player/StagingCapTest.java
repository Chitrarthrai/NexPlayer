package neel.nex.player;
import static org.junit.Assert.*;
import org.junit.Test;
/** D14: staging copy caps. APK cap unified with B04/M19 at
 *  500 MiB (ApkInstaller.MAX_APK_BYTES, enforced stated-size +
 *  in-copy); C06's duplicate 512 MiB staging cap dropped on
 *  integration, cast free-space cap kept as-is. */
public class StagingCapTest {
    @Test public void apkCap() {
        assertEquals(500L * 1024 * 1024, ApkInstaller.MAX_APK_BYTES);
        assertTrue(ApkInstaller.apkSizeAllowed(ApkInstaller.MAX_APK_BYTES));
        assertFalse(ApkInstaller.apkSizeAllowed(ApkInstaller.MAX_APK_BYTES + 1));
    }
    @Test public void castCapByFreeSpace() {
        long gib = 1024L * 1024 * 1024;
        assertEquals(2 * gib - CastUriResolver.CAST_COPY_RESERVE_BYTES,
                CastUriResolver.castCopyCap(2 * gib));
        assertEquals(0, CastUriResolver.castCopyCap(1024));
        assertEquals(0, CastUriResolver.castCopyCap(0));
    }
}
