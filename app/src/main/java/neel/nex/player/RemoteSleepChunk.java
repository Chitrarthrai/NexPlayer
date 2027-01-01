package neel.nex.player;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;

/**
 * BH/BL: TV sleep timer. Set from the Remote pad (left slot,
 * slider 1-480),
 * 1-480 minutes; at the deadline the TV is powered off —
 * but only when it is proven reachable AND reported on by
 * the TV itself on a live session. Never a blind toggle:
 * unreachable, already off, power unknown, unpaired, or a
 * profile running all mean no key is sent at all (a POWER
 * toggle there could turn a sleeping TV on, or wake one
 * through the queued-input path — sendKeyLiveOnly cannot
 * queue or wake by construction).
 *
 * Exact while locked/asleep: setAlarmClock (RTC_WAKEUP,
 * exact, fires through Doze and on the lock screen).
 * BJ: USE_EXACT_ALARM is declared in the manifest —
 * auto-granted, never prompts the user — because Android
 * 12+ setAlarmClock throws SecurityException without an
 * exact-alarm permission (the 8.0.6 Apply crash). The show
 * intent opens the Remote pad. One timer at a time;
 * setting again replaces it, cancel clears alarm + state.
 * State is the TV host's SHA-256 tag only (same rule as
 * the notification): no host in prefs, intents or logs.
 * A generation token in the alarm intent makes a replaced
 * or cancelled timer's stale alarm a no-op. Boot/update
 * re-arms a still-future timer (alarms die on reboot); a
 * timer whose time passed while off is dropped, never
 * fired late.
 *
 * BK smart fire (8.0.7: alarm fired, TV stayed on, no
 * trace why): the probe now runs under its OWN identity —
 * a dedicated sleep controller/session, wake lock and
 * Wi-Fi lock, never the pad/notification/Cast session —
 * waits out a notification one-shot instead of stealing
 * its controller, holds the CPU/Wi-Fi awake while locked,
 * checks the send result, verifies the TV actually went
 * off (power report / session drop), retries once with a
 * fresh controller when connect/send fails, and logs a
 * redacted outcome token. The paired certificate identity
 * itself must stay the paired one (that is the TV's trust
 * anchor; a new cert would be an unpaired stranger), so
 * separation is controller/session/locks, not the cert.
 * Still never a blind toggle, never queued, never waking.
 */
final class RemoteSleepChunk {

    static final String ACTION_FIRE =
            "neel.nex.player.REMOTE_SLEEP_FIRE";
    /** BQ: pre-deadline wake (FINAL_SWAP_MS early) so the
     *  widget pill swaps its Chronometer for static text
     *  and fades at zero even when the process was dead —
     *  the Chronometer alone counts into -00:01. */
    static final String ACTION_PRE =
            "neel.nex.player.REMOTE_SLEEP_PRE";
    static final String EXTRA_TRIGGER_AT =
            "nex_sleep_trigger_at";
    static final String EXTRA_TOKEN = "remote_sleep_token";
    static final int MIN_MINUTES = 1;
    static final int MAX_MINUTES = 480;
    /** BK/BL fire bounds: direct probe only, no wake
     *  stimulus, no internal retry/discovery (probe mode).
     *  BL long-lock: one attempt 12s (Wi-Fi reassociation /
     *  stale ARP after hours locked can be slow), up to 3
     *  fresh attempts / 3 verified sends, whole fire 40s,
     *  wake lock outlives the cap. If still unverified
     *  (unreachable / unknown / refused / still-on), a
     *  bounded retry alarm re-probes at +60s, max 2, only
     *  inside 4 minutes of the deadline — the verified-on
     *  gate makes re-probe idempotent (already-off sends
     *  nothing), so a missed first click gets another. */
    private static final long ATTEMPT_MS = 12_000L;
    private static final long OVERALL_MS = 40_000L;
    private static final long WAIT_ONESHOT_MS = 12_000L;
    private static final int MAX_ATTEMPTS = 3;
    private static final int MAX_SENDS = 3;
    static final long RETRY_ALARM_MS = 60_000L;
    static final int MAX_RETRY_ALARMS = 2;
    static final long RETRY_WINDOW_MS = 240_000L;
    /** Still reporting on this long after a verified send
     *  = the frame was ignored; one more verified press. */
    private static final long RESEND_AFTER_MS = 2_500L;
    private static final long POLL_MS = 100L;
    /** After the verified Power key, let the frame land
     *  before reading a session drop as "TV went off". */
    private static final long SENT_SETTLE_MS = 900L;
    private static final String WAKE_TAG =
            "NexPlayer:RemoteSleep";

