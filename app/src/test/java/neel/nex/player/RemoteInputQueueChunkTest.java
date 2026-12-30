package neel.nex.player;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.junit.Test;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.List;

/** Any-input queue/replay: presses while disconnected /
 *  connecting / pre-ready / stale queue bounded with TTL,
 *  wake + reconnect, and replay in order on ready (Power
 *  first as WAKEUP). Queue math is pure; the RemoteUiChunk
 *  wiring is guard-read like the other remote guards. */
public class RemoteInputQueueChunkTest {

    private static final long T0 = 1_000_000L;
    private static final long TTL = 60_000L;
    private static final long POWER_TTL = 75_000L;

    private static String read(String rel) throws Exception {
        String[] candidates = {rel, "app/" + rel, "../app/" + rel};
        for (String c : candidates) {
            File f = new File(c);
            if (f.isFile()) return new String(
                    Files.readAllBytes(f.toPath()),
                    StandardCharsets.UTF_8);
        }
        fail("cannot locate " + rel);
        return "";
    }

    @Test public void orderPreservedAcrossKinds() {
        RemoteInputQueueChunk q = new RemoteInputQueueChunk();
        assertTrue(q.offerKey(RemoteUiChunk.KEY_DOWN, T0, TTL));
        assertTrue(q.offerText("hello", T0, TTL));
        assertTrue(q.offerKey(RemoteUiChunk.KEY_DEL, T0, TTL));
        assertTrue(q.offerLaunch("com.example.tv", T0, TTL));
        assertTrue(q.offerKey(RemoteUiChunk.KEY_ENTER, T0, TTL));
        List<RemoteInputQueueChunk.Entry> out =
                q.drainFresh(T0 + 1_000L);
        assertEquals(5, out.size());
        assertEquals(RemoteInputQueueChunk.TYPE_KEY,
                out.get(0).type);
        assertEquals(RemoteUiChunk.KEY_DOWN, out.get(0).keyCode);
        assertEquals(RemoteInputQueueChunk.TYPE_TEXT,
                out.get(1).type);
        assertEquals("hello", out.get(1).payload);
        assertEquals(RemoteUiChunk.KEY_DEL, out.get(2).keyCode);
        assertEquals(RemoteInputQueueChunk.TYPE_LAUNCH,
                out.get(3).type);
        assertEquals("com.example.tv", out.get(3).payload);
        assertEquals(RemoteUiChunk.KEY_ENTER, out.get(4).keyCode);
        assertEquals(0, q.size()); // drain empties
        assertTrue(q.drainFresh(T0).isEmpty());
    }

    @Test public void everyKeyKindQueues() {
        // Swipe/dpad dirs, Back/Home, mute, Enter, DEL, Power:
        // none is special-cased out of the queue.
        // Opposites separated: adjacent opposite arrows
        // net-cancel by design, so they must not sit together.
        int[] keys = {
                RemoteUiChunk.KEY_UP, RemoteUiChunk.KEY_LEFT,
                RemoteUiChunk.KEY_CENTER, RemoteUiChunk.KEY_BACK,
                RemoteUiChunk.KEY_DOWN, RemoteUiChunk.KEY_RIGHT,
                RemoteUiChunk.KEY_HOME, RemoteUiChunk.KEY_MUTE,
                RemoteUiChunk.KEY_ENTER, RemoteUiChunk.KEY_DEL,
                RemoteUiChunk.KEY_POWER,
        };
        RemoteInputQueueChunk q = new RemoteInputQueueChunk();
        for (int k : keys) {
            assertTrue(q.offerKey(k, T0,
                    k == RemoteUiChunk.KEY_POWER
                            ? POWER_TTL : TTL));
        }
        List<RemoteInputQueueChunk.Entry> out =
                q.drainFresh(T0 + TTL - 1L);
        assertEquals(keys.length, out.size());
        for (int i = 0; i < keys.length; i++) {
            assertEquals(keys[i], out.get(i).keyCode);
            assertEquals(1, out.get(i).count);
        }
    }

