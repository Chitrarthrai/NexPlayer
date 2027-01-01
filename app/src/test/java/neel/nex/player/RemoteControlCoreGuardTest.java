package neel.nex.player;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

/** Guard: RemoteControlCore policy + TextSequencer.
 *  Pure JVM, virtual time everywhere. */
public class RemoteControlCoreGuardTest {

    private static RemoteControlCore coreReady(long t) {
        RemoteControlCore core = new RemoteControlCore();
        core.beginEpoch(t);
        core.markReady(t);
        return core;
    }

    private static RemoteControlCore.Command key(
            RemoteControlCore core, int keyCode, long t) {
        RemoteControlCore.Command c = core.newCommand(
                "tv", RemoteControlCore.Kind.KEY, keyCode,
                3, null, 0, 0, t, "test", null);
        core.submit(c, t);
        return c;
    }

    @Test public void suspectGateBlocksWrite() {
        RemoteControlCore core = coreReady(1_000L);
        assertFalse(core.suspect(8_499L));
        assertTrue(core.suspect(8_500L));
        RemoteControlCore.Command c = core.newCommand(
                "tv", RemoteControlCore.Kind.KEY, 85, 3,
                null, 0, 0, 9_000L, "test", null);
        assertEquals(RemoteControlCore.Decision.QUEUE,
                core.submit(c, 9_000L));
    }

    @Test public void leaseArmedHeldNoParkedExpiry() {
        RemoteControlCore core = coreReady(1_000L);
        core.arm(1_000L);
        core.setPadSessionHeld(true, 1_000L);
        core.noteInbound(86_000L);
        assertTrue(core.leaseAlive(90_999L));
        // No 90s parked expiry while armed+held+fresh.
        core.noteInbound(200_000L);
        assertTrue(core.leaseAlive(200_000L));
        // Ping stale still kills warmth (suspect gate).
        RemoteControlCore core2 = coreReady(1_000L);
        core2.arm(1_000L);
        core2.setPadSessionHeld(true, 1_000L);
        assertFalse(core2.leaseAlive(9_000L));
        // Disarm stops immediately.
        core.disarm(RemoteControlCore.DisarmReason.BACK,
                201_000L);
        assertFalse(core.leaseAlive(201_000L));
    }

    @Test public void epochStaleReceiptDropped() {
        RemoteControlCore core = coreReady(0L);
        RemoteControlCore.Command c = key(core, 85, 0L);
        core.takeForWrite(c);
        long oldEpoch = core.epoch();
        core.beginEpoch(10L);
        core.markWritten(c.id, oldEpoch, 11L);
        // BX: flushed frame is WRITTEN even if epoch moved.
        assertEquals(RemoteControlCore.Outcome.WRITTEN,
                c.outcome);
    }

    @Test public void uncertainNeverRequeued() {
        RemoteControlCore core = coreReady(0L);
        RemoteControlCore.Command c = key(core, 85, 0L);
        core.takeForWrite(c);
        core.markUncertain(c.id, core.epoch(), 5L);
        assertEquals(RemoteControlCore.Outcome.UNCERTAIN,
                c.outcome);
        assertFalse(core.markUnwritten(c.id, core.epoch(),
                6L));
        assertEquals(0, core.queueDepth());
    }

    @Test public void doubleTapNeverParityCancels() {
        // Tap sensitivity: a fast double Play/Pause is two
        // explicit toggles — both queue, FIFO, neither
        // cancels the other at any spacing.
        RemoteControlCore core = coreReady(0L);
        RemoteControlCore.Command a = key(core, 85, 0L);
        RemoteControlCore.Command b = key(core, 85, 50L);
        assertEquals(RemoteControlCore.Outcome.QUEUED,
                a.outcome);
        assertEquals(RemoteControlCore.Outcome.QUEUED,
                b.outcome);
        assertEquals(2, core.queueDepth());
        assertEquals(a.id, core.pollDispatch(60L).id);
        assertEquals(b.id, core.pollDispatch(60L).id);
    }

    @Test public void arrowAndVolumeNetting() {
        RemoteControlCore core = coreReady(0L);
        RemoteControlCore.Command left = key(core, 21, 0L);
        key(core, 22, 10L);
        assertEquals(
                RemoteControlCore.Outcome.PARITY_CANCELLED,
                left.outcome);
        RemoteControlCore core2 = coreReady(0L);
        RemoteControlCore.Command up = key(core2, 24, 0L);
        key(core2, 24, 100L);
        key(core2, 25, 200L);
        assertEquals(1, up.count);
        assertEquals(1, core2.queueDepth());
    }

