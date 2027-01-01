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
 * ready, Power first as WAKEUP. sendKey/sendText/launchApp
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
        /** BO: notification Power toggle with no probe
         *  dead-wait. Live = real toggle now; down =
         *  queue + wake immediately and decide at ready
         *  (powerToggleKey) so a screen-off TV wakes at
         *  once and a TV the stimulus just woke is never
         *  toggled back off. */
        default boolean sendPowerToggle() {
            return sendKey(KEY_POWER, DIR_SHORT);
        }
        void disconnect();
        boolean isConnected();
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
    }

    private RemoteUiChunk() {}

    /** BO/BQ pure: queued notification-Power decision
     *  at ready. Known-off always POWER (WAKEUP ignored
     *  in standby). BQ lock-screen fix: elapsed alone
     *  misread a slow cold connect (locked phone, Wi-Fi
     *  waking, attempt restart at 1.5s) to an already-on
     *  TV as "stimulus woke it" and sent WAKEUP only —
     *  tapped twice, nothing happened. Evidence instead:
     *  TV reports ON and no attempt failed proving it
     *  was down = real toggle POWER, however slow the
     *  connect was. A failed attempt first (TV was
     *  unreachable, stimulus/retry woke it) = WAKEUP
     *  only, verified behind it, never toggled back
     *  off. Unknown report: prompt transport/ready =
     *  reachable toggle; slow = WAKEUP + verify. */
    static int powerToggleKey(Boolean powerOn,
                              long elapsedMs,
                              long transportElapsedMs,
                              boolean attemptFailed) {
        if (Boolean.FALSE.equals(powerOn)) return KEY_POWER;
        if (attemptFailed) return KEY_WAKEUP;
        if (Boolean.TRUE.equals(powerOn)) return KEY_POWER;
        if (elapsedMs <= 1_500L) return KEY_POWER;
        return transportElapsedMs > 0L
                && transportElapsedMs <= 2_500L
                ? KEY_POWER : KEY_WAKEUP;
    }

    /** BR pure: wake-verify may send KEY_POWER only on
     *  fresh evidence the TV is still off, or (explicit
     *  Power press only, after the long grace) on a
     *  still-off/unknown report. A stale OFF report alone
     *  never toggles: WAKEUP woke the TV, it did not
     *  re-report on the same session, and the old 900ms
     *  verify POWER relocked it in nanoseconds (swipe
     *  screen-off device bug). Non-Power input therefore
     *  never gets a verify toggle on stale evidence. */
    static boolean wakeVerifyShouldPower(Boolean powerOn,
            boolean freshReport, boolean includeUnknown,
            boolean powerIntent, boolean longGraceDone) {
        if (Boolean.TRUE.equals(powerOn)) return false;
        if (freshReport) {
            return Boolean.FALSE.equals(powerOn);
        }
        if (!powerIntent || !longGraceDone) return false;
        return Boolean.FALSE.equals(powerOn)
                || (includeUnknown && powerOn == null);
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
            // or a tagged probe/pairing abort must never be
            // counted as the TV rejecting us.
            if (m.contains("connection cancelled")
                    || m.contains("session closed")
                    || m.contains("pairing closed")
                    || m.contains("socket closed")
                    || m.contains("the remote was reset")
                    || m.contains("pair-probe-cancelled")) {
                return "cancelled";
            }
            if (m.contains("pair-probe-timeout")) {
                return "pair-probe-timeout";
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

    /** Pre-ready failure class that means the TV reached us
     *  and refused the identity/session, as opposed to
     *  standby-shaped timeout/refused which must keep
     *  retrying for wake. "ready-deadline" is synthetic:
     *  configure seen, remote_start withheld past the
     *  post-configure deadline. Pure, guard-tested. */
    static boolean isIdentityRejection(String cls) {
        return "certificate".equals(cls)
                || "ssl-handshake".equals(cls)
                || "ssl-protocol".equals(cls)
                || "ssl".equals(cls)
                || "eof".equals(cls)
                || "connection-reset".equals(cls)
                || "ready-deadline".equals(cls);
    }

    /** Standby-shaped failure: the TV may simply be asleep.
     *  These never strike; they DECAY one prior strike, so
     *  a rejection, a sleep, a rejection cannot accumulate
     *  into a false terminal re-pair route. Pure. */
    static boolean isStandbyDecay(String cls) {
        return "tcp-timeout".equals(cls)
                || "handshake-timeout".equals(cls)
                || "timeout".equals(cls)
                || "connect-refused".equals(cls)
                || "configure-timeout".equals(cls);
    }

    /** 3-strike terminal gate for pre-ready identity
     *  rejections (7.5.3). Pure state machine, main-thread
     *  confined by the controller; unit-tested directly.
     *  Candidate (rediscovered-address) attempts and
     *  post-ready deaths never strike and never decay —
     *  only the saved TV's own pre-ready outcome counts. */
    static final class RejectionGate {
        static final int MAX_REJECTIONS = 3;
        private int strikes;

        int strikes() { return strikes; }
        void reset() { strikes = 0; }

        /** @return true when this outcome is terminal
         *  (3rd consecutive rejection; gate self-resets so
         *  a later manual reconnect starts clean). */
        boolean note(String cls, boolean candidate,
                     boolean preReady) {
            if (candidate || !preReady) return false;
            if (isIdentityRejection(cls)) {
                strikes++;
                if (strikes >= MAX_REJECTIONS) {
                    strikes = 0;
                    return true;
                }
                return false;
            }
            if (isStandbyDecay(cls) && strikes > 0) {
                strikes--;
            }
            return false;
        }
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
        /** Pairing-close grace before the probe session
         *  (TV pairing-commit settle), and the shorter
         *  probe-close grace before identity commit/onPaired. Both
         *  cancellable waits, never bare sleeps. */
        static final long PAIR_CLOSE_GRACE_MS = 1_000L;
        static final long PROBE_CLOSE_GRACE_MS = 300L;
        /** Probe bounds: TV just paired (awake), so TCP and
         *  handshake budgets are short; ready must land
         *  within the overall cap. */
        static final int PROBE_TCP_TIMEOUT_MS = 6_000;
        static final int PROBE_HANDSHAKE_TIMEOUT_MS = 8_000;
        static final long PROBE_OVERALL_MS = 20_000L;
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
        /** Wrong pairing codes per pairing session before the
         *  session is cancelled (the local proof check must
         *  not be an unlimited guessing oracle). */
        static final int MAX_PAIR_CODE_ATTEMPTS = 5;
        private static final int MAX_PENDING_CANDIDATES = 4;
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
        // Post-pair probe (7.5.3): published before connect
        // so cancelPairing()/shutdown can abort it at once
        // (close session + count down its latch) instead of
        // stranding the pairing thread until its timeout.
        private volatile RemoteSessionChunk probeSession;
        private volatile java.util.concurrent.CountDownLatch
                probeLatch;
        private final Object pairGraceLock = new Object();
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
        // Latest queued Power / Enter / Launch expiry, mirrored
        // from inputQueue by syncIntentMirrors() after every
        // mutation (scheduleRetry's fast path reads Power).
        // Expiry timestamps; 0/null = none queued.
        private long pendingPowerUntil;
        private long pendingEnterUntil;
        private long pendingLaunchUntil;
        private boolean wakeSettleDone; // L first-swipe
        private boolean skipWakeSettle; // AI notification
        private boolean powerTogglePending; // BO
        private long powerToggleAtElapsed; // BO
        // BQ toggle evidence (see powerToggleKey):
        // transport-up time from the tap, and whether an
        // attempt failed proving the TV was down first.
        private long powerToggleTransportElapsed;
        private boolean powerToggleAttemptFailed;
        private boolean attemptTransportUp;
        private boolean wakeRestartArmed; // BV
        private boolean directConnect; // AI one-shot
        private boolean probeOnly; // BL sleep probe
        private String pendingLaunchPkg;
        private int pairCodeAttempts; // main-thread only
        private int consecutiveFailures; // main-thread only
        // Pre-ready identity-rejection strikes (7.5.3);
        // main-thread only, reset on ready / disconnect /
        // host-or-pin change / terminal.
        private final RejectionGate rejections =
                new RejectionGate();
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
            boolean want = !shutdown && !probeOnly
                    && (discoveryForAdd
                    || (wantConnected && !ready
                        && !directConnect));
            if (want) {
                if (discovery == null) {
                    discovery = new RemoteDiscoveryChunk(ctx);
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
                        && wantConnected && !ready) {
                    main.removeCallbacks(restartDiscovery);
                    main.postDelayed(restartDiscovery, 5_000L);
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

        // -- pairing --

        @Override public void beginPairing(final String name,
                                           final String host,
                                           final PairCallback cb) {
            if (shutdown) {
                // Never strand the dialog (A18): every begin
                // resolves its callback exactly once.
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
                        // Cancel-before-start (VAPT L2): if cancel
                        // or a newer pairing landed while this
                        // task sat in the queue, open nothing.
                        if (gen != pairGen.get() || shutdown) return;
                        // Pairing presents the unique per-phone
                        // identity (E): a legacy generic identity
                        // stages its replacement here, but the
                        // old identity stays active until the
                        // commit after pairing + probe, so a
                        // cancelled/failed pairing breaks no
                        // existing pairing.
                        RemoteIdentityChunk identity =
                                RemoteIdentityChunk.loadForPairing(
                                        ctx, secretGen);
                        if (gen != pairGen.get() || shutdown) return;
                        p = new RemotePairingChunk(identity, host);
                        pairing = p;
                        if (gen != pairGen.get() || shutdown) {
                            p.close();
                            return;
                        }
                        p.start(); // blocks until the TV shows its code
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
                        NexLog.note("remote",
                                "pair begin failed: "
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
            if (pairCodeAttempts >= MAX_PAIR_CODE_ATTEMPTS) {
                cancelPairing();
                main.post(new Runnable() {
                    @Override public void run() {
                        cb.onPairFailed(ctx.getString(
                                R.string.remote_pair_failed));
                    }
                });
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
                        pin = p.finish(code);
                        // Generation-checked (VAPT M1): a wipe or
                        // cancel during finish() wins over the
                        // pin write, every time.
                        if (gen != pairGen.get() || shutdown) {
                            p.close();
                            return;
                        }
                        // Verify before declaring paired
                        // (7.5.3): the pairing ack alone does
                        // not prove the TV accepts this
                        // identity on the command port (remove
                        // keeps the same cert; a duplicate-cert
                        // re-pair may ack without committing).
                        // Sync-close the pairing socket, grace
                        // for the TV commit, then ONE pinned
                        // probe session with the exact pairing
                        // identity must reach ready before
                        // identity commit/onPaired. Failure saves
                        // nothing and reports pair-failed here,
                        // instead of an endless Connecting
                        // loop on the pad.
                        p.closeSync();
                        if (!awaitPairGrace(gen,
                                PAIR_CLOSE_GRACE_MS)) {
                            return; // cancelled: save nothing
                        }
                        probePairedSession(p.identity(), host,
                                pin, gen);
                        if (gen != pairGen.get() || shutdown) {
                            return;
                        }
                        if (!awaitPairGrace(gen,
                                PROBE_CLOSE_GRACE_MS)) {
                            return;
                        }
                        // Commit identity + unique name + pin
                        // atomically, only now that pairing and
                        // the probe proved the TV accepts this
                        // identity (E migration point). Saved
                        // TVs and other pins are untouched.
                        RemoteIdentityChunk.commitPairedIdentity(
                                ctx, p.identity(), host, pin,
                                secretGen);
                        final String pinHex = RemoteIdentityChunk.toHex(pin);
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
                        // Wrong code (protocol API): nothing was
                        // sent and the socket stays open, so the
                        // user retypes the code still on the TV —
                        // up to the attempt cap, after which the
                        // pairing session is cancelled outright.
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
                        // Redacted persistent error: fixed
                        // class token only, never host/pin.
                        NexLog.note("remote",
                                "pair submit failed: "
                                        + classifyFailure(e));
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
                        p.close();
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
            // Bump first: queued/in-flight pairing work sees a
            // stale generation even if it has no socket yet.
            pairGen.incrementAndGet();
            pairCallback = null;
            pairingHost = null;
            RemotePairingChunk p = pairing;
            pairing = null;
            if (p != null) p.close();
            // Abort an in-flight probe at once (7.5.3):
            // close its session (main-safe async close
            // cancels the connect handle) and count down
            // its latch so the pairing thread wakes now,
            // sees the stale generation, and saves nothing.
            RemoteSessionChunk probe = probeSession;
            probeSession = null;
            if (probe != null) probe.close();
            java.util.concurrent.CountDownLatch latch =
                    probeLatch;
            probeLatch = null;
            if (latch != null) latch.countDown();
            synchronized (pairGraceLock) {
                pairGraceLock.notifyAll();
            }
        }

        /** Cancellable grace wait on the pairing thread:
         *  false if cancel/shutdown landed during it. */
        private boolean awaitPairGrace(int gen, long ms) {
            long deadline = System.nanoTime()
                    + TimeUnit.MILLISECONDS.toNanos(ms);
            synchronized (pairGraceLock) {
                while (gen == pairGen.get() && !shutdown) {
                    long leftMs = TimeUnit.NANOSECONDS
                            .toMillis(deadline
                                    - System.nanoTime());
                    if (leftMs <= 0) return true;
                    try {
                        pairGraceLock.wait(leftMs);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        return false;
                    }
                }
                return false;
            }
        }

        /** One pinned probe session after pairing ack
         *  (7.5.3): ready (remote_start) within bounded
         *  budgets or throw; saves nothing. Uses the exact
         *  pairing identity object. Pairing thread only;
         *  cancellable via cancelPairing() at every stage
         *  (connect handle, latch, generation checks). */
        private void probePairedSession(
                RemoteIdentityChunk identity, String host,
                byte[] pin, final int gen) throws Exception {
            final java.util.concurrent.CountDownLatch latch =
                    new java.util.concurrent.CountDownLatch(1);
            final Exception[] closedWith = new Exception[1];
            final boolean[] readySeen = new boolean[1];
            RemoteSessionChunk probe = new RemoteSessionChunk(
                    identity, host, pin,
                    new RemoteSessionChunk.Listener() {
                        @Override public void onReady() {
                            readySeen[0] = true;
                            latch.countDown();
                        }
                        @Override public void onVolume(
                                int level, int max,
                                boolean muted) {}
                        @Override public void onPower(
                                boolean on) {}
                        @Override public void onClosed(
                                Exception reason) {
                            closedWith[0] = reason;
                            latch.countDown();
                        }
                        @Override public void onKeyboard() {}
                        @Override public void onTextField(
                                String text,
                                boolean passwordLikely) {}
                    }, PROBE_TCP_TIMEOUT_MS,
                    PROBE_HANDSHAKE_TIMEOUT_MS);
            probeSession = probe;
            probeLatch = latch;
            long deadline = System.nanoTime()
                    + TimeUnit.MILLISECONDS.toNanos(
                            PROBE_OVERALL_MS);
            try {
                if (gen != pairGen.get() || shutdown) {
                    throw new java.io.IOException(
                            "pair-probe-cancelled");
                }
                probe.connect(); // blocks until TLS is up
                long leftMs = TimeUnit.NANOSECONDS.toMillis(
                        deadline - System.nanoTime());
                boolean done = leftMs > 0 && latch.await(
                        Math.min(leftMs,
                                CONFIGURED_READY_DEADLINE_MS),
                        TimeUnit.MILLISECONDS);
                if (gen != pairGen.get() || shutdown) {
                    throw new java.io.IOException(
                            "pair-probe-cancelled");
                }
                if (!done) {
                    throw new java.io.IOException(
                            "pair-probe-timeout");
                }
                if (!readySeen[0]) {
                    // Closed pre-ready: carry the cause so
                    // classifyFailure names the real class
                    // (eof / ssl-handshake / reset ...).
                    throw new java.io.IOException(
                            "pair-probe-no-ready",
                            closedWith[0]);
                }
            } finally {
                // Sync close on this background thread: the
                // TV frees the session slot before the pad
                // connect; no stale probe session lingers.
                probe.closeSync();
                if (probeSession == probe) probeSession = null;
                if (probeLatch == latch) probeLatch = null;
            }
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
                rejections.reset();
            }
            wantConnected = true;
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
            final long secretGen = RemoteIdentityChunk.generation();
            final int strikesAtStart = rejections.strikes();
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
                                        if (powerTogglePending
                                                && powerToggleTransportElapsed == 0L) {
                                            powerToggleTransportElapsed =
                                                    android.os.SystemClock
                                                            .elapsedRealtime()
                                                            - powerToggleAtElapsed;
                                        }
                                        armReadyDeadline(gen, tv,
                                                candidate, stage,
                                                false);
                                    }
                                    @Override public void onConfigured() {
                                        if (gen != connectGen
                                                || stage[3]) return;
                                        stage[1] = true;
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
                                        directConnect = false;
                                        cancelReadyDeadline();
                                        attemptInFlight = false;
                                        ready = true;
                                        consecutiveFailures = 0;
                                        rejections.reset();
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
                                        learnMacOnReady(tv, secretGen);
                                        deliverIntents(session);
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
                                            lastPowerOn = on;
                                            powerReportSeq++;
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
                                        if (!stage[2]
                                                && powerTogglePending) {
                                            powerToggleAttemptFailed = true;
                                        }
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
                                        if (noteFailureOutcome(tv,
                                                candidate, cls,
                                                !stage[2])) {
                                            return; // terminal
                                        }
                                        notifyState(STATE_DISCONNECTED, null);
                                        syncDiscovery();
                                        evaluateKnownCandidates();
                                        if (!attemptInFlight) {
                                            scheduleRetry();
                                        }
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
                                && strikesAtStart == 0) {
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
                                if (powerTogglePending) {
                                    powerToggleAttemptFailed = true;
                                }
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
                                    terminalPairAgain(tv,
                                            "pin-mismatch");
                                    return;
                                }
                                consecutiveFailures++;
                                if (noteFailureOutcome(tv,
                                        candidate,
                                        classifyFailure(e),
                                        !stage[2])) {
                                    return; // terminal
                                }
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
            rejections.reset();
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
            wantConnected = false;
            attemptInFlight = false;
            ready = false;
            rejections.reset();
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

        /** Count/decay one saved-host pre-ready outcome;
         *  true when terminal (caller must not retry).
         *  Main thread only. */
        private boolean noteFailureOutcome(
                RemoteStoreChunk.Tv tv, boolean candidate,
                String cls, boolean preReady) {
            boolean terminal = rejections.note(cls, candidate,
                    preReady);
            if (!candidate && preReady
                    && (isIdentityRejection(cls)
                            || isStandbyDecay(cls))) {
                NexLog.note("remote", "pre-ready outcome class="
                        + cls + " strikes="
                        + rejections.strikes() + "/"
                        + RejectionGate.MAX_REJECTIONS);
            }
            if (terminal) terminalPairAgain(tv, cls);
            return terminal;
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
                    if (powerTogglePending) {
                        powerToggleAttemptFailed = true;
                    }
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
                    if (noteFailureOutcome(tv, candidate, cls,
                            true)) {
                        return; // terminal
                    }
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
            powerTogglePending = false;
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


        /** Auto-learn MAC via eureka_info once ready (only
         *  when none saved) so later long-sleep WoL works
         *  with no manual entry. Sealed store write on
         *  storeBg; live record updated on main. */
        private void learnMacOnReady(
                final RemoteStoreChunk.Tv tv,
                final long secretGen) {
            if (tv == null || !tv.mac.isEmpty()) return;
            try {
                storeBg.execute(new Runnable() {
                    @Override public void run() {
                        if (shutdown || secretGen
                                != RemoteIdentityChunk
                                        .generation()) return;
                        final String mac =
                                RemoteWakeChunk.learnMac(tv.host);
                        if (mac.isEmpty() || shutdown) return;
                        if (!RemoteStoreChunk.setMac(
                                ctx, tv.host, mac)) return;
                        main.post(new Runnable() {
                            @Override public void run() {
                                if (currentTv != null
                                        && currentTv.host
                                                .equals(tv.host)
                                        && currentTv.mac.isEmpty()) {
                                    currentTv =
                                            new RemoteStoreChunk.Tv(
                                                    currentTv.name,
                                                    currentTv.host,
                                                    currentTv.pin,
                                                    mac);
                                }
                            }
                        });
                    }
                });
            } catch (RejectedExecutionException ignored) {
                // Next ready retries; manual MAC still works.
            }
        }

        /** Replay queued input on ready: WAKEUP first (H, any
         *  queued input) so everything after it lands on an awake
         *  TV, then every other entry in press order (keys,
         *  text and launches preserved as pressed; a
         *  coalesced volume run replays its count). Expired
         *  entries are dropped, never landed stale. If the
         *  session dies mid-replay, the undelivered remainder
         *  goes back to the front of the queue with its
         *  original expiries for the next ready. */
        private void deliverIntents(RemoteSessionChunk s) {
            if (s == null) return; // keep queued for next ready
            java.util.List<RemoteInputQueueChunk.Entry> entries =
                    inputQueue.drainFresh(
                            System.currentTimeMillis());
            syncIntentMirrors();
            if (entries.isEmpty()) return;
            // H: WAKEUP first for ANY queued input, not only
            // Power. A swipe/tap/keyboard press queued while
            // the TV slept must land on an awake screen exactly
            // like Power did; WAKEUP is not a toggle, so it is
            // safe when Cast/WoL already woke the TV.
            // BN: a queued Power on a TV that reports itself
            // OFF sends KEY_POWER instead — this TV ignores
            // WAKEUP in standby (first tap only connected,
            // second tap's POWER woke it), and a known-off
            // report makes the toggle safe. Verified once
            // below if it still reports off.
            boolean powerQueued = false;
            for (RemoteInputQueueChunk.Entry e : entries) {
                if (e.type == RemoteInputQueueChunk.TYPE_KEY
                        && e.keyCode == KEY_POWER) {
                    powerQueued = true; break;
                }
            }
            boolean knownOff = Boolean.FALSE.equals(lastPowerOn);
            boolean toggle = powerQueued && powerTogglePending;
            long toggleElapsed = toggle
                    ? android.os.SystemClock.elapsedRealtime()
                            - powerToggleAtElapsed : 0L;
            int wakeKey = toggle
                    ? powerToggleKey(lastPowerOn, toggleElapsed,
                            powerToggleTransportElapsed,
                            powerToggleAttemptFailed)
                    : powerQueued && knownOff
                            ? KEY_POWER : KEY_WAKEUP;
            if (toggle) {
                powerTogglePending = false;
                powerToggleTransportElapsed = 0L;
                powerToggleAttemptFailed = false;
            }
            if (!s.sendKey(wakeKey, DIR_SHORT)) {
                // WAKEUP, not POWER toggle: Cast/WoL wake may
                // already have turned the screen on, and a
                // toggle would turn it straight back off. It
                // did not even write, so nothing was delivered:
                // requeue everything, Power included.
                inputQueue.requeueFront(entries);
                syncIntentMirrors();
                return;
            }
            // BN verified wake: if the TV still reports OFF
            // shortly after, one KEY_POWER lands (the old
            // manual second tap, automated). Known-off only,
            // same live session only — never a blind toggle
            // on an unknown/on report.
            scheduleWakeVerify(s, toggle
                    && wakeKey == KEY_WAKEUP, powerQueued);
            // L first-try swipe: direction sent in the same
            // instant as WAKEUP lands before the TV UI is
            // awake and is lost (second swipe worked). Hold
            // non-Power entries one short settle, then replay
            // on the same live session.
            boolean hasNonPower = false;
            for (RemoteInputQueueChunk.Entry e : entries) {
                if (!(e.type == RemoteInputQueueChunk.TYPE_KEY
                        && e.keyCode == KEY_POWER)) {
                    hasNonPower = true; break;
                }
            }
            if (hasNonPower && skipWakeSettle) {
                // AI: notification Play/Mute replay lands
                // now, no 700ms settle.
                skipWakeSettle = false;
                wakeSettleDone = true;
            }
            if (hasNonPower && !wakeSettleDone) {
                wakeSettleDone = true;
                java.util.List<RemoteInputQueueChunk.Entry> held =
                        new java.util.ArrayList<>();
                for (RemoteInputQueueChunk.Entry e : entries) {
                    if (!(e.type
                            == RemoteInputQueueChunk.TYPE_KEY
                            && e.keyCode == KEY_POWER)) {
                        held.add(e);
                    }
                }
                inputQueue.requeueFront(held);
                syncIntentMirrors();
                final RemoteSessionChunk fs = s;
                main.postDelayed(() -> {
                    if (!shutdown && wantConnected && ready
                            && session == fs) {
                        deliverIntents(fs);
                    }
                }, 700L);
                return;
            }
            for (int i = 0; i < entries.size(); i++) {
                RemoteInputQueueChunk.Entry e = entries.get(i);
                if (e.type == RemoteInputQueueChunk.TYPE_KEY
                        && e.keyCode == KEY_POWER) {
                    continue; // already delivered as WAKEUP
                }
                boolean delivered = true;
                int unsentKeys = 0;
                if (e.type == RemoteInputQueueChunk.TYPE_KEY) {
                    for (int n = 0; n < e.count; n++) {
                        if (!s.sendKey(e.keyCode, DIR_SHORT)) {
                            delivered = false;
                            unsentKeys = e.count - n;
                            break;
                        }
                    }
                } else if (e.type
                        == RemoteInputQueueChunk.TYPE_TEXT) {
                    delivered = s.sendText(e.payload,
                                e.selStart, e.selEnd);
                } else {
                    delivered = s.launchApp(
                            RemoteAppsChunk.launchLink(e.payload));
                }
                if (!delivered) {
                    java.util.List<RemoteInputQueueChunk.Entry>
                            remaining =
                            new java.util.ArrayList<>();
                    remaining.add(e.type
                            == RemoteInputQueueChunk.TYPE_KEY
                            ? RemoteInputQueueChunk.Entry.key(
                                    e.keyCode, unsentKeys,
                                    e.expiresAt)
                            : e);
                    for (int j = i + 1; j < entries.size(); j++) {
                        RemoteInputQueueChunk.Entry r =
                                entries.get(j);
                        if (r.type
                                == RemoteInputQueueChunk.TYPE_KEY
                                && r.keyCode == KEY_POWER) {
                            continue; // WAKEUP already landed
                        }
                        remaining.add(r);
                    }
                    inputQueue.requeueFront(remaining);
                    syncIntentMirrors();
                    return;
                }
            }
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
            rejections.reset();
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
            return sessionLive(s)
                    && s.sendKey(keyCode, DIR_SHORT);
        }

        /** Live = ready on an open, non-stale session: the
         *  only state where input is written immediately.
         *  Pre-ready input is never written pre-start (a
         *  standby TV may silently ignore it); disconnected /
         *  connecting / pre-ready / stale input queues for
         *  replay on ready instead. */
        private boolean sessionLive(RemoteSessionChunk s) {
            return ready && s != null && s.isOpen() && !s.isStale();
        }

        /** BN: TV itself reported screen off on this session. */
        private boolean screenOff() {
            return Boolean.FALSE.equals(lastPowerOn);
        }

        /** BR verified wake: KEY_POWER only on fresh
         *  still-off evidence (a power report arriving
         *  AFTER the wake key), checked at 900ms. Explicit
         *  Power presses additionally get one long-grace
         *  (2s total) retry on a still-off/unknown report —
         *  long enough for a woken TV to re-report ON, so
         *  the retry cannot relock it on the stale report
         *  (the swipe unlock->relock device bug: WAKEUP
         *  woke it, no fresh report in 900ms, verify
         *  POWER toggled it straight back off). Non-Power
         *  input never toggles on stale evidence. */
        private void scheduleWakeVerify(
                final RemoteSessionChunk s) {
            scheduleWakeVerify(s, false, false);
        }

        private void scheduleWakeVerify(
                final RemoteSessionChunk s,
                final boolean includeUnknown,
                final boolean powerIntent) {
            final long seqAtWake = powerReportSeq;
            main.postDelayed(() -> {
                if (shutdown || !wantConnected || !ready
                        || session != s || !sessionLive(s)) {
                    return;
                }
                if (wakeVerifyShouldPower(lastPowerOn,
                        powerReportSeq != seqAtWake,
                        includeUnknown, powerIntent,
                        false)) {
                    s.sendKey(KEY_POWER, DIR_SHORT);
                    return;
                }
                if (!powerIntent
                        || Boolean.TRUE.equals(lastPowerOn)) {
                    return;
                }
                // Long grace: give a just-woken TV time to
                // re-report ON before any retry toggle.
                main.postDelayed(() -> {
                    if (!shutdown && wantConnected && ready
                            && session == s
                            && sessionLive(s)
                            && wakeVerifyShouldPower(
                                    lastPowerOn,
                                    powerReportSeq
                                            != seqAtWake,
                                    includeUnknown, true,
                                    true)) {
                        s.sendKey(KEY_POWER, DIR_SHORT);
                    }
                }, 1_100L);
            }, 900L);
        }

        /** BN live press on a known screen-off TV: WAKEUP
         *  first, the real press after the wake settle (or
         *  queued if the session died meanwhile), verified
         *  wake behind it. Returns false only if WAKEUP was
         *  refused on a still-live session. */
        private boolean wakeScreenThen(
                final RemoteSessionChunk s,
                final Runnable press,
                final Runnable queueFallback) {
            if (!s.sendKey(KEY_WAKEUP, DIR_SHORT)) {
                if (sessionLive(s)) return false;
                queueFallback.run();
                return true;
            }
            scheduleWakeVerify(s);
            main.postDelayed(() -> {
                if (shutdown || !wantConnected) return;
                if (session == s && sessionLive(s)) {
                    press.run();
                } else {
                    queueFallback.run();
                }
            }, 700L);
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
                    && (!s.isOpen() || s.isStale())) {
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
                if (powerTogglePending) {
                    powerToggleAttemptFailed = true;
                }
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
            // against the now-waking TV — same guard
            // sendPowerToggle already had, now for every
            // explicit input. Transport-up attempts are
            // never restarted.
            if (!wakeRestartArmed) {
                wakeRestartArmed = true;
                main.postDelayed(() -> {
                    wakeRestartArmed = false;
                    if (!shutdown && wantConnected && !ready
                            && attemptInFlight
                            && !attemptTransportUp
                            && currentTv != null) {
                        if (powerTogglePending) {
                            powerToggleAttemptFailed = true;
                        }
                        attempt(currentTv, false);
                    }
                }, 1_500L);
            }
        }

        @Override public void wakeHint() {
            if (shutdown || !wantConnected) return;
            if (ready) {
                // BN: Apps/keyboard open on a known screen-off
                // TV wakes the screen now, not on first pick.
                RemoteSessionChunk s = session;
                if (sessionLive(s) && screenOff()
                        && s.sendKey(KEY_WAKEUP, DIR_SHORT)) {
                    scheduleWakeVerify(s);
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

        /** BO: see Controller.sendPowerToggle. No 2.5s
         *  probe hold: queue + wake in the tap's own
         *  turn, stuck-attempt restart at 1.5s (a
         *  screen-off SYN hang must not eat the tap). */
        @Override public boolean sendPowerToggle() {
            if (shutdown || !wantConnected) return false;
            RemoteSessionChunk s = session;
            // BQ: a retained session silent since before
            // the lock (no inbound frame for 30s+, ping
            // negotiated or not) may be half-open — a
            // Power frame into it vanishes and every tap
            // does nothing. Reconnect and toggle on the
            // fresh session instead.
            if (sessionLive(s) && !s.silentBeyond(30_000L)) {
                return sendKey(KEY_POWER, DIR_SHORT);
            }
            if (ready && s != null) {
                closeSession();
                ready = false;
            }
            if (!powerTogglePending) {
                powerToggleAtElapsed =
                        android.os.SystemClock
                                .elapsedRealtime();
                powerToggleTransportElapsed = 0L;
                powerToggleAttemptFailed = false;
            }
            powerTogglePending = true;
            boolean ok = queueKeyAndWake(KEY_POWER);
            if (!ok) powerTogglePending = false;
            main.postDelayed(() -> {
                if (!shutdown && wantConnected && !ready
                        && powerTogglePending
                        && attemptInFlight
                        && !attemptTransportUp
                        && currentTv != null) {
                    // No transport progress in 1.5s: TV
                    // was down (evidence), restart against
                    // the now-waking TV.
                    powerToggleAttemptFailed = true;
                    attempt(currentTv, false);
                }
            }, 1_500L);
            return ok;
        }

        @Override public boolean sendKey(int keyCode, int direction) {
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
                if (sessionLive(s)) {
                    s.sendKey(keyCode, direction);
                } else {
                    dropStaleReadySession();
                }
                return true;
            }
            if (sessionLive(s) && screenOff()) {
                // BN: connected but screen off. Power toggles
                // on directly (known-off report, verified
                // retry behind it); any other button wakes
                // first, then lands — no double tap.
                if (keyCode == KEY_POWER) {
                    if (s.sendKey(KEY_POWER, DIR_SHORT)) {
                        scheduleWakeVerify(s, false, true);
                        return true;
                    }
                    if (sessionLive(s)) return false;
                } else {
                    final RemoteSessionChunk fs = s;
                    return wakeScreenThen(fs,
                            () -> {
                                if (!fs.sendKey(keyCode,
                                        DIR_SHORT)
                                        && !sessionLive(fs)) {
                                    queueKeyAndWake(keyCode);
                                }
                            },
                            () -> queueKeyAndWake(keyCode));
                }
            }
            if (sessionLive(s)) {
                if (s.sendKey(keyCode, direction)) return true;
                if (sessionLive(s)) {
                    // Still live but the frame was refused
                    // (writer backpressure): honest false, the
                    // watchdog/retry machinery owns the wedge.
                    return false;
                }
                // Died under the press: the frame was definitely
                // not written, so queue it below instead of
                // losing it.
            }
            dropStaleReadySession();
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
            if (probeOnly) return; // BL sleep never wakes
            long nowElapsed =
                    android.os.SystemClock.elapsedRealtime();
            if (wakeInFlight
                    && nowElapsed - wakeStartedElapsed <= 4_000L) {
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
            if (!attemptInFlight) attempt(tv, false);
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
            if (sessionLive(s) && screenOff()) {
                final RemoteSessionChunk fs = s;
                return wakeScreenThen(fs,
                        () -> {
                            if (!fs.sendText(capped,
                                    sel[0], sel[1])
                                    && !sessionLive(fs)) {
                                queueTextAndWake(capped,
                                        sel[0], sel[1]);
                            }
                        },
                        () -> queueTextAndWake(capped,
                                sel[0], sel[1]));
            }
            if (sessionLive(s)) {
                if (s.sendText(capped, sel[0], sel[1])) return true;
                if (sessionLive(s)) return false; // backpressure
            }
            dropStaleReadySession();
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
            if (sessionLive(s) && screenOff()) {
                final RemoteSessionChunk fs = s;
                return wakeScreenThen(fs,
                        () -> {
                            if (!fs.launchApp(RemoteAppsChunk
                                    .launchLink(pkg))
                                    && !sessionLive(fs)) {
                                queueLaunchAndWake(pkg);
                            }
                        },
                        () -> queueLaunchAndWake(pkg));
            }
            if (sessionLive(s)) {
                if (s.launchApp(RemoteAppsChunk.launchLink(pkg))) {
                    return true;
                }
                if (sessionLive(s)) return false; // backpressure
            }
            dropStaleReadySession();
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
            // A rediscovered candidate goes sooner than the
            // saved-host retry: the TV is demonstrably awake.
            // Any queued press retries sooner: the user is
            // standing there waiting for the TV to wake —
            // unless the TV is rejecting our identity, when
            // the 500ms floor returns to RETRY_MS so queued
            // input cannot hammer a refusing TV (7.5.3).
            long now = System.currentTimeMillis();
            inputQueue.pruneExpired(now);
            syncIntentMirrors();
            boolean inputQueued = inputQueue.size() > 0;
            // BL: after a failed attempt the TCP budget
            // itself was the wait; a further 3s gap only
            // made screen-off reconnect feel dead. 500ms
            // between attempts (strikes still slow it).
            scheduleRetryDelayed(!pendingCandidates.isEmpty()
                    || ((inputQueued
                            || consecutiveFailures >= 1)
                            && rejections.strikes() == 0)
                    ? 500L : RETRY_MS);
        }

        private void scheduleRetryDelayed(long delayMs) {
            if (shutdown || !wantConnected || ready) return;
            main.removeCallbacks(retry);
            main.postDelayed(retry,
                    Math.max(500L, Math.min(delayMs,
                            RETRY_MS)));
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
