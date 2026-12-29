package neel.nex.player;

import java.util.ArrayList;
import java.util.List;

/** Options for the dedicated cast LibVLC instance
 *  (docs/CAST_HARD_PLAN.md §4/§22, 5.4.9): VLC Android's
 *  Chromecast options from VLCOptions.libOptions —
 *  --no-sout-chromecast-audio-passthrough (instance pref
 *  default false), --sout-chromecast-conversion-quality=2,
 *  --sout-keep, and the keystore pair (--keystore
 *  file_crypt,none + --keystore-file <app keystore dir>/file)
 *  VLC always passes — plus the player prefs that do not
 *  fight the sout chain.
 *
 *  5.4.9 sout err9 fix (portrait 1220x2712 screen
 *  recording): the quality/passthrough/sout-keep/http-8010
 *  chain was already exact VLC; the divergences were ours.
 *  No --avcodec-hw force (VLC AUTOMATIC: forcing "any" ends
 *  the codec list in ",none" and MediaCodec direct-render
 *  frames cannot feed the transcode scaler), no forced
 *  --aout (the receiver is the output; a local aout choice
 *  must not pin the sout audio path), no caching floors
 *  (network-caching only when the pref is >0, exactly as
 *  VLC passes it, and no --file-caching at all).
 *  --smb-force-v1 only when the Prefer SMB1 pref is on.
 *  File logging to its own cache/cast-vlc.log is gated
 *  on the verbose-logs pref (D3; PlayerEngineChunk
 *  pattern: --verbose=-1 makes the Android logcat logger
 *  refuse so the file logger is selected, --file-logging
 *  is the switch, --logfile only names the file). It
 *  used to be always-on for EncounteredError diagnosis
 *  (CastLogTail), but the shared instance also serves
 *  SMB browse/DLNA, so the file persisted IPs/paths and
 *  possibly logins past verbose-off and forget-server.
 *  Trade-off accepted: with verbose off there is no
 *  native tail on a cast error; enable verbose to get
 *  one. Per-playback SMB user/pass/domain options
 *  are NOT mirrored: a cast SMB URI carries its saved login
 *  as userinfo, which libVLC reads itself. Pure, tested. */
final class CastVlcOptions {
    private CastVlcOptions() {}

    /** The prefs/paths the options read, as plain values so
     *  this stays pure and testable. */
    static final class Params {
        int networkCachingMs = 1500;
        int deblocking = 1;
        String subSize = "medium";
        boolean subBold;
        String customOptions = "";
        boolean preferSmb1;
        String keystoreFile = "";
        String logFile = "";
        boolean verboseLogs;
        int audiotrackSessionId;
    }

    static ArrayList<String> libOptions(Params p) {
        ArrayList<String> options = new ArrayList<>();
        // No --avcodec-hw, no --aout: see class doc (err9).
        // Order/content mirror VLC libOptions defaults
        // (5.4.9 line-by-line diff, docs §22) except where
        // a NexPlayer pref or the cast log deliberately
        // differs, noted inline.
        options.add("--audio-time-stretch");
        options.add("--avcodec-skiploopfilter");
        options.add(String.valueOf(p.deblocking));
        options.add("--avcodec-skip-frame");
        options.add("0");
        options.add("--avcodec-skip-idct");
        options.add("0");
        options.add("--subsdec-encoding");
        options.add("");
        options.add("--stats");
        // VLC passes network-caching only when its pref > 0
        // (its default pref is 0; NexPlayer's is 1500, a
        // user setting). No caching floors, no file-caching.
        if (p.networkCachingMs > 0)
            options.add("--network-caching=" + p.networkCachingMs);
        options.add("--audio-resampler");
        options.add("soxr");
        // VLC always passes a generated audiotrack session
        // id (shared with external equalizers).
        if (p.audiotrackSessionId != 0)
            options.add("--audiotrack-session-id="
                    + p.audiotrackSessionId);
        options.add("--no-video-title-show");
        int relSize = "small".equals(p.subSize) ? 19
                : "large".equals(p.subSize) ? 13 : 16;
        options.add("--freetype-rel-fontsize=" + relSize);
        if (p.subBold) options.add("--freetype-bold");
        // VLC freetype defaults, always passed there; they
        // govern burned-in subtitles in the sout transcode.
        options.add("--freetype-color=16777215");
        options.add("--freetype-opacity=255");
        options.add("--freetype-background-opacity=0");
        options.add("--freetype-shadow-color=0");
        options.add("--freetype-shadow-opacity=128");
        options.add("--freetype-outline-thickness=4");
        options.add("--freetype-outline-color=0");
        options.add("--freetype-outline-opacity=255");
        if (p.keystoreFile != null && !p.keystoreFile.isEmpty()) {
            options.add("--keystore");
            options.add("file_crypt,none");
            options.add("--keystore-file");
            options.add(p.keystoreFile);
        }
        // VLC passes -vv here (verbose pref default on);
        // cast instead file-logs at log-verbose 2 below,
        // only while NexPlayer's verbose pref is on (D3).
        options.add("--no-sout-chromecast-audio-passthrough");
        options.add("--sout-chromecast-conversion-quality=2");
        options.add("--sout-keep");
        // Custom options after sout-keep, VLC's order (a
        // user line may override an earlier default there).
        if (p.customOptions != null
                && !p.customOptions.trim().isEmpty()) {
            for (String line : p.customOptions.split("\n")) {
                String opt = line.trim();
                // Logging options are host-controlled (D3 gate
                // below): a custom line must not re-enable
                // file logging while verbose is off.
                String low = opt.toLowerCase(java.util.Locale.US);
                if (low.startsWith("--file-logging")
                        || low.startsWith("--no-file-logging")
                        || low.startsWith("--logfile")
                        || low.startsWith("--logmode")
                        || low.startsWith("--log-verbose")
                        || low.startsWith("--verbose")
                        || low.equals("-v") || low.equals("-vv")
                        || low.equals("-vvv")) continue;
                if (!opt.isEmpty() && opt.startsWith("-"))
                    options.add(opt);
            }
        }
        // VLC default is prefer-SMB1 ON; NexPlayer's pref is
        // a deliberate product choice (SMB1 off, measured
        // SMB3 router; toggle is the escape hatch), so cast
        // follows the pref instead of forcing v1 — forcing
        // it would diverge from the browsing engine that
        // already succeeded on the same share.
        if (p.preferSmb1) options.add("--smb-force-v1");
        // VLC always passes preferred-resolution (default
        // -1 = no preference); NexPlayer has no such pref.
        options.add("--preferred-resolution=-1");
        // M9/D3: cast/browse file logging ONLY while verbose
        // is on (separate file, never the local player's
        // vlc.log): PlayerEngineChunk's pattern at
        // log-verbose 2, last so a custom line cannot switch
        // diagnostics on/off or redirect it. The shared
        // instance also serves SMB browse/DLNA, so always-on
        // logging retained credentials indefinitely; with
        // verbose off no file logger is selected at all.
        if (p.verboseLogs
                && p.logFile != null && !p.logFile.isEmpty()) {
            options.add("--verbose=-1");
            options.add("--file-logging");
            options.add("--logmode=text");
            options.add("--log-verbose=2");
            options.add("--logfile=" + p.logFile);
        }
        return options;
    }

