package neel.nex.player;

import android.content.Context;
import android.media.AudioManager;

import org.videolan.libvlc.LibVLC;

import java.io.File;

/** VLC-model shared LibVLC (5.4.14, docs §26): ONE
 *  process instance for SMB browse, DLNA and Cast
 *  discovery/player — the exact SMB-click cast path.
 *  VLC Android has one singleton (VLCInstance); NexPlayer
 *  had browse/DLNA/cast instances and released browse
 *  before cast load, i.e. native release under possibly
 *  live Media/discoverer objects at sout start.
 *  This instance is created once with the Cast/VLC
 *  option superset and never released in normal flow. */
final class SharedLibVlc {
    private SharedLibVlc() {}
    private static volatile LibVLC instance;
    private static int audiotrackSessionId;
    // Guarded by SharedLibVlc.class. Prewarm creates the
    // instance at process start, which would freeze the
    // creation-time prefs (Prefer SMB1, custom options,
    // caching, subtitle size/bold) before the user can change
    // them in Settings. Until the instance is first handed to
    // a real caller (browse/DLNA/Cast) and while no prewarm
    // clip is playing on it, get() may safely release and
    // recreate it when those prefs changed — nothing live
    // references it yet. Once handed out it is never
    // released/recreated (the singleton rule above), so
    // later changes apply on the next process start, exactly
    // as before prewarm existed.
    private static boolean handedOut;
    private static boolean prewarmActive;
    private static String createdOptionsKey;
    /** Last stale-options set already logged (once per changed
     *  set, not once per get()). Caller holds the class lock. */
    private static String staleLoggedKey;

    /** Creation-time prefs that end up as LibVLC options.
     *  Pure, tested. */
    static String optionsKey(int networkCachingMs, String subSize,
                             boolean subBold, boolean preferSmb1,
                             String customOptions) {
        return optionsKey(networkCachingMs, subSize, subBold,
                preferSmb1, customOptions, false);
    }

    static String optionsKey(int networkCachingMs, String subSize,
                             boolean subBold, boolean preferSmb1,
                             String customOptions,
                             boolean verboseLogs) {
        String custom = customOptions == null ? "" : customOptions;
        return networkCachingMs + "|" + subSize + "|" + subBold
                + "|" + preferSmb1 + "|" + verboseLogs
                + "|" + custom.length() + ":" + custom;
    }

    private static String optionsKey(Prefs prefs) {
        return optionsKey(prefs.networkCachingMs(), prefs.subSize(),
                prefs.subBold(), prefs.preferSmb1(),
                prefs.customVlcOptions(), prefs.verboseLogs());
    }

    static LibVLC get(Context ctx) {
        synchronized (SharedLibVlc.class) {
            Context app = ctx.getApplicationContext();
            LibVLC v = instance;
            if (v != null && !v.isReleased()) {
                if (!handedOut && !prewarmActive
                        && !optionsKey(new Prefs(app))
                                .equals(createdOptionsKey)) {
                    // Only prewarm has touched it and its
                    // options are stale: recreate with the
                    // current prefs instead of freezing them.
                    try { v.release(); } catch (Throwable ignored) {}
                    instance = null;
                } else {
                    // Handed out (or prewarm clip playing): the
                    // instance must not be released/recreated
                    // under live browse/DLNA/cast objects, so
                    // changed settings apply next process start.
                    // Detect the drift and log it once per
                    // changed set instead of silently serving
                    // stale options. (Custom-option text itself
                    // is never logged.)
                    String now = optionsKey(new Prefs(app));
                    if (!now.equals(createdOptionsKey)
                            && !now.equals(staleLoggedKey)) {
                        staleLoggedKey = now;
                        NexLog.note("shared libvlc options stale:"
                                + " settings changed after creation;"
                                + " browse/DLNA/cast keep startup options"
                                + " until process restart (not recreating"
                                + " under live objects)");
                    }
                    handedOut = true;
                    return v;
                }
            }
            LibVLC created = createLocked(app);
            handedOut = true;
            return created;
        }
    }

