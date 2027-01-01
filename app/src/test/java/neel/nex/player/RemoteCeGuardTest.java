package neel.nex.player;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.junit.Test;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/** CE guard: widget tap with a valid selection goes direct
 *  to the preloaded pad/task (instant like notification /
 *  recents), never through the white config trampoline and
 *  never CLEAR_TOP-recreating the pad. Config is only the
 *  placement/selection/enable fallback. */
public class RemoteCeGuardTest {

    private static String java(String n) throws Exception {
        String rel = "src/main/java/neel/nex/player/" + n;
        String[] c = {rel, "app/" + rel, "../app/" + rel};
        for (String p : c) {
            File f = new File(p);
            if (f.isFile()) return new String(
                    Files.readAllBytes(f.toPath()),
                    StandardCharsets.UTF_8);
        }
        fail("cannot locate " + rel);
        return "";
    }

    @Test public void widgetDirectPadWhenValid()
            throws Exception {
        String prov = java("RemoteWidgetProvider.java");
        assertTrue(prov.contains(
                "tv != null && BottomNav.remoteTabShown(ctx)"));
        assertTrue(prov.contains(
                "new Intent(ctx, RemoteActivity.class)"));
        assertTrue(prov.contains("EXTRA_WIDGET_TV_TAG"));
        assertTrue(prov.contains(
                "FLAG_ACTIVITY_REORDER_TO_FRONT"));
        // Config fallback still exists for selection/enable.
        assertTrue(prov.contains(
                "RemoteWidgetConfigActivity.class"));
    }

    @Test public void noPadEntryClearTop() throws Exception {
        for (String f : new String[]{
                "RemoteTileService.java",
                "RemoteNotifyChunk.java",
                "RemoteSleepChunk.java",
                "RemoteWidgetConfigActivity.java"}) {
            String s = java(f);
            assertFalse(f, s.contains(
                    "FLAG_ACTIVITY_CLEAR_TOP"));
            assertTrue(f, s.contains(
                    "FLAG_ACTIVITY_REORDER_TO_FRONT"));
        }
    }

    @Test public void widgetRefreshOnGateChanges()
            throws Exception {
        assertTrue(java("BottomNav.java").contains(
                "RemoteWidgetProvider.updateAll(a)"));
        String lock = java("ProfileLock.java");
        assertTrue(lock.split(
                "RemoteWidgetProvider.updateAll").length >= 3);
    }

    @Test public void sameTvNewIntentNoReopen()
            throws Exception {
        String act = java("RemoteActivity.java");
        assertTrue(act.contains(
                "!(padOpen && tv.host.equals(padHost))"));
    }
}
