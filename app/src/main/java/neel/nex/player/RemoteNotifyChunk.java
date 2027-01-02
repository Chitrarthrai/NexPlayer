package neel.nex.player;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.PowerManager;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.widget.RemoteViews;

import android.support.v4.media.MediaMetadataCompat;
import android.support.v4.media.session.MediaSessionCompat;
import android.support.v4.media.session.PlaybackStateCompat;

import androidx.core.app.NotificationCompat;
import androidx.media.app.NotificationCompat.MediaStyle;

/**
 * CA/CB: minimal Instant Media Control notification +
 * armed command sender. The Remote Notification
 * toggle/plain form is removed; Power/Play-Pause/Mute
 * buttons STAY on the armed Instant notification
 * (Neel: fast/double tap registers perfectly), no plain disconnected
 * notification, no parked lease, no one-shot/probe/
 * settle delay path. What remains is the mandatory
 * FGS disclosure notification while the pad session
 * is armed (Ricca half strips it to status + Stop),
 * plus explicit commands that ride the armed (or
 * pad-foreground) session only: QS/widget open the
 * pad, they never arm independently. Instant off
 * refuses background commands honestly instead of
 * promising cold speed.
 * Slide/Stop disarms, pairing kept (BZ). Android 13+
 * "1 app is active" chip remains while armed; it
 * cannot be hidden legitimately. Host never reaches
 * intents, notifications or logs (SHA-256 tag only).
 */
final class RemoteNotifyChunk {

    static final String ACTION_KEY =
            "neel.nex.player.REMOTE_NOTIFY_KEY";
    static final String ACTION_DISMISS =
            "neel.nex.player.REMOTE_NOTIFY_DISMISS";
    static final String ACTION_STOP_INSTANT =
            "neel.nex.player.REMOTE_STOP_INSTANT";
    static final String EXTRA_KEY = "remote_notify_key";

    private static final String CHANNEL_ID = "remote_session_v2";
    /** AG <=11: fresh id so the silent settings below are
     *  the ones the channel is born with (channel sound /
     *  vibration cannot be changed after creation). */
    private static final String CHANNEL_ID_AG = "remote_session_ag";
    /** BW: fresh id if the AG channel itself was left below
     *  default importance (user/OS) on any version. */
    private static final String CHANNEL_ID_BW = "remote_session_bw";
    static final int NOTIF_ID = 0x524d54; // "RMT"
    private static final String PREFS = "remote_notify";
    private static final String KEY_TV_TAG = "tv_tag";
    private static final String KEY_TV_LABEL = "tv_label";
    private static final String KEY_DISMISSED = "dismissed";
    /** Bounded burst locks for an explicit background
     *  press (QS/widget) while the armed session
     *  reconnects. Released on schedule, never held
     *  continuously; armed idle holds no locks. */
    private static final long LOCK_BURST_MS = 75_000L; // CZ covers pending intent TTL
    /** Monotonic tap sequence: every notification
     *  button delivery gets the next value atomically
     *  at enqueue, so fast/double taps are distinct
     *  FIFO commands, never merged. Receiver contract
     *  in NOTES-CACB. */
    private static final java.util.concurrent.atomic
            .AtomicLong tapSeq =
            new java.util.concurrent.atomic.AtomicLong();
    private static MediaSessionCompat mediaSession;
    private static final Handler main =
            new Handler(Looper.getMainLooper());
    /** Cached large icon: decoding on every repost was
     *  pure waste on the tap-adjacent path. */
    private static Bitmap largeIcon;
    /** Honest Power notice: a held second Power tap
     *  that never got fresh TV state is shown on the
     *  notification, never silently dropped. */
    private static volatile boolean powerNotice;
    private static PowerManager.WakeLock burstWakeLock;
    private static WifiManager.WifiLock burstWifiLock;
    private static long lockBurstStartedElapsed;
    private static RemoteUiChunk.Controller lockBurstOwner;
    private static final Runnable releaseBurstLocks =
            () -> releaseBurstLocks();

    private RemoteNotifyChunk() {}