    private static final String PREFS = "remote_sleep";
    private static final String KEY_TV_TAG = "tv_tag";
    private static final String KEY_LABEL = "tv_label";
    private static final String KEY_TRIGGER_AT = "trigger_at";
    private static final String KEY_RETRY_AT = "retry_at";
    private static final String KEY_RETRIES = "retries";
    private static final String KEY_LAST_MINUTES =
            "last_minutes";
    private static final String KEY_TOKEN = "token";

    private static final Handler main =
            new Handler(Looper.getMainLooper());
    // Fire-probe state, main-thread only. BK: probe is
    // always the dedicated sleep controller (own identity,
    // shut down at finish); the pad/notification retained
    // controller is only disconnected/restored, never used
    // as the probe and never left with a stale session.
    private static RemoteUiChunk.Controller probe;
    private static Context probeApp;
    private static RemoteStoreChunk.Tv probeTv;
    private static long probeDeadlineElapsed;
    private static long probeWaitUntilElapsed;
    private static long attemptStartedElapsed;
    private static int probeAttempts;
    private static int probeSends;
    private static long lastSendElapsed;
    private static boolean probeBegan;
    /** BR prewarm: token of the timer this probe serves
     *  and the wall time before which it must not send
     *  (the deadline). Prewarm connects + verifies early;
     *  the verified Power still lands at the deadline. */
    private static long probeToken;
    private static long probeSendNotBeforeMs;
    private static PowerManager.WakeLock wakeLock;
    private static WifiManager.WifiLock wifiLock;
    private static Runnable probeDone;
    private static final Runnable probePoll = new Runnable() {
        @Override public void run() { pollProbe(); }
    };

    private RemoteSleepChunk() {}

    /** Pure: 1-480 whole minutes, nothing else. */
    static boolean validMinutes(int minutes) {
        return minutes >= MIN_MINUTES
                && minutes <= MAX_MINUTES;
    }

    /** Pure: remaining whole minutes, rounded up so the
     *  pad never says 0 while a timer is still armed. */
    static long remainingMinutes(long triggerAtMs, long nowMs) {
        long left = triggerAtMs - nowMs;
        if (left <= 0L) return 0L;
        return (left + 59_999L) / 60_000L;
    }

    /** Pure BH gate: power off only on a live session where
     *  the TV itself reported on. Unknown/off/unreachable
     *  all refuse — no blind toggle, ever. */
    static boolean mayPowerOff(boolean connected,
                               Boolean powerOn) {
        return connected && Boolean.TRUE.equals(powerOn);
    }

    /** Pure BK: abandon a stuck attempt for one fresh
     *  dedicated controller, only while the overall fire
     *  budget still leaves room for the retry to land. */
    static boolean shouldRetryAttempt(int attempts,
                                      long attemptElapsedMs,
                                      long overallLeftMs) {
        return attempts < MAX_ATTEMPTS
                && attemptElapsedMs >= ATTEMPT_MS
                && overallLeftMs > 3_000L;
    }

    /** Pure BK: a second Power press is allowed only when
     *  the TV still reports ON well after the first
     *  verified send (frame ignored) — never on unknown,
     *  never more than MAX_SENDS, so it cannot toggle a
     *  TV that already went off back on. */
    static boolean mayResend(int sends, long sinceSendMs,
                             Boolean powerOn) {
        return sends > 0 && sends < MAX_SENDS
                && sinceSendMs >= RESEND_AFTER_MS
                && Boolean.TRUE.equals(powerOn);
    }

    /** Pure BL: outcomes that earn a bounded retry alarm.
     *  Verified off / already off / stale never retry. */
    static boolean retryableOutcome(String outcome) {
        return "unreachable".equals(outcome)
                || "power-unknown".equals(outcome)
                || "send-refused".equals(outcome)
                || "still-on".equals(outcome)
                || "sent-unverified".equals(outcome)
                || "controller-shutdown".equals(outcome)
                || "no-controller".equals(outcome);
    }

    /** Pure BL: retry alarm only inside the bounded
     *  window after the original deadline, max 2. */
    static boolean shouldRetryAlarm(String outcome,
                                    int retriesDone,
                                    long triggerAtMs,
                                    long nowMs) {
        return retryableOutcome(outcome)
                && retriesDone < MAX_RETRY_ALARMS
                && triggerAtMs > 0L
                && nowMs >= triggerAtMs
                && nowMs + RETRY_ALARM_MS
                        <= triggerAtMs + RETRY_WINDOW_MS;
    }

