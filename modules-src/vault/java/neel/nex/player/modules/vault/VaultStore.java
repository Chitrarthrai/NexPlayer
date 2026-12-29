package neel.nex.player.modules.vault;

import android.content.Context;
import android.os.Environment;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import neel.nex.player.modules.host.ModuleHost;

/** Private Vault storage: encrypted blobs + encrypted index in
 *  files/vault (backup-excluded). Hide = encrypt to temp, fsync,
 *  rename blob, commit index, only then delete original; any
 *  failure rolls back, original untouched. Restore = decrypt to
 *  temp beside destination, fsync, conflict-safe rename, only
 *  then drop index entry + blob. Module removal restores all
 *  first and keeps failures in the vault — never strands files. */
final class VaultStore {
    static final class Entry {
        String id, name, relPath, originalPath;
        long size, added;
        boolean isVideo() { return hasExt(name, VIDEO_EXT); }
        boolean isAudio() { return hasExt(name, AUDIO_EXT); }
        private static boolean hasExt(String name, String[] exts) {
            String n = name.toLowerCase(java.util.Locale.US);
            for (String e : exts) if (n.endsWith(e)) return true;
            return false;
        }
        private static final String[] VIDEO_EXT = {".mp4", ".mkv", ".avi", ".mov",
                ".webm", ".ts", ".m4v", ".3gp", ".wmv", ".flv", ".mpg", ".mpeg"};
        private static final String[] AUDIO_EXT = {".mp3", ".m4a", ".aac", ".flac",
                ".ogg", ".opus", ".wav", ".wma"};
    }
    static final class Result {
        int ok, failed; String firstError = "";
    }

    /** Index caps: a corrupt/huge index errors instead of OOM.
     *  4 MiB / 10k entries is far past any real vault. */
    static final int MAX_INDEX_BYTES = 4 * 1024 * 1024;
    static final int MAX_ENTRIES = 10000;
    static final int MAX_FIELD = 4096;

    private final Context ctx;
    private final File dir, indexFile;
    private List<Entry> entries;
    /** Raw index elements that failed validation. They are
     *  re-emitted verbatim on every save and their blobs are
     *  never orphan-deleted: one poisoned entry must not take
     *  the rest of the vault (or its own blob) down with it. */
    private List<Object> preserved;

    /** D1: instances are created freely (item menu, screen,
     *  removal), so the lock and the in-flight registry are
     *  static. The lock guards only index load/commit and
     *  orphan cleanup — encrypt/decrypt run outside it, with
     *  the entry id claimed in IN_FLIGHT so cleanup and rival
     *  operations leave the blob alone. Every commit reloads
     *  the index fresh under the lock, so no instance ever
     *  overwrites another instance's commit from a stale list. */
    private static final Object LOCK = new Object();
    private static final java.util.Set<String> IN_FLIGHT =
            new java.util.HashSet<>();
    /** Set while restore-all (module removal) runs: new hides
     *  refuse/roll back instead of committing into a vault
     *  whose module is being deleted. */
    private static boolean removing;

    VaultStore(Context c) {
        ctx = c.getApplicationContext();
        dir = new File(ctx.getFilesDir(), "vault");
        indexFile = new File(dir, "index.sealed");
    }

    List<Entry> entries() throws Exception {
        synchronized (LOCK) {
            loadLocked();
            return new ArrayList<>(entries);
        }
    }
    boolean isEmpty() {
        synchronized (LOCK) {
            try {
                loadLocked();
                return entries.isEmpty() && preserved.isEmpty()
                        && IN_FLIGHT.isEmpty();
            } catch (Exception e) { return false; }
        }
    }
    /** Claim an existing entry for restore/delete. */
    private void claimExisting(String id) throws Exception {
        synchronized (LOCK) {
            if (removing) throw new IOException("vault is being removed");
            loadLocked();
            boolean known = false;
            for (Entry e : entries) if (e.id.equals(id)) known = true;
            if (!known) throw new IOException("vault entry no longer exists");
            if (!IN_FLIGHT.add(id))
                throw new IOException("vault entry is busy");
        }
    }
    /** Claim a brand-new entry id for hide/import. */
    private void claimNew(String id) throws Exception {
        synchronized (LOCK) {
            if (removing) throw new IOException("vault is being removed");
            loadLocked(); // a poisoned index fails here, before encrypt
            if (!IN_FLIGHT.add(id))
                throw new IOException("vault entry is busy");
        }
    }
    private void release(String id) {
        synchronized (LOCK) { IN_FLIGHT.remove(id); }
    }
    private void commitAdd(List<Entry> add) throws Exception {
        synchronized (LOCK) {
            if (removing) throw new IOException("vault is being removed");
            loadLocked();
            entries.addAll(add);
            try { saveIndexLocked(); }
            catch (Exception ex) { entries.removeAll(add); throw ex; }
        }
    }
    private void commitRemove(java.util.Collection<String> ids)
            throws Exception {
        synchronized (LOCK) {
            loadLocked();
            entries.removeIf(x -> ids.contains(x.id));
            saveIndexLocked();
        }
    }
    /** Entry ids are filenames: only the UUID shape this app
     *  generates may ever reach a path. A crafted index entry with
     *  a traversal id is dropped on load, never resolved. */
    static boolean validId(String id) {
        return id != null && id.matches(
                "[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}"
                + "-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}");
    }
    File blob(Entry e) {
        if (!validId(e.id)) throw new IllegalStateException("bad vault entry id");
        return new File(dir, e.id + ".bin");
    }

