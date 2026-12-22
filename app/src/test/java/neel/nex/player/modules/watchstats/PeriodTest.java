package neel.nex.player.modules.watchstats;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

import java.util.List;
import java.util.TreeMap;

public class PeriodTest {
    private static final int DEC_23_2026 = 20810; // a Wednesday
    private static final int FEB_10_2028 = 21224;
    private final TreeMap<Integer, DayLog> days = new TreeMap<>();

    private void watch(int day, long ms) {
        DayLog d = new DayLog();
        d.addTime("Dark", "a", ms);
        days.put(day, d);
    }

    @Test public void weekIsMondayToSunday() {
        watch(DEC_23_2026, 700);
        watch(DEC_23_2026 - 3, 900); // the Sunday before
        assertEquals(DEC_23_2026 - 2, Period.WEEK.from(DEC_23_2026));
        List<Period.Bar> b = Period.WEEK.bars(new Stats(days), DEC_23_2026);
        assertEquals(7, b.size());
        assertEquals("Mon", b.get(0).label);
        assertEquals(700, b.get(2).ms);
        assertEquals("Sun", b.get(6).label);
        assertEquals(0, b.get(6).ms);
        assertEquals(DEC_23_2026 + 4 - 6, Period.WEEK.from(DEC_23_2026 + 4)); // on Sunday
    }

    @Test public void monthHasOneBarPerDay() {
        watch(DEC_23_2026, 700);
        List<Period.Bar> b = Period.MONTH.bars(new Stats(days), DEC_23_2026);
        assertEquals(31, b.size());
        assertEquals("23", b.get(22).label);
        assertEquals(700, b.get(22).ms);
        assertEquals(29, Period.MONTH.bars(new Stats(days), FEB_10_2028).size());
    }

    @Test public void yearHasTwelveBars() {
        watch(DEC_23_2026, 700);
        watch(DEC_23_2026 - 1, 100);
        List<Period.Bar> b = Period.YEAR.bars(new Stats(days), DEC_23_2026);
        assertEquals(12, b.size());
        assertEquals("Dec", b.get(11).label);
        assertEquals(800, b.get(11).ms);
    }

    @Test public void allTimeHasOneBarPerYear() {
        watch(DEC_23_2026, 700);
        watch(FEB_10_2028, 50);
        List<Period.Bar> b = Period.ALL.bars(new Stats(days), FEB_10_2028);
        assertEquals(3, b.size());
        assertEquals("2026", b.get(0).label);
        assertEquals(700, b.get(0).ms);
        assertEquals(0, b.get(1).ms);
        assertEquals(50, b.get(2).ms);
        assertEquals(750, new Stats(days).total(Period.ALL.from(FEB_10_2028), FEB_10_2028));
    }

    @Test public void allTimeWithNothingSaved() {
        List<Period.Bar> b = Period.ALL.bars(new Stats(days), DEC_23_2026);
        assertEquals(1, b.size());
        assertEquals(0, b.get(0).ms);
    }
}
