package neel.nex.player;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.os.Handler;
import android.os.Looper;
import android.util.AttributeSet;
import android.view.HapticFeedbackConstants;
import android.os.Bundle;
import android.view.MotionEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.View;

/**
 * Big circular D-pad: four direction zones around a centre OK,
 * drawn with the same FLAT palette as the button assets
 * (solid disc, hairline rim, mid-grey centre,
 * grey chevrons; light/dark/Dimm sets picked from nexBg).
 * Proportions
 * cloned from the Google TV reference: centre is a filled
 * muted disc ~39% of the disc diameter with no text, small
 * subtle chevrons near the edge.
 *
 * Feel (from the source remote Neel device-proved): a direction
 * fires on finger-down and repeats while held (first repeat
 * after 380 ms, then every 120 ms); sliding the finger into
 * another zone switches direction; centre is a tap for OK, or
 * hold 450 ms for long-OK (START_LONG, END_LONG always sent on
 * release/cancel so the TV never sees a stuck key).
 */
final class RemoteDpadView extends View {

    interface OnKeyListener {
        /** @return true if the key was accepted (sent or
         *  queued); haptics fire only then, never for a
         *  refused press. */
        boolean onKey(int keyCode, int direction);
    }

    private static final int ZONE_NONE = 0, ZONE_UP = 1, ZONE_DOWN = 2,
            ZONE_LEFT = 3, ZONE_RIGHT = 4, ZONE_CENTER = 5;
    private static final long REPEAT_FIRST_MS = 380L;
    private static final long REPEAT_MS = 120L;
    private static final long LONG_OK_MS = 450L;

    private final Paint disc = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint ring = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint highlight = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint chevron = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint centerFill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Handler handler = new Handler(Looper.getMainLooper());

    private OnKeyListener listener;
    private int pressedZone = ZONE_NONE;
    private int startedZone = ZONE_NONE;
    private int activePointerId = MotionEvent.INVALID_POINTER_ID;
    private boolean centerLongSent;
    private boolean suppressClick;

    private final Runnable repeat = new Runnable() {
        @Override public void run() {
            int key = keyFor(pressedZone);
            if (key != 0 && pressedZone != ZONE_CENTER) {
                if (fire(key, RemoteUiChunk.DIR_SHORT)) {
                    // Held-repeat step: subtle tick per
                    // accepted repeat, like a swipe step.
                    performHapticFeedback(
                            HapticFeedbackConstants.CLOCK_TICK);
                }
                handler.postDelayed(this, REPEAT_MS);
            }
        }
    };

    private final Runnable longOk = new Runnable() {
        @Override public void run() {
            if (pressedZone == ZONE_CENTER) {
                centerLongSent = true;
                if (fire(RemoteUiChunk.KEY_CENTER,
                        RemoteUiChunk.DIR_START_LONG)) {
                    performHapticFeedback(
                            HapticFeedbackConstants.LONG_PRESS);
                }
            }
        }
    };

    RemoteDpadView(Context ctx) { super(ctx); init(ctx); }
    RemoteDpadView(Context ctx, AttributeSet attrs) { super(ctx, attrs); init(ctx); }

    // Asset-set palette matching the flat buttons
    // (RemotePadChunk.applyRemoteAssets): solid fills only, no
    // gradient/gloss, per theme family from the page background.
    private int discColor, centerColor;

    private void init(Context ctx) {
        float d = getResources().getDisplayMetrics().density;
        int bg = Themes.color(ctx, R.attr.nexBg);
        int r = (bg >> 16) & 0xFF, g = (bg >> 8) & 0xFF, b = bg & 0xFF;
        int lum = (r * 299 + g * 587 + b * 114) / 1000;
        int rimColor, chevronColor, highlightColor;
        if (lum < 90) {          // dark: lifted disc, mid-gray rim
            discColor = 0xFF232527; rimColor = 0xFF565A5F;
            centerColor = 0xFF3A3D42;
            chevronColor = 0xFFB0B3B8; highlightColor = 0x33FFFFFF;
        } else if (r - b >= 8) { // Dimm: cream disc, soft-coral centre
            discColor = 0xFFE5D9CC; rimColor = 0xFFB9977A;
            centerColor = 0xFFEEBBB7;
            chevronColor = 0xFF6C4A47; highlightColor = 0x33000000;
        } else {                 // light: white+gray mix, flat
            discColor = 0xFFECECEC; rimColor = 0xFFD8D8D8;
            centerColor = 0xFFC9C9C9;
            chevronColor = 0xFF8A8A8A; highlightColor = 0x22000000;
        }
        disc.setColor(discColor);
        centerFill.setColor(centerColor);
        ring.setStyle(Paint.Style.STROKE);
        ring.setStrokeWidth(1.5f * d);
        ring.setColor(rimColor);
        highlight.setColor(highlightColor);
        chevron.setColor(chevronColor);
        chevron.setStyle(Paint.Style.STROKE);
        chevron.setStrokeWidth(3.2f * d);
        chevron.setStrokeCap(Paint.Cap.ROUND);
        chevron.setStrokeJoin(Paint.Join.ROUND);
        setClickable(true);
        setFocusable(true);
    }

