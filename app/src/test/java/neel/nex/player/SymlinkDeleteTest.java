package neel.nex.player;
import static org.junit.Assert.*;
import org.junit.Test;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
/** L28: recursive deletes unlink symlinks, never follow them. */
public class SymlinkDeleteTest {
    @Test public void isSymlinkDetectsLink() throws Exception {
        // Needs / paths, as on Android.
        org.junit.Assume.assumeTrue(java.io.File.separatorChar == '/');
        Path dir = Files.createTempDirectory("nex-link");
        Path target = Files.createDirectory(dir.resolve("target"));
        Path link = dir.resolve("link");
        try {
            Files.createSymbolicLink(link, target);
        } catch (Exception e) {
            return; // filesystem without symlinks: nothing to prove
        }
        assertTrue(SecUtil.isSymlink(link.toFile()));
        assertFalse(SecUtil.isSymlink(target.toFile()));
        assertFalse(SecUtil.isSymlink(new File(dir.toFile(), "missing")));
    }
    @Test public void allRecursiveDeletesGuardSymlinks() throws Exception {
        for (String f : new String[]{"DataWipe.java", "SecUtil.java",
                "ThumbnailLoader.java", "ApkIconLoader.java",
                "NexPlayerApp.java", "CastUriResolver.java"}) {
            assertTrue(f, NetworkRowsGuardTest.src(f).contains("isSymlink"));
        }
    }
}