    /** Sleep fire waits (bounded) while an armed
     *  command session is still connecting. */
    static boolean commandActive() {
        RemoteUiChunk.Controller c =
                RemoteGraceChunk.retainedController();
        return RemoteGraceChunk.armed() && c != null
                && !c.isShutdown()
                && c.isConnectingOrConnected()
                && !c.isConnected();
    }

    static boolean allowedKey(int key) {
        return key == RemoteUiChunk.KEY_POWER
                || key == RemoteUiChunk.KEY_PLAY_PAUSE
                || key == RemoteUiChunk.KEY_MUTE;
    }

    // ---- notification -------------------------------------------

    /** Remember + show for this TV (pad opened / paused).
     *  A user dismissal sticks until the pad opens again. */
    static void show(Context ctx, RemoteStoreChunk.Tv tv,
                     boolean clearDismissed) {
        if (ctx == null || tv == null) return;
        // Only an armed Instant session has a
        // notification. Pad-open clearDismissed is the
        // explicit re-arm; minimize passes false so a
        // slide dismissal sticks and never resurrects.
        if (!instantEnabled(ctx)
                || !RemoteGraceChunk.armed()) return;
        Context app = ctx.getApplicationContext();
        SharedPreferences sp = prefs(app);
        SharedPreferences.Editor e = sp.edit()
                .putString(KEY_TV_TAG,
                        RemoteIdentityChunk.hostTag(tv.host))
                .putString(KEY_TV_LABEL, tv.label());
        if (clearDismissed) e.remove(KEY_DISMISSED);
        e.apply();
        if (!clearDismissed && sp.getBoolean(KEY_DISMISSED, false)) {
            return;
        }
        post(app, tv.label(), 0);
        RemoteInstantService.startIfEnabled(app);
    }

    static void cancel(Context ctx) {
        if (ctx == null) return;
        powerNotice = false;
        main.removeCallbacks(releaseBurstLocks);
        releaseBurstLocks();
        RemoteInstantService.stop(ctx, false);
        NotificationManager nm = manager(ctx);
        if (nm != null) nm.cancel(NOTIF_ID);
        if (mediaSession != null) {
            mediaSession.setActive(false);
            mediaSession.release();
            mediaSession = null;
        }
    }

    /** AA: <=12 MediaStyle (system control icons). Pure. */
    static boolean useMediaStyle(int sdk) {
        return sdk < 33;
    }

    /** BW: permanent silent (AG) form on every version —
     *  the silent/dismissible/paused form was buried on
     *  Android 12+ too, not only <=11. Pure. */
    static boolean permanentSilent(int sdk) {
        return sdk >= 24;
    }

    private static MediaSessionCompat session(Context app,
                                              String name,
                                              boolean ag) {
        if (mediaSession == null) {
            mediaSession =
                    new MediaSessionCompat(app, "NexRemote");
            mediaSession.setFlags(
                    MediaSessionCompat.FLAG_HANDLES_MEDIA_BUTTONS
                    | MediaSessionCompat
                            .FLAG_HANDLES_TRANSPORT_CONTROLS);
        }
        mediaSession.setMetadata(new MediaMetadataCompat.Builder()
                .putString(MediaMetadataCompat.METADATA_KEY_TITLE,
                        name)
                .putString(MediaMetadataCompat.METADATA_KEY_ARTIST,
                        "NexRemote")
                .build());
        mediaSession.setPlaybackState(
                new PlaybackStateCompat.Builder()
                .setActions(PlaybackStateCompat.ACTION_PLAY
                        | PlaybackStateCompat.ACTION_PAUSE
                        | PlaybackStateCompat.ACTION_PLAY_PAUSE)
                .setState(ag
                        ? PlaybackStateCompat.STATE_PLAYING
                        : PlaybackStateCompat.STATE_PAUSED,
                        0, ag ? 1f : 0f)
                .build());
        mediaSession.setActive(true);
        return mediaSession;
    }