    /** BR pure: prewarm may connect/verify early but
     *  the verified press waits for the deadline. */
    static boolean maySendAt(long nowMs,
                             long sendNotBeforeMs) {
        return nowMs >= sendNotBeforeMs;
    }

    // ---- arm / cancel / state ----------------------------------

    /** Arm (or replace) the timer for this TV. False when
     *  gated out (invalid minutes, Remote off/profile, TV
     *  no longer paired) — nothing is stored then. */
    static boolean schedule(Context ctx,
                            RemoteStoreChunk.Tv tv,
                            int minutes) {
        if (ctx == null || tv == null
                || !validMinutes(minutes)) {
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
        long triggerAt = System.currentTimeMillis()
                + minutes * 60_000L;
        long token = SystemClock.elapsedRealtimeNanos();
        // BJ: arm FIRST, store state only once the alarm
        // really exists. 8.0.6 stored first, so the
        // exact-alarm crash left a phantom armed timer
        // (chip counting down, nothing ever firing).
        if (!armAlarm(app, triggerAt, token)) {
            clearState(app);
            return false;
        }
        prefs(app).edit()
                .putString(KEY_TV_TAG,
                        RemoteIdentityChunk.hostTag(tv.host))
                .putString(KEY_LABEL, tv.label())
                .putLong(KEY_TRIGGER_AT, triggerAt)
                .putLong(KEY_RETRY_AT, 0L)
                .putInt(KEY_RETRIES, 0)
                .putInt(KEY_LAST_MINUTES, minutes)
                .putLong(KEY_TOKEN, token)
                .apply();
        armPreExpiry(app, triggerAt, token);
        // BQ: widget pill present now, appear animation
        // replayed when the pad leaves the foreground.
        RemoteWidgetProvider.timerAppeared(app);
        return true;
    }

    /** Cancel timer + alarm. Safe when none is armed. */
    static void cancel(Context ctx) {
        if (ctx == null) return;
        Context app = ctx.getApplicationContext();
        long at = prefs(app).getLong(KEY_TRIGGER_AT, 0L);
        AlarmManager am = alarmManager(app);
        if (am != null) {
            am.cancel(fireIntent(app, 0L));
            am.cancel(preIntent(app, 0L, 0L));
        }
        clearState(app);
        // BR: a prewarm probe for the cancelled timer
        // must never send at the old deadline.
        abortProbe();
        // BP: widget pill fades away left->right.
        if (at > System.currentTimeMillis()) {
            RemoteWidgetProvider.timerEnded(app,
                    at - System.currentTimeMillis());
        } else {
            // BP: past deadline (0:00 hold showing) —
            // fade it away instead of leaving it stuck.
            RemoteWidgetProvider.timerEnded(app, 0L);
        }
    }

    /** Trigger time (wall ms) for this TV, or 0 when no
     *  timer is armed for it / it already passed. */
    static long triggerAtFor(Context ctx,
                             RemoteStoreChunk.Tv tv) {
        if (ctx == null || tv == null) return 0L;
        SharedPreferences sp = prefs(ctx);
        String tag = sp.getString(KEY_TV_TAG, "");
        if (tag == null || !tag.equals(
                RemoteIdentityChunk.hostTag(tv.host))) {
            return 0L;
        }
        long at = sp.getLong(KEY_TRIGGER_AT, 0L);
        return at > System.currentTimeMillis() ? at : 0L;
    }

    static boolean armedFor(Context ctx,
                            RemoteStoreChunk.Tv tv) {
        return triggerAtFor(ctx, tv) > 0L;
    }

    /** BM pure: remembered slider value, default 1. */
    static int clampLastMinutes(int minutes) {
        return Math.max(MIN_MINUTES,
                Math.min(MAX_MINUTES, minutes));
    }

    /** BM: last successfully applied minutes (survives
     *  cancel/fire), so reopening starts where the user
     *  left it; first ever open is 1 minute. */
    static int lastMinutes(Context ctx) {
        if (ctx == null) return MIN_MINUTES;
        return clampLastMinutes(prefs(ctx).getInt(
                KEY_LAST_MINUTES, MIN_MINUTES));
    }

    /** Boot/update: alarms do not survive reboot. Re-arm a
     *  still-future timer exactly; a pending BL retry alarm
     *  inside its window re-arms too (process death during
     *  the fire must not spend the timer); anything else
     *  past is dropped instead of firing late. */
    static void rearmAfterBoot(Context ctx) {
        if (ctx == null) return;
        Context app = ctx.getApplicationContext();
        SharedPreferences sp = prefs(app);
        long at = sp.getLong(KEY_TRIGGER_AT, 0L);
        if (at <= 0L) return;
        long now = System.currentTimeMillis();
        long retryAt = sp.getLong(KEY_RETRY_AT, 0L);
        if (!BottomNav.remoteTabShown(app)) {
            cancel(app);
            return;
        }
        long armAt = at > now ? at
                : (retryAt > 0L
                        && now <= at + RETRY_WINDOW_MS
                        ? Math.max(retryAt, now + 5_000L)
                        : 0L);
        if (armAt <= 0L) {
            cancel(app);
            return;
        }
        // BJ: if re-arming fails, drop the state too —
        // never leave a phantom countdown with no alarm.
        if (!armAlarm(app, armAt, sp.getLong(KEY_TOKEN, 0L))) {
            clearState(app);
        } else if (at > now) {
            armPreExpiry(app, at, sp.getLong(KEY_TOKEN, 0L));
        }
    }

    /** True only when the alarm was actually registered. */
    private static boolean armAlarm(Context app, long triggerAt,
                                    long token) {
        AlarmManager am = alarmManager(app);
        if (am == null) return false;
        Intent show = new Intent(app, RemoteActivity.class);
        show.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                | Intent.FLAG_ACTIVITY_SINGLE_TOP
                | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
        PendingIntent showPi = PendingIntent.getActivity(
                app, 0x534c50, show,
                PendingIntent.FLAG_UPDATE_CURRENT
                        | PendingIntent.FLAG_IMMUTABLE);
        // setAlarmClock: exact, RTC_WAKEUP, through Doze
        // and lock screen. BJ: needs USE_EXACT_ALARM
        // (manifest, auto-granted, no prompt) on Android
        // 12+; the catch is belt-and-braces so Apply can
        // never crash the pad again.
        try {
            am.setAlarmClock(new AlarmManager.AlarmClockInfo(
                    triggerAt, showPi), fireIntent(app, token));
            return true;
        } catch (RuntimeException e) { // incl. SecurityException
            return false;
        }
    }

    private static PendingIntent fireIntent(Context app,
                                            long token) {
        Intent i = new Intent(app, RemoteSleepReceiver.class);
        i.setAction(ACTION_FIRE);
        i.putExtra(EXTRA_TOKEN, token);
        return PendingIntent.getBroadcast(app, 0x534c51, i,
                PendingIntent.FLAG_UPDATE_CURRENT
                        | PendingIntent.FLAG_IMMUTABLE);
    }

    /** BQ: exact pre-deadline alarm for the widget pill
     *  final-seconds swap. Best-effort: failure only
     *  loses the swap (deadline fade still runs). */
    private static void armPreExpiry(Context app,
            long triggerAt, long token) {
        AlarmManager am = alarmManager(app);
        if (am == null) return;
        long preAt = triggerAt
                - RemoteWidgetProvider.FINAL_SWAP_MS;
        if (preAt <= System.currentTimeMillis()) return;
        try {
            // Pre-CR: setAlarmClock, like the fire alarm.
            Intent show = new Intent(app,
                    RemoteActivity.class);
            show.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                    | Intent.FLAG_ACTIVITY_SINGLE_TOP
                    | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
            PendingIntent showPi = PendingIntent.getActivity(
                    app, 0x534c53, show,
                    PendingIntent.FLAG_UPDATE_CURRENT
                            | PendingIntent.FLAG_IMMUTABLE);
            am.setAlarmClock(new AlarmManager.AlarmClockInfo(
                    preAt, showPi),
                    preIntent(app, token, triggerAt));
        } catch (RuntimeException ignored) {}
    }

    private static PendingIntent preIntent(Context app,
            long token, long triggerAt) {
        Intent i = new Intent(app, RemoteSleepReceiver.class);
        i.setAction(ACTION_PRE);
        i.putExtra(EXTRA_TOKEN, token);
        i.putExtra(EXTRA_TRIGGER_AT, triggerAt);
        return PendingIntent.getBroadcast(app, 0x534c52, i,
                PendingIntent.FLAG_UPDATE_CURRENT
                        | PendingIntent.FLAG_IMMUTABLE);
    }

    /** BQ: pre-deadline wake — validate token + trigger,
     *  then static final-seconds text and immediate fade
     *  at zero. Sends no key; the fire alarm still owns
     *  the verified power-off. */
    static void onPreExpiry(Context ctx, long token,
            long triggerAt, Runnable done) {
        Context app = ctx.getApplicationContext();
        SharedPreferences sp = prefs(app);
        long now = System.currentTimeMillis();
        if (token == 0L
                || token != sp.getLong(KEY_TOKEN, 0L)
                || triggerAt != sp.getLong(KEY_TRIGGER_AT, 0L)
                || triggerAt < now - 1_000L
                || triggerAt > now + 10_000L) {
            if (done != null) done.run();
            return;
        }
        RemoteWidgetProvider.timerFinalSeconds(
                app, triggerAt, done);
        // BR prewarm: connect + verify power-on NOW so
        // the verified Power sends at the deadline, not
        // after a cold connect starting then (the pill
        // reached zero, then seconds passed). Sends
        // nothing before the deadline; cancel/replace
        // aborts it (token check in pollProbe).
        RemoteStoreChunk.Tv tv = null;
        String tag = sp.getString(KEY_TV_TAG, "");
        if (tag != null && BottomNav.remoteTabShown(app)) {
            ProfileLock.init(app);
            if (!ProfileLock.on()) {
                for (RemoteStoreChunk.Tv cand
                        : RemoteStoreChunk.list(app)) {
                    if (tag.equals(RemoteIdentityChunk
                            .hostTag(cand.host))) {
                        tv = cand;
                        break;
                    }
                }
            }
        }
        if (tv != null) {
            final RemoteStoreChunk.Tv target = tv;
            main.post(() -> startProbe(app, target, null,
                    token, triggerAt));
        }
    }

    private static AlarmManager alarmManager(Context app) {
        return (AlarmManager) app.getSystemService(
                Context.ALARM_SERVICE);
    }

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getApplicationContext()
                .getSharedPreferences(PREFS,
                        Context.MODE_PRIVATE);
    }

