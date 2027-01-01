package neel.nex.player;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;

/**
 * RemoteControlCore: the single owner of remote-control
 * session state, command queue, receipts and policy.
 *
 * Pure Java (no Android types) so every rule here is
 * JVM-guard-tested. Clients (pad, sleep, tile, widget)
 * submit Commands; only the core decides warm/suspect/
 * cold, coalescing, expiry and requeue. CA/CB: one
 * armed pad session is the only background mode; there
 * is no parked lease and no notification control path.
 * The session writer reports WRITTEN only after the frame
 * is flushed to the socket; queued is never "sent".
 *
 * Contract for Ricca's client half:
 *  - submit() returns the Command with its id + outcome;
 *    QUEUED means accepted, nothing more.
 *  - ReceiptSink fires exactly once per command with a
 *    terminal outcome (WRITTEN may be followed by
 *    OBSERVED via markObserved; every other outcome is
 *    final). No silent drops: REFUSED / EXPIRED /
 *    PARITY_CANCELLED / UNCERTAIN are all reported.
 *  - Epoch: beginEpoch() per connect attempt; every
 *    frame/timer/close carries it. Stale-epoch receipts
 *    and writes are dropped here, not by each caller.
 *  - Log: one redacted line per terminal outcome via
 *    logLine(); payload, host and pin never appear.
 */
final class RemoteControlCore {

    enum State {
        IDLE, CONNECTING, READY, SUSPECT, RECOVERING,
        CLOSING, BACKOFF, WAKE
    }

    enum Phase { TCP, TLS, CONFIGURE, START }

    enum Kind {
        KEY, TEXT, LAUNCH, POWER, END_LONG, PROTOCOL
    }

    enum Outcome {
        QUEUED, WRITTEN, OBSERVED, EXPIRED, REFUSED,
        PARITY_CANCELLED, UNCERTAIN, UNWRITTEN
    }

    enum Decision { WRITE_NOW, QUEUE, REFUSED }

    /** CA/CB lease: PAD_SESSION_HELD only while the
     *  opt-in Instant Media Control pad session is armed
     *  and Ricca's connectedDevice service holds the
     *  process. No time expiry; suspect gate applies.
     *  OFF: foreground-only, no background promise. */
    enum LeaseMode { OFF, PAD_SESSION_HELD }

    /** What Ricca's service/tick should do now. */
    enum LeaseDecision {
        HOLD, RECONNECT_SUSPECT, STOP
    }

    /** Armed pad-session lifecycle. STOPPING is entered
     *  synchronously on disarm so async tick/show/start
     *  callbacks from the old generation cannot
     *  resurrect notification, service or session. */
    enum ArmedState { DISARMED, ARMED, STOPPING }

    enum DisarmReason {
        BACK, SLIDE, STOP, TOGGLE_OFF, REMOTE_OFF,
        PROFILE, UNPAIR, TASK_REMOVED, SWITCH
    }

    interface ReceiptSink {
        void onReceipt(Command command, Outcome outcome);
    }

    interface LogSink {
        void log(String line);
    }

    // ---- policy constants (agreed starting values) ----
    static final long SUSPECT_INBOUND_MS = 7_500L;
    static final long WRITE_SUSPECT_MS = 750L;
    static final long WRITE_FAIL_MS = 2_000L;
    static final long CLOSE_WAIT_MS = 500L;
    static final long END_LONG_BOUND_MS = 300L;
    static final long PARITY_WINDOW_MS = 300L;
    static final long ARROW_TTL_MS = 800L;
    static final long VOLUME_NET_MS = 1_000L;
    static final int MAX_PENDING_ARROWS = 2;
    static final int DEL_CHUNK = 16;
    static final int KEY_SPACE = 62;
    static final int KEY_PLAY_PAUSE = 85;
    static final int KEY_MUTE = 164;
    static final int KEY_POWER = 26;
    static final int KEY_VOLUME_UP = 24;
    static final int KEY_VOLUME_DOWN = 25;
    static final int KEY_DEL = 67;
    /** BY: enqueue-at-tap; wake escalation is parallel
     *  after this long if not ready, never a hold. */
    static final long WAKE_ESCALATION_MS = 400L;