    /** Reload from disk. Caller holds LOCK. On any failure the
     *  cached state is cleared (never left as an empty list a
     *  later save would commit over the real index). */
    private void loadLocked() throws Exception {
        try {
            if (!indexFile.isFile()) {
                entries = new ArrayList<>();
                preserved = new ArrayList<>();
                cleanupOrphansLocked();
                return;
            }
            byte[] sealed = readAll(indexFile);
            String json = new String(VaultCrypto.openBytes(sealed,
                    VaultCrypto.AAD_INDEX), StandardCharsets.UTF_8);
            ParsedIndex parsed = parseIndex(json,
                    id -> new File(dir, id + ".bin").isFile());
            entries = parsed.entries;
            preserved = parsed.preserved;
            cleanupOrphansLocked();
        } catch (Exception ex) {
            entries = null;
            preserved = null;
            throw ex;
        }
    }

    static final class ParsedIndex {
        final List<Entry> entries = new ArrayList<>();
        final List<Object> preserved = new ArrayList<>();
    }

    /** Parse the decrypted index. A malformed ELEMENT is kept
     *  raw in preserved (re-emitted on save, blob protected);
     *  only an entry whose blob is genuinely gone is dropped.
     *  A malformed top level throws — the caller must not save
     *  over it. */
    static ParsedIndex parseIndex(String json,
            java.util.function.Predicate<String> blobExists)
            throws Exception {
        JSONArray arr = new JSONArray(json);
        if (arr.length() > MAX_ENTRIES)
            throw new IOException("vault index too large");
        ParsedIndex out = new ParsedIndex();
        java.util.Set<String> seenIds = new java.util.HashSet<>();
        for (int i = 0; i < arr.length(); i++) {
            Object raw = arr.opt(i);
            Entry e = parseEntry(raw);
            if (e == null || !seenIds.add(e.id)) {
                out.preserved.add(raw);
                continue;
            }
            if (blobExists.test(e.id)) out.entries.add(e);
            // else: blob gone, nothing left to protect — drop.
        }
        return out;
    }

    private static Entry parseEntry(Object raw) {
        if (!(raw instanceof JSONObject)) return null;
        JSONObject o = (JSONObject) raw;
        Object id = o.opt("id"), name = o.opt("name");
        if (!(id instanceof String) || !validId((String) id)) return null;
        if (!(name instanceof String) || ((String) name).isEmpty()
                || ((String) name).length() > MAX_FIELD) return null;
        Object rel = o.opt("rel"), orig = o.opt("orig");
        Object size = o.opt("size"), added = o.opt("added");
        if (rel != null && !(rel instanceof String)) return null;
        if (orig != null && !(orig instanceof String)) return null;
        if (size != null && !(size instanceof Number)) return null;
        if (added != null && !(added instanceof Number)) return null;
        Entry e = new Entry();
        e.id = (String) id;
        e.name = (String) name;
        e.relPath = sanitizeRel(rel == null ? e.name : (String) rel);
        e.originalPath = orig == null ? "" : (String) orig;
        if (e.relPath.length() > MAX_FIELD
                || e.originalPath.length() > MAX_FIELD) return null;
        e.size = size == null ? 0 : ((Number) size).longValue();
        e.added = added == null ? 0 : ((Number) added).longValue();
        if (e.size < 0) return null;
        return e;
    }

