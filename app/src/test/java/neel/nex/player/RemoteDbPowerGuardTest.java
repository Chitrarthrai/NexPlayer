package neel.nex.player;

import org.junit.Test;
import static org.junit.Assert.*;
import java.nio.file.*;
import java.util.*;

/** DB target-state Power: sequencer single ownership,
 *  pure report-vs-target decisions, fresh-only verify,
 *  replay hygiene. */
public class RemoteDbPowerGuardTest {
    static String read(String p) throws Exception {
        return new String(Files.readAllBytes(
                Paths.get(p)), "UTF-8");
    }

    private static RemoteControlCore.PowerTapSequencer
            seq() {
        return new RemoteControlCore.PowerTapSequencer();
    }

    @Test public void baseTargetAndPureDecision() {
        assertFalse(RemoteUiChunk.powerBaseTargetOn(true));
        assertTrue(RemoteUiChunk.powerBaseTargetOn(false));
        assertTrue(RemoteUiChunk.powerBaseTargetOn(null));
        // report == target: no toggle, either way.
        assertEquals(0, RemoteUiChunk.powerTargetKey(
                true, true));
        assertEquals(0, RemoteUiChunk.powerTargetKey(
                false, false));
        // report != target: POWER, either way. No
        // elapsed/attempt-failed WAKEUP downgrade.
        assertEquals(RemoteUiChunk.KEY_POWER,
                RemoteUiChunk.powerTargetKey(false, true));
        assertEquals(RemoteUiChunk.KEY_POWER,
                RemoteUiChunk.powerTargetKey(true, false));
        // unknown: WAKEUP toward ON, never POWER;
        // no key toward OFF (quiet reconnect elicits).
        assertEquals(RemoteUiChunk.KEY_WAKEUP,
                RemoteUiChunk.powerTargetKey(null, true));
        assertEquals(0, RemoteUiChunk.powerTargetKey(
                null, false));
    }

    @Test public void freshVerifyOnlyNoLongGrace() {
        assertTrue(RemoteUiChunk.powerVerifyShouldPower(
                false, true, true));
        // Stale still-off never toggles (BR relock).
        assertFalse(RemoteUiChunk.powerVerifyShouldPower(
                false, false, true));
        // Unknown never toggles, fresh or not.
        assertFalse(RemoteUiChunk.powerVerifyShouldPower(
                null, true, true));
        assertFalse(RemoteUiChunk.powerVerifyShouldPower(
                null, false, true));
        // Satisfied target never toggles.
        assertFalse(RemoteUiChunk.powerVerifyShouldPower(
                true, true, true));
    }

    @Test public void doubleTapTargetsChainBothWays() {
        // Proven-on double tap: OFF then ON.
        RemoteControlCore.PowerTapSequencer s = seq();
        assertEquals(RemoteControlCore.PowerTapSequencer
                .Decision.SEND, s.tap(-1L, false, 0L));
        assertFalse(s.outstanding().targetOn);
        assertEquals(RemoteControlCore.PowerTapSequencer
                .Decision.QUEUE, s.tap(7L, false, 100L));
        s.markAwaitingReport(-1L);
        RemoteControlCore.PowerTapSequencer.ReportResult r =
                s.onFreshReport(false, 1_000L);
        assertEquals(RemoteControlCore.PowerTapSequencer
                .ReportAction.RELEASE, r.action);
        assertEquals(7L, r.release.seq);
        assertTrue(r.release.targetOn);
        // DC known-off double tap: second coalesces
        // as re-kick, never queued OFF flip.
        RemoteControlCore.PowerTapSequencer s2 = seq();
        s2.tap(1L, true, 0L);
        assertEquals(RemoteControlCore.PowerTapSequencer
                .Decision.COALESCE, s2.tap(-2L, true, 100L));
        s2.markAwaitingReport(1L);
        r = s2.onFreshReport(true, 1_000L);
        assertNull(r.release);
    }