    @Test public void ttlExpiryIsStrictAndPowerOutlives() {
        RemoteInputQueueChunk q = new RemoteInputQueueChunk();
        assertTrue(q.offerKey(RemoteUiChunk.KEY_DOWN, T0, TTL));
        assertTrue(q.offerKey(RemoteUiChunk.KEY_POWER, T0,
                POWER_TTL));
        // At the 60s boundary the short entry is expired
        // (fresh means strictly before expiry); Power's 75s
        // entry is still fresh.
        List<RemoteInputQueueChunk.Entry> out =
                q.drainFresh(T0 + TTL);
        assertEquals(1, out.size());
        assertEquals(RemoteUiChunk.KEY_POWER, out.get(0).keyCode);
        // And Power expires at its own boundary too.
        assertTrue(q.offerKey(RemoteUiChunk.KEY_POWER, T0,
                POWER_TTL));
        assertEquals(1, q.drainFresh(T0 + POWER_TTL - 1L).size());
        assertTrue(q.offerKey(RemoteUiChunk.KEY_POWER, T0,
                POWER_TTL));
        assertTrue(q.drainFresh(T0 + POWER_TTL).isEmpty());
    }

    @Test public void expiredEntriesPrunedBeforeBound() {
        RemoteInputQueueChunk q = new RemoteInputQueueChunk();
        for (int i = 0; i < RemoteInputQueueChunk.MAX_ENTRIES;
                i++) {
            assertTrue(q.offerKey(RemoteUiChunk.KEY_HOME, T0, TTL));
        }
        // Full of expired entries: a fresh press still queues.
        assertTrue(q.offerKey(RemoteUiChunk.KEY_HOME,
                T0 + TTL, TTL));
        List<RemoteInputQueueChunk.Entry> out =
                q.drainFresh(T0 + TTL);
        assertEquals(1, out.size());
        assertEquals(RemoteUiChunk.KEY_HOME, out.get(0).keyCode);
    }

    @Test public void boundRejectsNewInsteadOfEvicting() {
        RemoteInputQueueChunk q = new RemoteInputQueueChunk();
        assertTrue(q.offerKey(RemoteUiChunk.KEY_POWER, T0,
                POWER_TTL));
        for (int i = 1; i < RemoteInputQueueChunk.MAX_ENTRIES;
                i++) {
            assertTrue(q.offerKey(RemoteUiChunk.KEY_HOME, T0, TTL));
        }
        assertEquals(RemoteInputQueueChunk.MAX_ENTRIES, q.size());
        assertFalse(q.offerKey(RemoteUiChunk.KEY_HOME, T0, TTL));
        assertFalse(q.offerText("x", T0, TTL));
        assertFalse(q.offerLaunch("com.example.tv", T0, TTL));
        // The oldest press (Power) was not evicted for them.
        List<RemoteInputQueueChunk.Entry> out =
                q.drainFresh(T0 + 1L);
        assertEquals(RemoteInputQueueChunk.MAX_ENTRIES,
                out.size());
        assertEquals(RemoteUiChunk.KEY_POWER, out.get(0).keyCode);
    }

    @Test public void volumeCoalescesConsecutiveOnly() {
        RemoteInputQueueChunk q = new RemoteInputQueueChunk();
        for (int i = 0; i < 5; i++) {
            assertTrue(q.offerKey(RemoteUiChunk.KEY_VOLUME_UP,
                    T0 + i, TTL));
        }
        assertEquals(1, q.size());
        // Opposite direction cancels one-for-one (net 3)...
        assertTrue(q.offerKey(RemoteUiChunk.KEY_VOLUME_DOWN,
                T0 + 10L, TTL));
        assertTrue(q.offerKey(RemoteUiChunk.KEY_VOLUME_DOWN,
                T0 + 11L, TTL));
        // ...and any other input breaks the run.
        assertTrue(q.offerKey(RemoteUiChunk.KEY_DOWN,
                T0 + 12L, TTL));
        assertTrue(q.offerKey(RemoteUiChunk.KEY_VOLUME_UP,
                T0 + 13L, TTL));
        List<RemoteInputQueueChunk.Entry> out =
                q.drainFresh(T0 + 20L);
        assertEquals(3, out.size());
        assertEquals(RemoteUiChunk.KEY_VOLUME_UP,
                out.get(0).keyCode);
        assertEquals(3, out.get(0).count);
        assertEquals(RemoteUiChunk.KEY_DOWN, out.get(1).keyCode);
        assertEquals(1, out.get(1).count);
        assertEquals(RemoteUiChunk.KEY_VOLUME_UP,
                out.get(2).keyCode);
        assertEquals(1, out.get(2).count);
    }

