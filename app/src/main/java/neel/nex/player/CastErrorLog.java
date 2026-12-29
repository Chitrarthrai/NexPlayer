package neel.nex.player;

import android.content.Context;

import java.io.File;
import java.io.FileOutputStream;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.regex.Pattern;

/** Persistent Cast last-error funnel (7.5.2):
 *  filesDir/cast-last-error.txt, append ring capped at
 *  ~64 KiB. The live snapshot error is cleared by the
 *  next connect/play/stop, which erased exactly the
 *  evidence needed after a failed cast; this file is
 *  retained separately and never cleared by success.
 *  Every entry carries timestamp, app version, stage and
 *  error code, and the detail is redacted before it is
 *  written: no IPs, no MACs, no URI userinfo/credentials,
 *  no secret values. The Cast page reads it back through
 *  read()/lastEntry(). Logging never blocks casting:
 *  every failure here is swallowed. */
final class CastErrorLog {
    private CastErrorLog() {}

    static final String FILE_NAME = "cast-last-error.txt";
    static final int MAX_BYTES = 64 * 1024;
    private static final int MAX_DETAIL_CHARS = 4000;

    private static final Pattern IPV4 = Pattern.compile(
            "\\b\\d{1,3}(?:\\.\\d{1,3}){3}(?::\\d{1,5})?\\b");
    private static final Pattern IPV6 = Pattern.compile(
            "\\b(?:[0-9a-fA-F]{1,4}:){2,7}[0-9a-fA-F]{1,4}\\b"
                    + "|\\[[0-9a-fA-F:]+\\](?::\\d{1,5})?");
    private static final Pattern MAC = Pattern.compile(
            "\\b(?:[0-9a-fA-F]{2}[:-]){5}[0-9a-fA-F]{2}\\b");

    private static File file(Context ctx) {
        return new File(ctx.getFilesDir(), FILE_NAME);
    }

    /** Append one error entry (ring-trimmed). Any thread. */
    static synchronized void append(Context ctx,
                                    CastError error,
                                    String stage) {
        if (ctx == null || error == null) return;
        try {
            String entry = format(System.currentTimeMillis(),
                    BuildConfig.VERSION_NAME + " (code "
                            + BuildConfig.VERSION_CODE + ")",
                    stage, error);
            File f = file(ctx);
            String kept = trimToCap(readFile(f) + entry);
            try (FileOutputStream out =
                    new FileOutputStream(f, false)) {
                out.write(kept.getBytes(StandardCharsets.UTF_8));
                out.flush();
            }
        } catch (Exception ignored) {
            // Diagnostics must never block casting.
        }
    }

    /** Whole retained ring, oldest first; "" when none.
     *  Static read API for the Cast page UI. */
    static synchronized String read(Context ctx) {
        if (ctx == null) return "";
        try {
            return readFile(file(ctx));
        } catch (Exception ignored) {
            return "";
        }
    }

    /** Newest entry only (header + detail); "" when none. */
    static synchronized String lastEntry(Context ctx) {
        String all = read(ctx);
        int at = all.lastIndexOf("\n20");
        return at < 0 ? all.trim()
                : all.substring(at + 1).trim();
    }

    private static String readFile(File f) throws Exception {
        if (!f.isFile()) return "";
        long len = f.length();
        int want = (int) Math.min(len, MAX_BYTES);
        byte[] buf = new byte[want];
        try (RandomAccessFile r = new RandomAccessFile(f, "r")) {
            r.seek(len - want);
            r.readFully(buf);
        }
        return new String(buf, StandardCharsets.UTF_8);
    }

    /** One entry. Pure; detail redacted + capped. */
    static String format(long timeMs, String version,
                         String stage, CastError error) {
        String when = new SimpleDateFormat(
                "yyyy-MM-dd HH:mm:ss", Locale.US)
                .format(new Date(timeMs));
        String st = stage == null || stage.isEmpty()
                ? error.stage() : stage;
        StringBuilder sb = new StringBuilder();
        sb.append(when)
                .append(" version=").append(nz(version))
                .append(" stage=").append(st)
                .append(" code=").append(error.code.name())
                .append('(').append(error.number()).append(')')
                .append('\n');
        String detail = redact(error.detail);
        if (detail.length() > MAX_DETAIL_CHARS)
            detail = detail.substring(0, MAX_DETAIL_CHARS);
        if (!detail.isEmpty()) {
            for (String line : detail.split("\n", -1))
                sb.append("  ").append(line).append('\n');
        }
        return sb.toString();
    }

    /** Detail made safe to persist: URI userinfo and
     *  secret values out (CastError.redact / SecUtil /
     *  CastUtil layers), IP and MAC addresses out. Pure. */
    static String redact(String detail) {
        if (detail == null) return "";
        String out = CastError.redact(detail);
        out = SecUtil.redact(out);
        out = CastUtil.redact(out);
        out = IPV6.matcher(out).replaceAll("[ip]");
        out = IPV4.matcher(out).replaceAll("[ip]");
        out = MAC.matcher(out).replaceAll("[mac]");
        return out;
    }

    /** Keep the newest MAX_BYTES, cut on a line boundary
     *  so no entry starts mid-line. Pure. */
    static String trimToCap(String text) {
        if (text == null) return "";
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        if (bytes.length <= MAX_BYTES) return text;
        String tail = new String(bytes,
                bytes.length - MAX_BYTES, MAX_BYTES,
                StandardCharsets.UTF_8);
        int nl = tail.indexOf('\n');
        return nl >= 0 ? tail.substring(nl + 1) : tail;
    }

    private static String nz(String s) {
        return s == null ? "" : s;
    }
}