    /** VLCOptions.setMediaOptions(hasRenderer=true) copied,
     *  with one deliberate divergence: the :no-*-dr pair is
     *  ALWAYS added (below). HW acceleration from the pref
     *  (VLC AUTOMATIC = no call, FULL/DECODING =
     *  setHWDecoderEnabled(true,true) in the engine,
     *  DISABLED = (false,false)), passthrough=true at media
     *  level (VLC media pref default), conversion quality 2,
     *  :start-time always (PlaybackController adds it
     *  unconditionally, even 0). :meta-title is the one
     *  NexPlayer addition (bindings have no setMeta; without
     *  a title the receiver showed the raw MRL). */
    static List<String> mediaOptions(long startPositionMs,
                                     String title) {
        return mediaOptions(startPositionMs, title, "auto");
    }

    static List<String> mediaOptions(long startPositionMs,
                                     String title,
                                     String hwMode) {
        List<String> options = new ArrayList<>();
        options.add(":sout-chromecast-audio-passthrough=true");
        options.add(":sout-chromecast-conversion-quality=2");
        String metaTitle = metaTitleOption(title);
        if (!metaTitle.isEmpty()) options.add(metaTitle);
        // Always, every hwMode (7.5.3): direct-render frames
        // cannot feed the sout transcode scaler and the cast
        // player has no surface for an opaque vout. Default
        // HW=full without this pair demuxed, failed vout
        // creation repeatedly, produced no first block, and
        // libVLC never sent LAUNCH (receiver stayed on
        // Backdrop, buffering forever — 7.5.2 log). VLC adds
        // the pair only in DECODING mode because its player
        // can fall back to a surface; cast cannot. hwMode
        // still governs the engine's setHWDecoderEnabled.
        options.add(":no-mediacodec-dr");
        options.add(":no-omxil-dr");
        options.add(":start-time="
                + Math.max(0, startPositionMs) / 1000L);
        return options;
    }

    /** ":meta-title=..." for a display title, or "" when the
     *  title carries nothing usable. Control characters
     *  become spaces (an option value must stay one line);
     *  the value is capped (CastUtil.cleanTitle) so a
     *  pathological name cannot bloat the media options. */
    static String metaTitleOption(String title) {
        String clean = CastUtil.cleanTitle(title);
        return clean.isEmpty() ? "" : ":meta-title=" + clean;
    }

    /** SMB login media options, or empty when any value
     *  carries a control character (L13: a newline in a
     *  credential must never reach an option string, where
     *  it could smuggle a second option) or exceeds a sane
     *  length. All-or-nothing: a partial login is worse
     *  than none — libVLC then fails/prompts honestly.
     *  Values are never logged. Pure, tested. */
    static List<String> smbCredentialOptions(String user,
            String pass, String domain) {
        List<String> options = new ArrayList<>();
        String u = user == null ? "" : user;
        String pw = pass == null ? "" : pass;
        String d = domain == null ? "" : domain;
        if (u.isEmpty() || u.length() > 256
                || pw.length() > 1024 || d.length() > 256
                || CastUtil.hasControl(u)
                || CastUtil.hasControl(pw)
                || CastUtil.hasControl(d))
            return options;
        options.add(":smb-user=" + u);
        options.add(":smb-pwd=" + pw);
        if (!d.isEmpty()) options.add(":smb-domain=" + d);
        return options;
    }
}