    static long phaseDeadlineMs(Phase phase,
                                boolean standbyIntent) {
        if (standbyIntent) {
            // Waking a standby TV legitimately takes the
            // escalating SYN retransmits; patience is only
            // bought while a wake/Power intent is pending.
            switch (phase) {
                case TCP: return 20_000L;
                case TLS: return 20_000L;
                case CONFIGURE: return 10_000L;
                default: return 10_000L;
            }
        }
        switch (phase) {
            case TCP: return 2_500L;
            case TLS: return 3_000L;
            case CONFIGURE: return 2_000L;
            default: return 3_000L;
        }
    }

    /** 250/500/1000/2000 capped, deterministic jitter from
     *  the attempt number so tests can pin it. */
    static long backoffMs(int attempt) {
        long base;
        switch (Math.max(0, attempt)) {
            case 0: base = 250L; break;
            case 1: base = 500L; break;
            case 2: base = 1_000L; break;
            default: base = 2_000L; break;
        }
        long jitter = (attempt * 37L) % 100L;
        return base + jitter;
    }

    /** CA/CB idle reconnect: no queued input and pad not
     *  foreground. Explicit input resets to the fast
     *  foreground path in the adapter; this ladder is
     *  what stops an unreachable TV draining battery. */
    static long idleBackoffMs(int failures) {
        switch (Math.max(0, failures)) {
            case 0: return 5_000L;
            case 1: return 15_000L;
            case 2: return 30_000L;
            case 3: return 60_000L;
            case 4: return 120_000L;
            default: return 300_000L;
        }
    }

    /** Proven standby, no input: never wake it alone,
     *  quiet reconnect starts at a minute. */
    static long standbyBackoffMs(int failures) {
        return Math.max(60_000L, idleBackoffMs(failures));
    }

    /** Rediscovery throttle: 60s burst when the session
     *  drops or the user just acted, then a 60s window
     *  every 5 minutes, nothing after 30 minutes down
     *  until explicit input / pad / LAN return resets
     *  the down clock. Add-sheet discovery always runs. */
    static boolean discoveryAllowed(long downMs,
                                    long sinceInputMs,
                                    boolean addSheet) {
        if (addSheet) return true;
        if (sinceInputMs >= 0L && sinceInputMs < 60_000L) {
            return true;
        }
        if (downMs < 0L) return true;
        if (downMs >= 30L * 60_000L) return false;
        return downMs < 60_000L
                || (downMs % 300_000L) < 60_000L;
    }

    /** Delay until the next discovery window boundary,
     *  or -1 when throttled out until a reset event. */
    static long nextDiscoveryDelayMs(long downMs) {
        if (downMs < 0L || downMs >= 30L * 60_000L) {
            return -1L;
        }
        long inWindow = downMs % 300_000L;
        return inWindow < 60_000L
                ? 60_000L - inWindow
                : 300_000L - inWindow;
    }

    static long ttlFor(Kind kind, int keyCode) {
        switch (kind) {
            case POWER: return 75_000L;
            case LAUNCH: return 10_000L;
            case TEXT: return 30_000L;
            case END_LONG:
            case PROTOCOL: return 5_000L;
            default:
                if (isArrow(keyCode)) return ARROW_TTL_MS;
                if (keyCode == KEY_VOLUME_UP
                        || keyCode == KEY_VOLUME_DOWN) {
                    return VOLUME_NET_MS;
                }
                return 10_000L;
        }
    }

    static boolean isArrow(int keyCode) {
        return keyCode == 19 || keyCode == 20
                || keyCode == 21 || keyCode == 22;
    }

    static boolean isToggle(int keyCode) {
        return keyCode == KEY_PLAY_PAUSE
                || keyCode == KEY_MUTE
                || keyCode == KEY_POWER;
    }

    /** One user intent. Payload is text/package and is
     *  never logged. tvTag is an opaque caller tag (never
     *  a host); it is never logged either. */
    static final class Command {
        final long id;
        final String tvTag;
        final Kind kind;
        int keyCode;
        final int direction;
        String payload;
        final int selStart;
        final int selEnd;
        final long seq;
        final long createdAtMs;
        final long deadlineMs;
        final String source;
        int count = 1;
        long epoch;
        int requeues;
        Outcome outcome = Outcome.QUEUED;
        long writtenAtMs;
        ReceiptSink sink;

