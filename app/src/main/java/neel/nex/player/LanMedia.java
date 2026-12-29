package neel.nex.player;

import android.content.Context;
import android.net.Uri;
import android.net.wifi.WifiManager;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import org.videolan.libvlc.LibVLC;
import org.videolan.libvlc.Media;
import org.videolan.libvlc.MediaDiscoverer;
import org.videolan.libvlc.MediaList;
import org.videolan.libvlc.interfaces.IMedia;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import neel.nex.player.modules.host.ModuleHost;

/** 5.3: LAN media for modules ("lan-media"): UPnP / DLNA discovery and
 *  folder listing through libVLC (its "upnp" discoverer and network
 *  parse). Everything goes over libVLC's native sockets, so the
 *  release build's cleartext-HTTP block is untouched and no Java code
 *  talks HTTP. One discoverer for the whole app, running only while at
 *  least one module handle is open. */
final class LanMedia {
    static final String PERMISSION = "lan-media";
    static final long LIST_TIMEOUT_MS = 15_000;
    /** Generous caps: a hostile/broken server streaming entries
     *  forever must not grow the list (and the UI) without bound.
     *  Far above any real folder/server count. */
    static final int MAX_LIST_ENTRIES = 5_000;
    static final int MAX_DISCOVERED_SERVERS = 512;
    static final String ERROR_REACH = "Can't reach this server";
    static final String ERROR_PERMISSION = "Not allowed";
    private static final long PARSED_GRACE_MS = 500;
    private static final String TAG = "NexModules";
    // Hoisted: kindOf/listable run per discovered entry.
    private static final java.util.regex.Pattern EXT_CHARS =
            java.util.regex.Pattern.compile("[a-z0-9]+");
    private static final java.util.regex.Pattern OCTET =
            java.util.regex.Pattern.compile("\\d{1,3}");
    private static final String[] IMAGE_EXT = {
            "jpg", "jpeg", "png", "gif", "bmp", "webp", "heic", "heif", "tif", "tiff"};

    private LanMedia() {}

    // ---- pure rules (JVM-tested) ----

    /** Kind of a UPnP entry (spike rule): a directory is a folder; else
     *  the title's extension, then the URI path's, decides (images are
     *  "other"); with none, an Artist or Album meta means audio, and
     *  anything else is treated as video (the player plays audio-only
     *  streams too). */
    static String kindOf(boolean isDirectory, String title, String uri, String artist, String album) {
        if (isDirectory) return "folder";
        String k = kindByExt(ext(title));
        if (k == null) k = kindByExt(ext(path(uri)));
        if (k != null) return k;
        if (!empty(artist) || !empty(album)) return "audio";
        return "video";
    }

    private static String kindByExt(String e) {
        if (e == null) return null;
        // H2: playlist/manifest types are never playable rows.
        if (NetworkGuard.isPlaylistName("x." + e)) return "other";
        for (String v : MediaItem.VIDEO_EXT) if (v.equals(e)) return "video";
        for (String a : MediaItem.AUDIO_EXT) if (a.equals(e)) return "audio";
        for (String i : IMAGE_EXT) if (i.equals(e)) return "other";
        return null;
    }

    private static String ext(String s) {
        if (s == null) return null;
        int slash = s.lastIndexOf('/');
        String last = slash >= 0 ? s.substring(slash + 1) : s;
        int dot = last.lastIndexOf('.');
        if (dot < 0 || dot == last.length() - 1) return null;
        String e = last.substring(dot + 1).toLowerCase(Locale.ROOT);
        return e.length() <= 5 && EXT_CHARS.matcher(e).matches() ? e : null;
    }

    /** The URI without scheme, authority, query or fragment. */
    private static String path(String uri) {
        if (uri == null) return null;
        int cut = uri.length();
        int q = uri.indexOf('?'); if (q >= 0) cut = Math.min(cut, q);
        int h = uri.indexOf('#'); if (h >= 0) cut = Math.min(cut, h);
        String s = uri.substring(0, cut);
        int scheme = s.indexOf("://");
        if (scheme < 0) return s;
        int slash = s.indexOf('/', scheme + 3);
        return slash < 0 ? "" : s.substring(slash);
    }

