package neel.nex.player;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.View;
import android.widget.RemoteViews;

/** AJ: NexRemote home-screen widget. No buttons: the whole
 *  soft-rounded widget is one tap target that redirects to
 *  the existing Remote pad for its selected saved TV. Works
 *  on Android <=11 and 12+ through plain RemoteViews. Only
 *  the TV host's SHA-256 tag is stored per widget, never IP. */
public abstract class RemoteWidgetProvider extends AppWidgetProvider {
    static final String EXTRA_WIDGET_ID = "nexremote_widget_id";
    static final String EXTRA_OPEN = "nexremote_widget_open";
    private static final String PREFS = "nexremote_widgets";
    private static final String KEY_PREFIX = "tv_tag_";

    static void saveSelection(Context ctx, int id,
                              RemoteStoreChunk.Tv tv) {
        prefs(ctx).edit().putString(KEY_PREFIX + id,
                RemoteIdentityChunk.hostTag(tv.host)).apply();
    }
    static String selectionTag(Context ctx, int id) {
        return prefs(ctx).getString(KEY_PREFIX + id, "");
    }
    static RemoteStoreChunk.Tv selectedTv(Context ctx, int id) {
        String tag = selectionTag(ctx, id);
        if (tag.isEmpty()) return null;
        for (RemoteStoreChunk.Tv tv : RemoteStoreChunk.list(ctx)) {
            if (tag.equals(RemoteIdentityChunk.hostTag(tv.host))) return tv;
        }
        return null;
    }
    private static SharedPreferences prefs(Context ctx) {
        return ctx.getApplicationContext().getSharedPreferences(
                PREFS, Context.MODE_PRIVATE);
    }
    /** AU: 0-7 = the eight frosted showcase designs. */
    abstract int style();
    static final Class<?>[] PROVIDERS = {
            RemoteWidgetWarmProvider.class,
            RemoteWidgetWarmDotsProvider.class,
            RemoteWidgetWarmBlobProvider.class,
            RemoteWidgetCoralProvider.class, RemoteWidgetSageProvider.class,
            RemoteWidgetOceanProvider.class,
            RemoteWidgetLavenderProvider.class,
            RemoteWidgetCharcoalProvider.class};
    private static final int[] STYLE_LAYOUTS = {
            R.layout.widget_nexremote_warm_arcs_compact,
            R.layout.widget_nexremote_warm_dots_compact,
            R.layout.widget_nexremote_warm_blob_compact,
            R.layout.widget_nexremote_coral_compact,
            R.layout.widget_nexremote_sage_compact,
            R.layout.widget_nexremote_ocean_compact,
            R.layout.widget_nexremote_lavender_compact,
            R.layout.widget_nexremote_charcoal_compact};
    static int styleOf(AppWidgetManager mgr, int id) {
        try {
            android.appwidget.AppWidgetProviderInfo info =
                    mgr.getAppWidgetInfo(id);
            if (info == null || info.provider == null) return 0;
            for (int i = 0; i < PROVIDERS.length; i++) {
                if (PROVIDERS[i].getName().equals(
                        info.provider.getClassName())) return i;
            }
        } catch (Exception ignored) {}
        return 0;
    }
    // BQ live timer pill animation. Device videos (8.1.2):
    // pill teleported in (the appear animation ran unseen
    // inside the app while the timer was set), counted
    // into minus for a frame, held 0:00 for seconds, then
    // faded in coarse steps. Causes: full updateAll (exact
    // -size bg bitmap render + parcel) at both animation
    // ends blocked the frame handler, and every partial
    // frame re-ran getAppWidgetIds/getAppWidgetInfo binder
    // calls. BQ: animation is partial-update frames ONLY
    // (cached widget ids/styles, alpha+translation parcels,
    // no bitmap, no per-frame binder lookups), 520ms at
    // 16ms ease-out so the launcher gets a fluid stream;
    // appear/cancel-fade replay when the pad leaves the
    // foreground (when the widget actually becomes
    // visible); final seconds swap the Chronometer (which
    // cannot clamp at zero) for static text 1.7s early —
    // woken by a pre-deadline exact alarm when the process
    // is dead — and the pill fades immediately at the
    // deadline instead of holding 0:00 until the verified
    // power-off resolves. Direction per Neel: newly
    // started enters right->left, ended fades left->right.
    // Main-thread only.
    private static final Handler main =
            new Handler(Looper.getMainLooper());
    private static final long PILL_ANIM_MS = 520L;
    private static final long PILL_FRAME_MS = 16L;
    // BT: home-transition settle before the appear
    // animation starts, so it plays on the settled home
    // screen instead of during the app->home animation.
    private static final long APPEAR_SETTLE_MS = 340L;
    // BR: shift stays inside the 10dp end margin, so
    // the pill never slides out of the widget box.
    private static final float PILL_SHIFT_DP = 8f;
    /** BR: pre-deadline wake this early: swap
     *  Chronometer -> static text AND pre-warm the sleep
     *  probe connection, so the verified Power sends at
     *  the deadline itself, not seconds after it. */
    static final long FINAL_SWAP_MS = 2_500L;
    /** BU: View.setAlpha(float)/setTranslationX(float)
     *  became @RemotableViewMethod in Android 12
     *  (API 31, widget revamp). On Android <=11 the
     *  launcher throws ActionException applying those
     *  reflection actions and replaces the whole widget
     *  with "Problem loading widget" — even idle, since
     *  updateOne sent them unconditionally. Gate ONLY
     *  <=11: pill shows/hides by visibility, countdown
     *  stays live; Android 12+ animation untouched. */
    static boolean pillAnimSupported(int sdk) {
        return sdk >= 31;
    }
    private static float pillAlpha = 1f;
    private static float pillShiftDp = 0f;
    private static long fadeTextMs = -1L;
    private static Runnable pillAnim;
    private static Runnable appearDelay;
    private static Runnable expiryHold;
    private static Runnable finalTick;
    private static long expiryForTrigger = 0L;
    private static long finalForTrigger = 0L;
    private static long fadedForTrigger = 0L;
    private static boolean pendingAppear = false;
    private static long pendingAppearAt = 0L;
    private static long pendingFadeMs = -1L;
    private static int pillGeneration = 0;
    // Cached animation targets: refreshed once per
    // animation/content change, never per frame.
    private static int[] cachedIds = new int[0];
    private static int[] cachedStyles = new int[0];