        Command(long id, String tvTag, Kind kind,
                int keyCode, int direction, String payload,
                int selStart, int selEnd, long createdAtMs,
                long ttlMs, String source) {
            this(id, tvTag, kind, keyCode, direction,
                    payload, selStart, selEnd, createdAtMs,
                    ttlMs, source, 0L);
        }

        Command(long id, String tvTag, Kind kind,
                int keyCode, int direction, String payload,
                int selStart, int selEnd, long createdAtMs,
                long ttlMs, String source, long seq) {
            this.id = id;
            this.tvTag = tvTag;
            this.kind = kind;
            this.keyCode = keyCode;
            this.direction = direction;
            this.payload = payload;
            this.selStart = selStart;
            this.selEnd = selEnd;
            this.createdAtMs = createdAtMs;
            this.deadlineMs = createdAtMs + ttlMs;
            this.source = source;
            this.seq = seq;
        }

        boolean expired(long nowMs) {
            return nowMs > deadlineMs;
        }

        boolean toggle() {
            return kind == Kind.POWER || isToggle(keyCode);
        }
    }

    private State state = State.IDLE;
    private Phase phase;
    private long epoch;
    private long nextId = 1L;
    private long lastInboundAtMs;
    private long lastCommandAtMs;
    private LeaseMode leaseMode = LeaseMode.OFF;
    private ArmedState armedState = ArmedState.DISARMED;
    private DisarmReason lastDisarmReason;
    private long armedGeneration;
    private long armedSinceMs;
    private long inboundCount;
    private long reconnectAttempts;
    private long discoveryScans;
    private long lockBursts;
    private long lockBurstMs;
    private long disarmCount;
    private long leaseSinceMs;
    private final ArrayDeque<Command> queue =
            new ArrayDeque<>();
    private final Map<Long, Command> inFlight =
            new HashMap<>();
    private LogSink logSink;
    private long writtenCount;
    private long expiredCount;
    private long refusedCount;
    private long parityCount;
    private long uncertainCount;
    private long requeueCount;

    synchronized void setLogSink(LogSink sink) {
        logSink = sink;
    }

    synchronized State state() { return state; }
    synchronized long epoch() { return epoch; }
    synchronized int queueDepth() { return queue.size(); }

    /** New connect attempt: everything from the old epoch
     *  is stale. Queued (never dispatched) commands keep
     *  their intent and adopt the new epoch on dispatch;
     *  in-flight unwritten commands are returned for the
     *  caller to requeue-or-expire via markUnwritten. */
    synchronized long beginEpoch(long nowMs) {
        epoch++;
        reconnectAttempts++;
        state = State.CONNECTING;
        phase = Phase.TCP;
        return epoch;
    }

    synchronized void setPhase(Phase p) {
        if (state == State.CONNECTING) phase = p;
    }

    synchronized Phase phase() { return phase; }

    synchronized void markReady(long nowMs) {
        state = State.READY;
        lastInboundAtMs = nowMs;
    }

    synchronized void markIdle() {
        state = State.IDLE;
        phase = null;
    }

    synchronized void noteInbound(long nowMs) {
        inboundCount++;
        lastInboundAtMs = nowMs;
        if (state == State.SUSPECT) state = State.READY;
    }

    synchronized long inboundAgeMs(long nowMs) {
        if (lastInboundAtMs <= 0L) return Long.MAX_VALUE;
        return Math.max(0L, nowMs - lastInboundAtMs);
    }

    /** Suspect = READY but the TV has said nothing for
     *  longer than ~1.5 ping periods. A suspect socket is
     *  never written into: that write is the AH miss. */
    synchronized boolean suspect(long nowMs) {
        return (state == State.READY
                || state == State.SUSPECT)
                && inboundAgeMs(nowMs) >= SUSPECT_INBOUND_MS;
    }

