package neel.nex.player;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.junit.Test;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/** CA/CB (lifecycle + efficiency half): pad entry is the
 *  arrival, minimize/lock keeps notification+FGS+session,
 *  Back-from-pad / slide-dismiss / Stop / toggle-off remove
 *  all three (pairing kept, no plain stand-in, no tick
 *  resurrection). No Wi-Fi/wake lock; 30s tick; unreachable
 *  TV quiet-reconnect backoff. */
public class RemoteCaGuardTest {

    private static String read(String rel) throws Exception {
        String[] c = {rel, "app/" + rel, "../app/" + rel};
        for (String x : c) {
            File f = new File(x);
            if (f.isFile()) return new String(
                    Files.readAllBytes(f.toPath()),
                    StandardCharsets.UTF_8);
        }
        fail("cannot locate " + rel);
        return "";
    }

    private static String main(String name) throws Exception {
        return read("src/main/java/neel/nex/player/" + name);
    }

    private static String body(String src, String marker,
                               int len) {
        int i = src.indexOf(marker);
        assertTrue(marker, i >= 0);
        return src.substring(i,
                Math.min(src.length(), i + len));
    }

    @Test public void backFromPadRemovesAll() throws Exception {
        String grace = main("RemoteGraceChunk.java");
        String disarm = body(grace,
                "static void disarm(Context ctx,", 1400);
        assertTrue(disarm.contains("disarmInstant(reason)"));
        assertTrue(disarm.contains("instantStopped = true"));
        assertTrue(disarm.contains("clearHolder()"));
        assertTrue(disarm.contains("RemoteNotifyChunk.cancel"));
        assertTrue(disarm.contains("c.disconnect()"));
        assertFalse(disarm.contains("startIfEnabled"));
        assertFalse(disarm.contains("RemoteNotifyChunk.show"));
        String closed = body(grace,
                "static void onPadClosed", 300);
        assertTrue(closed.contains("onPadBack(ctx)"));
        String page = main("RemoteActivity.java");
        String close = body(page,
                "public void closeRemote()", 700);
        assertTrue(close.contains("controller.disconnect()"));
    }

    @Test public void minimizeKeepsAllInstant()
            throws Exception {
        String grace = main("RemoteGraceChunk.java");
        String arm = body(grace, "static boolean armGrace",
                1200);
        assertTrue(arm.contains(
                "if (armed && instantEnabled(ctx))"));
        // Slide sticks: minimize never clears dismissal.
        assertTrue(arm.contains(
                "RemoteNotifyChunk.show(ctx, tv, false)"));
        assertTrue(arm.contains("startIfEnabled"));
        assertFalse(arm.contains("show(ctx, tv, true)"));
        // Pad entry is the arrival that arms + clears latch.
        String opened = body(grace,
                "static void onPadOpened", 1400);
        assertTrue(opened.contains("armInstant()"));
        assertTrue(opened.contains("instantStopped = false"));
        assertTrue(opened.contains("show(ctx, forTv, true)"));
    }

    @Test public void slideAndStopStopFgsNoResurrection()
            throws Exception {
        String receiver = main("RemoteActionReceiver.java");
        String dismiss = body(receiver, "ACTION_DISMISS", 600);
        assertTrue(dismiss.contains("onDismissed"));
        String stop = body(receiver,
                "ACTION_STOP_INSTANT", 600);
        assertTrue(stop.contains("setInstantMediaControl(false)"));
        assertTrue(stop.contains("onInstantOff"));
        assertFalse(receiver.contains("stop(context, true)"));
        String grace = main("RemoteGraceChunk.java");
        // Tick + network + alive checks all honour latch.
        assertTrue(body(grace, "static boolean instantTick",
                800).contains("instantStopped"));
        assertTrue(body(grace, "static boolean checkAlive",
                300).contains("instantStopped"));
        assertTrue(grace.contains(
                "(padForeground() || armed)"));
        String svc = main("RemoteInstantService.java");
        assertTrue(svc.contains("instantStopped()"));
        assertTrue(svc.contains("main.removeCallbacks(tick)"));
    }

    @Test public void noPlainRepostAnywhere()
            throws Exception {
        String svc = main("RemoteInstantService.java");
        assertTrue(svc.contains("STOP_FOREGROUND_REMOVE"));
        assertFalse(svc.contains("STOP_FOREGROUND_DETACH"));
        assertFalse(svc.contains("suppressRepost"));
        String destroy = body(svc, "void onDestroy()", 900);
        assertFalse(destroy.contains("RemoteNotifyChunk.show"));
        String grace = main("RemoteGraceChunk.java");
        String off = body(grace,
                "static void onInstantOff", 300);
        assertTrue(off.contains("DisarmReason.STOP"));
        assertFalse(off.contains("RemoteNotifyChunk.show"));
    }

    @Test public void efficiencyNoLocksSlowTick()
            throws Exception {
        String svc = main("RemoteInstantService.java");
        assertFalse(svc.contains("WifiLock"));
        assertFalse(svc.contains("createWifiLock"));
        assertFalse(svc.contains("LOW_LATENCY"));
        assertFalse(svc.contains("WakeLock"));
        assertFalse(svc.contains("5_000L"));
        assertEquals(30_000L, RemoteInstantService.TICK_MS);
        // Suspect gate untouched by this half: tick still
        // runs the core control tick, never wakes/sends.
        String grace = main("RemoteGraceChunk.java");
        assertTrue(grace.contains("controller.controlTick()"));
        assertFalse(svc.contains(".wake("));
        assertFalse(svc.contains("sendKey"));
    }

    @Test public void unreachableTvBackoffPure() {
        assertEquals(5_000L,
                RemoteControlCore.idleBackoffMs(0));
        assertEquals(30_000L,
                RemoteControlCore.idleBackoffMs(2));
        assertEquals(300_000L,
                RemoteControlCore.idleBackoffMs(9));
        assertEquals(60_000L,
                RemoteControlCore.standbyBackoffMs(0));
    }
}
