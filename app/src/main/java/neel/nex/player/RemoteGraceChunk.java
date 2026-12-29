package neel.nex.player;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;

import androidx.core.content.ContextCompat;

/**
 * TV Remote grace session: keeps ONE pad session (controller +
 * paired TV) alive briefly after RemoteActivity leaves the
 * screen, so returning is instant instead of a fresh TLS
 * connect. RemoteSessionService (connectedDevice foreground
 * service) is what keeps the process alive; this chunk is the
 * single holder/policy both the activity and the service use.
 *
 * Lifecycle:
 *  - Pad opens (activity foreground): onPadOpened() retains the
 *    controller + TV and starts the FGS. Starting here, not in
 *    onStop, is deliberate: on Android 12+ an FGS start from
 *    onStop can throw ForegroundServiceStartNotAllowedException
 *    because the app is already counted background, while the
 *    pad-open start is unambiguously foreground. The service
 *    therefore also runs (low-importance notification) while
 *    the pad is on screen — that is the connected-device
 *    session it describes.
 *  - Activity stops with the pad open: armGrace() sets a
 *    12-minute deadline and the activity does NOT disconnect.
 *    The controller keeps its socket, its 3 s retry and its
 *    mDNS rediscovery for that window only.
 *  - Activity returns / is recreated / notification tapped:
 *    adopt() hands the same controller back (deadline
 *    cancelled); if it is still connecting/connected the
 *    activity must not call connect() again — Impl.connect()
 *    always tears the session down first.
 *  - Deadline passes, toggle turns off, the TV is unpaired, or
 *    the pad is closed: teardown/end disconnects (and, for
 *    expiry/invalid, shutdowns) the controller, unregisters
 *    the network callback and stops the service. Nothing
 *    network-facing outlives the window.
 *
 * Toggle-off: BottomNav calls RemoteUiChunk.shutdownActive()
 * then wipes the store, then flips the pref. This chunk never
 * edits that path; instead the retained controller stays
 * registered as active (even if the activity was destroyed),
 * and the service watches the pref + revalidates on a tick
 * (toggle on, controller not shut down, TV still paired), so
 * toggle-off stops the service promptly without new hooks in
 * BottomNav/Settings.
 *
 * Boot: RemoteBootReceiver only records a persisted
 * "prepared" flag. No TV wake, no FGS from boot — after a
 * reboot there is no live socket to protect, and a
 * notification for a session the user never opened would be
 * wrong. The flag is consumed on the next RemoteActivity
 * create; real preparation (network callback) happens then.
 *
 * Threading: holder state is main-thread only except the
 * network callback, which posts to main before touching it.
 * The TV host is never put in intents, notifications or logs;
 * only tv.label() (never the address) reaches the service.
 */
final class RemoteGraceChunk {

    /** Grace window after the pad page leaves the screen. */
    static final long GRACE_MS = 12L * 60L * 1000L;

    private static final String PREFS = "remote_grace";
    private static final String KEY_PREPARED = "prepared";
    private static final String KEY_PREPARED_AT = "prepared_at";

    /** What adopt() hands a (re)created RemoteActivity. */
    static final class Resume {
        /** Retained live controller, or null if it expired /
         *  was shut down but the TV may still be resumed with
         *  a fresh controller. */
        final RemoteUiChunk.Controller controller;
        final RemoteStoreChunk.Tv tv;

        Resume(RemoteUiChunk.Controller controller,
               RemoteStoreChunk.Tv tv) {
            this.controller = controller;
            this.tv = tv;
        }
    }

    private static RemoteUiChunk.Controller controller;
    private static RemoteStoreChunk.Tv tv;
    /** Activity instance that currently owns the pad, or null
     *  while retained with no live activity. Guards a stale
     *  instance's onStop/onDestroy from arming grace or
     *  nulling the listener of the instance that replaced it. */
    private static Object owner;
    /** elapsedRealtime deadline; 0 = pad foreground, no expiry. */
    private static long deadlineElapsed;
    private static boolean serviceRunning;
    private static int serviceGen;

    private static ConnectivityManager.NetworkCallback netCallback;
    private static final Handler main =
            new Handler(Looper.getMainLooper());

    private RemoteGraceChunk() {}

    // ---- pad open / close --------------------------------------

    /**
     * Pad opened for {@code forTv} (activity foreground).
     * Retains the session and starts the FGS + network
     * callback. Idempotent for the same controller/TV (return
     * from grace, rotation): the service just refreshes its
     * notification. If the FGS cannot start, the session still
     * works in the foreground and armGrace() will refuse, so
     * onStop falls back to the old disconnect behaviour.
     */
    static void onPadOpened(Context ctx, Object activity,
                            RemoteUiChunk.Controller c,
                            RemoteStoreChunk.Tv forTv) {
        if (c == null || forTv == null) return;
        controller = c;
        tv = forTv;
        owner = activity;
        deadlineElapsed = 0L;
        ensureNetworkCallback(ctx);
        startService(ctx);
    }