    @Test public void ttlExpiryAtDequeue() {
        RemoteControlCore core = new RemoteControlCore();
        core.beginEpoch(0L);
        RemoteControlCore.Command arrow = key(core, 21, 0L);
        assertNull(core.pollDispatch(900L));
        assertEquals(RemoteControlCore.Outcome.EXPIRED,
                arrow.outcome);
    }

    @Test public void requeueOnceThenUnwritten() {
        RemoteControlCore core = coreReady(0L);
        RemoteControlCore.Command c = key(core, 4, 0L);
        core.takeForWrite(c);
        // BX: terminal UNWRITTEN, caller requeues intent
        // once as a fresh command; no core-queue zombie.
        assertTrue(core.markUnwritten(c.id, core.epoch(),
                10L));
        assertNull(core.pollDispatch(20L));
        assertFalse(core.markUnwritten(c.id, core.epoch(),
                30L));
        assertEquals(RemoteControlCore.Outcome.UNWRITTEN,
                c.outcome);
    }

    @Test public void writtenToggleNeverRetried() {
        RemoteControlCore core = coreReady(0L);
        RemoteControlCore.Command c = key(core, 85, 0L);
        core.takeForWrite(c);
        core.markWritten(c.id, core.epoch(), 5L);
        assertFalse(core.markUnwritten(c.id, core.epoch(),
                6L));
        assertEquals(RemoteControlCore.Outcome.WRITTEN,
                c.outcome);
        assertEquals(0, core.queueDepth());
    }

    @Test public void backoffAndPhaseDeadlines() {
        assertTrue(RemoteControlCore.backoffMs(0) < 500L);
        assertTrue(RemoteControlCore.backoffMs(1)
                > RemoteControlCore.backoffMs(0));
        assertTrue(RemoteControlCore.backoffMs(9) < 2_200L);
        assertEquals(2_500L, RemoteControlCore
                .phaseDeadlineMs(
                        RemoteControlCore.Phase.TCP, false));
        assertEquals(20_000L, RemoteControlCore
                .phaseDeadlineMs(
                        RemoteControlCore.Phase.TCP, true));
    }

    @Test public void logRedactsPayload() {
        RemoteControlCore core = coreReady(0L);
        final List<String> lines = new ArrayList<>();
        core.setLogSink(new RemoteControlCore.LogSink() {
            @Override public void log(String line) {
                lines.add(line);
            }
        });
        RemoteControlCore.Command c = core.newCommand(
                "secret-host", RemoteControlCore.Kind.TEXT,
                0, 3, "hunter2 typed text", 0, 0, 0L,
                "pad", null);
        core.submit(c, 0L);
        core.takeForWrite(c);
        core.markWritten(c.id, core.epoch(), 5L);
        assertEquals(1, lines.size());
        assertFalse(lines.get(0).contains("hunter2"));
        assertFalse(lines.get(0).contains("secret-host"));
        assertTrue(lines.get(0).contains("out=WRITTEN"));
    }

    @Test public void stateTransitions() {
        RemoteControlCore core = new RemoteControlCore();
        assertEquals(RemoteControlCore.State.IDLE,
                core.state());
        core.beginEpoch(0L);
        assertEquals(RemoteControlCore.State.CONNECTING,
                core.state());
        core.markReady(10L);
        assertEquals(RemoteControlCore.State.READY,
                core.state());
        assertTrue(core.suspect(8_000L));
        core.noteInbound(8_100L);
        assertFalse(core.suspect(8_100L));
    }

    // ---- TextSequencer ----

    private static String opKinds(
            List<RemoteTextSequencer.Op> ops) {
        StringBuilder b = new StringBuilder();
        for (RemoteTextSequencer.Op op : ops) {
            if (b.length() > 0) b.append(',');
            b.append(op.kind);
            if (op.kind
                    == RemoteTextSequencer.OpKind.TEXT) {
                b.append(':').append(op.text);
            }
            if (op.kind
                    == RemoteTextSequencer.OpKind.DEL) {
                b.append(':').append(op.count);
            }
        }
        return b.toString();
    }