    /** CA/CB: pad opened
     *  with Instant Media Control on. Returns the armed
     *  generation; every async callback must carry it
     *  and check isCurrentGeneration before showing,
     *  starting or reconnecting anything. */
    synchronized long arm(long nowMs) {
        armedGeneration++;
        armedState = ArmedState.ARMED;
        armedSinceMs = nowMs;
        lastDisarmReason = null;
        return armedGeneration;
    }

    /** Back / slide / Stop / toggle-off / task-removed:
     *  disarm synchronously, generation turns first so
     *  nothing from the old session can resurrect.
     *  Queued intent expires honestly; in-flight
     *  unwritten finishes UNWRITTEN. Pairing, pin and
     *  identity are not core state and are never
     *  touched here (BZ); only explicit unpair removes
     *  pairing, in the store path. */
    synchronized long disarm(DisarmReason reason,
                             long nowMs) {
        armedGeneration++;
        armedState = ArmedState.STOPPING;
        lastDisarmReason = reason;
        disarmCount++;
        leaseMode = LeaseMode.OFF;
        leaseSinceMs = nowMs;
        state = State.IDLE;
        phase = null;
        List<Command> queued = new ArrayList<>(queue);
        queue.clear();
        for (Command c : queued) {
            finish(c, Outcome.EXPIRED, nowMs);
        }
        List<Command> flying =
                new ArrayList<>(inFlight.values());
        inFlight.clear();
        for (Command c : flying) {
            finish(c, c.writtenAtMs > 0L
                    ? Outcome.UNCERTAIN
                    : Outcome.UNWRITTEN, nowMs);
        }
        return armedGeneration;
    }

    /** Grace/service finished disconnect+cancel for
     *  this generation: STOPPING settles to DISARMED.
     *  A stale generation settling is a no-op. */
    synchronized void finishStop(long generation) {
        if (generation == armedGeneration
                && armedState == ArmedState.STOPPING) {
            armedState = ArmedState.DISARMED;
            armedSinceMs = 0L;
        }
    }

    synchronized boolean isArmed() {
        return armedState == ArmedState.ARMED;
    }

    synchronized ArmedState armedState() {
        return armedState;
    }

    synchronized long armedGeneration() {
        return armedGeneration;
    }

    synchronized boolean isCurrentGeneration(
            long generation) {
        return generation == armedGeneration
                && armedState == ArmedState.ARMED;
    }

    synchronized DisarmReason lastDisarmReason() {
        return lastDisarmReason;
    }

    /** Ricca service calls on start/stop. Held=true
     *  only for an armed session from an exempt start
     *  route (pad/QS/widget); held=false is OFF, never
     *  a parked fallback. */
    synchronized void setPadSessionHeld(boolean held,
                                        long nowMs) {
        leaseMode = held && isArmed()
                ? LeaseMode.PAD_SESSION_HELD
                : LeaseMode.OFF;
        leaseSinceMs = nowMs;
    }

    synchronized LeaseMode leaseMode() { return leaseMode; }

    /** BZ slide: same disarm contract, pairing kept. */
    synchronized LeaseDecision onNotificationDismissed(
            long nowMs) {
        disarm(DisarmReason.SLIDE, nowMs);
        return LeaseDecision.STOP;
    }

    /** Warm only while armed+held and ping-fresh: a
     *  suspect socket is never written into (AH). */
    synchronized boolean leaseAlive(long nowMs) {
        return isArmed()
                && leaseMode == LeaseMode.PAD_SESSION_HELD
                && inboundAgeMs(nowMs)
                        < SUSPECT_INBOUND_MS;
    }

    synchronized boolean shouldHoldSession(long nowMs) {
        return leaseDecision(nowMs) == LeaseDecision.HOLD;
    }

    /** Tick: HOLD keep, RECONNECT_SUSPECT fresh epoch
     *  (queue held), STOP disarmed/off — service stops,
     *  caller disconnects own session only. */
    synchronized LeaseDecision leaseDecision(long nowMs) {
        if (!isArmed()
                || leaseMode != LeaseMode.PAD_SESSION_HELD) {
            return LeaseDecision.STOP;
        }
        return suspect(nowMs)
                ? LeaseDecision.RECONNECT_SUSPECT
                : LeaseDecision.HOLD;
    }

