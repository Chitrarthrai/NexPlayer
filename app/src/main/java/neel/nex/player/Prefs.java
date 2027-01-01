package neel.nex.player;

import android.content.Context;
import android.content.SharedPreferences;



import java.util.HashSet;
import java.util.Set;

/** NexPlayer settings + saved servers + pinned favourites (SharedPreferences). */
public class Prefs  extends PrefsMigrationChunk {
    public Prefs(Context ctx) { super(ctx); }
    public boolean preferSmb1() { return safeBoolean(sp, KEY_PREFER_SMB1, false); }
    public void setPreferSmb1(boolean v) { sp.edit().putBoolean(KEY_PREFER_SMB1, v).apply(); }

    /** Network caching in ms for SMB browsing. VLC's default is 1500. */
    public int networkCachingMs() {
        try { return Integer.parseInt(safeString(sp, KEY_NET_CACHING, "1500")); }
        catch (Exception e) { return 1500; }
    }
    public void setNetworkCachingMs(int ms) {
        if (ms < 0) ms = 0;
        if (ms > 60000) ms = 60000;
        sp.edit().putString(KEY_NET_CACHING, String.valueOf(ms)).apply();
    }

    /** Preferred audio language code: "en" (default), "ja", "de", "fr", "es", "none". */
    public String prefAudioLang() { return safeString(sp, KEY_AUDIO_LANG, "en"); }
    public void setPrefAudioLang(String v) { sp.edit().putString(KEY_AUDIO_LANG, v == null ? "en" : v).apply(); }

    /** Preferred subtitle language code: "en" (default), "ja", "de", "fr", "es", "none". */
    public String prefSubLang() { return safeString(sp, KEY_SUB_LANG, "en"); }
    public void setPrefSubLang(String v) { sp.edit().putString(KEY_SUB_LANG, v == null ? "en" : v).apply(); }

    /** Video screen orientation: "landscape" (default), "automatic", "portrait". */
    public String videoOrientation() { return safeString(sp, KEY_ORIENTATION, "landscape"); }
    public void setVideoOrientation(String v) { sp.edit().putString(KEY_ORIENTATION, v == null ? "landscape" : v).apply(); }