    private static void refreshTargets(Context ctx) {
        try {
            AppWidgetManager mgr =
                    AppWidgetManager.getInstance(ctx);
            java.util.ArrayList<Integer> ids =
                    new java.util.ArrayList<>();
            java.util.ArrayList<Integer> styles =
                    new java.util.ArrayList<>();
            for (Class<?> cls : PROVIDERS) {
                for (int id : mgr.getAppWidgetIds(
                        new ComponentName(ctx, cls))) {
                    ids.add(id);
                    styles.add(styleOf(mgr, id));
                }
            }
            cachedIds = new int[ids.size()];
            cachedStyles = new int[styles.size()];
            for (int i = 0; i < ids.size(); i++) {
                cachedIds[i] = ids.get(i);
                cachedStyles[i] = styles.get(i);
            }
        } catch (Exception ignored) {}
    }

    /** BT: timer set inside the app — pill PRE-HIDDEN
     *  at once (alpha 0, shifted right, countdown content
     *  already set) while the widget is unseen, so the
     *  one appear animation on leaving the app starts
     *  from a clean hidden state. BQ left it fully
     *  visible and reset alpha 0 in onStop: the launcher
     *  showed the solid pill, then the reset + frame
     *  backlog made it flicker/teleport in (device
     *  video, 8.1.5). */
    static void timerAppeared(Context ctx) {
        pillGeneration++;
        stopFinalTick();
        if (appearDelay != null) {
            main.removeCallbacks(appearDelay);
            appearDelay = null;
        }
        fadeTextMs = -1L;
        pendingFadeMs = -1L;
        fadedForTrigger = 0L;
        pendingAppear = true;
        pendingAppearAt = SystemClock.elapsedRealtime();
        pillAlpha = 0f;
        pillShiftDp = PILL_SHIFT_DP;
        refreshTargets(ctx.getApplicationContext());
        partialPill(ctx.getApplicationContext(), 1, false);
    }