    void setOnKeyListener(OnKeyListener l) { listener = l; }

    private boolean fire(int keyCode, int direction) {
        OnKeyListener l = listener;
        return l != null && l.onKey(keyCode, direction);
    }

    private static int keyFor(int zone) {
        switch (zone) {
            case ZONE_UP: return RemoteUiChunk.KEY_UP;
            case ZONE_DOWN: return RemoteUiChunk.KEY_DOWN;
            case ZONE_LEFT: return RemoteUiChunk.KEY_LEFT;
            case ZONE_RIGHT: return RemoteUiChunk.KEY_RIGHT;
            case ZONE_CENTER: return RemoteUiChunk.KEY_CENTER;
            default: return 0;
        }
    }

    @Override protected void onMeasure(int wSpec, int hSpec) {
        int w = MeasureSpec.getSize(wSpec);
        int h = MeasureSpec.getSize(hSpec);
        int size = Math.min(w, h);
        setMeasuredDimension(size, size);
    }

    @Override protected void onDraw(Canvas c) {
        float cx = getWidth() / 2f;
        float cy = getHeight() / 2f;
        float r = Math.min(cx, cy) - ring.getStrokeWidth();
        // Centre disc diameter ~39% of the whole disc.
        float centerR = r * 0.39f;

        c.drawCircle(cx, cy, r, disc);
        if (pressedZone != ZONE_NONE && pressedZone != ZONE_CENTER) {
            // Pressed direction sector, clipped inside the disc.
            float start = pressedZone == ZONE_RIGHT ? -45f
                    : pressedZone == ZONE_DOWN ? 45f
                    : pressedZone == ZONE_LEFT ? 135f : 225f;
            Path sector = new Path();
            sector.moveTo(cx, cy);
            sector.arcTo(new RectF(cx - r, cy - r, cx + r, cy + r),
                    start, 90f, false);
            sector.close();
            c.drawPath(sector, highlight);
        }
        // Filled centre disc, no OK text (reference shape);
        // lightened only while it is actually pressed.
        c.drawCircle(cx, cy, centerR, centerFill);
        if (pressedZone == ZONE_CENTER) {
            c.drawCircle(cx, cy, centerR, highlight);
        }
        c.drawCircle(cx, cy, centerR, ring);
        c.drawCircle(cx, cy, r, ring);

        float arm = r * 0.075f;         // chevron half-width
        float dist = r * 0.76f;         // chevron centre, near edge
        drawChevron(c, cx, cy - dist, 0, -1, arm);
        drawChevron(c, cx, cy + dist, 0, 1, arm);
        drawChevron(c, cx - dist, cy, -1, 0, arm);
        drawChevron(c, cx + dist, cy, 1, 0, arm);
    }

    private void drawChevron(Canvas c, float x, float y,
                             int dirX, int dirY, float arm) {
        // Tip points outward; arms trail back toward the centre.
        float tipX = x + dirX * arm * 0.7f;
        float tipY = y + dirY * arm * 0.7f;
        float backX = x - dirX * arm * 0.7f;
        float backY = y - dirY * arm * 0.7f;
        Path p = new Path();
        p.moveTo(backX - dirY * arm, backY - dirX * arm);
        p.lineTo(tipX, tipY);
        p.lineTo(backX + dirY * arm, backY + dirX * arm);
        c.drawPath(p, chevron);
    }

    private int zoneAt(float x, float y) {
        return zoneAt(x, y, ZONE_NONE);
    }

    /** Zone with boundary hysteresis (A21): while a direction
     *  is pressed, the other axis must win by 15% before the
     *  zone switches, so jitter on a diagonal does not fire
     *  alternating arrows. */
    private int zoneAt(float x, float y, int current) {
        float cx = getWidth() / 2f;
        float cy = getHeight() / 2f;
        float dx = x - cx;
        float dy = y - cy;
        float r = Math.min(cx, cy);
        float dist = (float) Math.hypot(dx, dy);
        if (dist > r) return ZONE_NONE;
        if (dist <= r * 0.39f) return ZONE_CENTER;
        float ax = Math.abs(dx), ay = Math.abs(dy);
        boolean horizontal = ax > ay;
        if (current == ZONE_LEFT || current == ZONE_RIGHT) {
            horizontal = ay <= ax * 1.15f;
        } else if (current == ZONE_UP || current == ZONE_DOWN) {
            horizontal = ax > ay * 1.15f;
        }
        if (horizontal) return dx > 0 ? ZONE_RIGHT : ZONE_LEFT;
        return dy > 0 ? ZONE_DOWN : ZONE_UP;
    }

