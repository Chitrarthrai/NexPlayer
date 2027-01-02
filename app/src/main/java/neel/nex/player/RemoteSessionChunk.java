package neel.nex.player;

import android.os.Handler;
import android.os.Looper;

import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.net.URI;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import javax.net.ssl.SSLSocket;

/**
 * TV Remote protocol logic (Android TV Remote v2), chunk 4 of 5:
 * a live command session to a paired TV on TLS 6466 — keys
 * (short/long), IME text, app links in; power, volume and
 * text-field state out. The TV pings every ~5s and every ping is
 * answered; 20s of silence means the connection is dead.
 *
 * Adapted from Pocket Remote (Ad-free-TV-remote) by Shivu,
 * https://github.com/xway98/Ad-free-TV-remote, upstream commit
 * 64c004ecfeca86fabc8f06015a94417c446a5ab7 — MIT License:
 *
 * Copyright (c) 2026 Shivu
 *
 * Permission is hereby granted, free of charge, to any person
 * obtaining a copy of this software and associated documentation
 * files (the "Software"), to deal in the Software without
 * restriction, including without limitation the rights to use,
 * copy, modify, merge, publish, distribute, sublicense, and/or
 * sell copies of the Software, and to permit persons to whom the
 * Software is furnished to do so, subject to the following
 * conditions:
 *
 * The above copyright notice and this permission notice shall be
 * included in all copies or substantial portions of the Software.
 *
 * THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND,
 * EXPRESS OR IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES
 * OF MERCHANTABILITY, FITNESS FOR A PARTICULAR PURPOSE AND
 * NONINFRINGEMENT. IN NO EVENT SHALL THE AUTHORS OR COPYRIGHT
 * HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER LIABILITY,
 * WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING
 * FROM, OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR
 * OTHER DEALINGS IN THE SOFTWARE.
 *
 * NexPlayer hardening vs the source: the host must pass the
 * private-LAN gate, a 32-byte pin is mandatory (no unpinned
 * command session ever), callbacks are delivered on the main
 * thread, and a stuck-key guard tracks every START_LONG so
 * close()/releaseAllKeys() always sends the matching END_LONG
 * before the socket goes away.
 *
 * VAPT M2/M3: the writer queue is bounded in frames and bytes
 * (END_LONG/close are priority and never dropped for a full
 * queue; pongs and handshake replies coalesce to one queued
 * copy; DEL repeats coalesce into one slot), a write watchdog
 * kills a session whose TV stopped reading, close() force-
 * closes after a short grace if the writer is wedged, inbound
 * frames are rate-limited, and volume/text/keyboard callbacks
 * coalesce latest-wins on the main thread.
 *
 * Threading: connect() blocks (call off the UI thread);
 * sendKey/sendText/launchApp/close are safe from any thread —
 * every frame is written by one ordered background writer
 * thread, never by the caller (a touch handler writing the TLS
 * socket directly crashed with NetworkOnMainThreadException);
 * every Listener callback runs on the main thread.
 */
final class RemoteSessionChunk implements Closeable {
    static final int PORT = 6466;
    /** First-attempt TCP budget. A screen-off TV in Wi-Fi
     *  network standby answers slowly: its radio wakes on
     *  DTIM/ARP and TCP SYN retransmits land at ~1/3/7/15s,
     *  so the old flat 4s aborted every attempt before the
     *  TV could reply (connecting ~4s, fail, loop — device
     *  report 29 Dec 2026) while Google's remote, which
     *  waits longer, wakes it fine. Escalate per consecutive
     *  failure instead: a healthy TV still connects in <1s,
     *  a moved/dead address still fails the first attempt
     *  fast enough for rediscovery, and a standby TV gets
     *  the patient budget it needs by the second/third try. */
    static final int TCP_TIMEOUT_MS = 6_000;
    static final int TCP_TIMEOUT_RETRY_MS = 12_000;
    static final int TCP_TIMEOUT_STANDBY_MS = 20_000;
    static final int HANDSHAKE_TIMEOUT_MS = 20_000;

    /** TCP budget for an attempt after {@code failures}
     *  consecutive failures. Pure, guard-tested. */
    static int tcpTimeoutForAttempt(int failures) {
        if (failures <= 0) return TCP_TIMEOUT_MS;
        if (failures == 1) return TCP_TIMEOUT_RETRY_MS;
        return TCP_TIMEOUT_STANDBY_MS;
    }

    // Feature bits negotiated with the TV.
    private static final int FEATURE_PING = 1, FEATURE_KEY = 2, FEATURE_IME = 4,
            FEATURE_POWER = 32, FEATURE_VOLUME = 64, FEATURE_APP_LINK = 512;
    private static final int WANTED = FEATURE_PING | FEATURE_KEY | FEATURE_IME
            | FEATURE_POWER | FEATURE_VOLUME | FEATURE_APP_LINK;

    /** Key directions for sendKey. */
    static final int KEY_SHORT = 3, KEY_START_LONG = 1, KEY_END_LONG = 2;

    /** Android key codes the TV understands (protocol RemoteKeyCode). */
    static final int KEY_HOME = 3, KEY_BACK = 4;
    static final int KEY_UP = 19, KEY_DOWN = 20, KEY_LEFT = 21,
            KEY_RIGHT = 22, KEY_CENTER = 23;
    static final int KEY_VOLUME_UP = 24, KEY_VOLUME_DOWN = 25, KEY_POWER = 26;
    static final int KEY_SPACE = 62;
    static final int KEY_ENTER = 66, KEY_DEL = 67, KEY_MENU = 82, KEY_SEARCH = 84;
    static final int KEY_PLAY_PAUSE = 85, KEY_STOP = 86, KEY_NEXT = 87,
            KEY_PREVIOUS = 88, KEY_REWIND = 89, KEY_FAST_FORWARD = 90;
    static final int KEY_VOLUME_MUTE = 164, KEY_INFO = 165,
            KEY_CHANNEL_UP = 166, KEY_CHANNEL_DOWN = 167;
    static final int KEY_SETTINGS = 176, KEY_TV_INPUT = 178;
    static final int KEY_HDMI_1 = 243, KEY_HDMI_2 = 244,
            KEY_HDMI_3 = 245, KEY_HDMI_4 = 246;

    interface Listener {
        /** TLS is up and the reader is running, but the TV has
         *  not sent remote_start yet. The controller arms its
         *  ready deadline from here (wake wedge A1): a standby
         *  TV that pings forever without starting must not
         *  wedge the reconnect loop. Main thread. */
        default void onTransportUp() {}

        /** remote_configure seen: the TV is a live protocol
         *  peer that negotiated features, but has not sent
         *  remote_start yet. Only from here does a ready
         *  deadline count as an identity/session rejection
         *  (7.5.3); pre-configure silence is standby-shaped.
         *  Main thread, at most once per session. */
        default void onConfigured() {}

        /** CZ: any known inbound frame (TV ping ~5s).
         *  Refreshes the core liveness clock so the
         *  Instant tick never churns a ping-fresh
         *  session. Main thread, coalesced. */
        default void onInbound() {}

        /** TV accepted the session; keys will work now.
         *  Fires at most once per session. */
        void onReady();

        /** TV volume state; max is 0 if the TV reports none. */
        void onVolume(int level, int max, boolean muted);

        /** TV power state, first reported just before onReady. */
        void onPower(boolean on);

        /**
         * The connection died on its own (not via close()).
         * Fires exactly once; the session is unusable afterwards.
         */
        void onClosed(Exception reason);