    static void onDismissed(Context ctx) {
        // BZ: sliding away only marks dismissed + stops
        // session/FGS via Grace contract. It must never
        // forget/unpair/wipe pairing, pin or identity.
        prefs(ctx).edit().putBoolean(KEY_DISMISSED, true).apply();
        RemoteGraceChunk.onNotificationDismissed(ctx);
        NexLog.note("remote",
                "notification dismissed, pairing kept");
    }

    /** N: "Neel's TV." — name only, one full stop. Pure. */
    static String displayName(String label) {
        String name = label == null ? "" : label.trim();
        if (name.isEmpty()) name = "TV";
        return name.endsWith(".") ? name : name + ".";
    }

    static final String EMOJI_POWER = "⚡";
    static final String EMOJI_PLAY = "▶️";
    static final String EMOJI_MUTE = "🔇";

    private static PendingIntent keyIntent(
            Context app, int key, int req) {
        Intent i = new Intent(app, RemoteActionReceiver.class);
        i.setAction(ACTION_KEY);
        i.putExtra(EXTRA_KEY, key);
        return PendingIntent.getBroadcast(app, 0x524d55 + req, i,
                PendingIntent.FLAG_UPDATE_CURRENT
                        | PendingIntent.FLAG_IMMUTABLE);
    }

    private static PendingIntent stopIntent(Context app) {
        Intent i = new Intent(app, RemoteActionReceiver.class);
        i.setAction(ACTION_STOP_INSTANT);
        return PendingIntent.getBroadcast(app, 0x524d5a, i,
                PendingIntent.FLAG_UPDATE_CURRENT
                        | PendingIntent.FLAG_IMMUTABLE);
    }

    /** BY: notification for the Keep-ready FGS — same
     *  notification, same id; the service owns it while
     *  running instead of a second shade entry. */
    static Notification buildForService(Context ctx) {
        Context app = ctx.getApplicationContext();
        if (!instantPrefOn(app)) return null;
        if (!RemoteGraceChunk.armed()
                && !RemoteGraceChunk.restoreArmedIfNeeded(app)) {
            return null;
        }
        RemoteStoreChunk.Tv tv = RemoteGraceChunk.armedTv();
        if (tv == null) tv = lastTv(app);
        if (tv == null) return null;
        return build(app, tv.label(), 0, false);
    }

    /** CC raw toggle only, no remote-tab gate: survival
     *  paths distinguish explicit toggle-off from a
     *  transient gate flicker (Facebook/minimize kill). */
    static boolean instantPrefOn(Context ctx) {
        if (ctx == null) return false;
        return new Prefs(ctx.getApplicationContext())
                .instantMediaControl();
    }

    /** CC: shade entry vanished while armed (OEM cleanup)
     *  — repost. User slide disarms + clears persisted
     *  armed first, so this never resurrects a dismissal. */
    static void ensurePosted(Context ctx,
                             RemoteStoreChunk.Tv tv) {
        if (ctx == null || tv == null
                || !RemoteGraceChunk.armed()) return;
        Context app = ctx.getApplicationContext();
        if (prefs(app).getBoolean(KEY_DISMISSED, false)) return;
        NotificationManager nm = manager(app);
        if (nm == null) return;
        try {
            for (android.service.notification
                    .StatusBarNotification sbn
                    : nm.getActiveNotifications()) {
                if (sbn.getId() == NOTIF_ID) return;
            }
        } catch (Exception ignored) { return; }
        NexLog.note("remote", "instant notification repost");
        post(app, tv.label(), 0);
    }

    /** One toggle only: Instant Media Control, same
     *  stored key as old Keep-ready (on stays on,
     *  notification-only on -> off, fresh off). */
    static boolean instantEnabled(Context ctx) {
        Prefs p = new Prefs(ctx.getApplicationContext());
        return p.instantMediaControl()
                && BottomNav.remoteTabShown(ctx);
    }

    /** Held Power tap expired without fresh TV state:
     *  say so on the armed notification (bounded,
     *  honest, no blind toggle). Next tap clears it. */
    static void onPowerTapExpired(Context ctx) {
        if (ctx == null || !RemoteGraceChunk.armed()) return;
        powerNotice = true;
        RemoteStoreChunk.Tv tv = lastTv(ctx);
        if (tv != null) post(ctx.getApplicationContext(),
                tv.label(), 0);
    }

