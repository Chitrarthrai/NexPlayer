package neel.nex.player;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;

/**
 * Bounded FIFO for remote input pressed while the TV session
 * is disconnected, connecting, pre-ready or stale
 * (RemoteUiChunk owns the wake/reconnect/replay policy; this
 * chunk is only the queue, so it stays pure and unit-tested).
 *
 * Every entry carries its own expiry: the caller passes the
 * TTL (Power longer than the rest, since waking a standby TV
 * takes longer than reconnecting to an awake one) and an
 * entry at or past its expiry is dropped, never replayed
 * stale. Order is press order, launch/text included.
 *
 * Consecutive repeats of the same volume/arrow/DEL key
 * coalesce into one entry carrying a count, capped so a
 * held rocker/swipe while down cannot blast the TV on
 * ready; an adjacent opposite arrow/volume press cancels
 * one from the run (net movement is what the user meant).
 * CA/CB: Power/Play-Pause/Mute never coalesce or
 * parity-cancel — every intentional tap is its own
 * FIFO entry, exactly once. A different input breaks
 * the run, so coalescing never reorders. Adjacent text
 * diffs stay in press order (AF); only a contiguous
 * append coalesces into the tail diff, a launch
 * replaces any older queued launch (latest wins).
 *
 * A full queue rejects new entries (the caller reports that
 * honestly and still wakes/reconnects) instead of evicting
 * an older Power/launch/text press the user already made.
 * Coalescing into the tail volume entry is still accepted
 * when full, since it adds no entry.
 *
 * Threading: every method is synchronized; the queue is
 * tiny and bounded, and callers are not required to prove
 * they are on the main thread. No host, pin or payload is
 * ever logged here.
 */
final class RemoteInputQueueChunk {

    static final int TYPE_KEY = 0;
    static final int TYPE_TEXT = 1;
    static final int TYPE_LAUNCH = 2;

    /** Presses remembered while down. Enough for a wake-up
     *  navigation burst plus volume/text/launch, small
     *  enough that replay can never run away. */
    static final int MAX_ENTRIES = 64;
    /** Caps on one coalesced run, per key family. */
    static final int MAX_VOLUME_COUNT = 20;
    static final int MAX_ARROW_COUNT = 12;
    static final int MAX_DEL_COUNT = 24;
    /** Queued text-diff cap (matches
     *  RemotePbChunk.MAX_TEXT_CHARS). */
    static final int MAX_TEXT_CHARS = 4_096;

    /** One queued press. {@code payload} is the capped text
     *  for TYPE_TEXT and the package id for TYPE_LAUNCH;
     *  {@code count} is > 1 only for a coalesced volume run.
     *  count/expiresAt mutate only inside the queue (volume
     *  coalescing); snapshots and drains hand out copies or
     *  detached entries, never live queue state. */
    static final class Entry {
        final int type;
        final int keyCode;
        String payload;
        int count;
        long expiresAt;
        /** TYPE_TEXT insertion range in the old field (AF). */
        int selStart;
        int selEnd;
        /** Notification tap sequence, 0 = ordinary;
         *  negative = pad synthetic Power seq (DB). */
        long seq;
        /** DB Power target state for a queued Power
         *  entry, preserved across drain/requeue so
         *  replay decides report-vs-target, never a
         *  blind toggle. Meaningless for other keys. */
        boolean targetOn;

        private Entry(int type, int keyCode, String payload,
                      int count, long expiresAt) {
            this(type, keyCode, payload, count, expiresAt, 0, 0);
        }

        private Entry(int type, int keyCode, String payload,
                      int count, long expiresAt,
                      int selStart, int selEnd) {
            this.type = type;
            this.keyCode = keyCode;
            this.payload = payload;
            this.count = count;
            this.expiresAt = expiresAt;
            this.selStart = selStart;
            this.selEnd = selEnd;
        }

        static Entry key(int keyCode, int count, long expiresAt) {
            return new Entry(TYPE_KEY, keyCode, null,
                    count, expiresAt);
        }

        static Entry text(String text, long expiresAt) {
            return text(text, text == null ? 0 : text.length(),
                    text == null ? 0 : text.length(), expiresAt);
        }

        static Entry text(String text, int selStart, int selEnd,
                          long expiresAt) {
            Entry e = new Entry(TYPE_TEXT, 0, text, 1, expiresAt,
                    selStart, selEnd);
            return e;
        }

        static Entry launch(String pkg, long expiresAt) {
            return new Entry(TYPE_LAUNCH, 0, pkg, 1, expiresAt);
        }

        Entry copy() {
            Entry e = new Entry(type, keyCode, payload,
                    count, expiresAt, selStart, selEnd);
            e.seq = seq;
            e.targetOn = targetOn;
            return e;
        }

        boolean fresh(long nowMs) {
            return expiresAt > nowMs;
        }
    }

