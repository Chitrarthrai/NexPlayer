package neel.nex.player.modules.watchstats;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.Map;
import java.util.SortedMap;
import java.util.TreeMap;

/** Day records in module-private SharedPreferences: one JSON string per
 *  day ("d" + day number), plus the "paused" switch. */
final class DayStore implements Days {
    static final String PREFS = "nexplayer_watchstats";
    private static final String PAUSED = "paused";

    private final SharedPreferences prefs;

    DayStore(Context c) {
        prefs = c.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    @Override public DayLog get(int day) {
        return DayLog.fromJson(prefs.getString("d" + day, null));
    }

    @Override public void put(int day, DayLog log) {
        SharedPreferences.Editor e = prefs.edit();
        put(e, day, log);
        e.apply();
    }

    private static void put(SharedPreferences.Editor e, int day, DayLog log) {
        if (log.isEmpty()) e.remove("d" + day);
        else e.putString("d" + day, log.toJson());
    }

    @Override public boolean paused() {
        return prefs.getBoolean(PAUSED, false);
    }

    void setPaused(boolean on) {
        prefs.edit().putBoolean(PAUSED, on).apply();
    }

    SortedMap<Integer, DayLog> all() {
        SortedMap<Integer, DayLog> out = new TreeMap<>();
        for (Map.Entry<String, ?> e : prefs.getAll().entrySet()) {
            if (!(e.getValue() instanceof String) || !e.getKey().matches("d-?\\d{1,7}")) continue;
            DayLog d = DayLog.fromJson((String) e.getValue());
            if (!d.isEmpty()) out.put(Integer.parseInt(e.getKey().substring(1)), d);
        }
        return out;
    }

    void removeShow(String show) {
        SharedPreferences.Editor e = prefs.edit();
        for (Map.Entry<Integer, DayLog> d : all().entrySet()) {
            d.getValue().removeShow(show);
            put(e, d.getKey(), d.getValue());
        }
        e.apply();
    }

    /** Reset: every day goes, the on/off switch stays as it is. */
    void clearDays() {
        SharedPreferences.Editor e = prefs.edit();
        for (String k : prefs.getAll().keySet()) {
            if (!k.equals(PAUSED)) e.remove(k);
        }
        e.apply();
    }

    /** The module is being deleted: nothing stays. */
    void wipe() {
        prefs.edit().clear().commit();
    }
}
