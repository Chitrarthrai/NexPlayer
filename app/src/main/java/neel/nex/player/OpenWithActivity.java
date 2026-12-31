package neel.nex.player;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.widget.Toast;

import java.util.Locale;

/** H2: the ONLY exported player entry point. Other apps hand
 *  NexPlayer a video/audio file here via ACTION_VIEW with a
 *  content:// or file:// URI. This trampoline validates the
 *  scheme, routes by MIME type / extension, and forwards ONLY
 *  the data URI + type + read grant to the (non-exported)
 *  PlayerActivity / AudioPlayerActivity. Internal extras
 *  (smb_user, smb_pass, subtitles, queue, folder…) supplied by
 *  another app are stripped — never forwarded. */
public class OpenWithActivity extends Activity {

    private static final String[] AUDIO_EXT = {
            "mp3", "flac", "wav", "ogg", "oga", "m4a", "aac", "opus",
            "wma", "amr", "mid", "midi", "aif", "aiff", "ape", "mpc"};
    private static final String[] VIDEO_EXT = {
            "mp4", "mkv", "avi", "mov", "wmv", "flv", "webm", "m4v",
            "3gp", "3gpp", "ts", "m2ts", "mts", "vob", "mpg", "mpeg",
            "ogv", "f4v", "rm", "rmvb", "asf", "divx"};

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        route(getIntent());
        finish();
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        route(intent);
        finish();
    }

    private void route(Intent in) {
        // F Remote Mode has no media playback: refuse the
        // hand-off honestly instead of opening a hidden player.
        if (RemoteMode.isRemote(this)) {
            Toast.makeText(this, R.string.remote_mode_blocked,
                    Toast.LENGTH_LONG).show();
            return;
        }
        if (ProfileLock.on()) {
            Toast.makeText(this, R.string.profile_blocked, Toast.LENGTH_SHORT).show();
            return;
        }
        try {
            if (in == null || !Intent.ACTION_VIEW.equals(in.getAction())
                    || in.getData() == null) {
                refuse();
                return;
            }
            Uri data = in.getData();
            String scheme = data.getScheme();
            boolean stream = StreamApiChunk.isStreamScheme(scheme);
            if (!stream && !"content".equals(scheme)
                    && !"file".equals(scheme)) {
                refuse();
                return;
            }
            Boolean audio = isAudio(in, data);
            if (audio == null) {
                // AX: a stream link with no usable type/extension
                // (Lampa/TorrServer) is video, as in Next Player.
                if (stream) audio = Boolean.FALSE;
                else { refuse(); return; }
            }
            Intent out = new Intent(this, audio
                    ? AudioPlayerActivity.class : PlayerActivity.class);
            out.setAction(Intent.ACTION_VIEW);
            out.setDataAndType(data, in.getType());
            out.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            if ((in.getFlags()
                    & Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION) != 0) {
                out.addFlags(Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
            }
            // AX: only the sanitised Next Player/MX stream API
            // extras cross (title/position/headers/playlist/subs);
            // every internal extra is still stripped.
            String apiTitle = StreamApiChunk.title(in);
            if (apiTitle != null) out.putExtra(PlayerActivity.EXTRA_TITLE, apiTitle);
            long pos = StreamApiChunk.positionMs(
                    in.getExtras() == null ? null : in.getExtras().get("position"));
            if (pos >= 0) out.putExtra(StreamApiChunk.EXTRA_POSITION, pos);
            java.util.Map<String, String> hdrs = StreamApiChunk.headers(
                    in.getExtras() == null ? null : in.getExtras().get("headers"));
            if (!hdrs.isEmpty()) {
                out.putExtra(StreamApiChunk.EXTRA_HEADERS,
                        StreamApiChunk.flatten(hdrs));
            }
            java.util.ArrayList<String> playlist =
                    StreamApiChunk.playlist(in, data.toString());
            if (playlist.size() > 1) {
                out.putStringArrayListExtra(StreamApiChunk.EXTRA_PLAYLIST, playlist);
                out.putStringArrayListExtra(StreamApiChunk.EXTRA_PLAYLIST_NAMES,
                        StreamApiChunk.playlistNames(in, playlist.size()));
            }
            java.util.ArrayList<String> subs = StreamApiChunk.subs(in);
            if (!subs.isEmpty()) {
                out.putStringArrayListExtra(PlayerActivity.EXTRA_SUBTITLES, subs);
            }
            startActivity(out);
            // Video only: jump-cut, no trampoline exit
            // animation over the rotating player window.
            if (!audio) overridePendingTransition(0, 0);
        } catch (Exception e) {
            NexLog.survived("open-with trampoline", e);
            refuse();
        }
    }

    /** TRUE audio, FALSE video, null = cannot tell / not media. */
    private Boolean isAudio(Intent in, Uri data) {
        String type = in.getType();
        if (type == null || type.isEmpty() || "*/*".equals(type)) {
            try { type = getContentResolver().getType(data); }
            catch (Exception ignored) {}
        }
        if (type != null) {
            String t = type.toLowerCase(Locale.US);
            if (t.startsWith("audio/")) return Boolean.TRUE;
            if (t.startsWith("video/")
                    || "application/x-matroska".equals(t)
                    || "application/ogg".equals(t)
                    || t.contains("mpegurl")) return Boolean.FALSE;
        }
        String path = data.getPath();
        String name = path == null ? "" : path.toLowerCase(Locale.US);
        // content:// URIs often end in a document id; the display
        // name segment is the best extension source available.
        String seg = data.getLastPathSegment();
        if (seg != null) name = seg.toLowerCase(Locale.US);
        for (String e : AUDIO_EXT) if (name.endsWith("." + e)) return Boolean.TRUE;
        for (String e : VIDEO_EXT) if (name.endsWith("." + e)) return Boolean.FALSE;
        // A declared media MIME with no usable extension already
        // returned above; anything else is not ours to open.
        return null;
    }

    private void refuse() {
        try {
            Toast.makeText(this, R.string.open_with_unsupported,
                    Toast.LENGTH_SHORT).show();
        } catch (Exception ignored) {}
    }
}
