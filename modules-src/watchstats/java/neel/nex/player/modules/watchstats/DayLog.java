package neel.nex.player.modules.watchstats;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** Everything watched on one day, per show. The show "" holds videos that
 *  count towards hours only. */
final class DayLog {
    static final class Show {
        String name = "";
        long ms;
        final Set<String> files = new LinkedHashSet<>();
        final Set<String> finished = new LinkedHashSet<>();
    }

    /** By lower-case show name. */
    final Map<String, Show> shows = new LinkedHashMap<>();

    private static String key(String show) {
        return show.toLowerCase(Locale.ROOT);
    }

    private Show show(String name) {
        Show s = shows.get(key(name));
        if (s == null) {
            s = new Show();
            s.name = name;
            shows.put(key(name), s);
        }
        return s;
    }

    void addTime(String show, String file, long ms) {
        Show s = show(show);
        s.ms += ms;
        s.files.add(file);
    }

    /** Only for a show with time on this day: after a reset or a removal
     *  a finish must not bring back an empty row. */
    void addFinished(String show, String file) {
        Show s = shows.get(key(show));
        if (s != null) s.finished.add(file);
    }

    void removeShow(String show) {
        shows.remove(key(show));
    }

    long totalMs() {
        long t = 0;
        for (Show s : shows.values()) t += s.ms;
        return t;
    }

    int finished() {
        int n = 0;
        for (Show s : shows.values()) n += s.finished.size();
        return n;
    }

    boolean isEmpty() {
        return shows.isEmpty();
    }

    String toJson() {
        try {
            JSONObject all = new JSONObject();
            for (Map.Entry<String, Show> e : shows.entrySet()) {
                Show s = e.getValue();
                all.put(e.getKey(), new JSONObject().put("n", s.name).put("t", s.ms)
                        .put("e", new JSONArray(s.files)).put("f", new JSONArray(s.finished)));
            }
            return new JSONObject().put("s", all).toString();
        } catch (Exception e) {
            return "{}";
        }
    }

    /** Unreadable text, or an unreadable show in it, counts as nothing. */
    static DayLog fromJson(String json) {
        DayLog d = new DayLog();
        if (json == null) return d;
        try {
            JSONObject all = new JSONObject(json).optJSONObject("s");
            if (all == null) return d;
            for (Iterator<String> it = all.keys(); it.hasNext(); ) {
                String k = it.next();
                JSONObject o = all.optJSONObject(k);
                if (o == null) continue;
                Show s = new Show();
                s.name = o.optString("n", k);
                s.ms = Math.max(0, o.optLong("t", 0));
                read(o.optJSONArray("e"), s.files);
                read(o.optJSONArray("f"), s.finished);
                d.shows.put(k, s);
            }
        } catch (Exception ignored) {
            // keep what was readable
        }
        return d;
    }

    private static void read(JSONArray a, Set<String> into) {
        for (int i = 0; a != null && i < a.length(); i++) into.add(a.optString(i));
    }
}
