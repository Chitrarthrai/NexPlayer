package neel.nex.player;

/**
 * Google-style swipe stroke state machine for the remote touchpad.
 * Pure: no Android types, threads, or clock reads. The caller passes
 * positions in dp and monotonic ms, dispatches a returned DIR_* as exactly
 * one SHORT arrow, and schedules {@link #tick(long)} after
 * {@link #nextTickDelayMs(long)} while the finger is down.
 *
 * Model (device verdict, test 7.0.5): one stroke is one arrow, whether the
 * swipe is small or long, slow or fast -- travel beyond the stroke
 * threshold earns nothing. While the finger stays down and displaced in
 * the stroke direction (any of the four), the same arrow repeats on an
 * accelerating cadence: first repeat after {@link #REPEAT_MS} (~0.6s),
 * next after {@link #REPEAT2_MS} (~0.45s), then every
 * {@link #REPEAT3_MS} (~0.25s). A new stroke (direction change or fresh
 * displacement) restarts the cadence from 0.6s. Release stops
 * everything; nothing is pending, so
 * nothing can burst or replay after lift. Moving {@link #CHANGE_DP} in a
 * new dominant direction from the stroke's furthest point is a new
 * stroke: it fires immediately in the new direction and re-arms the
 * repeat timer. Returning to within {@link #RETURN_DP} of the touch-down
 * anchor also ends the stroke, so the next displacement is a fresh
 * stroke in whatever direction it goes.
 *
 * This replaces travel-step pacing (RemoteSwipeMathChunk): sensitivity
 * no longer scales with swipe length or speed at all.
 */
final class RemoteSwipeStrokeChunk {
    public static final int DIR_NONE = 0, DIR_RIGHT = 1, DIR_LEFT = 2, DIR_DOWN = 3, DIR_UP = 4;

    /** Events returned by onUp/onSecondFingerDown/tick instead of a DIR_*. */
    public static final int EVENT_NONE = 0, EVENT_TAP = 1, EVENT_HOLD = 2, EVENT_TWO_FINGER = 3;

    /** Displacement from touch-down that makes a stroke (one arrow). */
    public static final float STROKE_DP = 24f;
    /** Travel from the stroke's furthest point that makes a new stroke. */
    public static final float CHANGE_DP = 24f;
    /** Back within this of the anchor: stroke ends, next move is fresh. */
    public static final float RETURN_DP = 12f;
    /** Dominant axis must beat the other axis by this ratio, else wait. */
    public static final float DOMINANCE = 1.3f;
    /** Held-displaced repeat cadence: 0.6s, then 0.45s, then 0.25s. */
    public static final long REPEAT_MS = 600;
    public static final long REPEAT2_MS = 450;
    public static final long REPEAT3_MS = 250;
    /** Tap: up within this long and never displaced past TAP_DP. */
    public static final long TAP_MS = 250;
    public static final float TAP_DP = 12f;
    /** Stationary hold: EVENT_HOLD once at this long, then no stroke. */
    public static final long HOLD_MS = 500;

    private static final int IDLE = 0, TRACKING = 1, STROKE = 2, HELD = 3, MULTI = 4;

    private int state = IDLE;
    private float anchorX, anchorY;     // touch-down point
    private float extremeX, extremeY;   // furthest point of current stroke
    private float lastX, lastY;
    private float maxDisp;              // max displacement from anchor
    private long downMs;
    private int dir = DIR_NONE;
    private long repeatDueMs = Long.MAX_VALUE;
    private int repeatCount; // repeats already fired for this stroke
    private boolean holdFired;

    /** Finger down. Resets any previous gesture. */
    public void begin(float xDp, float yDp, long nowMs) {
        state = TRACKING;
        anchorX = extremeX = lastX = xDp;
        anchorY = extremeY = lastY = yDp;
        maxDisp = 0;
        downMs = nowMs;
        dir = DIR_NONE;
        repeatDueMs = Long.MAX_VALUE;
        repeatCount = 0;
        holdFired = false;
    }

    /**
     * Finger moved. Returns a DIR_* to dispatch as one SHORT arrow now
     * (stroke start or direction change), else DIR_NONE. Extra travel in
     * the same direction returns DIR_NONE however long/fast it is.
     */
    public int onMove(float xDp, float yDp, long nowMs) {
        if (state != TRACKING && state != STROKE) return DIR_NONE;
        lastX = xDp; lastY = yDp;
        float adx = xDp - anchorX, ady = yDp - anchorY;
        maxDisp = Math.max(maxDisp, Math.max(Math.abs(adx), Math.abs(ady)));

        if (state == TRACKING) {
            int d = dominantDir(adx, ady, STROKE_DP);
            if (d == DIR_NONE) return DIR_NONE;
            return startStroke(d, xDp, yDp, nowMs);
        }

        // STROKE: track the furthest point so a reversal/cross-axis move
        // is measured from where the finger actually got to, not from
        // where the stroke fired.
        if (projection(dir, xDp - extremeX, yDp - extremeY) > 0) {
            // Advance the extreme to the furthest point reached, both
            // coordinates. Updating only the stroke axis left the
            // cross-axis extreme at the stroke's start point, so the
            // natural arc of one swipe accumulated cross-axis travel
            // until it fired a phantom direction change, then another
            // back -- many alternating commands from a single swipe,
            // most cancelling out on the TV. From the true furthest
            // point, only a deliberate turn/reversal of CHANGE_DP
            // starts a new stroke.
            extremeX = xDp;
            extremeY = yDp;
        }
        // Returned near the anchor: stroke over, re-anchor here so the
        // next displacement is a fresh stroke (any direction, immediate).
        if (Math.max(Math.abs(adx), Math.abs(ady)) <= RETURN_DP) {
            state = TRACKING;
            dir = DIR_NONE;
            repeatDueMs = Long.MAX_VALUE;
            repeatCount = 0;
            anchorX = extremeX = xDp;
            anchorY = extremeY = yDp;
            downMs = nowMs;      // tap/hold timing restarts from re-anchor
            maxDisp = 0;
            holdFired = false;
            return DIR_NONE;
        }
        // Direction change: enough travel from the extreme in a new
        // dominant direction fires a new stroke immediately.
        int d = dominantDir(xDp - extremeX, yDp - extremeY, CHANGE_DP);
        if (d != DIR_NONE && d != dir) return startStroke(d, xDp, yDp, nowMs);
        return DIR_NONE;
    }