    /** Caller holds LOCK and has loaded. */
    private void cleanupOrphansLocked() {
        File[] fs = dir.listFiles();
        if (fs == null) return;
        for (File f : fs) {
            String n = f.getName();
            if (n.endsWith(".tmp")) {
                String id = n.substring(0, n.length() - 4);
                if (!IN_FLIGHT.contains(id)) f.delete();
                continue;
            }
            if (n.endsWith(".bin")) {
                // Preserved raw entries may own unknown blobs.
                if (preserved != null && !preserved.isEmpty()) continue;
                String id = n.substring(0, n.length() - 4);
                if (IN_FLIGHT.contains(id)) continue;
                boolean known = false;
                if (entries != null) for (Entry e : entries)
                    if (n.equals(e.id + ".bin")) { known = true; break; }
                if (!known) f.delete();
            }
        }
    }

    static String serializeIndex(List<Entry> entries,
            List<Object> preserved) throws Exception {
        if (entries.size() + preserved.size() > MAX_ENTRIES)
            throw new IOException("vault index too large");
        JSONArray arr = new JSONArray();
        for (Entry e : entries) {
            if (!validId(e.id) || e.name == null
                    || e.name.length() > MAX_FIELD
                    || e.relPath == null
                    || e.relPath.length() > MAX_FIELD
                    || e.originalPath == null
                    || e.originalPath.length() > MAX_FIELD
                    || e.size < 0)
                throw new IOException("vault entry too large");
            JSONObject o = new JSONObject();
            o.put("id", e.id); o.put("name", e.name);
            o.put("rel", e.relPath); o.put("orig", e.originalPath);
            o.put("size", e.size); o.put("added", e.added);
            arr.put(o);
        }
        for (Object raw : preserved) arr.put(raw);
        String json = arr.toString();
        if (json.getBytes(StandardCharsets.UTF_8).length
                > MAX_INDEX_BYTES - 1024)
            throw new IOException("vault index too large");
        return json;
    }

    /** Caller holds LOCK and has loaded. Write-side caps mirror
     *  load(): never commit an index the next load would refuse. */
    private void saveIndexLocked() throws Exception {
        byte[] plain = serializeIndex(entries, preserved)
                .getBytes(StandardCharsets.UTF_8);
        if (!dir.exists() && !dir.mkdirs()) throw new IOException("vault dir");
        byte[] sealed = VaultCrypto.sealBytes(plain,
                VaultCrypto.AAD_INDEX);
        File tmp = new File(dir, "index.tmp");
        try (FileOutputStream out = new FileOutputStream(tmp)) {
            out.write(sealed); out.getFD().sync();
        }
        if (!tmp.renameTo(indexFile)) {
            tmp.delete();
            throw new IOException("index commit");
        }
        syncDir(dir);
    }

    private static void syncDir(File d) {
        try {
            java.io.FileDescriptor fd = android.system.Os.open(
                    d.getAbsolutePath(),
                    android.system.OsConstants.O_RDONLY, 0);
            try { android.system.Os.fsync(fd); }
            finally { android.system.Os.close(fd); }
        } catch (Exception ignored) { /* best effort */ }
    }

    /** Hide one local file. relPath = virtual vault path. */
    Entry hideFile(File src, String relPath, ModuleHost.Progress progress) throws Exception {
        if (src == null || !src.isFile()) throw new IOException("not a file");
        Entry e = new Entry();
        e.id = UUID.randomUUID().toString();
        e.name = src.getName();
        e.relPath = sanitizeRel(relPath == null || relPath.isEmpty() ? e.name : relPath);
        e.originalPath = src.getAbsolutePath();
        e.size = src.length(); e.added = System.currentTimeMillis();
        claimNew(e.id);
        try {
            File tmp = new File(dir, e.id + ".tmp");
            if (!dir.exists() && !dir.mkdirs()) throw new IOException("vault dir");
            try (InputStream in = new java.io.BufferedInputStream(
                         new FileInputStream(src), 8 * 1024 * 1024);
                 FileOutputStream out = new FileOutputStream(tmp)) {
                preallocate(out, VaultCrypto.blobSize(e.size));
                VaultCrypto.encrypt(in, out, e.size, e.id, progress);
                out.getFD().sync();
            } catch (Exception ex) { tmp.delete(); throw ex; }
            if (!tmp.renameTo(blob(e))) { tmp.delete(); throw new IOException("blob commit"); }
            try { commitAdd(java.util.Collections.singletonList(e)); }
            catch (Exception ex) { blob(e).delete(); throw ex; }
            if (!src.delete()) {
                try {
                    commitRemove(java.util.Collections.singleton(e.id));
                } catch (Exception ignored) {}
                blob(e).delete();
                throw new IOException("could not remove original; hide rolled back");
            }
            return e;
        } finally { release(e.id); }
    }