    private static void post(Context app, String label,
                             int dimKey) {
        Notification n = build(app, label, dimKey, false);
        if (n == null) return;
        NotificationManager nm = manager(app);
        if (nm == null) return;
        String kind = useMediaStyle(Build.VERSION.SDK_INT)
                ? "mediastyle" : "custom";
        if (!notifyLogged(app, nm, n, kind)
                && "custom".equals(kind)) {
            Notification fb = build(app, label, dimKey, true);
            if (fb != null) {
                notifyLogged(app, nm, fb, "emoji-fallback");
            }
        }
    }

    private static Notification build(Context app, String label,
                             int dimKey, boolean forceEmoji) {
        // Instant off / disarmed = never visible.
        if (!instantPrefOn(app)
                || !RemoteGraceChunk.armed()) {
            return null;
        }
        // CC keep-alive: remote-tab flicker must not kill
        // an armed notification. Explicit Remote-off
        // teardown disarms itself; build refusal here was
        // a Facebook/minimize kill candidate.
        if (!BottomNav.remoteTabShown(app)) {
            NexLog.note("remote",
                    "instant build remoteTab keep-alive");
        }
        ProfileLock.init(app);
        if (ProfileLock.on()) {
            NexLog.survived("remote notification gate",
                    new IllegalStateException("profile on"));
            return null;
        }
        NotificationManager nm = manager(app);
        if (nm == null) return null;
        // BW: 13+ POST_NOTIFICATIONS denied = notify() is
        // silently dropped by the OS forever. Log the real
        // refusal; re-asking lives on the Settings toggle
        // route (onRemoteNotifEnabled), never a nag here.
        if (Build.VERSION.SDK_INT >= 33
                && app.checkSelfPermission(
                        android.Manifest.permission
                                .POST_NOTIFICATIONS)
                        != android.content.pm.PackageManager
                                .PERMISSION_GRANTED) {
            NexLog.survived("remote notification gate",
                    new IllegalStateException(
                            "POST_NOTIFICATIONS denied"));
            return null;
        }
        boolean ag = permanentSilent(Build.VERSION.SDK_INT);
        String channelId = ensureChannel(app, nm);
        String name = displayName(label);
        Intent open = new Intent(app, RemoteActivity.class);
        open.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                | Intent.FLAG_ACTIVITY_SINGLE_TOP
                | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT
                | PendingIntent.FLAG_IMMUTABLE;
        Intent dismiss = new Intent(app, RemoteActionReceiver.class);
        dismiss.setAction(ACTION_DISMISS);
        NotificationCompat.Builder b =
                new NotificationCompat.Builder(app, channelId)
                .setSmallIcon(R.drawable.ic_remote_notif_small)
                // BQ: compact/lock form carries no TV name
                // text at all; expanded view shows it.
                .setContentTitle("NexRemote")
                .setContentIntent(PendingIntent.getActivity(
                        app, 0x524d55, open, flags))
                .setDeleteIntent(PendingIntent.getBroadcast(
                        app, 0x524d59, dismiss, flags))
                .setOngoing(ag)
                .setAutoCancel(false)
                .setOnlyAlertOnce(true)
                .setShowWhen(false)
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                .setCategory(ag
                        ? NotificationCompat.CATEGORY_TRANSPORT
                        : NotificationCompat.CATEGORY_STATUS)
                .setPriority(NotificationCompat.PRIORITY_DEFAULT)
                // AG: not builder-silent (that demotes it on
                // <=11); the AG channel itself has no sound
                // or vibration, so it stays silent.
                .setSilent(!ag);
        if (powerNotice) {
            b.setContentText(app.getString(
                    R.string.remote_power_unconfirmed));
        }
        if (largeIcon == null) {
            largeIcon = BitmapFactory.decodeResource(
                    app.getResources(),
                    R.mipmap.ic_launcher_nexremote);
        }
        if (largeIcon != null) b.setLargeIcon(largeIcon);
        if (useMediaStyle(Build.VERSION.SDK_INT)) {
            // AA <=12: system-drawn control icons, no
            // RemoteViews to silently reject.
            b.addAction(R.drawable.ic_remote_notif_power,
                            "Power", keyIntent(app,
                                    RemoteUiChunk.KEY_POWER, 1))
                    .addAction(R.drawable.ic_remote_notif_play,
                            "Play or pause", keyIntent(app,
                                    RemoteUiChunk.KEY_PLAY_PAUSE, 2))
                    .addAction(R.drawable.ic_remote_notif_mute,
                            "Mute or unmute", keyIntent(app,
                                    RemoteUiChunk.KEY_MUTE, 3))
                    .setStyle(new MediaStyle()
                            .setMediaSession(
                                    session(app, "NexRemote", ag)
                                            .getSessionToken())
                            .setShowActionsInCompactView(0, 1, 2));
            if (instantEnabled(app)) {
                b.addAction(R.drawable.ic_remote_notif_small,
                        app.getString(
                                R.string.remote_keep_ready_stop),
                        stopIntent(app));
            }
            return b.build();
        }
        if (forceEmoji) {
            // Never vanish: emoji form is the floor.
            addEmojiActions(app, b);
            if (instantEnabled(app)) {
                b.addAction(R.drawable.ic_remote_notif_small,
                        app.getString(
                                R.string.remote_keep_ready_stop),
                        stopIntent(app));
            }
            return b.build();
        }
        b.setStyle(new NotificationCompat.DecoratedCustomViewStyle());
        b.setCustomContentView(customViews(app,
                        R.layout.remote_notification_compact,
                        null, dimKey))
                .setCustomBigContentView(customViews(app,
                        R.layout.remote_notification_big,
                        name, dimKey));
        if (instantEnabled(app)) {
            // Expanded-only Stop (compact custom view has
            // no action row); turns Instant Media
            // Control off; nothing stays behind.
            b.addAction(R.drawable.ic_remote_notif_small,
                    app.getString(
                            R.string.remote_keep_ready_stop),
                    stopIntent(app));
        }
        return b.build();
    }

