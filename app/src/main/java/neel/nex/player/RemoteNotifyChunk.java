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
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.widget.RemoteViews;

import android.support.v4.media.MediaMetadataCompat;
import android.support.v4.media.session.MediaSessionCompat;
import android.support.v4.media.session.PlaybackStateCompat;

import androidx.core.app.NotificationCompat;
import androidx.media.app.NotificationCompat.MediaStyle;

/**
 * A/G: TV Remote plain notification + one-shot key sender.
 *
 * No foreground service (G): nothing keeps the process alive
 * and Android shows no "1 app is active" chip. The
 * notification is an ordinary dismissible notification
 * with three actions only: Power, Play/Pause, Mute/Unmute.
 * AA: Android <=12 Google's way — MediaSession +
 * MediaStyle, system draws Power/Play/Mute control icons
 * (custom PNG form silently vanished on Android 11, no
 * fallback ever fired). Android 13+ unchanged 7.8.4
 * custom RemoteViews (big centred icons, tap fade);
 * custom notify failure there falls back to emoji. AG:
 * Android <=11 only, that MediaStyle form is ongoing on a
 * fresh default-importance channel with sound/vibration
 * off, public on the lock screen, session PLAYING — the
 * silent/paused/dismissible form was demoted out of the
 * shade and off the lock screen there. Still no service,
 * so no "app is active" chip; pad close cancels. Android
 * 12+ is byte-for-byte the previous behaviour. Glyphs
 * never change with TV state (unknowable for other apps).
 *
 * A tap wakes + reconnects + acts + pauses again: the key
 * goes through a controller (the retained pad controller
 * when the process still holds it, else a fresh one-shot
 * controller for the last paired TV), queued with the same
 * wake/replay rule as a pad press (H), and the session is
 * disconnected once the key has landed or a bounded timeout
 * passes. Only the TV label reaches the notification; the
 * host is stored only as its SHA-256 tag in private prefs
 * and never in intents, notifications or logs.
 *
 * 7.7.9 form: DecoratedCustomViewStyle, TV name + buttons,
 * coral remote large-icon attempt, coral small icon. App
 * identity is not changed (M mode identity only).
 *
 * Gates: Q notification toggle on (same pref both modes),
 * Remote toggle on, no profile running; every tap also
 * TV still paired, key in the three-key allowlist.
 */
final class RemoteNotifyChunk {

    static final String ACTION_KEY =
            "neel.nex.player.REMOTE_NOTIFY_KEY";
    static final String ACTION_DISMISS =
            "neel.nex.player.REMOTE_NOTIFY_DISMISS";
    static final String EXTRA_KEY = "remote_notify_key";

    private static final String CHANNEL_ID = "remote_session_v2";
    private static final String CHANNEL_ID_V3 = "remote_session_v3";
    /** AG <=11: fresh id so the silent settings below are
     *  the ones the channel is born with (channel sound /
     *  vibration cannot be changed after creation). */
    private static final String CHANNEL_ID_AG = "remote_session_ag";
    private static final int NOTIF_ID = 0x524d54; // "RMT"
    private static final String PREFS = "remote_notify";
    private static final String KEY_TV_TAG = "tv_tag";
    private static final String KEY_TV_LABEL = "tv_label";
    private static final String KEY_DISMISSED = "dismissed";
    /** One-shot bound: wake + reconnect + land, then pause. */
    private static final long ONE_SHOT_TIMEOUT_MS = 45_000L;
    private static final long POLL_MS = 250L;
    private static final long SETTLE_MS = 900L;

    private static MediaSessionCompat mediaSession;
    private static final Handler main =
            new Handler(Looper.getMainLooper());
    // One-shot state, main-thread only.
    private static RemoteUiChunk.Controller oneShot;
    private static boolean oneShotOwns;
    private static long oneShotDeadline;
    private static int oneShotKey;
    private static boolean oneShotKeySent;
    private static long oneShotProbeUntil;
    private static Runnable oneShotDone;
    private static final Runnable oneShotPoll = new Runnable() {
        @Override public void run() { pollOneShot(); }
    };