        /** A text field on the TV wants keyboard input. */
        default void onKeyboard() {}

        /** Current text of the TV's focused field ("" if empty). */
        default void onTextField(String text) {}

        /** Same, plus whether the field label says it is a
         *  password/PIN field (the protocol carries no input
         *  type, only a label) so the UI can mask it. */
        default void onTextField(String text, boolean passwordLikely) {
            onTextField(text);
        }

        /** Same, plus the TV field's selection (UTF-16 offsets
         *  into {@code text}, start <= end) so the phone field
         *  seeds/echoes the real cursor, not always the end. */
        default void onTextField(String text, boolean passwordLikely,
                                 int selStart, int selEnd) {
            onTextField(text, passwordLikely);
        }
    }

    private final RemoteIdentityChunk identity;
    private final int tcpTimeoutMs;
    private final int handshakeTimeoutMs;
    private final String host;
    private final byte[] pin;
    private final Listener listener;
    private final Handler main = new Handler(Looper.getMainLooper());

    private final Object sendLock = new Object();
    // Single ordered writer: frames reach the TV in the exact
    // order the UI produced them (START_LONG before END_LONG,
    // DELs before IME text), and no caller thread — least of all
    // the main/touch thread — ever touches the socket. The
    // queue is hard-bounded (VAPT M2): normal frames stop
    // queueing at the soft caps, END_LONG/close may use the
    // hard capacity above them and are never dropped for space.
    static final int MAX_PENDING_FRAMES = 256;
    static final int MAX_PENDING_BYTES = 262_144;
    private static final int HARD_QUEUE_FRAMES = 512;
    private final ExecutorService writer = new ThreadPoolExecutor(
            1, 1, 0L, TimeUnit.MILLISECONDS,
            new ArrayBlockingQueue<Runnable>(HARD_QUEUE_FRAMES),
            new ThreadFactory() {
                @Override public Thread newThread(Runnable r) {
                    Thread t = new Thread(r, "nexplayer-tv-remote-writer");
                    t.setDaemon(true);
                    return t;
                }
            }, new ThreadPoolExecutor.AbortPolicy());
    private int pendingFrames; // guarded by sendLock
    private int pendingBytes;  // guarded by sendLock
    // Coalesced reply slots (guarded by sendLock): at most one
    // queued pong / configure reply / set-active reply, however
    // fast the TV asks.
    private boolean pongQueued, configureQueued, activeQueued;
    private static final int COALESCE_NONE = 0, COALESCE_PONG = 1,
            COALESCE_CONFIGURE = 2, COALESCE_ACTIVE = 3;
    /** DEL-repeat coalescing: deleting a long paste is one
     *  queued slot carrying a count, not thousands of frames.
     *  Only coalesces while it is still the last queued frame,
     *  so DELs can never jump ahead of text queued after them. */
    private static final class DelSlot {
        int count;
        boolean started;
        final java.util.List<ReceiptTag> tags =
                new java.util.ArrayList<>();
    }
    private DelSlot delSlot;        // guarded by sendLock
    private Object lastQueued;      // guarded by sendLock
    /** When the current socket write began (0 = writer idle). */
    private volatile long writeStartedAt;
    private volatile ScheduledFuture<?> writeWatchdog;
    private final RemoteIdentityChunk.ConnectHandle connectHandle =
            new RemoteIdentityChunk.ConnectHandle();
    // Latest-wins main-thread callbacks (volume/text/keyboard).
    private final Map<String, Runnable> pendingMain = new HashMap<>();
    private boolean mainDrainQueued; // guarded by pendingMain
    private final Set<Integer> heldKeys = new HashSet<>(); // guarded by sendLock
    /** Short arrow frames queued on the writer but not yet
     *  written (guarded by sendLock). Capped at 2 (see sendKey):
     *  a newer arrow evicts the oldest queued one and an
     *  opposite arrow cancels queued stale opposites, so a
     *  backlog never lags behind the finger (logic grafted
     *  from Neel Deb's Muse's session coalesce patch, whose
     *  writer shape differed). Control frames (END_LONG,
     *  power, text, pong) are never counted, evicted or
     *  dropped. A cancelled slot's writer runnable skips the
     *  write. */
    private static final class ArrowSlot {
        final int keyCode;
        volatile boolean cancelled;
        ReceiptTag tag;
        ArrowSlot(int keyCode) { this.keyCode = keyCode; }
    }
    private final java.util.ArrayDeque<ArrowSlot> pendingArrows =
            new java.util.ArrayDeque<>();

    /** ControlCore receipt tag: one per user command frame.
     *  Reported exactly once: WRITTEN after writeFrame
     *  flush, UNWRITTEN when drained/cancelled/stale-epoch
     *  before writing, UNCERTAIN when a write fails after
     *  some DEL frames landed. Protocol frames carry no
     *  tag and are never receipted. */
    interface ReceiptSink {
        void onWritten(long commandId, long epoch);
        void onUnwritten(long commandId, long epoch);
        void onUncertain(long commandId, long epoch);
    }

    private static final class ReceiptTag {
        final long commandId;
        final long epoch;
        final ReceiptSink sink;
        final AtomicBoolean done = new AtomicBoolean(false);
        ReceiptTag(long commandId, long epoch,
                   ReceiptSink sink) {
            this.commandId = commandId;
            this.epoch = epoch;
            this.sink = sink;
        }
        void written() {
            if (sink != null && done.compareAndSet(false, true)) {
                sink.onWritten(commandId, epoch);
            }
        }
        void unwritten() {
            if (sink != null && done.compareAndSet(false, true)) {
                sink.onUnwritten(commandId, epoch);
            }
        }
        void uncertain() {
            if (sink != null && done.compareAndSet(false, true)) {
                sink.onUncertain(commandId, epoch);
            }
        }
    }

    private volatile long coreEpoch;
    private final java.util.Set<ReceiptTag> pendingTags =
            new java.util.HashSet<>(); // guarded by sendLock

    void setCoreEpoch(long epoch) { coreEpoch = epoch; }
    long coreEpoch() { return coreEpoch; }

    /** Inbound silence age; Long.MAX_VALUE when no frame
     *  has ever arrived on this session. */
    long inboundAgeMs() {
        long t = lastInboundNanos;
        if (t <= 0L) return Long.MAX_VALUE;
        return Math.max(0L,
                (System.nanoTime() - t) / 1_000_000L);
    }

    /** Suspect for ControlCore: configured, ping
     *  negotiated, and silent past the suspect gate.
     *  A TV that never negotiated ping is never suspect
     *  on silence alone (no liveness evidence either way;
     *  the lease/receipt path owns that case). */
    boolean suspectBeyond(long ms) {
        return isOpen() && configured
                && (active & FEATURE_PING) != 0
                && silentBeyond(ms);
    }

