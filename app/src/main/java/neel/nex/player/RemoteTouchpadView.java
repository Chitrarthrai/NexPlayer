package neel.nex.player;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.AttributeSet;
import android.view.HapticFeedbackConstants;
import android.os.Bundle;
import android.view.MotionEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.View;

/**
 * Swipe-control pad, Google TV remote stroke model (Neel's
 * device description): one swipe = one stroke = one arrow,
 * small or long, slow or fast. Keeping the finger down and
 * displaced repeats the stroke after 0.7 s, then 0.5 s,
 * then every 0.3 s, in every direction, until release,
 * return to the start point, or a direction change — which
 * fires a new stroke immediately in the new direction and
 * repeats on the same cadence. Travel earns nothing more, so
 * no burst ever queues on the TV. Tap = OK, hold 450 ms still
 * = long-OK (START_LONG, END_LONG always on release/cancel),
 * two-finger tap = Back, two-finger swipe = same one-stroke
 * model on the centroid. A haptic tick fires per stroke sent.
 * The surface itself is the layout background
 * (remote_touchpad_bg / pad assets); this view only reads
 * touches.
 */
final class RemoteTouchpadView extends View {

    interface OnKeyListener {
        /** @return true if the key was accepted (sent or
         *  queued); haptics fire only then, never for a
         *  refused press. */
        boolean onKey(int keyCode, int direction);
    }

    private static final long TAP_MS = 300L;
    private static final long TWO_FINGER_TAP_MS = 400L;
    private static final long LONG_OK_MS = 450L;
    private static final float TAP_SLOP_DP = 10f;

    private final RemoteSwipeStrokeChunk stroke =
            new RemoteSwipeStrokeChunk();
    private final RemoteSwipeStrokeChunk twoStroke =
            new RemoteSwipeStrokeChunk();
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final float density;

    private OnKeyListener listener;
    private long downAt;
    private float downX, downY, lastX, lastY, maxMoveDp;
    private boolean longSent;
    private boolean twoFinger;
    private boolean twoMoved;
    private boolean gestureConsumed;
    /** An arrow already fired this gesture: a later
     *  two-finger tap must not also fire Back (A22). */
    private boolean strokeFired;
    private boolean suppressClick;
    private long twoDownAt;
    private float twoDownX, twoDownY, twoLastX, twoLastY;

    private final Runnable longOk = new Runnable() {
        @Override public void run() {
            if (!twoFinger && maxMoveDp < TAP_SLOP_DP
                    && !stroke.isStroking()) {
                longSent = true;
                if (fire(RemoteUiChunk.KEY_CENTER,
                        RemoteUiChunk.DIR_START_LONG)) {
                    performHapticFeedback(
                            HapticFeedbackConstants.LONG_PRESS);
                }
            }
        }
    };

    /** Held-displaced stroke repeat: the chunk fires on the
     *  0.7s -> 0.5s -> 0.3s cadence while displaced; tick
     *  scheduling is driven by its nextTickDelayMs. */
    private final Runnable tick = new Runnable() {
        @Override public void run() {
            long now = SystemClock.uptimeMillis();
            int dir = twoFinger ? twoStroke.tick(now)
                    : stroke.tick(now);
            int key = RemoteSwipeStrokeChunk.keyCodeFor(dir);
            if (key != 0) dispatchStroke(key);
            scheduleTick();
        }
    };

    RemoteTouchpadView(Context ctx) {
        super(ctx);
        density = getResources().getDisplayMetrics().density;
        setClickable(true);
        setFocusable(true);
    }

    RemoteTouchpadView(Context ctx, AttributeSet attrs) {
        super(ctx, attrs);
        density = getResources().getDisplayMetrics().density;
        setClickable(true);
        setFocusable(true);
    }

    void setOnKeyListener(OnKeyListener l) { listener = l; }

    private boolean fire(int keyCode, int direction) {
        OnKeyListener l = listener;
        return l != null && l.onKey(keyCode, direction);
    }

    /** One stroke actually sent: arrow + its haptic, only
     *  when the stroke was accepted. C (7.7.0): VIRTUAL_KEY,
     *  the same stronger type as a tap on this pad — the old
     *  CLOCK_TICK is the weakest constant and some OEMs drop
     *  it entirely, so swipes felt dead while taps buzzed.
     *  Every swipe path funnels here (one-finger, two-finger
     *  centroid, direction change, held-displaced repeat), so
     *  all of them match the tap now. No ignore-setting flag:
     *  performHapticFeedback honours the system haptic
     *  setting (and this view's) by default. */
    private void dispatchStroke(int keyCode) {
        strokeFired = true;
        if (fire(keyCode, RemoteUiChunk.DIR_SHORT)) {
            performHapticFeedback(
                    HapticFeedbackConstants.VIRTUAL_KEY);
        }
    }