    private static void clearState(Context app) {
        // BM: armed state clears; remembered slider value
        // deliberately survives cancel/fire/re-arm failure.
        int last = lastMinutes(app);
        prefs(app).edit().clear()
                .putInt(KEY_LAST_MINUTES, last).apply();
    }

    // ---- fire ----------------------------------------------------

    /**
     * Alarm fired. Verifies token + gates, then probes the
     * TV with a direct connect (no wake stimulus) on a
     * dedicated sleep controller: only a live session
     * reporting power ON receives the Power key, live-only,
     * and the result is verified (TV reports off, or the
     * session drops after the frame landed). {@code done}
     * runs on main when the fire resolves (receiver
     * goAsync). BL: state clears only on a terminal
     * outcome; unverified outcomes arm a bounded retry.
     */
    static void onFire(Context ctx, long token,
                       Runnable done) {
        Context app = ctx.getApplicationContext();
        SharedPreferences sp = prefs(app);
        long storedToken = sp.getLong(KEY_TOKEN, 0L);
        String tag = sp.getString(KEY_TV_TAG, "");
        // BL: state survives the fire until a terminal
        // outcome, so an unverified result can arm the
        // bounded retry alarm (and process death mid-fire
        // can re-arm on boot). Stale/gated fires clear it.
        if (token == 0L || token != storedToken
                || tag == null || tag.isEmpty()) {
            if (token != 0L && token == storedToken) {
                clearState(app);
            }
            if (done != null) done.run();
            return; // stale/replaced/cancelled alarm
        }
        if (!BottomNav.remoteTabShown(app)) {
            clearState(app);
            if (done != null) done.run();
            return;
        }
        ProfileLock.init(app);
        if (ProfileLock.on()) {
            clearState(app);
            if (done != null) done.run();
            return;
        }
        RemoteStoreChunk.Tv tv = null;
        for (RemoteStoreChunk.Tv p : RemoteStoreChunk.list(app)) {
            if (tag.equals(
                    RemoteIdentityChunk.hostTag(p.host))) {
                tv = p;
                break;
            }
        }
        if (tv == null) {
            clearState(app);
            if (done != null) done.run();
            return; // unpaired since arming: send nothing
        }
        final RemoteStoreChunk.Tv target = tv;
        if (Looper.myLooper() == Looper.getMainLooper()) {
            startProbe(app, target, done);
        } else {
            main.post(() -> startProbe(app, target, done));
        }
    }

