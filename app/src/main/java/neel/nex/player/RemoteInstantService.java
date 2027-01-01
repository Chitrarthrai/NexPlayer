package neel.nex.player;

import android.app.Notification;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;

import androidx.core.app.ServiceCompat;
import androidx.core.content.ContextCompat;

/**
 * BY: "Instant Media Control" — opt-in connectedDevice
 * foreground service (off by default; G no-chip behaviour
 * is unchanged until the user turns it on).
 *
 * Why: BX's 90s lease without an FGS was fake warmth —
 * leaving the pad disconnected, parking released every
 * lock, the cached process froze, TV pings went unread,
 * and the 7.5s suspect gate (correctly) forced a cold
 * reconnect on every spaced lock-screen tap. No code
 * trick beats Android's freezer/Doze/OEM kill from a
 * plain notification; commercial remotes keep a process.
 *
 * This service owns the EXISTING NexRemote notification
 * (same id, same Power/Play/Mute, expanded Stop) and the
 * retained Remote session. It never wakes the TV by
 * itself: reconnect/pre-warm are quiet (connectQuiet);
 * wake stimulus stays explicit-input only (BV). Tick
 * re-checks every gate (toggle, notification, mode,
 * profile, pairing) and stops itself the moment any
 * closes.
 *
 * CA/CB lifecycle + efficiency: pad entry starts this,
 * minimize/lock keeps it, Back-from-pad / slide-dismiss /
 * Stop / toggle-off stop it and remove the notification
 * with it — onDestroy never reposts a plain notification
 * (the delayed stand-in is gone). No Wi-Fi lock and no
 * wake lock at all: the continuous low-latency Wi-Fi lock
 * was the main drain (radio never power-saves); the FGS
 * process + live socket are enough — TV pings still
 * arrive (AP buffering is DTIM-scale, far under the
 * 7.5s suspect gate, which is untouched) and wake the
 * CPU per packet, which then sleeps again.
 */
public class RemoteInstantService extends Service {

    private static volatile boolean running;

    /** CA/CB: 30s gate tick (was 5s). Safe because the
     *  tick is not on any tap path: the core suspect gate
     *  is checked on write, so a tap never writes into a
     *  stale socket however old the last tick is; screen-on
     *  forces an immediate tick/pre-warm; toggle/Stop/
     *  slide/Back stop the service explicitly instead of
     *  waiting for a tick. All a slower tick delays is
     *  proactively dropping an idle silently-dead socket
     *  (<=30s, or instantly on screen-on/tap) — and quiet
     *  reconnects were already throttled to >=30s, now
     *  backing off further for an unreachable TV. Handler
     *  delays do not wake a suspended CPU, so this mainly
     *  cuts main-thread wakeups while the phone is awake. */
    static final long TICK_MS = 30_000L;

