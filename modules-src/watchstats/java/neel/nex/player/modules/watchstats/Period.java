package neel.nex.player.modules.watchstats;

import java.util.ArrayList;
import java.util.Calendar;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;

/** The four time ranges on the screen and their bars. Works on local day
 *  numbers, so calendar maths here is always done in UTC. */
enum Period {
    WEEK("Week", "This week"), MONTH("Month", "This month"),
    YEAR("Year", "This year"), ALL("All time", "All time");

    static final class Bar {
        final String label;
        final long ms;

        Bar(String label, long ms) {
            this.label = label;
            this.ms = ms;
        }
    }

    private static final String[] DAYS = {"Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun"};
    private static final String[] MONTHS = {"Jan", "Feb", "Mar", "Apr", "May", "Jun",
            "Jul", "Aug", "Sep", "Oct", "Nov", "Dec"};

    final String button, title;

    Period(String button, String title) {
        this.button = button;
        this.title = title;
    }

    private static Calendar cal(int day) {
        Calendar c = Calendar.getInstance(TimeZone.getTimeZone("UTC"), Locale.ROOT);
        c.setTimeInMillis(day * Stats.DAY_MS);
        return c;
    }

    private static int first(int year, int month) {
        Calendar c = cal(0);
        c.set(year, month, 1);
        return Stats.epochDay(c.getTimeInMillis(), TimeZone.getTimeZone("UTC"));
    }

    /** First day of the range that holds {@code today}. */
    int from(int today) {
        Calendar c = cal(today);
        switch (this) {
            case WEEK: return today - (c.get(Calendar.DAY_OF_WEEK) + 5) % 7;
            case MONTH: return first(c.get(Calendar.YEAR), c.get(Calendar.MONTH));
            case YEAR: return first(c.get(Calendar.YEAR), 0);
            default: return Integer.MIN_VALUE;
        }
    }

    List<Bar> bars(Stats s, int today) {
        List<Bar> out = new ArrayList<>();
        Calendar c = cal(today);
        int year = c.get(Calendar.YEAR), start = from(today);
        switch (this) {
            case WEEK:
                for (int i = 0; i < 7; i++) out.add(new Bar(DAYS[i], s.total(start + i, start + i)));
                break;
            case MONTH:
                int n = c.getActualMaximum(Calendar.DAY_OF_MONTH);
                for (int i = 0; i < n; i++) {
                    out.add(new Bar(String.valueOf(i + 1), s.total(start + i, start + i)));
                }
                break;
            case YEAR:
                for (int m = 0; m < 12; m++) {
                    out.add(new Bar(MONTHS[m], s.total(first(year, m), first(year, m + 1) - 1)));
                }
                break;
            default:
                int y = s.days.isEmpty() ? year
                        : Math.min(year, cal(s.days.firstKey()).get(Calendar.YEAR));
                for (; y <= year; y++) {
                    out.add(new Bar(String.valueOf(y), s.total(first(y, 0), first(y + 1, 0) - 1)));
                }
        }
        return out;
    }
}
