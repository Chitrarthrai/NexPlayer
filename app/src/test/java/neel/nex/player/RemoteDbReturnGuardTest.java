package neel.nex.player;

import org.junit.Test;
import static org.junit.Assert.*;
import java.nio.file.*;

/**
 * DB return/tick revalidation: session truth (sessionLive,
 * suspect included) decides on pad return and Instant tick.
 * Ping-fresh resyncs status and touches nothing; suspect/
 * stale/closed quiet-reconnects now with no stimulus, no
 * reassertActive and no manufactured input time; a >60s or
 * wrong-TV attempt restarts bounded; down retry bypasses
 * the idle ladder; terminal re-pair latch is respected;
 * status application is transition-only and keyboard-safe.
 */
public class RemoteDbReturnGuardTest {

    static String read(String p) throws Exception {
        return new String(Files.readAllBytes(Paths.get(p)),
                "UTF-8");
    }

    private static RemoteGraceChunk.DbAction decide(
            boolean shutdown, boolean terminal,
            boolean wrongTv, boolean pingFresh,
            boolean unproven, boolean suspect,
            boolean stale, boolean attempt, long ageMs,
            boolean down, boolean bound) {
        return RemoteGraceChunk.dbDecide(shutdown, terminal,
                wrongTv, pingFresh, unproven, suspect, stale,
                attempt, ageMs, down, bound);
    }

    @Test public void dbDecisionMatrix() {
        // Ping-fresh live: resync only, touch nothing.
        assertEquals(RemoteGraceChunk.DbAction.RESYNC_ONLY,
                decide(false, false, false, true, false,
                        false, false, false, 0, false, true));
        // Connected but suspect-unproven (Instant off, no
        // probe yet): still touch nothing.
        assertEquals(RemoteGraceChunk.DbAction.RESYNC_ONLY,
                decide(false, false, false, false, true,
                        false, false, false, 0, false, true));
        // Suspect / stale / closed: quiet reconnect now.
        assertEquals(
                RemoteGraceChunk.DbAction.QUIET_RECONNECT_NOW,
                decide(false, false, false, false, false,
                        true, false, false, 0, false, true));
        assertEquals(
                RemoteGraceChunk.DbAction.QUIET_RECONNECT_NOW,
                decide(false, false, false, false, false,
                        false, true, false, 0, false, true));
        // Down: retry now, ladder bypassed.
        assertEquals(
                RemoteGraceChunk.DbAction.DOWN_RETRY_NOW,
                decide(false, false, false, false, false,
                        false, false, false, 0, true, true));
        // Young attempt: wait, resync Connecting.
        assertEquals(RemoteGraceChunk.DbAction.RESYNC_ONLY,
                decide(false, false, false, false, false,
                        false, false, true, 59_999, false,
                        true));
        assertEquals(RemoteGraceChunk.DbAction.RESYNC_ONLY,
                decide(false, false, false, false, false,
                        false, false, true, 60_000, false,
                        true));
        // Attempt >60s: bounded restart; bound blocks.
        assertEquals(
                RemoteGraceChunk.DbAction.RESTART_ATTEMPT,
                decide(false, false, false, false, false,
                        false, false, true, 60_001, false,
                        true));
        assertEquals(RemoteGraceChunk.DbAction.RESYNC_ONLY,
                decide(false, false, false, false, false,
                        false, false, true, 600_000, false,
                        false));
        // Wrong TV live/down: quiet switch now. Wrong-TV
        // attempt: bounded restart only.
        assertEquals(
                RemoteGraceChunk.DbAction.QUIET_RECONNECT_NOW,
                decide(false, false, true, true, false,
                        false, false, false, 0, false, true));
        assertEquals(
                RemoteGraceChunk.DbAction.RESTART_ATTEMPT,
                decide(false, false, true, false, false,
                        false, false, true, 1_000, false,
                        true));
        assertEquals(RemoteGraceChunk.DbAction.RESYNC_ONLY,
                decide(false, false, true, false, false,
                        false, false, true, 1_000, false,
                        false));
        // Terminal latch beats suspect/down/wrong-TV.
        assertEquals(
                RemoteGraceChunk.DbAction.RESPECT_TERMINAL,
                decide(false, true, true, false, false,
                        true, true, false, 0, true, true));
        // Shutdown: noop beats everything.
        assertEquals(RemoteGraceChunk.DbAction.NOOP,
                decide(true, true, true, false, false,
                        true, true, true, 600_000, true,
                        true));
    }

