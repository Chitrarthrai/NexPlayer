package neel.nex.player;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.junit.Test;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/** Guard AA/AB/AC: <=12 MediaStyle notification,
 *  13+ custom unchanged; Remote icon top-right (above
 *  the star on Browser) every Regular page, toggle only,
 *  INVISIBLE slot reserve so nothing shifts. */
public class RemoteAaAbGuardTest {

    private static String read(String rel) throws Exception {
        for (String c : new String[]{rel, "app/" + rel,
                "../app/" + rel}) {
            File f = new File(c);
            if (f.isFile()) return new String(
                    Files.readAllBytes(f.toPath()),
                    StandardCharsets.UTF_8);
        }
        fail("cannot locate " + rel);
        return "";
    }

    @Test public void aaMediaStyleSplit() throws Exception {
        assertTrue(RemoteNotifyChunk.useMediaStyle(30));
        assertTrue(RemoteNotifyChunk.useMediaStyle(32));
        assertFalse(RemoteNotifyChunk.useMediaStyle(33));
        String n = read("src/main/java/neel/nex/player/"
                + "RemoteNotifyChunk.java");
        assertTrue(n.contains("new MediaStyle()"));
        assertTrue(n.contains("setShowActionsInCompactView(0, 1, 2)"));
        assertTrue(n.contains("MediaSessionCompat"));
        // 13+ custom form kept, no legacy layouts used.
        assertTrue(n.contains("remote_notification_compact,"));
        assertFalse(n.contains("compact_legacy"));
    }

    @Test public void abAcRemoteTopRightEveryPage()
            throws Exception {
        String h = read("src/main/java/neel/nex/player/"
                + "RemoteHeaderChunk.java");
        assertTrue(h.contains("!prefs.remoteMode()"));
        assertTrue(h.contains("prefs.remoteTabShown()"));
        assertTrue(h.contains("RemoteActivity.class"));
        assertTrue(h.contains("View.INVISIBLE"));
        assertFalse(h.contains("View.GONE"));
        for (String layout : new String[]{
                "activity_home", "activity_browser",
                "activity_modules", "activity_settings"}) {
            String x = read("src/main/res/layout/"
                    + layout + ".xml");
            int r = x.indexOf("@+id/btnRemote");
            assertTrue(layout, r >= 0);
            String btn = x.substring(r,
                    Math.min(x.length(), r + 700));
            assertTrue(layout, btn.contains(
                    "android:layout_gravity=\"center_vertical\""));
            assertTrue(layout, btn.contains(
                    "android:visibility=\"invisible\""));
        }
        // AC order: Remote is the last header icon, top-right
        // above the star (Browser) / after Search / More.
        String b = read("src/main/res/layout/"
                + "activity_browser.xml");
        assertTrue(b.indexOf("@+id/btnRemote")
                > b.indexOf("@+id/btnPin"));
        String home = read("src/main/res/layout/"
                + "activity_home.xml");
        assertTrue(home.indexOf("@+id/btnRemote")
                > home.indexOf("@+id/btnHomeSearch"));
        // AY: no Remote icon on player; top icons 24dp glyph.
        String pl = read("src/main/res/layout/"
                + "activity_player.xml");
        assertFalse(pl.contains("@+id/btnRemote"));
        assertTrue(pl.contains("android:layout_width=\"42dp\""));
        for (String act : new String[]{"HomeActivity",
                "BrowserActivity", "ModulesActivity",
                "SettingsActivity"}) {
            String j = read("src/main/java/neel/nex/player/"
                    + act + ".java");
            assertTrue(act, j.contains("RemoteHeaderChunk."));
        }
    }

    @Test public void adHeaderIconsSmallerRightAligned()
            throws Exception {
        String st = read("src/main/res/values/styles.xml");
        assertTrue(st.contains("36dp"));
        assertTrue(st.contains("android:paddingLeft\">9dp"));
        assertTrue(st.contains("android:paddingTop\">13dp"));
        String h = read("src/main/java/neel/nex/player/"
                + "RemoteHeaderChunk.java");
        assertTrue(h.contains("18dp glyph"));
        assertTrue(h.contains("Math.round(9 * d)"));
        String home = read("src/main/res/layout/"
                + "activity_home.xml");
        assertTrue(home.contains(
                "android:layout_width=\"36dp\""));
        assertFalse(home.substring(0, home.indexOf(
                "@+id/tvRefreshStatus")).contains(
                "layout_gravity=\"top\""));
    }
}