    /** BQ/BT: pad left the foreground — play the pending
     *  appear (right->left) once the home transition has
     *  settled, or the cancel-fade (left->right) now that
     *  the home screen is becoming visible. */
    static void appBackgrounded(Context ctx) {
        final Context app = ctx.getApplicationContext();
        if (pendingAppear) {
            pendingAppear = false;
            if (SystemClock.elapsedRealtime()
                    - pendingAppearAt < 5 * 60_000L) {
                final int gen = pillGeneration;
                if (appearDelay != null) {
                    main.removeCallbacks(appearDelay);
                }
                appearDelay = () -> {
                    appearDelay = null;
                    if (gen != pillGeneration) return;
                    if (RemoteGraceChunk.padForeground()) {
                        // Back in the app already: keep the
                        // pill pre-hidden, replay on the
                        // next leave instead of animating
                        // unseen.
                        pendingAppear = true;
                        return;
                    }
                    animatePill(app, true);
                };
                main.postDelayed(appearDelay,
                        APPEAR_SETTLE_MS);
                return;
            }
            // Stale pending appear: never leave the pill
            // pre-hidden — snap it visible.
            pillAlpha = 1f;
            pillShiftDp = 0f;
            refreshTargets(app);
            partialPill(app, 1, false);
            return;
        }
        if (pendingFadeMs >= 0L) {
            long ms = pendingFadeMs;
            pendingFadeMs = -1L;
            fadeTextMs = ms;
            animatePill(app, false);
        }
    }

    /** Timer ended/cancelled — pill fades left->right.
     *  Cancel from the foreground pad (remaining > 0)
     *  replays on leaving the app; deadline/terminal
     *  fades (remaining 0) play immediately. A timer
     *  whose deadline fade already played never replays. */
    static void timerEnded(Context ctx, long remainingMs) {
        Context app = ctx.getApplicationContext();
        if (remainingMs <= 0L && fadedForTrigger != 0L) {
            refreshTargets(app);
            partialPill(app, 0, true);
            return;
        }
        pillGeneration++;
        stopFinalTick();
        if (appearDelay != null) {
            main.removeCallbacks(appearDelay);
            appearDelay = null;
        }
        pendingAppear = false;
        if (remainingMs > 0L
                && RemoteGraceChunk.padForeground()) {
            pendingFadeMs = remainingMs;
            fadeTextMs = remainingMs;
            pillAlpha = 1f;
            pillShiftDp = 0f;
            refreshTargets(app);
            partialPill(app, 2, false);
            return;
        }
        pendingFadeMs = -1L;
        fadeTextMs = Math.max(0L, remainingMs);
        animatePill(app, false);
    }

    /** CV: pre-CR deadline behaviour restored —
     *  fade immediately at 00:00 on the home screen.
     *  Elsewhere the Chronometer may count negative;
     *  Neel accepted that over CR-CU ANR machinery. */
    static void timerDeadline(Context ctx, long triggerAt) {
        if (fadedForTrigger == triggerAt
                && triggerAt != 0L) return;
        pillGeneration++;
        stopFinalTick();
        if (appearDelay != null) {
            main.removeCallbacks(appearDelay);
            appearDelay = null;
        }
        pendingAppear = false;
        pendingFadeMs = -1L;
        fadedForTrigger = triggerAt;
        fadeTextMs = 0L;
        animatePill(ctx.getApplicationContext(), false);
    }

    /** BQ: final seconds — static text ticking down to
     *  0:00 (the Chronometer cannot clamp and showed
     *  -00:01), then immediate fade. Woken 1.7s early by
     *  the pre-deadline exact alarm (process-dead path)
     *  or scheduleExpiryHold (process-alive path).
     *  {@code done} runs after the fade (receiver
     *  goAsync). */
    static void timerFinalSeconds(Context ctx,
            long triggerAt, Runnable done) {
        final Context app = ctx.getApplicationContext();
        stopFinalTick();
        finalForTrigger = triggerAt;
        refreshTargets(app);
        finalTick = new Runnable() {
            @Override public void run() {
                long remain = triggerAt
                        - System.currentTimeMillis();
                if (remain > 0L) {
                    if (fadeTextMs / 1000L
                            != remain / 1000L) {
                        fadeTextMs = remain;
                        partialPill(app, 2, false);
                    }
                    main.postDelayed(this, 250L);
                } else {
                    finalTick = null;
                    finalForTrigger = 0L;
                    timerDeadline(app, triggerAt);
                    if (done != null) done.run();
                }
            }
        };
        main.post(finalTick);
    }

    private static void stopFinalTick() {
        if (finalTick != null) {
            main.removeCallbacks(finalTick);
            finalTick = null;
        }
        finalForTrigger = 0L;
        if (expiryHold != null) {
            main.removeCallbacks(expiryHold);
            expiryHold = null;
        }
        expiryForTrigger = 0L;
    }