    /** Exact Power double-tap sequencer. One Power
     *  toggle outstanding at a time: the next intentional
     *  tap queues FIFO and executes only after a fresh
     *  TV state report proves the previous toggle's
     *  effect (or reconnect proves state). Written-
     *  unknown never blind-retries and never releases
     *  the next toggle blind; held taps expire honestly
     *  at TTL with a log, they do not vanish silently
     *  or land stale. */
    static final class PowerTapSequencer {
        enum Decision { SEND, QUEUE }
        private long outstandingSeq = -1L;
        private long outstandingSinceMs;
        private final ArrayDeque<Long> queued =
                new ArrayDeque<>();
        private final ArrayDeque<Long> queuedAt =
                new ArrayDeque<>();

        synchronized Decision tap(long seq, long nowMs) {
            if (outstandingSeq < 0L) {
                outstandingSeq = seq;
                outstandingSinceMs = nowMs;
                return Decision.SEND;
            }
            queued.addLast(seq);
            queuedAt.addLast(nowMs);
            return Decision.QUEUE;
        }

        /** Fresh proven state: release exactly one next
         *  tap, or -1. The released tap becomes the new
         *  outstanding toggle. */
        synchronized long onStateReport(long nowMs) {
            outstandingSeq = -1L;
            Long next = queued.pollFirst();
            queuedAt.pollFirst();
            if (next == null) return -1L;
            outstandingSeq = next;
            outstandingSinceMs = nowMs;
            return next;
        }

        /** Expire past TTL. Returns only the QUEUED
         *  seqs that never executed, so the caller can
         *  tell the user honestly (notification notice)
         *  instead of silently dropping a second tap.
         *  The outstanding tap already executed; it
         *  just clears. Queued taps expire on their
         *  own age even if outstanding was refreshed. */
        synchronized List<Long> expire(long nowMs,
                                       long ttlMs) {
            List<Long> out = new ArrayList<>();
            if (outstandingSeq >= 0L
                    && nowMs - outstandingSinceMs > ttlMs) {
                outstandingSeq = -1L;
            }
            while (!queued.isEmpty()
                    && nowMs - queuedAt.peekFirst() > ttlMs) {
                out.add(queued.pollFirst());
                queuedAt.pollFirst();
            }
            if (outstandingSeq < 0L && !queued.isEmpty()
                    && nowMs - outstandingSinceMs > ttlMs) {
                // Outstanding died of old age with taps
                // still held: they can never be released
                // on evidence, so expire them honestly
                // now rather than holding past the bound.
                while (!queued.isEmpty()) {
                    out.add(queued.pollFirst());
                    queuedAt.pollFirst();
                }
            }
            return out;
        }

        synchronized boolean hasQueued() {
            return !queued.isEmpty();
        }

        /** Outstanding tap was refused before executing:
         *  free the slot so the next tap is not held
         *  behind a toggle that never happened. */
        synchronized void clearOutstanding() {
            outstandingSeq = -1L;
        }

        synchronized int pendingCount() {
            return queued.size()
                    + (outstandingSeq >= 0L ? 1 : 0);
        }

        synchronized void clear() {
            outstandingSeq = -1L;
            queued.clear();
            queuedAt.clear();
        }
    }

    // ---- battery counters (redacted, state-only) ----

    synchronized void noteDiscoveryScan() {
        discoveryScans++;
    }

    synchronized void noteLockBurst(long heldMs) {
        lockBursts++;
        lockBurstMs += Math.max(0L, heldMs);
    }

    /** One redacted battery line per arm/disarm/tick
     *  sample. No host, pin, label or typed text. */
    synchronized String batteryLine(long nowMs) {
        long armedMs = armedSinceMs > 0L
                ? Math.max(0L, nowMs - armedSinceMs) : 0L;
        long inbound = inboundAgeMs(nowMs);
        return "rc battery armed=" + armedState
                + " gen=" + armedGeneration
                + " armedMs=" + armedMs
                + " lease=" + leaseMode
                + " inbound=" + inboundCount
                + " inboundAgeMs=" + (inbound
                        == Long.MAX_VALUE ? -1L : inbound)
                + " reconnects=" + reconnectAttempts
                + " discovery=" + discoveryScans
                + " lockBursts=" + lockBursts
                + " lockMs=" + lockBurstMs
                + " disarms=" + disarmCount
                + " reason=" + lastDisarmReason;
    }