    /** Stable server id: the UDN libVLC reports (Meta Description, slot 6); else the
     *  "uuid:…" inside the server's MRL; else the MRL itself. */
    static String serverId(String trackIdMeta, String uri) {
        // L16: a UDN is server-claimed; cap/sanitise it before
        // it is persisted as a remembered-server identity.
        if (!empty(trackIdMeta)) {
            String id = NetworkGuard.capDisplay(trackIdMeta.trim(), 128);
            if (!id.isEmpty()) return id;
        }
        if (uri != null) {
            int u = uri.indexOf("uuid:");
            if (u >= 0) {
                int end = u + 5;
                while (end < uri.length()) {
                    char c = uri.charAt(end);
                    if (!(Character.isLetterOrDigit(c) || c == '-')) break;
                    end++;
                }
                if (end > u + 5) return uri.substring(u, end);
            }
        }
        return uri == null ? "" : NetworkGuard.capDisplay(uri, 512);
    }

    /** The server's name as it gives it, without Windows' trailing ':'. */
    static String serverName(String title) {
        String t = title == null ? "" : title.trim();
        while (t.endsWith(":")) t = t.substring(0, t.length() - 1).trim();
        t = NetworkGuard.capDisplay(t, 128);
        return t.isEmpty() ? "Media server" : t;
    }

    /** upnp:// or http:// with a literal private / link-local address
     *  (10/8, 172.16/12, 192.168/16, 169.254/16, fe80::/10, fc00::/7);
     *  no login, no host names. */
    static boolean listable(String uri) {
        if (uri == null || uri.length() > 4096) return false;
        // L15: no controls/spaces/backslashes anywhere — a
        // parser differential must not let libVLC read a
        // different authority than the one validated here.
        for (int i = 0; i < uri.length(); i++) {
            char c = uri.charAt(i);
            if (c <= 0x20 || c == 0x7f || c == '\\') return false;
        }
        String rest;
        if (uri.startsWith("upnp://")) rest = uri.substring(7);
        else if (uri.startsWith("http://")) rest = uri.substring(7);
        else return false;
        int end = rest.length();
        for (char sep : new char[] {'/', '?', '#'}) {
            int i = rest.indexOf(sep);
            if (i >= 0 && i < end) end = i;
        }
        String auth = rest.substring(0, end);
        if (auth.isEmpty() || auth.indexOf('@') >= 0) return false;
        if (auth.startsWith("[")) {
            int close = auth.indexOf(']');
            if (close < 0) return false;
            String tail = auth.substring(close + 1);
            if (!tail.isEmpty()
                    && !(tail.startsWith(":") && validPort(tail.substring(1))))
                return false;
            return NetworkGuard.isPrivateIpv6(auth.substring(1, close));
        }
        int colon = auth.indexOf(':');
        String host = colon >= 0 ? auth.substring(0, colon) : auth;
        if (colon >= 0 && !validPort(auth.substring(colon + 1)))
            return false;
        return isPrivateV4(host);
    }

    /** Port grammar: digits only, 1-65535, no leading-zero
     *  ambiguity beyond a single zero (rejected: port 0). */
    static boolean validPort(String port) {
        if (port == null || port.isEmpty() || port.length() > 5)
            return false;
        for (int i = 0; i < port.length(); i++)
            if (!Character.isDigit(port.charAt(i))) return false;
        if (port.length() > 1 && port.charAt(0) == '0') return false;
        int v = Integer.parseInt(port);
        return v >= 1 && v <= 65535;
    }

    /** THE shared private-IPv4 check (DLNA listable + SMB host
     *  resolver): a literal dotted quad in 10/8, 172.16/12,
     *  192.168/16 or 169.254/16. An octet with a leading zero
     *  ("010.0.0.1") is REJECTED, never decimal-parsed: some
     *  resolvers read it as octal (010 = 8), so a host that
     *  looks private here could reach a public address there. */
    static boolean isPrivateV4(String host) {
        if (host == null) return false;
        String[] p = host.split("\\.", -1);
        if (p.length != 4) return false;
        int[] o = new int[4];
        for (int i = 0; i < 4; i++) {
            if (!OCTET.matcher(p[i]).matches()) return false;
            if (p[i].length() > 1 && p[i].charAt(0) == '0') return false;
            o[i] = Integer.parseInt(p[i]);
            if (o[i] > 255) return false;
        }
        return o[0] == 10
                || (o[0] == 172 && o[1] >= 16 && o[1] <= 31)
                || (o[0] == 192 && o[1] == 168)
                || (o[0] == 169 && o[1] == 254);
    }