    /** BQ: while a countdown Chronometer is showing and
     *  the process is alive, wake FINAL_SWAP_MS before
     *  the deadline and swap to static final-seconds
     *  text (the pre-deadline alarm covers process
     *  death). */
    private static void scheduleExpiryHold(Context ctx,
            long triggerAt, long remainMs) {
        if (expiryForTrigger == triggerAt
                || finalForTrigger == triggerAt
                || fadedForTrigger == triggerAt) return;
        expiryForTrigger = triggerAt;
        if (expiryHold != null) {
            main.removeCallbacks(expiryHold);
        }
        final Context app = ctx.getApplicationContext();
        final int gen = pillGeneration;
        expiryHold = () -> {
            expiryHold = null;
            expiryForTrigger = 0L;
            if (gen == pillGeneration) {
                timerFinalSeconds(app, triggerAt, null);
            }
        };
        main.postDelayed(expiryHold,
                Math.max(0L, remainMs - FINAL_SWAP_MS));
    }

    private static void animatePill(Context ctx,
                                    boolean appearing) {
        final Context app = ctx.getApplicationContext();
        if (pillAnim != null) main.removeCallbacks(pillAnim);
        // BT: appearing needs no start frame and no target
        // refresh — timerAppeared already pre-hid the pill
        // with its countdown content and cached targets,
        // so the frame stream is alpha/translation only
        // from the first frame (the old content start
        // frame + binder refresh delayed/backlogged the
        // stream and the pill jumped in mid-animation).
        // Fading still sends its static-text start frame.
        if (!appearing) refreshTargets(app);
        if (!pillAnimSupported(Build.VERSION.SDK_INT)) {
            // BU Android <=11: no alpha/translation
            // actions (launcher would kill the widget);
            // snap by visibility only.
            pillAlpha = 1f;
            pillShiftDp = 0f;
            if (!appearing) fadeTextMs = -1L;
            partialPill(app, appearing ? 1 : 0, !appearing);
            return;
        }
        pillAlpha = appearing ? 0f : 1f;
        pillShiftDp = appearing ? PILL_SHIFT_DP : 0f;
        if (!appearing) partialPill(app, 2, false);
        final long startElapsed =
                SystemClock.elapsedRealtime();
        pillAnim = new Runnable() {
            @Override public void run() {
                float t = Math.min(1f,
                        (SystemClock.elapsedRealtime()
                                - startElapsed)
                                / (float) PILL_ANIM_MS);
                float e = 1f - (1f - t) * (1f - t)
                        * (1f - t); // ease-out cubic
                if (appearing) {
                    // Right -> left into place.
                    pillAlpha = e;
                    pillShiftDp = PILL_SHIFT_DP * (1f - e);
                } else {
                    // Left -> right while fading.
                    pillAlpha = 1f - e;
                    pillShiftDp = PILL_SHIFT_DP * e;
                }
                if (t < 1f) {
                    partialPill(app, 0, false);
                    main.postDelayed(this, PILL_FRAME_MS);
                } else {
                    pillAnim = null;
                    pillAlpha = 1f;
                    pillShiftDp = 0f;
                    if (!appearing) fadeTextMs = -1L;
                    partialPill(app, 0, !appearing);
                }
            }
        };
        // First frame immediately: motion starts in the
        // same turn, no dead first interval.
        main.post(pillAnim);
    }