    private void drainPendingTags(boolean uncertain) {
        java.util.List<ReceiptTag> drained;
        synchronized (sendLock) {
            drained = new java.util.ArrayList<>(pendingTags);
            pendingTags.clear();
        }
        for (ReceiptTag tag : drained) {
            if (uncertain) tag.uncertain();
            else tag.unwritten();
        }
    }
    private static final int MAX_PENDING_ARROWS = 2;
    /** Last inbound frame time (TV pings ~5s): half-open
     *  detection for a TV that vanished into standby without
     *  closing the socket. */
    private volatile long lastInboundAt;
    /** Monotonic twin of lastInboundAt (A27): wall-clock
     *  jumps must neither mask nor fake staleness. */
    private volatile long lastInboundNanos;
    /** remote_configure seen: staleness is only judged after
     *  it (pre-configure silence is the ready deadline's
     *  job, A1/A27). */
    private volatile boolean configured;
    private final AtomicBoolean closedNotified = new AtomicBoolean(false);
    private final AtomicBoolean closeStarted = new AtomicBoolean(false);
    /** BG: counted down when this session's socket is
     *  ACTUALLY closed (close thread / closeSync), so the
     *  next connect can serialize behind it instead of
     *  racing a still-open old session onto the TV. */
    private final CountDownLatch socketClosed =
            new CountDownLatch(1);
    private volatile ScheduledFuture<?> forceCloseFuture;
    private final AtomicBoolean connectStarted = new AtomicBoolean(false);
    private final AtomicBoolean failStarted = new AtomicBoolean(false);
    private final AtomicBoolean readyNotified = new AtomicBoolean(false);
    private volatile SSLSocket socket;
    private volatile OutputStream out;
    private volatile boolean closed;
    private volatile int active = FEATURE_PING | FEATURE_KEY;
    private volatile int imeCounter;
    private volatile int fieldCounter;
    // AE: live counters arrive on remote_ime_key_inject (20,
    // app_info.counter + text_field_status.counter_field) and
    // remote_ime_show_request (22, counter_field). The inbound
    // remote_ime_batch_edit (21) counters are a stale 1/1
    // placeholder on real TVs: echoing those silently drops
    // every edit in a real InputConnection field (Crunchyroll),
    // while no-InputConnection apps (YouTube, field_counter 0,
    // synthesised keys) still appear to work. 21 is therefore
    // only a pre-live fallback, never an overwrite. Note
    // field_counter 0 is a live value, hence a separate flag.
    private volatile boolean liveImeCounter;
    private volatile boolean liveFieldCounter;

    /**
     * @param pinSha256 the pin captured at pairing
     *        (RemoteIdentityChunk.pinFor); must be 32 bytes —
     *        an unpinned session is refused outright.
     */
    RemoteSessionChunk(RemoteIdentityChunk identity, String host,
                       byte[] pinSha256, Listener listener) {
        this(identity, host, pinSha256, listener, TCP_TIMEOUT_MS);
    }

    RemoteSessionChunk(RemoteIdentityChunk identity, String host,
                       byte[] pinSha256, Listener listener,
                       int tcpTimeoutMs) {
        this(identity, host, pinSha256, listener, tcpTimeoutMs,
                HANDSHAKE_TIMEOUT_MS);
    }

    /** Bounded-handshake variant for the post-pair probe
     *  (7.5.3): the TV just paired, so it is awake — a
     *  standby-length handshake budget would only strand
     *  the pairing dialog. Clamped to [1s, standby cap]. */
    RemoteSessionChunk(RemoteIdentityChunk identity, String host,
                       byte[] pinSha256, Listener listener,
                       int tcpTimeoutMs, int handshakeTimeoutMs) {
        RemoteIdentityChunk.requirePrivateHost(host);
        if (pinSha256 == null || pinSha256.length != 32) {
            throw new IllegalArgumentException(
                    "a paired TV pin is required; pair first");
        }
        if (listener == null) throw new IllegalArgumentException("listener required");
        if (identity == null) throw new IllegalArgumentException("identity required");
        this.identity = identity;
        this.tcpTimeoutMs = Math.max(1_000,
                Math.min(tcpTimeoutMs, TCP_TIMEOUT_STANDBY_MS));
        this.handshakeTimeoutMs = Math.max(1_000,
                Math.min(handshakeTimeoutMs,
                        HANDSHAKE_TIMEOUT_MS));
        this.host = host;
        this.pin = pinSha256.clone();
        this.listener = listener;
    }

    /**
     * Connects (pin-checked TLS) and starts the reader thread.
     * Listener.onReady fires on the main thread once the TV
     * accepts commands. Blocks: call off the UI thread. One
     * connect per instance; make a new session to reconnect.
     */
    void connect() throws IOException {
        // Exactly one connect attempt per instance, even racing
        // callers: a second socket can never leak.
        if (!connectStarted.compareAndSet(false, true)) {
            throw new IllegalStateException("already connected");
        }
        if (closed) throw new IllegalStateException("session closed");
        // Split connect bound (A3, revised 29 Dec): TCP
        // escalates per consecutive failure (see
        // tcpTimeoutForAttempt — flat 4s starved a standby
        // TV's SYN retransmits), and the TLS handshake gets
        // its own patient budget. Then 20s
        // read silence = dead (the TV pings every ~5s).
        if (closed) throw new IOException("session closed");
        // CQ: Pocket RemoteSession.connect exact — 20s.
        SSLSocket s = identity.connectPinned(host, PORT, pin,
                20_000, 20_000, connectHandle);
        lastInboundAt = System.currentTimeMillis();
        lastInboundNanos = System.nanoTime();
        socket = s;
        if (closed) {
            // close() ran while connecting and saw no socket yet.
            RemoteIdentityChunk.closeAsync(s,
                    socketClosed::countDown);
            throw new IOException("session closed while connecting");
        }
        out = s.getOutputStream();
        final InputStream in = s.getInputStream();
        Thread t = new Thread(new Runnable() {
            @Override public void run() { readLoop(in); }
        }, "nexplayer-tv-remote");
        t.setDaemon(true);
        t.start();
        postMain(new Runnable() {
            @Override public void run() { listener.onTransportUp(); }
        });
        // Write watchdog (VAPT M2): a TV that stops reading
        // wedges the writer mid-frame; 10s of that is a dead
        // session, not a queue to keep feeding. fail() closes
        // the socket, which unblocks the writer.
        writeWatchdog = RemoteIdentityChunk.scheduleRepeating(
                new Runnable() {
                    @Override public void run() {
                        long started = writeStartedAt;
                        if (!closed && started > 0L
                                && System.currentTimeMillis() - started
                                        > 10_000L) {
                            fail(new IOException(
                                    "the TV stopped reading"));
                        }
                    }
                }, 2_000L);
    }

    boolean isOpen() {
        SSLSocket s = socket;
        return s != null && !closed && !s.isClosed();
    }

    /** BG: queue this session's socket close (deduped in
     *  RemoteIdentityChunk) and release awaitSocketClosed
     *  when it lands. The one close funnel for close(),
     *  force-close, fail() and closed-while-connecting, so
     *  they can never triple-queue behind each other. */
    private void queueSocketClose() {
        RemoteIdentityChunk.closeAsync(socket,
                socketClosed::countDown);
    }

