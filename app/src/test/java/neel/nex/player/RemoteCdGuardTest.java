package neel.nex.player;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.junit.Test;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/** CD guard: widget-minimized pad must live in the normal
 *  recents-visible app task (RAM like the app icon), and
 *  system removal of the invisible widget trampoline task
 *  must never tombstone Instant. Only Neel decides. */
public class RemoteCdGuardTest {

    private static String read(String rel) throws Exception {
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

    private static String java(String n) throws Exception {
        return read("src/main/java/neel/nex/player/" + n);
    }

    @Test public void widgetTrampolineOwnAffinity()
            throws Exception {
        String man = read("src/main/AndroidManifest.xml");
        int cfg = man.indexOf("RemoteWidgetConfigActivity");
        assertTrue(cfg >= 0);
        String block = man.substring(cfg,
                Math.min(man.length(), cfg + 700));
        assertTrue(block.contains("excludeFromRecents"));
        assertTrue(block.contains("autoRemoveFromRecents"));
        assertTrue(block.contains(
                "android:taskAffinity="
                        + "\"neel.nex.player.widgetconfig\""));
        // Pad itself stays a normal recents activity.
        int pad = man.indexOf("\".RemoteActivity\"");
        assertTrue(pad >= 0);
        String padBlock = man.substring(pad,
                Math.min(man.length(), pad + 300));
        assertFalse(padBlock.contains("excludeFromRecents"));
        assertFalse(padBlock.contains("taskAffinity"));
    }

    @Test public void everyPadEntryNewTaskNormal()
            throws Exception {
        String cfg = java("RemoteWidgetConfigActivity.java");
        // openPad + no-TV open both NEW_TASK into app task.
        assertTrue(cfg.split("FLAG_ACTIVITY_NEW_TASK")
                .length >= 3);
        String tile = java("RemoteTileService.java");
        assertTrue(tile.contains("FLAG_ACTIVITY_NEW_TASK"));
        String notify = java("RemoteNotifyChunk.java");
        assertTrue(notify.contains("FLAG_ACTIVITY_NEW_TASK"));
    }

    @Test public void systemTaskRemovalNeverTombstones()
            throws Exception {
        assertFalse(RemoteGraceChunk.taskRemovalIsUserSwipe(
                "neel.nex.player.RemoteWidgetConfigActivity"));
        assertFalse(RemoteGraceChunk.taskRemovalIsUserSwipe(
                null));
        assertTrue(RemoteGraceChunk.taskRemovalIsUserSwipe(
                "neel.nex.player.RemoteActivity"));
        assertTrue(RemoteGraceChunk.taskRemovalIsUserSwipe(
                "neel.nex.player.MainActivity"));
        assertTrue(RemoteGraceChunk.taskRemovalIsUserSwipe(
                "neel.nex.player.HomeActivity"));
        assertTrue(RemoteGraceChunk.taskRemovalIsUserSwipe(
                "neel.nex.player.LauncherNexRemote"));
        assertTrue(RemoteGraceChunk.taskRemovalIsUserSwipe(
                "neel.nex.player.LauncherDefault"));
        // Other invisible trampolines / unknown roots are
        // system removal, never Neel's swipe.
        assertFalse(RemoteGraceChunk.taskRemovalIsUserSwipe(
                "neel.nex.player.CastDisplaysActivity"));
        assertFalse(RemoteGraceChunk.taskRemovalIsUserSwipe(
                "neel.nex.player.ModuleScreenActivity"));
        assertFalse(RemoteGraceChunk.taskRemovalIsUserSwipe(
                "neel.nex.player.SomethingElse"));
        String g = java("RemoteGraceChunk.java");
        assertTrue(g.contains("keep armed"));
        assertTrue(g.contains("scheduleWatchdog(ctx, 15_000L)"));
        String svc = java("RemoteInstantService.java");
        assertTrue(svc.contains(
                "RemoteGraceChunk.onTaskRemoved("));
        assertTrue(svc.contains("if (disarmed) stopSelf();"));
    }
}