    /** Caller holds SharedLibVlc.class. Does not mark the
     *  instance handed out (prewarm uses this directly). */
    private static LibVLC createLocked(Context app) {
        Prefs prefs = new Prefs(app);
        CastVlcOptions.Params p = new CastVlcOptions.Params();
        p.networkCachingMs = prefs.networkCachingMs();
        p.deblocking = PlayerEngineChunk.deblockingValue();
        p.subSize = prefs.subSize();
        p.subBold = prefs.subBold();
        p.customOptions = prefs.customVlcOptions();
        p.preferSmb1 = prefs.preferSmb1();
        p.keystoreFile = new File(app.getDir("keystore",
                Context.MODE_PRIVATE), "file")
                .getAbsolutePath();
        // D3/M9: shared-instance file logging follows the
        // verbose pref. Off: no logfile option, and any
        // cast logs left from an earlier verbose session
        // are deleted before the instance exists. On:
        // rotate the cast log down to cap first.
        p.verboseLogs = prefs.verboseLogs();
        if (p.verboseLogs) {
            DebugLog.rotateIfOversized(DebugLog.castFile(app));
            p.logFile = DebugLog.castFile(app).getAbsolutePath();
        } else {
            // Only the cast log is this instance's business:
            // vlc.log/shared copy belong to startup + toggle.
            try { DebugLog.castFile(app).delete(); }
            catch (Exception ignored) {}
            p.logFile = "";
        }
        if (audiotrackSessionId == 0) {
            try {
                AudioManager am = (AudioManager) app
                        .getSystemService(
                                Context.AUDIO_SERVICE);
                if (am != null) audiotrackSessionId =
                        am.generateAudioSessionId();
            } catch (Exception ignored) {}
        }
        p.audiotrackSessionId = audiotrackSessionId;
        instance = new LibVLC(app,
                CastVlcOptions.libOptions(p));
        createdOptionsKey = optionsKey(prefs);
        staleLoggedKey = null;
        return instance;
    }

    static boolean alive() {
        LibVLC v = instance;
        return v != null && !v.isReleased();
    }

    private static final java.util.concurrent.atomic.AtomicBoolean PREWARMED =
            new java.util.concurrent.atomic.AtomicBoolean();

    /** ANR prewarm (26 Dec 2026 device log): the FIRST video
     *  playback after install spent 18,671,104 us (18.7 s) in
     *  freetype's "Building font databases" (fontconfig cache
     *  build) inside vout creation; every later playback took
     *  ~1-3 ms from cache. That first-play stall is an ANR
     *  ("isn't responding") on the video page. So: at app
     *  start, off the main thread, create the shared instance
     *  (also moves the 368-module LibVLC creation off whichever
     *  main-thread caller would have hit it first) and, unless
     *  a fontconfig cache exists AND was prewarmed by this app
     *  version, play a tiny muted embedded clip with no
     *  surface — the text renderer (and its font database
     *  build) loads before vout creation, so the cache is
     *  built here instead of on first playback. The version
     *  stamp is the TV 7.0.2 fix ported: after an engine-bump
     *  update the old cache is present but invalidated, and
     *  trusting mere presence put the 10-12 s rebuild on
     *  first real play. Once per process, background
     *  priority (deliberate: prewarm must not compete with
     *  startup), every failure swallowed: prewarm must never
     *  break startup. */
    static void prewarmAsync(final Context ctx) {
        if (ctx == null || !PREWARMED.compareAndSet(false, true)) return;
        final Context app = ctx.getApplicationContext();
        Thread t = new Thread(() -> {
            try {
                android.os.Process.setThreadPriority(
                        android.os.Process.THREAD_PRIORITY_BACKGROUND);
            } catch (Throwable ignored) {}
            try {
                long g0 = android.os.SystemClock.elapsedRealtime();
                LibVLC lib;
                synchronized (SharedLibVlc.class) {
                    // Not get(): prewarm alone must not mark
                    // the instance handed out (see handedOut).
                    lib = instance != null && !instance.isReleased()
                            ? instance : createLocked(app);
                    prewarmActive = true;
                }
                try {
                    long getMs = android.os.SystemClock
                            .elapsedRealtime() - g0;
                    boolean cache = fontCachePresent(app);
                    boolean stamped = fontStampCurrent(app);
                    NexLog.note("vlc prewarm get " + getMs + "ms"
                            + " fontCache=" + cache
                            + " fontStamp=" + stamped);
                    if (cache && stamped) return;
                    // Round-3 patch 06 diagnostic: time the
                    // actual font-database build so the next
                    // device log proves it happened here, off
                    // the first-play path, and how long it
                    // took (>500 ms = the stall that used to
                    // land on first playback).
                    long t0 = android.os.SystemClock.elapsedRealtime();
                    String cacheBefore = fontCacheSignature(app);
                    boolean clipEnded = playTinyClip(app, lib);
                    long ms = android.os.SystemClock.elapsedRealtime() - t0;
                    NexLog.note("font-db prewarm " + ms + "ms"
                            + (ms > 500 ? " (>500ms threshold)" : ""));
                    // Stamp ONLY when the clip actually played to
                    // its end AND the font cache changed under it:
                    // a failed clip, or a stale cache the clip did
                    // not rebuild, must retry on the next launch,
                    // not be recorded as prewarmed for this version
                    // just because some cache file exists.
                    if (shouldStamp(clipEnded, cacheBefore,
                            fontCacheSignature(app))) {
                        writeFontStamp(app);
                    }
                } finally {
                    synchronized (SharedLibVlc.class) {
                        prewarmActive = false;
                    }
                }
            } catch (Throwable ignored) {
                // Startup must never depend on prewarm.
            }
        }, "nex-vlc-prewarm");
        t.setDaemon(true);
        t.start();
    }

