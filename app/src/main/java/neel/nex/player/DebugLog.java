package neel.nex.player;

import android.content.Context;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;

/**
 * Verbose/debug log files (6.0.3): one place that knows
 * where they live and how Save/Share combines them.
 *
 * Local playback logs to cache/vlc.log (Player/Audio
 * engines, only while verbose is on). Cast/browse share
 * one LibVLC instance that file-logs to
 * cache/cast-vlc.log ONLY while verbose is on (D3: it
 * used to log always, persisting IPs/paths/possibly SMB
 * logins past verbose-off and forget-server), plus
 * cache/cast-stage.log stage markers (fixed tokens only).
 * Enabling verbose seeds vlc.log at once (the file exists
 * before any playback), and Save/Share exports one
 * redacted bundle — vlc.log always, the cast logs only
 * while verbose is on. Turning verbose off, starting
 * with verbose off, and forgetting a server delete ALL
 * of vlc.log/cast-vlc.log/cast-stage.log + the shared
 * copy (deleteAll). Every log file is capped/rotated
 * (rotateIfOversized) so none grows without bound.
 */
final class DebugLog {
    private DebugLog() {}

    static final String LOCAL = "vlc.log";
    static final String CAST = "cast-vlc.log";
    static final String STAGE = "cast-stage.log";
    // D13 export budgets: tail of each file, whole
    // bundle bounded (~1.75 MiB before redaction, was
    // up to ~18 MiB of head content).
    private static final int CAP_LOCAL = 1024 * 1024;
    private static final int CAP_CAST = 512 * 1024;
    private static final int CAP_STAGE = 256 * 1024;
    /** On-disk cap per log file (D3). Rotation keeps the
     *  newest half; the export cap above stays the read
     *  bound even if a native logger outruns rotation. */
    static final long MAX_LOG_BYTES = 2L * 1024 * 1024;

    static File localFile(Context ctx) {
        return new File(ctx.getCacheDir(), LOCAL);
    }

    static File castFile(Context ctx) {
        return new File(ctx.getCacheDir(), CAST);
    }

    static File stageFile(Context ctx) {
        return new File(ctx.getCacheDir(), STAGE);
    }

    /** Delete verbose debug logs + the shared copy (D3):
     *  verbose switched off, startup with verbose off.
     *  STAGE is kept (capped): it holds fixed stage tokens +
     *  redacted crash text, and deleting it at startup would
     *  destroy the previous session's crash evidence before
     *  checkPreviousStageLog can read it (verbose-off is the
     *  default, a crash forces restart). Forget-server still
     *  deletes it via DataWipe. Best-effort. */
    static void deleteAll(Context ctx) {
        try {
            File cache = ctx.getCacheDir();
            capFile(new File(cache, STAGE), 256 * 1024, 128 * 1024);
            for (String name : new String[] {LOCAL, CAST}) {
                emptyAndDelete(new File(cache, name));
            }
        } catch (Exception ignored) {}
        SecUtil.deleteSharedLog(ctx);
    }

    /** Emptied first because the native logger may still hold the
     *  file open, and a deleted open file keeps its contents until
     *  the app ends. */
    static void emptyAndDelete(File f) {
        if (f == null) return;
        // Remove a link itself, never empty what it points to.
        if (SecUtil.isSymlink(f)) { f.delete(); return; }
        if (!f.isFile()) return;
        try (java.io.RandomAccessFile r = new java.io.RandomAccessFile(f, "rw")) {
            r.setLength(0);
        } catch (Exception e) { NexLog.survived("empty " + f.getName(), e); }
        f.delete();
    }

    /** Rotate one log file down to its newest half when
     *  it passes MAX_LOG_BYTES (D3 cap). Called at
     *  startup (verbose on), at shared-instance creation,
     *  and before stage/crash appends — the points where
     *  no native logger is mid-write on the file, or the
     *  append itself is ours. Best-effort, never throws. */
    static void rotateIfOversized(File f) {
        try {
            if (f == null || !f.isFile()
                    || f.length() <= MAX_LOG_BYTES) return;
            int keep = (int) (MAX_LOG_BYTES / 2);
            byte[] tail = new byte[keep];
            try (java.io.RandomAccessFile in =
                    new java.io.RandomAccessFile(f, "r")) {
                in.seek(f.length() - keep);
                in.readFully(tail);
            }
            // Start on a line boundary when one is in reach.
            int start = 0;
            while (start < keep && tail[start] != '\n') start++;
            if (start < keep) start++;
            try (FileOutputStream out = new FileOutputStream(f)) {
                out.write(tail, start, keep - start);
            }
        } catch (Exception ignored) {
            // Logging hygiene must never break playback.
        }
    }

