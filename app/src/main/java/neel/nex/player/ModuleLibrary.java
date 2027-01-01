package neel.nex.player;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import neel.nex.player.modules.host.NxPackage;

/** Official module library (8.0.6 BH/BI): the Browse catalog is
 *  synced from the latest NexPlayerModules GitHub release, so a
 *  new or updated module appears with no app update. The release
 *  assets are authoritative for file, version, size and download
 *  URL; the repo README supplies the human name, description and
 *  minimum host version. A module in the release but not yet in
 *  the README still lists (name derived from its file name).
 *
 *  Trust: sync only reads a catalog. Installing still goes
 *  through ModuleLoader.inspect + the consent dialog, so the
 *  signed package and its fingerprint decide trust, never the
 *  catalog text. Download URLs are pinned to the official repo's
 *  release-download path and the byte cap is NxPackage's. */
final class ModuleLibrary {
    static final String RELEASE_API =
            "https://api.github.com/repos/OverhaulxNeel/"
                    + "NexPlayerModules/releases/latest";
    static final String README_URL =
            "https://raw.githubusercontent.com/OverhaulxNeel/"
                    + "NexPlayerModules/main/README.md";
    static final String DOWNLOAD_PREFIX =
            "https://github.com/OverhaulxNeel/NexPlayerModules/"
                    + "releases/download/";
    /** BJ fallback: GitHub's latest-release asset redirect.
     *  Lets the catalog sync from the raw README alone when
     *  api.github.com is rate-limited/unreachable (the
     *  8.0.6 blank Library) — no API, no tag needed. */
    static final String DOWNLOAD_LATEST_PREFIX =
            "https://github.com/OverhaulxNeel/NexPlayerModules/"
                    + "releases/latest/download/";
    /** Auto-sync entering Browse when the catalog is older than
     *  this; the refresh button always forces. Short enough that
     *  a new module shows the same day without a tap, long enough
     *  not to burn GitHub's unauthenticated rate limit flipping
     *  tabs. */
    static final long SYNC_TTL_MS = 15L * 60 * 1000;
    private static final int MAX_CATALOG_BYTES = 2 * 1024 * 1024;
    private static final Pattern FILE_NAME = Pattern.compile(
            "^(.+)-([0-9]+(?:\\.[0-9]+)*)\\.nx$");
    private static final Pattern README_HEAD = Pattern.compile(
            "^###\\s+(.+?)\\s+([0-9]+(?:\\.[0-9]+)*)\\s+—\\s+`([^`]+\\.nx)`\\s*$");
    private static final Pattern NEEDS = Pattern.compile(
            "needs NexPlayer\\s+([0-9]+(?:\\.[0-9]+)*)",
            Pattern.CASE_INSENSITIVE);

    /** One catalog row. Text fields are display-only, sanitised
     *  at parse time; version/size/url come from the release. */
    static final class Entry {
        String slug = "", name = "", version = "", fileName = "";
        String url = "", description = "", needs = "";
        long size = 0;
    }

    static final class Catalog {
        final List<Entry> entries = new ArrayList<>();
        long syncedAt = 0;
        String tag = "";
    }

    private ModuleLibrary() {}

    /** Last catalog this process synced or loaded, so a screen
     *  recreated by rotation mid-sync picks the result up instead
     *  of sitting on a spinner (the sync thread belongs to the
     *  destroyed instance). */
    private static volatile Catalog lastCatalog;

    static Catalog lastCatalog() { return lastCatalog; }

    // ------------------------------------------------ parsing