    private final ArrayDeque<Entry> entries = new ArrayDeque<>();

    private static boolean isVolumeKey(int keyCode) {
        return keyCode == RemoteSessionChunk.KEY_VOLUME_UP
                || keyCode == RemoteSessionChunk.KEY_VOLUME_DOWN;
    }

    private static boolean isArrowKey(int keyCode) {
        return keyCode == RemoteSessionChunk.KEY_UP
                || keyCode == RemoteSessionChunk.KEY_DOWN
                || keyCode == RemoteSessionChunk.KEY_LEFT
                || keyCode == RemoteSessionChunk.KEY_RIGHT;
    }

    /** Coalesce cap for a key, or 0 if it never coalesces. */
    private static int coalesceCap(int keyCode) {
        if (isVolumeKey(keyCode)) return MAX_VOLUME_COUNT;
        if (isArrowKey(keyCode)) return MAX_ARROW_COUNT;
        if (keyCode == RemoteSessionChunk.KEY_DEL) {
            return MAX_DEL_COUNT;
        }
        return 0;
    }

    /** The key that net-cancels {@code keyCode}, or 0. */
    private static int oppositeKey(int keyCode) {
        switch (keyCode) {
            case RemoteSessionChunk.KEY_UP:
                return RemoteSessionChunk.KEY_DOWN;
            case RemoteSessionChunk.KEY_DOWN:
                return RemoteSessionChunk.KEY_UP;
            case RemoteSessionChunk.KEY_LEFT:
                return RemoteSessionChunk.KEY_RIGHT;
            case RemoteSessionChunk.KEY_RIGHT:
                return RemoteSessionChunk.KEY_LEFT;
            case RemoteSessionChunk.KEY_VOLUME_UP:
                return RemoteSessionChunk.KEY_VOLUME_DOWN;
            case RemoteSessionChunk.KEY_VOLUME_DOWN:
                return RemoteSessionChunk.KEY_VOLUME_UP;
            default:
                return 0;
        }
    }

    /** Queue one short key press (the caller maps START_LONG
     *  to short and never queues END_LONG).
     *  @return false if the queue is full, the volume run is
     *          at its cap, or the press is already expired. */
    /** Exact notification tap: no parity, no coalesce,
     *  no Power merge. Every fast/double tap is its own
     *  FIFO entry with its sequence, exactly once. */
    synchronized boolean offerKeyExact(int keyCode,
            long nowMs, long ttlMs, long seq) {
        if (keyCode <= 0 || ttlMs <= 0L) return false;
        pruneExpired(nowMs);
        if (entries.size() >= MAX_ENTRIES) return false;
        Entry e = Entry.key(keyCode, 1, nowMs + ttlMs);
        e.seq = seq;
        entries.addLast(e);
        return true;
    }

    /** DB: queue the outstanding Power intent for
     *  reconnect replay, seq + target preserved. The
     *  sequencer (RemoteControlCore) owns admission;
     *  this only stores the replay entry. A second
     *  entry with the same seq is a duplicate requeue
     *  and is refused, so replay can never decide the
     *  same intent twice.
     *  @return false if full, expired, or duplicate. */
    synchronized boolean offerPower(long seq,
            boolean targetOn, long nowMs, long ttlMs) {
        if (seq == 0L || ttlMs <= 0L) return false;
        pruneExpired(nowMs);
        if (containsSeq(seq)) return false;
        if (entries.size() >= MAX_ENTRIES) return false;
        Entry e = Entry.key(
                RemoteSessionChunk.KEY_POWER, 1,
                nowMs + ttlMs);
        e.seq = seq;
        e.targetOn = targetOn;
        entries.addLast(e);
        return true;
    }

    synchronized boolean containsSeq(long seq) {
        if (seq == 0L) return false;
        for (Entry e : entries) {
            if (e.seq == seq) return true;
        }
        return false;
    }

    /** Drop the queued entry for {@code seq} (its
     *  intent expired or was abandoned). */
    synchronized boolean removeSeq(long seq) {
        return entries.removeIf(e -> e.seq == seq);
    }

    synchronized boolean offerKey(int keyCode, long nowMs,
                                  long ttlMs) {
        if (keyCode <= 0 || ttlMs <= 0L) return false;
        pruneExpired(nowMs);
        Entry tail = entries.peekLast();
        if (tail != null && tail.type == TYPE_KEY) {
            int cap = coalesceCap(keyCode);
            if (cap > 0 && tail.keyCode == keyCode) {
                if (tail.count >= cap) return false;
                tail.count++;
                // The run lives as long as its latest press.
                tail.expiresAt = Math.max(tail.expiresAt,
                        nowMs + ttlMs);
                return true;
            }
            // Adjacent opposite cancels one from the run.
            if (oppositeKey(keyCode) != 0
                    && tail.keyCode == oppositeKey(keyCode)) {
                if (--tail.count <= 0) entries.pollLast();
                return true;
            }
        }
        if (entries.size() >= MAX_ENTRIES) return false;
        entries.addLast(Entry.key(keyCode, 1, nowMs + ttlMs));
        return true;
    }