    @Test public void volumeCountCappedAndExpiryRefreshes() {
        RemoteInputQueueChunk q = new RemoteInputQueueChunk();
        for (int i = 0;
                i < RemoteInputQueueChunk.MAX_VOLUME_COUNT; i++) {
            assertTrue(q.offerKey(RemoteUiChunk.KEY_VOLUME_UP,
                    T0, TTL));
        }
        // At the cap, further repeats are refused honestly.
        assertFalse(q.offerKey(RemoteUiChunk.KEY_VOLUME_UP,
                T0, TTL));
        assertEquals(1, q.size());
        // A later repeat (under a fresh run) extends expiry to
        // the latest press, so the run outlives its first TTL.
        RemoteInputQueueChunk q2 = new RemoteInputQueueChunk();
        assertTrue(q2.offerKey(RemoteUiChunk.KEY_VOLUME_DOWN,
                T0, TTL));
        assertTrue(q2.offerKey(RemoteUiChunk.KEY_VOLUME_DOWN,
                T0 + TTL - 1L, TTL));
        List<RemoteInputQueueChunk.Entry> out =
                q2.drainFresh(T0 + TTL + 1L);
        assertEquals(1, out.size());
        assertEquals(2, out.get(0).count);
    }

    @Test public void volumeCoalesceAcceptedWhenFull() {
        RemoteInputQueueChunk q = new RemoteInputQueueChunk();
        for (int i = 0;
                i < RemoteInputQueueChunk.MAX_ENTRIES - 1; i++) {
            assertTrue(q.offerKey(RemoteUiChunk.KEY_HOME, T0, TTL));
        }
        assertTrue(q.offerKey(RemoteUiChunk.KEY_VOLUME_UP,
                T0, TTL));
        assertEquals(RemoteInputQueueChunk.MAX_ENTRIES, q.size());
        // No new entry needed, so the repeat still lands.
        assertTrue(q.offerKey(RemoteUiChunk.KEY_VOLUME_UP,
                T0, TTL));
        assertFalse(q.offerKey(RemoteUiChunk.KEY_HOME, T0, TTL));
        List<RemoteInputQueueChunk.Entry> out =
                q.drainFresh(T0 + 1L);
        assertEquals(2,
                out.get(out.size() - 1).count);
    }

    @Test public void invalidOffersRejected() {
        RemoteInputQueueChunk q = new RemoteInputQueueChunk();
        assertFalse(q.offerKey(0, T0, TTL));
        assertFalse(q.offerKey(-1, T0, TTL));
        assertFalse(q.offerKey(RemoteUiChunk.KEY_DOWN, T0, 0L));
        assertFalse(q.offerText(null, T0, TTL));
        assertFalse(q.offerText("", T0, TTL));
        assertFalse(q.offerLaunch(null, T0, TTL));
        assertFalse(q.offerLaunch("", T0, TTL));
        assertEquals(0, q.size());
    }

    @Test public void clearDropsEverything() {
        RemoteInputQueueChunk q = new RemoteInputQueueChunk();
        assertTrue(q.offerKey(RemoteUiChunk.KEY_POWER, T0,
                POWER_TTL));
        assertTrue(q.offerText("secret", T0, TTL));
        q.clear();
        assertEquals(0, q.size());
        assertTrue(q.drainFresh(T0).isEmpty());
        assertTrue(q.snapshot().isEmpty());
    }

