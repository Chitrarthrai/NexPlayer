package neel.nex.player;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.junit.Test;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;

/** Tap sensitivity: notification Power/Play-Pause/Mute
 *  fast + double taps register exactly once each, in
 *  order, no debounce/parity/cap. Pure JVM. */
public class RemoteTapSensitivityGuardTest {

    private static RemoteControlCore.Command submit(
            RemoteControlCore core, int keyCode, long t) {
        RemoteControlCore.Command c = core.newCommand(
                "tv", RemoteControlCore.Kind.KEY, keyCode,
                3, null, 0, 0, t, "notification", null);
        core.submit(c, t);
        return c;
    }

    @Test public void coreRapidRepeatedTapsAllKeptFifo() {
        RemoteControlCore core = new RemoteControlCore();
        core.beginEpoch(0L);
        // Cold/connecting: 10 Play taps 30ms apart.
        List<Long> ids = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            ids.add(submit(core,
                    RemoteControlCore.KEY_PLAY_PAUSE,
                    i * 30L).id);
        }
        assertEquals(10, core.queueDepth());
        for (long id : ids) {
            assertEquals(id, core.pollDispatch(300L).id);
        }
        assertEquals(0, core.queueDepth());
    }

    @Test public void coreMixedDoubleTapsKeepOrder() {
        RemoteControlCore core = new RemoteControlCore();
        core.beginEpoch(0L);
        core.markReady(0L);
        int[] taps = {
                RemoteControlCore.KEY_PLAY_PAUSE,
                RemoteControlCore.KEY_PLAY_PAUSE,
                RemoteControlCore.KEY_MUTE,
                RemoteControlCore.KEY_MUTE,
                RemoteControlCore.KEY_PLAY_PAUSE,
        };
        for (int i = 0; i < taps.length; i++) {
            submit(core, taps[i], i * 40L);
        }
        assertEquals(taps.length, core.queueDepth());
        for (int tap : taps) {
            assertEquals(tap,
                    core.pollDispatch(200L).keyCode);
        }
    }

    @Test public void coreToggleTtlSurvivesSlowWake() {
        // Notification taps: 75s reconnect TTL (seq path).
        RemoteControlCore core = new RemoteControlCore();
        RemoteControlCore.Command c = core.newCommand(
                "tv", RemoteControlCore.Kind.KEY,
                RemoteControlCore.KEY_PLAY_PAUSE, 3, null,
                0, 0, 0L, "notification", null, 1L);
        assertEquals(75_000L, c.deadlineMs - c.createdAtMs);
        assertEquals(75_000L, RemoteControlCore.ttlFor(
                RemoteControlCore.Kind.POWER,
                RemoteControlCore.KEY_POWER));
    }

    @Test public void coreUncertainPowerNeverBlindRetried() {
        // Safety kept: written-unknown Power is terminal
        // UNCERTAIN, never requeued — while the NEXT
        // explicit tap still queues as its own command.
        RemoteControlCore core = new RemoteControlCore();
        core.beginEpoch(0L);
        core.markReady(0L);
        RemoteControlCore.Command p = core.newCommand(
                "tv", RemoteControlCore.Kind.POWER,
                RemoteControlCore.KEY_POWER, 3, null, 0, 0,
                0L, "notification", null);
        core.submit(p, 0L);
        core.takeForWrite(p);
        core.markUncertain(p.id, core.epoch(), 10L);
        assertEquals(RemoteControlCore.Outcome.UNCERTAIN,
                p.outcome);
        assertFalse(core.markUnwritten(p.id, core.epoch(),
                20L));
        assertEquals(0, core.queueDepth());
        RemoteControlCore.Command next = core.newCommand(
                "tv", RemoteControlCore.Kind.POWER,
                RemoteControlCore.KEY_POWER, 3, null, 0, 0,
                30L, "notification", null);
        core.submit(next, 30L);
        assertEquals(1, core.queueDepth());
    }

    @Test public void exactQueueRapidTapsLossless() {
        RemoteInputQueueChunk q = new RemoteInputQueueChunk();
        for (int i = 0; i < 12; i++) {
            assertTrue(q.offerKeyExact(
                    RemoteUiChunk.KEY_PLAY_PAUSE,
                    i * 30L, 75_000L, i + 1L));
        }
        assertEquals(12, q.size());
    }

    @Test public void noFadeRepostEatsBurstTap()
            throws Exception {
        String n = read("src/main/java/neel/nex/player/"
                + "RemoteNotifyChunk.java");
        assertFalse(n.contains("fadeTap"));
        assertFalse(n.contains("shouldRepostFade"));
    }

    @Test public void pendingIntentIdentityStable()
            throws Exception {
        String n = read(
                "src/main/java/neel/nex/player/"
                        + "RemoteNotifyChunk.java");
        // Distinct request code per key, immutable,
        // update-in-place: a repost can never cancel or
        // cross-wire another button's tap.
        assertTrue(n.contains("0x524d55 + req"));
        assertTrue(n.contains("FLAG_UPDATE_CURRENT"));
        assertTrue(n.contains("FLAG_IMMUTABLE"));
        assertFalse(n.contains("FLAG_CANCEL_CURRENT"));
        assertFalse(n.contains("FLAG_ONE_SHOT"));
    }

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
}