    /** BY enqueue-at-tap: command is QUEUED at tap,
     *  probe/wake escalation runs parallel after
     *  WAKE_ESCALATION_MS, first-ready wins. */
    static long wakeEscalationMs() {
        return WAKE_ESCALATION_MS;
    }

    synchronized Command newCommand(String tvTag,
            Kind kind, int keyCode, int direction,
            String payload, int selStart, int selEnd,
            long nowMs, String source, ReceiptSink sink) {
        return newCommand(tvTag, kind, keyCode, direction,
                payload, selStart, selEnd, nowMs, source,
                sink, 0L);
    }

    synchronized Command newCommand(String tvTag,
            Kind kind, int keyCode, int direction,
            String payload, int selStart, int selEnd,
            long nowMs, String source, ReceiptSink sink,
            long seq) {
        // Notification taps get the full reconnect TTL:
        // a double tap during suspect/reconnect must
        // still land, in order, exactly once each.
        long ttl = "notification".equals(source)
                ? 75_000L : ttlFor(kind, keyCode);
        Command c = new Command(nextId++, tvTag, kind,
                keyCode, direction, payload, selStart,
                selEnd, nowMs, ttl, source, seq);
        c.epoch = epoch;
        c.sink = sink;
        return c;
    }

    /**
     * Admit a command. Coalescing happens here, once:
     * Play/Mute parity within 300ms same epoch, arrow
     * netting (opposite cancels, latest 2), volume net
     * within 1s, DEL count merge, launch latest-wins.
     * Returns WRITE_NOW only when READY and ping-fresh;
     * suspect/cold commands queue for the fresh epoch.
     */
    synchronized Decision submit(Command c, long nowMs) {
        lastCommandAtMs = nowMs;
        if (c.expired(nowMs)) {
            finish(c, Outcome.EXPIRED, nowMs);
            return Decision.REFUSED;
        }
        // CA/CB tap sensitivity: notification taps are
        // intentional toggles, never parity/coalesce
        // candidates. Double Play/Pause = two real
        // toggles; double Mute likewise. Each keeps its
        // own id/seq and FIFO position.
        if (!"notification".equals(c.source)
                && coalesce(c, nowMs)) {
            return Decision.REFUSED;
        }
        queue.addLast(c);
        if (state == State.READY && !suspect(nowMs)) {
            return Decision.WRITE_NOW;
        }
        if (suspect(nowMs)) state = State.SUSPECT;
        return Decision.QUEUE;
    }