    /** Queue a capped inserted-diff edit (caller caps and
     *  rejects empty). Diffs replay in press order; a diff
     *  that appends exactly where the tail diff ended
     *  coalesces into it (typing "k" then "i" while down
     *  replays as one "ki" insert, never "kki" and never
     *  latest-wins dropping the "k").
     *  @return false if full/expired/oversize. */
    synchronized boolean offerText(String text, long nowMs,
                                   long ttlMs) {
        return offerText(text,
                text == null ? 0 : text.length(),
                text == null ? 0 : text.length(), nowMs, ttlMs);
    }

    synchronized boolean offerText(String text, int selStart,
                                   int selEnd, long nowMs,
                                   long ttlMs) {
        if (text == null || text.isEmpty() || ttlMs <= 0L
                || text.length() > MAX_TEXT_CHARS) {
            return false;
        }
        int[] sel = RemotePbChunk.clampSelection(
                MAX_TEXT_CHARS, selStart, selEnd);
        pruneExpired(nowMs);
        Entry tail = entries.peekLast();
        if (tail != null && tail.type == TYPE_TEXT
                && tail.selStart == tail.selEnd
                && sel[0] == sel[1]
                && sel[0] == tail.selStart
                        + tail.payload.length()
                && tail.payload.length() + text.length()
                        <= MAX_TEXT_CHARS) {
            tail.payload = tail.payload + text;
            tail.expiresAt = Math.max(tail.expiresAt,
                    nowMs + ttlMs);
            return true;
        }
        if (entries.size() >= MAX_ENTRIES) return false;
        entries.addLast(Entry.text(text, sel[0], sel[1],
                nowMs + ttlMs));
        return true;
    }

    /** Queue an app launch by package (caller validates the
     *  package id). @return false if full/expired. */
    synchronized boolean offerLaunch(String pkg, long nowMs,
                                     long ttlMs) {
        if (pkg == null || pkg.isEmpty() || ttlMs <= 0L) {
            return false;
        }
        pruneExpired(nowMs);
        // Latest launch wins: drop any older queued launch
        // (also frees its slot when the queue is full).
        entries.removeIf(e -> e.type == TYPE_LAUNCH);
        if (entries.size() >= MAX_ENTRIES) return false;
        entries.addLast(Entry.launch(pkg, nowMs + ttlMs));
        return true;
    }

    /** Remove and return every still-fresh entry in press
     *  order; expired entries are dropped. The queue is
     *  empty afterwards, so a replay that fails midway
     *  requeues its remainder with {@link #requeueFront}. */
    synchronized List<Entry> drainFresh(long nowMs) {
        List<Entry> out = new ArrayList<>();
        Entry e;
        while ((e = entries.pollFirst()) != null) {
            if (e.fresh(nowMs)) out.add(e);
        }
        return out;
    }

    /** Put drained-but-undelivered entries back at the front
     *  in their original order, expiries unchanged, ahead of
     *  anything queued since. Bounded like every offer: if
     *  the queue filled meanwhile, the excess tail of
     *  {@code undelivered} is dropped.
     *  @return how many entries were requeued. */
    synchronized int requeueFront(List<Entry> undelivered) {
        if (undelivered == null || undelivered.isEmpty()) {
            return 0;
        }
        // DB replay hygiene: an exact-seq entry already
        // queued (async unwritten racing a synchronous
        // requeue) is never duplicated.
        java.util.List<Entry> fresh =
                new java.util.ArrayList<>();
        for (Entry e : undelivered) {
            if (e.seq != 0L && containsSeq(e.seq)) {
                continue;
            }
            boolean dup = false;
            for (Entry f : fresh) {
                if (e.seq != 0L && f.seq == e.seq) {
                    dup = true; break;
                }
            }
            if (!dup) fresh.add(e);
        }
        int room = MAX_ENTRIES - entries.size();
        int take = Math.min(room, fresh.size());
        for (int i = take - 1; i >= 0; i--) {
            entries.addFirst(fresh.get(i).copy());
        }
        return take;
    }

    /** Copies of the queued entries in press order (expired
     *  ones included; freshness is the caller's check). */
    synchronized List<Entry> snapshot() {
        List<Entry> out = new ArrayList<>(entries.size());
        for (Entry e : entries) out.add(e.copy());
        return out;
    }

    synchronized void pruneExpired(long nowMs) {
        entries.removeIf(e -> !e.fresh(nowMs));
    }

    synchronized int size() {
        return entries.size();
    }

    synchronized void clear() {
        entries.clear();
    }
}