    @Test public void requeueFrontPreservesOrderAndExpiry() {
        RemoteInputQueueChunk q = new RemoteInputQueueChunk();
        assertTrue(q.offerKey(RemoteUiChunk.KEY_DOWN, T0, TTL));
        assertTrue(q.offerText("hi", T0, TTL));
        List<RemoteInputQueueChunk.Entry> drained =
                q.drainFresh(T0 + 1L);
        // New input queued while replay was failing goes
        // behind the undelivered remainder.
        assertTrue(q.offerKey(RemoteUiChunk.KEY_HOME,
                T0 + 2L, TTL));
        assertEquals(2, q.requeueFront(drained));
        List<RemoteInputQueueChunk.Entry> out =
                q.drainFresh(T0 + 3L);
        assertEquals(3, out.size());
        assertEquals(RemoteUiChunk.KEY_DOWN, out.get(0).keyCode);
        assertEquals("hi", out.get(1).payload);
        assertEquals(RemoteUiChunk.KEY_HOME, out.get(2).keyCode);
        // Original expiry kept: requeued entries still expire
        // on their first-press schedule.
        assertEquals(2, q.requeueFront(Arrays.asList(
                drained.get(0), drained.get(1))));
        assertTrue(q.drainFresh(T0 + TTL).isEmpty());
    }

    @Test public void requeueFrontBounded() {
        RemoteInputQueueChunk q = new RemoteInputQueueChunk();
        for (int i = 0; i < RemoteInputQueueChunk.MAX_ENTRIES;
                i++) {
            assertTrue(q.offerKey(RemoteUiChunk.KEY_HOME, T0, TTL));
        }
        List<RemoteInputQueueChunk.Entry> drained =
                q.drainFresh(T0 + 1L);
        assertTrue(q.offerKey(RemoteUiChunk.KEY_HOME, T0, TTL));
        int requeued = q.requeueFront(drained);
        assertEquals(RemoteInputQueueChunk.MAX_ENTRIES - 1,
                requeued);
        assertEquals(RemoteInputQueueChunk.MAX_ENTRIES, q.size());
    }

    @Test public void snapshotIsIsolatedCopy() {
        RemoteInputQueueChunk q = new RemoteInputQueueChunk();
        assertTrue(q.offerKey(RemoteUiChunk.KEY_VOLUME_UP,
                T0, TTL));
        List<RemoteInputQueueChunk.Entry> snap = q.snapshot();
        snap.get(0).count = 99;
        snap.get(0).expiresAt = 0L;
        List<RemoteInputQueueChunk.Entry> out =
                q.drainFresh(T0 + 1L);
        assertEquals(1, out.get(0).count);
    }


    @Test public void arrowDelCoalesceCapsAndOppositeCancels() {
        RemoteInputQueueChunk q = new RemoteInputQueueChunk();
        for (int i = 0; i < RemoteInputQueueChunk.MAX_ARROW_COUNT;
                i++) {
            assertTrue(q.offerKey(RemoteUiChunk.KEY_DOWN, T0, TTL));
        }
        assertFalse(q.offerKey(RemoteUiChunk.KEY_DOWN, T0, TTL));
        assertEquals(1, q.size());
        // Opposite cancels one, freeing cap room again.
        assertTrue(q.offerKey(RemoteUiChunk.KEY_UP, T0, TTL));
        assertTrue(q.offerKey(RemoteUiChunk.KEY_DOWN, T0, TTL));
        List<RemoteInputQueueChunk.Entry> out =
                q.drainFresh(T0 + 1L);
        assertEquals(1, out.size());
        assertEquals(RemoteInputQueueChunk.MAX_ARROW_COUNT,
                out.get(0).count);
        // Full cancellation removes the entry entirely.
        assertTrue(q.offerKey(RemoteUiChunk.KEY_LEFT, T0, TTL));
        assertTrue(q.offerKey(RemoteUiChunk.KEY_RIGHT, T0, TTL));
        assertEquals(0, q.size());
        // DEL coalesces to its own cap.
        for (int i = 0; i < RemoteInputQueueChunk.MAX_DEL_COUNT;
                i++) {
            assertTrue(q.offerKey(RemoteUiChunk.KEY_DEL, T0, TTL));
        }
        assertFalse(q.offerKey(RemoteUiChunk.KEY_DEL, T0, TTL));
        assertEquals(1, q.size());
    }