    /** Import from a stream (file picker): original path unknown,
     *  restore falls back to Downloads/NexPlayer Vault Restored. */
    Entry importStream(InputStream in, String name, long size, ModuleHost.Progress progress) throws Exception {
        Entry e = new Entry();
        e.id = UUID.randomUUID().toString();
        e.name = safeName(name);
        e.relPath = e.name; e.originalPath = "";
        e.size = size; e.added = System.currentTimeMillis();
        claimNew(e.id);
        try {
            File tmp = new File(dir, e.id + ".tmp");
            if (!dir.exists() && !dir.mkdirs()) throw new IOException("vault dir");
            try (FileOutputStream out = new FileOutputStream(tmp)) {
                preallocate(out, VaultCrypto.blobSize(size));
                VaultCrypto.encrypt(in, out, size, e.id, progress);
                out.getFD().sync();
            } catch (Exception ex) { tmp.delete(); throw ex; }
            if (!tmp.renameTo(blob(e))) { tmp.delete(); throw new IOException("blob commit"); }
            try { commitAdd(java.util.Collections.singletonList(e)); }
            catch (Exception ex) { blob(e).delete(); throw ex; }
            return e;
        } finally { release(e.id); }
    }

    /** Restore to original path (conflict-safe). Keeps vault copy
     *  until decrypted file is fully written and renamed. */
    File restore(Entry e, ModuleHost.Progress progress) throws Exception {
        claimExisting(e.id);
        try {
            File target = restoreFileOnly(e, progress);
            commitRemove(java.util.Collections.singleton(e.id));
            blob(e).delete();
            return target;
        } finally { release(e.id); }
    }

    /** Restore everything (module removal): decrypt+rename each,
     *  ONE index commit for all successes at the end. Failures
     *  stay in the vault; restored files are never re-hidden.
     *  Preserved (unreadable) entries and entries busy in
     *  another operation count as failures, so the module is
     *  kept rather than stranding their blobs. */
    Result restoreAll(ModuleHost.Progress progress) {
        Result r = new Result();
        List<Entry> all = new ArrayList<>();
        synchronized (LOCK) {
            if (removing) {
                r.failed = 1;
                r.firstError = "vault removal already running";
                return r;
            }
            removing = true;
            try {
                loadLocked();
                if (!preserved.isEmpty()) {
                    r.failed += preserved.size();
                    r.firstError = preserved.size()
                            + " unreadable vault entr"
                            + (preserved.size() == 1 ? "y" : "ies")
                            + " kept in the vault";
                }
                for (Entry e : entries) {
                    if (IN_FLIGHT.add(e.id)) all.add(e);
                    else {
                        r.failed++;
                        if (r.firstError.isEmpty())
                            r.firstError = e.name + ": busy";
                    }
                }
            } catch (Exception ex) {
                removing = false;
                r.failed = Math.max(1, r.failed);
                if (r.firstError.isEmpty())
                    r.firstError = String.valueOf(ex.getMessage());
                return r;
            }
        }
        try {
            long total = 0;
            for (Entry e : all) total += e.size;
            final long totalBytes = total;
            final long[] base = {0};
            List<Entry> done = new ArrayList<>();
            for (Entry e : all) {
                try {
                    restoreFileOnly(e, progress == null ? null
                            : (d, t, mbps) -> progress.onProgress(
                                    base[0] + d, totalBytes, mbps));
                    done.add(e); r.ok++;
                } catch (Exception ex) {
                    r.failed++;
                    if (r.firstError.isEmpty())
                        r.firstError = e.name + ": " + ex.getMessage();
                }
                base[0] += e.size;
            }
            if (!done.isEmpty()) {
                java.util.Set<String> doneIds = new java.util.HashSet<>();
                for (Entry e : done) doneIds.add(e.id);
                try { commitRemove(doneIds); }
                catch (Exception ignored) {
                    // Files are restored; stale index entries point
                    // at blobs deleted below and drop on next load.
                }
                for (Entry e : done) blob(e).delete();
            }
            return r;
        } finally {
            synchronized (LOCK) {
                for (Entry e : all) IN_FLIGHT.remove(e.id);
                removing = false;
            }
        }
    }