    /** Fontconfig cache under libVLC's home (getDir("vlc"),
     *  the homePath LibVLC passes native): present and
     *  non-empty means the database build already happened
     *  and prewarm playback would be wasted work. */
    /** Pure stamp rule. Tested. */
    static boolean shouldStamp(boolean clipEnded, String cacheBefore,
                               String cacheAfter) {
        return clipEnded && cacheAfter != null && !cacheAfter.isEmpty()
                && !cacheAfter.equals(cacheBefore);
    }

    /** Cheap identity of the fontconfig cache (file count +
     *  total bytes + newest mtime), "" when absent/empty. */
    private static String fontCacheSignature(Context app) {
        try {
            File home = app.getDir("vlc", Context.MODE_PRIVATE);
            long[] acc = new long[3]; // count, bytes, max mtime
            accumulate(new File(home, ".cache/fontconfig"), acc);
            accumulate(new File(home, ".fontconfig"), acc);
            if (acc[0] == 0 || acc[1] == 0) return "";
            return acc[0] + "|" + acc[1] + "|" + acc[2];
        } catch (Throwable t) {
            return "";
        }
    }

    private static void accumulate(File f, long[] acc) {
        if (f == null || !f.exists()) return;
        if (f.isDirectory()) {
            File[] kids = f.listFiles();
            if (kids != null) for (File k : kids) accumulate(k, acc);
        } else if (f.length() > 0) {
            acc[0]++;
            acc[1] += f.length();
            acc[2] = Math.max(acc[2], f.lastModified());
        }
    }

    private static boolean fontCachePresent(Context app) {
        try {
            File home = app.getDir("vlc", Context.MODE_PRIVATE);
            return dirHasFiles(new File(home, ".cache/fontconfig"))
                    || dirHasFiles(new File(home, ".fontconfig"));
        } catch (Throwable t) {
            return false;
        }
    }

    private static File fontStampFile(Context app) {
        return new File(app.getDir("vlc", Context.MODE_PRIVATE),
                "font-prewarm-stamp");
    }

    private static String appVersion(Context app) {
        try {
            android.content.pm.PackageInfo pi = app
                    .getPackageManager()
                    .getPackageInfo(app.getPackageName(), 0);
            return pi.versionName + "/" + pi.versionCode;
        } catch (Throwable t) {
            return "unknown";
        }
    }

    /** Pure stamp compare. Tested. An unknown app version
     *  never counts as current (and is never stamped below):
     *  "unknown" matching "unknown" would skip prewarm on a
     *  version we could not even read. */
    static boolean stampMatches(String stamp, String version) {
        return stamp != null && version != null
                && !"unknown".equals(version)
                && version.equals(stamp.trim());
    }