    @Override public boolean onTouchEvent(MotionEvent e) {
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN: {
                int zone = zoneAt(e.getX(), e.getY());
                if (zone == ZONE_NONE) return false;
                activePointerId = e.getPointerId(0);
                startedZone = zone;
                press(zone);
                return true;
            }
            case MotionEvent.ACTION_POINTER_DOWN:
                // Extra fingers never steal the gesture (A21).
                return true;
            case MotionEvent.ACTION_MOVE: {
                int idx = e.findPointerIndex(activePointerId);
                if (idx < 0) return true;
                int zone = zoneAt(e.getX(idx), e.getY(idx),
                        pressedZone);
                // Sliding into the centre from a direction is
                // not an OK press (A21): centre only counts
                // when the gesture started there.
                if (zone == ZONE_CENTER
                        && startedZone != ZONE_CENTER) {
                    zone = ZONE_NONE;
                }
                if (zone != pressedZone) {
                    releaseCenterLong();
                    stopTimers();
                    if (zone == ZONE_NONE) {
                        pressedZone = ZONE_NONE;
                        invalidate();
                    } else {
                        press(zone);
                    }
                }
                return true;
            }
            case MotionEvent.ACTION_POINTER_UP: {
                if (e.getPointerId(e.getActionIndex())
                        == activePointerId) {
                    // The tracked finger lifted: end the press
                    // cleanly; remaining fingers are ignored
                    // until all lift (no coordinate jump).
                    releaseCenterLong();
                    stopTimers();
                    pressedZone = ZONE_NONE;
                    activePointerId =
                            MotionEvent.INVALID_POINTER_ID;
                    invalidate();
                }
                return true;
            }
            case MotionEvent.ACTION_UP: {
                boolean wasCenter = pressedZone == ZONE_CENTER
                        && startedZone == ZONE_CENTER;
                boolean longSent = centerLongSent;
                releaseCenterLong();
                stopTimers();
                pressedZone = ZONE_NONE;
                startedZone = ZONE_NONE;
                activePointerId = MotionEvent.INVALID_POINTER_ID;
                invalidate();
                if (wasCenter && !longSent
                        && fire(RemoteUiChunk.KEY_CENTER,
                                RemoteUiChunk.DIR_SHORT)) {
                    performHapticFeedback(
                            HapticFeedbackConstants.VIRTUAL_KEY);
                }
                suppressClick = true;
                performClick();
                suppressClick = false;
                return true;
            }
            case MotionEvent.ACTION_CANCEL: {
                releaseCenterLong();
                stopTimers();
                pressedZone = ZONE_NONE;
                startedZone = ZONE_NONE;
                activePointerId = MotionEvent.INVALID_POINTER_ID;
                invalidate();
                return true;
            }
            default:
                return super.onTouchEvent(e);
        }
    }

    private void press(int zone) {
        pressedZone = zone;
        centerLongSent = false;
        invalidate();
        if (zone == ZONE_CENTER) {
            // No key is sent yet (tap fires on release,
            // long-OK at LONG_OK_MS), so no tick yet either:
            // feedback means the input was accepted.
            handler.postDelayed(longOk, LONG_OK_MS);
        } else {
            if (fire(keyFor(zone), RemoteUiChunk.DIR_SHORT)) {
                performHapticFeedback(
                        HapticFeedbackConstants.VIRTUAL_KEY);
            }
            handler.postDelayed(repeat, REPEAT_FIRST_MS);
        }
    }

    private void releaseCenterLong() {
        if (centerLongSent) {
            centerLongSent = false;
            fire(RemoteUiChunk.KEY_CENTER, RemoteUiChunk.DIR_END_LONG);
        }
    }

    private void stopTimers() {
        handler.removeCallbacks(repeat);
        handler.removeCallbacks(longOk);
    }

    /**
     * Mode switch / page close (VAPT L11): stop any held
     * repeat, release a sent long-OK, forget the pressed zone.
     * Going GONE does not detach the view, so without this the
     * repeat timer kept firing arrows invisibly.
     */
    void stopRepeatAndRelease() {
        releaseCenterLong();
        stopTimers();
        pressedZone = ZONE_NONE;
        invalidate();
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
        releaseCenterLong();
        stopTimers();
        pressedZone = ZONE_NONE;
        startedZone = ZONE_NONE;
        activePointerId = MotionEvent.INVALID_POINTER_ID;
        super.onDetachedFromWindow();
    }

    /** Accessibility activation is a real OK (A21); touch
     *  release suppresses it because the gesture already
     *  fired its own key. Directional scroll actions map to
     *  the arrows. */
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