    private RemoteNotifyChunk() {}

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
    }

    static void cancel(Context ctx) {
        if (ctx == null) return;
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

    /** AG: <=11 permanent silent form. Pure. */
    static boolean permanentSilent(int sdk) {
        return sdk <= 30;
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
        prefs(ctx).edit().putBoolean(KEY_DISMISSED, true).apply();
    }

    private static final long FADE_MS = 220L;

    /** Fade feedback: repost with the tapped button dimmed,
     *  then restore. The icon itself never changes. */
    static void fadeTap(Context ctx, int key) {
        Context app = ctx.getApplicationContext();
        String label = prefs(app).getString(KEY_TV_LABEL, "");
        final String l = label == null ? "" : label;
        post(app, l, key);
        main.postDelayed(() -> post(app, l, 0), FADE_MS);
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

    private static void post(Context app, String label,
                             int dimKey) {
        // Q gate: user toggle off = never visible, either mode.
        if (!new Prefs(app).remoteNotifEnabled()) {
            cancel(app);
            return;
        }
        // O gate: pad open / Remote Mode / Regular toggle all
        // funnel through remoteTabShown (mode-aware); log the
        // exact refusal instead of silently vanishing.
        if (!BottomNav.remoteTabShown(app)) {
            NexLog.survived("remote notification gate",
                    new IllegalStateException(
                            "remoteTabShown=false remoteMode="
                            + new Prefs(app).remoteMode()));
            return;
        }
        ProfileLock.init(app);
        if (ProfileLock.on()) {
            NexLog.survived("remote notification gate",
                    new IllegalStateException("profile on"));
            return;
        }
        NotificationManager nm = manager(app);
        if (nm == null) return;
        boolean ag = permanentSilent(Build.VERSION.SDK_INT);
        String channelId = ensureChannel(app, nm);
        String name = displayName(label);
        Intent open = new Intent(app, RemoteActivity.class);
        open.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                | Intent.FLAG_ACTIVITY_CLEAR_TOP
                | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT
                | PendingIntent.FLAG_IMMUTABLE;
        Intent dismiss = new Intent(app, RemoteActionReceiver.class);
        dismiss.setAction(ACTION_DISMISS);
        NotificationCompat.Builder b =
                new NotificationCompat.Builder(app, channelId)
                .setSmallIcon(R.drawable.ic_remote_notif_small)
                .setContentTitle(name)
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
        Bitmap large = BitmapFactory.decodeResource(
                app.getResources(), R.mipmap.ic_launcher_nexremote);
        if (large != null) b.setLargeIcon(large);
        if (useMediaStyle(Build.VERSION.SDK_INT)) {
            // AA <=12: system-drawn control icons, no
            // RemoteViews to silently reject.
            b.setContentText("NexRemote")
                    .addAction(R.drawable.ic_remote_notif_power,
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
                                    session(app, name, ag)
                                            .getSessionToken())
                            .setShowActionsInCompactView(0, 1, 2));
            notifyLogged(app, nm, b.build(), "mediastyle");
            return;
        }
        b.setStyle(new NotificationCompat.DecoratedCustomViewStyle());
        b.setCustomContentView(customViews(app,
                        R.layout.remote_notification_compact,
                        name, dimKey))
                .setCustomBigContentView(customViews(app,
                        R.layout.remote_notification_big,
                        name, dimKey));
        if (!notifyLogged(app, nm, b.build(), "custom")) {
            // Never vanish: emoji form is the floor.
            NotificationCompat.Builder fb =
                    new NotificationCompat.Builder(app, channelId)
                    .setSmallIcon(R.drawable.ic_remote_notif_small)
                    .setContentTitle(name)
                    .setContentIntent(PendingIntent.getActivity(
                            app, 0x524d55, open, flags))
                    .setDeleteIntent(PendingIntent.getBroadcast(
                            app, 0x524d59, dismiss, flags))
                    .setOngoing(false)
                    .setOnlyAlertOnce(true)
                    .setShowWhen(false)
                    .setSilent(true);
            addEmojiActions(app, fb);
            notifyLogged(app, nm, fb.build(), "emoji-fallback");
        }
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
        v.setTextViewText(R.id.remoteNotifTitle, name);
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
        if (permanentSilent(Build.VERSION.SDK_INT)) {
            createAgChannel(app, nm);
            return CHANNEL_ID_AG;
        }
        NotificationChannel existing =
                nm.getNotificationChannel(CHANNEL_ID);
        if (existing != null && existing.getImportance()
                < NotificationManager.IMPORTANCE_DEFAULT) {
            NexLog.survived("remote notification channel",
                    new IllegalStateException("importance="
                            + existing.getImportance()));
            createChannel(app, nm, CHANNEL_ID_V3);
            return CHANNEL_ID_V3;
        }
        createChannel(app, nm, CHANNEL_ID);
        return CHANNEL_ID;
    }

    private static void createChannel(Context app,
            NotificationManager nm, String id) {
        NotificationChannel ch = new NotificationChannel(
                id,
                app.getString(R.string.remote_grace_channel),
                NotificationManager.IMPORTANCE_DEFAULT);
        ch.setDescription(app.getString(
                R.string.remote_grace_channel_desc));
        ch.setShowBadge(false);
        nm.createNotificationChannel(ch);
    }

    /** AG <=11 channel: default importance (not demoted),
     *  but born silent — no sound, no vibration, public
     *  on the lock screen. */
    private static void createAgChannel(Context app,
            NotificationManager nm) {
        NotificationChannel ch = new NotificationChannel(
                CHANNEL_ID_AG,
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

    // ---- one-shot key (G/I/A) ------------------------------------

    /**
     * Wake + reconnect + send one allowlisted key + pause.
     * {@code done} (nullable) runs on main when finished or
     * timed out. Returns false when gated out.
     */
    static boolean sendOneShot(Context ctx, RemoteStoreChunk.Tv tv,
                               int key, Runnable done) {
        if (ctx == null || tv == null || !allowedKey(key)) {
            return false;
        }
        Context app = ctx.getApplicationContext();
        if (!BottomNav.remoteTabShown(app)) return false;
        ProfileLock.init(app);
        if (ProfileLock.on()) return false;
        boolean paired = false;
        for (RemoteStoreChunk.Tv p : RemoteStoreChunk.list(app)) {
            if (p.host.equals(tv.host) && p.pin.equals(tv.pin)) {
                paired = true;
                tv = p;
                break;
            }
        }
        if (!paired) return false;
        final RemoteStoreChunk.Tv target = tv;
        main.post(() -> startOneShot(app, target, key, done));
        return true;
    }

    private static void startOneShot(Context app,
                                     RemoteStoreChunk.Tv tv, int key,
                                     Runnable done) {
        // Pad foreground for this TV: the live session is the
        // right route, nothing to pause afterwards.
        RemoteUiChunk.Controller retained =
                RemoteGraceChunk.retainedController();
        if (retained != null && RemoteGraceChunk.padForeground()
                && RemoteGraceChunk.sessionWantedFor(retained, tv.host)
                && !retained.isShutdown()) {
            retained.sendKey(key, RemoteUiChunk.DIR_SHORT);
            if (done != null) done.run();
            return;
        }
        if (oneShot != null && !oneShot.isShutdown()) {
            // Already waking/connecting: queue this key on the
            // same session and extend the bound.
            oneShot.sendKey(key, RemoteUiChunk.DIR_SHORT);
            oneShotDeadline = System.currentTimeMillis()
                    + ONE_SHOT_TIMEOUT_MS;
            if (done != null) {
                Runnable prev = oneShotDone;
                oneShotDone = () -> {
                    if (prev != null) prev.run();
                    done.run();
                };
            }
            return;
        }
        boolean owns = retained == null || retained.isShutdown()
                || !RemoteGraceChunk.sessionWantedFor(retained, tv.host);
        RemoteUiChunk.Controller c = owns
                ? RemoteUiChunk.create(app) : retained;
        oneShot = c;
        oneShotOwns = owns;
        oneShotDone = done;
        oneShotKey = key;
        oneShotKeySent = false;
        oneShotDeadline = System.currentTimeMillis()
                + ONE_SHOT_TIMEOUT_MS;
        // L two-phase Power: probe-connect first with no wake
        // stimulus. Ready quickly = TV was on, send the real
        // POWER toggle live (exactly inside Power). Not ready
        // = TV asleep, then queue (WAKEUP semantics, power-on
        // only, never toggle a just-woken TV back off).
        oneShotProbeUntil = System.currentTimeMillis() + 2_500L;
        c.connect(tv);
        if (key != RemoteUiChunk.KEY_POWER) {
            c.sendKey(key, RemoteUiChunk.DIR_SHORT);
            oneShotKeySent = true;
        }
        main.removeCallbacks(oneShotPoll);
        main.postDelayed(oneShotPoll, POLL_MS);
    }

    private static void pollOneShot() {
        RemoteUiChunk.Controller c = oneShot;
        if (c == null) return;
        if (c.isShutdown()) {
            finishOneShot(false);
            return;
        }
        if (c.isConnected()) {
            if (!oneShotKeySent) {
                // TV was on (probe connected): real toggle.
                c.sendKey(oneShotKey, RemoteUiChunk.DIR_SHORT);
                oneShotKeySent = true;
            }
            // Key replayed on ready; brief settle, then pause.
            main.postDelayed(() -> {
                if (oneShot == c) finishOneShot(true);
            }, SETTLE_MS);
            return;
        }
        if (!oneShotKeySent
                && System.currentTimeMillis() >= oneShotProbeUntil) {
            // Asleep: queue Power = WAKEUP power-on + wake
            // stimulus/reconnect, same as inside Power queued.
            c.sendKey(oneShotKey, RemoteUiChunk.DIR_SHORT);
            oneShotKeySent = true;
        }
        if (System.currentTimeMillis() >= oneShotDeadline) {
            finishOneShot(true);
            return;
        }
        main.postDelayed(oneShotPoll, POLL_MS);
    }

    private static void finishOneShot(boolean pause) {
        RemoteUiChunk.Controller c = oneShot;
        boolean owns = oneShotOwns;
        Runnable done = oneShotDone;
        oneShot = null;
        oneShotOwns = false;
        oneShotDone = null;
        main.removeCallbacks(oneShotPoll);
        if (c != null && pause && !RemoteGraceChunk.padForeground()) {
            c.releaseAllKeys();
            if (owns) c.shutdown(); else c.disconnect();
        } else if (c != null && owns) {
            c.shutdown();
        }
        if (done != null) done.run();
    }
}
