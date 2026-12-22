package neel.nex.player.modules.watchstats;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/** What a played file counts as: its show (the folder it is in, or the
 *  folder above a season folder) and a hash that stands for the file, so
 *  file names are never stored. */
final class VideoId {
    private static final Pattern SEASON = Pattern.compile(
            "(season|series|staffel|saison|temporada|stagione)[ ._-]*\\d{1,3}\\b.*"
                    + "|s\\d{1,2}|specials", Pattern.CASE_INSENSITIVE);

    /** "" = counts towards hours, but has no show (DLNA, "Open with"). */
    final String show;
    final String file;

    private VideoId(String show, String file) {
        this.show = show;
        this.file = file;
    }

    /** null when the file must never be recorded: Vault (played from this
     *  phone's own loopback address) and anything on a dot path. */
    static VideoId of(String uri) {
        if (uri == null || uri.trim().isEmpty()) return null;
        String scheme = "", host = "", path = uri;
        int sep = uri.indexOf("://");
        if (sep > 0) {
            scheme = uri.substring(0, sep).toLowerCase(Locale.ROOT);
            String rest = uri.substring(sep + 3);
            int slash = rest.indexOf('/');
            host = slash < 0 ? rest : rest.substring(0, slash);
            path = slash < 0 ? "" : rest.substring(slash);
        } else if (uri.regionMatches(true, 0, "file:", 0, 5)) {
            path = uri.substring(5);
        }
        if (isLoopback(host) || isHidden(path)) return null;

        boolean local = scheme.isEmpty() || scheme.equals("file");
        if (!local && !scheme.equals("smb")) return new VideoId("", hash(uri));

        List<String> parts = new ArrayList<>();
        for (String s : path.split("/")) {
            if (!s.isEmpty()) parts.add(decode(s));
        }
        if (parts.isEmpty()) return new VideoId("", hash(uri));
        String name = parts.remove(parts.size() - 1);
        int root = local ? storageRoot(parts) : 0;
        if (parts.size() == root) {
            String show = root == 0 ? "" : root == 3 ? "Internal storage" : "SD card";
            return new VideoId(show, hash(show.isEmpty() ? uri : show + "\n\n" + name));
        }
        String show = parts.get(parts.size() - 1), season = "";
        if (parts.size() - 1 > root && SEASON.matcher(show).matches()) {
            season = show;
            show = parts.get(parts.size() - 2);
        }
        return new VideoId(show, hash((show + "\n" + season + "\n" + name).toLowerCase(Locale.ROOT)));
    }

    /** How many leading folders are just the storage itself:
     *  /storage/emulated/0 or /storage/12AB-34CD. */
    private static int storageRoot(List<String> parts) {
        if (parts.size() < 2 || !parts.get(0).equals("storage")) return 0;
        if (!parts.get(1).equals("emulated")) return 2;
        return parts.size() >= 3 ? 3 : 0;
    }

    private static boolean isLoopback(String authority) {
        String h = authority.substring(authority.lastIndexOf('@') + 1).toLowerCase(Locale.ROOT);
        return h.startsWith("127.") || h.startsWith("[::1]")
                || h.equals("localhost") || h.startsWith("localhost:");
    }

    /** Same rule as the app's hidden-folder check: any segment that starts
     *  with a dot, also when it is percent-encoded (twice). */
    private static boolean isHidden(String path) {
        for (String raw : path.split("/")) {
            for (String s : decode(decode(raw)).replace('\\', '/').split("/")) {
                if (s.startsWith(".") && !s.equals(".") && !s.equals("..")) return true;
            }
        }
        return false;
    }

    /** Percent-decoding that leaves a lone "%" and "+" as they are. */
    private static String decode(String s) {
        if (s.indexOf('%') < 0) return s;
        byte[] in = s.getBytes(StandardCharsets.UTF_8);
        ByteArrayOutputStream out = new ByteArrayOutputStream(in.length);
        for (int i = 0; i < in.length; i++) {
            if (in[i] == '%' && i + 2 < in.length) {
                int hi = Character.digit((char) in[i + 1], 16);
                int lo = Character.digit((char) in[i + 2], 16);
                if (hi >= 0 && lo >= 0) {
                    out.write((hi << 4) + lo);
                    i += 2;
                    continue;
                }
            }
            out.write(in[i]);
        }
        return new String(out.toByteArray(), StandardCharsets.UTF_8);
    }

    private static String hash(String s) {
        try {
            byte[] d = MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8));
            StringBuilder b = new StringBuilder(12);
            for (int i = 0; i < 6; i++) b.append(String.format(Locale.ROOT, "%02x", d[i] & 0xff));
            return b.toString();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
