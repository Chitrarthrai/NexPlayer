package neel.nex.player;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;

/** BA: OTG removal crash, no clipboard auto-paste, remember
 *  last stream link toggle default off, simple stream icon. */
public class HomeBaGuardTest {
    private static String read(String p) throws Exception {
        return new String(Files.readAllBytes(Paths.get(p)),
                StandardCharsets.UTF_8);
    }

    @Test public void noClipboardAutoPaste() throws Exception {
        String home = read("src/main/java/neel/nex/player/"
                + "HomeActivity.java");
        String live = read("src/main/java/neel/nex/player/"
                + "HomeLiveChunk.java");
        assertFalse(home.contains("ClipboardManager"));
        assertFalse(home.contains("getPrimaryClip"));
        assertFalse(live.contains("ClipboardManager"));
        assertFalse(live.contains("getPrimaryClip"));
    }

    @Test public void rememberToggleDefaultOffClears()
            throws Exception {
        String prefs = read("src/main/java/neel/nex/player/"
                + "Prefs.java");
        assertTrue(prefs.contains(
                "safeBoolean(sp, KEY_REMEMBER_STREAM_LINK, false)"));
        assertTrue(prefs.contains("if (!v) clearLastStreamLink()"));
        String settings = read("src/main/java/neel/nex/player/"
                + "SettingsActivity.java");
        assertTrue(settings.contains("rowRememberStreamLink"));
        String home = read("src/main/java/neel/nex/player/"
                + "HomeActivity.java");
        assertTrue(home.contains("prefs.rememberStreamLink()"));
        assertTrue(home.contains("prefs.setLastStreamLink(url)"));
    }

    @Test public void otgRefreshGuardedAndSimpleIcon()
            throws Exception {
        String live = read("src/main/java/neel/nex/player/"
                + "HomeLiveChunk.java");
        assertTrue(live.contains("catch (Throwable ignored)"));
        String home = read("src/main/java/neel/nex/player/"
                + "HomeActivity.java");
        assertTrue(home.contains("R.drawable.ic_network_stream,"));
        assertFalse(home.contains("ic_network_stream_live"));
        assertFalse(Files.exists(Paths.get(
                "src/main/res/drawable/ic_network_stream_live.xml")));
    }

    @Test public void versionIs802() throws Exception {
        String g = read("build.gradle");
        assertTrue(g.contains("versionCode 223"));
        assertTrue(g.contains("'8.2.23'"));
    }
}