    /** @return true if c was consumed by coalescing. */
    private boolean coalesce(Command c, long nowMs) {
        // CA/CB: toggle keys never parity-cancel.
        if (c.kind == Kind.KEY && isArrow(c.keyCode)) {
            int pending = 0;
            for (Iterator<Command> it = queue.iterator();
                    it.hasNext(); ) {
                Command q = it.next();
                if (q.kind == Kind.KEY
                        && isArrow(q.keyCode)) {
                    if (opposite(q.keyCode, c.keyCode)) {
                        it.remove();
                        finish(q, Outcome.PARITY_CANCELLED,
                                nowMs);
                    } else {
                        pending++;
                    }
                }
            }
            while (pending >= MAX_PENDING_ARROWS) {
                for (Iterator<Command> it =
                        queue.iterator(); it.hasNext(); ) {
                    Command q = it.next();
                    if (q.kind == Kind.KEY
                            && isArrow(q.keyCode)) {
                        it.remove();
                        finish(q, Outcome.EXPIRED, nowMs);
                        pending--;
                        break;
                    }
                }
            }
        }
        if (c.kind == Kind.KEY
                && (c.keyCode == KEY_VOLUME_UP
                        || c.keyCode == KEY_VOLUME_DOWN)) {
            for (Iterator<Command> it = queue.iterator();
                    it.hasNext(); ) {
                Command q = it.next();
                if (q.kind == Kind.KEY
                        && (q.keyCode == KEY_VOLUME_UP
                                || q.keyCode
                                        == KEY_VOLUME_DOWN)
                        && nowMs - q.createdAtMs
                                <= VOLUME_NET_MS) {
                    if (q.keyCode == c.keyCode) {
                        q.count += c.count;
                    } else if (q.count > c.count) {
                        q.count -= c.count;
                    } else if (q.count == c.count) {
                        it.remove();
                        finish(q, Outcome.PARITY_CANCELLED,
                                nowMs);
                    } else {
                        q.keyCode = c.keyCode;
                        q.count = c.count - q.count;
                    }
                    finish(c, Outcome.PARITY_CANCELLED,
                            nowMs);
                    return true;
                }
            }
        }
        if (c.kind == Kind.KEY && c.keyCode == KEY_DEL) {
            Command last = queue.peekLast();
            if (last != null && last.kind == Kind.KEY
                    && last.keyCode == KEY_DEL) {
                last.count += c.count;
                finish(c, Outcome.PARITY_CANCELLED, nowMs);
                return true;
            }
        }
        if (c.kind == Kind.LAUNCH) {
            for (Iterator<Command> it = queue.iterator();
                    it.hasNext(); ) {
                Command q = it.next();
                if (q.kind == Kind.LAUNCH) {
                    it.remove();
                    finish(q, Outcome.EXPIRED, nowMs);
                }
            }
        }
        return false;
    }

    private static boolean opposite(int a, int b) {
        return (a == 21 && b == 22) || (a == 22 && b == 21)
                || (a == 19 && b == 20)
                || (a == 20 && b == 19);
    }

    /** Next command to dispatch on a fresh READY epoch.
     *  Protocol/END_LONG lane jumps; everything else is
     *  strict FIFO so text/DEL/cursor order is preserved.
     *  Expired commands are finished, never dispatched. */
    synchronized Command pollDispatch(long nowMs) {
        Command chosen = null;
        for (Command q : queue) {
            if (q.kind == Kind.PROTOCOL
                    || q.kind == Kind.END_LONG) {
                chosen = q;
                break;
            }
        }
        if (chosen == null) chosen = queue.peekFirst();
        while (chosen != null && chosen.expired(nowMs)) {
            queue.remove(chosen);
            finish(chosen, Outcome.EXPIRED, nowMs);
            chosen = queue.peekFirst();
        }
        if (chosen != null) {
            queue.remove(chosen);
            chosen.epoch = epoch;
            inFlight.put(chosen.id, chosen);
        }
        return chosen;
    }

    /** Remove a specific command for immediate write
     *  (WRITE_NOW path). */
    synchronized boolean takeForWrite(Command c) {
        if (!queue.remove(c)) return false;
        c.epoch = epoch;
        inFlight.put(c.id, c);
        return true;
    }

    synchronized void markWritten(long id, long cmdEpoch,
                                  long nowMs) {
        Command c = inFlight.remove(id);
        if (c == null) return;
        // BX deep-check: a frame flushed in an older epoch
        // was still written; dropping its receipt broke
        // exactly-one-terminal. Epoch gates writes, not
        // truthful outcome reporting.
        c.writtenAtMs = nowMs;
        finish(c, Outcome.WRITTEN, nowMs);
    }

    /** Immediate-dispatch registration (adapter live /
     *  replay path): the caller is writing now on the
     *  current session, so no core-queue coalescing —
     *  session arrow/DEL coalescing and Notify parity
     *  already own that layer. Registering in-flight is
     *  what receipts/requeue-once need. */
    synchronized void dispatchNow(Command c, long nowMs) {
        lastCommandAtMs = nowMs;
        c.epoch = epoch;
        inFlight.put(c.id, c);
    }

    /** Frame may have landed, outcome unknown: terminal
     *  UNCERTAIN, never requeued (blind toggle retry). */
    synchronized void markUncertain(long id, long cmdEpoch,
                                    long nowMs) {
        Command c = inFlight.remove(id);
        if (c == null) return;
        finish(c, Outcome.UNCERTAIN, nowMs);
    }

