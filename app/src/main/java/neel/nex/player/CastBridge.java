package neel.nex.player;

import android.content.Context;

import java.util.List;

import neel.nex.player.modules.host.ModuleHost;

/** Host side of the Cast contract: the "cast" permission gate
 *  and parameter normalisation in front of CastVlcEngine —
 *  libVLC's renderer discovery + sout chromecast chain,
 *  integrated as VLC Android does it (docs/CAST_HARD_PLAN.md).
 *  No Google Cast SDK, no second engine. Bridge only: no
 *  screens, no sources, no user wording; modules own those.
 *  One bridge per module id (like HostBridge), one shared
 *  engine/session per app. The contract's contentType and
 *  subtitleType are IGNORED — the VLC route has no MIME type
 *  to hand a receiver; libVLC decides from the media itself. */
final class CastBridge {
    static final String PERMISSION = "cast";

    /** What the engine must do once the gate has passed.
     *  Implemented by CastVlcEngine; tests use a fake. Every
     *  boolean is honest: true only when the action was
     *  accepted by the state machine / player. */
    interface Backend {
        ModuleHost.CastSearch startDiscovery(Context context,
                String moduleId, ModuleHost.CastListener listener);
        boolean registerListener(Context context, String moduleId,
                ModuleHost.CastListener listener);
        boolean connect(Context context, String deviceId);
        boolean load(Context context, LoadParams params);
        boolean play(Context context);
        boolean pause(Context context);
        boolean seek(Context context, long positionMs);
        boolean setVolume(Context context, double volume);
        boolean stop(Context context);
        ModuleHost.CastState state(Context context);
        /** Real audio tracks of the casting player (5.4.17
         *  picker). Default: none known. */
        default java.util.List<AudioTrack> audioTracks(
                Context context) {
            return java.util.Collections.emptyList();
        }
        default boolean setAudioTrack(Context context,
                                      int trackId) {
            return false;
        }
        /** File/network info for the cast screen (5.4.18). */
        default CastInfo castInfo(Context context) {
            return new CastInfo();
        }
        /** Pending async cast-player release token, or
         *  null (5.4.13 disconnect-to-local sequencing). */
        Object releaseToken();
        boolean awaitRelease(Object token, long timeoutMs);
    }

    /** Normalised load request handed to the engine. The
     *  original media URI travels unchanged (file/content/
     *  smb/http); CastUriResolver resolves it host-side. */
    static final class LoadParams {
        final String url, title;
        final long startPositionMs;
        final String subtitleUrl;
        /** SMB login for media options when the URI carries
         *  no userinfo (email username, domain): the local
         *  player passes --smb-user/--smb-pwd/--smb-domain
         *  instance options; cast passes the same names as
         *  media options. Never logged. */
        final String smbUser, smbPass, smbDomain;
        /** Listing file size + known duration (history),
         *  0 unknown — info panel + seek seeding. */
        final long fileSizeBytes, durationMs;
        LoadParams(String url, String title, long startPositionMs,
                   String subtitleUrl) {
            this(url, title, startPositionMs, subtitleUrl,
                    "", "", "");
        }
        LoadParams(String url, String title, long startPositionMs,
                   String subtitleUrl, String smbUser,
                   String smbPass, String smbDomain) {
            this(url, title, startPositionMs, subtitleUrl,
                    smbUser, smbPass, smbDomain, 0, 0);
        }
        LoadParams(String url, String title, long startPositionMs,
                   String subtitleUrl, String smbUser,
                   String smbPass, String smbDomain,
                   long fileSizeBytes, long durationMs) {
            this.url = url;
            // L13: title capped/sanitised at the gate, so
            // meta-title, notification and module page all
            // carry the same bounded single-line string.
            this.title = CastUtil.cleanTitle(title);
            this.startPositionMs = startPositionMs;
            this.subtitleUrl = subtitleUrl;
            this.smbUser = smbUser == null ? "" : smbUser;
            this.smbPass = smbPass == null ? "" : smbPass;
            this.smbDomain = smbDomain == null ? "" : smbDomain;
            this.fileSizeBytes = Math.max(0, fileSizeBytes);
            this.durationMs = Math.max(0, durationMs);
        }
    }

    /** One audio track of the casting file. */
    static final class AudioTrack {
        final int id;
        final String name;
        final boolean current;
        AudioTrack(int id, String name, boolean current) {
            this.id = id;
            this.name = CastUtil.cleanText(name, 128);
            this.current = current;
        }
    }

    private static volatile Backend sharedBackend;

    /** Pending cast-player release token from the shared
     *  engine, or null when no engine/release exists.
     *  Never creates the engine just to ask. */
    static Object pendingReleaseToken() {
        Backend b = sharedBackend;
        return b == null ? null : b.releaseToken();
    }

    /** Wait off-main for a pendingReleaseToken() release. */
    static boolean awaitRelease(Object token, long timeoutMs) {
        Backend b = sharedBackend;
        return b == null || b.awaitRelease(token, timeoutMs);
    }

    private final String moduleId;
    private final List<String> permissions;
    /** H5: host Cast is a sensitive capability; declaring
     *  "cast" is not enough, the module must be official. */
    private final boolean official;
    private final Backend backend;

    CastBridge(String moduleId, List<String> permissions) {
        this(moduleId, permissions, false, null);
    }

    CastBridge(String moduleId, List<String> permissions,
               boolean official) {
        this(moduleId, permissions, official, null);
    }