    /**
     * Timer tick while down. Returns a DIR_* repeat arrow when due, or
     * EVENT_HOLD (as a negative-free separate channel: check
     * {@link #lastEvent()}), else DIR_NONE. A late tick fires at most
     * once and re-arms from now -- never a catch-up burst.
     */
    public int tick(long nowMs) {
        lastEvent = EVENT_NONE;
        if (state == STROKE && nowMs >= repeatDueMs) {
            repeatCount++;
            // Accelerating cadence, same in every direction:
            // stroke -> 0.6s -> 0.45s -> 0.25s -> 0.25s ...
            repeatDueMs = nowMs + (repeatCount == 1
                    ? REPEAT2_MS : REPEAT3_MS);
            return dir;
        }
        if (state == TRACKING && !holdFired && maxDisp <= TAP_DP
                && nowMs - downMs >= HOLD_MS) {
            holdFired = true;
            state = HELD; // a hold is not also a stroke; wait for release
            lastEvent = EVENT_HOLD;
        }
        return DIR_NONE;
    }

    private int lastEvent = EVENT_NONE;
    /** EVENT_HOLD if the last tick() fired it, else EVENT_NONE. */
    public int lastEvent() { return lastEvent; }

    /** Second finger down: cancel stroke/repeat, suppress until all up. */
    public int onSecondFingerDown() {
        if (state == IDLE || state == MULTI) return EVENT_NONE;
        state = MULTI;
        dir = DIR_NONE;
        repeatDueMs = Long.MAX_VALUE;
        repeatCount = 0;
        return EVENT_TWO_FINGER;
    }

    /**
     * Finger up / cancel. Returns EVENT_TAP for a quick stationary tap
     * (caller maps it, e.g. KEY_CENTER), else EVENT_NONE. After this,
     * tick() can never fire: release stops the loop dead.
     */
    public int onUp(long nowMs) {
        int ev = EVENT_NONE;
        if (state == TRACKING && !holdFired && maxDisp <= TAP_DP
                && nowMs - downMs <= TAP_MS) ev = EVENT_TAP;
        state = IDLE;
        dir = DIR_NONE;
        repeatDueMs = Long.MAX_VALUE;
        repeatCount = 0;
        return ev;
    }

    /** Cancel without tap semantics (ACTION_CANCEL, detach, page hide). */
    public void cancel() {
        state = IDLE;
        dir = DIR_NONE;
        repeatDueMs = Long.MAX_VALUE;
        repeatCount = 0;
    }

    /** Ms until the caller should tick again, or -1 if no tick needed. */
    public long nextTickDelayMs(long nowMs) {
        if (state == STROKE) return Math.max(0, repeatDueMs - nowMs);
        if (state == TRACKING && !holdFired && maxDisp <= TAP_DP)
            return Math.max(0, downMs + HOLD_MS - nowMs);
        return -1;
    }

    public int direction() { return dir; }
    public boolean isDown() { return state != IDLE; }
    /** True while a stroke is live and repeats are armed. */
    public boolean isStroking() { return state == STROKE; }

    /** Map a DIR_* to the session D-pad key code (DIR_NONE -> 0). */
    public static int keyCodeFor(int dir) {
        switch (dir) {
            case DIR_RIGHT: return RemoteSessionChunk.KEY_RIGHT;
            case DIR_LEFT: return RemoteSessionChunk.KEY_LEFT;
            case DIR_DOWN: return RemoteSessionChunk.KEY_DOWN;
            case DIR_UP: return RemoteSessionChunk.KEY_UP;
            default: return 0;
        }
    }

    private int startStroke(int d, float xDp, float yDp, long nowMs) {
        state = STROKE;
        dir = d;
        extremeX = xDp; extremeY = yDp;
        repeatCount = 0;
        repeatDueMs = nowMs + REPEAT_MS; // first repeat a full ~0.6s later
        return d;
    }

    /** Dominant direction if displacement >= minDp and clearly one axis. */
    private static int dominantDir(float dx, float dy, float minDp) {
        float ax = Math.abs(dx), ay = Math.abs(dy);
        if (Math.max(ax, ay) < minDp) return DIR_NONE;
        if (ax >= ay * DOMINANCE) return dx > 0 ? DIR_RIGHT : DIR_LEFT;
        if (ay >= ax * DOMINANCE) return dy > 0 ? DIR_DOWN : DIR_UP;
        return DIR_NONE; // diagonal: wait for the finger to commit
    }

    private static float projection(int dir, float dx, float dy) {
        switch (dir) {
            case DIR_RIGHT: return dx;
            case DIR_LEFT: return -dx;
            case DIR_DOWN: return dy;
            case DIR_UP: return -dy;
            default: return 0;
        }
    }
}