    /** Merge release JSON + README into a catalog, name-sorted. */
    static Catalog parse(String releaseJson, String readme)
            throws Exception {
        JSONObject root = new JSONObject(releaseJson);
        Catalog catalog = new Catalog();
        catalog.tag = root.optString("tag_name", "");
        Map<String, Entry> info = parseReadme(readme);
        JSONArray assets = root.optJSONArray("assets");
        if (assets == null) return catalog;
        java.util.Set<String> seen = new java.util.HashSet<>();
        for (int i = 0; i < assets.length()
                && catalog.entries.size() < 64; i++) {
            JSONObject a = assets.optJSONObject(i);
            if (a == null) continue;
            String file = a.optString("name", "");
            Matcher m = FILE_NAME.matcher(file);
            if (!m.matches() || !seen.add(file)) continue;
            String url = a.optString("browser_download_url", "");
            if (!isOfficialDownload(url)) continue;
            long size = a.optLong("size", 0);
            if (size <= 0 || size > NxPackage.MAX_BYTES) continue;
            Entry e = new Entry();
            e.slug = m.group(1);
            e.version = m.group(2);
            e.fileName = file;
            e.url = url;
            e.size = size;
            Entry doc = info.get(file);
            if (doc != null) {
                e.name = doc.name;
                e.description = doc.description;
                e.needs = doc.needs;
            }
            if (e.name.isEmpty()) e.name = prettify(e.slug);
            catalog.entries.add(e);
        }
        Collections.sort(catalog.entries, (x, y) ->
                x.name.compareToIgnoreCase(y.name));
        return catalog;
    }

    /** README sections keyed by .nx file name. */
    static Map<String, Entry> parseReadme(String readme) {
        Map<String, Entry> out = new HashMap<>();
        if (readme == null) return out;
        Entry current = null;
        StringBuilder body = new StringBuilder();
        for (String line : readme.split("\n")) {
            Matcher head = README_HEAD.matcher(line.trim());
            if (head.matches()) {
                finish(out, current, body);
                current = new Entry();
                current.name = clean(head.group(1), 64);
                current.version = head.group(2);
                current.fileName = head.group(3);
                body.setLength(0);
            } else if (line.startsWith("## ")) {
                finish(out, current, body);
                current = null;
                body.setLength(0);
            } else if (current != null) {
                body.append(line).append(' ');
            }
        }
        finish(out, current, body);
        return out;
    }

    private static void finish(Map<String, Entry> out, Entry e,
            StringBuilder body) {
        if (e == null || e.fileName.isEmpty()) return;
        String text = body.toString().replace("**", "")
                .replace("`", "")
                .replaceAll("\\[([^\\]]+)\\]\\([^)]*\\)", "$1")
                .replaceAll("\\s+", " ").trim();
        Matcher needs = NEEDS.matcher(text);
        if (needs.find()) e.needs = needs.group(1);
        e.description = clean(text, 600);
        out.put(e.fileName, e);
    }

    private static String clean(String v, int max) {
        return NxPackage.sanitizeForDisplay(
                v == null ? "" : v.trim(), max);
    }

    static String prettify(String slug) {
        StringBuilder sb = new StringBuilder();
        for (String part : slug.split("-")) {
            if (part.isEmpty()) continue;
            if (sb.length() > 0) sb.append(' ');
            sb.append(Character.toUpperCase(part.charAt(0)));
            if (part.length() > 1) sb.append(part.substring(1));
        }
        return clean(sb.toString(), 64);
    }

    /** Pin: https, host exactly github.com, no userinfo, default
     *  port, decoded path under this repo's release downloads
     *  and ending .nx (same rule as the Updates module, B-10).
     *  A plain prefix test lets %2e%2e / userinfo tricks through. */
    static boolean isOfficialDownload(String url) {
        if (url == null) return false;
        try {
            URL u = new URL(url);
            if (!"https".equalsIgnoreCase(u.getProtocol())) return false;
            if (!"github.com".equalsIgnoreCase(u.getHost())) return false;
            if (u.getUserInfo() != null) return false;
            int port = u.getPort();
            if (port != -1 && port != 443) return false;
            String path = java.net.URLDecoder.decode(
                    u.getPath(), "UTF-8");
            return (path.startsWith("/OverhaulxNeel/NexPlayerModules"
                    + "/releases/download/")
                    || path.startsWith("/OverhaulxNeel/"
                    + "NexPlayerModules/releases/latest/download/"))
                    && path.endsWith(".nx") && !path.contains("..");
        } catch (Exception e) {
            return false;
        }
    }

