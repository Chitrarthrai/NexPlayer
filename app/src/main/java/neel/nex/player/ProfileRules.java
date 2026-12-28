package neel.nex.player;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/** What one profile (Kids, Guest...) may see. Pure path rules, no
 *  Android and no filesystem. Folder rules are about storage on this
 *  phone; everything on the network is one switch. Anything the rules
 *  cannot read is refused. */
final class ProfileRules {
    static final int MAX_NAME = 40, MAX_FOLDERS = 200;

    final String id, name;
    /** Null: everything except {@link #hidden}. Else: only these. */
    final List<String> only;
    final List<String> hidden;
    final boolean network;
    private final List<String> onlyNorm, hiddenNorm;

    ProfileRules(String id, String name, List<String> only, List<String> hidden, boolean network) {
        this.id = id;
        this.name = name;
        this.only = only == null ? null : Collections.unmodifiableList(new ArrayList<>(only));
        this.hidden = Collections.unmodifiableList(
                hidden == null ? new ArrayList<>() : new ArrayList<>(hidden));
        this.network = network;
        this.onlyNorm = only == null ? null : normAll(this.only);
        this.hiddenNorm = normAll(this.hidden);
    }

    private static List<String> normAll(List<String> in) {
        List<String> out = new ArrayList<>();
        for (String s : in) {
            String n = norm(s);
            if (n != null) out.add(n);
        }
        return out;
    }

    static boolean validId(String id) {
        return id != null && id.matches("[a-z0-9][a-z0-9_-]{0,31}");
    }

    /** Null when the profile can be saved, else why not. */
    static String problem(String id, String name, List<String> only, List<String> hidden) {
        if (!validId(id)) return "This profile has a bad id.";
        if (name == null || name.trim().isEmpty()) return "Give the profile a name.";
        if (name.length() > MAX_NAME) return "That name is too long.";
        if (only != null && only.isEmpty()) return "Choose at least one folder.";
        for (List<String> l : java.util.Arrays.asList(only, hidden)) {
            if (l == null) continue;
            if (l.size() > MAX_FOLDERS) return "That's too many folders.";
            for (String f : l) if (norm(f) == null) return "Only folders on this phone can be used.";
        }
        return null;
    }

    static boolean isNetwork(String uri) {
        return uri != null && uri.contains("://") && !uri.startsWith("file://");
    }

    /** A local path in one spelling: no scheme, one storage alias, lower
     *  case (phone storage ignores case), no doubled or trailing slash.
     *  Null for anything else, a relative path or one with "..". */
    static String norm(String path) {
        if (path == null || isNetwork(path)) return null;
        String p = path.startsWith("file://") ? path.substring(7) : path;
        if (!p.startsWith("/") || p.indexOf('\0') >= 0) return null;
        StringBuilder sb = new StringBuilder();
        for (String seg : p.split("/")) {
            if (seg.isEmpty() || seg.equals(".")) continue;
            if (seg.equals("..")) return null;
            sb.append('/').append(seg.toLowerCase(Locale.ROOT));
        }
        String out = sb.toString();
        for (String alias : new String[]{"/sdcard", "/storage/self/primary", "/mnt/sdcard"}) {
            if (inside(out, alias)) return "/storage/emulated/0" + out.substring(alias.length());
        }
        return out;
    }

    private static boolean inside(String path, String folder) {
        return path.equals(folder) || path.startsWith(folder + "/");
    }

    private static boolean insideAny(String path, List<String> folders) {
        for (String f : folders) if (inside(path, f)) return true;
        return false;
    }

    /** May this file be listed and played? */
    boolean allowsFile(String uri) {
        if (uri == null || uri.isEmpty()) return false;
        if (isNetwork(uri)) return network && !uri.startsWith("content:");
        String p = norm(uri);
        if (p == null || insideAny(p, hiddenNorm)) return false;
        return onlyNorm == null || insideAny(p, onlyNorm);
    }

    /** May this folder be listed? Also true for the folders on the way
     *  to an allowed one, or it could never be reached. */
    boolean showsFolder(String uri) {
        if (allowsFile(uri)) return true;
        if (onlyNorm == null || isNetwork(uri)) return false;
        String p = norm(uri);
        if (p == null || insideAny(p, hiddenNorm)) return false;
        for (String f : onlyNorm) if (inside(f, p)) return true;
        return false;
    }

    List<MediaItem> filter(List<MediaItem> items) {
        List<MediaItem> out = new ArrayList<>();
        if (items == null) return out;
        for (MediaItem it : items) {
            if (it == null || (!it.isDirectory && it.isApk())) continue;
            if (it.isDirectory ? showsFolder(it.uri) : allowsFile(it.uri)) out.add(it);
        }
        return out;
    }

    JSONObject toJson() throws JSONException {
        JSONObject o = new JSONObject();
        o.put("id", id);
        o.put("name", name);
        if (only != null) o.put("only", new JSONArray(only));
        o.put("hidden", new JSONArray(hidden));
        o.put("network", network);
        return o;
    }

    /** Null when unusable. */
    static ProfileRules fromJson(JSONObject o) {
        if (o == null) return null;
        String id = o.optString("id", ""), name = o.optString("name", "");
        List<String> only = o.has("only") ? strings(o.optJSONArray("only")) : null;
        List<String> hidden = strings(o.optJSONArray("hidden"));
        if (problem(id, name, only, hidden) != null) return null;
        return new ProfileRules(id, name, only, hidden, o.optBoolean("network", false));
    }

    private static List<String> strings(JSONArray a) {
        List<String> out = new ArrayList<>();
        for (int i = 0; a != null && i < a.length(); i++) out.add(a.optString(i, ""));
        return out;
    }

    static List<ProfileRules> listFromJson(String json) {
        List<ProfileRules> out = new ArrayList<>();
        try {
            JSONArray a = new JSONArray(json == null ? "[]" : json);
            for (int i = 0; i < a.length(); i++) {
                ProfileRules r = fromJson(a.optJSONObject(i));
                if (r != null) out.add(r);
            }
        } catch (JSONException e) {
            NexLog.survived("read profiles", e);
        }
        return out;
    }

    static String listToJson(List<ProfileRules> list) {
        JSONArray a = new JSONArray();
        try { for (ProfileRules r : list) a.put(r.toJson()); }
        catch (JSONException e) { NexLog.survived("write profiles", e); }
        return a.toString();
    }
}