    /** BG close-before-connect: wait (background thread
     *  only, bounded) until this session's socket close has
     *  actually finished. A session that never connected
     *  and was never closed has nothing to wait for only
     *  when close() already ran; callers pass the session
     *  they just closed. @return true if closed in time. */
    boolean awaitSocketClosed(long timeoutMs) {
        try {
            return socketClosed.await(
                    Math.max(0L, timeoutMs),
                    TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    /**
     * Half-open link: socket looks open but the TV has sent
     * nothing (not even its ~5s ping) for 15s — it left the
     * network into standby without a close. Only judged when
     * the ping feature was negotiated; a TV that never pings
     * is never called stale. The caller reconnects (and, for
     * power, wakes) instead of pressing into the void.
     */
    /** BQ: no inbound frame for this long (any ping
     *  negotiation state). A notification Power press
     *  must not trust such a retained session after a
     *  long lock — it may be half-open. */
    boolean silentBeyond(long ms) {
        return lastInboundNanos > 0L
                && System.nanoTime() - lastInboundNanos
                        > ms * 1_000_000L;
    }

    boolean isStale() {
        return isOpen() && configured
                && (active & FEATURE_PING) != 0
                && lastInboundNanos > 0L
                && System.nanoTime() - lastInboundNanos
                        > 15_000_000_000L;
    }

    /** Fields that prove a live protocol peer (A27). Empty
     *  or unknown-only frames must not refresh liveness.
     *  Pure, guard-tested. */
    static boolean isKnownField(int number) {
        switch (number) {
            case 1: case 2: case 8: case 20: case 21:
            case 22: case 40: case 50:
                return true;
            default:
                return false;
        }
    }

    /** CX explicit-press re-assert on live session. */
    boolean reassertActive() {
        if (!isOpen() || !configured) return false;
        synchronized (sendLock) {
            return sendLocked(setActiveMessage(active), null,
                    false, COALESCE_ACTIVE, null);
        }
    }

    /** Short key press. @return false if not connected. */
    boolean sendKey(int keyCode) {
        return sendKey(keyCode, KEY_SHORT);
    }

    /**
     * Key press with direction KEY_SHORT / KEY_START_LONG /
     * KEY_END_LONG. A repeated START_LONG for a key already held
     * is dropped; END_LONG is always sent. Held keys are
     * released by releaseAllKeys() and by close().
     *
     * @return false if not connected (the press is dropped; the
     *         caller decides whether to reconnect).
     */
    boolean sendKey(int keyCode, int direction) {
        return sendKey(keyCode, direction, 0L, null);
    }

    /** Receipt variant: commandId/sink from ControlCore.
     *  @return true means QUEUED on the writer, never
     *  written; the sink reports the real outcome. */
    boolean sendKey(int keyCode, int direction,
                    long commandId, ReceiptSink sink) {
        if (keyCode <= 0) throw new IllegalArgumentException("bad key code");
        if (direction != KEY_SHORT && direction != KEY_START_LONG
                && direction != KEY_END_LONG) {
            throw new IllegalArgumentException("bad key direction " + direction);
        }
        synchronized (sendLock) {
            ReceiptTag tag = sink == null ? null
                    : new ReceiptTag(commandId, coreEpoch, sink);
            if (direction == KEY_START_LONG && heldKeys.contains(keyCode)) {
                // Already-held: no frame written for this
                // command; receipt must not claim WRITTEN.
                if (tag != null) tag.unwritten();
                return isOpen();
            }
            if (keyCode == KEY_DEL && direction == KEY_SHORT) {
                return sendDelLocked(tag);
            }
            ArrowSlot slot = null;
            if (direction == KEY_SHORT && isArrow(keyCode)) {
                // Direction change: queued opposite arrows are
                // stale intent, cancel them before they write.
                for (java.util.Iterator<ArrowSlot> it =
                        pendingArrows.iterator(); it.hasNext(); ) {
                    ArrowSlot q = it.next();
                    if (isOppositeArrow(q.keyCode, keyCode)) {
                        q.cancelled = true;
                        if (q.tag != null) q.tag.unwritten();
                        it.remove();
                    }
                }
                while (pendingArrows.size() >= MAX_PENDING_ARROWS) {
                    // Newest wins: evict the oldest queued arrow.
                    ArrowSlot evicted = pendingArrows.pollFirst();
                    evicted.cancelled = true;
                    if (evicted.tag != null) {
                        evicted.tag.unwritten();
                    }
                }
                slot = new ArrowSlot(keyCode);
                slot.tag = tag;
                pendingArrows.addLast(slot);
            }
            boolean sent = sendLocked(keyMessage(keyCode, direction), slot,
                    direction == KEY_END_LONG, COALESCE_NONE, tag);
            if (!sent && slot != null) pendingArrows.remove(slot);
            if (sent && direction == KEY_START_LONG) heldKeys.add(keyCode);
            if (direction == KEY_END_LONG) heldKeys.remove(keyCode);
            return sent;
        }
    }

    /** Short VOLUME_UP press. @return false if not connected. */
    boolean volumeUp() {
        return sendKey(KEY_VOLUME_UP);
    }

    /** Short VOLUME_DOWN press. @return false if not connected. */
    boolean volumeDown() {
        return sendKey(KEY_VOLUME_DOWN);
    }

    /** Short VOLUME_MUTE press. @return false if not connected. */
    boolean mute() {
        return sendKey(KEY_VOLUME_MUTE);
    }

    /** Short POWER press. @return false if not connected. */
    boolean power() {
        return sendKey(KEY_POWER);
    }

    /**
     * Stuck-key guard: sends END_LONG for every key currently
     * held via START_LONG. Call on touch cancel, page leave and
     * any UI teardown; close() calls it too.
     */
    void releaseAllKeys() {
        synchronized (sendLock) {
            for (Integer keyCode : new HashSet<>(heldKeys)) {
                sendLocked(keyMessage(keyCode, KEY_END_LONG), null,
                        true, COALESCE_NONE, null);
            }
            heldKeys.clear();
        }
    }

    /**
     * Inserts {@code text} into the TV's focused field at
     * offset 0 (IME batch edit) with the live counters the
     * TV last reported on 20/22. Empty text is refused here
     * (the TV ignores an empty edit value); clearing a
     * field is DEL keys, owned by the caller.
     * @return false if not connected or text empty.
     */
    boolean sendText(String text) {
        return sendText(text, 0, 0);
    }

    /** Diff batch edit (AF): {@code text} is only the
     *  inserted diff, and selStart/selEnd are the insertion
     *  range in the OLD field (UTF-16 offsets, usually
     *  start=end=insertion point). They may exceed the
     *  diff's own length — appending to a long field sends
     *  a 1-char diff at offset fieldLength — so they clamp
     *  to the field cap, never to the diff length. */
    boolean sendText(String text, int selStart, int selEnd) {
        return sendText(text, selStart, selEnd, 0L, null);
    }

    boolean sendText(String text, int selStart, int selEnd,
                     long commandId, ReceiptSink sink) {
        // Hard cap (VAPT M2): a huge paste is truncated here as
        // a backstop; the typing page caps its field at the
        // same length so mirroring stays in sync.
        String capped = RemotePbChunk.capText(text);
        if (capped.isEmpty()) {
            if (sink != null) {
                new ReceiptTag(commandId, coreEpoch, sink)
                        .unwritten();
            }
            return false;
        }
        synchronized (sendLock) {
            // Counters read here, at queue-for-write time,
            // never stamped earlier by the caller.
            return sendLocked(textMessage(capped, selStart, selEnd,
                    imeCounter, fieldCounter), null, false,
                    COALESCE_NONE, sink == null ? null
                            : new ReceiptTag(commandId,
                                    coreEpoch, sink));
        }
    }

    /**
     * Opens an app/link on the TV: "market://launch?id=<package>"
     * or an http(s) URL. Anything else is refused.
     * @return false if not connected.
     */
    boolean launchApp(String link) {
        return launchApp(link, 0L, null);
    }

    boolean launchApp(String link, long commandId,
                      ReceiptSink sink) {
        if (!isValidLaunchLink(link)) {
            throw new IllegalArgumentException("unsupported app link");
        }
        synchronized (sendLock) {
            return sendLocked(new RemotePbChunk.Writer()
                    .message(90, new RemotePbChunk.Writer().string(1, link))
                    .toBytes(), null, false, COALESCE_NONE,
                    sink == null ? null : new ReceiptTag(
                            commandId, coreEpoch, sink));
        }
    }

    /**
     * Launch-link gate (VAPT L8): a market link must carry
     * exactly one well-formed package id and nothing else; an
     * http(s) link must parse, have a host, carry no userinfo
     * and stay within a sane length. No control characters or
     * spaces anywhere. Pure, guard-tested.
     */
    static boolean isValidLaunchLink(String link) {
        if (link == null || link.isEmpty() || link.length() > 2_048) {
            return false;
        }
        for (int i = 0; i < link.length(); i++) {
            char c = link.charAt(i);
            if (c <= 0x20 || c == 0x7F) return false;
        }
        String market = "market://launch?id=";
        if (link.startsWith(market)) {
            return RemoteAppsChunk.isValidPackage(
                    link.substring(market.length()));
        }
        if (!link.startsWith("https://") && !link.startsWith("http://")) {
            return false;
        }
        try {
            URI uri = new URI(link);
            return uri.getHost() != null && uri.getUserInfo() == null;
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * Releases held keys, then closes. Does NOT fire onClosed —
     * that callback is only for connections that die on their own.
     */
    @Override
    public void close() {
        if (!closeStarted.compareAndSet(false, true)) return;
        releaseAllKeys(); // END_LONG frames queue first
        closed = true;
        // Abort an in-flight connect off-thread. A live session
        // must NOT be handle-cancelled here: that closed the
        // SSLSocket synchronously on the caller (main thread in
        // onStop -> TLS close_notify write ->
        // NetworkOnMainThreadException, the 7.5.0 crash) and
        // would cut off the queued END_LONG releases. Live
        // sessions close on the writer below, behind END_LONG,
        // with forceCloseLater() as the wedged-writer bound.
        if (out == null) connectHandle.cancelAsync();
        stopWatchdog();
        if (socket == null && out == null
                && !connectStarted.get()) {
            socketClosed.countDown(); // never connected
        }
        forceCloseLater();
        // Socket closes on the writer, behind END_LONG.
        try {
            writer.execute(new Runnable() {
                @Override public void run() {
                    ScheduledFuture<?> f = forceCloseFuture;
                    if (f != null) f.cancel(false);
                    queueSocketClose();
                }
            });
        } catch (RejectedExecutionException ignored) {
            // Writer full/stopped: still never close on the
            // caller's thread.
            queueSocketClose();
        }
        writer.shutdown();
        // No tag drain here: queued writer tasks still run
        // in order ahead of socket close and report their
        // own WRITTEN/UNWRITTEN. Draining now would requeue
        // a frame that then writes — duplicate toggle.
        // Wedged writer: force-close path drains instead.
    }

    /** Synchronous close for a background thread only
     *  (7.5.3 post-pair probe): close_notify leaves now, so
     *  the TV frees the session slot before the real pad
     *  connect. Never call on the main thread. Does NOT
     *  fire onClosed (user-initiated, like close()).
     *  Idempotent with close(). */
    void closeSync() {
        if (!closeStarted.compareAndSet(false, true)) return;
        closed = true;
        stopWatchdog();
        SSLSocket s = socket;
        if (s != null) {
            try { s.setSoTimeout(2_000); } catch (Exception ignored) {}
        }
        connectHandle.cancel();
        if (s != null) {
            try { s.close(); } catch (Exception ignored) {}
        }
        writer.shutdownNow();
        drainPendingTags(false);
        socketClosed.countDown();
        synchronized (sendLock) {
            heldKeys.clear();
            pendingArrows.clear();
            delSlot = null;
            lastQueued = null;
            pongQueued = configureQueued = activeQueued = false;
        }
        synchronized (pendingMain) {
            pendingMain.clear();
        }
    }

    // ---- message builders (pure, JVM-tested) ---------------------

    static byte[] keyMessage(int keyCode, int direction) {
        return new RemotePbChunk.Writer()
                .message(10, new RemotePbChunk.Writer()
                        .varint(1, keyCode).varint(2, direction))
                .toBytes();
    }

    static byte[] textMessage(String text, int imeCounter,
                              int fieldCounter) {
        String capped = RemotePbChunk.capText(text);
        return textMessage(capped, 0, 0,
                imeCounter, fieldCounter);
    }

    /** Batch edit carrying an inserted diff and its
     *  insertion range in the old field (AF). Indices are
     *  UTF-16 code units (Android EditText semantics);
     *  both ends clamp to [0, MAX_TEXT_CHARS] and order
     *  start <= end. Pure, guard-tested. */
    static byte[] textMessage(String text, int selStart,
                              int selEnd, int imeCounter,
                              int fieldCounter) {
        text = RemotePbChunk.capText(text);
        int[] sel = clampSelection(
                RemotePbChunk.MAX_TEXT_CHARS, selStart, selEnd);
        RemotePbChunk.Writer field = new RemotePbChunk.Writer()
                .varint(1, sel[0]).varint(2, sel[1])
                .string(3, text);
        RemotePbChunk.Writer edit = new RemotePbChunk.Writer()
                .varint(1, 1).message(2, field);
        return new RemotePbChunk.Writer()
                .message(21, new RemotePbChunk.Writer()
                        .varint(1, imeCounter).varint(2, fieldCounter)
                        .message(3, edit))
                .toBytes();
    }

    /** Clamp/order a selection into [0, length]. Pure. */
    static int[] clampSelection(int length, int start, int end) {
        return RemotePbChunk.clampSelection(length, start, end);
    }

    /** Parsed text_field_status (AE): 1 counter_field,
     *  2 value, 3 selection start, 4 selection end, 6 label.
     *  (The label is field 6, not 3 — 3 is the cursor start,
     *  so password masking keyed off a varint and never fired
     *  from a real status.) */
    static final class ImeFieldState {
        int imeCounter;
        boolean hasImeCounter;
        int fieldCounter;
        boolean hasFieldCounter;
        String text = "";
        boolean hasStatus;
        int selStart;
        int selEnd;
        String label = "";
    }

    /** Status sub-message fields -> state. Pure. */
    static ImeFieldState parseTextFieldStatus(
            List<RemotePbChunk.Field> fields) {
        ImeFieldState st = new ImeFieldState();
        if (fields == null) return st;
        st.hasStatus = true;
        RemotePbChunk.Field f;
        if ((f = RemotePbChunk.find(fields, 1)) != null
                && f.wire == 0) {
            st.fieldCounter = (int) f.num;
            st.hasFieldCounter = true;
        }
        if ((f = RemotePbChunk.find(fields, 2)) != null) {
            // Malformed value: adopt counters, never report
            // a fabricated empty field that clears typing.
            if (f.wire != 2) st.hasStatus = false;
            else st.text = RemotePbChunk.capText(f.str());
        }
        boolean hasStart = (f = RemotePbChunk.find(fields, 3)) != null
                && f.wire == 0;
        if (hasStart) st.selStart = (int) f.num;
        boolean hasEnd = (f = RemotePbChunk.find(fields, 4)) != null
                && f.wire == 0;
        if (hasEnd) st.selEnd = (int) f.num;
        if (!hasStart && !hasEnd && !st.text.isEmpty()) {
            // Selection omitted (proto default): seed at end,
            // the prior behaviour, not forced cursor-at-0.
            st.selStart = st.selEnd = st.text.length();
        } else if (hasStart && !hasEnd) {
            st.selEnd = st.selStart;
        } else if (!hasStart && hasEnd) {
            st.selStart = st.selEnd;
        }
        if ((f = RemotePbChunk.find(fields, 6)) != null
                && f.wire == 2) {
            st.label = RemotePbChunk.capText(f.str());
        }
        int[] sel = clampSelection(st.text.length(),
                st.selStart, st.selEnd);
        st.selStart = sel[0];
        st.selEnd = sel[1];
        return st;
    }

    /** remote_ime_key_inject (20) body -> live counters +
     *  field state: 1 app_info{1 counter, 12 package},
     *  2 text_field_status. Pure, guard-tested. */
    static ImeFieldState parseImeKeyInject(
            List<RemotePbChunk.Field> msg) {
        ImeFieldState st = new ImeFieldState();
        if (msg == null) return st;
        RemotePbChunk.Field app = RemotePbChunk.find(msg, 1);
        if (app != null && app.wire == 2) {
            RemotePbChunk.Field c =
                    RemotePbChunk.find(app.sub(), 1);
            if (c != null && c.wire == 0) {
                st.imeCounter = (int) c.num;
                st.hasImeCounter = true;
            }
        }
        RemotePbChunk.Field status = RemotePbChunk.find(msg, 2);
        if (status != null && status.wire == 2) {
            ImeFieldState s = parseTextFieldStatus(status.sub());
            s.imeCounter = st.imeCounter;
            s.hasImeCounter = st.hasImeCounter;
            return s;
        }
        return st;
    }

    /** remote_ime_show_request (22) body -> field state
     *  (2 text_field_status; no ime counter on this one). */
    static ImeFieldState parseImeShowRequest(
            List<RemotePbChunk.Field> msg) {
        if (msg == null) return new ImeFieldState();
        RemotePbChunk.Field status = RemotePbChunk.find(msg, 2);
        if (status == null || status.wire != 2) {
            return new ImeFieldState();
        }
        return parseTextFieldStatus(status.sub());
    }

    // ---- wire ----------------------------------------------------

    /** Posts a state callback to the main thread, dropped if the
     *  session has closed by delivery time (no stale onReady /
     *  onVolume after close or onClosed). onClosed itself does
     *  not go through here — it must always fire. */
    private void postMain(final Runnable r) {
        main.post(new Runnable() {
            @Override public void run() {
                if (!closed) r.run();
            }
        });
    }

    /** Latest-wins coalescing for high-frequency callbacks
     *  (VAPT M3): a flood of volume/text/keyboard frames becomes
     *  one main-thread drain carrying only the newest value of
     *  each kind, never one post per frame. */
    private void postMainCoalesced(String key, Runnable r) {
        synchronized (pendingMain) {
            pendingMain.put(key, r);
            if (mainDrainQueued) return;
            mainDrainQueued = true;
        }
        main.post(new Runnable() {
            @Override public void run() {
                java.util.List<Runnable> drain;
                synchronized (pendingMain) {
                    drain = new java.util.ArrayList<>(pendingMain.values());
                    pendingMain.clear();
                    mainDrainQueued = false;
                }
                if (closed) return;
                for (Runnable task : drain) task.run();
            }
        });
    }

    private void stopWatchdog() {
        ScheduledFuture<?> w = writeWatchdog;
        writeWatchdog = null;
        if (w != null) w.cancel(false);
    }

    /** close() grace: END_LONG gets first chance on the writer,
     *  but a wedged writer must not keep the socket (and a
     *  stuck key on the TV) alive forever (VAPT M2). */
    private void forceCloseLater() {
        // BG: 1.2s is ample for queued END_LONG on a local
        // link, and bounds how long a wedged writer can hold
        // the old session open against the next connect
        // (which serializes behind this close). Cancelled
        // when the writer's own close runs first; deduped
        // by socket either way — never a second queued close.
        forceCloseFuture = RemoteIdentityChunk.schedule(
                new Runnable() {
            @Override public void run() {
                // Wedged writer bound reached: queued user
                // frames will not write in time; report
                // UNWRITTEN for core requeue exactly once.
                drainPendingTags(false);
                SSLSocket s = socket;
                if (s != null && !s.isClosed()) {
                    queueSocketClose();
                } else {
                    socketClosed.countDown();
                }
            }
        }, 1_200L);
    }

    /**
     * Caller holds sendLock. Queues the frame on the ordered
     * writer and returns immediately — the actual socket write
     * never happens on the caller's thread. @return false only
     * when there is no live session to queue onto; a write that
     * fails on the writer reports through onClosed/reconnect.
     */
    private static boolean isArrow(int keyCode) {
        return keyCode == KEY_UP || keyCode == KEY_DOWN
                || keyCode == KEY_LEFT || keyCode == KEY_RIGHT;
    }

    private boolean sendLocked(final byte[] msg) {
        return sendLocked(msg, null, false, COALESCE_NONE, null);
    }

    /** Caller holds sendLock. DEL repeats coalesce into the
     *  last queued slot when nothing else queued after it. */
    private boolean sendDelLocked(ReceiptTag tag) {
        if (out == null || closed) {
            if (tag != null) tag.unwritten();
            return false;
        }
        if (delSlot != null && !delSlot.started
                && lastQueued == delSlot) {
            if (delSlot.count < RemotePbChunk.MAX_TEXT_CHARS) {
                delSlot.count++;
            }
            if (tag != null) {
                delSlot.tags.add(tag);
                pendingTags.add(tag);
            }
            return true;
        }
        final DelSlot slot = new DelSlot();
        slot.count = 1;
        if (tag != null) slot.tags.add(tag);
        final byte[] delMsg = keyMessage(KEY_DEL, KEY_SHORT);
        if (!queueFrame(delMsg, null, slot, false,
                COALESCE_NONE, tag)) {
            return false;
        }
        delSlot = slot;
        return true;
    }

    /** @param slot queued-arrow slot tracked by the caller, or
     *  null for control frames (never cancelled). The writer
     *  skips a cancelled slot and untracks it either way.
     *  @param priority END_LONG: never dropped for a full queue.
     *  @param coalesceId reply kind that keeps one queued copy. */
    private boolean sendLocked(final byte[] msg, final ArrowSlot slot,
                               boolean priority, int coalesceId,
                               ReceiptTag tag) {
        return queueFrame(msg, slot, null, priority,
                coalesceId, tag);
    }

    /** Caller holds sendLock. Bounded queue accounting lives
     *  here and nowhere else. */
    private boolean queueFrame(final byte[] msg, final ArrowSlot slot,
                               final DelSlot del, boolean priority,
                               int coalesceId,
                               final ReceiptTag tag) {
        final OutputStream o = out;
        if (o == null || closed) {
            if (tag != null) tag.unwritten();
            return false;
        }
        if (coalesceId == COALESCE_PONG && pongQueued) return true;
        if (coalesceId == COALESCE_CONFIGURE && configureQueued) return true;
        if (coalesceId == COALESCE_ACTIVE && activeQueued) return true;
        if (!priority && (pendingFrames >= MAX_PENDING_FRAMES
                || pendingBytes + msg.length > MAX_PENDING_BYTES)) {
            // Queue full (TV not reading): drop normal frames,
            // the write watchdog fails the session shortly.
            if (tag != null) tag.unwritten();
            return false;
        }
        if (tag != null) pendingTags.add(tag);
        pendingFrames++;
        pendingBytes += msg.length;
        if (coalesceId == COALESCE_PONG) pongQueued = true;
        if (coalesceId == COALESCE_CONFIGURE) configureQueued = true;
        if (coalesceId == COALESCE_ACTIVE) activeQueued = true;
        lastQueued = del != null ? del : new Object();
        try {
            writer.execute(new Runnable() {
                @Override public void run() {
                    synchronized (sendLock) {
                        pendingFrames--;
                        pendingBytes -= msg.length;
                        if (coalesceId == COALESCE_PONG) pongQueued = false;
                        if (coalesceId == COALESCE_CONFIGURE) {
                            configureQueued = false;
                        }
                        if (coalesceId == COALESCE_ACTIVE) {
                            activeQueued = false;
                        }
                    }
                    boolean wroteAny = false;
                    try {
                        if (tag != null
                                && tag.epoch != coreEpoch) {
                            // Stale epoch: never write.
                            tag.unwritten();
                        } else if (del != null) {
                            int count;
                            synchronized (sendLock) {
                                del.started = true;
                                count = del.count;
                                if (delSlot == del) delSlot = null;
                            }
                            final byte[] delFrame = msg;
                            int delWritten = 0;
                            // Chunked: a long DEL blast must
                            // not starve control frames or
                            // hide from the write watchdog.
                            for (int i = 0; i < count; i++) {
                                if (closed
                                        || (tag != null
                                                && tag.epoch
                                                        != coreEpoch)) {
                                    break;
                                }
                                writeStartedAt =
                                        System.currentTimeMillis();
                                RemotePbChunk.writeFrame(o, delFrame);
                                wroteAny = true;
                                delWritten++;
                                if ((i + 1)
                                        % RemoteControlCore
                                                .DEL_CHUNK == 0) {
                                    writeStartedAt = 0L;
                                    Thread.yield();
                                }
                            }
                            if (delWritten >= count) {
                                for (ReceiptTag t : del.tags) {
                                    t.written();
                                }
                            } else if (wroteAny) {
                                // Partial DEL blast: some
                                // deletes landed, rest did
                                // not — uncertain, not written.
                                for (ReceiptTag t : del.tags) {
                                    t.uncertain();
                                }
                            } else {
                                for (ReceiptTag t : del.tags) {
                                    t.unwritten();
                                }
                            }
                        } else if (slot != null
                                && slot.cancelled) {
                            if (tag != null) tag.unwritten();
                        } else {
                            writeStartedAt = System.currentTimeMillis();
                            RemotePbChunk.writeFrame(o, msg);
                            wroteAny = true;
                            if (tag != null) tag.written();
                        }
                    } catch (IOException | RuntimeException e) {
                        if (tag != null) {
                            if (wroteAny) tag.uncertain();
                            else tag.unwritten();
                        }
                        if (del != null) {
                            for (ReceiptTag t : del.tags) {
                                if (wroteAny) t.uncertain();
                                else t.unwritten();
                            }
                        }
                        fail(e instanceof IOException
                                ? (IOException) e
                                : new IOException(e));
                    } finally {
                        writeStartedAt = 0L;
                        synchronized (sendLock) {
                            if (tag != null) {
                                pendingTags.remove(tag);
                            }
                            if (del != null) {
                                pendingTags.removeAll(del.tags);
                            }
                            if (slot != null) {
                                pendingArrows.remove(slot);
                            }
                        }
                    }
                }
            });
            return true;
        } catch (RejectedExecutionException e) {
            pendingFrames--;
            pendingBytes -= msg.length;
            if (tag != null) {
                pendingTags.remove(tag);
                tag.unwritten();
            }
            if (coalesceId == COALESCE_PONG) pongQueued = false;
            if (coalesceId == COALESCE_CONFIGURE) configureQueued = false;
            if (coalesceId == COALESCE_ACTIVE) activeQueued = false;
            return false;
        }
    }

    private static boolean isOppositeArrow(int a, int b) {
        return (a == KEY_LEFT && b == KEY_RIGHT)
                || (a == KEY_RIGHT && b == KEY_LEFT)
                || (a == KEY_UP && b == KEY_DOWN)
                || (a == KEY_DOWN && b == KEY_UP);
    }

    private boolean send(RemotePbChunk.Writer msg, int coalesceId) {
        synchronized (sendLock) {
            return sendLocked(msg.toBytes(), null, false, coalesceId, null);
        }
    }

    private void readLoop(InputStream in) {
        // Inbound rate bound (VAPT M3): a real TV sends a ping
        // every ~5s plus occasional state; 100 frames/s is far
        // above honest use. Beyond it the session is failed
        // rather than letting the peer burn reader/main CPU.
        long windowStart = System.currentTimeMillis();
        int inWindow = 0;
        try {
            while (!closed) {
                byte[] frame = RemotePbChunk.readFrame(in);
                long now = System.currentTimeMillis();
                if (now - windowStart >= 1_000L) {
                    windowStart = now;
                    inWindow = 0;
                }
                if (++inWindow > 100) {
                    throw new IOException("the TV is flooding frames");
                }
                handle(RemotePbChunk.parse(frame));
            }
        } catch (IOException | RuntimeException e) {
            fail(e);
        }
    }

    /** remote_configure reply: negotiated active bits + the
     *  device-info shape the protocol expects. Pure. */
    static byte[] configureMessage(int active) {
        RemotePbChunk.Writer info = new RemotePbChunk.Writer()
                .varint(3, 1).string(4, "1")
                .string(5, "atvremote").string(6, "1.0.0");
        return new RemotePbChunk.Writer().message(1,
                new RemotePbChunk.Writer().varint(1, active)
                        .message(2, info)).toBytes();
    }

    /** remote_set_active: the active feature bits. Same field
     *  and value whether the TV asked (field 2) or we send it
     *  proactively right after configure. Pure. */
    static byte[] setActiveMessage(int active) {
        return new RemotePbChunk.Writer().message(2,
                new RemotePbChunk.Writer().varint(1, active))
                .toBytes();
    }

    private void handle(List<RemotePbChunk.Field> msg) {
        // Liveness only from known fields (A27): an empty or
        // unknown-only frame stream must not defeat stale
        // detection. Monotonic clock: wall jumps don't count.
        for (RemotePbChunk.Field field : msg) {
            if (isKnownField(field.number)) {
                lastInboundAt = System.currentTimeMillis();
                lastInboundNanos = System.nanoTime();
                postMainCoalesced("inbound", new Runnable() {
                    @Override public void run() {
                        listener.onInbound();
                    }
                });
                break;
            }
        }
        // Independent ifs, never else-if (A2): one RemoteMessage
        // frame may legally bundle several fields (e.g.
        // configure+start, ping+start), and dropping every
        // field after the first can lose remote_start itself —
        // the wake wedge. Replies coalesce per kind, ready
        // fires once, so handling all fields cannot flood.
        // Each field is isolated (A27): a malformed nested
        // sub-message drops that field, not the session.
        RemotePbChunk.Field f;
        if ((f = RemotePbChunk.find(msg, 1)) != null) {
            try { onConfigure(f); } catch (RuntimeException e) {
                logMalformed(1, e);
            }
        }
        if (RemotePbChunk.find(msg, 2) != null) {
            try {
                synchronized (sendLock) {
                    sendLocked(setActiveMessage(active), null,
                            false, COALESCE_ACTIVE, null);
                }
            } catch (RuntimeException e) { logMalformed(2, e); }
        }
        if ((f = RemotePbChunk.find(msg, 8)) != null) {
            try {
                RemotePbChunk.Field v =
                        RemotePbChunk.find(f.sub(), 1);
                send(new RemotePbChunk.Writer().message(9,
                        new RemotePbChunk.Writer().varint(1,
                                v == null ? 0 : v.num)),
                        COALESCE_PONG);
            } catch (RuntimeException e) { logMalformed(8, e); }
        }
        if ((f = RemotePbChunk.find(msg, 40)) != null) {
            try {
                RemotePbChunk.Field started =
                        RemotePbChunk.find(f.sub(), 1);
                final boolean on =
                        started != null && started.num != 0;
                postMain(new Runnable() {
                    @Override public void run() {
                        listener.onPower(on);
                        if (readyNotified.compareAndSet(
                                false, true)) {
                            listener.onReady();
                        }
                    }
                });
            } catch (RuntimeException e) { logMalformed(40, e); }
        }
        if ((f = RemotePbChunk.find(msg, 50)) != null) {
            try { onVolumeFrame(f); }
            catch (RuntimeException e) { logMalformed(50, e); }
        }
        if ((f = RemotePbChunk.find(msg, 22)) != null) {
            try {
                postMainCoalesced("keyboard", new Runnable() {
                    @Override public void run() {
                        listener.onKeyboard();
                    }
                });
                // Live field_counter rides the show request.
                reportText(parseImeShowRequest(f.sub()));
            } catch (RuntimeException e) { logMalformed(22, e); }
        }
        if ((f = RemotePbChunk.find(msg, 20)) != null) {
            // Live ime + field counters ride key_inject (AE).
            try { reportText(parseImeKeyInject(f.sub())); }
            catch (RuntimeException e) { logMalformed(20, e); }
        }
        if ((f = RemotePbChunk.find(msg, 21)) != null) {
            try {
                // Inbound batch-edit counters are a stale 1/1
                // placeholder on real TVs (AE): only a fallback
                // until a live 20/22 has been seen, never an
                // overwrite of live values.
                // Per-counter fallback: a live field_counter
                // from 22 must not block the ime fallback, and
                // vice versa.
                List<RemotePbChunk.Field> v = f.sub();
                RemotePbChunk.Field a =
                        RemotePbChunk.find(v, 1);
                RemotePbChunk.Field b =
                        RemotePbChunk.find(v, 2);
                if (!liveImeCounter && a != null && a.wire == 0) {
                    imeCounter = (int) a.num;
                }
                if (!liveFieldCounter && b != null
                        && b.wire == 0) {
                    fieldCounter = (int) b.num;
                }
            } catch (RuntimeException e) { logMalformed(21, e); }
        }
    }

    private static void logMalformed(int field, RuntimeException e) {
        NexLog.note("remote", "malformed field " + field
                + " dropped: " + e.getClass().getSimpleName());
    }

    private void onConfigure(RemotePbChunk.Field f) {
        RemotePbChunk.Field features =
                RemotePbChunk.find(f.sub(), 1);
        active = (features == null ? FEATURE_PING | FEATURE_KEY
                : (int) features.num) & WANTED;
        boolean firstConfigure = !configured;
        configured = true;
        if (firstConfigure) {
            // Posted before any bundled remote_start's
            // onReady post (handle() order), so the
            // controller sees configure -> ready in order.
            postMain(new Runnable() {
                @Override public void run() {
                    listener.onConfigured();
                }
            });
        }
        synchronized (sendLock) {
            sendLocked(configureMessage(active), null, false,
                    COALESCE_CONFIGURE, null);
            // CX: proactive set_active right after configure
            // (pre-CQ behaviour). A standby TV may wait for
            // this before remote_start; without it the
            // session configures but never becomes ready
            // and wake replay never runs. Coalesced, so a
            // TV field-2 request cannot flood duplicates.
            sendLocked(setActiveMessage(active), null, false,
                    COALESCE_ACTIVE, null);
        }
    }

    private void onVolumeFrame(RemotePbChunk.Field f) {
        List<RemotePbChunk.Field> v = f.sub();
        RemotePbChunk.Field max = RemotePbChunk.find(v, 6);
        RemotePbChunk.Field level = RemotePbChunk.find(v, 7);
        RemotePbChunk.Field muted = RemotePbChunk.find(v, 8);
        final int mx = clampVolume(max == null ? 0 : max.num,
                10_000);
        final int lvl = clampVolume(level == null ? 0 : level.num,
                mx > 0 ? mx : 10_000);
        final boolean mut = muted != null && muted.num != 0;
        postMainCoalesced("volume", new Runnable() {
            @Override public void run() {
                listener.onVolume(lvl, mx, mut);
            }
        });
    }

    private static int clampVolume(long value, int cap) {
        if (value < 0) return 0;
        return value > cap ? cap : (int) value;
    }

    /**
     * Whether a TV field label names a secret field. The
     * protocol sends no input type, only this label (field 3
     * of the text-field status), so masking keys off it and
     * stays off when the label says nothing (VAPT M5). Pure.
     */
    static boolean isPasswordLabel(String label) {
        if (label == null) return false;
        String l = label.toLowerCase(Locale.ROOT);
        if (l.contains("password") || l.contains("passcode")
                || l.contains("passphrase") || l.contains("secret")
                || l.contains("one-time") || l.contains("otp")) {
            return true;
        }
        // "PIN" as a word, not inside "shopping"/"typing".
        for (String word : l.split("[^a-z0-9]+")) {
            if (word.equals("pin")) return true;
        }
        return false;
    }

    /** Adopt live counters from a 20/22 state, then report
     *  text + selection + password hint to the UI. Counters
     *  update even when the status carries no value (empty
     *  field): focus changed, and the next edit must echo
     *  the new pair or the TV discards it (AE). */
    private void reportText(ImeFieldState st) {
        if (st == null) return;
        if (st.hasImeCounter) {
            imeCounter = st.imeCounter;
            liveImeCounter = true;
        }
        if (st.hasFieldCounter) {
            fieldCounter = st.fieldCounter;
            liveFieldCounter = true;
        }
        // No (valid) status: counters adopted above, but do
        // not fabricate an empty field / clear typing seed.
        if (!st.hasStatus) return;
        final String text = st.text;
        final int selStart = st.selStart;
        final int selEnd = st.selEnd;
        final boolean passwordLikely = isPasswordLabel(st.label);
        postMainCoalesced("text", new Runnable() {
            @Override public void run() {
                listener.onTextField(text, passwordLikely,
                        selStart, selEnd);
            }
        });
    }

    private void fail(final Exception e) {
        // Exactly one failure path runs, however many threads
        // (reader + a failing writer) hit it together.
        if (!failStarted.compareAndSet(false, true)) return;
        if (closed && !closeStarted.get()) return;
        // A write failing during close()'s key release is part of
        // the user-initiated close, not a death to report.
        boolean userClosing = closeStarted.get();
        closed = true;
        stopWatchdog();
        // Async even though today's fail() callers are background
        // threads: no path may close the TLS socket on whatever
        // thread happens to report the failure.
        connectHandle.cancelAsync();
        // Fail-drain: queued-but-unwritten user commands
        // are reported, never silently discarded with the
        // writer queue. The in-flight write (if any) has
        // already reported UNCERTAIN/UNWRITTEN itself.
        drainPendingTags(false);
        writer.shutdownNow();
        synchronized (sendLock) {
            heldKeys.clear(); // socket is dead; nothing to release to
            pendingArrows.clear();
            delSlot = null;
            lastQueued = null;
            pongQueued = configureQueued = activeQueued = false;
        }
        synchronized (pendingMain) {
            pendingMain.clear();
        }
        queueSocketClose();
        if (!userClosing && closedNotified.compareAndSet(false, true)) {
            main.post(new Runnable() {
                @Override public void run() { listener.onClosed(e); }
            });
        }
    }
}
