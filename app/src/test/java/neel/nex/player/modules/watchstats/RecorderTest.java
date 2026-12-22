package neel.nex.player.modules.watchstats;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.TreeMap;

public class RecorderTest {
    private static final String EP = "/storage/emulated/0/Dark/1.mkv";
    private static final long LEN = 20 * 60_000;

    private static final class MemDays implements Days {
        final TreeMap<Integer, String> saved = new TreeMap<>();
        boolean paused;
        int writes;
        @Override public DayLog get(int day) { return DayLog.fromJson(saved.get(day)); }
        @Override public void put(int day, DayLog log) { writes++; saved.put(day, log.toJson()); }
        @Override public boolean paused() { return paused; }
    }

    private final MemDays days = new MemDays();
    private final Recorder r = new Recorder(days);
    private long pos, at;

    private void play(int events, int day) {
        for (int i = 0; i < events; i++) {
            r.position(pos, at, day);
            pos += 1000;
            at += 1000;
        }
    }

    @Test public void writesEveryHalfMinuteAndAtStop() {
        r.start(EP, LEN);
        play(30, 1);
        assertEquals(0, days.writes);
        play(1, 1);
        assertEquals(1, days.writes);
        play(9, 1);
        r.stop(pos, false);
        assertEquals(39_000, days.get(1).totalMs());
        assertEquals(2, days.writes);
        assertEquals("Dark", days.get(1).shows.get("dark").name);
    }

    @Test public void midnightSplitsTheTime() {
        r.start(EP, LEN);
        play(11, 1);
        play(5, 2);
        r.stop(pos, false);
        assertEquals(10_000, days.get(1).totalMs());
        assertEquals(5_000, days.get(2).totalMs());
    }

    @Test public void excludedFileWritesNothing() {
        r.start("http://127.0.0.1:4000/token", LEN);
        play(60, 1);
        r.stop(LEN, true);
        assertTrue(days.saved.isEmpty());
    }

    @Test public void pausedCountingWritesNothing() {
        days.paused = true;
        r.start(EP, LEN);
        play(60, 1);
        r.stop(LEN, true);
        assertTrue(days.saved.isEmpty());
    }

    @Test public void pausingMidVideoStopsCounting() {
        r.start(EP, LEN);
        play(11, 1);
        days.paused = true;
        play(60, 1);
        r.stop(LEN, true);
        assertEquals(10_000, days.get(1).totalMs());
        assertEquals(0, days.get(1).finished());
    }

    @Test public void finishedNearTheEnd() {
        r.start(EP, LEN);
        play(5, 1);
        r.stop(LEN * 80 / 100, false);
        assertEquals(0, days.get(1).finished());
        r.start(EP, LEN);
        play(5, 1);
        r.stop(LEN * 95 / 100, false);
        assertEquals(1, days.get(1).finished());
    }

    @Test public void longFilmTailIsThreeMinutes() {
        long film = 120 * 60_000;
        r.start(EP, film);
        play(5, 1);
        r.stop(film - 4 * 60_000, false);
        assertEquals(0, days.get(1).finished());
        r.start(EP, film);
        play(5, 1);
        r.stop(film - 2 * 60_000, false);
        assertEquals(1, days.get(1).finished());
    }

    @Test public void unknownLengthFinishesOnlyWhenCompleted() {
        r.start(EP, 0);
        play(5, 1);
        r.stop(pos, false);
        assertEquals(0, days.get(1).finished());
        r.start(EP, 0);
        play(5, 1);
        r.stop(pos, true);
        assertEquals(1, days.get(1).finished());
    }

    @Test public void completedWithNothingWatchedIsNotFinished() {
        r.start(EP, LEN);
        r.stop(LEN, true);
        assertTrue(days.saved.isEmpty());
    }

    @Test public void resetWhilePlayingDoesNotBringOldTimeBack() {
        r.start(EP, LEN);
        play(31, 1);
        days.saved.clear();
        play(10, 1);
        r.stop(pos, false);
        assertEquals(10_000, days.get(1).totalMs());
    }

    @Test public void finishCountsOnTheDayItWasWatched() {
        r.start(EP, LEN);
        play(5, 1);
        r.stop(LEN * 96 / 100, false);
        assertEquals(1, days.get(1).finished());
        assertTrue(days.get(2).isEmpty());
    }

    @Test public void finishAfterAResetLeavesNoEmptyShow() {
        r.start(EP, LEN);
        play(31, 1);
        days.saved.clear();
        r.stop(LEN, true);
        assertTrue(days.get(1).isEmpty());
    }

    @Test public void startingAnotherFileKeepsTheTimeSoFar() {
        r.start(EP, LEN);
        play(11, 1);
        r.start("/storage/emulated/0/Lost/1.mkv", LEN);
        assertEquals(10_000, days.get(1).totalMs());
    }
}
