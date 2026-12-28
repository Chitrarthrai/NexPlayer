package neel.nex.player;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Cast URI grammar (VAPT H3/M8/L13): scheme/host/port/
 *  path validation for every URI handed to libVLC, plus
 *  the subtitle-slave gate. Pure and unit-tested; the
 *  canonical filesystem confinement with a Context lives
 *  in CastUriResolver, which delegates here for grammar.
 *  Nothing here rewrites a URI — validated originals are
 *  what libVLC receives, exactly as VLC Android casts. */
final class CastUriGrammar {
    private CastUriGrammar() {}

    // ---- URI grammar (H3/M8/L13): scheme/host/path ----

    static final int MAX_URI_CHARS = 8192;

    /** Full cast-URI validation, pure: allowlisted scheme,
     *  valid host/port for network URIs, confined shape for
     *  local paths, provider authority for content. The
     *  resolver re-checks confinement canonically with a
     *  Context; this lexical gate is what CastBridge (no
     *  Context roots) applies before the engine. */
    static boolean isValidCastUri(String uri) {
        if (uri == null) return false;
        String u = uri.trim();
        if (u.isEmpty() || u.length() > MAX_URI_CHARS
                || CastUtil.hasControl(u))
            return false;
        if (u.startsWith("/"))
            return isConfinedLocalShape(u);
        String scheme = CastError.schemeOf(u);
        switch (scheme) {
            case "file": {
                String path = CastUriResolver.filePathOf(u);
                return path != null
                        && isConfinedLocalShape(path);
            }
            case "content":
                return isValidContentUri(u);
            case "smb": case "http": case "https":
            case "ftp":
                return parseNetwork(u) != null;
            default:
                return false;
        }
    }

    /** Lexical local-path shape: dot segments refused,
     *  and the path must
     *  sit under external storage, a removable mount, an
     *  emulated-media dir, or an app-cache-shaped path
     *  (the resolver then confines cache to THIS app). */
    static boolean isConfinedLocalShape(String path) {
        if (path == null || !path.startsWith("/")
                || path.startsWith("//")
                || CastUtil.hasControl(path))
            return false;
        List<String> seg = new ArrayList<>();
        for (String part : path.split("/")) {
            if (part.isEmpty()) continue;
            // Generated media paths never carry dot
            // segments; refuse them outright rather than
            // normalising an escape back inside a root.
            if (".".equals(part) || "..".equals(part))
                return false;
            seg.add(part);
        }
        if (seg.size() < 2) return false;
        String first = seg.get(0);
        if ("storage".equals(first) || "sdcard".equals(first))
            return seg.size() >= 2;
        if ("mnt".equals(first) && seg.size() >= 4
                && ("media_rw".equals(seg.get(1))
                        || "sdcard".equals(seg.get(1))))
            return true;
        if ("data".equals(first) && seg.size() >= 4
                && "media".equals(seg.get(1))
                && seg.get(2).matches("[0-9]+"))
            return true;
        // App-cache shape only: /data/{user,user_de}/<id>/
        // <pkg>/cache/<file> or /data/data/<pkg>/cache/<file>.
        // files/, shared_prefs/, databases/ never match.
        if ("data".equals(first)) {
            if (seg.size() >= 6
                    && ("user".equals(seg.get(1))
                            || "user_de".equals(seg.get(1)))
                    && seg.get(2).matches("[0-9]+")
                    && "cache".equals(seg.get(4)))
                return true;
            if (seg.size() >= 5
                    && "data".equals(seg.get(1))
                    && "cache".equals(seg.get(3)))
                return true;
        }
        return false;
    }

    private static boolean isValidContentUri(String u) {
        if (!u.toLowerCase(Locale.ROOT)
                .startsWith("content://")
                || u.indexOf(' ') >= 0
                || u.indexOf('\\') >= 0
                || u.indexOf('#') >= 0)
            return false;
        String rest = u.substring("content://".length());
        int slash = rest.indexOf('/');
        if (slash <= 0 || slash == rest.length() - 1)
            return false;
        String authority = rest.substring(0, slash);
        // Provider authority: dotted token, no userinfo/port.
        return authority.length() <= 253
                && authority.matches(
                        "[A-Za-z0-9][A-Za-z0-9._-]*")
                && !authority.contains("..");
    }