    /** Continue watching card on Home on/off (saving always
     *  happens in the background). Default false for fresh
     *  installs (Neel, next build); a stored choice always
     *  wins, so existing users keep what they had. */
    public boolean historyEnabled() { return safeBoolean(sp, KEY_HISTORY_ENABLED, false); }
    public void setHistoryEnabled(boolean v) { sp.edit().putBoolean(KEY_HISTORY_ENABLED, v).apply(); }
    /** 4.1: the player's skip forward / back step, in seconds. */
    public int seekStepSec() {
        int v = safeInt(sp, KEY_SEEK_STEP, 10);
        return v > 0 ? v : 10;
    }
    public void setSeekStepSec(int v) { sp.edit().putInt(KEY_SEEK_STEP, v).apply(); }
    /** Recently added on Home. Default false for fresh
     *  installs; stored choice wins for existing users. */
    public boolean homeRecentEnabled() { return safeBoolean(sp, KEY_HOME_RECENT, false); }
    public void setHomeRecentEnabled(boolean v) { sp.edit().putBoolean(KEY_HOME_RECENT, v).apply(); }
    /** 4.1.4: show the Videos (All videos) tab in the bottom bar.
     *  Default false for fresh installs (Neel, next build);
     *  stored choice wins for existing users. Hiding it also
     *  hides the Home search button (which opens All videos)
     *  — see BottomNav / HomeActivity. */
    public boolean videosTabShown() { return safeBoolean(sp, KEY_VIDEOS_TAB, false); }
    public void setVideosTabShown(boolean v) { sp.edit().putBoolean(KEY_VIDEOS_TAB, v).apply(); }
    /** Modules (Extras) tab in the bottom bar. Default false:
     *  the bar is exactly as before until switched on. */
    public boolean modulesTabShown() { return safeBoolean(sp, KEY_MODULES_TAB, false); }
    public void setModulesTabShown(boolean v) { sp.edit().putBoolean(KEY_MODULES_TAB, v).apply(); }
    /** TV Remote tab in the bottom bar. Default false: the bar
     *  is exactly as before until switched on in Settings. */
    public boolean remoteTabShown() { return safeBoolean(sp, KEY_REMOTE_TAB, false); }
    public void setRemoteTabShown(boolean v) { sp.edit().putBoolean(KEY_REMOTE_TAB, v).apply(); }
    /** CA/CB: Instant Media Control — opt-in
     *  connectedDevice FGS owns the notification +
     *  session while the pad is open / app minimised.
     *  Same stored key as the old Keep-ready toggle
     *  (on stays on); the old Remote Notification
     *  toggle is gone, so notification-only users are
     *  off. Default OFF (G no-chip behaviour). */
    public boolean instantMediaControl() { return safeBoolean(sp, KEY_REMOTE_KEEP_READY, false); }
    public void setInstantMediaControl(boolean v) { sp.edit().putBoolean(KEY_REMOTE_KEEP_READY, v).apply(); }
    /** BA: remember last Network Stream link. Default OFF;
     *  turning off clears the stored link immediately. Link
     *  lives in the backup-excluded secure file (may carry
     *  a token), never in plain settings/backup. */
    public boolean rememberStreamLink() {
        return safeBoolean(sp, KEY_REMEMBER_STREAM_LINK, false);
    }
    public void setRememberStreamLink(boolean v) {
        sp.edit().putBoolean(KEY_REMEMBER_STREAM_LINK, v).apply();
        if (!v) clearLastStreamLink();
    }
    public String lastStreamLink() {
        if (!rememberStreamLink()) return "";
        return safeString(secure, KEY_LAST_STREAM_LINK, "");
    }
    public void setLastStreamLink(String v) {
        if (!rememberStreamLink() || v == null || v.isEmpty()) {
            clearLastStreamLink(); return;
        }
        secure.edit().putString(KEY_LAST_STREAM_LINK, v).apply();
    }
    public void clearLastStreamLink() {
        secure.edit().remove(KEY_LAST_STREAM_LINK).apply();
    }
    /** BB: Cast control "Keep Screen Lit". Default OFF =
     *  current idle-black behaviour; ON never dims. */
    public boolean castKeepScreenLit() {
        return safeBoolean(sp, KEY_CAST_KEEP_LIT, false);
    }
    public void setCastKeepScreenLit(boolean v) {
        sp.edit().putBoolean(KEY_CAST_KEEP_LIT, v).apply();
    }

    /** v3.4: All Videos also lists videos inside folders that hold a
     *  .nomedia file (Android's media catalogue skips them). Default
     *  false — those folders are usually app caches, stickers and
     *  private media people do not want in a video list. */
    public boolean showNomediaVideos() { return safeBoolean(sp, KEY_SHOW_NOMEDIA, false); }
    public void setShowNomediaVideos(boolean v) { sp.edit().putBoolean(KEY_SHOW_NOMEDIA, v).apply(); }

    /** 4.5.2: keep hidden (dot) folders private — hidden-folder
     *  items stay out of Home, All Videos and history surfaces,
     *  and playing one records nothing at all (no history/resume,
     *  no track memory). Browsing into the folder is governed by
     *  the separate show-hidden setting above. Default false:
     *  behaviour is exactly as before unless switched on. */
    public boolean hiddenFoldersPrivate() { return safeBoolean(sp, KEY_HIDDEN_PRIVATE, false); }
    public void setHiddenFoldersPrivate(boolean v) { sp.edit().putBoolean(KEY_HIDDEN_PRIVATE, v).apply(); }

    /** Subtitle size: "small"/"medium"/"large". Default "medium". */
    public String subSize() { return safeString(sp, KEY_SUB_SIZE, "medium"); }
    public void setSubSize(String v) { sp.edit().putString(KEY_SUB_SIZE, v == null ? "medium" : v).apply(); }

    /** Subtitle bold. Default false. */
    public boolean subBold() { return safeBoolean(sp, KEY_SUB_BOLD, false); }
    public void setSubBold(boolean v) { sp.edit().putBoolean(KEY_SUB_BOLD, v).apply(); }

