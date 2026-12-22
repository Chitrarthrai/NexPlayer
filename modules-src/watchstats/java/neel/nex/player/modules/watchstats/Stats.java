package neel.nex.player.modules.watchstats;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.SortedMap;
import java.util.TimeZone;

/** The numbers on the screen, worked out from the day records. Day
 *  numbers are local calendar days since 1970; ranges include both ends. */
final class Stats {
    static final long STREAK_MS = 10 * 60_000;
    static final long DAY_MS = 86_400_000;

    static final class ShowRow {
        final String name;
        long ms;
        int episodes;
        private final Set<String> files = new HashSet<>();

        ShowRow(String name) {
            this.name = name;
        }
    }

    final SortedMap<Integer, DayLog> days;

    Stats(SortedMap<Integer, DayLog> days) {
        this.days = days;
    }

    static int epochDay(long utcMs, TimeZone tz) {
        return (int) Math.floorDiv(utcMs + tz.getOffset(utcMs), DAY_MS);
    }

    private SortedMap<Integer, DayLog> range(int from, int to) {
        return days.subMap(from, to + 1);
    }

    long total(int from, int to) {
        long t = 0;
        for (DayLog d : range(from, to).values()) t += d.totalMs();
        return t;
    }

    int finished(int from, int to) {
        int n = 0;
        for (DayLog d : range(from, to).values()) n += d.finished();
        return n;
    }

    /** Most watched first. */
    List<ShowRow> top(int from, int to, int max) {
        Map<String, ShowRow> rows = new LinkedHashMap<>();
        for (DayLog d : range(from, to).values()) {
            for (Map.Entry<String, DayLog.Show> e : d.shows.entrySet()) {
                if (e.getKey().isEmpty()) continue;
                ShowRow r = rows.get(e.getKey());
                if (r == null) rows.put(e.getKey(), r = new ShowRow(e.getValue().name));
                r.ms += e.getValue().ms;
                r.files.addAll(e.getValue().files);
                r.episodes = r.files.size();
            }
        }
        List<ShowRow> out = new ArrayList<>(rows.values());
        Collections.sort(out, (a, b) -> a.ms != b.ms ? Long.compare(b.ms, a.ms)
                : a.name.compareToIgnoreCase(b.name));
        return out.size() > max ? new ArrayList<>(out.subList(0, max)) : out;
    }

    private boolean counts(int day) {
        DayLog d = days.get(day);
        return d != null && d.totalMs() >= STREAK_MS;
    }

    /** Days in a row up to today, or up to yesterday while today is
     *  still short. */
    int currentStreak(int today) {
        int day = counts(today) ? today : today - 1, n = 0;
        while (counts(day - n)) n++;
        return n;
    }

    int bestStreak() {
        int best = 0, run = 0, last = Integer.MIN_VALUE;
        for (int day : days.keySet()) {
            if (!counts(day)) continue;
            run = day - 1 == last ? run + 1 : 1;
            last = day;
            best = Math.max(best, run);
        }
        return best;
    }

    /** "6 h 20 m", "45 m". */
    static String hours(long ms) {
        long min = ms / 60_000;
        if (min < 60) return min + " m";
        return String.format(Locale.ROOT, "%d h %d m", min / 60, min % 60);
    }
}
