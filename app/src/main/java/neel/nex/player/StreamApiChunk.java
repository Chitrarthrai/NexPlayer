package neel.nex.player;

import android.content.Intent;
import android.net.Uri;
import android.os.Parcelable;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * AX: external-player stream contract adapted from Next Player
 * (anilbeesetti/nextplayer, GPL-3.0; PlayerApi.kt) and the MX
 * Player VIEW API it implements: title, position (ms), headers
 * (flat name/value String[]), video_list playlist + names, subs.
 * Adapted to libVLC: headers become per-media options; no Media3.
 */
final class StreamApiChunk {
    static final String EXTRA_POSITION = "stream_position";
    static final String EXTRA_HEADERS = "stream_headers";
    static final String EXTRA_PLAYLIST = "stream_playlist";
    static final String EXTRA_PLAYLIST_NAMES = "stream_playlist_names";
    static final String[] SCHEMES = {
            "http", "https", "rtmp", "rtmpe", "rtmps", "rtp", "rtsp",
            "mms", "mmst", "mmsh", "httplive", "udp", "ftp", "sftp",
            "webdav", "webdavs"};

    private StreamApiChunk() {}

    static boolean isStreamScheme(String scheme) {
        if (scheme == null) return false;
        String s = scheme.toLowerCase(Locale.US);
        for (String x : SCHEMES) if (x.equals(s)) return true;
        return false;
    }

    /** Next Player header sanitising, verbatim rules. */
    static Map<String, String> headers(Object raw) {
        Map<String, String> out = new LinkedHashMap<>();
        if (!(raw instanceof Object[])) return out;
        Object[] entries = (Object[]) raw;
        for (int i = 0; i + 1 < entries.length && out.size() < 32; i += 2) {
            if (!(entries[i] instanceof String)
                    || !(entries[i + 1] instanceof String)) continue;
            String name = (String) entries[i];
            String content = (String) entries[i + 1];
            if (name.trim().isEmpty() || name.length() > 128
                    || content.length() > 4096) continue;
            boolean bad = false;
            for (int j = 0; j < name.length(); j++) {
                char c = name.charAt(j);
                if (c <= ' ' || c >= 0x7f || c == ':') { bad = true; break; }
            }
            if (bad || content.indexOf('\r') >= 0
                    || content.indexOf('\n') >= 0
                    || content.indexOf('\0') >= 0) continue;
            out.put(name, content);
        }
        return out;
    }

    static String[] flatten(Map<String, String> headers) {
        String[] out = new String[headers.size() * 2];
        int i = 0;
        for (Map.Entry<String, String> e : headers.entrySet()) {
            out[i++] = e.getKey();
            out[i++] = e.getValue();
        }
        return out;
    }

    /** libVLC per-media options for the headers libVLC can send. */
    static ArrayList<String> vlcOptions(Map<String, String> headers) {
        ArrayList<String> out = new ArrayList<>();
        for (Map.Entry<String, String> e : headers.entrySet()) {
            String n = e.getKey().toLowerCase(Locale.US);
            if (n.equals("user-agent")) {
                out.add(":http-user-agent=" + e.getValue());
            } else if (n.equals("referer") || n.equals("referrer")) {
                out.add(":http-referrer=" + e.getValue());
            } else if (n.equals("cookie")) {
                out.add(":http-cookie=" + e.getValue());
            }
        }
        return out;
    }

    static long positionMs(Object raw) {
        if (raw instanceof Number) {
            long v = ((Number) raw).longValue();
            if (v >= 0 && v <= Integer.MAX_VALUE) return v;
        }
        return -1;
    }

    /** Playlist URIs from video_list (Uri[]/Parcelable[]/String[]),
     *  requested URI first when absent — Next Player getPlaylist(). */
    static ArrayList<String> playlist(Intent in, String requested) {
        ArrayList<String> out = new ArrayList<>();
        try {
            Object raw = in.getExtras() == null ? null
                    : in.getExtras().get("video_list");
            if (raw instanceof Object[]) {
                for (Object o : (Object[]) raw) {
                    String s = o instanceof Uri ? o.toString()
                            : o instanceof String ? (String) o : null;
                    if (s != null && !s.isEmpty() && out.size() < 500) out.add(s);
                }
            }
        } catch (Exception ignored) {}
        if (!out.isEmpty() && requested != null && !out.contains(requested)) {
            out.add(0, requested);
        }
        return out;
    }

    static ArrayList<String> playlistNames(Intent in, int size) {
        ArrayList<String> out = new ArrayList<>();
        try {
            Object raw = in.getExtras() == null ? null
                    : in.getExtras().get("video_list.name");
            if (raw instanceof Object[]) {
                for (Object o : (Object[]) raw) {
                    out.add(o instanceof String ? (String) o : "");
                    if (out.size() >= size) break;
                }
            }
        } catch (Exception ignored) {}
        while (out.size() < size) out.add("");
        return out;
    }

    static ArrayList<String> subs(Intent in) {
        ArrayList<String> out = new ArrayList<>();
        try {
            Parcelable[] raw = in.getParcelableArrayExtra("subs");
            if (raw != null) {
                for (Parcelable p : raw) {
                    if (p instanceof Uri && out.size() < 32) out.add(p.toString());
                }
            }
        } catch (Exception ignored) {}
        return out;
    }

    static String title(Intent in) {
        try {
            String t = in.getStringExtra("title");
            if (t != null && !t.trim().isEmpty()) {
                return t.length() > 512 ? t.substring(0, 512) : t;
            }
        } catch (Exception ignored) {}
        return null;
    }
}