    private static void addEmojiActions(Context app,
            NotificationCompat.Builder b) {
        b.addAction(R.drawable.ic_remote_notif_small,
                        EMOJI_POWER,
                        keyIntent(app, RemoteUiChunk.KEY_POWER, 1))
                .addAction(R.drawable.ic_remote_notif_small,
                        EMOJI_PLAY,
                        keyIntent(app, RemoteUiChunk.KEY_PLAY_PAUSE, 2))
                .addAction(R.drawable.ic_remote_notif_small,
                        EMOJI_MUTE,
                        keyIntent(app, RemoteUiChunk.KEY_MUTE, 3));
    }

    private static RemoteViews customViews(Context app,
            int layout, String name, int dimKey) {
        RemoteViews v = new RemoteViews(
                app.getPackageName(), layout);
        // BQ: compact layout has no title view at all.
        if (name != null) {
            v.setTextViewText(R.id.remoteNotifTitle, name);
        }
        bindButton(app, v, R.id.remoteNotifPower,
                RemoteUiChunk.KEY_POWER, dimKey, 1);
        bindButton(app, v, R.id.remoteNotifPlayPause,
                RemoteUiChunk.KEY_PLAY_PAUSE, dimKey, 2);
        bindButton(app, v, R.id.remoteNotifMute,
                RemoteUiChunk.KEY_MUTE, dimKey, 3);
        return v;
    }

    private static void bindButton(Context app, RemoteViews v,
            int viewId, int key, int dimKey, int req) {
        v.setOnClickPendingIntent(viewId, keyIntent(app, key, req));
        v.setFloat(viewId, "setAlpha",
                key == dimKey ? 0.3f : 1f);
    }

    private static boolean notifyLogged(Context app,
            NotificationManager nm, Notification n, String kind) {
        try {
            nm.notify(NOTIF_ID, n);
            return true;
        } catch (Exception e) {
            NexLog.survived("remote notification " + kind
                    + " sdk=" + Build.VERSION.SDK_INT, e);
            return false;
        }
    }

