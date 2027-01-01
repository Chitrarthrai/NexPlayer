package neel.nex.player;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.Handler;
import android.os.Looper;

/**
 * TV Remote session holder (G: no grace foreground service).
 *
 * Pad open = session active. Leaving the pad page pauses:
 * the session disconnects (AI: AH keep-connected reverted
 * exact — a background-kept session went stale and
 * notification taps missed) and only the plain notification
 * (RemoteNotifyChunk: Power / Play-Pause / Mute) remains.
 * No service runs, Android shows no "1 app is active" chip.
 * Returning adopts the retained controller and reconnects
 * instantly from the saved pairing. Notification/list
 * power taps wake + reconnect + act + pause via one-shot
 * keys. Cast is untouched: this is the Android TV Remote
 * session only, and the Cast-CONNECT wake stimulus stays
 * gated on no Cast session (RemoteUiChunk.wake,
 * sender-nexwake).
 *
 * Toggle-off / unpair / profile start tear the holder down
 * and cancel the notification (pref listener + checkAlive).
 * Boot only records a prepared flag; nothing wakes the TV.
 * The TV host never reaches intents, notifications or logs.
 */
final class RemoteGraceChunk {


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
    private static boolean paused;
    private static SharedPreferences prefWatch;
    private static Context appContext;
    private static final Handler main =
            new Handler(Looper.getMainLooper());
    private static final SharedPreferences.OnSharedPreferenceChangeListener prefListener =
            (sp, key) -> {
                if (PrefsKeysChunk.KEY_REMOTE_TAB.equals(key)) {
                    main.post(() -> {
                        Context app = appContext;
                        if (app != null) checkAlive(app);
                    });
                }
            };

    private static ConnectivityManager.NetworkCallback netCallback;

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
        paused = false;
        appContext = ctx.getApplicationContext();
        watchPrefs(appContext);
        ensureNetworkCallback(ctx);
        RemoteNotifyChunk.show(ctx, forTv, true);
    }

    /** Pad closed by the user (Back/X/Disconnect/re-pair):
     *  grace ends now. The controller itself stays alive for
     *  the list page (discovery/pairing); the caller has
     *  already disconnected it. */
    static void onPadClosed(Context ctx) {
        clearHolder();
        RemoteNotifyChunk.cancel(ctx);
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
        RemoteNotifyChunk.cancel(ctx);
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
        // G pause (AI: AH reverted): disconnect now, retain
        // controller + TV for instant reconnect on return.
        // Notification remains; no kept background session
        // to go stale under a notification tap.
        paused = true;
        owner = null;
        controller.releaseAllKeys();
        controller.disconnect();
        RemoteNotifyChunk.show(ctx, tv, false);
        releaseNetworkCallbackIfIdle(ctx);
        return true;
    }

    static boolean padForeground() {
        return owner != null && !paused;
    }

    static RemoteUiChunk.Controller retainedController() {
        return controller;
    }

    static boolean isOwner(Object activity) {
        return owner != null && owner == activity;
    }

    /** Notification action key: goes through the retained
     *  controller, so while disconnected it queues + wakes
     *  exactly like a pad press (any-input rule). */
    static boolean sendRetainedKey(Context ctx, int keyCode) {
        RemoteStoreChunk.Tv t = tv;
        return t != null && RemoteNotifyChunk.sendOneShot(
                ctx, t, keyCode, null);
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
        return controller != null && paused;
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
        if (!resumeValid(ctx)) {
            teardown(ctx);
            return null;
        }
        if (c.isShutdown()) {
            teardown(ctx);
            return new Resume(null, resumeTv);
        }
        owner = activity;
        paused = false;
        appContext = ctx.getApplicationContext();
        watchPrefs(appContext);
        ensureNetworkCallback(ctx);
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
        boolean retain = stillValid(ctx)
                && (paused || !finishing);
        if (retain) {
            owner = null;
            c.setListener(null);
            if (!paused) {
                // Rotation/system reclaim from foreground:
                // pause like leaving (disconnect, retain).
                paused = true;
                c.releaseAllKeys();
                c.disconnect();
                RemoteNotifyChunk.show(ctx, tv, false);
                releaseNetworkCallbackIfIdle(ctx);
            }
            return true;
        }
        if (isOwner(activity) || owner == null) {
            clearHolder();
            RemoteNotifyChunk.cancel(ctx);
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
        if (!stillValid(ctx)) {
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
        RemoteNotifyChunk.cancel(ctx);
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
        paused = false;
    }

    private static void watchPrefs(Context app) {
        if (prefWatch != null) return;
        prefWatch = app.getSharedPreferences(
                PrefsKeysChunk.NAME, Context.MODE_PRIVATE);
        prefWatch.registerOnSharedPreferenceChangeListener(
                prefListener);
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
        if (padForeground()
                && !c.isConnectingOrConnected()
                && stillValid(app)) {
            c.connectQuiet(wanted);
        }
    }

    /** Drop the callback once no session is retained (page
     *  gone for good, non-grace stop, teardown). */
    static void releaseNetworkCallbackIfIdle(Context ctx) {
        // A paused holder has no live session to revive;
        // only a foreground pad keeps the callback.
        if ((controller != null && !paused)
                || netCallback == null) return;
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
