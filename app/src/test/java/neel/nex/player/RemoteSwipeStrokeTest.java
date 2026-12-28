package neel.nex.player;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class RemoteSwipeStrokeTest {
    private static final int NONE = RemoteSwipeStrokeChunk.DIR_NONE;
    private static final int RIGHT = RemoteSwipeStrokeChunk.DIR_RIGHT;
    private static final int LEFT = RemoteSwipeStrokeChunk.DIR_LEFT;
    private static final int DOWN = RemoteSwipeStrokeChunk.DIR_DOWN;
    private static final int UP = RemoteSwipeStrokeChunk.DIR_UP;

    @Test public void oneStrokeOneArrowHoweverLongOrFast() {
        RemoteSwipeStrokeChunk s = new RemoteSwipeStrokeChunk();
        s.begin(0, 0, 0);
        assertEquals(NONE, s.onMove(20, 0, 10));      // under threshold
        assertEquals(RIGHT, s.onMove(40, 0, 20));     // stroke: exactly 1
        assertEquals(NONE, s.onMove(200, 0, 30));     // long: still 1
        assertEquals(NONE, s.onMove(400, 0, 40));     // fast: still 1
        assertEquals(NONE, s.tick(100));              // no burst pending
        assertEquals(NONE, s.tick(619));              // first repeat not yet
        assertEquals(RIGHT, s.tick(620));             // dispatch + 0.6s
        assertEquals(NONE, s.tick(1069));
        assertEquals(RIGHT, s.tick(1070));            // then +0.45s
        assertEquals(NONE, s.tick(1319));
        assertEquals(RIGHT, s.tick(1320));            // then +0.25s
        assertEquals(RIGHT, s.tick(1570));            // then every 0.25s
        s.onUp(1900);
        assertEquals(NONE, s.tick(10000));            // release stops loop
    }

    @Test public void smallSwipeIsAlsoOneArrow() {
        RemoteSwipeStrokeChunk s = new RemoteSwipeStrokeChunk();
        s.begin(100, 100, 0);
        assertEquals(UP, s.onMove(100, 66, 300));     // slow, just past 32dp
        assertEquals(NONE, s.onMove(100, 60, 400));
        assertEquals(UP, s.tick(900));                // 300 + 0.6s
        assertEquals(UP, s.tick(1350));               // then +0.45s
        assertEquals(UP, s.tick(1600));               // then +0.25s
    }

    @Test public void lateTickNeverCatchUpBursts() {
        RemoteSwipeStrokeChunk s = new RemoteSwipeStrokeChunk();
        s.begin(0, 0, 0);
        assertEquals(RIGHT, s.onMove(40, 0, 0));
        assertEquals(RIGHT, s.tick(5000));            // timer stalled 5s
        assertEquals(NONE, s.tick(5001));             // one only, re-armed
        assertEquals(RIGHT, s.tick(5450));            // next is +0.45s
    }

    @Test public void directionChangeFiresImmediatelyAndRearms() {
        RemoteSwipeStrokeChunk s = new RemoteSwipeStrokeChunk();
        s.begin(0, 0, 0);
        assertEquals(RIGHT, s.onMove(60, 0, 0));
        assertEquals(NONE, s.onMove(60, 20, 100));    // cross drift < 28dp
        assertEquals(DOWN, s.onMove(60, 40, 200));    // new stroke, now
        assertEquals(NONE, s.tick(600));              // old repeat cancelled
        assertEquals(DOWN, s.tick(800));              // 200 + 0.6s, cadence reset
        assertEquals(DOWN, s.tick(1250));             // then +0.45s
    }

    @Test public void reversalFromExtremeFiresNewStroke() {
        RemoteSwipeStrokeChunk s = new RemoteSwipeStrokeChunk();
        s.begin(0, 0, 0);
        assertEquals(RIGHT, s.onMove(100, 0, 0));
        assertEquals(NONE, s.onMove(80, 0, 100));     // 20dp back: jitter zone
        assertEquals(LEFT, s.onMove(65, 0, 200));     // 35dp back: new stroke
        assertEquals(LEFT, s.tick(800));              // 200 + 0.6s
    }

    @Test public void returnToAnchorEndsStrokeFreshNextMove() {
        RemoteSwipeStrokeChunk s = new RemoteSwipeStrokeChunk();
        s.begin(0, 0, 0);
        assertEquals(RIGHT, s.onMove(50, 0, 0));
        assertEquals(NONE, s.onMove(5, 0, 300));      // back near anchor
        assertFalse(s.isStroking());
        assertEquals(NONE, s.tick(600));              // repeat cancelled
        assertEquals(DOWN, s.onMove(5, 45, 400));     // fresh stroke, any dir
    }

    @Test public void diagonalWaitsForCommit() {
        RemoteSwipeStrokeChunk s = new RemoteSwipeStrokeChunk();
        s.begin(0, 0, 0);
        assertEquals(NONE, s.onMove(40, 40, 50));     // ambiguous diagonal
        assertEquals(RIGHT, s.onMove(80, 45, 100));   // commits horizontal
    }

    @Test public void tapHoldAndTwoFinger() {
        RemoteSwipeStrokeChunk s = new RemoteSwipeStrokeChunk();
        s.begin(0, 0, 0);
        assertEquals(RemoteSwipeStrokeChunk.EVENT_TAP, s.onUp(150));

        s.begin(0, 0, 0);
        assertEquals(NONE, s.tick(499));
        assertEquals(NONE, s.tick(500));
        assertEquals(RemoteSwipeStrokeChunk.EVENT_HOLD, s.lastEvent());
        assertEquals(NONE, s.onMove(60, 0, 600));     // hold is not a stroke
        assertEquals(RemoteSwipeStrokeChunk.EVENT_NONE, s.onUp(700));

        s.begin(0, 0, 0);
        assertEquals(RIGHT, s.onMove(50, 0, 0));
        assertEquals(RemoteSwipeStrokeChunk.EVENT_TWO_FINGER, s.onSecondFingerDown());
        assertEquals(NONE, s.tick(5000));             // repeat cancelled
        assertEquals(NONE, s.onMove(0, 80, 100));     // suppressed till all up
        s.onUp(200);
        s.begin(0, 0, 300);                           // next gesture clean
        assertEquals(DOWN, s.onMove(0, 50, 350));
    }

    @Test public void tickSchedulingAndKeyMap() {
        RemoteSwipeStrokeChunk s = new RemoteSwipeStrokeChunk();
        assertEquals(-1, s.nextTickDelayMs(0));
        s.begin(0, 0, 0);
        assertEquals(500, s.nextTickDelayMs(0));      // hold timer
        assertEquals(RIGHT, s.onMove(40, 0, 100));
        assertEquals(600, s.nextTickDelayMs(100));    // repeat timer
        assertTrue(s.isStroking());
        assertEquals(RemoteSessionChunk.KEY_RIGHT, RemoteSwipeStrokeChunk.keyCodeFor(RIGHT));
        assertEquals(RemoteSessionChunk.KEY_UP, RemoteSwipeStrokeChunk.keyCodeFor(UP));
        assertEquals(0, RemoteSwipeStrokeChunk.keyCodeFor(NONE));
    }

    @Test public void acceleratingCadenceEveryDirection() {
        // Stroke at t=100 in each direction: repeats at
        // +0.6s, +0.45s, +0.25s, +0.25s -- identical all four ways.
        int[] dirs = {RIGHT, LEFT, DOWN, UP};
        float[][] pts = {{40, 0}, {-40, 0}, {0, 40}, {0, -40}};
        for (int i = 0; i < dirs.length; i++) {
            RemoteSwipeStrokeChunk s = new RemoteSwipeStrokeChunk();
            s.begin(0, 0, 0);
            assertEquals(dirs[i], s.onMove(pts[i][0], pts[i][1], 100));
            assertEquals(NONE, s.tick(699));
            assertEquals(dirs[i], s.tick(700));       // +0.6s
            assertEquals(NONE, s.tick(1149));
            assertEquals(dirs[i], s.tick(1150));      // +0.45s
            assertEquals(dirs[i], s.tick(1400));      // +0.25s
            assertEquals(dirs[i], s.tick(1650));      // +0.25s
            s.onUp(2000);
            assertEquals(NONE, s.tick(10000));
        }
    }

    @Test public void naturalArcIsOneStrokeNotAlternatingCommands() {
        // One rightward swipe with a natural downward arc: the
        // cross-axis drift must not fire phantom DOWN/RIGHT
        // alternation (the many-commands-one-works bug).
        RemoteSwipeStrokeChunk s = new RemoteSwipeStrokeChunk();
        s.begin(0, 0, 0);
        assertEquals(RIGHT, s.onMove(40, 10, 10));
        assertEquals(NONE, s.onMove(80, 30, 20));
        assertEquals(NONE, s.onMove(120, 50, 30));
        assertEquals(NONE, s.onMove(160, 70, 40));
        assertEquals(NONE, s.onMove(200, 90, 50));
        // A deliberate turn down from the furthest point still
        // fires a new stroke immediately.
        assertEquals(DOWN, s.onMove(200, 125, 60));
        assertEquals(DOWN, s.tick(660));              // 60 + 0.6s
    }

    @Test public void verticalArcIsOneStrokeToo() {
        RemoteSwipeStrokeChunk s = new RemoteSwipeStrokeChunk();
        s.begin(0, 0, 0);
        assertEquals(DOWN, s.onMove(10, 40, 10));
        assertEquals(NONE, s.onMove(30, 80, 20));
        assertEquals(NONE, s.onMove(50, 120, 30));
        assertEquals(NONE, s.onMove(70, 160, 40));
        assertEquals(RIGHT, s.onMove(105, 160, 50));  // deliberate turn
    }
}