    @Test public void spaceInsideBatchText() {
        assertEquals("TEXT:hello world",
                opKinds(RemoteTextSequencer.planEdit(
                        "", "hello world")));
        assertEquals("TEXT: ",
                opKinds(RemoteTextSequencer.planEdit(
                        "a", "a ")));
        // CT cursor/mid replacement: full resync.
        assertEquals("DEL:6,TEXT:naxruto",
                opKinds(RemoteTextSequencer.planEdit(
                        "naruto", "naxruto")));
        // CT suggestion bhsi -> bhai: DEL whole known
        // mirror, batch full text, no bhsiai extra.
        assertEquals("DEL:4,TEXT:bhai",
                opKinds(RemoteTextSequencer.planEdit(
                        "bhsi", "bhai")));
        // Echo-adopted extra letters are known mirror:
        // next replacement deletes all of them.
        assertEquals("DEL:6,TEXT:bha",
                opKinds(RemoteTextSequencer.planEdit(
                        "bhsiai", "bha")));
        // Delete to empty: DEL only, capped at mirror.
        assertEquals("DEL:2",
                opKinds(RemoteTextSequencer.planEdit(
                        "ki", "")));
    }

    @Test public void trailingAndDoubleSpace() {
        assertEquals("TEXT:a  ",
                opKinds(RemoteTextSequencer.planEdit(
                        "", "a  ")));
        RemoteTextSequencer seq = new RemoteTextSequencer();
        seq.reset("a");
        RemoteTextSequencer.Transaction tx =
                seq.submit("a ", -1, -1);
        assertNotNull(tx);
        seq.completeWritten(tx.id);
        assertEquals("a ", seq.ackedBase());
        assertEquals("a ", seq.provisional());
        RemoteTextSequencer.EchoResult r = seq.onEcho("a ");
        assertEquals(RemoteTextSequencer.EchoAction
                .CONFIRMED, r.action);
        assertEquals("a ", seq.ackedBase());
    }

    @Test public void composingCommitOnly() {
        RemoteTextSequencer seq = new RemoteTextSequencer();
        seq.reset("");
        // "teh" composing: nothing mirrored yet.
        assertNull(seq.submit("teh", 0, 3));
        // Committed autocorrect "the " mirrors as text.
        RemoteTextSequencer.Transaction tx =
                seq.submit("the ", -1, -1);
        assertNotNull(tx);
        assertEquals("TEXT:the ", opKinds(tx.ops));
    }

    @Test public void echoDivergenceAdopts() {
        RemoteTextSequencer seq = new RemoteTextSequencer();
        seq.reset("hello");
        RemoteTextSequencer.Transaction tx =
                seq.submit("hello ", -1, -1);
        assertNotNull(tx);
        seq.completeWritten(tx.id);
        RemoteTextSequencer.EchoResult r =
                seq.onEcho("hello");
        assertEquals(RemoteTextSequencer.EchoAction
                .ADOPT_ECHO, r.action);
        assertEquals("hello", seq.provisional());
    }

    @Test public void counterStampedAtWriteWordSpace() {
        RemoteTextSequencer seq = new RemoteTextSequencer();
        seq.reset("");
        RemoteTextSequencer.Transaction tx =
                seq.submit("word ", -1, -1);
        assertNotNull(tx);
        assertFalse(tx.countersStamped);
        // Counters advance between plan and write; stamp
        // reads the live pair at write time.
        tx.stampCountersAtWrite(7, 9);
        assertTrue(tx.countersStamped);
        assertEquals(7, tx.imeCounter);
        assertEquals(9, tx.fieldCounter);
        assertEquals("TEXT:word ", opKinds(tx.ops));
    }

    @Test public void spaceThenBackspaceOrdering() {
        RemoteTextSequencer seq = new RemoteTextSequencer();
        seq.reset("");
        RemoteTextSequencer.Transaction tx1 =
                seq.submit("a ", -1, -1);
        assertNotNull(tx1);
        // Backspace while in flight: held, planned after.
        assertNull(seq.submit("a", -1, -1));
        RemoteTextSequencer.Transaction tx2 =
                seq.completeWritten(tx1.id);
        // Echo confirms space, then DEL transaction.
        seq.onEcho("a ");
        if (tx2 == null) {
            tx2 = seq.submit("a", -1, -1);
        }
        assertNotNull(tx2);
        assertTrue(opKinds(tx2.ops).contains("DEL:1"));
    }

    @Test public void oneEditInFlightLatestWins() {
        RemoteTextSequencer seq = new RemoteTextSequencer();
        seq.reset("");
        RemoteTextSequencer.Transaction tx1 =
                seq.submit("a", -1, -1);
        assertNotNull(tx1);
        assertNull(seq.submit("ab", -1, -1));
        assertNull(seq.submit("abc", -1, -1));
        RemoteTextSequencer.Transaction tx2 =
                seq.completeWritten(tx1.id);
        assertNotNull(tx2);
        assertEquals("abc", tx2.targetText);
    }
}