    @Test public void dedupeSameSeqExactlyOnce() {
        RemoteControlCore.PowerTapSequencer s = seq();
        assertEquals(RemoteControlCore.PowerTapSequencer
                .Decision.SEND, s.tap(5L, true, 0L));
        assertEquals(RemoteControlCore.PowerTapSequencer
                .Decision.DUPLICATE, s.tap(5L, true, 10L));
        assertEquals(1, s.pendingCount());
        // Remembered across clear (disconnect/TV change).
        s.clear();
        assertEquals(RemoteControlCore.PowerTapSequencer
                .Decision.DUPLICATE, s.tap(5L, true, 20L));
        assertEquals(0, s.pendingCount());
    }

    @Test public void freshReportClearsOnlyExecuted() {
        RemoteControlCore.PowerTapSequencer s = seq();
        s.tap(1L, false, 0L);
        s.tap(2L, false, 100L);
        // Pending intent consumes the report at replay;
        // a report must not clear/release past it.
        RemoteControlCore.PowerTapSequencer.ReportResult r =
                s.onFreshReport(true, 500L);
        assertEquals(RemoteControlCore.PowerTapSequencer
                .ReportAction.NONE, r.action);
        assertEquals(1L, s.outstanding().seq);
        // Awaiting verify, still off: timed verify
        // decides, report alone does not clear.
        s.markAwaitingVerify(1L);
        r = s.onFreshReport(true, 600L);
        assertEquals(RemoteControlCore.PowerTapSequencer
                .ReportAction.NONE, r.action);
        assertEquals(1L, s.outstanding().seq);
        // Awaiting verify, satisfied: clears + releases.
        r = s.onFreshReport(false, 700L);
        assertEquals(2L, r.release.seq);
        // Awaiting report: any fresh report clears.
        s.markAwaitingReport(2L);
        r = s.onFreshReport(true, 800L);
        assertEquals(RemoteControlCore.PowerTapSequencer
                .ReportAction.RELEASE, r.action);
        assertNull(r.release);
        assertEquals(0, s.pendingCount());
    }

    @Test public void ownAgeExpiryAndPendingIntentTtl() {
        RemoteControlCore.PowerTapSequencer s = seq();
        s.tap(1L, false, 0L);         // pending intent
        s.tap(2L, false, 19_000L);    // queued tap
        // At 20.5s the queued tap is only 1.5s old: it
        // must not expire with the outstanding intent,
        // and the pending intent lives its 75s TTL.
        RemoteControlCore.PowerTapSequencer.ExpireResult e =
                s.expire(20_500L, 20_000L, 75_000L);
        assertTrue(e.expired.isEmpty());
        assertEquals(2, s.pendingCount());
        // Queued tap expires on its own age at 39s+.
        e = s.expire(39_500L, 20_000L, 75_000L);
        assertEquals(Arrays.asList(2L), e.expired);
        assertEquals(1, s.pendingCount());
        // Pending intent expires at its intent TTL.
        e = s.expire(75_500L, 20_000L, 75_000L);
        assertEquals(Arrays.asList(1L), e.expired);
        assertEquals(1L, e.expiredOutstandingSeq);
        assertEquals(0, s.pendingCount());
    }

    @Test public void executedExpiryGatesQueuedTap() {
        RemoteControlCore.PowerTapSequencer s = seq();
        s.tap(1L, false, 0L);
        s.markAwaitingReport(1L);
        s.tap(2L, false, 19_000L);
        // Executed intent expires with no fresh report:
        // queued tap is NOT released blind.
        RemoteControlCore.PowerTapSequencer.ExpireResult e =
                s.expire(20_500L, 20_000L, 75_000L);
        assertNull(e.release);
        assertEquals(1, s.pendingCount());
        // A fresh report then releases it, target kept.
        RemoteControlCore.PowerTapSequencer.ReportResult r =
                s.onFreshReport(false, 21_000L);
        assertEquals(2L, r.release.seq);
        assertTrue(r.release.targetOn);
    }

    @Test public void refusedIntentFlipsQueuedTargets() {
        RemoteControlCore.PowerTapSequencer s = seq();
        s.tap(1L, false, 0L);   // target OFF, refused
        s.tap(2L, false, 100L); // chained target ON
        RemoteControlCore.PowerTapSequencer.Entry next =
                s.completeOutstanding(1L, false);
        assertEquals(2L, next.seq);
        // First toggle never happened, so the second
        // press targets OFF again, not ON.
        assertFalse(next.targetOn);
    }

