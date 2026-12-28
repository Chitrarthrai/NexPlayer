package neel.nex.player.modules.backup;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

/** The other official modules' data that belongs in a backup: watch
 *  stats, skip times, the subtitle language and the feature switches.
 *  Passwords and keys are sealed to this phone and stay out. Reading a
 *  backup accepts only these stores and only values of the right shape. */
final class ModuleData {
    static final String STATS = "nexplayer_watchstats", SKIP = "nexplayer_skipintro",
            SUBTITLES = "nexplayer_subtitles", FEATURES = "module_features";
    static final String[] STORES = {STATS, SKIP, SUBTITLES, FEATURES};
    private static final int MAX_VALUE = 512 * 1024;

    private ModuleData() {}

    /** May this entry be in a backup? */
    static boolean accepts(String store, String key, String value) {
        if (value == null || value.length() > MAX_VALUE || key.length() > 4096) return false;
        switch (store) {
            case STATS: return key.matches("d-?\\d{1,7}") && json(value) != null
                    && json(value).optJSONObject("s") != null;
            case SKIP: return !key.isEmpty() && json(value) != null;
            case SUBTITLES: return key.equals("language") && value.matches("[A-Za-z-]{2,12}");
            case FEATURES: return key.matches("module_features_[a-z0-9._-]{2,64}")
                    && value.matches("([a-z0-9_-]{1,32}=[01](;|$))*");
            default: return false;
        }
    }

    private static JSONObject json(String s) {
        try { return new JSONObject(s); } catch (JSONException e) { return null; }
    }

    static String collect(Context c) {
        try {
            JSONObject all = new JSONObject();
            for (String store : STORES) {
                JSONObject o = new JSONObject();
                for (Map.Entry<String, ?> e : prefs(c, store).getAll().entrySet())
                    if (e.getValue() instanceof String
                            && accepts(store, e.getKey(), (String) e.getValue()))
                        o.put(e.getKey(), e.getValue());
                if (o.length() > 0) all.put(store, o);
            }
            return all.length() == 0 ? null : all.toString();
        } catch (JSONException e) {
            return null;
        }
    }

    static void restore(Context c, String data) {
        JSONObject all = data == null ? null : json(data);
        if (all == null) return;
        for (String store : STORES) {
            SharedPreferences sp = prefs(c, store);
            Map<String, String> have = new LinkedHashMap<>();
            for (Map.Entry<String, ?> e : sp.getAll().entrySet())
                if (e.getValue() instanceof String) have.put(e.getKey(), (String) e.getValue());
            SharedPreferences.Editor ed = sp.edit();
            for (Map.Entry<String, String> e : changes(store, have, all.optJSONObject(store)).entrySet())
                ed.putString(e.getKey(), e.getValue());
            ed.commit();
        }
    }

    /** What to write. Skip times already set stay; a day of stats on
     *  both sides is joined, so restoring twice counts nothing twice. */
    static Map<String, String> changes(String store, Map<String, String> have, JSONObject in) {
        Map<String, String> out = new LinkedHashMap<>();
        if (in == null) return out;
        for (Iterator<String> it = in.keys(); it.hasNext(); ) {
            String k = it.next();
            Object v = in.opt(k);
            if (!(v instanceof String) || !accepts(store, k, (String) v)) continue;
            String old = have.get(k);
            if (old == null || store.equals(SUBTITLES) || store.equals(FEATURES)) out.put(k, (String) v);
            else if (store.equals(STATS)) out.put(k, joinDay(old, (String) v));
        }
        return out;
    }

    /** Per show the longer time, and every episode of both. */
    static String joinDay(String a, String b) {
        JSONObject x = json(a), y = json(b);
        if (x == null || x.optJSONObject("s") == null) return b;
        if (y == null || y.optJSONObject("s") == null) return a;
        JSONObject shows = x.optJSONObject("s"), more = y.optJSONObject("s");
        try {
            for (Iterator<String> it = more.keys(); it.hasNext(); ) {
                String k = it.next();
                JSONObject m = more.optJSONObject(k), s = shows.optJSONObject(k);
                if (m == null) continue;
                if (s == null) { shows.put(k, m); continue; }
                s.put("t", Math.max(s.optLong("t", 0), m.optLong("t", 0)));
                for (String f : new String[]{"e", "f"}) {
                    Set<String> both = new LinkedHashSet<>();
                    for (JSONArray l : new JSONArray[]{s.optJSONArray(f), m.optJSONArray(f)})
                        for (int i = 0; l != null && i < l.length(); i++) both.add(l.optString(i));
                    s.put(f, new JSONArray(both));
                }
            }
        } catch (JSONException e) {
            return a;
        }
        return x.toString();
    }

    private static SharedPreferences prefs(Context c, String name) {
        return c.getApplicationContext().getSharedPreferences(name, Context.MODE_PRIVATE);
    }
}