    /** O: a channel the user/OS left at NONE/LOW hides the
     *  notification while app notifications look "on". Move
     *  to a fresh v3 channel then; log importance (no label,
     *  no host) so a device log tells the truth. */
    static String ensureChannel(Context app,
                                        NotificationManager nm) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            return CHANNEL_ID;
        }
        // BW: AG silent-born channel on every version. If
        // it was left below default importance, move once
        // to the fresh BW id (same escape O gave v2 -> v3).
        NotificationChannel agExisting =
                nm.getNotificationChannel(CHANNEL_ID_AG);
        if (agExisting != null && agExisting.getImportance()
                < NotificationManager.IMPORTANCE_DEFAULT) {
            NexLog.survived("remote notification channel",
                    new IllegalStateException("ag importance="
                            + agExisting.getImportance()));
            createAgChannel(app, nm, CHANNEL_ID_BW);
            return CHANNEL_ID_BW;
        }
        createAgChannel(app, nm, CHANNEL_ID_AG);
        return CHANNEL_ID_AG;
    }

    /** AG/BW channel: default importance (not demoted),
     *  but born silent — no sound, no vibration, public
     *  on the lock screen. */
    private static void createAgChannel(Context app,
            NotificationManager nm, String id) {
        NotificationChannel ch = new NotificationChannel(
                id,
                app.getString(R.string.remote_grace_channel),
                NotificationManager.IMPORTANCE_DEFAULT);
        ch.setDescription(app.getString(
                R.string.remote_grace_channel_desc));
        ch.setSound(null, null);
        ch.enableVibration(false);
        ch.setShowBadge(false);
        ch.setLockscreenVisibility(
                Notification.VISIBILITY_PUBLIC);
        nm.createNotificationChannel(ch);
    }

    private static NotificationManager manager(Context ctx) {
        return (NotificationManager) ctx.getApplicationContext()
                .getSystemService(Context.NOTIFICATION_SERVICE);
    }

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getApplicationContext()
                .getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    /** Last TV the notification described, if still paired. */
    static RemoteStoreChunk.Tv lastTv(Context ctx) {
        String tag = prefs(ctx).getString(KEY_TV_TAG, "");
        if (tag == null || tag.isEmpty()) return null;
        for (RemoteStoreChunk.Tv tv : RemoteStoreChunk.list(ctx)) {
            if (tag.equals(RemoteIdentityChunk.hostTag(tv.host))) {
                return tv;
            }
        }
        return null;
    }

    // ---- armed command sender ---------------------------

    /**
     * Explicit notification/list key. Armed or pad-
     * foreground session only: queue/send on it
     * exactly like a pad press (Power keeps evidence-
     * based toggle semantics, never blind). This
     * never arms: QS/widget open the pad instead, and
     * a disarmed/background press is refused honestly
     * — no cold one-shot promise. {@code done} runs
     * on main once the key is accepted/refused.
     */
    static boolean sendKeyCommand(Context ctx,
            RemoteStoreChunk.Tv tv, int key,
            Runnable done) {
        if (ctx == null || tv == null || !allowedKey(key)) {
            return false;
        }
        Context app = ctx.getApplicationContext();
        if (!BottomNav.remoteTabShown(app)) return false;
        ProfileLock.init(app);
        if (ProfileLock.on()) return false;
        RemoteStoreChunk.Tv target = null;
        for (RemoteStoreChunk.Tv paired
                : RemoteStoreChunk.list(app)) {
            if (paired.host.equals(tv.host)
                    && paired.pin.equals(tv.pin)) {
                target = paired;
                break;
            }
        }
        if (target == null) return false;
        final RemoteStoreChunk.Tv t = target;
        Runnable send = () -> {
            boolean ok = sendArmed(app, t, key);
            if (done != null) done.run();
            if (!ok) {
                NexLog.note("remote",
                        "instant command refused key=" + key);
            }
        };
        if (Looper.myLooper() == Looper.getMainLooper()) {
            send.run();
        } else {
            main.post(send);
        }
        return true;
    }

    private static boolean sendArmed(Context app,
            RemoteStoreChunk.Tv tv, int key) {
        RemoteUiChunk.Controller retained =
                RemoteGraceChunk.retainedController();
        boolean live = retained != null
                && !retained.isShutdown()
                && RemoteGraceChunk.sessionWantedFor(
                        retained, tv.host)
                && (RemoteGraceChunk.padForeground()
                        || RemoteGraceChunk.armed());
        if (!live) return false;
        powerNotice = false;
        if (!RemoteGraceChunk.padForeground()
                && retained
                        .explicitPressNeedsBurstLocks()) {
            // CY burst locks whenever background press
            // may queue/reconnect/wake (suspect/screen-off
            // included), bounded release ready/expiry.
            acquireBurstLocks(app, retained);
        }
        long seq = tapSeq.incrementAndGet();
        boolean ok;
        if (key == RemoteUiChunk.KEY_POWER) {
            ok = retained.sendPowerToggleExact(seq);
        } else {
            retained.skipWakeSettleOnce();
            ok = retained.sendKeyExact(key, seq);
        }
        NexLog.note("remote", "notification tap key="
                + key + " seq=" + seq + " ok=" + ok);
        if (RemoteGraceChunk.armed()) {
            RemoteInstantService.startIfEnabled(app);
        }
        return ok;
    }

    private static void acquireBurstLocks(Context app,
            RemoteUiChunk.Controller owner) {
        lockBurstOwner = owner;
        if (lockBurstStartedElapsed == 0L) {
            lockBurstStartedElapsed =
                    SystemClock.elapsedRealtime();
        }
        try {
            if (burstWakeLock == null
                    || !burstWakeLock.isHeld()) {
                PowerManager pm = (PowerManager)
                        app.getSystemService(
                                Context.POWER_SERVICE);
                if (pm != null) {
                    burstWakeLock = pm.newWakeLock(
                            PowerManager.PARTIAL_WAKE_LOCK,
                            "NexPlayer:InstantRemote");
                    burstWakeLock.setReferenceCounted(false);
                    burstWakeLock.acquire(LOCK_BURST_MS);
                }
            }
        } catch (RuntimeException ignored) {
            burstWakeLock = null;
        }
        try {
            if (burstWifiLock == null
                    || !burstWifiLock.isHeld()) {
                WifiManager wm = (WifiManager)
                        app.getSystemService(
                                Context.WIFI_SERVICE);
                if (wm != null) {
                    int mode = Build.VERSION.SDK_INT >= 29
                            ? WifiManager
                                    .WIFI_MODE_FULL_LOW_LATENCY
                            : WifiManager
                                    .WIFI_MODE_FULL_HIGH_PERF;
                    burstWifiLock = wm.createWifiLock(
                            mode, "NexPlayer:InstantRemote");
                    burstWifiLock.setReferenceCounted(false);
                    burstWifiLock.acquire();
                }
            }
        } catch (RuntimeException ignored) {
            burstWifiLock = null;
        }
        main.removeCallbacks(releaseBurstLocks);
        main.postDelayed(releaseBurstLocks, LOCK_BURST_MS);
    }

    private static void releaseBurstLocks() {
        long held = lockBurstStartedElapsed > 0L
                ? SystemClock.elapsedRealtime()
                        - lockBurstStartedElapsed
                : 0L;
        if (lockBurstOwner != null && held > 0L) {
            lockBurstOwner.noteLockBurst(held);
            NexLog.note("remote",
                    lockBurstOwner.batteryLine());
        }
        lockBurstStartedElapsed = 0L;
        lockBurstOwner = null;
        try {
            if (burstWifiLock != null
                    && burstWifiLock.isHeld()) {
                burstWifiLock.release();
            }
        } catch (RuntimeException ignored) {}
        burstWifiLock = null;
        try {
            if (burstWakeLock != null
                    && burstWakeLock.isHeld()) {
                burstWakeLock.release();
            }
        } catch (RuntimeException ignored) {}
        burstWakeLock = null;
    }
}