    /** BQ: one partial frame for every placed widget.
     *  content: 0 = alpha/translation only (animation
     *  frames), 1 = + live countdown content, 2 = +
     *  static fade/final text. gone = hide the pill. */
    private static void partialPill(Context ctx,
                                    int content,
                                    boolean gone) {
        try {
            if (cachedIds.length == 0) refreshTargets(ctx);
            AppWidgetManager mgr =
                    AppWidgetManager.getInstance(ctx);
            float shiftPx = pillShiftDp * ctx.getResources()
                    .getDisplayMetrics().density;
            for (int i = 0; i < cachedIds.length; i++) {
                int style = cachedStyles[i];
                RemoteViews views = new RemoteViews(
                        ctx.getPackageName(),
                        STYLE_LAYOUTS[Math.max(0,
                                Math.min(style,
                                        STYLE_LAYOUTS
                                                .length
                                                - 1))]);
                if (gone) {
                    views.setViewVisibility(
                            R.id.widgetNexRemoteTimer,
                            View.GONE);
                } else {
                    views.setViewVisibility(
                            R.id.widgetNexRemoteTimer,
                            View.VISIBLE);
                    if (content == 1) {
                        RemoteStoreChunk.Tv tv =
                                selectedTv(ctx, cachedIds[i]);
                        long triggerAt = tv != null
                                ? RemoteSleepChunk
                                        .triggerAtFor(ctx, tv)
                                : 0L;
                        if (triggerAt > 0L) {
                            long remain = triggerAt
                                    - System
                                            .currentTimeMillis();
                            if (remain > FINAL_SWAP_MS) {
                                views.setBoolean(
                                        R.id.widgetNexRemoteTimerText,
                                        "setCountDown", true);
                                views.setChronometer(
                                        R.id.widgetNexRemoteTimerText,
                                        SystemClock.elapsedRealtime()
                                                + remain,
                                        null, true);
                                scheduleExpiryHold(ctx,
                                        triggerAt, remain);
                            } else {
                                views.setChronometer(
                                        R.id.widgetNexRemoteTimerText,
                                        SystemClock.elapsedRealtime()
                                                + remain,
                                        null, false);
                                views.setTextViewText(
                                        R.id.widgetNexRemoteTimerText,
                                        timerText(Math.max(
                                                0L, remain)));
                                timerFinalSeconds(ctx,
                                        triggerAt, null);
                            }
                        }
                    } else if (content == 2) {
                        views.setChronometer(
                                R.id.widgetNexRemoteTimerText,
                                0L, null, false);
                        views.setTextViewText(
                                R.id.widgetNexRemoteTimerText,
                                timerText(Math.max(0L,
                                        fadeTextMs)));
                    }
                }
                if (pillAnimSupported(
                        Build.VERSION.SDK_INT)) {
                    views.setFloat(
                            R.id.widgetNexRemoteTimer,
                            "setAlpha", pillAlpha);
                    views.setFloat(
                            R.id.widgetNexRemoteTimer,
                            "setTranslationX", shiftPx);
                }
                mgr.partiallyUpdateAppWidget(
                        cachedIds[i], views);
            }
        } catch (Exception ignored) {}
    }

    /** BR pure: widget countdown text, ONE rounding
     *  rule end to end. Floor, exactly like the
     *  Chronometer it replaces in the final seconds —
     *  the old ceil static text jumped 00:01 -> 0:02
     *  (+2s glitch) and shrank the pill (MM:SS -> M:SS).
     *  Minutes stay two-digit, so the small pill keeps
     *  one permanent width from set to fade. */
    static String timerText(long remainingMs) {
        long secs = Math.max(0L, remainingMs / 1000L);
        long h = secs / 3600L, m = (secs % 3600L) / 60L,
                sec = secs % 60L;
        return h > 0L
                ? String.format(java.util.Locale.US,
                        "%d:%02d:%02d", h, m, sec)
                : String.format(java.util.Locale.US,
                        "%02d:%02d", m, sec);
    }