    private static boolean fontStampCurrent(Context app) {
        try {
            File f = fontStampFile(app);
            if (!f.isFile()) return false;
            byte[] b = new byte[(int) Math.min(f.length(), 128)];
            try (java.io.FileInputStream in =
                         new java.io.FileInputStream(f)) {
                int n = in.read(b);
                if (n <= 0) return false;
                return stampMatches(new String(b, 0, n,
                        java.nio.charset.StandardCharsets.UTF_8),
                        appVersion(app));
            }
        } catch (Throwable t) {
            return false;
        }
    }

    private static void writeFontStamp(Context app) {
        if ("unknown".equals(appVersion(app))) return;
        try (java.io.FileOutputStream out =
                     new java.io.FileOutputStream(fontStampFile(app))) {
            out.write(appVersion(app).getBytes(
                    java.nio.charset.StandardCharsets.UTF_8));
        } catch (Throwable ignored) {}
    }

    private static boolean dirHasFiles(File dir) {
        File[] kids = dir.listFiles();
        if (kids == null) return false;
        for (File k : kids) {
            if (k.isFile() && k.length() > 0) return true;
            if (k.isDirectory() && dirHasFiles(k)) return true;
        }
        return false;
    }

    /** 64x64 black, 0.3 s, no audio track (1.5 KB MP4). */
    private static final String TINY_CLIP_B64 =
                    "AAAAIGZ0eXBpc29tAAACAGlzb21pc28yYXZjMW1wNDEAAAMwbW9vdgAAAGxtdmhkAAAAAAAAAAAA"
                    + "AAAAAAAD6AAAASwAAQAAAQAAAAAAAAAAAAAAAAEAAAAAAAAAAAAAAAAAAAABAAAAAAAAAAAAAAAA"
                    + "AABAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAgAAAlp0cmFrAAAAXHRraGQAAAADAAAA"
                    + "AAAAAAAAAAABAAAAAAAAASwAAAAAAAAAAAAAAAAAAAAAAAEAAAAAAAAAAAAAAAAAAAABAAAAAAAA"
                    + "AAAAAAAAAABAAAAAAEAAAABAAAAAAAAkZWR0cwAAABxlbHN0AAAAAAAAAAEAAAEsAAAAAAABAAAA"
                    + "AAHSbWRpYQAAACBtZGhkAAAAAAAAAAAAAAAAAAAoAAAADABVxAAAAAAALWhkbHIAAAAAAAAAAHZp"
                    + "ZGUAAAAAAAAAAAAAAABWaWRlb0hhbmRsZXIAAAABfW1pbmYAAAAUdm1oZAAAAAEAAAAAAAAAAAAA"
                    + "ACRkaW5mAAAAHGRyZWYAAAAAAAAAAQAAAAx1cmwgAAAAAQAAAT1zdGJsAAAAuXN0c2QAAAAAAAAA"
                    + "AQAAAKlhdmMxAAAAAAAAAAEAAAAAAAAAAAAAAAAAAAAAAEAAQABIAAAASAAAAAAAAAABFUxhdmM2"
                    + "My4yNC4xMDAgbGlieDI2NAAAAAAAAAAAAAAAGP//AAAAL2F2Y0MBQsAK/+EAF2dCwArZBCbARAAA"
                    + "AwAEAAADAFA8SJkgAQAFaMuDyyAAAAAQcGFzcAAAAAEAAAABAAAAFGJ0cnQAAAAAAABGUAAAAAAA"
                    + "AAAYc3R0cwAAAAAAAAABAAAAAwAABAAAAAAUc3RzcwAAAAAAAAABAAAAAQAAABxzdHNjAAAAAAAA"
                    + "AAEAAAABAAAAAwAAAAEAAAAgc3RzegAAAAAAAAAAAAAAAwAAAo8AAAAKAAAACgAAABRzdGNvAAAA"
                    + "AAAAAAEAAANgAAAAYnVkdGEAAABabWV0YQAAAAAAAAAhaGRscgAAAAAAAAAAbWRpcmFwcGwAAAAA"
                    + "AAAAAAAAAAAtaWxzdAAAACWpdG9vAAAAHWRhdGEAAAABAAAAAExhdmY2My4xNi4xMDAAAAAIZnJl"
                    + "ZQAAAqttZGF0AAACcQYF//9t3EXpvebZSLeWLNgg2SPu73gyNjQgLSBjb3JlIDE2NCByMzEwOCAz"
                    + "MWUxOWY5IC0gSC4yNjQvTVBFRy00IEFWQyBjb2RlYyAtIENvcHlsZWZ0IDIwMDMtMjAyMyAtIGh0"
                    + "dHA6Ly93d3cudmlkZW9sYW4ub3JnL3gyNjQuaHRtbCAtIG9wdGlvbnM6IGNhYmFjPTAgcmVmPTMg"
                    + "ZGVibG9jaz0xOjA6MCBhbmFseXNlPTB4MToweDExMSBtZT1oZXggc3VibWU9NyBwc3k9MSBwc3lf"
                    + "cmQ9MS4wMDowLjAwIG1peGVkX3JlZj0xIG1lX3JhbmdlPTE2IGNocm9tYV9tZT0xIHRyZWxsaXM9"
                    + "MSA4eDhkY3Q9MCBjcW09MCBkZWFkem9uZT0yMSwxMSBmYXN0X3Bza2lwPTEgY2hyb21hX3FwX29m"
                    + "ZnNldD0tMiB0aHJlYWRzPTIgbG9va2FoZWFkX3RocmVhZHM9MSBzbGljZWRfdGhyZWFkcz0wIG5y"
                    + "PTAgZGVjaW1hdGU9MSBpbnRlcmxhY2VkPTAgYmx1cmF5X2NvbXBhdD0wIGNvbnN0cmFpbmVkX2lu"
                    + "dHJhPTAgYmZyYW1lcz0wIHdlaWdodHA9MCBrZXlpbnQ9MjUwIGtleWludF9taW49MTAgc2NlbmVj"
                    + "dXQ9NDAgaW50cmFfcmVmcmVzaD0wIHJjX2xvb2thaGVhZD00MCByYz1jcmYgbWJ0cmVlPTEgY3Jm"
                    + "PTIzLjAgcWNvbXA9MC42MCBxcG1pbj0wIHFwbWF4PTY5IHFwc3RlcD00IGlwX3JhdGlvPTEuNDAg"
                    + "YXE9MToxLjAwAIAAAAAWZYiED/JigADD7JycnXXXXXXXXXXXXgAAAAZBmjgd4RgAAAAGQZpUBvhG";