    /** Test seam: an explicit backend instead of the engine. */
    CastBridge(String moduleId, List<String> permissions,
               Backend backend) {
        this(moduleId, permissions, false, backend);
    }

    CastBridge(String moduleId, List<String> permissions,
               boolean official, Backend backend) {
        this.moduleId = moduleId;
        this.permissions = permissions;
        this.official = official;
        this.backend = backend;
    }

    private Backend backend() {
        if (backend != null) return backend;
        Backend b = sharedBackend;
        if (b == null) {
            synchronized (CastBridge.class) {
                b = sharedBackend;
                if (b == null) {
                    b = new CastVlcEngine();
                    sharedBackend = b;
                }
            }
        }
        return b;
    }

    boolean allowed() {
        return official && permissions != null
                && permissions.contains(PERMISSION);
    }

    ModuleHost.CastSearch startDiscovery(Context context,
            ModuleHost.CastListener listener) {
        if (!allowed() || context == null || listener == null)
            return () -> { };
        return backend().startDiscovery(context, moduleId, listener);
    }

    boolean registerListener(Context context,
            ModuleHost.CastListener listener) {
        if (!allowed() || context == null) return false;
        return backend().registerListener(context, moduleId,
                listener);
    }

    boolean connect(Context context, String deviceId) {
        // Exact allocated id only (M8): bounded, single-line;
        // the engine does a plain map lookup, no fuzzy match.
        if (!allowed() || context == null
                || deviceId == null || deviceId.isEmpty()
                || deviceId.length() > 160
                || CastUtil.hasControl(deviceId))
            return false;
        return backend().connect(context, deviceId);
    }

    /** contentType/subtitleType are contract leftovers, ignored
     *  by design (see class comment). */
    boolean load(Context context, String url, String contentType,
                 String title, long startPositionMs,
                 String subtitleUrl, String subtitleType) {
        if (!allowed() || context == null) return false;
        LoadParams p = normalizeLoad(url, title, startPositionMs,
                subtitleUrl);
        return p != null && backend().load(context, p);
    }

    /** Host-player load with the SMB login the browser
     *  already used (extras), for URIs without userinfo. */
    boolean load(Context context, String url, String title,
                 long startPositionMs, String subtitleUrl,
                 String smbUser, String smbPass,
                 String smbDomain) {
        return load(context, url, title, startPositionMs,
                subtitleUrl, smbUser, smbPass, smbDomain, 0, 0);
    }

    boolean load(Context context, String url, String title,
                 long startPositionMs, String subtitleUrl,
                 String smbUser, String smbPass,
                 String smbDomain, long fileSizeBytes,
                 long durationMs) {
        if (!allowed() || context == null) return false;
        LoadParams base = normalizeLoad(url, title,
                startPositionMs, subtitleUrl);
        if (base == null) return false;
        return backend().load(context, new LoadParams(
                base.url, base.title, base.startPositionMs,
                base.subtitleUrl, smbUser, smbPass, smbDomain,
                fileSizeBytes, durationMs));
    }

    boolean play(Context context) {
        return allowed() && context != null
                && backend().play(context);
    }

    boolean pause(Context context) {
        return allowed() && context != null
                && backend().pause(context);
    }

    boolean seek(Context context, long positionMs) {
        return allowed() && context != null
                && backend().seek(context,
                        Math.max(0, positionMs));
    }

    boolean setVolume(Context context, double volume) {
        return allowed() && context != null
                && backend().setVolume(context,
                        clampVolume(volume));
    }

    boolean stop(Context context) {
        return allowed() && context != null
                && backend().stop(context);
    }

    ModuleHost.CastState state(Context context) {
        if (!allowed() || context == null) return null;
        return backend().state(context);
    }

    java.util.List<AudioTrack> audioTracks(Context context) {
        if (!allowed() || context == null)
            return java.util.Collections.emptyList();
        return backend().audioTracks(context);
    }

    boolean setAudioTrack(Context context, int trackId) {
        return allowed() && context != null
                && backend().setAudioTrack(context, trackId);
    }

    CastInfo castInfo(Context context) {
        if (!allowed() || context == null) return new CastInfo();
        return backend().castInfo(context);
    }

    // ---- pure helpers (unit-tested) ----

    static double clampVolume(double volume) {
        if (Double.isNaN(volume)) return 0;
        return Math.max(0, Math.min(1, volume));
    }

    /** Null when the URI is not one libVLC can be handed.
     *  Original media URIs only — scheme/host/path grammar
     *  and local confinement shape in CastUriResolver
     *  (H3). A subtitle slave must additionally pass the
     *  extension + same-host gate; anything else is
     *  dropped to "" and the load proceeds without it. */
    static LoadParams normalizeLoad(String url, String title,
            long startPositionMs, String subtitleUrl) {
        String u = url == null ? "" : url.trim();
        if (!isCastableUri(u)) return null;
        String sub = subtitleUrl == null ? "" : subtitleUrl.trim();
        if (!isCastableSubtitleUri(sub, u)) sub = "";
        return new LoadParams(u, CastUtil.cleanTitle(title),
                Math.max(0, startPositionMs), sub);
    }

    static boolean isCastableUri(String uri) {
        return CastUriResolver.isValidCastUri(uri);
    }

    static boolean isCastableSubtitleUri(String subtitle,
                                         String media) {
        return CastUriResolver.isValidSubtitleUri(
                subtitle, media);
    }
}
