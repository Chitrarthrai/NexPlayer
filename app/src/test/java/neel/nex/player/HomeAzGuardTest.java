package neel.nex.player;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;

/** AZ: OTG insert must not crash Home (null Integer unboxing). */
public class HomeAzGuardTest {
    private static String read(String p) throws Exception {
        return new String(Files.readAllBytes(Paths.get(p)),
                StandardCharsets.UTF_8);
    }

    @Test public void usbIconFilterNeverUnboxesNull()
            throws Exception {
        String s = read("src/main/java/neel/nex/player/"
                + "HomeLiveChunk.java");
        assertFalse(s.contains("setColorFilter(any ? null"));
        assertTrue(s.contains("icon.clearColorFilter()"));
        assertTrue(s.contains("sub != null"));
        assertTrue(s.contains("if (v == null) continue;"));
    }

    @Test public void versionIs802() throws Exception {
        String g = read("build.gradle");
        assertTrue(g.contains("versionCode 223"));
        assertTrue(g.contains("'8.2.23'"));
    }
}