    synchronized void markObserved(long id, long nowMs) {
        // Observation is informational; the command already
        // finished WRITTEN. Counted via log only by caller.
    }

    /**
     * Writer failed before this command was written.
     * @return true if requeued (once, before deadline);
     *         false if finished UNWRITTEN/EXPIRED.
     * A command already WRITTEN never reaches here; a
     * written toggle is UNCERTAIN, never requeued.
     */
    synchronized boolean markUnwritten(long id,
            long cmdEpoch, long nowMs) {
        Command c = inFlight.remove(id);
        if (c == null) return false;
        if (c.writtenAtMs > 0L) {
            finish(c, Outcome.UNCERTAIN, nowMs);
            return false;
        }
        if (c.requeues < 1 && !c.expired(nowMs)) {
            c.requeues++;
            requeueCount++;
            // BX deep-check: terminal UNWRITTEN here; the
            // adapter requeues the intent once through
            // the input queue as a fresh command. Keeping
            // this command in the core queue too created
            // a zombie no dispatcher ever polled, which
            // later coalescing could parity-cancel.
            finish(c, Outcome.UNWRITTEN, nowMs);
            return true;
        }
        finish(c, c.expired(nowMs)
                ? Outcome.EXPIRED : Outcome.UNWRITTEN,
                nowMs);
        return false;
    }

    /** Fail-drain: every in-flight command of this epoch
     *  that was never written. Caller requeues via
     *  markUnwritten or finishes them; nothing vanishes. */
    synchronized List<Command> drainInFlight(long cmdEpoch) {
        List<Command> out = new ArrayList<>();
        Iterator<Map.Entry<Long, Command>> it =
                inFlight.entrySet().iterator();
        while (it.hasNext()) {
            Command c = it.next().getValue();
            if (c.epoch == cmdEpoch
                    && c.writtenAtMs == 0L) {
                out.add(c);
            }
        }
        return out;
    }

    synchronized void refuse(Command c, long nowMs) {
        queue.remove(c);
        inFlight.remove(c.id);
        finish(c, Outcome.REFUSED, nowMs);
    }

    private void finish(Command c, Outcome outcome,
                        long nowMs) {
        c.outcome = outcome;
        switch (outcome) {
            case WRITTEN: writtenCount++; break;
            case EXPIRED: expiredCount++; break;
            case REFUSED: refusedCount++; break;
            case PARITY_CANCELLED: parityCount++; break;
            case UNCERTAIN: uncertainCount++; break;
            default: break;
        }
        if (logSink != null) {
            logSink.log(logLine(c, outcome, nowMs,
                    queue.size(), inboundAgeMs(nowMs)));
        }
        ReceiptSink sink = c.sink;
        if (sink != null) sink.onReceipt(c, outcome);
    }

    /** One redacted line per command outcome. No payload,
     *  no host, no pin, no tvTag, no typed text. */
    String logLine(Command c, Outcome outcome, long nowMs,
                   int queueDepth, long inboundAgeMs) {
        long age = Math.max(0L, nowMs - c.createdAtMs);
        long inbound = inboundAgeMs == Long.MAX_VALUE
                ? -1L : inboundAgeMs;
        return "rc id=" + c.id
                + " epoch=" + c.epoch
                + " kind=" + c.kind
                + " key=" + c.keyCode
                + " count=" + c.count
                + " src=" + c.source
                + " seq=" + c.seq
                + " out=" + outcome
                + " ageMs=" + age
                + " q=" + queueDepth
                + " inboundAgeMs=" + inbound
                + " state=" + state
                + " lease=" + leaseMode
                + " armed=" + armedState
                + " gen=" + armedGeneration
                + " warm=" + (state == State.READY
                        && inbound >= 0L
                        && inbound < SUSPECT_INBOUND_MS);
    }

    synchronized String counters() {
        return "rc counters written=" + writtenCount
                + " expired=" + expiredCount
                + " refused=" + refusedCount
                + " parity=" + parityCount
                + " uncertain=" + uncertainCount
                + " requeued=" + requeueCount;
    }
}
