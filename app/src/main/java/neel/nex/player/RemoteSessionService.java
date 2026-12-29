package neel.nex.player;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;

import androidx.core.app.NotificationCompat;
import androidx.core.app.ServiceCompat;

/**
 * TV Remote grace foreground service (connectedDevice type).
 *
 * Started by RemoteGraceChunk when the pad opens — while the
 * activity is unambiguously foreground, because an FGS start
 * from onStop can be refused on Android 12+ — and kept for
 * the pad session plus a 12-minute grace window after the
 * activity stops, so the process (and with it the retained
 * controller's socket/retry/rediscovery) survives and return
 * is instant. It owns no session state itself: RemoteGraceChunk
 * holds the controller/TV/deadline, this service only keeps
 * the process foreground, shows the tap-to-return
 * notification, and heartbeats the validity check that ends
 * grace on expiry, toggle-off, or unpair.
 *
 * Android 14: manifest declares foregroundServiceType=
 * connectedDevice and FOREGROUND_SERVICE_CONNECTED_DEVICE;
 * startForeground passes the matching type. The type's
 * prerequisite permission is already satisfied by the
 * declared CHANGE_WIFI_MULTICAST_STATE (Cast discovery).
 * Notification is low-importance, ongoing, shows the TV's
 * display label only — never its address — and tapping it
 * returns to RemoteActivity (which adopts the retained
 * session). If POST_NOTIFICATIONS is denied the notification
 * is hidden by the system but the service still runs; no
 * permission is requested for this.
 *
 * START_NOT_STICKY: if the process dies the retained session
 * dies with it, so there is nothing to resurrect.
 */
public class RemoteSessionService extends Service {

    static final String EXTRA_TV_LABEL = "remote_tv_label";
    static final String EXTRA_GEN = "remote_service_gen";
    static final String ACTION_KEY = "neel.nex.player.REMOTE_KEY";
    static final String EXTRA_KEY = "remote_key";

    private static final String CHANNEL_ID = "remote_session";
    private static final int NOTIF_ID = 0x524d54; // "RMT"
    private static final int REQ_CONTENT = 0x524d55;
    /** Validity heartbeat: bounds how long toggle-off/unpair
     *  can leave the service up if the pref listener is ever
     *  missed, and how late grace expiry can run. */
    private static final long TICK_MS = 15_000L;

