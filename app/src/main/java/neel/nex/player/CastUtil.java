package neel.nex.player;

import java.util.Locale;
import java.util.regex.Pattern;

/** Pure helpers for Cast (2.3.2): the §7 control-gating
 *  matrix and diagnostics redaction. Source resolution and
 *  load routing live in the host (normal play casts when a
 *  renderer is selected, VLC-style); the module only selects
 *  the renderer and mirrors state. No credential ever
 *  appears here; nothing logs. */
final class CastUtil {
    private CastUtil() {}

    /** Shown wherever no Chromecast is found. */
    static final String NO_DEVICE_GUIDE =
            "No Chromecast found. The TV needs Chromecast built-in "
            + "(or a Chromecast plugged in), turned on, on the same "
            + "Wi-Fi as this phone. Then search again.";

    static String nz(String s) { return s == null ? "" : s; }

    // ---- VAPT subset B: untrusted-string hygiene ----

    static final int MAX_TITLE_CHARS = 200;
    static final int MAX_DEVICE_NAME_CHARS = 64;
    static final int MAX_DEVICE_TYPE_CHARS = 32;
    static final int MAX_RENDERERS = 64;

    /** True when s carries a control character (incl.
     *  newline/NUL) or a bidi/format override — never legal
     *  in a credential option, URI, or device identity. */
    static boolean hasControl(String s) {
        if (s == null) return false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c < 0x20 || c == 0x7f || isBidi(c)) return true;
        }
        return false;
    }

    static boolean isBidi(char c) {
        return (c >= 0x202a && c <= 0x202e)
                || (c >= 0x2066 && c <= 0x2069)
                || c == 0x200e || c == 0x200f || c == 0xfeff;
    }

    /** Display title: controls/bidi become spaces, trimmed,
     *  capped. Used for load title, meta-title, notification
     *  and module-page title so no surface carries an
     *  unbounded or multiline caller string. */
    static String cleanTitle(String title) {
        return cleanText(title, MAX_TITLE_CHARS);
    }

    static String cleanText(String s, int maxChars) {
        if (s == null) return "";
        StringBuilder out = new StringBuilder(
                Math.min(s.length(), maxChars));
        for (int i = 0; i < s.length()
                && out.length() < maxChars; i++) {
            char c = s.charAt(i);
            out.append(c < 0x20 || c == 0x7f || isBidi(c)
                    ? ' ' : c);
        }
        return out.toString().trim();
    }

    /** Renderer name from mDNS/libVLC (attacker-controlled
     *  on the LAN): capped, single-line, no '|' (the id
     *  separator) and no '#' (the duplicate suffix). */
    static String sanitiseDeviceName(String name) {
        String clean = cleanText(name, MAX_DEVICE_NAME_CHARS)
                .replace('|', '-').replace('#', '-');
        return clean.isEmpty() ? "TV" : clean;
    }

    static String sanitiseDeviceType(String type) {
        String clean = cleanText(type, MAX_DEVICE_TYPE_CHARS)
                .replace('|', '-').replace('#', '-')
                .replace(' ', '-');
        return clean.isEmpty() ? "renderer" : clean;
    }

    /** Exact renderer identity: sanitised name|type. There
     *  is no stable unique id in libVLC's RendererItem, so
     *  duplicates are surfaced, never merged (below). */
    static String rendererId(String name, String type) {
        return sanitiseDeviceName(name) + "|"
                + sanitiseDeviceType(type);
    }

    /** Duplicate handling: a second distinct renderer with
     *  the same base id gets base#2, #3, … so it can never
     *  silently replace (spoof) the first in the list.
     *  Connect is exact-match on the allocated id. */
    static String allocateRendererId(String baseId,
            java.util.Set<String> taken) {
        if (!taken.contains(baseId)) return baseId;
        for (int n = 2; ; n++) {
            String id = baseId + "#" + n;
            if (!taken.contains(id)) return id;
        }
    }

    /** The module's state word. Host playerState is coarse;
     *  the fine word is CastState.stage. Prefer stage, fall
     *  back to playerState, map stopping to idle. */
    static String effectiveState(String playerState, String stage) {
        String s = nz(stage).isEmpty() ? nz(playerState) : stage;
        return s.isEmpty() || "stopping".equals(s) ? "idle" : s;
    }

    // ---- §7 state gating (host state machine mirror) ----

    /** Selected or beyond: a TV is chosen, Stop applies. */
    static boolean isSelectedPlus(String state) {
        return "selected".equals(state) || "loading".equals(state)
                || "buffering".equals(state) || "playing".equals(state)
                || "paused".equals(state) || "ended".equals(state)
                || "error".equals(state) || "device-lost".equals(state);
    }

    /** A load may start now (host routing: fresh, replay,
     *  retry, or replace). Loading/buffering drops it. */
    static boolean canLoad(String state) {
        return "selected".equals(state) || "ended".equals(state)
                || "error".equals(state) || "playing".equals(state)
                || "paused".equals(state);
    }

    static boolean canPlay(String state) {
        return "paused".equals(state);
    }

    static boolean canPause(String state) {
        return "playing".equals(state) || "buffering".equals(state);
    }

    static boolean canSeek(String state, long durationMs) {
        return durationMs > 0 && ("playing".equals(state)
                || "paused".equals(state)
                || "buffering".equals(state));
    }

    /** Volume from selected through paused; not ended/error. */
    static boolean canVolume(String state) {
        return "selected".equals(state) || "loading".equals(state)
                || "buffering".equals(state) || "playing".equals(state)
                || "paused".equals(state);
    }

    /** Primary-button label for the module screen. */
    static String playPauseLabel(String state) {
        if (canPause(state)) return "Pause";
        return "Play";
    }

    static boolean playPauseEnabled(String state) {
        return canPause(state) || canPlay(state);
    }

    // ---- diagnostics redaction (§12) ----

    /** Strips URI userinfo and secret-looking values so
     *  diagnostics can be copied/pasted safely. */
    // Hoisted: redact/clean run per diagnostics log line.
    private static final Pattern USERINFO =
            Pattern.compile("://\\S+@(?=[^/\\s]*(?:/|\\s|$))");
    private static final Pattern SECRET_VALUE =
            Pattern.compile("(?i)(password|passwd|pass|token|secret|key)=[^&\\s]*");

    static String redact(String text) {
        if (text == null) return "";
        String out = USERINFO.matcher(text).replaceAll("://***@");
        out = SECRET_VALUE.matcher(out).replaceAll("$1=***");
        return out;
    }

    static String time(long ms) {
        if (ms < 0) ms = 0;
        long s = ms / 1000;
        long h = s / 3600, m = (s % 3600) / 60, sec = s % 60;
        return h > 0
                ? String.format(Locale.ROOT, "%d:%02d:%02d", h, m, sec)
                : String.format(Locale.ROOT, "%d:%02d", m, sec);
    }
}
