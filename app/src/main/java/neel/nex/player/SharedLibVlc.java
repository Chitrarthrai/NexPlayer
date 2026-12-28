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

    static LibVLC get(Context ctx) {
        LibVLC v = instance;
        if (v != null && !v.isReleased()) return v;
        synchronized (SharedLibVlc.class) {
            v = instance;
            if (v != null && !v.isReleased()) return v;
            Context app = ctx.getApplicationContext();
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
            // Only while verbose logging is on: the log can hold
            // server addresses, file names and logins.
            if (prefs.verboseLogs()) p.logFile = new File(
                    app.getCacheDir(), DebugLog.CAST).getAbsolutePath();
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
            return instance;
        }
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
     *  main-thread caller would have hit it first) and, only
     *  when no fontconfig cache exists yet, play a tiny muted
     *  embedded clip with no surface — the text renderer (and
     *  its font database build) loads before vout creation, so
     *  the cache is built here instead of on first playback.
     *  Once per process, background priority, every failure
     *  swallowed: prewarm must never break startup. */
    static void prewarmAsync(final Context ctx) {
        if (ctx == null || !PREWARMED.compareAndSet(false, true)) return;
        final Context app = ctx.getApplicationContext();
        Thread t = new Thread(() -> {
            try {
                android.os.Process.setThreadPriority(
                        android.os.Process.THREAD_PRIORITY_BACKGROUND);
            } catch (Throwable ignored) {}
            try {
                LibVLC lib = get(app);
                if (lib == null || fontCachePresent(app)) return;
                // Round-3 patch 06 diagnostic: time the actual
                // font-database build so the next device log
                // proves it happened here, off the first-play
                // path, and how long it took (>500 ms = the
                // stall that used to land on first playback).
                long t0 = android.os.SystemClock.elapsedRealtime();
                playTinyClip(app, lib);
                long ms = android.os.SystemClock.elapsedRealtime() - t0;
                NexLog.note("font-db prewarm " + ms + "ms"
                        + (ms > 500 ? " (>500ms threshold)" : ""));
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
    private static boolean fontCachePresent(Context app) {
        try {
            File home = app.getDir("vlc", Context.MODE_PRIVATE);
            return dirHasFiles(new File(home, ".cache/fontconfig"))
                    || dirHasFiles(new File(home, ".fontconfig"));
        } catch (Throwable t) {
            return false;
        }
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

    private static void playTinyClip(Context app, LibVLC lib) {
        File tmp = null;
        org.videolan.libvlc.MediaPlayer player = null;
        org.videolan.libvlc.Media media = null;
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
                if (ev.type == org.videolan.libvlc.MediaPlayer.Event.EndReached
                        || ev.type == org.videolan.libvlc.MediaPlayer.Event.EncounteredError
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
    }
}