    private static void startProbe(Context app,
                                   RemoteStoreChunk.Tv tv,
                                   Runnable done) {
        startProbe(app, tv, done,
                prefs(app).getLong(KEY_TOKEN, 0L),
                prefs(app).getLong(KEY_TRIGGER_AT, 0L));
    }

    /** BR: sendNotBeforeMs > now = prewarm (connect +
     *  verify early, send at the deadline). The fire
     *  alarm adopting a running prewarm for the same
     *  token just takes over its done callback and the
     *  deadline fade; it never stacks a second session. */
    private static void startProbe(Context app,
                                   RemoteStoreChunk.Tv tv,
                                   Runnable done,
                                   long token,
                                   long sendNotBeforeMs) {
        if (probeApp != null) {
            if (done != null && token != 0L
                    && token == probeToken) {
                // Fire adopting its prewarm probe.
                probeDone = done;
                RemoteWidgetProvider.timerDeadline(app,
                        sendNotBeforeMs);
            } else if (done != null) {
                // A fire is already resolving; never stack
                // a second sleep session against the TV.
                done.run();
            }
            return;
        }
        boolean prewarm = sendNotBeforeMs
                > System.currentTimeMillis();
        if (!prewarm) {
            // BQ: deadline reached — widget pill fades
            // immediately (0:00, never minus, no long hold
            // while the verified power-off resolves).
            RemoteWidgetProvider.timerDeadline(app,
                    sendNotBeforeMs);
        }
        probeApp = app;
        probeTv = tv;
        probeDone = done;
        probeToken = token;
        probeSendNotBeforeMs = sendNotBeforeMs;
        probeAttempts = 0;
        probeSends = 0;
        lastSendElapsed = 0L;
        probeBegan = false;
        long now = SystemClock.elapsedRealtime();
        // Fire budget runs from the deadline, prewarm
        // connect time does not eat it.
        long untilDeadline = Math.max(0L,
                sendNotBeforeMs
                        - System.currentTimeMillis());
        probeDeadlineElapsed = now + untilDeadline
                + OVERALL_MS;
        probeWaitUntilElapsed = now + WAIT_ONESHOT_MS;
        acquireLocks(app);
        main.removeCallbacks(probePoll);
        main.postDelayed(probePoll, POLL_MS);
    }