    /** Pad closed by the user (Back/X/Disconnect/re-pair):
     *  grace ends now. The controller itself stays alive for
     *  the list page (discovery/pairing); the caller has
     *  already disconnected it. */
    static void onPadClosed(Context ctx) {
        clearHolder();
        stopService(ctx);
        // Network callback stays: the list page is still
        // alive and Remote still enabled. It is released on
        // activity destroy / non-grace stop / teardown.
    }

    /** Saved TV proven at a new address: keep the holder's
     *  record in step or the paired-check would read the old
     *  host as unpaired and kill a healthy session. */
    static void onTvAddressChanged(RemoteStoreChunk.Tv updated) {
        if (updated != null && tv != null
                && controller != null) {
            tv = updated;
        }
    }

    /** Current TV unpaired: stop everything for it. Returns
     *  true if the holder matched (caller also disconnects its
     *  own controller reference, which is normally the same). */
    static boolean onTvRemoved(Context ctx, String host) {
        if (host == null || tv == null || !host.equals(tv.host)) {
            return false;
        }
        RemoteUiChunk.Controller c = controller;
        clearHolder();
        stopService(ctx);
        if (c != null) {
            c.releaseAllKeys();
            c.disconnect();
        }
        return true;
    }

    // ---- stop / return ------------------------------------------

    /**
     * Activity stopping with the pad open. Arms the 12-minute
     * deadline; the caller must then NOT disconnect. Returns
     * false when grace does not apply (not the owner, toggle
     * off, TV no longer paired, controller shut down, or the
     * FGS is not running and cannot be started) — the caller
     * disconnects exactly as before this feature existed.
     */
    static boolean armGrace(Context ctx, Object activity) {
        if (controller == null || tv == null || owner != activity) {
            return false;
        }
        if (!stillValid(ctx)) return false;
        if (!serviceRunning && !startService(ctx)) return false;
        deadlineElapsed = SystemClock.elapsedRealtime() + GRACE_MS;
        return true;
    }

    static boolean isOwner(Object activity) {
        return owner != null && owner == activity;
    }

    /** Notification action key: goes through the retained
     *  controller, so while disconnected it queues + wakes
     *  exactly like a pad press (any-input rule). */
    static boolean sendRetainedKey(int keyCode) {
        RemoteUiChunk.Controller c = controller;
        return c != null && tv != null
                && c.sendKey(keyCode, RemoteUiChunk.DIR_SHORT);
    }

    static boolean holds(RemoteUiChunk.Controller c) {
        return c != null && controller == c;
    }

    /** Session already wanted for this TV on this controller:
     *  openRemote must not call connect() again while it is
     *  connecting/connected (connect tears the session down
     *  first), but must connect when switching TVs. */
    static boolean sessionWantedFor(RemoteUiChunk.Controller c,
                                    String host) {
        return holds(c) && tv != null && host != null
                && host.equals(tv.host);
    }

    /** A newer activity instance adopted this controller
     *  (CLEAR_TOP recreation delivers the new onCreate before
     *  the old onStop/onDestroy): the stale instance must not
     *  disconnect, unregister or shutdown the shared session. */
    static boolean ownedByOther(Object activity,
                                RemoteUiChunk.Controller c) {
        return holds(c) && owner != null && owner != activity;
    }

    /** True while a deadline is armed (activity gone, session
     *  retained) — the destroy path uses this to tell a
     *  task-removal/swipe-away from an explicit finish. */
    static boolean graceArmed() {
        return controller != null && deadlineElapsed > 0L;
    }

    /**
     * A (re)created RemoteActivity claims the retained
     * session. Valid + unexpired: same controller, deadline
     * cancelled, caller reattaches its listener and reopens
     * the pad without reconnecting if already live. Expired
     * or shut down but toggle still on and TV still paired:
     * old controller torn down, TV returned with a null
     * controller so the caller builds a fresh one and still
     * lands straight on the pad. Toggle off / unpaired: full
     * teardown, null — the caller shows the list (and its
     * existing toggle-off check finishes it if needed).
     */
    static Resume adopt(Context ctx, Object activity) {
        if (controller == null || tv == null) return null;
        RemoteUiChunk.Controller c = controller;
        RemoteStoreChunk.Tv resumeTv = tv;
        boolean expired = deadlineElapsed > 0L
                && SystemClock.elapsedRealtime() >= deadlineElapsed;
        // Resume validity ignores shutdown: an expired session
        // is shut down by checkAlive() yet its TV may still be
        // resumed fresh. Toggle-off fails here instead (tab
        // off, paired list wiped), so it never resumes.
        if (!resumeValid(ctx)) {
            teardown(ctx);
            return null;
        }
        if (expired || c.isShutdown()) {
            teardown(ctx);
            return new Resume(null, resumeTv);
        }
        owner = activity;
        deadlineElapsed = 0L;
        ensureNetworkCallback(ctx);
        if (!serviceRunning) startService(ctx);
        return new Resume(c, resumeTv);
    }