    /** Stroke earned by a move: send it, restart tick cadence. */
    private void onStrokeDir(int dir) {
        int key = RemoteSwipeStrokeChunk.keyCodeFor(dir);
        if (key != 0) dispatchStroke(key);
        scheduleTick();
    }

    private void scheduleTick() {
        handler.removeCallbacks(tick);
        long now = SystemClock.uptimeMillis();
        long delay = twoFinger ? twoStroke.nextTickDelayMs(now)
                : stroke.nextTickDelayMs(now);
        // Only repeat ticks are scheduled here; hold-OK has its
        // own 450ms timer, so ignore the chunk's hold delay when
        // no stroke is live.
        boolean stroking = twoFinger ? twoStroke.isStroking()
                : stroke.isStroking();
        if (stroking && delay >= 0L) {
            handler.postDelayed(tick, delay);
        }
    }

    private void stopRepeat() {
        handler.removeCallbacks(tick);
    }

    @Override public boolean onTouchEvent(MotionEvent e) {
        long now = e.getEventTime();
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN: {
                downAt = now;
                downX = lastX = e.getX();
                downY = lastY = e.getY();
                maxMoveDp = 0f;
                longSent = false;
                twoFinger = false;
                twoMoved = false;
                gestureConsumed = false;
                strokeFired = false;
                stroke.begin(downX / density, downY / density, now);
                stopRepeat();
                handler.postDelayed(longOk, LONG_OK_MS);
                return true;
            }
            case MotionEvent.ACTION_POINTER_DOWN: {
                if (e.getPointerCount() == 2) {
                    twoFinger = true;
                    twoMoved = false;
                    twoDownAt = now;
                    handler.removeCallbacks(longOk);
                    stopRepeat();
                    releaseLong();
                    float[] c = centroid(e);
                    twoDownX = twoLastX = c[0];
                    twoDownY = twoLastY = c[1];
                    twoStroke.begin(twoDownX / density,
                            twoDownY / density, now);
                }
                return true;
            }
            case MotionEvent.ACTION_MOVE: {
                if (twoFinger && e.getPointerCount() >= 2) {
                    float[] c = centroid(e);
                    twoLastX = c[0];
                    twoLastY = c[1];
                    float dxDp = (twoLastX - twoDownX) / density;
                    float dyDp = (twoLastY - twoDownY) / density;
                    if (Math.hypot(dxDp, dyDp) >= TAP_SLOP_DP) {
                        twoMoved = true;
                    }
                    onStrokeDir(twoStroke.onMove(
                            twoLastX / density, twoLastY / density,
                            now));
                } else if (!twoFinger) {
                    lastX = e.getX();
                    lastY = e.getY();
                    float dxDp = (lastX - downX) / density;
                    float dyDp = (lastY - downY) / density;
                    maxMoveDp = Math.max(maxMoveDp,
                            (float) Math.hypot(dxDp, dyDp));
                    if (maxMoveDp >= TAP_SLOP_DP) {
                        handler.removeCallbacks(longOk);
                    }
                    onStrokeDir(stroke.onMove(lastX / density,
                            lastY / density, now));
                }
                return true;
            }
            case MotionEvent.ACTION_POINTER_UP: {
                // Only the 2 -> 1 transition ends a two-finger
                // gesture; a third finger lifting is ignored
                // (A22).
                if (!twoFinger || e.getPointerCount() != 2) {
                    return true;
                }
                stopRepeat();
                twoStroke.onUp(now);
                if (!twoMoved && !gestureConsumed && !strokeFired
                        && now - twoDownAt < TWO_FINGER_TAP_MS
                        && now - downAt < TWO_FINGER_TAP_MS) {
                    gestureConsumed = true;
                    if (fire(RemoteUiChunk.KEY_BACK,
                            RemoteUiChunk.DIR_SHORT)) {
                        performHapticFeedback(
                                HapticFeedbackConstants.VIRTUAL_KEY);
                    }
                }
                if (!gestureConsumed) {
                    // Re-anchor the remaining finger as a fresh
                    // one-finger stroke instead of leaving the
                    // pad dead until all fingers lift (A22).
                    // maxMoveDp at slop: its release is no tap.
                    int remaining = 1 - e.getActionIndex();
                    twoFinger = false;
                    downAt = now;
                    downX = lastX = e.getX(remaining);
                    downY = lastY = e.getY(remaining);
                    maxMoveDp = TAP_SLOP_DP;
                    stroke.begin(downX / density,
                            downY / density, now);
                }
                return true;
            }
            case MotionEvent.ACTION_UP: {
                handler.removeCallbacks(longOk);
                stopRepeat();
                stroke.onUp(now);
                twoStroke.onUp(now);
                if (!gestureConsumed && !twoFinger) {
                    if (longSent) {
                        releaseLong();
                    } else if (now - downAt < TAP_MS
                            && maxMoveDp < TAP_SLOP_DP) {
                        if (fire(RemoteUiChunk.KEY_CENTER,
                                RemoteUiChunk.DIR_SHORT)) {
                            performHapticFeedback(
                                    HapticFeedbackConstants
                                            .VIRTUAL_KEY);
                        }
                    }
                } else {
                    releaseLong();
                }
                twoFinger = false;
                suppressClick = true;
                performClick();
                suppressClick = false;
                return true;
            }
            case MotionEvent.ACTION_CANCEL: {
                handler.removeCallbacks(longOk);
                stopRepeat();
                stroke.cancel();
                twoStroke.cancel();
                releaseLong();
                twoFinger = false;
                return true;
            }
            default:
                return super.onTouchEvent(e);
        }
    }

    private float[] centroid(MotionEvent e) {
        float x = 0f, y = 0f;
        int n = Math.min(2, e.getPointerCount());
        for (int i = 0; i < n; i++) {
            x += e.getX(i);
            y += e.getY(i);
        }
        return new float[]{x / n, y / n};
    }

    private void releaseLong() {
        if (longSent) {
            longSent = false;
            fire(RemoteUiChunk.KEY_CENTER,
                    RemoteUiChunk.DIR_END_LONG);
        }
    }

    /**
     * Mode switch / page close (VAPT L11): stop held-stroke
     * repeats and long-OK, cancel both strokes. Going GONE
     * does not detach the view, so without this the tick
     * timer kept firing arrows invisibly.
     */
    void stopRepeatAndRelease() {
        handler.removeCallbacks(longOk);
        stopRepeat();
        stroke.cancel();
        twoStroke.cancel();
        releaseLong();
        twoFinger = false;
        twoMoved = false;
        gestureConsumed = true;
    }

    @Override protected void onVisibilityChanged(View changedView,
            int visibility) {
        super.onVisibilityChanged(changedView, visibility);
        if (visibility != VISIBLE) stopRepeatAndRelease();
    }

    @Override protected void onWindowVisibilityChanged(int visibility) {
        super.onWindowVisibilityChanged(visibility);
        if (visibility != VISIBLE) stopRepeatAndRelease();
    }

    @Override protected void onDetachedFromWindow() {
        handler.removeCallbacks(longOk);
        stopRepeat();
        releaseLong();
        super.onDetachedFromWindow();
    }

    /** Accessibility activation is a real OK (A21); touch
     *  release suppresses it because the gesture already
     *  fired its own key. Scroll actions map to arrows. */
    @Override public boolean performClick() {
        super.performClick();
        if (!suppressClick && fire(RemoteUiChunk.KEY_CENTER,
                RemoteUiChunk.DIR_SHORT)) {
            performHapticFeedback(
                    HapticFeedbackConstants.VIRTUAL_KEY);
        }
        return true;
    }

    @Override public void onInitializeAccessibilityNodeInfo(
            AccessibilityNodeInfo info) {
        super.onInitializeAccessibilityNodeInfo(info);
        info.addAction(AccessibilityNodeInfo
                .AccessibilityAction.ACTION_SCROLL_UP);
        info.addAction(AccessibilityNodeInfo
                .AccessibilityAction.ACTION_SCROLL_DOWN);
        info.addAction(new AccessibilityNodeInfo.AccessibilityAction(0x10001, "Left"));
        info.addAction(new AccessibilityNodeInfo.AccessibilityAction(0x10002, "Right"));
    }

    @Override public boolean performAccessibilityAction(
            int action, Bundle args) {
        int key = action == AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_UP.getId()
                ? RemoteUiChunk.KEY_UP
                : action == AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_DOWN.getId()
                        ? RemoteUiChunk.KEY_DOWN
                        : action == 0x10001
                                ? RemoteUiChunk.KEY_LEFT
                                : action == 0x10002
                                        ? RemoteUiChunk.KEY_RIGHT : 0;
        if (key != 0) {
            if (fire(key, RemoteUiChunk.DIR_SHORT)) {
                performHapticFeedback(
                        HapticFeedbackConstants.VIRTUAL_KEY);
            }
            return true;
        }
        return super.performAccessibilityAction(action, args);
    }
}
