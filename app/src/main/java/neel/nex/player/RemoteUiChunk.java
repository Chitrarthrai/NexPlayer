package neel.nex.player;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * TV Remote UI contract: the thin controller the remote pages
 * talk to, and its real implementation over the protocol chunks
 * (RemoteDiscoveryChunk / RemotePairingChunk /
 * RemoteSessionChunk / RemoteIdentityChunk). The pages never
 * touch sockets, NSD or pins directly; every control routes
 * through {@link Controller}, so nothing on screen can pretend
 * to work while disconnected — a press while down is queued
 * (bounded, expiring; RemoteInputQueueChunk), wakes the TV
 * and kicks a reconnect, then replays in press order on
 * ready. DB: a Power press is a target-state intent
 * owned by one sequencer (pad + notification): proven-on
 * targets OFF with an instant direct POWER; known-off /
 * unknown target ON and never blind-toggle — replay and
 * verify decide purely on fresh report vs target.
 * sendKey/sendText/launchApp
 * return false only when the press was neither sent nor
 * queued (no wanted TV, invalid input, or a full queue).
 *
 * Threading: every Listener/PairCallback call runs on the main
 * thread. Blocking protocol work (identity creation, pairing
 * handshake, TLS connect) runs on one background executor.
 * Connection policy: connect only while the remote page is open
 * for a paired TV, retry every 3 s while it stays open, close
 * on leave / disconnect / toggle-off. While down it also
 * rediscovers by mDNS: if the TV reappears at a new address
 * (DHCP change), it tries that address and only rewrites the
 * saved host after the pinned TLS handshake + ready prove it
 * is the same TV (SerpentSoftware-TVRemote's exact rule).
 * A power press while down sends Wake-on-LAN instead when a
 * MAC is saved (RemoteWakeChunk). shutdownActive() is the
 * toggle-off path: BottomNav calls it before the store wipe.
 */
final class RemoteUiChunk {

    static final int STATE_DISCONNECTED = 0;
    static final int STATE_CONNECTING = 1;
    static final int STATE_CONNECTED = 2;

    // Key codes/directions: aliased from the session chunk so the
    // wire values have exactly one source of truth.
    static final int KEY_HOME = RemoteSessionChunk.KEY_HOME;
    static final int KEY_BACK = RemoteSessionChunk.KEY_BACK;
    static final int KEY_UP = RemoteSessionChunk.KEY_UP;
    static final int KEY_DOWN = RemoteSessionChunk.KEY_DOWN;
    static final int KEY_LEFT = RemoteSessionChunk.KEY_LEFT;
    static final int KEY_RIGHT = RemoteSessionChunk.KEY_RIGHT;
    static final int KEY_CENTER = RemoteSessionChunk.KEY_CENTER;
    static final int KEY_VOLUME_UP = RemoteSessionChunk.KEY_VOLUME_UP;
    static final int KEY_VOLUME_DOWN = RemoteSessionChunk.KEY_VOLUME_DOWN;
    static final int KEY_POWER = RemoteSessionChunk.KEY_POWER;
    static final int KEY_WAKEUP = 224;
    static final int KEY_DEL = RemoteSessionChunk.KEY_DEL;
    static final int KEY_SPACE = RemoteSessionChunk.KEY_SPACE;
    static final int KEY_ENTER = RemoteSessionChunk.KEY_ENTER;
    static final int KEY_MUTE = RemoteSessionChunk.KEY_VOLUME_MUTE;
    static final int KEY_PLAY_PAUSE = RemoteSessionChunk.KEY_PLAY_PAUSE;
    static final int DIR_SHORT = RemoteSessionChunk.KEY_SHORT;
    static final int DIR_START_LONG = RemoteSessionChunk.KEY_START_LONG;
    static final int DIR_END_LONG = RemoteSessionChunk.KEY_END_LONG;

    interface Listener {
        void onTvFound(String name, String host);
        void onTvLost(String name, String host);
        /** Discovery could not run at all (message is user-facing). */
        void onDiscoveryFailed(String message);
        /** STATE_* plus an optional user-facing note (may be null). */
        void onConnectionState(int state, String message);
        void onVolume(int level, int max, boolean muted);
        void onPower(boolean on);
        /** A text field on the TV wants keyboard input. */
        void onKeyboardRequested();
        /** Current text of the TV's focused field, and whether
         *  its label says it is a password/PIN field. */
        void onImeText(String text, boolean passwordLikely);
        /** Same, plus the TV field's selection offsets. */
        default void onImeText(String text, boolean passwordLikely,
                               int selStart, int selEnd) {
            onImeText(text, passwordLikely);
        }
        /** Saved TV proven at a new address (pin matched); the
         *  store already holds the new host. */
        default void onTvAddressChanged(RemoteStoreChunk.Tv tv) {}
        /** The saved pin no longer matches the TV (cert rotated
         *  or address taken over) and retrying cannot fix it:
         *  the page routes straight into re-pairing this TV
         *  instead of leaving a dead status line (A8). */
        default void onPairAgainNeeded(RemoteStoreChunk.Tv tv) {}
    }

    interface PairCallback {
        /** Handshake done: the TV is showing its 6-char code. */
        void onCodeShown();
        /** Paired; pinHex is the TV cert pin, already saved. */
        void onPaired(String pinHex);
        /** Wrong/malformed code: the pairing socket stays open
         *  and the same code on the TV can be retyped. */
        void onCodeRejected(String message);
        /** Pairing died (unreachable TV, handshake failure):
         *  the attempt is over; a fresh one may be started. */
        void onPairFailed(String message);
    }

    interface Controller {
        void setListener(Listener listener);
        void startDiscovery();
        void stopDiscovery();
        /** Starts pairing; the TV shows its code, then submit it. */
        void beginPairing(String name, String host, PairCallback cb);
        void submitPairingCode(String code);
        void cancelPairing();
        void connect(RemoteStoreChunk.Tv tv);
        /** BV: connect with NO wake stimulus. Pad
         *  open/resume/widget-open and sleep-timer restore
         *  use this: merely opening Remote must never wake
         *  a screen-off TV (BN connect-wake did on Android
         *  11, where the session is dead by open time).
         *  Wake stimulus fires only on explicit input
         *  (key/text/launch/wakeHint/Power toggle) or a
         *  notification one-shot connectDirect. */
        default void connectQuiet(RemoteStoreChunk.Tv tv) {
            connect(tv);
        }
        /** AI: notification one-shot connect straight to the
         *  cached paired host — no mDNS rediscovery racing
         *  the first attempt. If that attempt fails, the
         *  normal retry + rediscovery resume, so an address
         *  change still heals. */
        default void connectDirect(RemoteStoreChunk.Tv tv) {
            connect(tv);
        }
        /** BL sleep probe: direct connect with NO internal
         *  retry, rediscovery or wake burst for this
         *  controller's life — the sleep fire owns retries
         *  and must never wake a TV it is turning off. */
        default void connectDirectProbe(
                RemoteStoreChunk.Tv tv) {
            connectDirect(tv);
        }
        /** AI: next queued non-Power replay skips the 700ms
         *  wake settle (notification Play/Mute: media keys
         *  land on the ready session; the settle exists for
         *  pad directions into a just-woken UI). Consumed by
         *  that replay, cleared on disconnect. */
        default void skipWakeSettleOnce() {}
        /** DB: pad Power press. Target-state intent
         *  through the same sequencer as notification
         *  Power (synthetic seq): proven-on = instant
         *  direct POWER to OFF; known-off/unknown =
         *  target ON, queue + stimulus + fresh
         *  reconnect, replay decides report-vs-target
         *  so a TV the stimulus just woke is never
         *  toggled back off. */
        default boolean sendPowerToggle() {
            return sendKey(KEY_POWER, DIR_SHORT);
        }
        /** CA/CB exact notification tap: unique seq,
         *  FIFO, no parity/coalesce/debounce. Double
         *  Play/Pause/Mute = two real toggles. */
        default boolean sendKeyExact(int keyCode,
                                     long seq) {
            return sendKey(keyCode, DIR_SHORT);
        }
        /** Exact Power tap: same DB sequencer, one
         *  outstanding, next executes only after a
         *  fresh state report clears the executed
         *  intent. Same seq twice = exactly once. */
        default boolean sendPowerToggleExact(long seq) {
            return sendPowerToggle();
        }
        void disconnect();
        boolean isConnected();
        /** CY: background explicit press may queue,
         *  reconnect or wake — hold bounded burst locks. */
        default boolean explicitPressNeedsBurstLocks() {
            return !isConnected();
        }
        /** Sent live when ready; while disconnected /
         *  connecting / pre-ready / stale the press queues
         *  for replay on ready and wakes + reconnects
         *  (START_LONG queues as a short press, END_LONG is
         *  a no-op success and never queues or wakes).
         *  @return false if neither sent nor queued. */
        boolean sendKey(int keyCode, int direction);
        /** Same queue/wake/replay rule as sendKey. Text is
         *  an inserted diff at offset 0 (AF batch edit). */
        boolean sendText(String text);
        /** Inserted diff + insertion range in the old field
         *  (start=end=insertion offset for typing). */
        default boolean sendText(String text, int selStart,
                                 int selEnd) {
            return sendText(text);
        }
        /** Launch an app on the TV by package (app-link);
         *  same queue/wake/replay rule as sendKey. */
        boolean launchApp(String pkg);
        /** User opened Apps/keyboard: wake + reconnect now
         *  (no fake frame queued) so the TV is ready by the
         *  time they pick/type. No-op when already ready. */
        default void wakeHint() {}
        /** END_LONG for every held key (stuck-key guard). */
        void releaseAllKeys();
        /** Disconnect + stop discovery + cancel pairing. Final. */
        void shutdown();
        /** Toggle-off shut this controller down (A7). */
        default boolean isShutdown() { return false; }
        /** Attempt in flight or ready (A12 resume check). */
        default boolean isConnectingOrConnected() {
            return isConnected();
        }
        /** BH: last power state the TV itself reported on
         *  the current session, or null when unknown (never
         *  reported / disconnected / new attempt). Sleep
         *  timer must never blind-toggle: unknown = no key. */
        default Boolean powerState() { return null; }
        /** BH: send only on a live ready session; never
         *  queue, never wake, never reconnect. False when
         *  not live or the frame was refused. */
        default boolean sendKeyLiveOnly(int keyCode) {
            return false;
        }
        /** CA/CB: arm the pad session (pad open,
         *  Instant Media Control on).
         *  Returns the armed generation. */
        default long armInstant() { return 0L; }
        /** CA/CB: Back/slide/Stop/toggle-off disarm.
         *  Generation turns synchronously; queued
         *  intent expires, pairing/pin/identity kept. */
        default long disarmInstant(
                RemoteControlCore.DisarmReason reason) {
            return 0L;
        }
        default void finishInstantStop(long generation) {}
        default boolean instantArmed() { return false; }
        default long instantGeneration() { return 0L; }
        /** Ricca service: held=true on exempt start,
         *  false on Stop/toggle-off. OFF, never parked. */
        default void setPadSessionHeld(boolean held) {}
        /** Tick: true = hold session, false = stop
         *  (caller disconnects own only). */
        default boolean controlTick() { return false; }
        /** DB session truth for return/tick revalidation. */
        default boolean dbPingFreshLive() { return isConnected(); }
        default boolean dbSuspect() { return false; }
        default long dbAttemptAgeMs() { return 0L; }
        default boolean dbAttemptInFlight() {
            return isConnectingOrConnected() && !isConnected();
        }
        /** DB quiet reconnect now: no stimulus, no
         *  manufactured input, queue preserved. */
        default void reconnectQuietNow(RemoteStoreChunk.Tv tv) {
            connectQuiet(tv);
        }
        /** DB bounded restart of wedged/wrong-TV attempt,
         *  queue preserved, CONNECTING only. */
        default void restartAttemptQuiet(RemoteStoreChunk.Tv tv) {
            reconnectQuietNow(tv);
        }
        /** BZ: notification dismissed — disarm session/
         *  service only. Never forget/unpair/wipe. */
        default void onNotificationDismissed() {}
        /** Battery counters: bounded lock burst sample. */
        default void noteLockBurst(long heldMs) {}
        default String batteryLine() { return ""; }
    }

    private RemoteUiChunk() {}

    /** DB pure: base target for a Power press with
     *  nothing outstanding. Proven/known on targets
     *  OFF; known-off and unknown target ON (unknown
     *  never blind-toggles an on TV off: WAKEUP +
     *  verify/reconnect decide on fresh report). */
    static boolean powerBaseTargetOn(Boolean powerOn) {
        return !Boolean.TRUE.equals(powerOn);
    }

    /** DB pure replay/verify decision: the key that
     *  moves a fresh report toward the target, or 0
     *  for no key. Report == target: no toggle.
     *  Report != target: POWER. Unknown + target ON:
     *  WAKEUP only, never POWER. Unknown + target
     *  OFF: no key — a quiet reconnect elicits the
     *  report first. No elapsed/attempt-failed
     *  WAKEUP downgrade: the target comparison is
     *  the whole decision. */
    static int powerTargetKey(Boolean powerOn,
                              boolean targetOn) {
        if (powerOn == null) {
            return targetOn ? KEY_WAKEUP : 0;
        }
        return powerOn.booleanValue() == targetOn
                ? 0 : KEY_POWER;
    }

    /** DB pure fresh-verify: POWER only when a report
     *  that arrived after the wake key still differs
     *  from the target. Stale evidence never toggles
     *  (BR swipe relock), and there is no long-grace
     *  stale/unknown retry: no fresh report by the
     *  verify check means one quiet reconnect to
     *  elicit state, never a blind toggle. */
    static boolean powerVerifyShouldPower(
            Boolean powerOn, boolean freshReport,
            boolean targetOn) {
        return freshReport && powerOn != null
                && powerOn.booleanValue() != targetOn;
    }

    /** Queued-intent expiry check. Pure, guard-tested. */
    static boolean intentFresh(long until, long now) {
        return until > now;
    }

    /** Failure class for logs/UI (A8/A18/A31): class names
     *  only, never host/pin/payload. The class string is the
     *  ONLY thing that may reach a persistent log, so every
     *  branch returns a fixed token — exception messages are
     *  matched, never copied. Pure, guard-tested. */
    static String classifyFailure(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof RemoteIdentityChunk
                    .PinMismatchException) return "pin-mismatch";
            if (t instanceof RemoteIdentityChunk
                    .NonRsaCertException) return "non-rsa-cert";
            if (t instanceof RemoteIdentityChunk
                    .CertValidityException) return "cert-validity";
            String n = t.getClass().getSimpleName();
            String msg = t.getMessage();
            String m = msg == null ? ""
                    : msg.toLowerCase(java.util.Locale.US);
            // Local cancellation first: our own close/cancel
            // surfacing as SocketException("Socket closed")
            // or a tagged pairing abort must never be
            // counted as the TV rejecting us.
            if (m.contains("connection cancelled")
                    || m.contains("session closed")
                    || m.contains("pairing closed")
                    || m.contains("socket closed")
                    || m.contains("the remote was reset")) {
                return "cancelled";
            }
            if (m.contains("tcp-timeout")) return "tcp-timeout";
            if (m.contains("handshake-timeout")) {
                return "handshake-timeout";
            }
            if (n.contains("SocketTimeout")) return "timeout";
            // Connection reset / abort / broken pipe: the TV
            // (or its TLS stack) tore the connection down —
            // pre-ready, that is an identity/session
            // rejection shape, not standby. Checked before
            // ConnectException so a reset wrapped in one is
            // not misread as refused. (7.5.3: this and
            // SSLProtocolException were the classifier holes
            // that kept the re-pair loop retrying forever.)
            if (m.contains("connection reset")
                    || m.contains("connection abort")
                    || m.contains("broken pipe")
                    || m.contains("recvfrom failed")) {
                return "connection-reset";
            }
            if (n.contains("ConnectException")) {
                return "connect-refused";
            }
            if (n.contains("UnknownHost")) return "unknown-host";
            if (n.contains("EOF")) return "eof";
            if (n.contains("SSLHandshake")) {
                return "ssl-handshake";
            }
            if (n.contains("SSLProtocol")) return "ssl-protocol";
            if (n.contains("SSLPeerUnverified")) {
                return "certificate";
            }
            if (n.contains("Certificate")) return "certificate";
            // Local key problem: re-pairing cannot fix it and
            // the TV never refused us — never a strike.
            if (n.contains("SSLKey")) return "ssl-key";
            if (n.contains("SSLException")
                    || n.contains("SSL")) return "ssl";
            if (m.contains("handshake_failure")
                    || m.contains("bad_certificate")
                    || m.contains("certificate_unknown")
                    || m.contains("unsupported_certificate")
                    || m.contains("access_denied")) {
                return "ssl-handshake";
            }
            if (m.contains("protocol_version")
                    || m.contains("illegal_parameter")
                    || m.contains("decode_error")) {
                return "ssl-protocol";
            }
        }
        return e == null ? "none"
                : e.getClass().getSimpleName();
    }

    /** Pairing failure string resource by class (A18/A31):
     *  wrong code, unreachable, EC cert and clock problems
     *  are different user actions, not one generic line. */
    static int pairFailureMessage(Throwable e, boolean codeShown) {
        String cls = classifyFailure(e);
        if ("non-rsa-cert".equals(cls)) return R.string.remote_pair_ec;
        if ("cert-validity".equals(cls)) {
            return R.string.remote_pair_clock;
        }
        if (!codeShown) return R.string.remote_pair_unreachable;
        return R.string.remote_pair_failed;
    }

    static Controller create(Context ctx) {
        return new Impl(ctx.getApplicationContext());
    }

    // ---- toggle-off registry -----------------------------------
    // The live controller (if the Remote page exists in the back
    // stack) so BottomNav's toggle-off can close the session and
    // stop discovery before wiping, from Settings.

    private static volatile Controller active;

    static void registerActive(Controller c) { active = c; }

    static void unregisterActive(Controller c) {
        if (active == c) active = null;
    }

    static void shutdownActive() {
        Controller c = active;
        active = null;
        if (c != null) c.shutdown();
    }

    // ---- implementation ----------------------------------------

    private static final class Impl implements Controller {
        private static final long RETRY_MS = 3_000L;
        /** TLS up but no remote_start within this = wedged
         *  attempt (A1): close, clear in-flight, retry and let
         *  rediscovery run. Generous vs a healthy TV (start
         *  follows configure in well under a second), short
         *  vs forever. */
        static final long READY_DEADLINE_MS = 20_000L;
        /** Post-configure ready deadline (7.5.3): once
         *  remote_configure proves a live protocol peer,
         *  remote_start follows in well under a second on a
         *  healthy TV. Withholding it past this is counted
         *  as an identity/session rejection strike; the
         *  pre-configure READY_DEADLINE_MS above stays
         *  standby-shaped (decay, never a strike), so a
         *  long-sleep TV that TLS-pings without configuring
         *  is never forced into re-pair. */
        static final long CONFIGURED_READY_DEADLINE_MS = 10_000L;
        /** Queued input (any key / text / Apps launch pressed
         *  while down) lives this long, then expires instead
         *  of landing stale. */
        static final long INTENT_TTL_MS = 60_000L;
        /** Queued Power lives longer: waking a standby TV
         *  can take the escalating TCP attempts (6+12+20s
         *  plus retry gaps) before ready, and the press
         *  must still land then. Page leave/disconnect
         *  clears it, so it cannot land stale elsewhere. */
        static final long POWER_INTENT_TTL_MS = 75_000L;
        /** Held second Power tap bound: fresh TV state
         *  normally reports in ~1s; 20s is the honest
         *  limit after which the user is told on the
         *  notification instead of the tap vanishing. */
        static final long POWER_HOLD_MS = 20_000L;
        /** Wrong pairing codes per pairing session before the
         *  session is cancelled (the local proof check must
         *  not be an unlimited guessing oracle). */
        static final int MAX_PAIR_CODE_ATTEMPTS = 5;
        private static final int MAX_PENDING_CANDIDATES = 4;
        static final long CW_BOOT_GRACE_MS = 90_000L;
        private long pinMismatchFirstAtMs;
        /** Saved-host failures before rediscovery stops
         *  requiring the service name to match (pin decides). */
        private static final int NAME_GATE_FAILURES = 3;

        private final Context ctx;
        private final Handler main = new Handler(Looper.getMainLooper());
        // One background thread (pairing/connect/wake are
        // serial by design) with a bounded queue: a wedged
        // task plus a flood of retries cannot pile up work
        // without limit (VAPT M1). Rejections are handled at
        // each call site as an honest failure/retry.
        private final ExecutorService bg = new ThreadPoolExecutor(
                1, 1, 0L, TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<Runnable>(8),
                new ThreadFactory() {
                    @Override public Thread newThread(Runnable r) {
                        Thread t = new Thread(r, "nexplayer-tv-remote-ui");
                        t.setDaemon(true);
                        return t;
                    }
                }, new ThreadPoolExecutor.AbortPolicy());

        // Sealed-store writes (promotion/heal) off main (A25):
        // their own thread so a commit never queues behind a
        // pairing handshake or blocks the UI.
        private final ExecutorService storeBg =
                new ThreadPoolExecutor(
                        1, 1, 0L, TimeUnit.MILLISECONDS,
                        new ArrayBlockingQueue<Runnable>(8),
                        new ThreadFactory() {
                            @Override public Thread newThread(
                                    Runnable r) {
                                Thread t = new Thread(r,
                                        "nexplayer-tv-remote-store");
                                t.setDaemon(true);
                                return t;
                            }
                        }, new ThreadPoolExecutor.AbortPolicy());

        // Pairing executor (A11): the up-to-120s code wait
        // must not block reconnect attempts on bg.
        private final ExecutorService pairBg =
                new ThreadPoolExecutor(
                        1, 1, 0L, TimeUnit.MILLISECONDS,
                        new ArrayBlockingQueue<Runnable>(4),
                        new ThreadFactory() {
                            @Override public Thread newThread(
                                    Runnable r) {
                                Thread t = new Thread(r,
                                        "nexplayer-tv-remote-pair");
                                t.setDaemon(true);
                                return t;
                            }
                        }, new ThreadPoolExecutor.AbortPolicy());

        /** @return false if the bounded queue refused the task. */
        private boolean executeBg(Runnable r) {
            try {
                bg.execute(r);
                return true;
            } catch (RejectedExecutionException e) {
                return false;
            }
        }

        private boolean executePair(Runnable r) {
            try {
                pairBg.execute(r);
                return true;
            } catch (RejectedExecutionException e) {
                return false;
            }
        }

        private volatile Listener listener;
        private volatile boolean shutdown;

        private RemoteDiscoveryChunk discovery;

        private volatile RemotePairingChunk pairing;
        private volatile PairCallback pairCallback;
        private volatile String pairingHost;
        // Pairing generation (VAPT L2): bumped on every begin
        // and cancel, so a task that had not started yet when
        // cancel landed can see it is stale before it opens a
        // socket or writes a secret.
        private final AtomicInteger pairGen = new AtomicInteger();
        private volatile long pairSecretGen;

        private volatile RemoteSessionChunk session;
        /** BH: TV-reported power on the current session;
         *  null = unknown. Reset on attempt/disconnect. */
        private volatile Boolean lastPowerOn;
        /** BR: bumped on every TV power report, so wake
         *  verify can tell a fresh still-off report from
         *  the stale one that predates the WAKEUP. */
        private volatile long powerReportSeq;
        /** BG: last session closed by closeSession(); the
         *  next attempt's bg task serializes behind its
         *  socket close before connecting. */
        private volatile RemoteSessionChunk lastClosedSession;
        private volatile RemoteStoreChunk.Tv currentTv;
        private volatile boolean wantConnected;
        private volatile boolean ready;
        private volatile int connectGen; // bumped on main, read on bg
        private boolean attemptInFlight; // main-thread only
        private long attemptStartedElapsed; // main-thread only (H)
        private boolean discoveryForAdd; // main-thread only
        private boolean wakeInFlight; // main-thread only
        private long wakeStartedElapsed; // main-thread only (H)
        // Any-input queue for presses while down (bounded,
        // per-entry expiry, volume coalescing): the source of
        // truth for replay on ready. Cleared on disconnect /
        // shutdown / TV change, never on a mere reconnect
        // failure, so a press survives the retry loop within
        // its TTL.
        private final RemoteInputQueueChunk inputQueue =
                new RemoteInputQueueChunk();
        // ControlCore: single owner of command receipts,
        // epoch, suspect/lease policy and redacted logs.
        // Pairing/discovery/Power decision stay here
        // verbatim this round; clients submit commands.
        private final RemoteControlCore core =
                new RemoteControlCore();
        {
            core.setLogSink(new RemoteControlCore.LogSink() {
                @Override public void log(String line) {
                    NexLog.note("remote", line);
                }
            });
        }

        private long nowMs() {
            return System.currentTimeMillis();
        }

        /** Receipt sink bridging session writer outcomes
         *  into the core. Unwritten short keys/text/launch
         *  requeue once before deadline on the main
         *  thread; written toggles are never retried. */
        private RemoteSessionChunk.ReceiptSink receiptSink(
                final RemoteControlCore.Command cmd,
                final Runnable requeue) {
            return new RemoteSessionChunk.ReceiptSink() {
                @Override public void onWritten(
                        long id, long epoch) {
                    core.markWritten(id, epoch, nowMs());
                }
                @Override public void onUnwritten(
                        long id, long epoch) {
                    if (core.markUnwritten(id, epoch,
                            nowMs()) && requeue != null) {
                        main.post(requeue);
                    }
                }
                @Override public void onUncertain(
                        long id, long epoch) {
                    // Written-but-unknown toggle: core
                    // records UNCERTAIN, no blind retry.
                    core.markUncertain(id, epoch, nowMs());
                }
            };
        }

        private RemoteControlCore.Command coreCommand(
                RemoteControlCore.Kind kind, int keyCode,
                int direction, String payload,
                int selStart, int selEnd, String source) {
            return coreCommand(kind, keyCode, direction,
                    payload, selStart, selEnd, source, 0L);
        }

        private RemoteControlCore.Command coreCommand(
                RemoteControlCore.Kind kind, int keyCode,
                int direction, String payload,
                int selStart, int selEnd, String source,
                long seq) {
            RemoteControlCore.Command cmd = core.newCommand(
                    "tv", kind, keyCode, direction, payload,
                    selStart, selEnd, nowMs(), source, null,
                    seq);
            core.dispatchNow(cmd, nowMs());
            return cmd;
        }
        // Latest queued Power / Enter / Launch expiry, mirrored
        // from inputQueue by syncIntentMirrors() after every
        // mutation (scheduleRetry's fast path reads Power).
        // Expiry timestamps; 0/null = none queued.
        private long pendingPowerUntil;
        private long pendingEnterUntil;
        private long pendingLaunchUntil;
        private boolean wakeSettleDone; // L first-swipe
        private boolean skipWakeSettle; // AI notification
        private boolean attemptTransportUp;
        // DB Power intent state (sequencer owns the
        // intents themselves; these are execution
        // guards). Synthetic pad seqs are negative so
        // they never collide with notification seqs
        // (positive) or ordinary queue entries (0).
        private long syntheticPowerSeq; // main only
        private long powerGen; // main only
        private long quietReconnectSeq; // one per intent
        private long powerEscalatedSeq; // DC one evidence escalation
        private boolean powerReleaseDeferred; // main only
        private boolean replaySettlePending; // main only
        private boolean inDeliverIntents; // main only
        private long owedStimulusSeq; // main only
        private boolean wakeRestartArmed; // BV
        private boolean directConnect; // AI one-shot
        private boolean probeOnly; // BL sleep probe
        private volatile boolean suppressAttemptWakeBurst; // DB quiet
        private String pendingLaunchPkg;
        private int pairCodeAttempts; // main-thread only
        private int consecutiveFailures; // main-thread only
        // CA/CB battery throttle, main-thread only:
        // down clock + last explicit input drive idle
        // backoff and the discovery windows.
        private long downSinceElapsed;
        private final RemoteControlCore.PowerTapSequencer
                powerTaps =
                new RemoteControlCore.PowerTapSequencer();
        private long lastInputElapsed;
        private Runnable readyDeadline; // main-thread only
        private final java.util.ArrayDeque<RemoteStoreChunk.Tv>
                pendingCandidates = new java.util.ArrayDeque<>();
        private final java.util.Map<String, String> foundByHost =
                new java.util.HashMap<>(); // main-thread only
        private final java.util.Map<String, Long> candidateTriedAt =
                new java.util.HashMap<>(); // main-thread only

        private final Runnable retry = new Runnable() {
            @Override public void run() {
                if (shutdown || !wantConnected || ready) return;
                if (attemptInFlight) {
                    // Never stack attempts on the single bg
                    // thread behind a blocked connect.
                    main.postDelayed(this, 1_000L);
                    return;
                }
                RemoteStoreChunk.Tv candidate = takePendingCandidate();
                if (candidate != null) {
                    attempt(candidate, true);
                } else if (currentTv != null) {
                    attempt(currentTv, false);
                }
            }
        };

        Impl(Context ctx) { this.ctx = ctx; }

        @Override public void setListener(Listener l) { listener = l; }

        // -- discovery --

        @Override public void startDiscovery() {
            if (shutdown) return;
            discoveryForAdd = true;
            // Replay everything already found (reconnect
            // discovery may have been running before the Add
            // sheet opened) so the sheet is never empty-handed.
            Listener l = listener;
            if (l != null) {
                for (java.util.Map.Entry<String, String> e
                        : new java.util.HashMap<>(foundByHost).entrySet()) {
                    l.onTvFound(e.getValue(), e.getKey());
                }
            }
            syncDiscovery();
            // Replay bypass (A4): hosts found before this call
            // were never evaluated as rediscovery candidates.
            evaluateKnownCandidates();
        }

        @Override public void stopDiscovery() {
            discoveryForAdd = false;
            syncDiscovery();
        }

        /**
         * Discovery runs while the Add sheet is open OR while a
         * wanted connection is down (address-change rediscovery);
         * never otherwise. One callback serves both: Add-sheet
         * forwarding plus candidate detection.
         */
        private void syncDiscovery() {
            long nowElapsed =
                    android.os.SystemClock.elapsedRealtime();
            boolean rediscovery = wantConnected && !ready
                    && !directConnect
                    && RemoteControlCore.discoveryAllowed(
                            downSinceElapsed > 0L
                                    ? nowElapsed
                                            - downSinceElapsed
                                    : -1L,
                            lastInputElapsed > 0L
                                    ? nowElapsed
                                            - lastInputElapsed
                                    : -1L,
                            false);
            boolean want = !shutdown && !probeOnly
                    && (discoveryForAdd || rediscovery);
            // Wake at the next window boundary so a
            // throttled rediscovery resumes without a
            // polling loop; explicit input/add/LAN
            // resets call syncDiscovery sooner.
            main.removeCallbacks(restartDiscovery);
            if (!want && !shutdown && !probeOnly
                    && wantConnected && !ready
                    && !directConnect
                    && downSinceElapsed > 0L) {
                long delay = RemoteControlCore
                        .nextDiscoveryDelayMs(
                                nowElapsed - downSinceElapsed);
                if (delay > 0L) {
                    main.postDelayed(restartDiscovery,
                            delay);
                }
            }
            if (want) {
                if (discovery == null) {
                    discovery = new RemoteDiscoveryChunk(ctx);
                }
                if (!discovery.isRunning()) {
                    core.noteDiscoveryScan();
                }
                if (!discovery.isRunning()
                        && !discovery.start(discoveryCallback)
                        && discoveryForAdd) {
                    Listener l = listener;
                    if (l != null) l.onDiscoveryFailed(ctx.getString(
                            R.string.remote_discovery_unavailable));
                }
            } else if (discovery != null && discovery.isRunning()) {
                discovery.stop();
                foundByHost.clear();
            }
        }

        private final Runnable restartDiscovery = new Runnable() {
            @Override public void run() { syncDiscovery(); }
        };

        private final RemoteDiscoveryChunk.Callback discoveryCallback =
                new RemoteDiscoveryChunk.Callback() {
            @Override public void onTvFound(String name, String host) {
                if (host == null) return;
                if (!foundByHost.containsKey(host)
                        && foundByHost.size()
                                >= RemoteStoreChunk.MAX_TVS) {
                    return;
                }
                String clean = RemoteStoreChunk.sanitizeName(name);
                foundByHost.put(host, clean);
                Listener l = listener;
                if (l != null) l.onTvFound(clean, host);
                maybeRediscover(clean, host);
            }
            @Override public void onTvLost(String name, String host) {
                foundByHost.remove(host);
                Listener l = listener;
                if (l != null) l.onTvLost(name, host);
            }
            @Override public void onDiscoveryFailed(int errorCode) {
                if (discoveryForAdd) {
                    Listener l = listener;
                    if (l != null) l.onDiscoveryFailed(ctx.getString(
                            R.string.remote_discovery_unavailable));
                }
                // Rediscovery must not stay silently dead while
                // the connection is down (A19): retry the start
                // shortly, as long as it is still wanted.
                if (!shutdown && !probeOnly
                        && wantConnected && !ready
                        && discoveryForAdd) {
                    main.removeCallbacks(restartDiscovery);
                    main.postDelayed(restartDiscovery, 5_000L);
                } else {
                    // Rediscovery failure: next throttled
                    // window, not a 5s restart loop.
                    syncDiscovery();
                }
            }
        };

        /**
         * A TV was (re)found while our connection is down. If it
         * could be the saved TV at a new address — same service
         * name, or the saved name is generic (manual-IP pairing
         * never learned the real one) — queue it as a candidate.
         * The pin decides: the saved host is rewritten only
         * after a pinned session to the candidate reaches ready.
         * Each candidate host is tried at most once a minute so
         * a neighbour's TV cannot churn the reconnect loop.
         */
        private void maybeRediscover(String name, String host) {
            if (shutdown || !wantConnected || ready
                    || currentTv == null || host == null
                    || host.equals(currentTv.host)) {
                return;
            }
            boolean nameMatches = name != null
                    && (name.equals(currentTv.name)
                    || currentTv.name.isEmpty()
                    || "Android TV".equals(currentTv.name));
            // After repeated saved-host failures the name gate
            // relaxes (renamed TV / DHCP move): the pinned
            // handshake still decides identity, and the
            // per-host minute throttle bounds neighbour churn.
            if (!nameMatches
                    && consecutiveFailures < NAME_GATE_FAILURES) {
                return;
            }
            Long tried = candidateTriedAt.get(host);
            if (tried != null
                    && System.currentTimeMillis() - tried < 60_000L) {
                return;
            }
            for (RemoteStoreChunk.Tv q : pendingCandidates) {
                if (q.host.equals(host)) return; // already queued
            }
            if (pendingCandidates.size() >= MAX_PENDING_CANDIDATES) {
                pendingCandidates.pollFirst(); // oldest gives way
            }
            pendingCandidates.addLast(new RemoteStoreChunk.Tv(
                    currentTv.name, host, currentTv.pin, currentTv.mac));
            if (!attemptInFlight) {
                main.removeCallbacks(retry);
                attempt(takePendingCandidate(), true);
            }
            // Else the retry after this attempt fails takes it.
        }

        /** Re-evaluate every already-found host as a candidate
         *  (A4 replay bypass): discovery dedupe means a known
         *  host may never produce another onTvFound. Main only. */
        private void evaluateKnownCandidates() {
            if (shutdown || probeOnly || !wantConnected || ready
                    || currentTv == null) {
                return;
            }
            boolean wasInFlight = attemptInFlight;
            for (java.util.Map.Entry<String, String> e
                    : new java.util.HashMap<>(foundByHost).entrySet()) {
                maybeRediscover(e.getValue(), e.getKey());
                // Stop once evaluation itself started an
                // attempt; if one was already running, still
                // queue every candidate behind it.
                if (!wasInFlight && attemptInFlight) return;
            }
        }

        private RemoteStoreChunk.Tv takePendingCandidate() {
            RemoteStoreChunk.Tv c = pendingCandidates.pollFirst();
            if (c != null) {
                long now = System.currentTimeMillis();
                // Prune stale entries and cap the map: candidate
                // hosts are LAN-attacker-influenced (VAPT M4).
                candidateTriedAt.entrySet().removeIf(
                        e -> now - e.getValue() >= 60_000L);
                if (candidateTriedAt.size()
                        >= RemoteStoreChunk.MAX_TVS
                        && !candidateTriedAt.containsKey(c.host)) {
                    String oldest = null;
                    long oldestAt = Long.MAX_VALUE;
                    for (java.util.Map.Entry<String, Long> e
                            : candidateTriedAt.entrySet()) {
                        if (e.getValue() < oldestAt) {
                            oldestAt = e.getValue();
                            oldest = e.getKey();
                        }
                    }
                    if (oldest != null) candidateTriedAt.remove(oldest);
                }
                candidateTriedAt.put(c.host, now);
            }
            return c;
        }

        // -- pairing (CQ: Pocket Remote flow) --

        @Override public void beginPairing(final String name,
                                           final String host,
                                           final PairCallback cb) {
            if (shutdown) {
                if (cb != null) {
                    main.post(new Runnable() {
                        @Override public void run() {
                            cb.onPairFailed(ctx.getString(
                                    R.string.remote_pair_failed));
                        }
                    });
                }
                return;
            }
            // Pocket startPairing: close old pairing, present
            // identity, start, show code. Ours differs only in
            // identity: fresh cert + "NexPlayer <device>
            // <random code>" every attempt, staged uncommitted.
            cancelPairing();
            pairCodeAttempts = 0;
            final int gen = pairGen.incrementAndGet();
            final long secretGen = RemoteIdentityChunk.generation();
            pairSecretGen = secretGen;
            pairCallback = cb;
            pairingHost = host;
            boolean queued = executePair(new Runnable() {
                @Override public void run() {
                    RemotePairingChunk p = null;
                    try {
                        if (gen != pairGen.get() || shutdown) return;
                        RemoteIdentityChunk identity =
                                RemoteIdentityChunk.loadForPairing(
                                        ctx, secretGen);
                        if (gen != pairGen.get() || shutdown) return;
                        p = new RemotePairingChunk(identity, host);
                        pairing = p;
                        p.start();
                        if (gen != pairGen.get() || shutdown) {
                            p.close();
                            return;
                        }
                        main.post(new Runnable() {
                            @Override public void run() {
                                if (gen == pairGen.get()
                                        && pairCallback == cb) {
                                    cb.onCodeShown();
                                }
                            }
                        });
                    } catch (final Exception e) {
                        if (p != null) p.close();
                        NexLog.note("remote", "pair begin failed: "
                                + classifyFailure(e));
                        main.post(new Runnable() {
                            @Override public void run() {
                                if (gen == pairGen.get()
                                        && pairCallback == cb) {
                                    pairCallback = null;
                                    pairing = null;
                                    cb.onPairFailed(ctx.getString(
                                            pairFailureMessage(
                                                    e, false)));
                                }
                            }
                        });
                    }
                }
            });
            if (!queued) {
                pairCallback = null;
                pairingHost = null;
                main.post(new Runnable() {
                    @Override public void run() {
                        cb.onPairFailed(ctx.getString(
                                R.string.remote_pair_failed));
                    }
                });
            }
        }

        @Override public void submitPairingCode(final String code) {
            final RemotePairingChunk p = pairing;
            final PairCallback cb = pairCallback;
            if (p == null || cb == null) {
                if (cb != null) {
                    pairCallback = null;
                    main.post(new Runnable() {
                        @Override public void run() {
                            cb.onPairFailed(ctx.getString(
                                    R.string.remote_pair_failed));
                        }
                    });
                }
                return;
            }
            final String host = pairingHost;
            final int gen = pairGen.get();
            final long secretGen = pairSecretGen;
            boolean queued = executePair(new Runnable() {
                @Override public void run() {
                    byte[] pin = null;
                    try {
                        if (gen != pairGen.get() || shutdown) {
                            p.close();
                            return;
                        }
                        // Pocket finishPairing exact order:
                        // pin = finish(code); close; save; show.
                        // Save here = commit staged fresh
                        // identity/name/pin, then onPaired saves
                        // the TV row. No probe/grace/strike.
                        pin = p.finish(code);
                        p.closeSync();
                        if (gen != pairGen.get() || shutdown) return;
                        RemoteIdentityChunk.commitPairedIdentity(
                                ctx, p.identity(), host, pin,
                                secretGen);
                        final String pinHex =
                                RemoteIdentityChunk.toHex(pin);
                        java.util.Arrays.fill(pin, (byte) 0);
                        pin = null;
                        main.post(new Runnable() {
                            @Override public void run() {
                                if (gen == pairGen.get()
                                        && pairCallback == cb) {
                                    pairCallback = null;
                                    pairing = null;
                                    cb.onPaired(pinHex);
                                }
                            }
                        });
                    } catch (SecurityException e) {
                        // Wrong code: nothing sent, socket stays
                        // open, retype (Pocket same). Cap kept.
                        main.post(new Runnable() {
                            @Override public void run() {
                                if (gen != pairGen.get()
                                        || pairCallback != cb) {
                                    return;
                                }
                                if (++pairCodeAttempts
                                        >= MAX_PAIR_CODE_ATTEMPTS) {
                                    cancelPairing();
                                    cb.onPairFailed(ctx.getString(
                                            R.string
                                                    .remote_pair_failed));
                                } else {
                                    cb.onCodeRejected(ctx.getString(
                                            R.string
                                                    .remote_pair_wrong_code));
                                }
                            }
                        });
                    } catch (final Exception e) {
                        NexLog.note("remote", "pair submit failed: "
                                + classifyFailure(e));
                        p.close();
                        main.post(new Runnable() {
                            @Override public void run() {
                                if (gen == pairGen.get()
                                        && pairCallback == cb) {
                                    pairCallback = null;
                                    pairing = null;
                                    cb.onPairFailed(ctx.getString(
                                            pairFailureMessage(
                                                    e, true)));
                                }
                            }
                        });
                    } finally {
                        if (pin != null) {
                            java.util.Arrays.fill(pin, (byte) 0);
                        }
                    }
                }
            });
            if (!queued) {
                main.post(new Runnable() {
                    @Override public void run() {
                        if (gen == pairGen.get() && pairCallback == cb) {
                            cb.onCodeRejected(ctx.getString(
                                    R.string.remote_pair_failed));
                        }
                    }
                });
            }
        }

        @Override public void cancelPairing() {
            pairGen.incrementAndGet();
            pairCallback = null;
            pairingHost = null;
            RemotePairingChunk p = pairing;
            pairing = null;
            if (p != null) p.close();
        }

        // -- session --

        @Override public void connect(RemoteStoreChunk.Tv tv) {
            connectInternal(tv, false, false);
        }

        @Override public void connectQuiet(
                RemoteStoreChunk.Tv tv) {
            connectInternal(tv, false, true);
        }

        @Override public void connectDirect(
                RemoteStoreChunk.Tv tv) {
            connectInternal(tv, true, false);
        }

        @Override public void connectDirectProbe(
                RemoteStoreChunk.Tv tv) {
            probeOnly = true;
            connectInternal(tv, true, false);
        }

        @Override public void skipWakeSettleOnce() {
            skipWakeSettle = true;
        }

        @Override public long armInstant() {
            long gen = core.arm(nowMs());
            NexLog.note("remote", core.batteryLine(nowMs()));
            return gen;
        }

        @Override public long disarmInstant(
                RemoteControlCore.DisarmReason reason) {
            powerGen++;
            powerReleaseDeferred = false;
            owedStimulusSeq = 0L;
            powerTaps.clear();
            long gen = core.disarm(reason, nowMs());
            NexLog.note("remote", core.batteryLine(nowMs()));
            return gen;
        }

        @Override public void finishInstantStop(
                long generation) {
            core.finishStop(generation);
        }

        @Override public boolean instantArmed() {
            return core.isArmed();
        }

        @Override public long instantGeneration() {
            return core.armedGeneration();
        }

        @Override public void setPadSessionHeld(
                boolean held) {
            core.setPadSessionHeld(held, nowMs());
            NexLog.note("remote",
                    "pad session held=" + held
                    + " mode=" + core.leaseMode());
        }

        @Override public void onNotificationDismissed() {
            // BZ dismiss-harmless: disarm + disconnect
            // own session only. No forgetPin/wipeAll/
            // store edit — re-pair is explicit forget.
            core.onNotificationDismissed(nowMs());
            NexLog.note("remote",
                    "notification dismissed: session stop, "
                    + "pairing kept");
            disconnect();
        }

        @Override public void noteLockBurst(long heldMs) {
            core.noteLockBurst(heldMs);
        }

        @Override public String batteryLine() {
            return core.batteryLine(nowMs());
        }

        @Override public boolean controlTick() {
            RemoteControlCore.LeaseDecision d =
                    core.leaseDecision(nowMs());
            if (d == RemoteControlCore.LeaseDecision
                    .RECONNECT_SUSPECT) {
                // BY deep-check: decision must act, not
                // just report. Drop suspect socket and
                // quiet-reconnect (no wake stimulus —
                // service tick is not explicit input).
                dropStaleReadySession();
                if (wantConnected && currentTv != null
                        && !attemptInFlight) {
                    attempt(currentTv, false);
                }
                return true;
            }
            return d == RemoteControlCore.LeaseDecision.HOLD;
        }

        private void connectInternal(RemoteStoreChunk.Tv tv,
                                     boolean direct,
                                     boolean quiet) {
            if (tv == null) return;
            if (shutdown) {
                // Never silently no-op on a dead controller
                // (A7): the pad must not keep showing a stale
                // Connected for a wiped pairing.
                notifyState(STATE_DISCONNECTED, null);
                return;
            }
            // Input queued for a different TV never lands on
            // this one (a re-paired TV at the same address is
            // a different TV: its pin differs). Same host+pin
            // is a reconnect and keeps the queue.
            if (currentTv == null
                    || !tv.host.equals(currentTv.host)
                    || !tv.pin.equals(currentTv.pin)) {
                clearIntents();
                consecutiveFailures = 0;
            }
            wantConnected = true;
            if (downSinceElapsed == 0L) {
                downSinceElapsed = android.os.SystemClock
                        .elapsedRealtime();
            }
            // DB: quiet return/tick connect is not input;
            // manufacturing lastInputElapsed defeated the
            // idle ladder. Explicit/non-quiet keeps it.
            if (!quiet) {
                lastInputElapsed = android.os.SystemClock
                        .elapsedRealtime();
            }
            currentTv = tv;
            directConnect = direct;
            pendingCandidates.clear();
            // BV: only an explicit-input one-shot
            // (connectDirect, notification tap) wakes on
            // connect. Pad open/resume connectQuiet and
            // the sleep probe never send stimulus; the
            // first explicit press wakes via
            // wakeAndReconnect instead.
            if (!probeOnly && !quiet) wake(tv);
            if (!attemptInFlight) attempt(tv, false);
            // Hosts discovery already knows may be this TV at a
            // new address; dedupe means no fresh event is
            // coming to evaluate them (A4). AI direct connect
            // skips this: cached host first, candidates only
            // after a failed attempt (retry path).
            if (!direct) evaluateKnownCandidates();
        }

        private void attempt(RemoteStoreChunk.Tv tv, boolean candidate) {
            attempt(tv, candidate, null);
        }

        /**
         * One connection attempt to {@code tv}. A candidate
         * attempt (rediscovered address) does not replace the
         * saved TV until it reaches ready — the pinned TLS
         * handshake is the proof it is the same TV.
         * {@code pinOverrideHex} is the one-shot per-host pin
         * fallback after a record-pin mismatch (A5).
         */
        private void attempt(final RemoteStoreChunk.Tv tv,
                             final boolean candidate,
                             final String pinOverrideHex) {
            if (shutdown || tv == null) return;
            main.removeCallbacks(retry);
            cancelReadyDeadline();
            closeSession();
            lastPowerOn = null;
            ready = false;
            attemptInFlight = true;
            attemptTransportUp = false;
            attemptStartedElapsed = android.os.SystemClock.elapsedRealtime();
            // Standby patience escalates with consecutive
            // saved-host failures; a rediscovered candidate
            // is demonstrably awake, so it stays on the
            // first-attempt budget.
            final int failuresAtStart = candidate
                    ? 0 : consecutiveFailures;
            final int tcpTimeoutMs = RemoteSessionChunk
                    .tcpTimeoutForAttempt(failuresAtStart);
            final int gen = ++connectGen;
            final boolean suppressBurst =
                    suppressAttemptWakeBurst;
            final long coreEpoch = core.beginEpoch(nowMs());
            final long secretGen = RemoteIdentityChunk.generation();
            // Per-attempt stage, main-thread confined (every
            // session callback + deadline + failure post runs
            // on main): [transportUp, configured, ready, dead].
            // dead is the race guard: a callback queued before
            // a deadline/close handled the attempt must not
            // resurrect it or arm a fresh deadline.
            final boolean[] stage = new boolean[4];
            notifyState(STATE_CONNECTING, null);
            syncDiscovery();
            boolean queued = executeBg(new Runnable() {
                @Override public void run() {
                    try {
                        if (gen != connectGen || shutdown) return;
                        // BL: only a tiny same-controller grace
                        // for the previous close. BG's 2.5s
                        // global drain put every minimized
                        // notification tap / screen-off retry
                        // behind wedged closes (incl. sleep's
                        // close to a TV that just turned off)
                        // — delay returned. Closes are deduped
                        // on a bounded pool with short socket
                        // timeout, so connecting in parallel
                        // cannot pile sessions up unbounded.
                        RemoteSessionChunk prev =
                                lastClosedSession;
                        if (prev != null) {
                            prev.awaitSocketClosed(300L);
                            if (lastClosedSession == prev) {
                                lastClosedSession = null;
                            }
                        }
                        if (gen != connectGen || shutdown) return;
                        // Session identity: a legacy generic
                        // identity is used as-is here, never
                        // rotated on connect (E); migration
                        // waits for an explicit pairing.
                        RemoteIdentityChunk identity =
                                RemoteIdentityChunk.loadOrCreate(
                                        ctx, secretGen);
                        // The saved record's pin is authoritative
                        // (A5): a stale per-host pin from another
                        // TV that once held this address must
                        // not override the identity being proven.
                        // The per-host pin is only the fallback
                        // when the record has none, or the
                        // one-shot override after a mismatch.
                        byte[] pin = pinOverrideHex != null
                                ? RemoteIdentityChunk.fromHex(
                                        pinOverrideHex)
                                : RemoteIdentityChunk.fromHex(tv.pin);
                        if (pin != null && pin.length != 32) pin = null;
                        if (pin == null) {
                            pin = RemoteIdentityChunk.pinFor(
                                    ctx, tv.host);
                        }
                        if (pin == null) {
                            // Paired record without a usable pin:
                            // honest dead end, no retry loop —
                            // route straight into re-pairing.
                            main.post(new Runnable() {
                                @Override public void run() {
                                    if (gen != connectGen
                                            || stage[3]) return;
                                    stage[3] = true;
                                    directConnect = false;
                                    attemptInFlight = false;
                                    if (candidate) {
                                        // Candidate has no pin
                                        // for its address; the
                                        // saved host may still
                                        // prove itself. Retry it,
                                        // never terminal.
                                        consecutiveFailures++;
                                        notifyState(
                                                STATE_DISCONNECTED,
                                                null);
                                        syncDiscovery();
                                        scheduleRetry();
                                        return;
                                    }
                                    terminalPairAgain(tv,
                                            "no-pin");
                                }
                            });
                            return;
                        }
                        final RemoteSessionChunk s = new RemoteSessionChunk(
                                identity, tv.host, pin,
                                new RemoteSessionChunk.Listener() {
                                    @Override public void onTransportUp() {
                                        if (gen != connectGen
                                                || stage[3]) return;
                                        stage[0] = true;
                                        attemptTransportUp = true;
                                        core.setPhase(RemoteControlCore.Phase.CONFIGURE);
                                        core.noteInbound(nowMs());
                                        armReadyDeadline(gen, tv,
                                                candidate, stage,
                                                false);
                                    }
                                    @Override public void onConfigured() {
                                        if (gen != connectGen
                                                || stage[3]) return;
                                        stage[1] = true;
                                        core.setPhase(RemoteControlCore.Phase.START);
                                        core.noteInbound(nowMs());
                                        // Only now does the ready
                                        // deadline count (7.5.3).
                                        armReadyDeadline(gen, tv,
                                                candidate, stage,
                                                true);
                                    }
                                    @Override public void onReady() {
                                        if (gen != connectGen
                                                || stage[3]) return;
                                        stage[2] = true;
                                        core.markReady(nowMs());
                                        downSinceElapsed = 0L;
                                        directConnect = false;
                                        cancelReadyDeadline();
                                        attemptInFlight = false;
                                        ready = true;
                                        pinMismatchFirstAtMs = 0L;
                                        consecutiveFailures = 0;
                                                                // A candidate queued before
                                        // this ready is stale now.
                                        pendingCandidates.clear();
                                        if (candidate && currentTv != null
                                                && !tv.host.equals(
                                                        currentTv.host)) {
                                            promoteCandidate(tv);
                                        } else if (pinOverrideHex != null
                                                && !pinOverrideHex
                                                        .equals(tv.pin)) {
                                            // Per-host pin proved
                                            // itself: heal the
                                            // record off-main (A25)
                                            // so the next connect
                                            // uses it first.
                                            final RemoteStoreChunk.Tv
                                                    healed =
                                                    new RemoteStoreChunk.Tv(
                                                            tv.name, tv.host,
                                                            pinOverrideHex,
                                                            tv.mac);
                                            currentTv = healed;
                                            try {
                                                storeBg.execute(
                                                        new Runnable() {
                                                    @Override
                                                    public void run() {
                                                        if (shutdown) {
                                                            return;
                                                        }
                                                        boolean ok =
                                                                RemoteStoreChunk
                                                                .save(ctx,
                                                                        healed,
                                                                        secretGen);
                                                        if (ok) {
                                                            main.post(
                                                                    new Runnable() {
                                                                @Override
                                                                public void run() {
                                                                    Listener l =
                                                                            listener;
                                                                    if (l != null
                                                                            && !shutdown) {
                                                                        l.onTvAddressChanged(
                                                                                healed);
                                                                    }
                                                                }
                                                            });
                                                        }
                                                    }
                                                });
                                            } catch (RejectedExecutionException ignored) {
                                                // Live session is
                                                // unaffected; the
                                                // fallback pin
                                                // still gates the
                                                // next connect.
                                            }
                                        }
                                        syncDiscovery();
                                        notifyState(STATE_CONNECTED, null);
                                        deliverIntents(session);
                                    }
                                    @Override public void onInbound() {
                                        if (gen == connectGen) {
                                            core.noteInbound(nowMs());
                                        }
                                    }
                                    @Override public void onVolume(
                                            int level, int max, boolean muted) {
                                        Listener l = listener;
                                        if (l != null && gen == connectGen) {
                                            l.onVolume(level, max, muted);
                                        }
                                    }
                                    @Override public void onPower(boolean on) {
                                        if (gen == connectGen) {
                                            // DB: report is
                                            // fresh evidence
                                            // first, then it
                                            // clears/releases
                                            // the sequencer.
                                            lastPowerOn = on;
                                            powerReportSeq++;
                                            onFreshPowerReport(on);
                                        }
                                        Listener l = listener;
                                        if (l != null && gen == connectGen) {
                                            l.onPower(on);
                                        }
                                    }
                                    @Override public void onClosed(Exception reason) {
                                        if (gen != connectGen
                                                || stage[3]) return;
                                        stage[3] = true;
                                        directConnect = false;
                                        cancelReadyDeadline();
                                        attemptInFlight = false;
                                        ready = false;
                                        lastPowerOn = null;
                                        session = null;
                                        consecutiveFailures++;
                                        String cls =
                                                classifyFailure(reason);
                                        // Redacted: stage+class
                                        // only, never host/pin.
                                        NexLog.note("remote",
                                                "session closed stage="
                                                + (stage[2] ? "ready"
                                                        : stage[1]
                                                                ? "configured"
                                                                : stage[0]
                                                                        ? "transport"
                                                                        : "connect")
                                                + " class=" + cls
                                                + (candidate
                                                        ? " (candidate)"
                                                        : ""));
                                        notifyState(STATE_DISCONNECTED, null);
                                        syncDiscovery();
                                        evaluateKnownCandidates();
                                        if (!attemptInFlight) {
                                            scheduleRetry();
                                        }
                                        rescuePowerIntentOnClose();
                                    }
                                    @Override public void onKeyboard() {
                                        Listener l = listener;
                                        if (l != null && gen == connectGen) {
                                            l.onKeyboardRequested();
                                        }
                                    }
                                    @Override public void onTextField(
                                            String text,
                                            boolean passwordLikely,
                                            int selStart, int selEnd) {
                                        Listener l = listener;
                                        if (l != null && gen == connectGen) {
                                            l.onImeText(
                                                    RemotePbChunk.capText(text),
                                                    passwordLikely,
                                                    selStart, selEnd);
                                        }
                                    }
                                }, tcpTimeoutMs);
                        if (gen != connectGen || shutdown) {
                            s.close();
                            return;
                        }
                        s.setCoreEpoch(coreEpoch);
                        session = s;
                        // Assignment race (A10): disconnect /
                        // shutdown / a newer attempt may have
                        // run on main between the check above
                        // and this assignment, seeing no (or a
                        // stale) session to close. Re-check and
                        // close ourselves if superseded.
                        if (gen != connectGen || shutdown) {
                            if (session == s) session = null;
                            s.close();
                            return;
                        }
                        if (!probeOnly && failuresAtStart >= 1
                                && !suppressBurst) {
                            // Standby suspected: wake-on-demand
                            // burst before the patient connect
                            // so the TV stack is awake to answer.
                            // Suppressed after an identity
                            // rejection: that TV demonstrably
                            // reached us and refused; stimulus
                            // only disturbs its pairing state.
                            RemoteWakeChunk.wakeBurst(tv.host, ctx);
                        }
                        s.connect(); // blocks until TLS is up
                    } catch (final Exception e) {
                        NexLog.note("remote", "connect failed: "
                                + classifyFailure(e)
                                + (candidate ? " (candidate)" : ""));
                        main.post(new Runnable() {
                            @Override public void run() {
                                if (gen != connectGen
                                        || stage[3]) return;
                                stage[3] = true;
                                directConnect = false;
                                cancelReadyDeadline();
                                attemptInFlight = false;
                                ready = false;
                                session = null;
                                if (!candidate && isPinMismatch(e)) {
                                    // One fallback: the per-host
                                    // pin may be the current one
                                    // (record save failed after a
                                    // re-pair). Only if it differs
                                    // from the pin just refused.
                                    if (pinOverrideHex == null
                                            && tryPinFallback(tv)) {
                                        return;
                                    }
                                    // The TV at the saved address is
                                    // not the paired TV (cert changed
                                    // or address taken over): retrying
                                    // forever helps nobody (VAPT L9).
                                    // Stop and route into re-pairing.
                                    // A candidate mismatch only means
                                    // "not our TV" and falls through
                                    // to the normal saved-host retry.
                                    long nowMs =
                                            android.os.SystemClock
                                            .elapsedRealtime();
                                    if (pinMismatchFirstAtMs == 0L)
                                        pinMismatchFirstAtMs = nowMs;
                                    long elapsed = nowMs
                                            - pinMismatchFirstAtMs;
                                    NexLog.note("remote",
                                            "cw grace class=pin-mismatch elapsedMs="
                                            + elapsed);
                                    if (elapsed < CW_BOOT_GRACE_MS) {
                                        consecutiveFailures++;
                                        notifyState(
                                                STATE_DISCONNECTED,
                                                null);
                                        syncDiscovery();
                                        evaluateKnownCandidates();
                                        if (!attemptInFlight)
                                            scheduleRetry();
                                        return;
                                    }
                                    pinMismatchFirstAtMs = 0L;
                                    terminalPairAgain(tv,
                                            "pin-mismatch");
                                    return;
                                }
                                consecutiveFailures++;
                                notifyState(STATE_DISCONNECTED, null);
                                syncDiscovery();
                                evaluateKnownCandidates();
                                if (!attemptInFlight) scheduleRetry();
                            }
                        });
                    }
                }
            });
            if (!queued) {
                // Bounded queue refused: stay in the retry loop
                // instead of wedging attemptInFlight forever.
                attemptInFlight = false;
                ready = false;
                directConnect = false;
                consecutiveFailures++;
                notifyState(STATE_DISCONNECTED, null);
                // Queue-full is local backpressure, not a TV
                // outcome: no strike, no 500ms hammering.
                scheduleRetryDelayed(RETRY_MS);
                syncDiscovery();
            }
        }

        /** Record pin refused: try the per-host pin once if it
         *  exists and differs. Main thread; the pin read is the
         *  same small sealed lookup promotion already does. */
        private boolean tryPinFallback(RemoteStoreChunk.Tv tv) {
            byte[] perHost = RemoteIdentityChunk.pinFor(ctx, tv.host);
            if (perHost == null || perHost.length != 32) return false;
            String hex = RemoteIdentityChunk.toHex(perHost);
            java.util.Arrays.fill(perHost, (byte) 0);
            if (hex.equalsIgnoreCase(tv.pin)) return false;
            attempt(tv, false, hex);
            return true;
        }

        /** Terminal re-pair route (7.5.3): honest dead end,
         *  no retry loop. Cleans every stale piece — session,
         *  queued input, candidates, retry/deadline callbacks,
         *  current TV — and bumps connectGen so any callback
         *  already queued from the dead attempt is stale.
         *  Main thread only. */
        private void terminalPairAgain(RemoteStoreChunk.Tv tv,
                                       String cls) {
            NexLog.note("remote", "terminal re-pair class="
                    + cls);
            RemoteGraceChunk.noteTerminalRepair(tv);
            wantConnected = false;
            attemptInFlight = false;
            ready = false;
            consecutiveFailures = 0;
            connectGen++;
            main.removeCallbacks(retry);
            main.removeCallbacks(restartDiscovery);
            cancelReadyDeadline();
            pendingCandidates.clear();
            clearIntents();
            closeSession();
            currentTv = null;
            notifyState(STATE_DISCONNECTED,
                    ctx.getString(R.string.remote_pair_again));
            syncDiscovery();
            Listener l = listener;
            if (l != null) l.onPairAgainNeeded(tv);
        }

        /** Ready deadline, two phases (7.5.3):
         *  configuredPhase=false (transport up, no
         *  remote_configure): READY_DEADLINE_MS bound so a
         *  ping-forever standby wedge cannot hold the loop,
         *  but expiry is standby-shaped ("configure-timeout",
         *  decays a strike, never terminal).
         *  configuredPhase=true (configure seen, no
         *  remote_start): CONFIGURED_READY_DEADLINE_MS, and
         *  expiry counts as a rejection strike — a live
         *  protocol peer withholding start is refusing the
         *  session. Generation+stage owned: a deadline from
         *  a superseded/dead attempt does nothing. */
        private void armReadyDeadline(final int gen,
                final RemoteStoreChunk.Tv tv,
                final boolean candidate,
                final boolean[] stage,
                final boolean configuredPhase) {
            cancelReadyDeadline();
            readyDeadline = new Runnable() {
                @Override public void run() {
                    readyDeadline = null;
                    if (gen != connectGen || shutdown
                            || !wantConnected || ready
                            || stage[3] || stage[2]) {
                        return;
                    }
                    stage[3] = true;
                    directConnect = false;
                    attemptInFlight = false;
                    ready = false;
                    consecutiveFailures++;
                    closeSession();
                    String cls = configuredPhase
                            ? "ready-deadline"
                            : "configure-timeout";
                    NexLog.note("remote", "deadline class="
                            + cls + (candidate
                                    ? " (candidate)" : ""));
                    notifyState(STATE_DISCONNECTED, null);
                    syncDiscovery();
                    evaluateKnownCandidates();
                    if (!attemptInFlight) scheduleRetry();
                }
            };
            main.postDelayed(readyDeadline, configuredPhase
                    ? CONFIGURED_READY_DEADLINE_MS
                    : READY_DEADLINE_MS);
        }

        private void cancelReadyDeadline() {
            if (readyDeadline != null) {
                main.removeCallbacks(readyDeadline);
                readyDeadline = null;
            }
        }

        // -- queued any-input (keys / text / Apps launch) --

        private void clearIntents() {
            wakeSettleDone = false;
            skipWakeSettle = false;
            // DB: generation turn kills owed-stimulus /
            // verify / quiet-reconnect guards for the
            // abandoned intents.
            powerGen++;
            quietReconnectSeq = 0L;
            owedStimulusSeq = 0L;
            powerReleaseDeferred = false;
            replaySettlePending = false;
            powerTaps.clear();
            inputQueue.clear();
            pendingPowerUntil = 0L;
            pendingEnterUntil = 0L;
            pendingLaunchUntil = 0L;
            pendingLaunchPkg = null;
        }

        /** Refresh the pending* mirrors from the queue (the
         *  source of truth) after every queue mutation. */
        private void syncIntentMirrors() {
            long powerUntil = 0L;
            long enterUntil = 0L;
            long launchUntil = 0L;
            String launchPkg = null;
            for (RemoteInputQueueChunk.Entry e
                    : inputQueue.snapshot()) {
                if (e.type == RemoteInputQueueChunk.TYPE_KEY
                        && e.keyCode == KEY_POWER) {
                    powerUntil = Math.max(powerUntil,
                            e.expiresAt);
                } else if (e.type
                        == RemoteInputQueueChunk.TYPE_KEY
                        && e.keyCode == KEY_ENTER) {
                    enterUntil = Math.max(enterUntil,
                            e.expiresAt);
                } else if (e.type
                        == RemoteInputQueueChunk.TYPE_LAUNCH) {
                    // Latest launch in press order.
                    launchPkg = e.payload;
                    launchUntil = e.expiresAt;
                }
            }
            pendingPowerUntil = powerUntil;
            pendingEnterUntil = enterUntil;
            pendingLaunchUntil = launchUntil;
            pendingLaunchPkg = launchPkg;
        }


        /** Replay queued input on ready. DB: a queued
         *  Power entry is the sequencer's outstanding
         *  intent (seq + target preserved in the queue);
         *  replay never primes the sequencer and never
         *  downgrades to WAKEUP on elapsed/attempt
         *  evidence — the fresh pre-ready report decides
         *  purely against the target: equal = no toggle,
         *  different = POWER, unknown + target ON =
         *  WAKEUP + stimulus + fresh verify, unknown +
         *  target OFF = one quiet reconnect to elicit
         *  the report, never a blind toggle. Non-Power
         *  entries replay in press order after the wake
         *  key + settle (H/L preserved); expired entries
         *  drop, and an undelivered remainder requeues
         *  front with original expiries/seq/target. */
        private void deliverIntents(RemoteSessionChunk s) {
            if (s == null) return; // keep queued for next ready
            // Power releases promoted during replay defer
            // until replay finishes, so a next intent
            // closing/reconnecting the session cannot
            // strand the entries still replaying.
            inDeliverIntents = true;
            try {
                deliverIntentsInner(s);
            } finally {
                inDeliverIntents = false;
            }
        }

        private void deliverIntentsInner(
                RemoteSessionChunk s) {
            expirePowerTaps();
            java.util.List<RemoteInputQueueChunk.Entry> entries =
                    inputQueue.drainFresh(
                            System.currentTimeMillis());
            syncIntentMirrors();
            RemoteInputQueueChunk.Entry powerEntry = null;
            java.util.List<RemoteInputQueueChunk.Entry> rest =
                    new java.util.ArrayList<>();
            for (RemoteInputQueueChunk.Entry e : entries) {
                if (e.type == RemoteInputQueueChunk.TYPE_KEY
                        && e.keyCode == KEY_POWER) {
                    if (powerEntry == null
                            && powerTaps.isOutstanding(e.seq)
                            && powerTaps.phase()
                            == RemoteControlCore
                                    .PowerTapSequencer
                                    .Phase.PENDING) {
                        powerEntry = e;
                    } else {
                        // Sequencer is the single owner: a
                        // Power entry that is not its
                        // pending outstanding intent is a
                        // duplicate/orphan and must never
                        // decide a second time.
                        NexLog.note("remote",
                                "power replay drop seq="
                                + e.seq);
                    }
                } else {
                    rest.add(e);
                }
            }
            boolean powerKeySent = false;
            if (powerEntry != null) {
                long seq = powerEntry.seq;
                boolean targetOn = powerEntry.targetOn;
                int key = powerTargetKey(lastPowerOn,
                        targetOn);
                if (key == KEY_WAKEUP
                        && powerEscalatedSeq == seq) {
                    // DC evidence escalation: WAKEUP was
                    // already tried/ignored, fresh session
                    // gets the explicit KEY_POWER escape.
                    key = KEY_POWER;
                }
                if (key == 0 && lastPowerOn != null) {
                    // Report already equals target: the
                    // stimulus/reconnect achieved it, no
                    // toggle. Release of the next tap is
                    // deferred until replay finishes.
                    NexLog.note("remote",
                            "power replay satisfied seq="
                            + seq + " targetOn=" + targetOn);
                    completePowerIntent(seq, true);
                } else if (key == 0) {
                    // Unknown report, target OFF: never
                    // blind-toggle. Keep the intent (and
                    // anything pressed with it) queued
                    // and elicit state with one quiet
                    // reconnect; replay then decides.
                    inputQueue.requeueFront(entries);
                    syncIntentMirrors();
                    quietReconnectForPower(seq, targetOn);
                    return;
                } else {
                    if (!sendPowerKey(s, key, seq, targetOn,
                            "replay-power")) {
                        // Unwritten: nothing delivered,
                        // requeue everything preserved.
                        inputQueue.requeueFront(entries);
                        syncIntentMirrors();
                        return;
                    }
                    powerKeySent = true;
                    if (key == KEY_WAKEUP) {
                        powerTaps.markAwaitingVerify(seq);
                        if (currentTv != null) {
                            wakeStimulus(currentTv);
                        }
                        schedulePowerVerify(s, seq);
                    } else {
                        powerTaps.markAwaitingReport(seq);
                    }
                }
            }
            boolean hasNonPower = !rest.isEmpty();
            // H: WAKEUP first for queued non-Power input
            // so it lands on an awake screen, unless a
            // Power key already woke it or the TV
            // already reports on. A Power key toward OFF
            // is never fought with a WAKEUP behind it.
            if (hasNonPower && !powerKeySent
                    && !Boolean.TRUE.equals(lastPowerOn)) {
                RemoteControlCore.Command wakeCmd =
                        coreCommand(
                                RemoteControlCore.Kind.POWER,
                                KEY_WAKEUP, DIR_SHORT, null,
                                0, 0, "replay-wake");
                if (!s.sendKey(KEY_WAKEUP, DIR_SHORT,
                        wakeCmd.id,
                        receiptSink(wakeCmd, null))) {
                    inputQueue.requeueFront(rest);
                    syncIntentMirrors();
                    releaseDeferredPower();
                    return;
                }
                // Fresh-evidence verify only (BR/DB):
                // still-off on a fresh report gets one
                // POWER; stale/unknown never toggles.
                scheduleWakeVerify(s);
            }
            if (hasNonPower && skipWakeSettle) {
                // AI: notification Play/Mute replay lands
                // now, no 700ms settle.
                skipWakeSettle = false;
                wakeSettleDone = true;
            }
            if (hasNonPower && !wakeSettleDone) {
                // L first-try swipe settle, preserved.
                wakeSettleDone = true;
                inputQueue.requeueFront(rest);
                syncIntentMirrors();
                replaySettlePending = true;
                final RemoteSessionChunk fs = s;
                main.postDelayed(() -> {
                    replaySettlePending = false;
                    if (!shutdown && wantConnected && ready
                            && session == fs) {
                        deliverIntents(fs);
                    } else {
                        releaseDeferredPower();
                    }
                }, 700L);
                return;
            }
            for (int i = 0; i < rest.size(); i++) {
                RemoteInputQueueChunk.Entry e = rest.get(i);
                boolean delivered = true;
                int unsentKeys = 0;
                if (e.type == RemoteInputQueueChunk.TYPE_KEY) {
                    for (int n = 0; n < e.count; n++) {
                        final int unsent = e.count - n;
                        final RemoteInputQueueChunk.Entry fe = e;
                        RemoteControlCore.Command kc =
                                coreCommand(
                                        RemoteControlCore
                                                .Kind.KEY,
                                        e.keyCode, DIR_SHORT,
                                        null, 0, 0,
                                        e.seq != 0L
                                                ? "notification"
                                                : "replay",
                                        e.seq);
                        if (!s.sendKey(e.keyCode, DIR_SHORT,
                                kc.id, receiptSink(kc,
                                        new Runnable() {
                            @Override public void run() {
                                if (!shutdown
                                        && wantConnected) {
                                    RemoteInputQueueChunk.Entry rq =
                                            RemoteInputQueueChunk
                                                    .Entry.key(
                                                            fe.keyCode,
                                                            unsent,
                                                            fe.expiresAt);
                                    rq.seq = fe.seq;
                                    rq.targetOn = fe.targetOn;
                                    inputQueue.requeueFront(
                                            java.util
                                                    .Collections
                                                    .singletonList(rq));
                                    syncIntentMirrors();
                                    if (currentTv != null) {
                                        wakeAndReconnect(
                                                currentTv);
                                    }
                                }
                            }
                        }))) {
                            delivered = false;
                            unsentKeys = e.count - n;
                            break;
                        }
                    }
                } else if (e.type
                        == RemoteInputQueueChunk.TYPE_TEXT) {
                    final RemoteInputQueueChunk.Entry fe2 = e;
                    RemoteControlCore.Command tc = coreCommand(
                            RemoteControlCore.Kind.TEXT, 0,
                            DIR_SHORT, e.payload, e.selStart,
                            e.selEnd, "replay");
                    delivered = s.sendText(e.payload,
                                e.selStart, e.selEnd, tc.id,
                                receiptSink(tc, new Runnable() {
                            @Override public void run() {
                                if (!shutdown
                                        && wantConnected) {
                                    inputQueue.requeueFront(
                                            java.util
                                                    .Collections
                                                    .singletonList(
                                                            fe2));
                                    syncIntentMirrors();
                                    if (currentTv != null) {
                                        wakeAndReconnect(
                                                currentTv);
                                    }
                                }
                            }
                        }));
                } else {
                    final RemoteInputQueueChunk.Entry fe3 = e;
                    RemoteControlCore.Command lc = coreCommand(
                            RemoteControlCore.Kind.LAUNCH, 0,
                            DIR_SHORT, e.payload, 0, 0,
                            "replay");
                    delivered = s.launchApp(
                            RemoteAppsChunk.launchLink(e.payload),
                            lc.id, receiptSink(lc,
                                    new Runnable() {
                            @Override public void run() {
                                if (!shutdown
                                        && wantConnected) {
                                    inputQueue.requeueFront(
                                            java.util
                                                    .Collections
                                                    .singletonList(
                                                            fe3));
                                    syncIntentMirrors();
                                    if (currentTv != null) {
                                        wakeAndReconnect(
                                                currentTv);
                                    }
                                }
                            }
                        }));
                }
                if (!delivered) {
                    java.util.List<RemoteInputQueueChunk.Entry>
                            remaining =
                            new java.util.ArrayList<>();
                    if (e.type
                            == RemoteInputQueueChunk.TYPE_KEY) {
                        RemoteInputQueueChunk.Entry rq =
                                RemoteInputQueueChunk.Entry.key(
                                        e.keyCode, unsentKeys,
                                        e.expiresAt);
                        rq.seq = e.seq;
                        rq.targetOn = e.targetOn;
                        remaining.add(rq);
                    } else {
                        remaining.add(e);
                    }
                    for (int j = i + 1; j < rest.size(); j++) {
                        remaining.add(rest.get(j));
                    }
                    inputQueue.requeueFront(remaining);
                    syncIntentMirrors();
                    releaseDeferredPower();
                    return;
                }
            }
            releaseDeferredPower();
        }

        private static boolean isPinMismatch(Throwable e) {
            for (Throwable t = e; t != null; t = t.getCause()) {
                if (t instanceof RemoteIdentityChunk
                        .PinMismatchException) {
                    return true;
                }
            }
            return false;
        }

        /**
         * Candidate proved itself (pinned handshake + ready):
         * rewrite the saved host, move the pin, keep name/MAC.
         * currentTv flips immediately on main; every sealed
         * write runs on storeBg (A25) with shutdown/generation
         * checks before each commit, and the old record is
         * removed only after the new one is stored. The
         * address-changed callback posts back to main after
         * the writes so list/pad never read a half-promoted
         * store.
         */
        private void promoteCandidate(final RemoteStoreChunk.Tv tv) {
            final RemoteStoreChunk.Tv old = currentTv;
            if (shutdown || old == null) return;
            // Promotion safety (VAPT L12): the candidate must
            // carry the saved TV's exact pin (the handshake
            // just proved it).
            if (!old.pin.equals(tv.pin)) return;
            currentTv = tv;
            final long secretGen = RemoteIdentityChunk.generation();
            Runnable work = new Runnable() {
                @Override public void run() {
                    if (shutdown) return;
                    try {
                        byte[] pin = RemoteIdentityChunk.fromHex(tv.pin);
                        if (pin != null && pin.length == 32) {
                            RemoteIdentityChunk.savePin(
                                    ctx, tv.host, pin, secretGen);
                            java.util.Arrays.fill(pin, (byte) 0);
                        }
                    } catch (Exception ignored) {
                        // Record pin still gates every connect.
                    }
                    if (shutdown) return;
                    boolean saved = RemoteStoreChunk.save(
                            ctx, tv, secretGen);
                    if (!saved) {
                        NexLog.note("remote",
                                "candidate promotion save failed; "
                                        + "old record kept");
                    }
                    if (saved && !shutdown
                            && !old.host.equals(tv.host)) {
                        RemoteStoreChunk.remove(ctx, old.host);
                    }
                    main.post(new Runnable() {
                        @Override public void run() {
                            Listener l = listener;
                            if (l != null && !shutdown) {
                                l.onTvAddressChanged(tv);
                            }
                        }
                    });
                }
            };
            try {
                storeBg.execute(work);
            } catch (RejectedExecutionException e) {
                // Queue full/shutdown: live session keeps
                // working; rediscovery re-promotes next time.
                NexLog.note("remote",
                        "candidate promotion deferred: store busy");
            }
        }

        @Override public void disconnect() {
            wantConnected = false;
            downSinceElapsed = 0L;
            directConnect = false;
            probeOnly = false;
            main.removeCallbacks(retry);
            main.removeCallbacks(restartDiscovery);
            cancelReadyDeadline();
            connectGen++;
            attemptInFlight = false;
            pendingCandidates.clear();
            clearIntents();
            ready = false;
            // Stale-state cleanup (7.5.3): strikes/failures
            // and the current TV do not survive disconnect;
            // the next connect re-supplies its TV and starts
            // from a clean gate.
            consecutiveFailures = 0;
            closeSession();
            lastPowerOn = null;
            currentTv = null;
            syncDiscovery();
            notifyState(STATE_DISCONNECTED, null);
        }

        @Override public boolean isConnected() {
            RemoteSessionChunk s = session;
            return ready && s != null && s.isOpen() && !s.isStale();
        }

        @Override public boolean isShutdown() { return shutdown; }

        @Override public boolean isConnectingOrConnected() {
            return !shutdown && (attemptInFlight || isConnected());
        }

        @Override public boolean dbPingFreshLive() {
            return sessionLive(session);
        }
        @Override public boolean dbSuspect() {
            RemoteSessionChunk s = session;
            return ready && s != null && s.isOpen()
                    && !s.isStale()
                    && s.suspectBeyond(RemoteControlCore
                            .SUSPECT_INBOUND_MS);
        }
        @Override public long dbAttemptAgeMs() {
            return attemptInFlight && attemptStartedElapsed > 0L
                    ? Math.max(0L, android.os.SystemClock
                            .elapsedRealtime()
                            - attemptStartedElapsed)
                    : 0L;
        }
        @Override public boolean dbAttemptInFlight() {
            return attemptInFlight;
        }
        @Override public void reconnectQuietNow(
                RemoteStoreChunk.Tv tv) {
            if (tv == null || shutdown
                    || RemoteGraceChunk.dbTerminalLatched(tv)) {
                return;
            }
            if (currentTv == null
                    || !tv.host.equals(currentTv.host)
                    || !tv.pin.equals(currentTv.pin)) {
                clearIntents();
                consecutiveFailures = 0;
            }
            wantConnected = true;
            directConnect = false;
            if (downSinceElapsed == 0L) {
                downSinceElapsed = android.os.SystemClock
                        .elapsedRealtime();
            }
            currentTv = tv;
            main.removeCallbacks(retry);
            dropStaleReadySession();
            if (attemptInFlight) {
                // DC: return/tick never churns a young
                // attempt; bounded restart is separate.
                return;
            }
            suppressAttemptWakeBurst = true;
            try { attempt(tv, false); }
            finally { suppressAttemptWakeBurst = false; }
        }
        @Override public void restartAttemptQuiet(
                RemoteStoreChunk.Tv tv) {
            if (tv == null || shutdown
                    || RemoteGraceChunk.dbTerminalLatched(tv)) {
                return;
            }
            if (currentTv == null
                    || !tv.host.equals(currentTv.host)
                    || !tv.pin.equals(currentTv.pin)) {
                clearIntents();
                consecutiveFailures = 0;
            }
            wantConnected = true;
            directConnect = false;
            currentTv = tv;
            main.removeCallbacks(retry);
            // attempt() closes the old session, bumps gen,
            // notifies CONNECTING only and preserves the
            // input queue (same host+pin). No stimulus,
            // no manufactured input.
            suppressAttemptWakeBurst = true;
            try { attempt(tv, false); }
            finally { suppressAttemptWakeBurst = false; }
        }

        @Override public Boolean powerState() {
            // Only meaningful on a live session; a stale
            // report from a dead session must read unknown.
            return isConnected() ? lastPowerOn : null;
        }

        @Override public boolean sendKeyLiveOnly(int keyCode) {
            if (shutdown || !wantConnected || keyCode <= 0) {
                return false;
            }
            RemoteSessionChunk s = session;
            // Live only: no queue, no wake, no reconnect —
            // the BH sleep path must never blind-toggle.
            if (!sessionLive(s)) return false;
            RemoteControlCore.Command kc = coreCommand(
                    RemoteControlCore.Kind.POWER, keyCode,
                    DIR_SHORT, null, 0, 0, "live-only");
            return s.sendKey(keyCode, DIR_SHORT, kc.id,
                    receiptSink(kc, null));
        }

        /** Live = ready on an open, non-stale session: the
         *  only state where input is written immediately.
         *  Pre-ready input is never written pre-start (a
         *  standby TV may silently ignore it); disconnected /
         *  connecting / pre-ready / stale input queues for
         *  replay on ready instead. */
        private boolean sessionLive(RemoteSessionChunk s) {
            // Suspect gate (7.5s ping silence): never write
            // into a suspect socket; queue + reconnect on a
            // fresh epoch instead. That write was AH.
            return ready && s != null && s.isOpen()
                    && !s.isStale()
                    && !s.suspectBeyond(
                            RemoteControlCore
                                    .SUSPECT_INBOUND_MS);
        }

        /** CZ old-path gate: direct write only on a
         *  ping-fresh live session. Suspect/stale/screen-off
         *  never try-written (CY/AH dead socket); those
         *  queue + stimulus + fresh reconnect + replay. */
        private boolean sessionTryWrite(
                RemoteSessionChunk s) {
            return sessionLive(s);
        }

        private boolean explicitPressGate(
                RemoteSessionChunk s) {
            if (!sessionTryWrite(s)) return false;
            s.reassertActive(); // CX preserved
            return true;
        }

        @Override public boolean
                explicitPressNeedsBurstLocks() {
            RemoteSessionChunk s = session;
            return !sessionTryWrite(s) || screenOff()
                    || lastPowerOn == null;
        }

        /** BN: TV itself reported screen off on this session. */
        private boolean screenOff() {
            return Boolean.FALSE.equals(lastPowerOn);
        }

        /** DB fresh-only wake verify for queued
         *  non-Power input: KEY_POWER only on a fresh
         *  still-off report (arriving after the WAKEUP)
         *  at ~900ms. Stale/unknown never toggles and
         *  there is no long-grace retry (BR relock):
         *  WAKEUP woke the TV, it did not re-report,
         *  and a stale-evidence POWER relocked it.
         *  Power intents use schedulePowerVerify,
         *  which additionally elicits state with one
         *  quiet reconnect instead of toggling blind. */
        private void scheduleWakeVerify(
                final RemoteSessionChunk s) {
            final long seqAtWake = powerReportSeq;
            main.postDelayed(() -> {
                if (shutdown || !wantConnected || !ready
                        || session != s
                        || !sessionLive(s)) {
                    return;
                }
                if (powerVerifyShouldPower(lastPowerOn,
                        powerReportSeq != seqAtWake,
                        true)) {
                    RemoteControlCore.Command vc =
                            coreCommand(
                            RemoteControlCore.Kind.POWER,
                            KEY_POWER, DIR_SHORT, null,
                            0, 0, "wake-verify");
                    s.sendKey(KEY_POWER, DIR_SHORT,
                            vc.id, receiptSink(vc, null));
                }
            }, 900L);
        }

        /** CZ known screen-off: never WAKEUP-try-write
         *  the retained session (this TV ignores it in
         *  standby). Queue the press; stimulus + fresh
         *  reconnect + replay-on-ready wakes it, exactly
         *  the old one-shot path, inside Instant. */
        private boolean wakeScreenThen(
                final RemoteSessionChunk s,
                final Runnable press,
                final Runnable queueFallback) {
            queueFallback.run();
            return true;
        }

        /** A ready session that died or went stale under us:
         *  drop it so wake/reconnect starts clean. A pre-ready
         *  session is never touched here — the attempt, ready
         *  deadline and retry loop own it, and closing it from
         *  a press would sabotage a connect already in flight
         *  (its socket is not even assigned yet). */
        private void dropStaleReadySession() {
            RemoteSessionChunk s = session;
            if (ready && s != null
                    && (!s.isOpen() || s.isStale()
                            || s.suspectBeyond(
                                    RemoteControlCore
                                            .SUSPECT_INBOUND_MS))) {
                closeSession();
                ready = false;
            }
        }

        /** Wake + reconnect for a queued press: wake() runs
         *  the Cast/WoL/burst stimulus and attempts at once
         *  when no attempt is in flight; kickReconnect covers
         *  the wake-already-in-flight early return, so a
         *  press always also reconnects. A full queue still
         *  wakes — the user is standing there pressing. */
        private void wakeAndReconnect(RemoteStoreChunk.Tv tv) {
            // CZ: queued explicit press = fresh epoch.
            // A retained ready session here is suspect/
            // stale/screen-off (direct path handled fresh
            // on); dropping it makes reconnect+replay
            // actually happen instead of stranding queue.
            if (ready) {
                closeSession();
                ready = false;
            }
            wake(tv);
            // H/BL: an attempt stuck against a sleeping TV
            // must not swallow the press. BL: restart after
            // 1.5s (notification probe expiry lands here)
            // instead of waiting out the 6s TCP budget /
            // old 4s age gate — stimulus already fired, so
            // reconnect against the now-waking TV at once.
            long now = android.os.SystemClock.elapsedRealtime();
            if (attemptInFlight && !ready
                    && !attemptTransportUp
                    && now - attemptStartedElapsed > 1_500L) {
                attemptStartedElapsed = now;
                main.post(() -> {
                    if (!shutdown && wantConnected && !ready
                            && currentTv != null) {
                        attempt(currentTv, false);
                    }
                });
                return;
            }
            kickReconnect();
            // BV: the press may land <1.5s into a quiet
            // pad-open attempt SYN-hanging against the
            // sleeping TV (no restart above). If still no
            // transport 1.5s after the press, restart once
            // against the now-waking TV. DB: this is the
            // one restart owner for every explicit input,
            // Power included — no per-press restart timers
            // elsewhere. Transport-up attempts are never
            // restarted.
            if (!wakeRestartArmed) {
                wakeRestartArmed = true;
                main.postDelayed(() -> {
                    wakeRestartArmed = false;
                    if (!shutdown && wantConnected && !ready
                            && attemptInFlight
                            && !attemptTransportUp
                            && currentTv != null) {
                        attempt(currentTv, false);
                    }
                }, 1_500L);
            }
        }

        @Override public void wakeHint() {
            lastInputElapsed =
                    android.os.SystemClock.elapsedRealtime();
            if (shutdown || !wantConnected) return;
            if (ready) {
                // BN: Apps/keyboard open on a known screen-off
                // TV wakes the screen now, not on first pick.
                if (screenOff() && currentTv != null) {
                    wakeAndReconnect(currentTv);
                }
                return;
            }
            RemoteStoreChunk.Tv tv = currentTv;
            if (tv != null) wakeAndReconnect(tv);
        }

        private boolean queueKeyAndWake(int keyCode) {
            RemoteStoreChunk.Tv tv = currentTv;
            if (tv == null) return false;
            boolean accepted = inputQueue.offerKey(keyCode,
                    System.currentTimeMillis(),
                    keyCode == KEY_POWER
                            ? POWER_INTENT_TTL_MS
                            : INTENT_TTL_MS);
            syncIntentMirrors();
            wakeAndReconnect(tv);
            return accepted;
        }

        private boolean queueTextAndWake(String cappedText,
                                         int selStart, int selEnd) {
            RemoteStoreChunk.Tv tv = currentTv;
            if (tv == null) return false;
            boolean accepted = inputQueue.offerText(cappedText,
                    selStart, selEnd,
                    System.currentTimeMillis(), INTENT_TTL_MS);
            syncIntentMirrors();
            wakeAndReconnect(tv);
            return accepted;
        }

        private boolean queueLaunchAndWake(String pkg) {
            RemoteStoreChunk.Tv tv = currentTv;
            if (tv == null) return false;
            boolean accepted = inputQueue.offerLaunch(pkg,
                    System.currentTimeMillis(), INTENT_TTL_MS);
            syncIntentMirrors();
            wakeAndReconnect(tv);
            return accepted;
        }

        /** DB: pad Power. Synthetic negative seq into
         *  the same sequencer notification Power uses —
         *  single ownership, exact double taps from any
         *  source sequence against each other. */
        @Override public boolean sendPowerToggle() {
            lastInputElapsed =
                    android.os.SystemClock.elapsedRealtime();
            if (shutdown || !wantConnected) return false;
            return admitPowerTap(--syntheticPowerSeq);
        }

        @Override public boolean sendPowerToggleExact(
                long seq) {
            lastInputElapsed =
                    android.os.SystemClock.elapsedRealtime();
            if (shutdown || !wantConnected) return false;
            return admitPowerTap(seq);
        }

        /** Admit one Power press as a target-state
         *  intent. Base target from the last report
         *  (on = OFF, off/unknown = ON); a tap behind a
         *  pending intent flips its target inside the
         *  sequencer. Duplicate seq = already owned,
         *  exactly once. */
        private boolean admitPowerTap(long seq) {
            // DC: stale TRUE on a suspect/down session
            // is unknown, not proof the screen is on.
            Boolean base = lastPowerOn;
            if (Boolean.TRUE.equals(base)
                    && !sessionLive(session)) {
                base = null;
            }
            RemoteControlCore.PowerTapSequencer.Decision d =
                    powerTaps.tap(seq,
                            powerBaseTargetOn(base),
                            System.currentTimeMillis());
            if (d == RemoteControlCore.PowerTapSequencer
                    .Decision.DUPLICATE) {
                NexLog.note("remote",
                        "power tap duplicate seq=" + seq);
                return true;
            }
            schedulePowerTapExpiry();
            if (d == RemoteControlCore.PowerTapSequencer
                    .Decision.COALESCE) {
                // DC re-kick: stimulus + escalation for
                // the pending wake, same intent, no flip.
                NexLog.note("remote",
                        "power tap coalesce re-kick seq="
                        + seq);
                RemoteControlCore.PowerTapSequencer.Entry o =
                        powerTaps.outstanding();
                RemoteStoreChunk.Tv tv = currentTv;
                if (o != null && tv != null) {
                    wakeStimulus(tv);
                    if (powerTaps.phase() == RemoteControlCore
                                    .PowerTapSequencer
                                    .Phase.PENDING
                            && inputQueue.containsSeq(o.seq)) {
                        wakeAndReconnect(tv);
                    } else if (!sessionLive(session)) {
                        escalatePowerWake(o.seq);
                    }
                }
                return true;
            }
            if (d == RemoteControlCore.PowerTapSequencer
                    .Decision.QUEUE) {
                NexLog.note("remote",
                        "power tap queued seq=" + seq
                        + " pending="
                        + powerTaps.pendingCount());
                return true;
            }
            RemoteControlCore.PowerTapSequencer.Entry e =
                    powerTaps.outstanding();
            if (e == null) return false;
            NexLog.note("remote",
                    "power intent seq=" + e.seq
                    + " targetOn=" + e.targetOn);
            return executePowerIntentLoop(e);
        }

        private enum PowerExec { DONE, COMPLETE, REFUSED }

        /** Execute the outstanding intent, then any
         *  next intent its completion/refusal promotes,
         *  in order. @return false only when the first
         *  intent was refused before executing. */
        private boolean executePowerIntentLoop(
                RemoteControlCore.PowerTapSequencer.Entry
                        first) {
            RemoteControlCore.PowerTapSequencer.Entry e =
                    first;
            boolean firstRefused = false;
            while (e != null) {
                PowerExec r = executePowerIntent(e);
                if (r == PowerExec.DONE) break;
                if (r == PowerExec.REFUSED
                        && e == first) {
                    firstRefused = true;
                }
                e = powerTaps.completeOutstanding(e.seq,
                        r == PowerExec.COMPLETE);
                if (e != null) {
                    NexLog.note("remote",
                            "power intent released seq="
                            + e.seq + " targetOn="
                            + e.targetOn);
                    schedulePowerTapExpiry();
                }
            }
            return !firstRefused;
        }

        /** Execute one outstanding target-state intent.
         *  Proven-on target OFF on a ping-fresh session:
         *  instant direct POWER, unchanged, no stimulus,
         *  no verify. Unknown target ON ping-fresh:
         *  WAKEUP + stimulus, never POWER, then fresh
         *  verify / one quiet reconnect. Report already
         *  equals target ping-fresh: no toggle.
         *  Known-off, unknown-down and suspect intents
         *  queue (seq + target preserved) for one fresh
         *  reconnect replay — known-off is never DA
         *  direct-sent, this TV ignores keys in standby
         *  (BN); target ON queues with stimulus, target
         *  OFF queues with a quiet reconnect only, so
         *  stimulus never wakes a TV being turned off. */
        private PowerExec executePowerIntent(
                RemoteControlCore.PowerTapSequencer.Entry e) {
            if (shutdown || !wantConnected) {
                return PowerExec.REFUSED;
            }
            RemoteSessionChunk s = session;
            boolean live = sessionTryWrite(s);
            if (live && !e.targetOn
                    && Boolean.TRUE.equals(lastPowerOn)) {
                explicitPressGate(s); // CX preserved
                if (sendPowerKey(s, KEY_POWER, e.seq,
                        false, "power-gate")) {
                    powerTaps.markAwaitingReport(e.seq);
                    return PowerExec.DONE;
                }
                if (sessionTryWrite(s)) {
                    return PowerExec.REFUSED;
                }
                // Died under the press, proven unwritten:
                // queue for quiet-reconnect replay below.
            } else if (live && e.targetOn
                    && !Boolean.TRUE.equals(lastPowerOn)) {
                // DC DA shape: ping-fresh direct KEY_POWER
                // known-off/unknown, stimulus parallel after
                // the frame, session never closed first.
                // Evidence verify escalates once if the
                // standby session ignores it.
                explicitPressGate(s); // CX preserved
                if (sendPowerKey(s, KEY_POWER, e.seq,
                        true, "power-direct")) {
                    powerTaps.markAwaitingVerify(e.seq);
                    if (currentTv != null) {
                        wakeStimulus(currentTv);
                    }
                    schedulePowerVerify(s, e.seq);
                    return PowerExec.DONE;
                }
                if (sessionTryWrite(s)) {
                    return PowerExec.REFUSED;
                }
            } else if (live && lastPowerOn != null
                    && lastPowerOn.booleanValue()
                            == e.targetOn) {
                return PowerExec.COMPLETE;
            }
            if (ready && s != null && !s.isOpen()) {
                closeSession();
                ready = false;
            }
            RemoteStoreChunk.Tv tv = currentTv;
            if (tv == null) return PowerExec.REFUSED;
            if (!requeuePowerEntry(e.seq, e.targetOn)) {
                return PowerExec.REFUSED;
            }
            powerTaps.markPending(e.seq);
            if (e.targetOn) {
                wakeAndReconnect(tv);
            } else {
                quietReconnectForPower(e.seq, false);
            }
            return PowerExec.DONE;
        }

        /** Receipted Power/WAKEUP frame for an intent.
         *  Async unwritten requeues the same seq/target
         *  for reconnect replay; written is never
         *  blind-retried. */
        private boolean sendPowerKey(RemoteSessionChunk s,
                int key, final long seq,
                final boolean targetOn, String source) {
            RemoteControlCore.Command cmd = coreCommand(
                    RemoteControlCore.Kind.POWER, key,
                    DIR_SHORT, null, 0, 0, source, seq);
            return s.sendKey(key, DIR_SHORT, cmd.id,
                    receiptSink(cmd, () ->
                            onPowerFrameUnwritten(seq,
                                    targetOn)));
        }

        /** A Power frame proved unwritten: preserve the
         *  intent exactly once and reconnect (stimulus
         *  only toward ON). No-op when the intent
         *  already completed/expired or is already
         *  queued for replay. */
        private void onPowerFrameUnwritten(long seq,
                boolean targetOn) {
            if (shutdown || !wantConnected) return;
            if (!powerTaps.isOutstanding(seq)) return;
            if (powerTaps.phase() == RemoteControlCore
                            .PowerTapSequencer.Phase.PENDING
                    && inputQueue.containsSeq(seq)) {
                return;
            }
            powerTaps.markPending(seq);
            if (!requeuePowerEntry(seq, targetOn)) return;
            RemoteStoreChunk.Tv tv = currentTv;
            if (tv == null) return;
            if (targetOn) {
                wakeAndReconnect(tv);
            } else {
                quietReconnectForPower(seq, false);
            }
        }

        /** Store the outstanding intent for replay with
         *  its remaining intent TTL. @return false when
         *  the queue is full or the intent already
         *  outlived its TTL. Already-queued = true. */
        private boolean requeuePowerEntry(long seq,
                boolean targetOn) {
            if (inputQueue.containsSeq(seq)) return true;
            RemoteControlCore.PowerTapSequencer.Entry o =
                    powerTaps.outstanding();
            long now = System.currentTimeMillis();
            long ttl = POWER_INTENT_TTL_MS;
            if (o != null && o.seq == seq) {
                ttl = o.pressedAtMs + POWER_INTENT_TTL_MS
                        - now;
                if (ttl <= 0L) return false;
            }
            boolean ok = inputQueue.offerPower(seq,
                    targetOn, now, ttl);
            syncIntentMirrors();
            return ok;
        }

        /** Fresh TV report: always clears an executed
         *  outstanding intent and releases exactly one
         *  next tap (deferred while replay/settle or a
         *  pre-ready report would race execution). A
         *  pending intent consumes the report at replay
         *  instead; an awaiting-verify intent still off
         *  waits for its timed verify decision. */
        private void onFreshPowerReport(boolean on) {
            RemoteControlCore.PowerTapSequencer
                    .ReportResult r = powerTaps
                    .onFreshReport(on,
                            System.currentTimeMillis());
            if (r.action == RemoteControlCore
                            .PowerTapSequencer
                            .ReportAction.RELEASE
                    && r.release != null) {
                deferOrExecutePower(r.release);
            }
        }

        /** Satisfied/refused outstanding intent: promote
         *  the next tap, executing it now unless replay
         *  or a pre-ready state defers it. */
        private void completePowerIntent(long seq,
                boolean executed) {
            RemoteControlCore.PowerTapSequencer.Entry next =
                    powerTaps.completeOutstanding(seq,
                            executed);
            if (next != null) deferOrExecutePower(next);
        }

        private void deferOrExecutePower(
                RemoteControlCore.PowerTapSequencer.Entry e) {
            if (replaySettlePending || inDeliverIntents
                    || !ready) {
                powerReleaseDeferred = true;
                return;
            }
            NexLog.note("remote",
                    "power intent released seq=" + e.seq
                    + " targetOn=" + e.targetOn);
            schedulePowerTapExpiry();
            executePowerIntentLoop(e);
        }

        /** Execute a release deferred by replay/settle/
         *  pre-ready report, once replay has finished. */
        private void releaseDeferredPower() {
            if (!powerReleaseDeferred) return;
            powerReleaseDeferred = false;
            if (shutdown || !wantConnected) return;
            RemoteControlCore.PowerTapSequencer.Entry o =
                    powerTaps.outstanding();
            if (o == null || powerTaps.phase()
                    != RemoteControlCore.PowerTapSequencer
                            .Phase.PENDING) {
                return;
            }
            if (inputQueue.containsSeq(o.seq)) {
                // Already queued for replay; that replay
                // is its execution, do not decide twice.
                return;
            }
            NexLog.note("remote",
                    "power intent released seq=" + o.seq
                    + " targetOn=" + o.targetOn);
            schedulePowerTapExpiry();
            executePowerIntentLoop(o);
        }

        /** DB Power verify at ~900ms after WAKEUP:
         *  fresh report still differing from target =
         *  one POWER; fresh report equal was already
         *  completed by onFreshPowerReport; no fresh
         *  report = one quiet reconnect to elicit state
         *  and replay decides — never a blind toggle,
         *  never a stale long-grace retry. */
        private void schedulePowerVerify(
                final RemoteSessionChunk s,
                final long seq) {
            final long reportSeqAtWake = powerReportSeq;
            final long gen = powerGen;
            main.postDelayed(() -> {
                if (shutdown || !wantConnected
                        || gen != powerGen) {
                    return;
                }
                if (!powerTaps.isOutstanding(seq)
                        || powerTaps.phase()
                        != RemoteControlCore
                                .PowerTapSequencer
                                .Phase.AWAITING_VERIFY) {
                    return;
                }
                RemoteControlCore.PowerTapSequencer.Entry o =
                        powerTaps.outstanding();
                if (o == null) return;
                boolean fresh = powerReportSeq
                        != reportSeqAtWake;
                if (fresh && Boolean.TRUE.equals(
                        lastPowerOn)) {
                    return; // fresh report cleared it
                }
                // DC: no fresh ON evidence (still-off or
                // silent standby) escalates once to a
                // fresh reconnect; replay decides on the
                // fresh pre-ready report, unknown gets
                // KEY_POWER (powerEscalatedSeq).
                escalatePowerWake(seq);
            }, 900L);
        }

        /** DC one evidence escalation per wake intent:
         *  queue same seq + stimulus + fresh reconnect.
         *  Never flips target, never blind second toggle
         *  on the ignored session. */
        private void escalatePowerWake(long seq) {
            if (shutdown || !wantConnected
                    || powerEscalatedSeq == seq) return;
            RemoteControlCore.PowerTapSequencer.Entry o =
                    powerTaps.outstanding();
            if (o == null || o.seq != seq || !o.targetOn) {
                return;
            }
            powerEscalatedSeq = seq;
            powerTaps.markPending(seq);
            if (!requeuePowerEntry(seq, true)) return;
            RemoteStoreChunk.Tv tv = currentTv;
            if (tv != null) wakeAndReconnect(tv);
        }

        /** One quiet reconnect per intent to elicit a
         *  fresh report: close a ready (suspect/stale/
         *  verify) session and attempt once, no wake
         *  stimulus. An attempt already in flight is
         *  left to deliver; it does not consume the
         *  one reconnect. @return true when a reconnect
         *  was actually started. */
        private boolean quietReconnectForPower(long seq,
                boolean targetOn) {
            if (shutdown || !wantConnected
                    || currentTv == null) {
                return false;
            }
            if (quietReconnectSeq == seq) return false;
            if (attemptInFlight && !ready) return false;
            quietReconnectSeq = seq;
            if (ready) {
                closeSession();
                ready = false;
            }
            attempt(currentTv, false);
            return true;
        }

        /** Session died while a WAKEUP verify decision
         *  was still owed: preserve the intent and
         *  reconnect for replay instead of losing it. */
        private void rescuePowerIntentOnClose() {
            if (shutdown || !wantConnected) return;
            RemoteControlCore.PowerTapSequencer.Entry o =
                    powerTaps.outstanding();
            if (o == null || powerTaps.phase()
                    != RemoteControlCore.PowerTapSequencer
                            .Phase.AWAITING_VERIFY) {
                return;
            }
            onPowerFrameUnwritten(o.seq, o.targetOn);
        }

        /** Own-age expiry checks: queued taps on the
         *  hold TTL, a pending intent on the intent
         *  TTL. Notification seqs get the honest expiry
         *  notice; pad synthetic seqs only log. */
        private void schedulePowerTapExpiry() {
            main.postDelayed(this::expirePowerTaps,
                    POWER_HOLD_MS);
            main.postDelayed(this::expirePowerTaps,
                    POWER_INTENT_TTL_MS);
        }

        private void expirePowerTaps() {
            RemoteControlCore.PowerTapSequencer
                    .ExpireResult r = powerTaps.expire(
                    System.currentTimeMillis(),
                    POWER_HOLD_MS, POWER_INTENT_TTL_MS);
            if (r.expiredOutstandingSeq
                    != Long.MIN_VALUE) {
                inputQueue.removeSeq(
                        r.expiredOutstandingSeq);
                syncIntentMirrors();
            }
            boolean notify = false;
            for (long seq : r.expired) {
                NexLog.note("remote",
                        "power tap expired seq=" + seq
                        + " no fresh state, not sent");
                if (seq > 0L) notify = true;
            }
            if (notify) {
                RemoteNotifyChunk.onPowerTapExpired(ctx);
            }
            if (r.release != null) {
                deferOrExecutePower(r.release);
            }
        }

        @Override public boolean sendKeyExact(
                int keyCode, long seq) {
            lastInputElapsed =
                    android.os.SystemClock.elapsedRealtime();
            if (shutdown || !wantConnected
                    || keyCode <= 0) return false;
            if (keyCode == KEY_POWER) {
                return sendPowerToggleExact(seq);
            }
            RemoteSessionChunk sess = session;
            // CZ: screen-off/suspect/stale queues for
            // fresh reconnect replay; ping-fresh live
            // writes exact once now.
            if (sessionTryWrite(sess) && screenOff()) {
                final RemoteSessionChunk fs = sess;
                return wakeScreenThen(fs,
                        () -> {
                            if (!fs.sendKey(keyCode, DIR_SHORT)
                                    && !sessionTryWrite(fs)) {
                                queueKeyExactAndWake(
                                        keyCode, seq);
                            }
                        },
                        () -> queueKeyExactAndWake(
                                keyCode, seq));
            }
            if (sessionTryWrite(sess)) {
                explicitPressGate(sess);
                RemoteControlCore.Command kc =
                        core.newCommand("tv",
                                RemoteControlCore.Kind.KEY,
                                keyCode, DIR_SHORT, null,
                                0, 0, nowMs(),
                                "notification", null, seq);
                core.dispatchNow(kc, nowMs());
                if (sess.sendKey(keyCode, DIR_SHORT,
                        kc.id, receiptSink(kc, () -> {
                            if (!shutdown
                                    && wantConnected) {
                                queueKeyExactAndWake(
                                        keyCode, seq);
                            }
                        }))) {
                    return true;
                }
                if (sessionTryWrite(sess)) return false;
            }
            return queueKeyExactAndWake(keyCode, seq);
        }

        private boolean queueKeyExactAndWake(
                int keyCode, long seq) {
            RemoteStoreChunk.Tv tv = currentTv;
            if (tv == null) return false;
            boolean accepted = inputQueue.offerKeyExact(
                    keyCode, System.currentTimeMillis(),
                    POWER_INTENT_TTL_MS, seq);
            syncIntentMirrors();
            wakeAndReconnect(tv);
            return accepted;
        }

        @Override public boolean sendKey(int keyCode, int direction) {
            lastInputElapsed =
                    android.os.SystemClock.elapsedRealtime();
            if (shutdown || !wantConnected) return false;
            // Invalid input never queues: replay must not be
            // able to throw inside onReady.
            if (keyCode <= 0
                    || (direction != DIR_SHORT
                            && direction != DIR_START_LONG
                            && direction != DIR_END_LONG)) {
                return false;
            }
            RemoteSessionChunk s = session;
            if (direction == DIR_END_LONG) {
                // Release: sent live when there is a live
                // session to release on, otherwise a no-op
                // success — never queued (a queued short press
                // has nothing held to release) and never a
                // wake stimulus of its own.
                if (sessionTryWrite(s)) {
                    s.sendKey(keyCode, direction);
                }
                return true;
            }
            if (keyCode == KEY_POWER) {
                // DB: pad Power through the sequencer,
                // short or long — never a queued/direct
                // blind toggle around it.
                return sendPowerToggle();
            }
            if (sessionTryWrite(s) && screenOff()) {
                {

                    final RemoteSessionChunk fs = s;
                    return wakeScreenThen(fs,
                            () -> {
                                if (!fs.sendKey(keyCode,
                                        DIR_SHORT)
                                        && !sessionTryWrite(fs)) {
                                    queueKeyAndWake(keyCode);
                                }
                            },
                            () -> queueKeyAndWake(keyCode));
                }
            }
            if (sessionTryWrite(s)) {
                explicitPressGate(s);
                final int fk = keyCode;
                RemoteControlCore.Command kc = coreCommand(
                        direction == DIR_END_LONG
                                ? RemoteControlCore.Kind
                                        .END_LONG
                                : RemoteControlCore.Kind.KEY,
                        keyCode, direction, null, 0, 0, "pad");
                if (s.sendKey(keyCode, direction, kc.id,
                        receiptSink(kc,
                                direction == DIR_SHORT
                                        ? new Runnable() {
                            @Override public void run() {
                                if (!shutdown
                                        && wantConnected) {
                                    queueKeyAndWake(fk);
                                }
                            }
                        } : null))) return true;
                if (sessionTryWrite(s)) {
                    // Still open but the frame was refused
                    // (writer backpressure): honest false, the
                    // watchdog/retry machinery owns the wedge.
                    return false;
                }
                // Died under the press: the frame was definitely
                // not written, so queue it below instead of
                // losing it.
            }
            // Any key while down — swipe/dpad directions,
            // Back/Home/Apps, volume, mute, Enter, DEL, Power —
            // queues and wakes. START_LONG queues as SHORT: a
            // hold cannot be replayed as a hold on ready, but
            // the press itself must still land.
            return queueKeyAndWake(keyCode);
        }

        private void kickReconnect() {
            main.removeCallbacks(retry);
            main.post(new Runnable() {
                @Override public void run() {
                    if (!shutdown && wantConnected && !ready
                            && !attemptInFlight
                            && currentTv != null) {
                        attempt(currentTv, false);
                    }
                }
            });
        }

        /** Magic packet off-thread; honest "Waking…" only once
         *  a packet was actually sent. Reconnect runs either way. */
        private void wake(final RemoteStoreChunk.Tv tv) {
            wakeStimulus(tv);
            if (!ready && !attemptInFlight) {
                attempt(tv, false);
            }
        }

        /** CY stimulus only: burst/WoL/Cast in parallel,
         *  never closes/reconnects a ready session. */
        private void wakeStimulus(
                final RemoteStoreChunk.Tv tv) {
            if (probeOnly) return; // BL sleep never wakes
            long nowElapsed =
                    android.os.SystemClock.elapsedRealtime();
            if (wakeInFlight
                    && nowElapsed - wakeStartedElapsed <= 4_000L) {
                // DB stimulus owed: a target-ON Power
                // intent arriving inside the 4s
                // suppression window is owed its stimulus
                // when the window ends, generation- and
                // seq-guarded so it never fires for a
                // satisfied/abandoned intent or a newer
                // stimulus that already covered it.
                RemoteControlCore.PowerTapSequencer.Entry o =
                        powerTaps.outstanding();
                if (o != null && o.targetOn
                        && owedStimulusSeq != o.seq) {
                    owedStimulusSeq = o.seq;
                    final long seq = o.seq;
                    final long gen = powerGen;
                    final long started = wakeStartedElapsed;
                    final RemoteStoreChunk.Tv ftv = tv;
                    long delay = Math.max(50L, 4_050L
                            - (nowElapsed
                                    - wakeStartedElapsed));
                    main.postDelayed(() -> {
                        if (owedStimulusSeq == seq) {
                            owedStimulusSeq = 0L;
                        }
                        if (shutdown || !wantConnected
                                || gen != powerGen
                                || wakeStartedElapsed
                                        != started) {
                            return;
                        }
                        RemoteControlCore.PowerTapSequencer
                                .Entry cur =
                                powerTaps.outstanding();
                        if (cur == null || cur.seq != seq
                                || !cur.targetOn
                                || Boolean.TRUE.equals(
                                        lastPowerOn)) {
                            return;
                        }
                        wakeStimulus(ftv);
                    }, delay);
                }
                return;
            }
            wakeInFlight = true;
            wakeStartedElapsed = nowElapsed;
            // Never Cast-CONNECT-wake while a Cast session
            // is selecting/selected/active (7.5.2): the
            // stimulus is a second CASTV2 connection to the
            // same receiver and must not disturb the live
            // session. Any-session gate (host identity is
            // not exposed here, and the safe side is
            // skipping one stimulus). Burst/WoL/reconnect
            // below are unchanged, and with no Cast session
            // the CONNECT stimulus still fires for seamless
            // long-sleep wake. Every wake path (queued
            // input, wakeHint/grace resume) funnels through
            // this method, so the gate covers them all.
            final boolean castActive =
                    CastHostState.get().hasSession();
            main.removeCallbacks(retry);
            final long secretGen = RemoteIdentityChunk.generation();
            // Own short-lived thread (A9/A11): the magic
            // packet must not queue behind a connect attempt
            // or pairing on the single bg executor — the TV
            // may need the packet before it can answer at
            // all. wakeInFlight bounds this to one at a time.
            Thread t = new Thread(new Runnable() {
                @Override public void run() {
                    // No wake packet after toggle-off/wipe.
                    boolean sent = false;
                    if (!shutdown && secretGen
                            == RemoteIdentityChunk.generation()) {
                        // BL parallel stimulus: Cast CONNECT
                        // (sender-nexwake, no-Cast-session
                        // gate unchanged) on its own thread —
                        // a screen-off TV SYN-hangs it for
                        // seconds and it must never delay
                        // burst/WoL. Burst + magic packet fire
                        // immediately here.
                        if (!castActive
                                && !CastHostState.get()
                                        .hasSession()) {
                            Thread cast = new Thread(() -> {
                                if (!shutdown && secretGen
                                        == RemoteIdentityChunk
                                                .generation()
                                        && !CastHostState.get()
                                                .hasSession()) {
                                    RemoteWakeChunk
                                            .castConnectWake(
                                                    tv.host);
                                }
                            }, "nexplayer-tv-remote-castwake");
                            cast.setDaemon(true);
                            cast.start();
                        }
                        sent |= RemoteWakeChunk.wakeBurst(
                                tv.host, ctx);
                        if (RemoteWakeChunk.parseMac(tv.mac)
                                != null) {
                            sent |= RemoteWakeChunk.send(
                                    tv.mac, tv.host, ctx);
                        }
                    }
                    final boolean sentFinal = sent;
                    main.post(new Runnable() {
                        @Override public void run() {
                            wakeInFlight = false;
                            if (shutdown || !wantConnected || ready) return;
                            notifyState(sentFinal ? STATE_CONNECTING
                                            : STATE_DISCONNECTED,
                                    ctx.getString(sentFinal
                                            ? R.string.remote_waking
                                            : R.string.remote_wake_failed));
                            scheduleRetry();
                        }
                    });
                }
            }, "nexplayer-tv-remote-wake");
            t.setDaemon(true);
            t.start();
        }

        @Override public boolean sendText(String text) {
            return sendText(text, 0, 0);
        }

        @Override public boolean sendText(String text,
                                          int selStart,
                                          int selEnd) {
            if (shutdown || !wantConnected) return false;
            String capped = RemotePbChunk.capText(text);
            if (capped.isEmpty()) return false;
            // AF: offsets are into the OLD field and may
            // exceed the diff length; clamp to the field cap.
            int[] sel = RemotePbChunk.clampSelection(
                    RemotePbChunk.MAX_TEXT_CHARS,
                    selStart, selEnd);
            RemoteSessionChunk s = session;
            if (sessionTryWrite(s) && screenOff()) {
                final RemoteSessionChunk fs = s;
                return wakeScreenThen(fs,
                        () -> {
                            if (!fs.sendText(capped,
                                    sel[0], sel[1])
                                    && !sessionTryWrite(fs)) {
                                queueTextAndWake(capped,
                                        sel[0], sel[1]);
                            }
                        },
                        () -> queueTextAndWake(capped,
                                sel[0], sel[1]));
            }
            if (sessionTryWrite(s)) {
                explicitPressGate(s);
                final String ft = capped;
                final int fs0 = sel[0];
                final int fs1 = sel[1];
                RemoteControlCore.Command tc = coreCommand(
                        RemoteControlCore.Kind.TEXT, 0,
                        DIR_SHORT, capped, sel[0], sel[1],
                        "pad");
                if (s.sendText(capped, sel[0], sel[1], tc.id,
                        receiptSink(tc, new Runnable() {
                            @Override public void run() {
                                if (!shutdown
                                        && wantConnected) {
                                    queueTextAndWake(ft,
                                            fs0, fs1);
                                }
                            }
                        }))) return true;
                if (sessionTryWrite(s)) return false; // backpressure
            }
            // Typed while down: queue the diff edit in press
            // order (AF; contiguous appends coalesce in the
            // queue) and wake/reconnect for replay on ready.
            return queueTextAndWake(capped, sel[0], sel[1]);
        }

        @Override public boolean launchApp(String pkg) {
            // Package gate first (VAPT L8): an invalid id never
            // becomes a launch link, connected or not.
            if (!RemoteAppsChunk.isValidPackage(pkg)) return false;
            if (shutdown || !wantConnected || currentTv == null) {
                return false;
            }
            RemoteSessionChunk s = session;
            if (sessionTryWrite(s) && screenOff()) {
                final RemoteSessionChunk fs = s;
                return wakeScreenThen(fs,
                        () -> {
                            if (!fs.launchApp(RemoteAppsChunk
                                    .launchLink(pkg))
                                    && !sessionTryWrite(fs)) {
                                queueLaunchAndWake(pkg);
                            }
                        },
                        () -> queueLaunchAndWake(pkg));
            }
            if (sessionTryWrite(s)) {
                explicitPressGate(s);
                final String fp = pkg;
                RemoteControlCore.Command lc = coreCommand(
                        RemoteControlCore.Kind.LAUNCH, 0,
                        DIR_SHORT, pkg, 0, 0, "pad");
                if (s.launchApp(
                        RemoteAppsChunk.launchLink(pkg),
                        lc.id, receiptSink(lc, new Runnable() {
                            @Override public void run() {
                                if (!shutdown
                                        && wantConnected) {
                                    queueLaunchAndWake(fp);
                                }
                            }
                        }))) {
                    return true;
                }
                if (sessionTryWrite(s)) return false; // backpressure
            }
            // Launch while down / pre-ready / stale: queue in
            // press order for ready instead of writing it
            // pre-start or dropping it, and wake/reconnect.
            return queueLaunchAndWake(pkg);
        }

        @Override public void releaseAllKeys() {
            RemoteSessionChunk s = session;
            if (s != null) s.releaseAllKeys();
        }

        @Override public void shutdown() {
            shutdown = true;
            disconnect();
            discoveryForAdd = false;
            syncDiscovery();
            cancelPairing();
            // In-memory residue (VAPT L10): nothing about the
            // paired/found TVs survives toggle-off in this
            // controller, even if the page stays in the stack.
            foundByHost.clear();
            candidateTriedAt.clear();
            pendingCandidates.clear();
            currentTv = null;
            pairingHost = null;
            listener = null;
            bg.shutdownNow();
            storeBg.shutdownNow();
            pairBg.shutdownNow();
        }

        private void closeSession() {
            core.markIdle();
            RemoteSessionChunk s = session;
            session = null;
            if (s != null) {
                // BG: remember it so the next attempt waits
                // for this close instead of racing it.
                lastClosedSession = s;
                s.close();
            }
        }

        private void scheduleRetry() {
            if (shutdown || probeOnly || !wantConnected
                    || ready) return;
            long now = System.currentTimeMillis();
            inputQueue.pruneExpired(now);
            syncIntentMirrors();
            boolean inputQueued = inputQueue.size() > 0
                    || pendingPowerUntil > now
                    || powerTaps.pendingCount() > 0;
            boolean recentInput = lastInputElapsed > 0L
                    && android.os.SystemClock
                            .elapsedRealtime()
                            - lastInputElapsed < 60_000L;
            long delay;
            if (!pendingCandidates.isEmpty()
                    || inputQueued || recentInput) {
                // Candidate demonstrably awake / user
                // standing there: fast foreground ladder.
                // Identity strikes still slow it (7.5.3).
                delay = RemoteControlCore.backoffMs(0);
            } else if (Boolean.FALSE.equals(lastPowerOn)) {
                // Proven standby, nobody pressing: quiet
                // 60s+ ladder, never wake it alone.
                delay = RemoteControlCore.standbyBackoffMs(
                        consecutiveFailures);
            } else {
                // CA/CB idle armed session, TV unreachable:
                // 5/15/30/60/120/300s. Explicit input,
                // pad return or LAN return attempts at
                // once via wakeAndReconnect/connect, so
                // this ladder only bounds battery drain.
                delay = RemoteControlCore.idleBackoffMs(
                        consecutiveFailures);
            }
            scheduleRetryDelayed(delay);
        }

        private void scheduleRetryDelayed(long delayMs) {
            if (shutdown || !wantConnected || ready) return;
            main.removeCallbacks(retry);
            main.postDelayed(retry,
                    Math.max(250L, Math.min(delayMs,
                            300_000L)));
        }

        private void notifyState(final int state, final String message) {
            if (Looper.myLooper() == Looper.getMainLooper()) {
                Listener l = listener;
                if (l != null) l.onConnectionState(state, message);
            } else {
                main.post(new Runnable() {
                    @Override public void run() { notifyState(state, message); }
                });
            }
        }
    }
}