    /** Rotate all three log files (startup, verbose on). */
    static void rotateAll(Context ctx) {
        try {
            File cache = ctx.getCacheDir();
            for (String name : new String[] {LOCAL, CAST, STAGE})
                rotateIfOversized(new File(cache, name));
        } catch (Exception ignored) {}
    }

    /** Create vlc.log with a header if missing/empty, so
     *  the log exists from the moment verbose is switched
     *  on — Save/Share never dead-ends, and the native
     *  file logger appends/truncates a real file. */
    static void ensureSeed(Context ctx) {
        try {
            File f = localFile(ctx);
            if (f.isFile() && f.length() > 0) return;
            File dir = f.getParentFile();
            if (dir != null && !dir.isDirectory()) dir.mkdirs();
            try (FileOutputStream out = new FileOutputStream(f)) {
                out.write(seedText().getBytes(StandardCharsets.UTF_8));
            }
        } catch (Exception e) {
            NexLog.survived("seed vlc.log", e);
        }
    }

    static String seedText() {
        return "NexPlayer verbose log enabled "
                + new java.text.SimpleDateFormat(
                        "yyyy-MM-dd HH:mm:ss", java.util.Locale.US)
                        .format(new java.util.Date())
                + "\nPlay a video (local or cast), then use "
                + "About > Save debug log.\n";
    }

    /** True when Save/Share has something real to export:
     *  verbose on (seed + any cast logs), or a local log
     *  left from an earlier verbose session. */
    static boolean hasSaveable(Context ctx) {
        if (new Prefs(ctx).verboseLogs()) {
            ensureSeed(ctx);
            return true;
        }
        File f = localFile(ctx);
        return f.isFile() && f.length() > 0;
    }

    /** One redacted bundle for Save/Share. Cast sections
     *  are included only while verbose is on. */
    static String combinedText(Context ctx) {
        boolean verbose = new Prefs(ctx).verboseLogs();
        if (verbose) ensureSeed(ctx);
        StringBuilder sb = new StringBuilder();
        appendSection(sb, LOCAL, readTail(localFile(ctx), CAP_LOCAL));
        if (verbose) {
            appendSection(sb, CAST,
                    readTail(castFile(ctx), CAP_CAST));
            appendSection(sb, STAGE,
                    readTail(stageFile(ctx), CAP_STAGE));
        }
        return SecUtil.redact(sb.toString());
    }

    /** Pure section join (tested): empty sections are
     *  omitted, never a bare header. */
    static void appendSection(StringBuilder sb, String name,
                              String text) {
        if (text == null || text.trim().isEmpty()) return;
        if (sb.length() > 0) sb.append('\n');
        sb.append("===== ").append(name).append(" =====\n");
        sb.append(text);
        if (!text.endsWith("\n")) sb.append('\n');
    }

    /** M9 cap: trim a log file to its newest tail when it
     *  grows past the cap, so a verbose session cannot retain
     *  unbounded credential-bearing native lines. */
    static void capFile(File f, long maxBytes, long keepBytes) {
        try {
            if (f == null || !f.isFile() || f.length() <= maxBytes) return;
            byte[] tail = new byte[(int) Math.min(keepBytes, f.length())];
            try (java.io.RandomAccessFile raf =
                         new java.io.RandomAccessFile(f, "r")) {
                raf.seek(f.length() - tail.length);
                raf.readFully(tail);
            }
            try (FileOutputStream out = new FileOutputStream(f)) {
                out.write(tail);
            }
        } catch (Exception e) {
            NexLog.survived("cap debug log", e);
        }
    }

    /** Tail of one log file, at most cap bytes (D13):
     *  the most recent failure is at the END — the old
     *  head read exported the oldest content and omitted
     *  it. A truncated tail starts on a line boundary.
     *  Package-private for tests. */
    static String readTail(File f, int cap) {
        if (f == null || cap <= 0 || !f.isFile()
                || f.length() == 0) return "";
        try {
            long len = f.length();
            int want = (int) Math.min(len, cap);
            byte[] raw = new byte[want];
            int got = 0;
            try (java.io.RandomAccessFile in =
                    new java.io.RandomAccessFile(f, "r")) {
                in.seek(len - want);
                // Shrink race: native logger may truncate
                // between length() and read — keep what we
                // got instead of losing the whole section.
                while (got < want) {
                    int n = in.read(raw, got, want - got);
                    if (n < 0) break;
                    got += n;
                }
            }
            if (got == 0) return "";
            want = got;
            int start = 0;
            if (len > want) {
                // Drop the partial first line (and any
                // split UTF-8 sequence inside it).
                while (start < want && raw[start] != '\n')
                    start++;
                if (start < want) start++;
            }
            return new String(raw, start, want - start,
                    StandardCharsets.UTF_8);
        } catch (Exception e) {
            NexLog.survived("read debug log", e);
            return "";
        }
    }
}