    /** True for a dotted-quad lookalike carrying a leading-zero
     *  octet — the spelling isPrivateV4 refuses and a typed host
     *  must be told about instead of silently reinterpreted. */
    static boolean hasLeadingZeroOctet(String host) {
        if (host == null) return false;
        String[] p = host.trim().split("\\.", -1);
        if (p.length != 4) return false;
        boolean leading = false;
        for (String octet : p) {
            if (!OCTET.matcher(octet).matches()) return false;
            if (octet.length() > 1 && octet.charAt(0) == '0') leading = true;
        }
        return leading;
    }

    /** A sub-entry a server may list into the browser/player: the
     *  same private-IP validation as a server root (TV DlnaClient),
     *  and never an .apk — by URI path or by title, since the phone
     *  keys its install prompt off the row name. A malicious LAN
     *  server must not list public http/smb/file or .apk entries
     *  into playback/install flows. */
    static boolean entryAllowed(String title, String uri) {
        if (!listable(uri)) return false;
        if (NetworkGuard.hasDotSegment(uri)) return false;
        // H2: playlist/manifest entries (by URI or title) can
        // name arbitrary hosts/schemes when followed natively.
        if (NetworkGuard.isPlaylistName(uri)
                || NetworkGuard.isPlaylistName(title)) return false;
        // L15: .apk by decoded path/title, incl. %-encoded,
        // ';'-parameter and NUL evasions.
        if (NetworkGuard.looksLikeApk(path(uri))
                || NetworkGuard.looksLikeApk(title)) return false;
        return true;
    }

    private static boolean empty(String s) { return s == null || s.trim().isEmpty(); }

    // ---- runtime (libVLC, Android) ----

    private static LibVLC lib;
    /** 5.4.13 cast-load exclusivity (CastLibVlcGate), as
     *  in VlcSmbStateChunk: no DLNA LibVLC creation while
     *  a cast load starts. */
    private static volatile boolean castExclusive;
    private static int listsInFlight;
    private static MediaDiscoverer discoverer;
    private static MediaList servers;
    /** Held while the UPnP discoverer runs: SSDP answers are
     *  multicast, and many Wi-Fi chips filter multicast to
     *  the app without this lock (Cast discovery already
     *  holds one; DLNA discovery did not). */
    private static WifiManager.MulticastLock multicastLock;
    private static final Map<Handle, Owner> HANDLES = new LinkedHashMap<>();

    private static final class Owner {
        final String moduleId;
        final ModuleHost.LanDiscoveryListener listener;
        Owner(String moduleId, ModuleHost.LanDiscoveryListener listener) {
            this.moduleId = moduleId; this.listener = listener;
        }
    }

    private static final class Handle implements ModuleHost.LanDiscovery {
        @Override public void stop() { release(this); }
    }

    private static synchronized LibVLC lib(Context c) {
        if (castExclusive) return null;
        if (c != null) lib = SharedLibVlc.get(c);
        return lib;
    }

    /** Release the static DLNA instance for Cast
     *  (CastLibVlcGate), only when nothing owns it: an
     *  active discovery handle or an in-flight folder list
     *  keeps it (releasing under them could crash DLNA;
     *  that overlap is the documented residual). The next
     *  DLNA use recreates it. Off-main-thread safe. */
        static synchronized void releaseLibForCast(boolean exclusive) {
        // 5.4.14: shared instance never released for cast.
    }

    static void clearCastExclusive() {
        castExclusive = false;
    }