    private final Handler main =
            new Handler(Looper.getMainLooper());
    private BroadcastReceiver screenOn;
    private boolean foreground;

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            if (!RemoteGraceChunk.instantTick(
                    RemoteInstantService.this, false)) {
                stopSelf();
                return;
            }
            main.postDelayed(this, TICK_MS);
        }
    };

    static boolean isRunning() { return running; }

    /** Start only for an armed pad session with
     *  Instant Media Control on. Toggle-on alone,
     *  QS/widget and sleep never start this: pad entry
     *  arms, minimize/lock keeps, Back/slide/Stop/
     *  recents/toggle-off disarms. Android 12+
     *  background-start refusal is caught honestly. */
    static boolean startIfEnabled(Context ctx) {
        if (ctx == null
                || !RemoteNotifyChunk.instantPrefOn(ctx)) {
            return false;
        }
        if (!RemoteGraceChunk.armed()
                && !RemoteGraceChunk.persistedArmed(ctx)) {
            return false;
        }
        if (RemoteGraceChunk.instantStopped()
                && !RemoteGraceChunk.persistedArmed(ctx)) {
            return false;
        }
        try {
            ContextCompat.startForegroundService(
                    ctx.getApplicationContext(),
                    new Intent(ctx.getApplicationContext(),
                            RemoteInstantService.class));
            return true;
        } catch (Exception e) {
            // ForegroundServiceStartNotAllowedException on
            // 12+ background starts, etc. Honest fallback:
            // notification tap still works fast-cold.
            NexLog.note("remote",
                    "instant start refused: "
                            + e.getClass().getSimpleName());
            return false;
        }
    }

    /** Stop the FGS; its notification is removed with
     *  it (onDestroy STOP_FOREGROUND_REMOVE, never a
     *  plain repost). Boolean kept for caller shape;
     *  both values mean the same full stop. */
    static void stop(Context ctx, boolean repostPlain) {
        if (ctx == null) return;
        try {
            ctx.getApplicationContext().stopService(
                    new Intent(ctx.getApplicationContext(),
                            RemoteInstantService.class));
        } catch (Exception ignored) {}
    }

    @Override public IBinder onBind(Intent intent) {
        return null;
    }

    @Override public int onStartCommand(Intent intent,
                                        int flags, int startId) {
        // CA/CB: Back/slide/Stop latch — a restart or a
        // start queued before the stop must not
        // resurrect notification/FGS/session. Only pad
        // entry re-arms (Grace.onPadOpened).
        // CC sticky restart (null intent after system/OEM
        // kill) revives only persisted armed intent;
        // explicit disarm cleared it synchronously first.
        if (!RemoteGraceChunk.armed()
                && !RemoteGraceChunk.restoreArmedIfNeeded(this)) {
            stopSelf();
            return START_NOT_STICKY;
        }
        Notification n =
                RemoteNotifyChunk.buildForService(this);
        if (n == null) {
            // Transient build gate: stay armed, watchdog
            // retries; never tombstone here.
            if (RemoteGraceChunk.persistedArmed(this)) {
                RemoteGraceChunk.scheduleWatchdog(this, 60_000L);
            }
            stopSelf();
            return RemoteGraceChunk.persistedArmed(this)
                    ? START_STICKY : START_NOT_STICKY;
        }
        try {
            if (Build.VERSION.SDK_INT
                    >= Build.VERSION_CODES.Q) {
                ServiceCompat.startForeground(this,
                        RemoteNotifyChunk.NOTIF_ID, n,
                        ServiceInfo
                                .FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE);
            } else {
                startForeground(
                        RemoteNotifyChunk.NOTIF_ID, n);
            }
        } catch (Exception e) {
            NexLog.survived("instant foreground", e);
            if (RemoteGraceChunk.persistedArmed(this)) {
                RemoteGraceChunk.scheduleWatchdog(this, 60_000L);
            }
            stopSelf();
            return RemoteGraceChunk.persistedArmed(this)
                    ? START_STICKY : START_NOT_STICKY;
        }
        foreground = true;
        running = true;
        registerScreenOn();
        // Adopt/create the kept session and quiet-connect
        // now (foreground start: pad/settings/tap), so the
        // first lock-screen tap is already warm.
        RemoteGraceChunk.instantTick(this, true);
        main.removeCallbacks(tick);
        main.postDelayed(tick, TICK_MS);
        RemoteGraceChunk.scheduleWatchdog(
                this, RemoteGraceChunk.WATCHDOG_MS);
        // CC: sticky while armed. Neel decides when it
        // ends; explicit disarm clears persisted armed
        // first, so sticky never resurrects a stop.
        return START_STICKY;
    }

    /** Android 15+ FGS timeout (shortService/dataSync/
     *  mediaProcessing caps). connectedDevice has no
     *  such cap — manifest type+permission verified CC;
     *  if this ever fires, log, keep armed, revive. */
    @Override public void onTimeout(int startId) {
        NexLog.note("remote", "instant service onTimeout");
        if (RemoteGraceChunk.persistedArmed(this)) {
            RemoteGraceChunk.scheduleWatchdog(this, 15000L);
        }
        stopSelf();
    }

    /** Recents swipe-away: disarm completely (pairing
     *  kept). Minimize/lock never reaches here. CD: a
     *  system-removed widget-trampoline task is NOT a
     *  swipe — stay foreground/armed, watchdog revives
     *  if the process is reclaimed too. */
    @Override public void onTaskRemoved(Intent rootIntent) {
        boolean disarmed = RemoteGraceChunk.onTaskRemoved(
                this, rootIntent);
        if (disarmed) stopSelf();
        super.onTaskRemoved(rootIntent);
    }

    @Override public void onDestroy() {
        NexLog.note("remote", "instant service destroy"
                + " persistedArmed="
                + RemoteGraceChunk.persistedArmed(this));
        if (RemoteGraceChunk.persistedArmed(this)) {
            // Unexpected destroy while armed: sooner revive.
            RemoteGraceChunk.scheduleWatchdog(this, 60_000L);
        }
        running = false;
        main.removeCallbacks(tick);
        if (screenOn != null) {
            try { unregisterReceiver(screenOn); }
            catch (Exception ignored) {}
            screenOn = null;
        }
        if (foreground) {
            // CA/CB: notification goes with the service,
            // always. No plain repost on destroy — Stop,
            // toggle-off, slide, Back and gate-close all
            // end with nothing in the shade.
            try {
                stopForeground(STOP_FOREGROUND_REMOVE);
            } catch (Exception ignored) {}
            foreground = false;
        }
        super.onDestroy();
    }

    /** Screen-on is the pre-warm moment: quiet reconnect
     *  before the user even reaches the notification. */
    private void registerScreenOn() {
        if (screenOn != null) return;
        screenOn = new BroadcastReceiver() {
            @Override public void onReceive(Context c,
                                            Intent i) {
                RemoteGraceChunk.instantTick(c, true);
            }
        };
        try {
            registerReceiver(screenOn,
                    new IntentFilter(Intent.ACTION_SCREEN_ON));
        } catch (Exception ignored) {
            screenOn = null;
        }
    }
}
