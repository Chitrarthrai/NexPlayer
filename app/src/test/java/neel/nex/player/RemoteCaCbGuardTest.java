package neel.nex.player;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;

import org.junit.Test;

/** CA/CB: armed lifecycle, no parked/one-shot delay
 *  path, idle backoff/discovery throttle, battery
 *  counters, exact fast/double notification taps. */
public class RemoteCaCbGuardTest {

    private static String main(String name) throws Exception {
        String rel = "src/main/java/neel/nex/player/" + name;
        for (String x : new String[]{rel, "app/" + rel,
                "../app/" + rel}) {
            File f = new File(x);
            if (f.isFile()) return new String(
                    Files.readAllBytes(f.toPath()),
                    StandardCharsets.UTF_8);
        }
        fail("cannot locate " + rel);
        return "";
    }

    @Test public void armedLifecycleGenerationGuard() {
        RemoteControlCore core = new RemoteControlCore();
        long gen = core.arm(1_000L);
        assertTrue(core.isArmed());
        assertTrue(core.isCurrentGeneration(gen));
        core.setPadSessionHeld(true, 1_000L);
        assertEquals(RemoteControlCore.LeaseMode
                .PAD_SESSION_HELD, core.leaseMode());
        long stop = core.disarm(
                RemoteControlCore.DisarmReason.BACK, 2_000L);
        assertFalse(core.isArmed());
        assertFalse(core.isCurrentGeneration(gen));
        assertEquals(RemoteControlCore.LeaseMode.OFF,
                core.leaseMode());
        assertEquals(RemoteControlCore.LeaseDecision.STOP,
                core.leaseDecision(2_000L));
        core.finishStop(stop);
        assertEquals(RemoteControlCore.ArmedState.DISARMED,
                core.armedState());
        // Slide is the same disarm, pairing untouched.
        core.arm(3_000L);
        assertEquals(RemoteControlCore.LeaseDecision.STOP,
                core.onNotificationDismissed(4_000L));
        assertEquals(RemoteControlCore.DisarmReason.SLIDE,
                core.lastDisarmReason());
    }

    @Test public void disarmExpiresQueuedIntent() {
        RemoteControlCore core = new RemoteControlCore();
        core.arm(0L);
        RemoteControlCore.Command c = core.newCommand(
                "tv", RemoteControlCore.Kind.KEY,
                RemoteControlCore.KEY_PLAY_PAUSE, 0, null,
                0, 0, 0L, "notification", null, 7L);
        core.submit(c, 0L);
        core.disarm(RemoteControlCore.DisarmReason.STOP,
                100L);
        assertEquals(RemoteControlCore.Outcome.EXPIRED,
                c.outcome);
        assertEquals(0, core.queueDepth());
    }

    @Test public void idleBackoffAndDiscoveryThrottle() {
        assertEquals(5_000L,
                RemoteControlCore.idleBackoffMs(0));
        assertEquals(15_000L,
                RemoteControlCore.idleBackoffMs(1));
        assertEquals(30_000L,
                RemoteControlCore.idleBackoffMs(2));
        assertEquals(60_000L,
                RemoteControlCore.idleBackoffMs(3));
        assertEquals(120_000L,
                RemoteControlCore.idleBackoffMs(4));
        assertEquals(300_000L,
                RemoteControlCore.idleBackoffMs(9));
        assertEquals(60_000L,
                RemoteControlCore.standbyBackoffMs(0));
        assertTrue(RemoteControlCore.discoveryAllowed(
                30_000L, -1L, false));
        assertFalse(RemoteControlCore.discoveryAllowed(
                120_000L, -1L, false));
        assertTrue(RemoteControlCore.discoveryAllowed(
                310_000L, -1L, false));
        assertFalse(RemoteControlCore.discoveryAllowed(
                31L * 60_000L, -1L, false));
        assertTrue(RemoteControlCore.discoveryAllowed(
                31L * 60_000L, 1_000L, false));
        assertTrue(RemoteControlCore.discoveryAllowed(
                31L * 60_000L, -1L, true));
    }

    @Test public void doubleNotificationTapsNeverParityCancel() {
        RemoteControlCore core = new RemoteControlCore();
        core.arm(0L);
        for (long seq = 1L; seq <= 3L; seq++) {
            RemoteControlCore.Command c = core.newCommand(
                    "tv", RemoteControlCore.Kind.KEY,
                    RemoteControlCore.KEY_PLAY_PAUSE, 0,
                    null, 0, 0, seq * 50L,
                    "notification", null, seq);
            core.submit(c, seq * 50L);
        }
        assertEquals(3, core.queueDepth());
        for (long seq = 1L; seq <= 3L; seq++) {
            RemoteControlCore.Command c =
                    core.pollDispatch(1_000L);
            assertEquals(seq, c.seq);
        }
        // Mixed fast taps keep exact FIFO order.
        int[] keys = {RemoteControlCore.KEY_MUTE,
                RemoteControlCore.KEY_PLAY_PAUSE,
                RemoteControlCore.KEY_MUTE};
        for (int i = 0; i < keys.length; i++) {
            core.submit(core.newCommand("tv",
                    RemoteControlCore.Kind.KEY, keys[i], 0,
                    null, 0, 0, 2_000L + i * 30L,
                    "notification", null, 10L + i),
                    2_000L + i * 30L);
        }
        for (int i = 0; i < keys.length; i++) {
            RemoteControlCore.Command c =
                    core.pollDispatch(3_000L);
            assertEquals(keys[i], c.keyCode);
            assertEquals(10L + i, c.seq);
        }
    }

