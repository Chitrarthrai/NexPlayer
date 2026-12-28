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
 * to work while disconnected — sendKey returns false and the
 * page shows its not-connected state (a press while down also
 * kicks a reconnect, the press itself is dropped, matching the
 * source remote).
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
    static final int KEY_DEL = RemoteSessionChunk.KEY_DEL;
    static final int KEY_ENTER = RemoteSessionChunk.KEY_ENTER;
    static final int KEY_MUTE = RemoteSessionChunk.KEY_VOLUME_MUTE;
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
        /** Saved TV proven at a new address (pin matched); the
         *  store already holds the new host. */
        default void onTvAddressChanged(RemoteStoreChunk.Tv tv) {}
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
        void disconnect();
        boolean isConnected();
        /** @return false if not connected (press dropped). */
        boolean sendKey(int keyCode, int direction);
        boolean sendText(String text);
        /** Launch an app on the TV by package (app-link). */
        boolean launchApp(String pkg);
        /** END_LONG for every held key (stuck-key guard). */
        void releaseAllKeys();
        /** Disconnect + stop discovery + cancel pairing. Final. */
        void shutdown();
    }

    private RemoteUiChunk() {}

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
        private static final String CLIENT_NAME = "NexPlayer";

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

        /** @return false if the bounded queue refused the task. */
        private boolean executeBg(Runnable r) {
            try {
                bg.execute(r);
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
        private volatile RemoteStoreChunk.Tv currentTv;
        private volatile boolean wantConnected;
        private volatile boolean ready;
        private int connectGen; // main-thread only
        private boolean attemptInFlight; // main-thread only
        private boolean discoveryForAdd; // main-thread only
        private boolean wakeInFlight; // main-thread only
        private RemoteStoreChunk.Tv pendingCandidate; // main only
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
            boolean want = !shutdown && (discoveryForAdd
                    || (wantConnected && !ready));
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
                if (!discoveryForAdd) return;
                Listener l = listener;
                if (l != null) l.onDiscoveryFailed(
                        ctx.getString(R.string.remote_discovery_unavailable));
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
            if (!nameMatches) return;
            Long tried = candidateTriedAt.get(host);
            if (tried != null
                    && System.currentTimeMillis() - tried < 60_000L) {
                return;
            }
            pendingCandidate = new RemoteStoreChunk.Tv(currentTv.name,
                    host, currentTv.pin, currentTv.mac);
            if (!attemptInFlight) {
                main.removeCallbacks(retry);
                attempt(takePendingCandidate(), true);
            }
            // Else the retry after this attempt fails takes it.
        }

        private RemoteStoreChunk.Tv takePendingCandidate() {
            RemoteStoreChunk.Tv c = pendingCandidate;
            pendingCandidate = null;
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
            if (shutdown) return;
            cancelPairing();
            final int gen = pairGen.incrementAndGet();
            final long secretGen = RemoteIdentityChunk.generation();
            pairSecretGen = secretGen;
            pairCallback = cb;
            pairingHost = host;
            boolean queued = executeBg(new Runnable() {
                @Override public void run() {
                    RemotePairingChunk p = null;
                    try {
                        // Cancel-before-start (VAPT L2): if cancel
                        // or a newer pairing landed while this
                        // task sat in the queue, open nothing.
                        if (gen != pairGen.get() || shutdown) return;
                        RemoteIdentityChunk identity =
                                RemoteIdentityChunk.loadOrCreate(
                                        ctx, CLIENT_NAME, secretGen);
                        if (gen != pairGen.get() || shutdown) return;
                        p = new RemotePairingChunk(identity, host, CLIENT_NAME);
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
                        main.post(new Runnable() {
                            @Override public void run() {
                                if (gen == pairGen.get()
                                        && pairCallback == cb) {
                                    pairCallback = null;
                                    pairing = null;
                                    cb.onPairFailed(ctx.getString(
                                            R.string.remote_pair_failed));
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
            if (p == null || cb == null) return;
            final String host = pairingHost;
            final int gen = pairGen.get();
            final long secretGen = pairSecretGen;
            boolean queued = executeBg(new Runnable() {
                @Override public void run() {
                    try {
                        if (gen != pairGen.get() || shutdown) {
                            p.close();
                            return;
                        }
                        byte[] pin = p.finish(code);
                        // Generation-checked (VAPT M1): a wipe or
                        // cancel during finish() wins over the
                        // pin write, every time.
                        if (gen != pairGen.get() || shutdown) {
                            p.close();
                            return;
                        }
                        RemoteIdentityChunk.savePin(
                                ctx, host, pin, secretGen);
                        final String pinHex = RemoteIdentityChunk.toHex(pin);
                        java.util.Arrays.fill(pin, (byte) 0);
                        p.close();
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
                        // user retypes the code still on the TV.
                        main.post(new Runnable() {
                            @Override public void run() {
                                if (gen == pairGen.get()
                                        && pairCallback == cb) {
                                    cb.onCodeRejected(ctx.getString(
                                            R.string.remote_pair_failed));
                                }
                            }
                        });
                    } catch (Exception e) {
                        main.post(new Runnable() {
                            @Override public void run() {
                                if (gen == pairGen.get()
                                        && pairCallback == cb) {
                                    pairCallback = null;
                                    pairing = null;
                                    cb.onPairFailed(ctx.getString(
                                            R.string.remote_pair_failed));
                                }
                            }
                        });
                        p.close();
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
        }

        // -- session --

        @Override public void connect(RemoteStoreChunk.Tv tv) {
            if (shutdown || tv == null) return;
            wantConnected = true;
            currentTv = tv;
            pendingCandidate = null;
            attempt(tv, false);
        }

        /**
         * One connection attempt to {@code tv}. A candidate
         * attempt (rediscovered address) does not replace the
         * saved TV until it reaches ready — the pinned TLS
         * handshake is the proof it is the same TV.
         */
        private void attempt(final RemoteStoreChunk.Tv tv,
                             final boolean candidate) {
            if (shutdown || tv == null) return;
            main.removeCallbacks(retry);
            closeSession();
            ready = false;
            attemptInFlight = true;
            final int gen = ++connectGen;
            final long secretGen = RemoteIdentityChunk.generation();
            notifyState(STATE_CONNECTING, null);
            syncDiscovery();
            boolean queued = executeBg(new Runnable() {
                @Override public void run() {
                    try {
                        if (gen != connectGen || shutdown) return;
                        RemoteIdentityChunk identity =
                                RemoteIdentityChunk.loadOrCreate(
                                        ctx, CLIENT_NAME, secretGen);
                        byte[] pin = RemoteIdentityChunk.pinFor(ctx, tv.host);
                        if (pin == null) {
                            // Candidate address has no per-host pin
                            // yet: the saved record's pin is the one
                            // the handshake must match.
                            pin = RemoteIdentityChunk.fromHex(tv.pin);
                            if (pin == null || pin.length != 32) pin = null;
                        }
                        if (pin == null) {
                            // Paired record without a usable pin:
                            // honest dead end, no retry loop.
                            main.post(new Runnable() {
                                @Override public void run() {
                                    if (gen != connectGen) return;
                                    attemptInFlight = false;
                                    wantConnected = false;
                                    syncDiscovery();
                                    notifyState(STATE_DISCONNECTED, ctx.getString(
                                            R.string.remote_pair_again));
                                }
                            });
                            return;
                        }
                        final RemoteSessionChunk s = new RemoteSessionChunk(
                                identity, tv.host, pin,
                                new RemoteSessionChunk.Listener() {
                                    @Override public void onReady() {
                                        if (gen != connectGen) return;
                                        attemptInFlight = false;
                                        ready = true;
                                        if (candidate && currentTv != null
                                                && !tv.host.equals(
                                                        currentTv.host)) {
                                            promoteCandidate(tv);
                                        }
                                        syncDiscovery();
                                        notifyState(STATE_CONNECTED, null);
                                    }
                                    @Override public void onVolume(
                                            int level, int max, boolean muted) {
                                        Listener l = listener;
                                        if (l != null && gen == connectGen) {
                                            l.onVolume(level, max, muted);
                                        }
                                    }
                                    @Override public void onPower(boolean on) {
                                        Listener l = listener;
                                        if (l != null && gen == connectGen) {
                                            l.onPower(on);
                                        }
                                    }
                                    @Override public void onClosed(Exception reason) {
                                        if (gen != connectGen) return;
                                        attemptInFlight = false;
                                        ready = false;
                                        session = null;
                                        notifyState(STATE_DISCONNECTED, null);
                                        scheduleRetry();
                                        syncDiscovery();
                                    }
                                    @Override public void onKeyboard() {
                                        Listener l = listener;
                                        if (l != null && gen == connectGen) {
                                            l.onKeyboardRequested();
                                        }
                                    }
                                    @Override public void onTextField(
                                            String text,
                                            boolean passwordLikely) {
                                        Listener l = listener;
                                        if (l != null && gen == connectGen) {
                                            l.onImeText(
                                                    RemotePbChunk.capText(text),
                                                    passwordLikely);
                                        }
                                    }
                                });
                        if (gen != connectGen || shutdown) {
                            s.close();
                            return;
                        }
                        session = s;
                        s.connect(); // blocks until TLS is up
                    } catch (final Exception e) {
                        main.post(new Runnable() {
                            @Override public void run() {
                                if (gen != connectGen) return;
                                attemptInFlight = false;
                                ready = false;
                                session = null;
                                if (!candidate && isPinMismatch(e)) {
                                    // The TV at the saved address is
                                    // not the paired TV (cert changed
                                    // or address taken over): retrying
                                    // forever helps nobody (VAPT L9).
                                    // Stop and ask for re-pairing. A
                                    // candidate mismatch only means
                                    // "not our TV" and falls through
                                    // to the normal saved-host retry.
                                    wantConnected = false;
                                    pendingCandidate = null;
                                    notifyState(STATE_DISCONNECTED,
                                            ctx.getString(R.string
                                                    .remote_pair_again));
                                    syncDiscovery();
                                    return;
                                }
                                notifyState(STATE_DISCONNECTED, null);
                                scheduleRetry();
                                syncDiscovery();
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
                notifyState(STATE_DISCONNECTED, null);
                scheduleRetry();
                syncDiscovery();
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
         * Main thread; the sealed store write is the same small
         * commit pairing already does here.
         */
        private void promoteCandidate(RemoteStoreChunk.Tv tv) {
            RemoteStoreChunk.Tv old = currentTv;
            if (shutdown || old == null) return;
            // Promotion safety (VAPT L12): the candidate must
            // carry the saved TV's exact pin (the handshake just
            // proved it), and the old record is removed ONLY
            // after the new record is safely stored. If the save
            // fails, the old record stays for the next launch
            // and rediscovery can promote again; the live
            // session keeps working either way.
            if (!old.pin.equals(tv.pin)) return;
            long secretGen = RemoteIdentityChunk.generation();
            try {
                byte[] pin = RemoteIdentityChunk.fromHex(tv.pin);
                if (pin != null && pin.length == 32) {
                    RemoteIdentityChunk.savePin(
                            ctx, tv.host, pin, secretGen);
                    java.util.Arrays.fill(pin, (byte) 0);
                }
            } catch (Exception ignored) {
                // Record pin still gates every connect (attempt
                // falls back to it); a failed pin copy is not
                // a reason to drop a proven session.
            }
            boolean saved = RemoteStoreChunk.save(ctx, tv, secretGen);
            currentTv = tv;
            if (saved && !old.host.equals(tv.host)) {
                RemoteStoreChunk.remove(ctx, old.host);
            }
            Listener l = listener;
            if (l != null) l.onTvAddressChanged(tv);
        }

        @Override public void disconnect() {
            wantConnected = false;
            main.removeCallbacks(retry);
            connectGen++;
            attemptInFlight = false;
            pendingCandidate = null;
            ready = false;
            closeSession();
            syncDiscovery();
            notifyState(STATE_DISCONNECTED, null);
        }

        @Override public boolean isConnected() {
            RemoteSessionChunk s = session;
            return ready && s != null && s.isOpen() && !s.isStale();
        }

        @Override public boolean sendKey(int keyCode, int direction) {
            RemoteSessionChunk s = session;
            if (s != null && s.isOpen() && !s.isStale()) {
                return s.sendKey(keyCode, direction);
            }
            if (s != null && s.isStale()) {
                // Half-open: TV vanished into standby without
                // closing. Drop the dead session so the press
                // below reconnects/wakes instead of queueing
                // into the void.
                closeSession();
                ready = false;
            }
            if (!shutdown && wantConnected && currentTv != null) {
                if (keyCode == KEY_POWER
                        && RemoteWakeChunk.parseMac(currentTv.mac) != null) {
                    // Power while down + saved MAC: Wake-on-LAN,
                    // then the reconnect loop picks the TV up.
                    wake(currentTv);
                    return true;
                }
                // Press while down: kick a reconnect, drop the press.
                main.removeCallbacks(retry);
                main.post(new Runnable() {
                    @Override public void run() {
                        if (wantConnected && !ready && !attemptInFlight) {
                            attempt(currentTv, false);
                        }
                    }
                });
            }
            return false;
        }

        /** Magic packet off-thread; honest "Waking…" only once
         *  a packet was actually sent. Reconnect runs either way. */
        private void wake(final RemoteStoreChunk.Tv tv) {
            if (wakeInFlight) return;
            wakeInFlight = true;
            main.removeCallbacks(retry);
            if (!attemptInFlight) attempt(tv, false);
            final long secretGen = RemoteIdentityChunk.generation();
            boolean queued = executeBg(new Runnable() {
                @Override public void run() {
                    // No wake packet after toggle-off/wipe.
                    final boolean sent = !shutdown
                            && secretGen
                                    == RemoteIdentityChunk.generation()
                            && RemoteWakeChunk.send(tv.mac, tv.host);
                    main.post(new Runnable() {
                        @Override public void run() {
                            wakeInFlight = false;
                            if (shutdown || !wantConnected || ready) return;
                            notifyState(sent ? STATE_CONNECTING
                                            : STATE_DISCONNECTED,
                                    ctx.getString(sent
                                            ? R.string.remote_waking
                                            : R.string.remote_wake_failed));
                            scheduleRetry();
                        }
                    });
                }
            });
            if (!queued) wakeInFlight = false;
        }

        @Override public boolean sendText(String text) {
            RemoteSessionChunk s = session;
            return s != null && s.isOpen() && !s.isStale()
                    && s.sendText(RemotePbChunk.capText(text));
        }

        @Override public boolean launchApp(String pkg) {
            // Package gate first (VAPT L8): an invalid id never
            // becomes a launch link, connected or not.
            if (!RemoteAppsChunk.isValidPackage(pkg)) return false;
            RemoteSessionChunk s = session;
            if (s != null && s.isOpen() && !s.isStale()) {
                return s.launchApp(RemoteAppsChunk.launchLink(pkg));
            }
            // Same honesty as a key press while down: kick a
            // reconnect, drop the launch, report false so the
            // status line can say not connected. No ack ever
            // comes back over Remote v2 for a launch, so the
            // panel auto-returns without waiting.
            if (!shutdown && wantConnected && currentTv != null) {
                main.removeCallbacks(retry);
                main.post(new Runnable() {
                    @Override public void run() {
                        if (wantConnected && !ready && !attemptInFlight) {
                            attempt(currentTv, false);
                        }
                    }
                });
            }
            return false;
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
            pendingCandidate = null;
            currentTv = null;
            pairingHost = null;
            listener = null;
            bg.shutdownNow();
        }

        private void closeSession() {
            RemoteSessionChunk s = session;
            session = null;
            if (s != null) s.close();
        }

        private void scheduleRetry() {
            if (shutdown || !wantConnected || ready) return;
            main.removeCallbacks(retry);
            // A rediscovered candidate goes sooner than the
            // saved-host retry: the TV is demonstrably awake.
            main.postDelayed(retry, pendingCandidate != null
                    ? 500L : RETRY_MS);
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