    @Test public void muteParityAndPowerCoalesce() {
        RemoteInputQueueChunk q = new RemoteInputQueueChunk();
        assertTrue(q.offerKey(RemoteUiChunk.KEY_MUTE, T0, TTL));
        assertTrue(q.offerKey(RemoteUiChunk.KEY_MUTE, T0, TTL));
        assertEquals(0, q.size());
        assertTrue(q.offerKey(RemoteUiChunk.KEY_POWER, T0,
                POWER_TTL));
        assertTrue(q.offerKey(RemoteUiChunk.KEY_HOME, T0, TTL));
        // Second Power coalesces into the first, not a toggle.
        assertTrue(q.offerKey(RemoteUiChunk.KEY_POWER, T0,
                POWER_TTL));
        assertEquals(2, q.size());
    }

    @Test public void textDiffsSequentialAndLatestLaunchWins() {
        RemoteInputQueueChunk q = new RemoteInputQueueChunk();
        // AF: diffs stay in press order (these two are not
        // contiguous appends, so no coalescing).
        assertTrue(q.offerText("hel", T0, TTL));
        assertTrue(q.offerText("hello", T0, TTL));
        assertEquals(2, q.size());
        StringBuilder big = new StringBuilder();
        for (int i = 0; i < RemoteInputQueueChunk.MAX_TEXT_CHARS;
                i++) big.append('x');
        // Oversize diff refused; queued text untouched.
        StringBuilder over = new StringBuilder(big);
        over.append('x');
        assertFalse(q.offerText(over.toString(), T0, TTL));
        assertTrue(q.offerLaunch("com.example.one", T0, TTL));
        assertTrue(q.offerKey(RemoteUiChunk.KEY_HOME, T0, TTL));
        assertTrue(q.offerLaunch("com.example.two", T0, TTL));
        List<RemoteInputQueueChunk.Entry> out =
                q.drainFresh(T0 + 1L);
        assertEquals(4, out.size());
        assertEquals("hel", out.get(0).payload);
        assertEquals("hello", out.get(1).payload);
        assertEquals(RemoteUiChunk.KEY_HOME, out.get(2).keyCode);
        assertEquals("com.example.two", out.get(3).payload);
    }

    @Test public void uiWiringQueuesWakesAndReplays()
            throws Exception {
        String ui = read(
                "src/main/java/neel/nex/player/RemoteUiChunk.java");
        // Any-input queue is the replay source of truth, with
        // the pending* mirrors kept in sync for the retry
        // fast path (existing guard names).
        assertTrue(ui.contains("RemoteInputQueueChunk inputQueue"));
        assertTrue(ui.contains("pendingPowerUntil"));
        assertTrue(ui.contains("pendingEnterUntil"));
        assertTrue(ui.contains("pendingLaunchPkg"));
        assertTrue(ui.contains("syncIntentMirrors()"));
        // Every input kind queues through wake + reconnect.
        assertTrue(ui.contains("queueKeyAndWake(keyCode)"));
        assertTrue(ui.contains("queueTextAndWake(capped, sel[0], sel[1])"));
        assertTrue(ui.contains("queueLaunchAndWake(pkg)"));
        assertTrue(ui.contains("wakeAndReconnect(tv)"));
        assertTrue(ui.contains("wake(tv);"));
        assertTrue(ui.contains("kickReconnect();"));
        // Power TTL longer than the rest.
        assertTrue(ui.contains("POWER_INTENT_TTL_MS = 75_000L"));
        assertTrue(ui.contains("INTENT_TTL_MS = 60_000L"));
        // Replay on ready, Power first as WAKEUP.
        assertTrue(ui.contains("deliverIntents(session)"));
        assertTrue(ui.contains("inputQueue.drainFresh("));
        assertTrue(ui.contains("s.sendKey(KEY_WAKEUP, DIR_SHORT)"));
        assertTrue(ui.contains("inputQueue.requeueFront("));
        // Cleared on disconnect/shutdown/TV change.
        assertTrue(ui.contains("inputQueue.clear()"));
        assertTrue(ui.contains("clearIntents()"));
        // No host/IP logging added on the queue path.
        String queue = read("src/main/java/neel/nex/player/"
                + "RemoteInputQueueChunk.java");
        assertFalse(queue.contains("NexLog"));
        assertFalse(queue.contains("android.util.Log"));
    }
}