    @Test public void queuePreservesSeqAndTarget() {
        RemoteInputQueueChunk q =
                new RemoteInputQueueChunk();
        assertTrue(q.offerPower(9L, true, 0L, 75_000L));
        // Duplicate requeue of the same intent refused.
        assertFalse(q.offerPower(9L, true, 10L, 75_000L));
        List<RemoteInputQueueChunk.Entry> out =
                q.drainFresh(1_000L);
        assertEquals(1, out.size());
        assertEquals(9L, out.get(0).seq);
        assertTrue(out.get(0).targetOn);
        // Requeue preserves seq/target/expiry, and a
        // second requeue of the same seq dedupes.
        assertEquals(1, q.requeueFront(out));
        assertEquals(0, q.requeueFront(out));
        List<RemoteInputQueueChunk.Entry> snap =
                q.snapshot();
        assertEquals(1, snap.size());
        assertEquals(9L, snap.get(0).seq);
        assertTrue(snap.get(0).targetOn);
        assertTrue(q.removeSeq(9L));
        assertEquals(0, q.size());
    }

    @Test public void sourceGuards() throws Exception {
        String u = read("src/main/java/neel/nex/player/"
                + "RemoteUiChunk.java");
        // WAKEUP downgrade + stale long-grace deleted.
        assertFalse(u.contains("powerToggleKey"));
        assertFalse(u.contains("wakeVerifyShouldPower"));
        assertFalse(u.contains("powerTogglePending"));
        assertFalse(u.contains("Long grace"));
        // Single ownership: pad synthetic + notification
        // exact both admit through the sequencer.
        assertTrue(u.contains(
                "admitPowerTap(--syntheticPowerSeq)"));
        assertTrue(u.contains("return admitPowerTap(seq)"));
        // Replay never primes the sequencer.
        int a = u.indexOf("private void deliverIntentsInner");
        String deliver = u.substring(a,
                u.indexOf("private static boolean "
                        + "isPinMismatch", a));
        assertFalse(deliver.contains("powerTaps.tap("));
        assertTrue(deliver.contains(
                "powerTargetKey(lastPowerOn"));
        assertTrue(deliver.contains("powerEntry.targetOn"));
        // Proven-on target OFF: direct POWER, no
        // stimulus, no verify in that branch.
        int b = u.indexOf("live && !e.targetOn");
        String provenOn = u.substring(b,
                u.indexOf("else if (live && e.targetOn", b));
        assertTrue(provenOn.contains("KEY_POWER"));
        assertFalse(provenOn.contains("wakeStimulus"));
        assertFalse(provenOn.contains("schedulePowerVerify"));
        // DC known-off/unknown target ON: direct
        // KEY_POWER + stimulus + evidence verify.
        String unknown = u.substring(
                u.indexOf("else if (live && e.targetOn", b),
                u.indexOf("else if (live && lastPowerOn", b));
        assertTrue(unknown.contains("KEY_POWER"));
        assertTrue(unknown.contains("wakeStimulus"));
        assertTrue(unknown.contains("schedulePowerVerify"));
        // Known-off/unknown/suspect queue path, stimulus
        // toward ON only, quiet reconnect toward OFF.
        assertTrue(u.contains("requeuePowerEntry(e.seq"));
        assertTrue(u.contains("wakeAndReconnect(tv)"));
        assertTrue(u.contains(
                "quietReconnectForPower(e.seq, false)"));
        // One quiet reconnect per intent, generation-
        // guarded owed stimulus, one restart owner (no
        // per-press 1.5s restart in the Power block).
        assertTrue(u.contains("quietReconnectSeq == seq"));
        assertTrue(u.contains("owedStimulusSeq"));
        assertTrue(u.contains("gen != powerGen"));
        int c = u.indexOf("private boolean admitPowerTap");
        String powerBlock = u.substring(c,
                u.indexOf("@Override public boolean "
                        + "sendKeyExact", c));
        assertFalse(powerBlock.contains("1_500L"));
        assertTrue(powerBlock.contains("}, 900L);"));
        // Unwritten frames requeue seq/target preserved.
        assertTrue(u.contains("onPowerFrameUnwritten"));
        assertTrue(u.contains("inputQueue.offerPower"));
    }
}
