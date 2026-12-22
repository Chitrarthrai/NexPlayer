package neel.nex.player.modules.watchstats;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

import java.util.List;
import java.util.TimeZone;
import java.util.TreeMap;

public class StatsTest {
    private static final long MIN = 60_000;
    private final TreeMap<Integer, DayLog> days = new TreeMap<>();

    private void watch(int day, String show, String file, long minutes) {
        DayLog d = days.get(day);
        if (d == null) days.put(day, d = new DayLog());
        d.addTime(show, file, minutes * MIN);
    }

    @Test public void topShows() {
        watch(1, "Dark", "a", 20);
        watch(2, "Dark", "a", 20);
        watch(2, "Dark", "b", 5);
        watch(2, "Lost", "c", 60);
        watch(2, "", "x", 100);
        watch(3, "Beta", "d", 45);
        Stats s = new Stats(days);
        List<Stats.ShowRow> top = s.top(1, 3, 10);
        assertEquals(3, top.size());
        assertEquals("Lost", top.get(0).name);
        assertEquals("Beta", top.get(1).name);
        assertEquals("Dark", top.get(2).name);
        assertEquals(2, top.get(2).episodes);
        assertEquals(45 * MIN, top.get(2).ms);
        assertEquals(250 * MIN, s.total(1, 3));
        assertEquals(20 * MIN, s.total(1, 1));
        assertEquals(1, s.top(1, 3, 1).size());
    }

    @Test public void finishedInRange() {
        watch(1, "Dark", "a", 20);
        days.get(1).addFinished("Dark", "a");
        assertEquals(1, new Stats(days).finished(0, 5));
        assertEquals(0, new Stats(days).finished(2, 5));
    }

    @Test public void streakSurvivesAnUnfinishedToday() {
        for (int d = 5; d < 10; d++) watch(d, "Dark", "a", 10);
        watch(10, "Dark", "a", 9);
        assertEquals(5, new Stats(days).currentStreak(10));
        assertEquals(0, new Stats(days).currentStreak(11));
        watch(10, "Dark", "a", 1);
        assertEquals(6, new Stats(days).currentStreak(10));
    }

    @Test public void bestStreakInTheMiddle() {
        watch(1, "D", "a", 10);
        for (int d = 3; d < 7; d++) watch(d, "D", "a", 10);
        watch(9, "D", "a", 10);
        assertEquals(4, new Stats(days).bestStreak());
        assertEquals(0, new Stats(new TreeMap<>()).bestStreak());
    }

    @Test public void hoursText() {
        assertEquals("0 m", Stats.hours(0));
        assertEquals("0 m", Stats.hours(59_000));
        assertEquals("45 m", Stats.hours(45 * MIN));
        assertEquals("6 h 20 m", Stats.hours(380 * MIN));
    }

    @Test public void daysChangeAtLocalMidnight() {
        TimeZone ist = TimeZone.getTimeZone("Asia/Kolkata");
        long midnight = 1798050600000L; // 2026-12-24 00:00 IST
        assertEquals(Stats.epochDay(midnight - MIN, ist) + 1, Stats.epochDay(midnight + MIN, ist));
    }

    @Test public void screenTexts() {
        assertEquals("Watch 10 minutes a day to start a streak", StatsScreen.streakText(0, 0));
        assertEquals("No streak now \u00B7 best 4", StatsScreen.streakText(0, 4));
        assertEquals("5-day streak \u00B7 best 12", StatsScreen.streakText(5, 12));
        assertEquals("1 episode", StatsScreen.count(1, "episode"));
        assertEquals("0 videos", StatsScreen.count(0, "video"));
    }
}
