package neel.nex.player;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.junit.Test;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/** Guard: Network has no bottom-pill cell (7.5.2, Neel: usable
 *  from Home). Logical id + Browser routing stay; the cell is
 *  permanently weight-0/non-selectable and a Local Network page
 *  highlights Home without being stranded home. */
public class NetworkTabRemovedGuardTest {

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

    @Test public void networkCellGoneButRoutingKept() throws Exception {
        String nav = read("src/main/java/neel/nex/player/BottomNav.java");
        assertTrue(nav.contains("if (tab == NETWORK) return false"));
        assertTrue(nav.contains("jelly.setTabSelectable(NETWORK, false)"));
        assertTrue(nav.contains("jelly.setTabWeight(NETWORK, 0f)"));
        assertTrue(nav.contains("(stranded || active == NETWORK) ? fallback : active"));
        // Routing/deep-link case intact.
        assertTrue(nav.contains("case NETWORK:"));
        assertTrue(nav.contains("BrowserActivity.MODE_LOCAL"));
        String layout = read("src/main/res/layout/view_bottom_nav.xml");
        int cell = layout.indexOf("@+id/navNetwork");
        assertTrue(cell >= 0);
        String cellXml = layout.substring(cell, layout.indexOf("</LinearLayout>", cell));
        assertTrue(cellXml.contains("android:layout_weight=\"0\""));
        assertTrue(cellXml.contains("android:clickable=\"false\""));
        // Home Local Network card still opens SMB browsing.
        String home = read("src/main/java/neel/nex/player/HomeOpenChunk.java");
        assertTrue(home.contains("openLocal()"));
        assertTrue(home.contains("BrowserActivity.MODE_LOCAL"));
        assertFalse(nav.contains("setNetworkTabShown"));
    }
}