    /**
     * Activity destroyed. Retain (return true) when this
     * instance owns a still-valid session and either grace is
     * armed (background destroy, task removal) or it is not
     * finishing (rotation / system reclaim): the controller
     * stays registered as active so toggle-off can still shut
     * it down, and its listener is nulled so no callback lands
     * in dead views. Otherwise end everything for this
     * controller (explicit finish, toggle-off finish) and
     * return false; the caller then shutdowns it as before.
     */
    static boolean onActivityDestroyed(Context ctx, Object activity,
                                       RemoteUiChunk.Controller c,
                                       boolean finishing) {
        if (!holds(c)) {
            releaseNetworkCallbackIfIdle(ctx);
            return false;
        }
        boolean retain = isOwner(activity) && stillValid(ctx)
                && (graceArmed() || !finishing);
        if (retain) {
            owner = null;
            c.setListener(null);
            // If destroyed straight from the foreground pad
            // (rotation), onStop already armed the deadline;
            // if it somehow did not, arm now so a retained
            // session is never unbounded.
            if (deadlineElapsed == 0L) {
                deadlineElapsed = SystemClock.elapsedRealtime()
                        + GRACE_MS;
            }
            return true;
        }
        if (isOwner(activity) || owner == null) {
            clearHolder();
            stopService(ctx);
        }
        releaseNetworkCallbackIfIdle(ctx);
        return false;
    }

    // ---- service tick / validity --------------------------------

    /**
     * Service heartbeat (and pref-change) check. Returns true
     * while the service should stay foreground. Expiry and
     * invalidity (toggle off, controller shut down by
     * toggle-off, TV unpaired/wiped) tear the session down:
     * release keys, disconnect, shutdown, unregister as
     * active, drop the network callback. The service then
     * stopSelf()s; stopService() here is belt-and-braces for
     * the case where the tick runs outside the service.
     */
    static boolean checkAlive(Context ctx) {
        if (controller == null || tv == null) return false;
        boolean expired = deadlineElapsed > 0L
                && SystemClock.elapsedRealtime() >= deadlineElapsed;
        if (expired || !stillValid(ctx)) {
            teardown(ctx);
            return false;
        }
        return true;
    }

    /** Toggle on, controller alive, TV still paired (by host;
     *  address changes update the holder via
     *  onTvAddressChanged before the store record moves). */
    private static boolean stillValid(Context ctx) {
        if (controller == null || controller.isShutdown()) {
            return false;
        }
        return resumeValid(ctx);
    }

    /** Toggle on and TV still paired, regardless of whether
     *  the retained controller itself is still usable. */
    private static boolean resumeValid(Context ctx) {
        if (tv == null) return false;
        if (!BottomNav.remoteTabShown(ctx)) return false;
        for (RemoteStoreChunk.Tv paired
                : RemoteStoreChunk.list(ctx)) {
            if (tv.host.equals(paired.host)) return true;
        }
        return false;
    }

    /** Final teardown: session closed for good. Safe to call
     *  when the controller was already shut down by
     *  toggle-off (shutdown/disconnect are idempotent). */
    private static void teardown(Context ctx) {
        RemoteUiChunk.Controller c = controller;
        clearHolder();
        stopService(ctx);
        releaseNetworkCallbackIfIdle(ctx);
        if (c != null) {
            RemoteUiChunk.unregisterActive(c);
            c.releaseAllKeys();
            c.disconnect();
            c.shutdown();
        }
    }

    private static void clearHolder() {
        controller = null;
        tv = null;
        owner = null;
        deadlineElapsed = 0L;
    }

    // ---- service plumbing ----------------------------------------

    private static boolean startService(Context ctx) {
        try {
            Intent i = new Intent(ctx, RemoteSessionService.class);
            i.putExtra(RemoteSessionService.EXTRA_TV_LABEL,
                    tv == null ? "" : tv.label());
            i.putExtra(RemoteSessionService.EXTRA_GEN, ++serviceGen);
            ContextCompat.startForegroundService(
                    ctx.getApplicationContext(), i);
            serviceRunning = true;
            return true;
        } catch (Exception e) {
            // FGS start refused (background restriction, OEM
            // policy): foreground pad still works; grace just
            // will not apply and onStop disconnects as before.
            serviceRunning = false;
            NexLog.note("remote", "grace service start refused: "
                    + e.getClass().getSimpleName());
            return false;
        }
    }