    // ------------------------------------------------ matching

    /** Catalog slug -> installed manifest id suffix, for the
     *  modules whose file name differs from their id. Unknown
     *  future modules match by slug == id suffix, then by name,
     *  so they need no app update to show Installed/Update. */
    private static final Map<String, String> SLUG_ID =
            new HashMap<>();
    static {
        SLUG_ID.put("nexplayer-theme", "playertheme");
        SLUG_ID.put("player-controls", "playercontrols");
        SLUG_ID.put("ab-repeat", "abrepeat");
        SLUG_ID.put("media-info", "mediainfo");
        SLUG_ID.put("skip-intro", "skipintro");
        SLUG_ID.put("watch-stats", "watchstats");
    }

    static ModuleLoader.Loaded installedFor(Entry e,
            List<ModuleLoader.Loaded> installed) {
        String suffix = SLUG_ID.containsKey(e.slug)
                ? SLUG_ID.get(e.slug) : e.slug.replace("-", "");
        for (ModuleLoader.Loaded l : installed) {
            String id = l.manifest.id;
            int dot = id.lastIndexOf('.');
            String tail = dot >= 0 ? id.substring(dot + 1) : id;
            if (tail.equals(suffix)) return l;
        }
        String want = normalize(e.name);
        for (ModuleLoader.Loaded l : installed)
            if (normalize(l.manifest.name).equals(want)) return l;
        return null;
    }

    /** True when the catalog version is newer than installed. */
    static boolean updateAvailable(Entry e,
            ModuleLoader.Loaded installed) {
        return installed != null
                && compareVersions(e.version,
                        installed.manifest.version) > 0;
    }

    static int compareVersions(String a, String b) {
        String[] pa = a.split("\\."), pb = b.split("\\.");
        int n = Math.max(pa.length, pb.length);
        for (int i = 0; i < n; i++) {
            int va = i < pa.length ? num(pa[i]) : 0;
            int vb = i < pb.length ? num(pb[i]) : 0;
            if (va != vb) return Integer.compare(va, vb);
        }
        return 0;
    }

    private static int num(String s) {
        try { return Integer.parseInt(s.trim()); }
        catch (Exception e) { return 0; }
    }

    static String normalize(String s) {
        return s == null ? "" : s.toLowerCase(Locale.ROOT)
                .replaceAll("[^\\p{L}\\p{N}]+", " ").trim();
    }

    /** Every query token must appear somewhere in what the row
     *  and detail show: name, description, slug, file, version,
     *  needs-host. */
    static boolean matches(Entry e, String query) {
        String q = normalize(query);
        if (q.isEmpty()) return true;
        String hay = normalize(e.name + " " + e.description
                + " " + e.slug + " " + e.fileName + " " + e.version
                + " " + e.needs);
        for (String token : q.split(" "))
            if (!hay.contains(token)) return false;
        return true;
    }

    static String formatSize(long bytes) {
        if (bytes <= 0) return "";
        if (bytes < 1024) return bytes + " B";
        double kb = bytes / 1024.0;
        if (kb < 1024) return String.format(Locale.US,
                kb < 10 ? "%.1f KB" : "%.0f KB", kb);
        double mb = kb / 1024.0;
        return String.format(Locale.US,
                mb < 10 ? "%.1f MB" : "%.0f MB", mb);
    }

    // ------------------------------------------------ sync/cache

    private static File cacheFile(Context c) {
        return new File(c.getFilesDir(), "module-library.json");
    }