    private final Handler main = new Handler(Looper.getMainLooper());
    private NotificationManager notificationManager;
    private SharedPreferences prefs;
    private int gen;
    private String tvLabel = "";

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            if (!RemoteGraceChunk.checkAlive(
                    RemoteSessionService.this)) {
                stopSelf();
                return;
            }
            main.postDelayed(this, TICK_MS);
        }
    };

    /**
     * Toggle-off flips show_remote_tab AFTER shutdownActive()
     * and the store wipe (BottomNav.setRemoteTabShown), so
     * this listener is the prompt stop path; the tick's
     * checkAlive() (toggle + paired + not-shutdown) is the
     * backstop. Key string mirrors PrefsKeysChunk
     * .KEY_REMOTE_TAB — read here so the service needs no
     * Prefs instance of its own.
     */
    private final SharedPreferences
            .OnSharedPreferenceChangeListener prefListener =
            (sp, key) -> {
                if (PrefsKeysChunk.KEY_REMOTE_TAB.equals(key)
                        && !BottomNav.remoteTabShown(this)) {
                    main.post(() -> {
                        if (!RemoteGraceChunk.checkAlive(this)) {
                            stopSelf();
                        }
                    });
                }
            };

    @Override public void onCreate() {
        super.onCreate();
        notificationManager = (NotificationManager)
                getSystemService(Context.NOTIFICATION_SERVICE);
        createNotificationChannel();
        prefs = getSharedPreferences(PrefsKeysChunk.NAME,
                Context.MODE_PRIVATE);
        prefs.registerOnSharedPreferenceChangeListener(prefListener);
    }

    @Override public int onStartCommand(Intent intent, int flags,
                                        int startId) {
        if (intent != null && ACTION_KEY.equals(intent.getAction())) {
            RemoteGraceChunk.sendRetainedKey(
                    intent.getIntExtra(EXTRA_KEY, 0));
        }
        if (intent != null) {
            String label = intent.getStringExtra(EXTRA_TV_LABEL);
            if (label != null && !label.isEmpty()) tvLabel = label;
            gen = intent.getIntExtra(EXTRA_GEN, gen);
        }
        // Always promote first: a startForegroundService()
        // caller is owed a startForeground() within the system
        // window even if the holder was already cleared by a
        // racing pad-close, in which case we stop right after.
        goForeground(buildNotification());
        if (!RemoteGraceChunk.checkAlive(this)) {
            stopSelf();
            return START_NOT_STICKY;
        }
        main.removeCallbacks(tick);
        main.postDelayed(tick, TICK_MS);
        return START_NOT_STICKY;
    }

    @Override public void onDestroy() {
        main.removeCallbacks(tick);
        if (prefs != null) {
            prefs.unregisterOnSharedPreferenceChangeListener(
                    prefListener);
        }
        RemoteGraceChunk.onServiceDestroyed(gen);
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent intent) {
        return null;
    }

    // onTaskRemoved is deliberately not overridden: swiping
    // the task away during grace leaves the FGS + notification
    // as the way back to the pad, bounded by the same
    // 12-minute deadline. Closing the pad, toggle-off, unpair
    // and expiry are the stop paths.

    private void createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                && notificationManager != null) {
            NotificationChannel ch = new NotificationChannel(
                    CHANNEL_ID,
                    getString(R.string.remote_grace_channel),
                    NotificationManager.IMPORTANCE_LOW);
            ch.setDescription(getString(
                    R.string.remote_grace_channel_desc));
            ch.setShowBadge(false);
            notificationManager.createNotificationChannel(ch);
        }
    }

    private PendingIntent contentIntent() {
        Intent i = new Intent(this, RemoteActivity.class);
        // Return to the existing pad instance when there is
        // one (it adopts/cancels grace in onStart); create it
        // fresh after task removal/destroy (it adopts the
        // retained session in onCreate and reopens the pad).
        i.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                | Intent.FLAG_ACTIVITY_CLEAR_TOP
                | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            flags |= PendingIntent.FLAG_IMMUTABLE;
        }
        return PendingIntent.getActivity(this, REQ_CONTENT, i, flags);
    }

    private PendingIntent keyIntent(int key, int req) {
        Intent i = new Intent(this, RemoteSessionService.class);
        i.setAction(ACTION_KEY);
        i.putExtra(EXTRA_KEY, key);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            flags |= PendingIntent.FLAG_IMMUTABLE;
        }
        return PendingIntent.getService(this, REQ_CONTENT + req, i, flags);
    }

    private Notification buildNotification() {
        String text = tvLabel.isEmpty()
                ? getString(R.string.remote_grace_notif_text_generic)
                : getString(R.string.remote_grace_notif_text, tvLabel);
        return new NotificationCompat.Builder(this, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_remote)
                .setContentTitle(
                        getString(R.string.remote_grace_notif_title))
                .setContentText(text)
                .setContentIntent(contentIntent())
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setShowWhen(false)
                // TV label only, no address: safe on lock screen.
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                .setCategory(NotificationCompat.CATEGORY_SERVICE)
                .addAction(R.drawable.ic_remote_power,
                        getString(R.string.remote_power_desc),
                        keyIntent(RemoteUiChunk.KEY_POWER, 1))
                .addAction(R.drawable.ic_remote_vol_down,
                        getString(R.string.remote_vol_down_desc),
                        keyIntent(RemoteUiChunk.KEY_VOLUME_DOWN, 2))
                .addAction(R.drawable.ic_remote_vol_up,
                        getString(R.string.remote_vol_up_desc),
                        keyIntent(RemoteUiChunk.KEY_VOLUME_UP, 3))
                .build();
    }

    /** Promote with the connectedDevice type the manifest
     *  declares (required to match on Android 14; the type
     *  constant exists from API 29, plain startForeground
     *  below that — same pattern as TransferService). */
    private void goForeground(Notification n) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ServiceCompat.startForeground(this, NOTIF_ID, n,
                        android.content.pm.ServiceInfo
                                .FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE);
            } else {
                startForeground(NOTIF_ID, n);
            }
        } catch (Exception e) {
            // Stopped first / type refused: nothing to protect
            // beyond what checkAlive() decides next; grace
            // simply will not keep the process alive.
            NexLog.note("remote", "grace foreground refused: "
                    + e.getClass().getSimpleName());
        }
    }
}