    private static void stopService(Context ctx) {
        serviceRunning = false;
        try {
            ctx.getApplicationContext().stopService(
                    new Intent(ctx, RemoteSessionService.class));
        } catch (Exception ignored) {
            // Already gone; the service tick also stopSelf()s
            // when it sees an empty holder.
        }
    }

    /** Service destroyed: only the current generation may
     *  clear the running flag, so a late onDestroy from a
     *  stopped instance cannot mask a fresh start. */
    static void onServiceDestroyed(int gen) {
        if (gen == serviceGen) serviceRunning = false;
    }

    // ---- network callback -----------------------------------------
    // Registered while Remote is enabled and a page/session is
    // alive. Wi-Fi returning is the moment a dropped pad
    // session can reconnect immediately instead of waiting for
    // the controller's next 3 s retry / rediscovery cycle. If
    // no session is wanted, it only refreshes the prepared
    // flag. Never wakes the TV: connect() is the ordinary
    // paired-session connect, and only for a pad the user
    // already opened.

    static void ensureNetworkCallback(Context ctx) {
        if (netCallback != null) return;
        final Context app = ctx.getApplicationContext();
        try {
            ConnectivityManager cm = (ConnectivityManager)
                    app.getSystemService(
                            Context.CONNECTIVITY_SERVICE);
            if (cm == null) return;
            ConnectivityManager.NetworkCallback cb =
                    new ConnectivityManager.NetworkCallback() {
                        @Override public void onAvailable(
                                Network network) {
                            if (!isLan(app, network)) return;
                            main.post(() -> onNetworkReady(app));
                        }
                    };
            // ACCESS_NETWORK_STATE is already declared;
            // registerDefaultNetworkCallback is API 24+,
            // which is minSdk.
            cm.registerDefaultNetworkCallback(cb);
            netCallback = cb;
        } catch (Exception e) {
            netCallback = null;
            NexLog.note("remote", "network callback refused: "
                    + e.getClass().getSimpleName());
        }
    }

    /** The TV is on the LAN: only Wi-Fi/Ethernet defaults are
     *  worth a connect kick. Unknown capabilities still kick —
     *  the controller's own retry is the backstop either way. */
    private static boolean isLan(Context app, Network network) {
        try {
            ConnectivityManager cm = (ConnectivityManager)
                    app.getSystemService(
                            Context.CONNECTIVITY_SERVICE);
            NetworkCapabilities caps = cm == null ? null
                    : cm.getNetworkCapabilities(network);
            if (caps == null) return true;
            return caps.hasTransport(
                    NetworkCapabilities.TRANSPORT_WIFI)
                    || caps.hasTransport(
                            NetworkCapabilities.TRANSPORT_ETHERNET);
        } catch (Exception e) {
            return true;
        }
    }

    private static void onNetworkReady(Context app) {
        RemoteUiChunk.Controller c = controller;
        RemoteStoreChunk.Tv wanted = tv;
        if (c == null || wanted == null) {
            markPrepared(app, true);
            return;
        }
        if (!c.isConnectingOrConnected() && stillValid(app)) {
            c.connect(wanted);
        }
    }

    /** Drop the callback once no session is retained (page
     *  gone for good, non-grace stop, teardown). */
    static void releaseNetworkCallbackIfIdle(Context ctx) {
        if (controller != null || netCallback == null) return;
        try {
            ConnectivityManager cm = (ConnectivityManager)
                    ctx.getApplicationContext().getSystemService(
                            Context.CONNECTIVITY_SERVICE);
            if (cm != null) {
                cm.unregisterNetworkCallback(netCallback);
            }
        } catch (Exception ignored) {
            // Already unregistered by the system.
        }
        netCallback = null;
    }

    // ---- boot prepared flag ---------------------------------------
    // Persisted so a boot/update with Remote enabled + a paired
    // TV is remembered until the user next opens Remote. It
    // carries no host/name — just that preparation is pending.

    static void markPrepared(Context ctx, boolean prepared) {
        SharedPreferences sp = ctx.getApplicationContext()
                .getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        if (prepared) {
            sp.edit().putBoolean(KEY_PREPARED, true)
                    .putLong(KEY_PREPARED_AT,
                            System.currentTimeMillis())
                    .apply();
        } else {
            sp.edit().remove(KEY_PREPARED)
                    .remove(KEY_PREPARED_AT).apply();
        }
    }

    /** Consume the boot flag on RemoteActivity create; the
     *  network callback registration there is the actual
     *  preparation it was waiting for. */
    static void consumePrepared(Context ctx) {
        markPrepared(ctx, false);
    }
}
