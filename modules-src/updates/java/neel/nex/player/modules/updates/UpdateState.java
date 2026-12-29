package neel.nex.player.modules.updates;

import android.content.Context;
import android.content.SharedPreferences;

/** The module's own update state (prefs file "nexplayer_updates"):
 *  the last day a check succeeded and the waiting release. Not
 *  secret, so not sealed; excluded from backups. */
final class UpdateState {
    static final String PREFS = "nexplayer_updates";
    private static final String DAY = "check_day", TAG = "tag", URL = "release_url",
            LOG = "changelog", APK_NAME = "apk_name", APK_URL = "apk_url", APK_SIZE = "apk_size";

    interface Store {
        String get(String k);
        long getLong(String k);
        void put(String k, String v);
        void putLong(String k, long v);
        void remove(String... k);
        /** One editor batch: all values land together (D10).
         *  Default loops; the prefs store overrides atomically. */
        default void putAll(java.util.Map<String, String> strings,
                    java.util.Map<String, Long> longs) {
            for (java.util.Map.Entry<String, String> e : strings.entrySet())
                put(e.getKey(), e.getValue());
            for (java.util.Map.Entry<String, Long> e : longs.entrySet())
                putLong(e.getKey(), e.getValue());
        }
    }

    static Store prefs(Context c) {
        final SharedPreferences sp = c.getApplicationContext()
                .getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        return new Store() {
            @Override public String get(String k) {
                try { String v = sp.getString(k, ""); return v == null ? "" : v; }
                catch (ClassCastException e) { return ""; }
            }
            @Override public long getLong(String k) {
                try { return sp.getLong(k, 0L); } catch (ClassCastException e) { return 0L; }
            }
            @Override public void put(String k, String v) { sp.edit().putString(k, v == null ? "" : v).apply(); }
            @Override public void putLong(String k, long v) { sp.edit().putLong(k, v).apply(); }
            @Override public void remove(String... ks) {
                SharedPreferences.Editor e = sp.edit();
                for (String k : ks) e.remove(k);
                e.apply();
            }
            @Override public void putAll(java.util.Map<String, String> strings,
                    java.util.Map<String, Long> longs) {
                SharedPreferences.Editor e = sp.edit();
                for (java.util.Map.Entry<String, String> en
                        : strings.entrySet())
                    e.putString(en.getKey(),
                            en.getValue() == null ? "" : en.getValue());
                for (java.util.Map.Entry<String, Long> en
                        : longs.entrySet())
                    e.putLong(en.getKey(),
                            en.getValue() == null ? 0L : en.getValue());
                e.apply();
            }
        };
    }

    private final Store s;
    UpdateState(Store s) { this.s = s; }

    String checkDay() { return s.get(DAY); }
    String tag() { return s.get(TAG); }
    String releaseUrl() { return s.get(URL); }
    String changelog() { return s.get(LOG); }
    String apkName() { return s.get(APK_NAME); }
    /** Stored state is plaintext prefs: re-pin on read (B-10), so
     *  a rewritten apk_url cannot point the download elsewhere. */
    String apkUrl() {
        String u = s.get(APK_URL);
        return UpdateCheck.assetUrlAllowed(u) ? u : "";
    }
    long apkSize() { return s.getLong(APK_SIZE); }

    void setCheckDay(String day) { s.put(DAY, day); }

    void saveRelease(UpdateCheck.Result r) {
        // D10: one batch, so a kill mid-save cannot mix the tag
        // of one release with the URL/size of another.
        java.util.Map<String, String> strings = new java.util.LinkedHashMap<>();
        strings.put(TAG, r.tag);
        strings.put(URL, r.releaseUrl);
        strings.put(LOG, r.changelog);
        strings.put(APK_NAME, r.apkName);
        strings.put(APK_URL,
                UpdateCheck.assetUrlAllowed(r.apkUrl) ? r.apkUrl : "");
        java.util.Map<String, Long> longs = new java.util.LinkedHashMap<>();
        longs.put(APK_SIZE, r.apkSize);
        s.putAll(strings, longs);
    }

    void clearRelease() { s.remove(TAG, URL, LOG, APK_NAME, APK_URL, APK_SIZE); }

    /** A stored release newer than what is installed. */
    boolean waiting(String installed) {
        return !tag().isEmpty() && UpdateCheck.compareVersions(tag(), installed) > 0;
    }
}