    static void updateOne(Context ctx, AppWidgetManager mgr, int id) {
        int style = styleOf(mgr, id);
        Bundle opt = mgr.getAppWidgetOptions(id);
        // AS: options carry both orientations: portrait size is
        // minWidth x maxHeight, landscape is maxWidth x minHeight.
        // The old minWidth x minHeight pair matched neither, so
        // the background bitmap aspect was wrong and the launcher
        // cropped the top-right pattern / flattened the wave.
        boolean landscape = ctx.getResources().getConfiguration()
                .orientation == Configuration.ORIENTATION_LANDSCAPE;
        int w = opt != null ? opt.getInt(landscape
                ? AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH
                : AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 180) : 180;
        int h = opt != null ? opt.getInt(landscape
                ? AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT
                : AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, 110) : 110;
        if (w <= 0) w = 180;
        if (h <= 0) h = 110;
        // AU: fixed size, one compact layout per design.
        RemoteViews views = new RemoteViews(ctx.getPackageName(),
                STYLE_LAYOUTS[Math.max(0, Math.min(style,
                        STYLE_LAYOUTS.length - 1))]);
        // AR: exact-size background bitmap for this placed size.
        views.setImageViewBitmap(R.id.widgetNexRemoteBg,
                RemoteWidgetBgChunk.render(ctx, style, w, h));
        RemoteStoreChunk.Tv tv = selectedTv(ctx, id);
        views.setTextViewText(R.id.widgetNexRemoteTv, tv != null ? tv.label()
                : ctx.getString(R.string.widget_nexremote_choose_tv));
        // BP live timer pill for this widget's TV:
        // Chronometer counts down by itself (live, no
        // process kept alive); fade state shows the last
        // text while the pill retreats.
        long triggerAt = tv != null
                ? RemoteSleepChunk.triggerAtFor(ctx, tv) : 0L;
        if (triggerAt > 0L
                && fadedForTrigger != triggerAt) {
            long remain = triggerAt
                    - System.currentTimeMillis();
            views.setViewVisibility(
                    R.id.widgetNexRemoteTimer, View.VISIBLE);
            if (remain > FINAL_SWAP_MS) {
                views.setBoolean(
                        R.id.widgetNexRemoteTimerText,
                        "setCountDown", true);
                views.setChronometer(
                        R.id.widgetNexRemoteTimerText,
                        SystemClock.elapsedRealtime() + remain,
                        null, true);
            } else {
                views.setChronometer(
                        R.id.widgetNexRemoteTimerText,
                        SystemClock.elapsedRealtime() + remain,
                        null, false);
                views.setTextViewText(
                        R.id.widgetNexRemoteTimerText,
                        timerText(Math.max(0L, remain)));
            }
            scheduleExpiryHold(ctx, triggerAt, remain);
        } else if (fadeTextMs >= 0L && tv != null) {
            views.setViewVisibility(
                    R.id.widgetNexRemoteTimer, View.VISIBLE);
            views.setChronometer(
                    R.id.widgetNexRemoteTimerText,
                    0L, null, false);
            views.setTextViewText(
                    R.id.widgetNexRemoteTimerText,
                    timerText(fadeTextMs));
        } else {
            views.setViewVisibility(
                    R.id.widgetNexRemoteTimer, View.GONE);
        }
        if (pillAnimSupported(Build.VERSION.SDK_INT)) {
            views.setFloat(R.id.widgetNexRemoteTimer,
                    "setAlpha", pillAlpha);
            views.setFloat(R.id.widgetNexRemoteTimer,
                    "setTranslationX", pillShiftDp
                            * ctx.getResources()
                                    .getDisplayMetrics()
                                    .density);
        }
        // CE: valid selection + Remote shown -> direct to the
        // existing pad/task like the notification tap (instant,
        // preloaded page brought forward, no white trampoline
        // redirect, no CLEAR_TOP recreation). Config activity
        // only for placement/selection/enable fallback. The
        // PendingIntent is refreshed by updateAll on toggle /
        // profile / selection changes; a stale direct tap after
        // toggle-off lands on RemoteActivity's own gate, which
        // finishes without opening a dead pad.
        Intent open;
        if (tv != null && BottomNav.remoteTabShown(ctx)) {
            open = new Intent(ctx, RemoteActivity.class);
            open.putExtra(RemoteActivity.EXTRA_WIDGET_TV_TAG,
                    RemoteIdentityChunk.hostTag(tv.host));
            open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                    | Intent.FLAG_ACTIVITY_SINGLE_TOP
                    | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
        } else {
            open = new Intent(ctx, RemoteWidgetConfigActivity.class);
            open.putExtra(EXTRA_WIDGET_ID, id);
            open.putExtra(EXTRA_OPEN, true);
            open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                    | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        }
        open.setData(Uri.parse("nexremote://widget/" + id));
        PendingIntent pi = PendingIntent.getActivity(ctx, id, open,
                PendingIntent.FLAG_UPDATE_CURRENT
                        | PendingIntent.FLAG_IMMUTABLE);
        views.setOnClickPendingIntent(R.id.widgetNexRemoteRoot, pi);
        mgr.updateAppWidget(id, views);
    }
    static void updateAll(Context ctx) {
        try {
            AppWidgetManager mgr = AppWidgetManager.getInstance(ctx);
            for (Class<?> cls : PROVIDERS) {
                int[] ids = mgr.getAppWidgetIds(
                        new ComponentName(ctx, cls));
                for (int id : ids) updateOne(ctx, mgr, id);
            }
        } catch (Exception ignored) {}
    }
    @Override public void onUpdate(Context ctx,
            AppWidgetManager mgr, int[] ids) {
        for (int id : ids) updateOne(ctx, mgr, id);
    }
    @Override public void onAppWidgetOptionsChanged(Context ctx,
            AppWidgetManager mgr, int id, Bundle newOptions) {
        // AK: existing widgets resize live; re-render scaled.
        updateOne(ctx, mgr, id);
    }
    @Override public void onDeleted(Context ctx, int[] ids) {
        SharedPreferences.Editor e = prefs(ctx).edit();
        for (int id : ids) e.remove(KEY_PREFIX + id);
        e.apply();
    }
}