    private static boolean playTinyClip(Context app, LibVLC lib) {
        File tmp = null;
        org.videolan.libvlc.MediaPlayer player = null;
        org.videolan.libvlc.Media media = null;
        final boolean[] ended = {false};
        try {
            tmp = new File(app.getCacheDir(), "vlc-prewarm.mp4");
            try (java.io.FileOutputStream out =
                         new java.io.FileOutputStream(tmp)) {
                out.write(android.util.Base64.decode(
                        TINY_CLIP_B64, android.util.Base64.DEFAULT));
            }
            player = new org.videolan.libvlc.MediaPlayer(lib);
            media = new org.videolan.libvlc.Media(
                    lib, tmp.getAbsolutePath());
            media.addOption(":no-audio");
            media.addOption(":no-video-title-show");
            final java.util.concurrent.CountDownLatch done =
                    new java.util.concurrent.CountDownLatch(1);
            player.setEventListener(ev -> {
                if (ev == null) return;
                if (ev.type == org.videolan.libvlc.MediaPlayer.Event.EndReached) {
                    ended[0] = true;
                    done.countDown();
                } else if (ev.type == org.videolan.libvlc.MediaPlayer.Event.EncounteredError
                        || ev.type == org.videolan.libvlc.MediaPlayer.Event.Stopped) {
                    done.countDown();
                }
            });
            player.setMedia(media);
            player.play();
            // Font build measured 18.7 s on device; bound the
            // wait well past it, then stop regardless.
            done.await(40, java.util.concurrent.TimeUnit.SECONDS);
        } catch (Throwable ignored) {
        } finally {
            try { if (player != null) player.stop(); } catch (Throwable ignored) {}
            try { if (player != null) player.setEventListener(null); } catch (Throwable ignored) {}
            try { if (media != null) media.release(); } catch (Throwable ignored) {}
            try { if (player != null) player.release(); } catch (Throwable ignored) {}
            try { if (tmp != null) tmp.delete(); } catch (Throwable ignored) {}
        }
        return ended[0];
    }
}