    @Test public void dbTerminalLatch() {
        String pin = "0123456789abcdef0123456789abcdef"
                + "0123456789abcdef0123456789abcdef";
        RemoteStoreChunk.Tv tv = new RemoteStoreChunk.Tv(
                "TV", "192.168.1.50", pin, "");
        RemoteStoreChunk.Tv repaired =
                new RemoteStoreChunk.Tv("TV", "192.168.1.50",
                        "fedcba9876543210fedcba9876543210"
                                + "fedcba9876543210"
                                + "fedcba9876543210", "");
        RemoteStoreChunk.Tv other =
                new RemoteStoreChunk.Tv("TV", "192.168.1.51",
                        pin, "");
        RemoteGraceChunk.clearTerminalRepair(tv);
        assertFalse(RemoteGraceChunk.dbTerminalLatched(tv));
        RemoteGraceChunk.noteTerminalRepair(tv);
        assertTrue(RemoteGraceChunk.dbTerminalLatched(tv));
        // Fresh pairing (new pin) and other TV never match.
        assertFalse(
                RemoteGraceChunk.dbTerminalLatched(repaired));
        assertFalse(
                RemoteGraceChunk.dbTerminalLatched(other));
        // Explicit clear (list tap) releases the latch.
        RemoteGraceChunk.clearTerminalRepair(tv);
        assertFalse(RemoteGraceChunk.dbTerminalLatched(tv));
    }

    @Test public void dbSourceGuards() throws Exception {
        String g = read("src/main/java/neel/nex/player/"
                + "RemoteGraceChunk.java");
        int a = g.indexOf("// ---- DB return/tick");
        int b = g.indexOf("static boolean instantTick", a);
        assertTrue(a >= 0 && b > a);
        String db = g.substring(a, b);
        assertTrue(db.contains("revalidateOnReturn"));
        assertTrue(db.contains("revalidateTick"));
        assertTrue(db.contains("controlTick()"));
        assertTrue(db.contains("reconnectQuietNow(wanted)"));
        assertTrue(db.contains("RESPECT_TERMINAL"));
        assertTrue(db.contains("DB_ATTEMPT_STUCK_MS = 60_000L"));
        // Quiet only: no stimulus, no reassert, no fake
        // input time manufactured by return/tick.
        assertFalse(db.contains(".reassertActive("));
        assertFalse(db.contains(".wakeHint("));
        assertFalse(db.contains("lastInput"));
        assertFalse(db.contains("connectDirect"));
        assertFalse(db.contains(".connect("));
        // Tick down-retry bypasses the idle ladder.
        int t = g.indexOf("static boolean instantTick");
        String tick = g.substring(t,
                g.indexOf("static void onInstantOff", t));
        assertTrue(tick.contains("revalidateTick(app, force)"));
        assertFalse(tick.contains("idleBackoffMs"));

        String act = read("src/main/java/neel/nex/player/"
                + "RemoteActivity.java");
        // Called on start, resume and open; explicit open
        // clears the latch, resume/widget opens respect it.
        assertTrue(act.contains("revalidatePad("));
        assertTrue(act.contains("openRemoteInternal(tv, true)"));
        assertTrue(act.contains("openRemoteInternal(tv, false)"));
        assertTrue(act.contains(
                "RemoteGraceChunk.clearTerminalRepair(tv)"));
        assertTrue(act.contains(
                "RemoteGraceChunk.noteTerminalRepair(tv)"));
        // Restart transient DISCONNECTED never reaches pad.
        assertTrue(act.contains("suppressDbDisconnect"));
        // BV quiet open preserved: no wake connect on open.
        int o = act.indexOf("private void openRemoteInternal");
        String open = act.substring(o,
                act.indexOf("requestNotifPermissionOnce", o));
        assertFalse(open.contains("controller.connect("));
        assertFalse(open.contains("wakeHint"));

        String pad = read("src/main/java/neel/nex/player/"
                + "RemotePadChunk.java");
        int s = pad.indexOf("void setStatus(int state");
        String status = pad.substring(s,
                pad.indexOf("private void resyncTyping", s));
        // Transition-only + keyboard-safe + owed replay.
        assertTrue(status.contains("boolean same ="));
        assertTrue(status.contains("statusTextOverridden"));
        assertTrue(status.contains("resyncTyping()"));
        assertTrue(status.contains("closeKeyboard()"));
    }
}