    /** BR: cancel/replace during prewarm — drop the
     *  probe without sending, clearing state, or
     *  touching the widget (cancel owns those). */
    private static void abortProbe() {
        if (probeApp == null) return;
        RemoteUiChunk.Controller c = probe;
        Runnable done = probeDone;
        probe = null;
        probeApp = null;
        probeTv = null;
        probeDone = null;
        probeToken = 0L;
        probeSendNotBeforeMs = 0L;
        probeBegan = false;
        main.removeCallbacks(probePoll);
        if (c != null) c.shutdown();
        releaseLocks();
        if (done != null) done.run();
    }

    /** BK: hold CPU + Wi-Fi awake for the bounded fire.
     *  WAKE_LOCK was already declared; the Wi-Fi lock
     *  needs CHANGE_WIFI_STATE (normal, auto-granted, no
     *  prompt — declared in the manifest for this only).
     *  Both are best-effort: a refused lock never blocks
     *  the verified power-off attempt itself. */
    private static void acquireLocks(Context app) {
        try {
            PowerManager pm = (PowerManager)
                    app.getSystemService(Context.POWER_SERVICE);
            if (pm != null) {
                wakeLock = pm.newWakeLock(
                        PowerManager.PARTIAL_WAKE_LOCK,
                        WAKE_TAG);
                wakeLock.setReferenceCounted(false);
                wakeLock.acquire(OVERALL_MS + 7_000L);
            }
        } catch (RuntimeException ignored) {
            wakeLock = null;
        }
        try {
            WifiManager wm = (WifiManager)
                    app.getSystemService(Context.WIFI_SERVICE);
            if (wm != null) {
                int mode = Build.VERSION.SDK_INT >= 29
                        ? WifiManager
                                .WIFI_MODE_FULL_LOW_LATENCY
                        : WifiManager.WIFI_MODE_FULL_HIGH_PERF;
                wifiLock = wm.createWifiLock(mode, WAKE_TAG);
                wifiLock.setReferenceCounted(false);
                wifiLock.acquire();
            }
        } catch (RuntimeException ignored) {
            wifiLock = null;
        }
    }

    private static void releaseLocks() {
        try {
            if (wifiLock != null && wifiLock.isHeld()) {
                wifiLock.release();
            }
        } catch (RuntimeException ignored) {
        }
        wifiLock = null;
        try {
            if (wakeLock != null && wakeLock.isHeld()) {
                wakeLock.release();
            }
        } catch (RuntimeException ignored) {
        }
        wakeLock = null;
    }

