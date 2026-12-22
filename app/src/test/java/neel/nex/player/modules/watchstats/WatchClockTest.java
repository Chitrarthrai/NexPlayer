package neel.nex.player.modules.watchstats;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

public class WatchClockTest {
    private final WatchClock c = new WatchClock();

    @Test public void normalPlay() {
        assertEquals(0, c.onPosition(60_000, 5_000));
        assertEquals(1000, c.onPosition(61_000, 6_000));
    }

    @Test public void speedCountsRealTime() {
        c.onPosition(0, 0);
        assertEquals(1000, c.onPosition(2000, 1000));
        assertEquals(1000, c.onPosition(2500, 2000));
    }

    @Test public void jumpsAddNothing() {
        c.onPosition(20_000, 0);
        assertEquals(0, c.onPosition(31_000, 1000));
        assertEquals(1000, c.onPosition(32_000, 2000));
        assertEquals(0, c.onPosition(22_000, 3000));
        assertEquals(1000, c.onPosition(23_000, 4000));
    }

    @Test public void longPauseThenSeekAddsNothing() {
        c.onPosition(0, 0);
        assertEquals(0, c.onPosition(300_000, 600_000));
    }

    @Test public void shortPauseAddsOnlyThePlayedPart() {
        c.onPosition(0, 0);
        assertEquals(1000, c.onPosition(500, 4000));
    }

    @Test public void resetStartsOver() {
        c.onPosition(0, 0);
        c.reset();
        assertEquals(0, c.onPosition(1000, 1000));
    }
}