    /** Parsed network URI {scheme, host, port, path} or
     *  null. Host grammar, port range, userinfo shape and
     *  path shape (SMB needs share+file; dot segments and
     *  SMB empty segments refused) are all checked; the
     *  original string is what libVLC receives. */
    static String[] parseNetwork(String uri) {
        if (uri == null) return null;
        String u = uri.trim();
        String scheme = CastError.schemeOf(u);
        if (!scheme.equals("smb") && !scheme.equals("http")
                && !scheme.equals("https")
                && !scheme.equals("ftp"))
            return null;
        String prefix = scheme + "://";
        if (!u.toLowerCase(Locale.ROOT).startsWith(prefix)
                || u.indexOf('\\') >= 0
                || CastUtil.hasControl(u))
            return null;
        String rest = u.substring(prefix.length());
        int authEnd = rest.length();
        for (char c : new char[]{'/', '?', '#'}) {
            int at = rest.indexOf(c);
            if (at >= 0 && at < authEnd) authEnd = at;
        }
        String authority = rest.substring(0, authEnd);
        String tail = rest.substring(authEnd);
        if (authority.isEmpty()
                || authority.indexOf(' ') >= 0)
            return null;
        int at = authority.lastIndexOf('@');
        String hostPort = authority;
        if (at >= 0) {
            if (at == 0 || at == authority.length() - 1)
                return null; // empty userinfo or empty host
            hostPort = authority.substring(at + 1);
        }
        String host;
        int port = defaultPort(scheme);
        if (hostPort.startsWith("[")) {
            int close = hostPort.indexOf(']');
            if (close <= 1) return null;
            host = hostPort.substring(1, close);
            if (!host.matches("[0-9A-Fa-f:.]+")
                    || host.indexOf(':') < 0)
                return null;
            String after = hostPort.substring(close + 1);
            if (!after.isEmpty()) {
                if (!after.startsWith(":")) return null;
                port = parsePort(after.substring(1));
                if (port < 0) return null;
            }
        } else {
            int colon = hostPort.indexOf(':');
            if (colon >= 0) {
                if (hostPort.indexOf(':', colon + 1) >= 0)
                    return null;
                host = hostPort.substring(0, colon);
                port = parsePort(
                        hostPort.substring(colon + 1));
                if (port < 0) return null;
            } else {
                host = hostPort;
            }
            if (!isValidHost(host)) return null;
        }
        // Path: fragment/query do not name the file.
        String path = tail;
        int hash = path.indexOf('#');
        if (hash >= 0) path = path.substring(0, hash);
        String query = "";
        int q = path.indexOf('?');
        if (q >= 0) {
            query = path.substring(q + 1);
            path = path.substring(0, q);
        }
        if (!path.startsWith("/")) return null;
        List<String> seg = new ArrayList<>();
        for (String part : path.split("/", -1)) {
            if (part.isEmpty()) {
                if ("smb".equals(scheme) && !seg.isEmpty())
                    return null; // empty SMB segment
                continue;
            }
            String decoded = part.replaceAll(
                    "(?i)%2e", ".");
            if (".".equals(decoded) || "..".equals(decoded))
                return null; // dot-segment escape
            seg.add(part);
        }
        if ("smb".equals(scheme)) {
            if (seg.size() < 2) return null; // share + file
        } else if (seg.isEmpty() && query.isEmpty()) {
            return null; // bare host names no media
        }
        String normHost = host.toLowerCase(Locale.ROOT);
        if (normHost.endsWith("."))
            normHost = normHost.substring(
                    0, normHost.length() - 1);
        return new String[]{scheme, normHost,
                String.valueOf(port), path};
    }

    private static int defaultPort(String scheme) {
        switch (scheme) {
            case "smb": return 445;
            case "https": return 443;
            case "ftp": return 21;
            default: return 80;
        }
    }

    private static int parsePort(String s) {
        if (s.isEmpty() || s.length() > 5
                || !s.matches("[0-9]+"))
            return -1;
        int port = Integer.parseInt(s);
        return port >= 1 && port <= 65535 ? port : -1;
    }

    private static boolean isValidHost(String host) {
        if (host.isEmpty() || host.length() > 253
                || host.indexOf('%') >= 0
                || host.startsWith(".")
                || host.startsWith("-")
                || host.contains(".."))
            return false;
        String h = host.endsWith(".")
                ? host.substring(0, host.length() - 1)
                : host;
        if (h.isEmpty()) return false;
        // Numeric forms must be a real dotted IPv4 — a bare
        // integer/hex host is an inet_aton alias trick.
        if (h.matches("[0-9.]+")) {
            String[] octets = h.split("\\.", -1);
            if (octets.length != 4) return false;
            for (String octet : octets) {
                if (octet.isEmpty() || octet.length() > 3
                        || Integer.parseInt(octet) > 255)
                    return false;
            }
            return true;
        }
        if (h.toLowerCase(Locale.ROOT).startsWith("0x"))
            return false;
        for (String label : h.split("\\.", -1)) {
            if (label.isEmpty() || label.length() > 63
                    || label.startsWith("-")
                    || label.endsWith("-")
                    || !label.matches("[A-Za-z0-9_-]+"))
                return false;
        }
        return true;
    }

    /** Subtitle slave gate: castable URI + subtitle
     *  extension (content grants exempt — no name in the
     *  URI; confinement decides) + host binding: a network
     *  subtitle must be same scheme/host/port as network
     *  media, so a sidecar can never point libVLC (and
     *  its credential dialog/keystore) at another server.
     *  Local/content sidecars are confined by resolve(). */
    static boolean isValidSubtitleUri(String subtitle,
                                      String media) {
        if (!isValidCastUri(subtitle)) return false;
        String sub = subtitle.trim();
        String scheme = CastError.schemeOf(sub);
        if ("content".equals(scheme)) return true;
        String path = sub;
        if (scheme.isEmpty() || "file".equals(scheme)) {
            path = CastUriResolver.filePathOf(sub);
            if (path == null) return false;
        } else {
            String[] parsed = parseNetwork(sub);
            String[] mediaParsed = parseNetwork(
                    media == null ? "" : media.trim());
            if (parsed == null || mediaParsed == null
                    || !parsed[0].equals(mediaParsed[0])
                    || !parsed[1].equals(mediaParsed[1])
                    || !parsed[2].equals(mediaParsed[2]))
                return false;
            path = parsed[3];
        }
        int hash = path.indexOf('#');
        if (hash >= 0) path = path.substring(0, hash);
        int q = path.indexOf('?');
        if (q >= 0) path = path.substring(0, q);
        String lower = CastUriResolver.percentDecode(path)
                .toLowerCase(Locale.ROOT);
        for (String ext : new String[]{".vtt", ".srt",
                ".ass", ".ssa", ".sub", ".sbv", ".ttml"})
            if (lower.endsWith(ext)) return true;
        return false;
    }

}
