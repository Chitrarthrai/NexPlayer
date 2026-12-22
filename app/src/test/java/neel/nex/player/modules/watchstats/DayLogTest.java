package neel.nex.player.modules.watchstats;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class DayLogTest {
    @Test public void roundTrip() {
        DayLog d = new DayLog();
        d.addTime("Dark", "a", 1000);
        d.addTime("", "b", 500);
        d.addFinished("Dark", "a");
        DayLog e = DayLog.fromJson(d.toJson());
        assertEquals(1500, e.totalMs());
        assertEquals(1, e.finished());
        assertEquals("Dark", e.shows.get("dark").name);
        assertEquals(1, e.shows.get("dark").files.size());
    }

    @Test public void showNamesIgnoreCase() {
        DayLog d = new DayLog();
        d.addTime("Dark", "a", 1000);
        d.addTime("dark", "b", 1000);
        assertEquals(1, d.shows.size());
        assertEquals("Dark", d.shows.get("dark").name);
        assertEquals(2000, d.shows.get("dark").ms);
    }

    @Test public void sameFileThreeTimesIsOneEpisodeAndOneFinish() {
        DayLog d = new DayLog();
        for (int i = 0; i < 3; i++) {
            d.addTime("Dark", "a", 1000);
            d.addFinished("Dark", "a");
        }
        assertEquals(1, d.shows.get("dark").files.size());
        assertEquals(1, d.finished());
    }

    @Test public void removeShowTakesItsHoursAndFinishes() {
        DayLog d = new DayLog();
        d.addTime("Dark", "a", 1000);
        d.addFinished("Dark", "a");
        d.addTime("Lost", "b", 700);
        d.removeShow("DARK");
        assertEquals(700, d.totalMs());
        assertEquals(0, d.finished());
        d.removeShow("Lost");
        assertTrue(d.isEmpty());
    }

    @Test public void damagedDayIsEmpty() {
        assertTrue(DayLog.fromJson("{bad").isEmpty());
        assertTrue(DayLog.fromJson(null).isEmpty());
        assertTrue(DayLog.fromJson("{\"s\":{\"x\":5}}").isEmpty());
    }
}