    /** Custom libVLC options, free text, one per line. Default empty. */
    public String customVlcOptions() { return safeString(sp, KEY_CUSTOM_VLC, ""); }
    public void setCustomVlcOptions(String v) { sp.edit().putString(KEY_CUSTOM_VLC, v == null ? "" : v).apply(); }

    /** Verbose/debug libVLC logs to a file in the cache dir. Default false.
     *  6.0.3: commit(), not apply() — the switch must survive an
     *  immediate process kill, or the next launch deleted the log
     *  and Save said "enable verbose" while the user just had. */
    public boolean verboseLogs() { return safeBoolean(sp, KEY_VERBOSE, false); }
    public void setVerboseLogs(boolean v) {
        sp.edit().putBoolean(KEY_VERBOSE, v).commit();
    }

    /** v3.4 + D3: delete every verbose libVLC log
     *  (cache/vlc.log, cache/cast-vlc.log,
     *  cache/cast-stage.log) and the shared copy. They can
     *  contain play URIs with the SMB login embedded, so
     *  none may outlive the verbose setting. */
    public static void deleteVlcLog(Context ctx) {
        DebugLog.deleteAll(ctx);
    }

    // ---- M3 network identity (gateway IP+MAC at last user connect) ----
    public String netIdentityFor(String host) {
        String h = DataWipe.normalizeHost(host);
        return h.isEmpty() ? "" : safeString(sp, "net_identity_" + h, "");
    }
    public void setNetIdentityFor(String host, String identity) {
        String h = DataWipe.normalizeHost(host);
        // A null identity (MAC unreadable right now) must never
        // clobber a good recorded one. Only an explicit "" —
        // the forget wipe — clears it.
        if (h.isEmpty() || identity == null) return;
        sp.edit().putString("net_identity_" + h, identity).apply();
    }

    // ---- v10 fast discovery ----

    /** Servers found by earlier scans ("name|ip"), for instant display
     *  while a fresh scan runs. Stock VLC shows known servers instantly
     *  because it listens for announcements; we get the same effect by
     *  remembering what we already found. */
    public Set<String> cachedServers() { return new HashSet<>(safeStringSet(sp, KEY_CACHED_SERVERS, new HashSet<>())); }
    public void setCachedServers(Set<String> v) { sp.edit().putStringSet(KEY_CACHED_SERVERS, v).apply(); }
    /** When the remembered-server list was last written by a
     *  complete scan (0 = never stamped). */
    public long cachedServersAt() { return safeLong(sp, KEY_CACHED_SERVERS_AT, 0L); }
    public void setCachedServersAt(long atMs) {
        sp.edit().putLong(KEY_CACHED_SERVERS_AT, atMs).apply();
    }

    /** Address of the server whose shares were listed most recently.
     *  Discovery sorts it first; it is remembered from real use, never
     *  written in code. Empty when no server has been listed yet. */
    public String preferredServer() { return safeString(sp, KEY_PREFERRED_SERVER, ""); }
    public void setPreferredServer(String v) { sp.edit().putString(KEY_PREFERRED_SERVER, v == null ? "" : v).apply(); }

    /** Share name the user typed for a server ("host|share"), saved
     *  when they open it directly because the server does not list
     *  its shares. Kept separate from the login entries on purpose:
     *  saveServer() drops empty-user (guest) entries, but a guest
     *  still needs their typed share name remembered. */
    public String shareFor(String host) {
        if (host == null) return null;
        for (String e : safeStringSet(sp, KEY_SAVED_SHARES, new HashSet<>())) {
            String[] p = e.split("\\|", -1);
            if (p.length >= 2 && p[0].equals(host) && !p[1].isEmpty()) return p[1];
        }
        return null;
    }
    public void setShareName(String host, String share) {
        if (host == null || host.isEmpty()) return;
        Set<String> all = new HashSet<>(safeStringSet(sp, KEY_SAVED_SHARES, new HashSet<>()));
        Set<String> kept = new HashSet<>();
        for (String e : all) {
            String[] p = e.split("\\|", -1);
            if (p.length > 0 && !p[0].equals(host)) kept.add(e);
        }
        if (share != null && !share.isEmpty()) kept.add(host + "|" + share);
        sp.edit().putStringSet(KEY_SAVED_SHARES, kept).apply();
    }
}