    /** Decrypt+rename one entry without index/blob cleanup. */
    private File restoreFileOnly(Entry e, ModuleHost.Progress progress) throws Exception {
        File dest = destinationFor(e);
        File parent = dest.getParentFile();
        if (parent != null && !parent.exists() && !parent.mkdirs())
            throw new IOException("destination folder unavailable");
        // Symlink race: write beside the CANONICAL destination, so
        // a swapped symlink component cannot redirect the decrypt
        // after destinationFor confined the path.
        if (parent != null) {
            parent = parent.getCanonicalFile();
            dest = new File(parent, dest.getName());
        }
        File tmp = new File(parent, ".nexvault-" + e.id + ".tmp");
        try (FileOutputStream out = new FileOutputStream(tmp)) {
            preallocate(out, e.size);
            VaultCrypto.decryptAll(blob(e), e.id, out, progress);
            out.getFD().sync();
        } catch (Exception ex) { tmp.delete(); throw ex; }
        if (tmp.length() != e.size) { tmp.delete(); throw new IOException("restore size mismatch"); }
        File target = uniqueFile(dest);
        if (!tmp.renameTo(target)) { tmp.delete(); throw new IOException("restore rename"); }
        return target;
    }

    /** Batch hide (folder): encrypt every file first, ONE index
     *  commit, only then delete originals. Any encrypt failure
     *  rolls back all new blobs, originals untouched. */
    Result hideBatch(List<File> srcs, List<String> relPaths,
                                  ModuleHost.Progress progress) {
        Result r = new Result();
        List<Entry> made = new ArrayList<>();
        List<File> madeSrcs = new ArrayList<>();
        List<String> claimed = new ArrayList<>();
        try {
            long total = 0;
            for (File f : srcs) total += f.length();
            final long totalBytes = total;
            final long[] base = {0};
            for (int i = 0; i < srcs.size(); i++) {
                File src = srcs.get(i);
                Entry e = new Entry();
                e.id = UUID.randomUUID().toString();
                e.name = src.getName();
                e.relPath = sanitizeRel(relPaths.get(i));
                e.originalPath = src.getAbsolutePath();
                e.size = src.length(); e.added = System.currentTimeMillis();
                File tmp = new File(dir, e.id + ".tmp");
                try {
                    claimNew(e.id);
                    claimed.add(e.id);
                    if (!dir.exists() && !dir.mkdirs())
                        throw new IOException("vault dir");
                    try (InputStream in = new java.io.BufferedInputStream(
                                 new FileInputStream(src), 8 * 1024 * 1024);
                         FileOutputStream out = new FileOutputStream(tmp)) {
                        preallocate(out, VaultCrypto.blobSize(e.size));
                        VaultCrypto.encrypt(in, out, e.size, e.id,
                                progress == null ? null
                                : (d, t, mbps) -> progress.onProgress(
                                        base[0] + d, totalBytes, mbps));
                        out.getFD().sync();
                    }
                    if (!tmp.renameTo(blob(e)))
                        throw new IOException("blob commit");
                    made.add(e); madeSrcs.add(src);
                } catch (Exception ex) {
                    tmp.delete();
                    r.failed++;
                    if (r.firstError.isEmpty())
                        r.firstError = src.getName() + ": " + ex.getMessage();
                    break; // stop batch; commit what succeeded below
                }
                base[0] += e.size;
            }
            if (!made.isEmpty()) {
                try { commitAdd(made); }
                catch (Exception ex) {
                    for (Entry e : made) blob(e).delete();
                    r.failed += made.size();
                    if (r.firstError.isEmpty())
                        r.firstError = "index commit: " + ex.getMessage();
                    return r;
                }
                java.util.Set<String> rollback = new java.util.HashSet<>();
                for (int i = 0; i < made.size(); i++) {
                    if (madeSrcs.get(i).delete()) r.ok++;
                    else {
                        rollback.add(made.get(i).id);
                        r.failed++;
                        if (r.firstError.isEmpty())
                            r.firstError = made.get(i).name
                                    + ": could not remove original";
                    }
                }
                if (!rollback.isEmpty()) {
                    try { commitRemove(rollback); }
                    catch (Exception ignored) {}
                    for (Entry e : made)
                        if (rollback.contains(e.id)) blob(e).delete();
                }
            }
            return r;
        } finally {
            synchronized (LOCK) { IN_FLIGHT.removeAll(claimed); }
        }
    }

