package neel.nex.player;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.SystemClock;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.Handler;
import android.os.Looper;

/**
 * CA/CB armed pad-session holder.
 *
 * One usable background mode: Instant Media Control on +
 * pad opened arms the (QS/widget open the pad, they
 * never arm independently)
 * session — minimal FGS notification arrives, minimize/
 * lock keeps the live session, return adopts it, pad
 * Back/X, slide-dismiss, Stop or recents swipe disarms
 * it completely (notification/service/session gone,
 * pairing kept BZ). Instant off = pad foreground only:
 * minimize disconnects, no notification, no promise.
 * There is no plain notification, no parked lease and
 * no one-shot delay path. Android 13+ shows the
 * "1 app is active" chip while armed; that is the
 * honest price of instant control and cannot be hidden
 * legitimately. The TV host never reaches intents,
 * notifications or logs.
 */
final class RemoteGraceChunk {


    private static final String PREFS = "remote_grace";
    private static final String KEY_PREPARED = "prepared";
    private static final String KEY_PREPARED_AT = "prepared_at";
    // CC strong background-active rule: Neel decides when
    // Instant ends. Armed state is persisted (TV host TAG
    // only, never the host) so an Android/OEM process or
    // service kill while armed auto-revives notification +
    // FGS + session. Only explicit Back/slide/Stop/
    // toggle-off/recents (and force-stop, which stops all
    // code/alarms) clears this record, synchronously.
    private static final String KEY_ARMED = "instant_armed";
    private static final String KEY_ARMED_GEN = "instant_armed_gen";
    private static final String KEY_ARMED_TV_TAG = "instant_armed_tv_tag";
    static final long WATCHDOG_MS = 4L * 60_000L;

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
    /** CA/CB armed lifecycle mirror (core generation
     *  is the truth on the controller; this guards
     *  Grace/show/service callbacks). */
    private static boolean armed;
    private static long armedGeneration;
    /** Stopped latch (Ricca latest Grace): set by
     *  Back/slide/Stop/toggle-off; tick/network/checkAlive
     *  refuse resurrection until pad entry or
     *  noteInstantEnabled() (toggle-on alone never arms:
     *  the service start is gated on an armed pad). */
    private static boolean instantStopped;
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
        boolean switchTv = tv != null
                && !tv.host.equals(forTv.host);
        controller = c;
        tv = forTv;
        owner = activity;
        paused = false;
        appContext = ctx.getApplicationContext();
        watchPrefs(appContext);
        ensureNetworkCallback(ctx);
        if (instantEnabled(ctx)) {
            // Enter pad = arm. Reopen after slide/Back
            // re-arms explicitly; minimize never does.
            armedGeneration = c.armInstant();
            armed = true;
            instantStopped = false;
            tickFailures = 0;
            persistArmed(ctx, forTv, armedGeneration);
            c.setPadSessionHeld(true);
            RemoteNotifyChunk.show(ctx, forTv, true);
            RemoteInstantService.startIfEnabled(ctx);
            scheduleWatchdog(ctx, WATCHDOG_MS);
        } else {
            armed = false;
            instantStopped = true;
            clearPersistedArmed(ctx);
            cancelWatchdog(ctx);
            c.setPadSessionHeld(false);
            RemoteNotifyChunk.cancel(ctx);
        }
        if (switchTv) {
            NexLog.note("remote",
                    "instant retarget gen="
                    + armedGeneration);
        }
    }

    static boolean armed() { return armed; }
    static RemoteStoreChunk.Tv armedTv() { return tv; }

    static boolean persistedArmed(Context ctx) {
        return ctx.getApplicationContext()
                .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getBoolean(KEY_ARMED, false);
    }

    private static void persistArmed(Context ctx,
            RemoteStoreChunk.Tv forTv, long generation) {
        ctx.getApplicationContext()
                .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit()
                .putBoolean(KEY_ARMED, true)
                .putLong(KEY_ARMED_GEN, generation)
                .putString(KEY_ARMED_TV_TAG,
                        RemoteIdentityChunk.hostTag(forTv.host))
                .commit();
    }

    private static void clearPersistedArmed(Context ctx) {
        if (ctx == null) return;
        ctx.getApplicationContext()
                .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit()
                .remove(KEY_ARMED)
                .remove(KEY_ARMED_GEN)
                .remove(KEY_ARMED_TV_TAG)
                .commit();
    }

    private static PendingIntent watchdogIntent(Context ctx) {
        Intent i = new Intent(ctx.getApplicationContext(),
                RemoteInstantWatchdogReceiver.class);
        i.setAction(RemoteInstantWatchdogReceiver.ACTION_WATCHDOG);
        return PendingIntent.getBroadcast(
                ctx.getApplicationContext(), 0x524d57, i,
                PendingIntent.FLAG_UPDATE_CURRENT
                        | PendingIntent.FLAG_IMMUTABLE);
    }

    /** CC watchdog: one inexact allow-while-idle alarm
     *  while armed. It is the fallback if sticky restart
     *  is blocked by an OEM killer; with battery
     *  unrestricted granted it may start the FGS from the
     *  background legitimately. No wake/Wi-Fi lock is held
     *  between fires; each fire is a brief check/revive. */
    static void scheduleWatchdog(Context ctx, long delayMs) {
        if (ctx == null || !persistedArmed(ctx)) return;
        try {
            AlarmManager am = (AlarmManager) ctx
                    .getApplicationContext()
                    .getSystemService(Context.ALARM_SERVICE);
            if (am == null) return;
            long at = SystemClock.elapsedRealtime()
                    + Math.max(15000L, delayMs);
            am.setAndAllowWhileIdle(
                    AlarmManager.ELAPSED_REALTIME_WAKEUP,
                    at, watchdogIntent(ctx));
        } catch (Exception e) {
            NexLog.note("remote", "watchdog schedule refused: "
                    + e.getClass().getSimpleName());
        }
    }

    static void cancelWatchdog(Context ctx) {
        if (ctx == null) return;
        try {
            AlarmManager am = (AlarmManager) ctx
                    .getApplicationContext()
                    .getSystemService(Context.ALARM_SERVICE);
            if (am != null) am.cancel(watchdogIntent(ctx));
        } catch (Exception ignored) {}
    }

    /** CC revive: process/service was killed while armed.
     *  Rebuild controller + session from the persisted
     *  armed record. Returns true when an armed session
     *  exists (live or rebuilt). Never resurrects after a
     *  user disarm: that path clears the record first.
     *  Quiet connect only — revive never wakes the TV. */
    static boolean restoreArmedIfNeeded(Context ctx) {
        Context app = ctx.getApplicationContext();
        if (armed && controller != null
                && !controller.isShutdown() && tv != null) {
            return true;
        }
        if (!persistedArmed(app)
                || !RemoteNotifyChunk.instantPrefOn(app)) {
            return false;
        }
        String tag = app.getSharedPreferences(
                PREFS, Context.MODE_PRIVATE)
                .getString(KEY_ARMED_TV_TAG, "");
        RemoteStoreChunk.Tv paired = null;
        for (RemoteStoreChunk.Tv candidate
                : RemoteStoreChunk.list(app)) {
            if (tag != null && tag.equals(
                    RemoteIdentityChunk.hostTag(candidate.host))) {
                paired = candidate;
                break;
            }
        }
        if (paired == null) {
            // TV unpaired/wiped while dead: honest disarm.
            clearPersistedArmed(app);
            cancelWatchdog(app);
            armed = false;
            instantStopped = true;
            return false;
        }
        RemoteUiChunk.Controller c = RemoteUiChunk.create(app);
        controller = c;
        tv = paired;
        owner = null;
        paused = true;
        appContext = app;
        watchPrefs(app);
        ensureNetworkCallback(app);
        armedGeneration = c.armInstant();
        armed = true;
        instantStopped = false;
        tickFailures = 0;
        persistArmed(app, paired, armedGeneration);
        c.setPadSessionHeld(true);
        RemoteUiChunk.registerActive(c);
        NexLog.note("remote", "instant revived gen="
                + armedGeneration);
        c.connectQuiet(paired);
        return true;
    }

    /** Watchdog/boot/package-replaced entry: revive if
     *  armed, (re)start FGS + notification, keep the
     *  watchdog chain alive only while armed. */
    static boolean reviveIfArmed(Context ctx) {
        Context app = ctx.getApplicationContext();
        if (!persistedArmed(app)) {
            cancelWatchdog(app);
            return false;
        }
        if (!restoreArmedIfNeeded(app)) return false;
        if (tv != null) RemoteNotifyChunk.show(app, tv, false);
        boolean started =
                RemoteInstantService.startIfEnabled(app);
        scheduleWatchdog(app, WATCHDOG_MS);
        return started;
    }

    /** Settings switched Instant back on: clears the
     *  stopped latch so the next pad entry can arm.
     *  Toggle-on alone arms nothing and starts no
     *  service (start is gated on armed). */
    static void noteInstantEnabled() {
        instantStopped = false;
        tickFailures = 0;
        lastKeepConnectAt = 0L;
    }

    static boolean instantStopped() {
        return instantStopped;
    }

    static long armedGeneration() {
        return armedGeneration;
    }

    /** Async callback guard: old generations must not
     *  show, start or reconnect anything. */
    static boolean isCurrentGeneration(long generation) {
        return armed && generation == armedGeneration;
    }

    /** Instant Media Control opted in + Remote shown
     *  (mode/profile aware). One toggle only. */
    static boolean instantEnabled(Context ctx) {
        return RemoteNotifyChunk.instantEnabled(ctx);
    }

    /** Service tick / screen-on pre-warm. Quiet only —
     *  never wakes a screen-off TV; explicit input wakes.
     *  Reconnect attempts throttled so a standby TV is not
     *  hammered; the controller's own retry heals drops. */
    private static long lastKeepConnectAt;
    private static int tickFailures;
    static boolean instantTick(Context ctx, boolean force) {
        if (!RemoteNotifyChunk.instantPrefOn(ctx)) {
            clearPersistedArmed(ctx);
            cancelWatchdog(ctx);
            return false;
        }
        if ((!armed || instantStopped) && persistedArmed(ctx)) {
            if (!restoreArmedIfNeeded(ctx)) return false;
        }
        if (!armed || instantStopped) return false;
        Context app = ctx.getApplicationContext();
        appContext = app;
        if (controller == null || controller.isShutdown()
                || tv == null) {
            // CC: controller lost to a system/OEM kill is
            // NOT a disarm. Neel decides when Instant ends;
            // rebuild the armed session instead.
            if (!restoreArmedIfNeeded(app)) return false;
        }
        if (!stillValid(app)) {
            // CC Neel rule: a gate flicker (remote-tab /
            // profile / store transient, Facebook minimize)
            // never tombstones an armed session. Explicit
            // toggle-off/unpair/Remote-off teardown paths
            // disarm themselves; here keep FGS alive and
            // retry next tick.
            NexLog.note("remote",
                    "instant tick gate transient keep-alive");
            return true;
        }
        // CC: if the shade entry vanished while the FGS
        // lived (OEM cleanup), repost it. A user slide
        // disarms first, so this never resurrects a
        // dismissed notification.
        if (tv != null) RemoteNotifyChunk.ensurePosted(app, tv);
        controller.setPadSessionHeld(true);
        // Core tick: suspect socket drops + quiet
        // reconnects inside; HOLD keeps warm session.
        controller.controlTick();
        if (!controller.isConnectingOrConnected()) {
            long now = android.os.SystemClock.elapsedRealtime();
            // Idle ladder: tick never hammer-connects an
            // unreachable TV. Explicit input/screen-on
            // force resets immediately.
            long gap = RemoteControlCore.idleBackoffMs(
                    tickFailures);
            if (force || now - lastKeepConnectAt >= gap) {
                lastKeepConnectAt = now;
                tickFailures++;
                controller.connectQuiet(tv);
            }
        } else {
            tickFailures = 0;
        }
        return true;
    }

    /** Instant turned off / Stop tapped: disarm.
     *  Pad foreground keeps its local session only;
     *  minimized session disconnects. Notification
     *  and service go; pairing kept. */
    static void onInstantOff(Context ctx) {
        disarm(ctx, RemoteControlCore.DisarmReason.STOP,
                padForeground());
    }

    /** Single disarm path: generation turns in core
     *  first, then disconnect/cancel. Nothing here
     *  forgets pairing/pin/identity (BZ). Holder
     *  clears unless the pad itself stays foreground
     *  (slide/Stop while looking at the pad). */
    static void disarm(Context ctx,
                       RemoteControlCore.DisarmReason reason,
                       boolean keepPadForeground) {
        // CC: explicit disarm clears the persisted armed
        // record synchronously FIRST, so no sticky restart,
        // watchdog, boot or package-replaced path can ever
        // resurrect after Neel said stop.
        clearPersistedArmed(ctx);
        cancelWatchdog(ctx);
        RemoteUiChunk.Controller c = controller;
        long gen = 0L;
        if (c != null) {
            gen = c.disarmInstant(reason);
            c.setPadSessionHeld(false);
            c.releaseAllKeys();
            if (!keepPadForeground) c.disconnect();
        }
        armed = false;
        instantStopped = true;
        armedGeneration = gen;
        tickFailures = 0;
        RemoteNotifyChunk.cancel(ctx);
        if (!keepPadForeground) {
            clearHolder();
            releaseNetworkCallbackIfIdle(ctx);
        } else {
            paused = false;
        }
        if (c != null) c.finishInstantStop(gen);
        NexLog.note("remote", "instant disarm reason="
                + reason + " gen=" + gen
                + " pairing kept");
    }

    /** Pad Back/X/Disconnect: disarm completely.
     *  Controller object stays alive for the list
     *  page; session/notification/service do not. */
    static void onPadBack(Context ctx) {
        disarm(ctx, RemoteControlCore.DisarmReason.BACK,
                false);
    }

    /** CD: is this task removal Neel's own recents swipe?
     *  onTaskRemoved also fires when the SYSTEM reclaims a
     *  task — the widget trampoline task (excludeFromRecents,
     *  no recents card to swipe) minimized, then opening
     *  1-2 apps got it reclaimed and the old code treated
     *  that as a swipe and tombstoned Instant permanently.
     *  Only a normal recents-visible app task (launcher /
     *  Home / pad root) can be swiped by Neel; a widget-
     *  config root or unknown root is system removal and
     *  must never decide the kill. */
    static boolean taskRemovalIsUserSwipe(String rootClass) {
        if (rootClass == null) return false;
        // Whitelist only roots of the normal recents-visible
        // app task. Every other root (widget trampoline,
        // other excludeFromRecents screens, unknown/system)
        // is not a card Neel could swipe: keep armed.
        String[] normalRoots = {
                ".MainActivity", ".HomeActivity",
                ".RemoteActivity", ".WelcomeActivity",
                ".LauncherDefault", ".LauncherSimpleLight",
                ".LauncherSimpleDark", ".LauncherAuroraLight",
                ".LauncherAuroraDark", ".LauncherNexRemote"};
        for (String root : normalRoots) {
            if (rootClass.endsWith(root)) return true;
        }
        return false;
    }

    /** Redacted process-importance proof for CD device
     *  logs: foreground-service importance while armed,
     *  never any host/TV identity. */
    static int processImportance() {
        try {
            android.app.ActivityManager.RunningAppProcessInfo info =
                    new android.app.ActivityManager
                            .RunningAppProcessInfo();
            android.app.ActivityManager.getMyMemoryState(info);
            return info.importance;
        } catch (Exception ignored) {
            return -1;
        }
    }

    /** Recents swipe-away (service onTaskRemoved).
     *  Returns true when it disarmed (genuine swipe);
     *  false when the system removed a non-recents task
     *  and armed Instant must survive/revive. */
    static boolean onTaskRemoved(Context ctx,
                                 Intent rootIntent) {
        String root = rootIntent != null
                && rootIntent.getComponent() != null
                ? rootIntent.getComponent().getClassName()
                : null;
        if (!taskRemovalIsUserSwipe(root)) {
            NexLog.note("remote",
                    "instant task removed by system root="
                            + root + " keep armed"
                            + " persistedArmed="
                            + persistedArmed(ctx)
                            + " importance="
                            + processImportance());
            if (persistedArmed(ctx)) {
                scheduleWatchdog(ctx, 15_000L);
                if (tv != null) {
                    RemoteNotifyChunk.ensurePosted(ctx, tv);
                }
            }
            return false;
        }
        NexLog.note("remote",
                "instant task removed by user root=" + root
                        + " persistedArmed="
                        + persistedArmed(ctx)
                        + " importance=" + processImportance());
        disarm(ctx,
                RemoteControlCore.DisarmReason.TASK_REMOVED,
                false);
        return true;
    }

    /** Pad closed by the user (Back/X/Disconnect/
     *  re-pair): CA lifecycle — notification, service
     *  and session are gone. No keep-alive branch. */
    static void onPadClosed(Context ctx) {
        onPadBack(ctx);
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
        if (c != null) {
            armedGeneration = c.disarmInstant(
                    RemoteControlCore.DisarmReason.UNPAIR);
            c.setPadSessionHeld(false);
        }
        armed = false;
        instantStopped = true;
        clearPersistedArmed(ctx);
        cancelWatchdog(ctx);
        clearHolder();
        RemoteNotifyChunk.cancel(ctx);
        if (c != null) {
            c.releaseAllKeys();
            c.disconnect();
            c.finishInstantStop(armedGeneration);
        }
        return true;
    }

    // ---- stop / return ------------------------------------------

    /**
     * Activity stopping with pad open (minimize/Home/
     * lock/recents-view). Armed+Instant: session,
     * notification and service stay; caller must not
     * disconnect. Otherwise foreground-only: disconnect
     * now, retain controller/TV for pad return, post
     * nothing — a slide dismissal sticks through
     * minimize and is never cleared/reposted here.
     */
    static boolean armGrace(Context ctx, Object activity) {
        if (controller == null || tv == null) {
            return false;
        }
        if (owner != activity) {
            // CC owner race: a recreated/newer pad instance
            // owns the session, or we are already paused.
            // Minimize must never disarm over an owner
            // mismatch (Facebook-after-a-bit kill path).
            if (armed && instantEnabled(ctx)) {
                RemoteNotifyChunk.show(ctx, tv, false);
                RemoteInstantService.startIfEnabled(ctx);
                scheduleWatchdog(ctx, WATCHDOG_MS);
                return true;
            }
            return owner != null;
        }
        if (!stillValid(ctx)) return false;
        paused = true;
        owner = null;
        controller.releaseAllKeys();
        if (armed && instantEnabled(ctx)) {
            RemoteNotifyChunk.show(ctx, tv, false);
            RemoteInstantService.startIfEnabled(ctx);
            scheduleWatchdog(ctx, WATCHDOG_MS);
            return true;
        }
        armed = false;
        clearPersistedArmed(ctx);
        cancelWatchdog(ctx);
        controller.setPadSessionHeld(false);
        controller.disconnect();
        RemoteNotifyChunk.cancel(ctx);
        releaseNetworkCallbackIfIdle(ctx);
        return true;
    }

    /** BZ slide: disarm session/service only, pairing
     *  kept. Pad foreground: local pad session may
     *  continue, armed clears, minimize then
     *  disconnects with no resurrection. Background:
     *  holder clears, next pad open re-arms paired. */
    static void onNotificationDismissed(Context ctx) {
        disarm(ctx, RemoteControlCore.DisarmReason.SLIDE,
                padForeground());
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

    /** Armed-session key (notification): queues +
     *  wakes exactly like a pad press. Disarmed:
     *  refused, no cold promise, never arms. */
    static boolean sendArmedKey(Context ctx, int keyCode) {
        RemoteStoreChunk.Tv t = tv;
        return t != null && RemoteNotifyChunk
                .sendKeyCommand(ctx, t, keyCode, null);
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
        return armed && controller != null && paused;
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
                // Rotation/system reclaim: armed session
                // stays; foreground-only disconnects and
                // posts nothing (no resurrection).
                paused = true;
                c.releaseAllKeys();
                if (armed && instantEnabled(ctx)) {
                    RemoteNotifyChunk.show(ctx, tv, false);
                    RemoteInstantService
                            .startIfEnabled(ctx);
                } else {
                    armed = false;
                    clearPersistedArmed(ctx);
                    cancelWatchdog(ctx);
                    c.setPadSessionHeld(false);
                    c.disconnect();
                    RemoteNotifyChunk.cancel(ctx);
                    releaseNetworkCallbackIfIdle(ctx);
                }
            }
            return true;
        }
        if (isOwner(activity) || owner == null) {
            disarm(ctx,
                    RemoteControlCore.DisarmReason.BACK,
                    false);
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
        if ((!armed || controller == null || tv == null)
                && persistedArmed(ctx)) {
            restoreArmedIfNeeded(ctx);
        }
        if (!armed || instantStopped
                || controller == null || tv == null) {
            return false;
        }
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
            if (tv.host.equals(paired.host)) {
                tv = paired;
                return true;
            }
            // CC: TV address changed while armed — same
            // pairing (pin + MAC, or pin + name) is still
            // the same TV; never disarm over a DHCP move.
            boolean samePin = !tv.pin.isEmpty()
                    && tv.pin.equals(paired.pin);
            boolean sameMac = !tv.mac.isEmpty()
                    && tv.mac.equals(paired.mac);
            boolean sameName = !tv.name.isEmpty()
                    && tv.name.equals(paired.name);
            if (samePin && (sameMac || sameName)) {
                tv = paired;
                if (armed) persistArmed(ctx, paired,
                        armedGeneration);
                return true;
            }
        }
        return false;
    }

    /** Final teardown: session closed for good. Safe to call
     *  when the controller was already shut down by
     *  toggle-off (shutdown/disconnect are idempotent). */
    private static void teardown(Context ctx) {
        RemoteUiChunk.Controller c = controller;
        if (c != null) {
            armedGeneration = c.disarmInstant(
                    RemoteControlCore.DisarmReason
                            .REMOTE_OFF);
            c.setPadSessionHeld(false);
        }
        armed = false;
        instantStopped = true;
        clearPersistedArmed(ctx);
        cancelWatchdog(ctx);
        clearHolder();
        RemoteNotifyChunk.cancel(ctx);
        releaseNetworkCallbackIfIdle(ctx);
        if (c != null) {
            c.finishInstantStop(armedGeneration);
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
        if ((padForeground() || armed)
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
                || (controller != null && armed)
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