    /** Begin the dedicated attempt. The retained pad
     *  controller for this TV is disconnected first (its
     *  socket close serializes ahead of the sleep connect
     *  via the BG global close drain, so sessions never
     *  pile on the TV) — unless a notification one-shot
     *  is still resolving on it after the bounded wait,
     *  in which case the tap keeps its controller and the
     *  sleep session runs beside it rather than stealing
     *  it. Cast is never touched. */
    private static void beginAttempt() {
        probeBegan = true;
        RemoteUiChunk.Controller retained =
                RemoteGraceChunk.retainedController();
        if (retained != null && !retained.isShutdown()
                && RemoteGraceChunk.sessionWantedFor(
                        retained, probeTv.host)
                && !RemoteNotifyChunk.commandActive()) {
            retained.releaseAllKeys();
            retained.disconnect();
        }
        startAttempt();
    }

    private static void startAttempt() {
        probeAttempts++;
        attemptStartedElapsed =
                SystemClock.elapsedRealtime();
        // Dedicated sleep identity: fresh controller, own
        // executor/session, never registered as the active
        // pad controller, shut down at finish.
        RemoteUiChunk.Controller c =
                RemoteUiChunk.create(probeApp);
        probe = c;
        // Direct connect only: cached paired host, no wake
        // stimulus, no queued key. If the TV is off/asleep
        // this simply never becomes ready and the attempt
        // expires without sending.
        c.connectDirectProbe(probeTv);
    }

    private static void retryAttempt() {
        RemoteUiChunk.Controller c = probe;
        probe = null;
        if (c != null) c.shutdown();
        NexLog.note("remote", "sleep-fire retry attempt="
                + (probeAttempts + 1));
        startAttempt();
    }

    private static void pollProbe() {
        if (probeApp == null) return;
        // BR: timer cancelled/replaced under a prewarm
        // probe — abort, never send for a stale token.
        if (probeSends == 0 && probeToken != 0L
                && probeToken != prefs(probeApp)
                        .getLong(KEY_TOKEN, 0L)) {
            abortProbe();
            return;
        }
        long now = SystemClock.elapsedRealtime();
        boolean beforeDeadline = System.currentTimeMillis()
                < probeSendNotBeforeMs;
        long overallLeft = probeDeadlineElapsed - now;
        if (!probeBegan) {
            // A notification tap the user just made keeps
            // its controller; sleep waits (bounded) rather
            // than disconnecting under it.
            if (RemoteNotifyChunk.commandActive()
                    && now < probeWaitUntilElapsed
                    && overallLeft > 3_000L) {
                main.postDelayed(probePoll, 250L);
                return;
            }
            beginAttempt();
            main.postDelayed(probePoll, POLL_MS);
            return;
        }
        RemoteUiChunk.Controller c = probe;
        if (c == null) {
            if (beforeDeadline) {
                main.postDelayed(probePoll, POLL_MS);
                return;
            }
            finishProbe("no-controller");
            return;
        }
        long attemptElapsed = now - attemptStartedElapsed;
        if (c.isShutdown()) {
            if (beforeDeadline
                    && probeAttempts < MAX_ATTEMPTS) {
                // BR prewarm attempt died early: fresh
                // attempt, still sends nothing pre-deadline.
                retryAttempt();
                main.postDelayed(probePoll, POLL_MS);
            } else if (shouldRetryAttempt(probeAttempts,
                    ATTEMPT_MS, overallLeft)) {
                retryAttempt();
                main.postDelayed(probePoll, POLL_MS);
            } else if (beforeDeadline) {
                main.postDelayed(probePoll, POLL_MS);
            } else {
                finishProbe("controller-shutdown");
            }
            return;
        }
        if (c.isConnected()) {
            if (beforeDeadline) {
                // BR prewarm: connected + power report in
                // hand early; hold the verified press
                // until the deadline itself. Re-read the
                // report then (TV may turn on/off between).
                main.postDelayed(probePoll, 50L);
                return;
            }
            Boolean on = c.powerState();
            if (on == null) {
                // Ready but power not yet reported (it is
                // reported just before ready on a healthy
                // TV): brief grace, then one fresh attempt,
                // then refuse rather than blind-toggle.
                if (shouldRetryAttempt(probeAttempts,
                        attemptElapsed, overallLeft)) {
                    retryAttempt();
                } else if (overallLeft <= 0L
                        || attemptElapsed >= ATTEMPT_MS) {
                    finishProbe("power-unknown");
                    return;
                }
                main.postDelayed(probePoll, POLL_MS);
                return;
            }
            if (!on) {
                // Verified off: either it was already off
                // (nothing sent — Power would turn it ON)
                // or our verified press landed.
                finishProbe(probeSends > 0
                        ? "sent-off" : "already-off");
                return;
            }
            // TV itself reports ON on a live session.
            if (probeSends == 0
                    || mayResend(probeSends,
                            now - lastSendElapsed, on)) {
                boolean sent = c.sendKeyLiveOnly(
                        RemoteUiChunk.KEY_POWER);
                if (sent) {
                    probeSends++;
                    lastSendElapsed = now;
                    main.postDelayed(probePoll, POLL_MS);
                    return;
                }
                // Frame refused (stale/backpressure): one
                // fresh dedicated attempt, never a queue.
                if (probeAttempts < MAX_ATTEMPTS
                        && overallLeft > 3_000L) {
                    retryAttempt();
                    main.postDelayed(probePoll, POLL_MS);
                } else {
                    finishProbe("send-refused");
                }
                return;
            }
            if (probeSends >= MAX_SENDS
                    && now - lastSendElapsed
                            >= RESEND_AFTER_MS + 1_500L) {
                finishProbe("still-on");
                return;
            }
            if (overallLeft <= 0L) {
                finishProbe("still-on");
                return;
            }
            main.postDelayed(probePoll, POLL_MS);
            return;
        }
        // Not connected (yet / any more).
        if (probeSends > 0
                && now - lastSendElapsed >= SENT_SETTLE_MS) {
            // Session dropped after the verified frame
            // landed: the TV is going off.
            finishProbe("sent-session-closed");
            return;
        }
        if (shouldRetryAttempt(probeAttempts,
                attemptElapsed, overallLeft)) {
            retryAttempt();
            main.postDelayed(probePoll, POLL_MS);
            return;
        }
        if (beforeDeadline) {
            // BR prewarm still connecting; the attempt
            // budget runs from the deadline.
            main.postDelayed(probePoll, POLL_MS);
            return;
        }
        if (overallLeft <= 0L
                || attemptElapsed >= ATTEMPT_MS) {
            finishProbe(probeSends > 0
                    ? "sent-unverified" : "unreachable");
            return;
        }
        main.postDelayed(probePoll, POLL_MS);
    }