    /** Cached catalog or null. Cache is our own JSON of the
     *  parsed entries, so Browse works offline after one sync. */
    static Catalog loadCache(Context c) {
        try {
            File f = cacheFile(c);
            if (!f.isFile()) return null;
            String json = new String(readCapped(
                    new FileInputStream(f), MAX_CATALOG_BYTES),
                    StandardCharsets.UTF_8);
            JSONObject root = new JSONObject(json);
            Catalog catalog = new Catalog();
            catalog.syncedAt = root.optLong("syncedAt", 0);
            catalog.tag = root.optString("tag", "");
            JSONArray arr = root.optJSONArray("entries");
            if (arr == null) return catalog;
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                Entry e = new Entry();
                e.slug = o.optString("slug");
                e.name = o.optString("name");
                e.version = o.optString("version");
                e.fileName = o.optString("fileName");
                e.url = o.optString("url");
                e.description = o.optString("description");
                e.needs = o.optString("needs");
                e.size = o.optLong("size", 0);
                e.name = clean(e.name, 64);
                e.description = clean(e.description, 600);
                e.version = clean(e.version, 32);
                e.needs = clean(e.needs, 32);
                boolean dupe = false;
                for (Entry old : catalog.entries)
                    if (old.fileName.equals(e.fileName)) dupe = true;
                if (!dupe && isOfficialDownload(e.url)
                        && e.size >= 0 && e.size <= NxPackage.MAX_BYTES
                        && FILE_NAME.matcher(e.fileName).matches())
                    catalog.entries.add(e);
            }
            lastCatalog = catalog;
            return catalog;
        } catch (Exception e) {
            return null;
        }
    }

    private static void saveCache(Context c, Catalog catalog) {
        try {
            JSONObject root = new JSONObject();
            root.put("syncedAt", catalog.syncedAt);
            root.put("tag", catalog.tag);
            JSONArray arr = new JSONArray();
            for (Entry e : catalog.entries) {
                JSONObject o = new JSONObject();
                o.put("slug", e.slug);
                o.put("name", e.name);
                o.put("version", e.version);
                o.put("fileName", e.fileName);
                o.put("url", e.url);
                o.put("description", e.description);
                o.put("needs", e.needs);
                o.put("size", e.size);
                arr.put(o);
            }
            root.put("entries", arr);
            File tmp = new File(c.getFilesDir(),
                    "module-library.json.tmp");
            try (FileOutputStream out = new FileOutputStream(tmp)) {
                out.write(root.toString()
                        .getBytes(StandardCharsets.UTF_8));
            }
            if (!tmp.renameTo(cacheFile(c))) tmp.delete();
        } catch (Exception ignored) {}
    }

    static boolean stale(Catalog catalog, long nowMs) {
        return catalog == null || catalog.entries.isEmpty()
                || nowMs - catalog.syncedAt > SYNC_TTL_MS;
    }

    /** BJ: catalog from the README alone (name, version,
     *  description, needs-host; download via the latest-
     *  release redirect, size unknown until download).
     *  Pure, fixture-tested. */
    static Catalog parseReadmeCatalog(String readme) {
        Catalog catalog = new Catalog();
        java.util.Set<String> seen = new java.util.HashSet<>();
        for (Entry doc : parseReadme(readme).values()) {
            Matcher m = FILE_NAME.matcher(doc.fileName);
            if (!m.matches() || !seen.add(doc.fileName)
                    || catalog.entries.size() >= 64) continue;
            Entry e = new Entry();
            e.slug = m.group(1);
            e.version = doc.version.isEmpty()
                    ? m.group(2) : doc.version;
            e.fileName = doc.fileName;
            e.url = DOWNLOAD_LATEST_PREFIX + doc.fileName;
            e.size = 0; // unknown; cap enforced at download
            e.name = doc.name.isEmpty()
                    ? prettify(e.slug) : doc.name;
            e.description = doc.description;
            e.needs = doc.needs;
            catalog.entries.add(e);
        }
        Collections.sort(catalog.entries, (x, y) ->
                x.name.compareToIgnoreCase(y.name));
        return catalog;
    }

    /** Blocking sync; call off the UI thread. README failure is
     *  not fatal: the release alone still lists every module.
     *  BJ: release-API failure (rate limit 403, DNS/TLS) is
     *  not fatal either — fall back to the raw README catalog
     *  so the Library never blanks on api.github.com alone.
     *  Only when both fail does sync throw (with the API
     *  error, e.g. "HTTP 403", for the UI to show). */
    static Catalog sync(Context c) throws Exception {
        String release;
        try {
            release = get(RELEASE_API);
        } catch (Exception apiError) {
            String readme = "";
            try { readme = get(README_URL); }
            catch (Exception ignored) {}
            Catalog fallback = parseReadmeCatalog(readme);
            if (fallback.entries.isEmpty()) throw apiError;
            fallback.syncedAt = System.currentTimeMillis();
            saveCache(c, fallback);
            lastCatalog = fallback;
            return fallback;
        }
        String readme = "";
        try { readme = get(README_URL); } catch (Exception ignored) {}
        Catalog catalog = parse(release, readme);
        catalog.syncedAt = System.currentTimeMillis();
        saveCache(c, catalog);
        lastCatalog = catalog;
        return catalog;
    }

    private static String get(String url) throws Exception {
        HttpURLConnection conn = (HttpURLConnection)
                new URL(url).openConnection();
        conn.setConnectTimeout(10000);
        conn.setReadTimeout(15000);
        conn.setRequestProperty("User-Agent", "NexPlayer");
        conn.setRequestProperty("Accept",
                "application/vnd.github+json");
        try {
            int code = conn.getResponseCode();
            if (code != 200)
                throw new java.io.IOException("HTTP " + code);
            return new String(readCapped(conn.getInputStream(),
                    MAX_CATALOG_BYTES), StandardCharsets.UTF_8);
        } finally {
            conn.disconnect();
        }
    }

    interface Progress { void onProgress(long done, long total); }

    /** Blocking .nx download. First hop must be the pinned repo
     *  URL; redirect hops (GitHub's signed CDN) are followed by
     *  hand and must stay HTTPS; bytes must be exactly the
     *  catalog size when known, and never over the package cap.
     *  Returns unverified bytes; caller inspects, then installs
     *  directly only if official-signed (else consent dialog). */
    static byte[] download(Entry e, Progress progress)
            throws Exception {
        if (!isOfficialDownload(e.url))
            throw new java.io.IOException("Refused download URL");
        String next = e.url;
        for (int hop = 0; hop <= 5; hop++) {
            if (!next.regionMatches(true, 0, "https://", 0, 8))
                throw new java.io.IOException("not HTTPS");
            HttpURLConnection conn = (HttpURLConnection)
                    new URL(next).openConnection();
            conn.setInstanceFollowRedirects(false);
            conn.setConnectTimeout(10000);
            conn.setReadTimeout(30000);
            conn.setRequestProperty("User-Agent", "NexPlayer");
            try {
                int code = conn.getResponseCode();
                if (code >= 300 && code < 400) {
                    String loc = conn.getHeaderField("Location");
                    if (loc == null)
                        throw new java.io.IOException("bad redirect");
                    next = new URL(new URL(next), loc).toString();
                    continue;
                }
                if (code != 200)
                    throw new java.io.IOException("HTTP " + code);
                long total = e.size > 0 ? e.size
                        : conn.getContentLengthLong();
                if (total > NxPackage.MAX_BYTES)
                    throw new java.io.IOException(
                            "Module file too large");
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buf = new byte[64 * 1024];
                int n;
                try (InputStream in = conn.getInputStream()) {
                    while ((n = in.read(buf)) > 0) {
                        out.write(buf, 0, n);
                        if (out.size() > NxPackage.MAX_BYTES
                                || (e.size > 0
                                        && out.size() > e.size))
                            throw new java.io.IOException(
                                    "Module file too large");
                        if (progress != null)
                            progress.onProgress(out.size(), total);
                    }
                }
                if (e.size > 0 && out.size() != e.size)
                    throw new java.io.IOException(
                            "incomplete download");
                return out.toByteArray();
            } finally {
                conn.disconnect();
            }
        }
        throw new java.io.IOException("too many redirects");
    }

    private static byte[] readCapped(InputStream in, int cap)
            throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[32 * 1024];
        int n;
        try (InputStream input = in) {
            while ((n = input.read(buf)) > 0) {
                out.write(buf, 0, n);
                if (out.size() > cap)
                    throw new java.io.IOException("Response too large");
            }
        }
        return out.toByteArray();
    }
}