    private static void preallocate(FileOutputStream out, long size) {
        try { android.system.Os.posix_fallocate(out.getFD(), 0, size); }
        catch (Exception ignored) { /* best effort, f2fs metadata */ }
    }

    void deleteForever(Entry e) throws Exception {
        claimExisting(e.id);
        try {
            commitRemove(java.util.Collections.singleton(e.id));
            blob(e).delete();
        } finally { release(e.id); }
    }

    private File destinationFor(Entry e) {
        File dl = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS);
        File fallbackDir = new File(dl, "NexPlayer Vault Restored");
        if (e.originalPath == null || e.originalPath.isEmpty())
            return new File(fallbackDir, safeName(e.name));
        java.util.List<File> roots = new ArrayList<>();
        try { roots.add(Environment.getExternalStorageDirectory()); } catch (Exception ignored) {}
        File[] volumes = new File("/storage").listFiles();
        if (volumes != null) for (File v : volumes) if (v.isDirectory()) roots.add(v);
        return confinedRestoreDest(e.originalPath, e.name, fallbackDir, roots,
                ctx.getPackageName());
    }

    /** Restore destination confinement (defence in depth: the index
     *  is sealed, but a crafted/corrupt entry must not decrypt into
     *  app-private or system paths, or another app's Android/data).
     *  Canonical path must sit under a shared-storage root; anything
     *  else falls back to Downloads/NexPlayer Vault Restored.
     *  Package-private + roots injected so unit tests can drive it. */
    static File confinedRestoreDest(String originalPath, String name,
                                    File fallbackDir, java.util.List<File> roots,
                                    String ownPackage) {
        File fallback = new File(fallbackDir, safeName(name));
        try {
            File dest = new File(originalPath).getCanonicalFile();
            String path = dest.getPath();
            if (path.contains("/Android/data/") || path.contains("/Android/obb/")) {
                String own = "/Android/data/" + ownPackage + "/";
                String ownObb = "/Android/obb/" + ownPackage + "/";
                if (!path.contains(own) && !path.contains(ownObb)) return fallback;
            }
            for (File root : roots) {
                String r = root.getCanonicalPath();
                if (path.equals(r) || path.startsWith(r + "/")) return dest;
            }
            return fallback;
        } catch (Exception ex) {
            return fallback;
        }
    }

    static File uniqueFile(File dest) {
        if (!dest.exists()) return dest;
        String name = dest.getName();
        int dot = name.lastIndexOf('.');
        String base = dot > 0 ? name.substring(0, dot) : name;
        String ext = dot > 0 ? name.substring(dot) : "";
        for (int i = 1; i < 10000; i++) {
            File f = new File(dest.getParentFile(), base + " (" + i + ")" + ext);
            if (!f.exists()) return f;
        }
        return new File(dest.getParentFile(), base + " (" + System.currentTimeMillis() + ")" + ext);
    }

    /** Virtual path: no traversal, no absolute, no empty segments. */
    static String sanitizeRel(String rel) {
        if (rel == null) return "file";
        StringBuilder sb = new StringBuilder();
        for (String seg : rel.replace('\\', '/').split("/")) {
            String s = seg.trim();
            if (s.isEmpty() || s.equals(".") || s.equals("..")) continue;
            if (sb.length() > 0) sb.append('/');
            sb.append(s);
        }
        return sb.length() == 0 ? "file" : sb.toString();
    }
    static String safeName(String name) {
        String n = sanitizeRel(name == null ? "file" : name);
        int slash = n.lastIndexOf('/');
        return slash >= 0 ? n.substring(slash + 1) : n;
    }
    private static byte[] readAll(File f) throws IOException {
        long len = f.length();
        if (len < 0 || len > MAX_INDEX_BYTES)
            throw new IOException("vault index too large");
        try (FileInputStream in = new FileInputStream(f)) {
            byte[] b = new byte[(int) len];
            int off = 0;
            while (off < b.length) {
                int r = in.read(b, off, b.length - off);
                if (r < 0) throw new IOException("vault index truncated");
                off += r;
            }
            if (in.read() != -1)
                throw new IOException("vault index changed while reading");
            return b;
        }
    }
}