    @Test public void exactQueueBypassesParityAndPowerMerge() {
        RemoteInputQueueChunk q = new RemoteInputQueueChunk();
        assertTrue(q.offerKeyExact(
                RemoteSessionChunk.KEY_PLAY_PAUSE,
                0L, 75_000L, 1L));
        assertTrue(q.offerKeyExact(
                RemoteSessionChunk.KEY_PLAY_PAUSE,
                50L, 75_000L, 2L));
        assertTrue(q.offerKeyExact(
                RemoteSessionChunk.KEY_VOLUME_MUTE,
                100L, 75_000L, 3L));
        assertTrue(q.offerKeyExact(
                RemoteSessionChunk.KEY_VOLUME_MUTE,
                150L, 75_000L, 4L));
        List<RemoteInputQueueChunk.Entry> out =
                q.drainFresh(1_000L);
        assertEquals(4, out.size());
        for (int i = 0; i < 4; i++) {
            assertEquals(i + 1L, out.get(i).seq);
            assertEquals(1, out.get(i).count);
        }
    }

    @Test public void powerDoubleTapSequencedOnStateReport() {
        RemoteControlCore.PowerTapSequencer seq =
                new RemoteControlCore.PowerTapSequencer();
        assertEquals(RemoteControlCore.PowerTapSequencer
                .Decision.SEND, seq.tap(1L, 0L));
        assertEquals(RemoteControlCore.PowerTapSequencer
                .Decision.QUEUE, seq.tap(2L, 100L));
        assertEquals(RemoteControlCore.PowerTapSequencer
                .Decision.QUEUE, seq.tap(3L, 200L));
        // No fresh state: nothing releases blind.
        assertEquals(3, seq.pendingCount());
        assertEquals(2L, seq.onStateReport(1_000L));
        assertEquals(3L, seq.onStateReport(2_000L));
        assertEquals(-1L, seq.onStateReport(3_000L));
        // Uncertain outstanding expires; the held tap
        // is returned for the honest user notice.
        seq.tap(4L, 4_000L);
        seq.tap(5L, 4_100L);
        List<Long> expired = seq.expire(80_000L, 75_000L);
        assertEquals(1, expired.size());
        assertEquals(5L, (long) expired.get(0));
        assertEquals(0, seq.pendingCount());
    }

    @Test public void batteryLineRedactedAndCounted() {
        RemoteControlCore core = new RemoteControlCore();
        core.arm(0L);
        core.noteInbound(5_000L);
        core.noteDiscoveryScan();
        core.noteLockBurst(1_200L);
        String line = core.batteryLine(10_000L);
        assertTrue(line.contains("inbound=1"));
        assertTrue(line.contains("discovery=1"));
        assertTrue(line.contains("lockBursts=1"));
        assertTrue(line.contains("lockMs=1200"));
        assertFalse(line.contains("host"));
        assertFalse(line.contains("pin"));
    }

    @Test public void noParkedOneShotOrContinuousLock()
            throws Exception {
        String core = main("RemoteControlCore.java");
        String notify = main("RemoteNotifyChunk.java");
        String grace = main("RemoteGraceChunk.java");
        String ui = main("RemoteUiChunk.java");
        for (String src : new String[]{core, notify,
                grace, ui}) {
            assertFalse(src.contains("PARKED_90S"));
            assertFalse(src.contains("EXPIRE_PARKED"));
            assertFalse(src.contains("setFgsLease"));
            assertFalse(src.contains("sendOneShot"));
            assertFalse(src.contains("oneShotParked"));
            assertFalse(src.contains("finishOneShot"));
        }
        // Slide sticks: minimize never clears dismissal.
        assertTrue(grace.contains(
                "RemoteNotifyChunk.show(ctx, tv, false)"));
        assertTrue(grace.contains("instantStopped"));
        assertTrue(notify.contains("sendKeyExact"));
        assertTrue(notify.contains("tapSeq"));
        // Burst locks only, bounded release scheduled.
        assertTrue(notify.contains("LOCK_BURST_MS"));
        assertTrue(notify.contains("releaseBurstLocks"));
    }
}