    /** Starts (or joins) the shared discovery; the listener first hears
     *  every server already found. Main thread. */
    static synchronized ModuleHost.LanDiscovery startDiscovery(Context c, String moduleId,
                                                             ModuleHost.LanDiscoveryListener l) {
        Handle h = new Handle();
        if (l == null || lib(c) == null) return h;
        HANDLES.put(h, new Owner(moduleId, l));
        boolean createdHere = false;
        try {
            if (discoverer == null) {
                createdHere = true;
                acquireMulticastLock(c);
                discoverer = new MediaDiscoverer(lib, "upnp");
                servers = discoverer.getMediaList();
                servers.setEventListener(LanMedia::onServerEvent, null); // main-thread handler
                if (!discoverer.start()) {
                    // A dead discoverer must not stay registered:
                    // drop it (and the lock) so the next join
                    // retries instead of finding nothing forever.
                    stopDiscoverer();
                }
            } else if (servers != null) {
                int replay = Math.min(servers.getCount(), MAX_DISCOVERED_SERVERS);
                for (int i = 0; i < replay; i++) {
                    // getMediaAt hands over a retained native media;
                    // release it once read or every re-join of the
                    // running discovery leaks one per known server.
                    org.videolan.libvlc.interfaces.IMedia m =
                            servers.getMediaAt(i);
                    try {
                        ModuleHost.LanServer s = toServer(m);
                        if (s != null) safeFound(l, s);
                    } finally {
                        if (m != null) m.release();
                    }
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "lan discovery failed", t);
            // A half-created discoverer (and its lock) must not
            // stay registered; an existing one serving other
            // owners is left alone.
            if (createdHere) stopDiscoverer();
        }
        return h;
    }

    private static void onServerEvent(MediaList.Event ev) {
        if (ev == null || ev.media == null) return;
        List<Owner> owners;
        synchronized (LanMedia.class) { owners = new ArrayList<>(HANDLES.values()); }
        if (ev.type == MediaList.Event.ItemAdded) {
            ModuleHost.LanServer s = toServer(ev.media);
            if (s != null) for (Owner o : owners) safeFound(o.listener, s);
        } else if (ev.type == MediaList.Event.ItemDeleted) {
            ModuleHost.LanServer s = toServer(ev.media);
            if (s != null) for (Owner o : owners) {
                try { o.listener.onServerLost(s.id); }
                catch (Throwable t) { Log.w(TAG, o.moduleId + ": onServerLost failed", t); }
            }
        }
    }

    private static void safeFound(ModuleHost.LanDiscoveryListener l, ModuleHost.LanServer s) {
        try { l.onServerFound(s); } catch (Throwable t) { Log.w(TAG, "onServerFound failed", t); }
    }

    private static ModuleHost.LanServer toServer(IMedia m) {
        try {
            Uri u = m.getUri();
            if (u == null) return null;
            String uri = u.toString();
            if (!listable(uri)) return null;
            return new ModuleHost.LanServer(serverId(m.getMeta(IMedia.Meta.Description), uri),
                    serverName(m.getMeta(IMedia.Meta.Title)), uri);
        } catch (Throwable t) {
            return null;
        }
    }

    private static final ModuleHost.LanDiscoveryListener NO_LISTENER =
            new ModuleHost.LanDiscoveryListener() {
                @Override public void onServerFound(ModuleHost.LanServer s) {}
                @Override public void onServerLost(String id) {}
            };

    /** A host-owned handle on the shared discoverer (main thread). */
    private static Handle holdDiscovery(Context c) {
        return (Handle) startDiscovery(c, "host:lan-list", NO_LISTENER);
    }

    private static synchronized void release(Handle h) {
        HANDLES.remove(h);
        if (HANDLES.isEmpty()) stopDiscoverer();
    }

    /** The module was removed: drop its handles. */
    static synchronized void stopAll(String moduleId) {
        Iterator<Map.Entry<Handle, Owner>> it = HANDLES.entrySet().iterator();
        while (it.hasNext()) if (it.next().getValue().moduleId.equals(moduleId)) it.remove();
        if (HANDLES.isEmpty()) stopDiscoverer();
    }

    private static void stopDiscoverer() {
        try {
            if (servers != null) { servers.setEventListener(null, null); servers.release(); }
            if (discoverer != null) {
                discoverer.stop();
                discoverer.release();
            }
        } catch (Throwable t) {
            Log.w(TAG, "lan discovery stop failed", t);
        }
        servers = null;
        discoverer = null;
        releaseMulticastLock();
    }

    private static void acquireMulticastLock(Context c) {
        try {
            if (multicastLock == null) {
                WifiManager wifi = (WifiManager) c.getApplicationContext()
                        .getSystemService(Context.WIFI_SERVICE);
                if (wifi == null) return;
                multicastLock = wifi.createMulticastLock("nexplayer-dlna");
                multicastLock.setReferenceCounted(false);
            }
            if (!multicastLock.isHeld()) multicastLock.acquire();
        } catch (Throwable ignored) {
            // Discovery may still work; never block on the lock.
        }
    }

    private static void releaseMulticastLock() {
        try {
            if (multicastLock != null && multicastLock.isHeld())
                multicastLock.release();
        } catch (Throwable ignored) {}
    }

    /** Lists a UPnP folder off the main thread; the callback runs on the
     *  main thread. Callers check {@link #listable} first. */
    static void list(final Context c, final String uri, final ModuleHost.LanListCallback cb) {
        synchronized (LanMedia.class) { listsInFlight++; }
        final Handler main = new Handler(Looper.getMainLooper());
        // 5.3 phone test: a listing that had to start UPnP from scratch
        // failed ("No response from browse() action"); opening a server
        // leaves Network, which stops the search. Keep the shared
        // discoverer (and libupnp) up until this listing answers.
        final Handle hold = holdDiscovery(c);
        Thread t = new Thread(() -> {
            List<ModuleHost.LanEntry> out = listBlocking(c, uri);
            main.post(() -> {
                synchronized (LanMedia.class) {
                    listsInFlight--;
                }
                release(hold);
                try {
                    if (out == null) cb.onList(null, ERROR_REACH);
                    else cb.onList(out, null);
                } catch (Throwable e) {
                    Log.w(TAG, "lan list callback failed", e);
                }
            });
        }, "lan-list");
        t.setDaemon(true);
        t.start();
    }

    /** Null when the folder could not be listed in time. */
    private static List<ModuleHost.LanEntry> listBlocking(Context c, String uri) {
        LibVLC l = lib(c);
        if (l == null) return null;
        final List<ModuleHost.LanEntry> out = Collections.synchronizedList(new ArrayList<>());
        final CountDownLatch done = new CountDownLatch(1);
        final AtomicBoolean parsed = new AtomicBoolean(false);
        final Handler main = new Handler(Looper.getMainLooper());
        Media media = null;
        MediaList subs = null;
        try {
            media = new Media(l, Uri.parse(uri));
            subs = media.subItems();
            subs.setEventListener(ev -> {
                if (ev == null) return;
                if (ev.type == MediaList.Event.ItemAdded && ev.media != null) {
                    if (out.size() >= MAX_LIST_ENTRIES) return; // cap: see MAX_LIST_ENTRIES
                    ModuleHost.LanEntry e = toEntry(ev.media);
                    if (e != null) out.add(e);
                } else if (ev.type == MediaList.Event.EndReached) {
                    done.countDown();
                }
            }, null);
            media.setEventListener(ev -> {
                if (ev != null && ev.type == IMedia.Event.ParsedChanged) {
                    parsed.set(true);
                    main.postDelayed(done::countDown, PARSED_GRACE_MS);
                }
            });
            // Native deadline = the caller's own LIST_TIMEOUT_MS
            // (was 0: preparsing continued past our timeout and
            // media.release(), holding the UPnP session).
            if (!media.parseAsync(IMedia.Parse.ParseNetwork, (int) LIST_TIMEOUT_MS)) return null;
            boolean finished = done.await(LIST_TIMEOUT_MS, TimeUnit.MILLISECONDS);
            // Watchdog expiry is a partial listing. The module
            // callback has no truncated channel (exactly one of
            // entries/error), so a partial folder must read as
            // an error the user can retry — never as a complete
            // folder they may act on.
            if (!finished) return null;
            synchronized (out) {
                return new ArrayList<>(out);
            }
        } catch (Throwable e) {
            Log.w(TAG, "lan list failed", e);
            return null;
        } finally {
            try { if (subs != null) subs.setEventListener(null, null); } catch (Throwable ignored) {}
            try { if (media != null) media.setEventListener(null); } catch (Throwable ignored) {}
            try { if (subs != null) subs.release(); } catch (Throwable ignored) {}
            try { if (media != null) media.release(); } catch (Throwable ignored) {}
        }
    }

    private static ModuleHost.LanEntry toEntry(IMedia m) {
        try {
            Uri u = m.getUri();
            if (u == null) return null;
            String uri = u.toString();
            boolean dir = m.getType() == IMedia.Type.Directory;
            String title = m.getMeta(IMedia.Meta.Title);
            if (empty(title)) title = Uri.decode(u.getLastPathSegment() == null ? uri : u.getLastPathSegment());
            if (!entryAllowed(title, uri)) return null;
            String kind = kindOf(dir, title, uri, m.getMeta(IMedia.Meta.Artist), m.getMeta(IMedia.Meta.Album));
            return new ModuleHost.LanEntry(
                    NetworkGuard.capDisplay(title.trim(), 512), uri, kind, 0, 0);
        } catch (Throwable t) {
            return null;
        }
    }
}