    private static void finishProbe(String outcome) {
        RemoteUiChunk.Controller c = probe;
        Runnable done = probeDone;
        Context app = probeApp;
        RemoteStoreChunk.Tv tv = probeTv;
        int attempts = probeAttempts;
        int sends = probeSends;
        probe = null;
        probeApp = null;
        probeTv = null;
        probeDone = null;
        probeToken = 0L;
        probeSendNotBeforeMs = 0L;
        probeBegan = false;
        main.removeCallbacks(probePoll);
        if (c != null) c.shutdown();
        releaseLocks();
        // Redacted outcome only: no host, label or pin.
        NexLog.note("remote", "sleep-fire outcome="
                + outcome + " attempts=" + attempts
                + " sends=" + sends);
        // BL bounded retry alarm: unverified outcome inside
        // the window re-probes at +60s (max 2). State/token
        // stay; verified/already-off clears everything.
        boolean retryArmed = false;
        if (app != null) {
            SharedPreferences sp = prefs(app);
            long triggerAt = sp.getLong(KEY_TRIGGER_AT, 0L);
            int retries = sp.getInt(KEY_RETRIES, 0);
            long nowMs = System.currentTimeMillis();
            if (shouldRetryAlarm(outcome, retries,
                    triggerAt, nowMs)
                    && armAlarm(app, nowMs + RETRY_ALARM_MS,
                            sp.getLong(KEY_TOKEN, 0L))) {
                sp.edit()
                        .putLong(KEY_RETRY_AT,
                                nowMs + RETRY_ALARM_MS)
                        .putInt(KEY_RETRIES, retries + 1)
                        .apply();
                retryArmed = true;
                NexLog.note("remote",
                        "sleep-fire retry-alarm="
                                + (retries + 1));
            }
            if (!retryArmed) {
                clearState(app);
                RemoteWidgetProvider.timerEnded(app, 0L);
            } else {
                RemoteWidgetProvider.updateAll(app);
            }
        }
        // Pad still foreground: hand its controller back a
        // live session (standby session included — BN
        // connectQuiet sends no wake stimulus and no key,
        // so the TV just turned off stays off). Background /
        // locked: retained stays paused, notification
        // remains, nothing kept connected (G/AI intact).
        if (app != null && tv != null
                && RemoteGraceChunk.padForeground()) {
            RemoteUiChunk.Controller retained =
                    RemoteGraceChunk.retainedController();
            if (retained != null && !retained.isShutdown()
                    && RemoteGraceChunk.sessionWantedFor(
                            retained, tv.host)
                    && !retained.isConnectingOrConnected()) {
                retained.connectQuiet(tv);
            }
        }
        if (done != null) done.run();
    }
}
