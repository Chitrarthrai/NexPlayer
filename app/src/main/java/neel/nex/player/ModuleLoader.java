package neel.nex.player;

import android.content.Context;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import dalvik.system.DexClassLoader;
import neel.nex.player.modules.host.NexModule;
import neel.nex.player.modules.host.NxPackage;

/** Real .nx loader (host side). Installed modules live in private
 *  storage files/modules/<id>.nx, read-only, verified (manifest +
 *  dex signature, contract version) on install AND on every load.
 *  Each module loads through its own DexClassLoader whose parent
 *  is the app classloader: contract types are shared, module code
 *  is isolated and never part of the APK. Author fingerprint is
 *  pinned per module id — an update signed by a different key is
 *  refused. Official modules match a pinned official fingerprint;
 *  anything else is community and gets the warning screen.
 *
 *  VAPT group A: the neel.nex.* id namespace is reserved for the
 *  official key (no squatting a future/official module), version
 *  downgrades are refused, installs are test-loaded before they
 *  replace anything and roll back on failure (the previous file
 *  is kept as <id>.nx.bak until the new one has loaded once, so
 *  a broken update rolls back at next start), and modules that
 *  fail to load are quarantined — listed with a reason and a
 *  Delete path — instead of invisible and re-parsed forever. */
public final class ModuleLoader {
    /** Official module author key fingerprint (SHA-256 of the
     *  RSA public key). Private key lives outside the source tree. */
    static final String OFFICIAL_FINGERPRINT =
            "029233afe05c63531ab3f6dd20b96491360f99d34091329e59281095d0992921";
    /** L18: scan/install resource caps. Real installs are a
     *  handful of modules; these bound a planted-files flood. */
    static final int MAX_MODULES = 32;
    static final long MAX_TOTAL_BYTES = 128L * 1024 * 1024;

    public static final class Loaded {
        public final NxPackage.Manifest manifest;
        public final NexModule module;
        public final File file;
        public final String fingerprint;
        public final boolean official;
        public final byte[] icon;   // optional module artwork
        public final byte[] banner; // optional module artwork
        public final java.util.Map<String, byte[]> assets;
        Loaded(NxPackage.Manifest m, NexModule mod, File f, String fp,
                byte[] icon, byte[] banner,
                java.util.Map<String, byte[]> assets) {
            manifest = m; module = mod; file = f; fingerprint = fp;
            this.icon = icon; this.banner = banner; this.assets = assets;
            official = OFFICIAL_FINGERPRINT.equals(fp);
        }
    }

    /** A .nx on disk that was refused at scan: visible in the
     *  Modules screen with its reason, deletable, never loaded. */
    public static final class Quarantined {
        public final File file;
        public final String reason;
        Quarantined(File f, String r) { file = f; reason = r; }
    }

    private static final Map<String, Loaded> LOADED = new LinkedHashMap<>();
    private static final List<Quarantined> QUARANTINED = new ArrayList<>();
    private static boolean scanned;

    private ModuleLoader() {}

    public static File modulesDir(Context c) {
        File d = new File(c.getFilesDir(), "modules");
        if (!d.exists()) d.mkdirs();
        return d;
    }

    /** Installed .nx files on disk (loaded or not). The Modules
     *  toggle may only turn off when this is zero. */
    public static int installedCount(Context c) {
        File[] f = modulesDir(c).listFiles((d, n) -> n.endsWith(".nx"));
        return f == null ? 0 : f.length;
    }

    public static synchronized List<Loaded> installed(Context c) {
        if (!scanned) { scanned = true; scan(c); }
        return new ArrayList<>(LOADED.values());
    }

    public static synchronized List<Quarantined> quarantined(Context c) {
        installed(c);
        return new ArrayList<>(QUARANTINED);
    }

    public static synchronized Loaded byId(Context c, String id) {
        installed(c);
        return LOADED.get(id);
    }

    /** Reserve neel.nex.* for the official key (B-01/H6): a
     *  community package may not squat an official id and pin
     *  its own key against the genuine module. */
    static void checkReserved(NxPackage.Parsed p) throws IOException {
        if (p.manifest.id.startsWith("neel.nex.")
                && !OFFICIAL_FINGERPRINT.equals(p.fingerprint))
            throw new IOException("Module id " + p.manifest.id
                    + " is reserved for official NexPlayer modules");
    }

    private static void scan(Context c) {
        File dir = modulesDir(c);
        // Orphaned .broken files (previous process) stay
        // visible/deletable in quarantine, never invisible.
        File[] broken = dir.listFiles((d, n) -> n.endsWith(".nx.broken"));
        if (broken != null) for (File b : broken)
            quarantine(b, "Update failed to load and was rolled back", false);
        File[] files = dir.listFiles((d, n) -> n.endsWith(".nx"));
        if (files == null) return;
        Arrays.sort(files, (a, b) -> a.getName().compareTo(b.getName()));
        long total = 0;
        for (int idx = 0; idx < files.length; idx++) {
            File f = files[idx];
            total += Math.max(0, f.length());
            if (idx >= MAX_MODULES || total > MAX_TOTAL_BYTES) {
                // Cap refusal is transient (delete others and
                // it loads): never write a refused marker.
                quarantine(f, "Too many installed modules — delete some first", false);
                continue;
            }
            String cached = refusedReason(f);
            if (cached != null) {
                // Rollback gets its chance before a marker
                // is honoured (a transient rollback failure
                // must not orphan the .bak forever).
                if (!tryRollback(c, f)) quarantine(f, cached, false);
                continue;
            }
            NxPackage.Parsed p;
            try {
                p = NxPackage.parseAndVerify(readFile(f));
                checkReserved(p);
                if (!f.getName().equals(p.manifest.id + ".nx"))
                    throw new IOException("Module file name does not match its id");
            } catch (Throwable th) {
                // Parse/verify/reserved/name failures are
                // deterministic for this file+host: marker OK.
                NexLog.survived("NexModules", "load refused " + f.getName(), th);
                if (!tryRollback(c, f)) quarantine(f, reason(th), true);
                continue;
            }
            Loaded already = LOADED.get(p.manifest.id);
            if (already != null) {
                // Install-before-scan: the loaded module IS
                // this file — not a duplicate, no quarantine.
                try {
                    if (already.file.getCanonicalFile()
                            .equals(f.getCanonicalFile())) continue;
                } catch (Exception ignored) {}
                quarantine(f, "Another module with this id is loaded", false);
                continue;
            }
            try {
                load(c, f, p);
                clearRefused(f);
                // Restart path of an update: seed new
                // features OFF from the .bak manifest only
                // now the new code loaded (05 timing), then
                // the rollback copy is done.
                File bak = bakFile(f);
                if (bak.isFile()) {
                    try {
                        NxPackage.Parsed oldP = NxPackage
                                .parseAndVerify(readFile(bak));
                        ModuleFeatureStore.seedNewFeaturesOff(
                                c, oldP.manifest, p.manifest);
                    } catch (Throwable ignored) {}
                    deleteQuietly(bak);
                }
            } catch (Throwable th) {
                // Load/link/minHost failures may heal with a
                // host update: no marker.
                NexLog.survived("NexModules", "load refused " + f.getName(), th);
                if (!tryRollback(c, f))
                    quarantine(f, reason(th), false);
            }
        }
    }

    /** A broken update kept its predecessor as <id>.nx.bak:
     *  restore it, keep the broken file as <id>.nx.broken for
     *  the quarantine list, and load the old module. */
    private static boolean tryRollback(Context c, File f) {
        File bak = bakFile(f);
        if (!bak.isFile()) return false;
        try {
            NxPackage.Parsed p = NxPackage.parseAndVerify(readFile(bak));
            checkReserved(p);
            if (!f.getName().equals(p.manifest.id + ".nx")) return false;
            File broken = new File(f.getParentFile(), f.getName() + ".broken");
            deleteQuietly(broken);
            f.setWritable(true);
            if (!f.renameTo(broken)) return false;
            bak.setWritable(true);
            if (!bak.renameTo(f)) { broken.renameTo(f); return false; }
            load(c, f, p);
            clearRefused(f);
            quarantine(broken, "Update failed to load and was rolled back", false);
            return true;
        } catch (Throwable t) {
            NexLog.survived("NexModules", "rollback failed " + f.getName(), t);
            return false;
        }
    }

    private static File bakFile(File f) {
        return new File(f.getParentFile(), f.getName() + ".bak");
    }

    private static void quarantine(File f, String reason,
                                   boolean marker) {
        for (Quarantined q : QUARANTINED)
            if (q.file.equals(f)) return;
        QUARANTINED.add(new Quarantined(f,
                NxPackage.sanitizeForDisplay(reason, 200)));
        if (marker && f.getName().endsWith(".nx"))
            writeRefused(f, reason);
    }

    private static String reason(Throwable t) {
        String m = t.getMessage();
        return m == null || m.isEmpty() ? t.toString() : m;
    }

    // Refused-marker: a broken .nx is not re-parsed (up to the
    // size caps) on every start. Marker holds size+mtime+reason;
    // any change to the file invalidates it.
    private static File refusedFile(File f) {
        return new File(f.getParentFile(), f.getName() + ".refused");
    }

    private static String refusedReason(File f) {
        try {
            File marker = refusedFile(f);
            if (!marker.isFile() || marker.length() > 1024) return null;
            String text = new String(readFile(marker),
                    java.nio.charset.StandardCharsets.UTF_8);
            String[] parts = text.split("\n", 4);
            if (parts.length < 4) return null;
            if (Long.parseLong(parts[0]) != f.length()
                    || Long.parseLong(parts[1]) != f.lastModified()
                    || Long.parseLong(parts[2])
                            != BuildConfig.VERSION_CODE)
                return null;
            return parts[3];
        } catch (Exception e) {
            return null;
        }
    }

    private static void writeRefused(File f, String reason) {
        try (FileOutputStream out = new FileOutputStream(refusedFile(f))) {
            String text = f.length() + "\n" + f.lastModified()
                    + "\n" + BuildConfig.VERSION_CODE + "\n"
                    + NxPackage.sanitizeForDisplay(reason, 200);
            out.write(text.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        } catch (Exception ignored) {}
    }

    private static void clearRefused(File f) {
        deleteQuietly(refusedFile(f));
    }

    private static void deleteQuietly(File f) {
        try { f.setWritable(true); f.delete(); } catch (Exception ignored) {}
    }

    private static Loaded load(Context c, File file, NxPackage.Parsed p)
            throws Exception {
        NxPackage.checkContract(p.manifest);
        NxPackage.checkHost(p.manifest, BuildConfig.VERSION_CODE);
        // Android 14+ dynamic-code rule; surface failure instead
        // of handing the dex loader a writable file (B-06).
        if (!file.setReadOnly() && file.canWrite())
            throw new IOException("Module file could not be made read-only");
        NexModule module = instantiate(c, file, p);
        try {
            // Per-module bridge: service slot / picker scoped to this id.
            module.onLoad(new HostBridge(p.manifest.id, p.manifest.permissions,
                    OFFICIAL_FINGERPRINT.equals(p.fingerprint)));
        } catch (LinkageError e) {
            throw new IOException("Module does not link against this host: " + e, e);
        }
        Loaded loaded = new Loaded(p.manifest, module, file, p.fingerprint,
                p.icon, p.banner, p.assets);
        LOADED.put(p.manifest.id, loaded);
        return loaded;
    }

    /** Dex-load + construct + contract check, without onLoad.
     *  Used by load() and by install()'s pre-flight test, so a
     *  module that cannot link is refused before it replaces
     *  anything (M14). Constructors of real modules are empty;
     *  onLoad is where work starts. */
    private static NexModule instantiate(Context c, File file,
            NxPackage.Parsed p) throws Exception {
        // Per-module optimised-dex dir (L20): modules do not
        // share one writable opt directory.
        File opt = new File(new File(c.getCodeCacheDir(), "modules-opt"),
                p.manifest.id);
        if (!opt.exists()) opt.mkdirs();
        try {
            DexClassLoader cl = new DexClassLoader(file.getAbsolutePath(),
                    opt.getAbsolutePath(), null,
                    ModuleLoader.class.getClassLoader());
            Class<?> cls = cl.loadClass(p.manifest.entry);
            Object instance = cls.getDeclaredConstructor().newInstance();
            if (!(instance instanceof NexModule))
                throw new IOException("Module entry does not implement the contract");
            return (NexModule) instance;
        } catch (LinkageError e) {
            throw new IOException("Module does not link against this host: " + e, e);
        }
    }

    /** Verify a picked .nx without installing (warning screen). */
    public static NxPackage.Parsed inspect(byte[] bytes) throws Exception {
        NxPackage.Parsed p = NxPackage.parseAndVerify(bytes);
        checkReserved(p);
        NxPackage.checkContract(p.manifest);
        NxPackage.checkHost(p.manifest, BuildConfig.VERSION_CODE);
        return p;
    }

    public static boolean isOfficial(String fingerprint) {
        return OFFICIAL_FINGERPRINT.equals(fingerprint);
    }

    /** The already-installed package with this id, parsed, or
     *  null when none/unreadable. For the consent diff (M13). */
    public static synchronized NxPackage.Parsed existing(Context c, String id) {
        try {
            File dest = new File(modulesDir(c), id + ".nx");
            if (!dest.isFile()) return null;
            return NxPackage.parseAndVerify(readFile(dest));
        } catch (Exception e) {
            return null;
        }
    }

    /** Install verified bytes. Returns true if loaded live, false
     *  if it replaced an already-loaded module (restart to load
     *  the new code — the old class stays in memory until then).
     *  Downgrades and different-author updates are refused; a
     *  package that fails its pre-flight load, or whose first
     *  live load fails, leaves the previous file in place. */
    public static synchronized boolean install(Context c, byte[] bytesIn)
            throws Exception {
        installed(c); // scan first: replacing/count correct,
        // and a just-installed module is never quarantined
        // as its own duplicate on first scan.
        byte[] bytes = bytesIn.clone();
        NxPackage.Parsed p = inspect(bytes);
        File dir = modulesDir(c);
        File dest = new File(dir, p.manifest.id + ".nx");
        boolean replacing = LOADED.containsKey(p.manifest.id);
        if (!dest.isFile() && !replacing
                && installedCount(c) >= MAX_MODULES)
            throw new IOException("Too many modules installed — delete one first");
        long totalBytes = bytes.length;
        File[] existingFiles = dir.listFiles((d, n) -> n.endsWith(".nx"));
        if (existingFiles != null) for (File ef : existingFiles)
            if (!ef.equals(dest)) totalBytes += Math.max(0, ef.length());
        if (totalBytes > MAX_TOTAL_BYTES)
            throw new IOException("Too many modules installed — delete one first");
        NxPackage.Parsed old = null;
        if (dest.isFile()) {
            old = NxPackage.parseAndVerify(readFile(dest));
            if (!old.fingerprint.equals(p.fingerprint))
                throw new IOException("Update is signed by a different author key — refused");
            if (p.manifest.versionCode < old.manifest.versionCode)
                throw new IOException("This is older than the installed "
                        + old.manifest.name + " v" + old.manifest.version
                        + " — downgrade refused");
        }
        File tmp = new File(dir, p.manifest.id + ".nx.tmp");
        deleteQuietly(tmp);
        try (FileOutputStream out = new FileOutputStream(tmp)) {
            out.write(bytes);
            out.getFD().sync();
        }
        if (!tmp.setReadOnly() && tmp.canWrite()) {
            deleteQuietly(tmp);
            throw new IOException("Module file could not be made read-only");
        }
        try {
            instantiate(c, tmp, p); // pre-flight, no onLoad
        } catch (Throwable e) {
            deleteQuietly(tmp);
            if (e instanceof Exception) throw (Exception) e;
            throw new IOException("Module failed to load: " + e, e);
        }
        File bak = bakFile(dest);
        boolean hadOld = dest.isFile();
        if (hadOld) {
            deleteQuietly(bak);
            dest.setWritable(true);
            if (!dest.renameTo(bak)) {
                deleteQuietly(tmp);
                throw new IOException("Could not store module");
            }
        }
        if (!tmp.renameTo(dest)) {
            if (hadOld) bak.renameTo(dest);
            deleteQuietly(tmp);
            throw new IOException("Could not store module");
        }
        dest.setReadOnly();
        clearRefused(dest);
        QUARANTINED.removeIf(q -> q.file.equals(dest));
        // Seed new features OFF only after the new code
        // actually loads (live below, or at restart scan
        // from the .bak manifest): a rolled-back update
        // must not prune the old module's feature choices.
        if (replacing) return false; // .bak kept until new code loads once
        try {
            load(c, dest, p);
            if (old != null)
                ModuleFeatureStore.seedNewFeaturesOff(
                        c, old.manifest, p.manifest);
        } catch (Exception e) {
            // Roll back: a failed first load must not persist
            // as an invisible broken install (M14).
            deleteQuietly(dest);
            if (hadOld && bak.renameTo(dest)) {
                dest.setReadOnly();
                try {
                    NxPackage.Parsed oldP =
                            NxPackage.parseAndVerify(readFile(dest));
                    checkReserved(oldP);
                    load(c, dest, oldP);
                } catch (Throwable ignored) {
                    quarantine(dest, reason(e), false);
                }
            }
            throw e;
        }
        deleteQuietly(bak);
        return true;
    }

    /** Signed asset bytes of a loaded module, or null. */
    public static synchronized byte[] asset(String moduleId, String name) {
        Loaded l = LOADED.get(moduleId);
        return l == null ? null : l.assets.get(name);
    }

    /** Delete a quarantined file. Only files inside the modules
     *  dir with a quarantine suffix, never a loaded module. */
    public static synchronized void deleteQuarantined(Context c, File f)
            throws IOException {
        File dir = modulesDir(c).getCanonicalFile();
        File target = f.getCanonicalFile();
        String name = target.getName();
        if (!dir.equals(target.getParentFile())
                || !(name.endsWith(".nx") || name.endsWith(".nx.broken")))
            throw new IOException("Not a quarantined module file");
        for (Loaded l : LOADED.values())
            if (l.file.getCanonicalFile().equals(target))
                throw new IOException("Module is loaded; delete it from its page");
        deleteQuietly(target);
        if (target.exists()) throw new IOException("Could not delete module file");
        deleteQuietly(refusedFile(target));
        // 7.6: a refused Privacy module takes its profiles and PIN too.
        if (c != null && name.equals(ProfileLock.MODULE_ID + ".nx")) ProfileLock.wipe(c);
        if (name.endsWith(".nx")) {
            deleteQuietly(bakFile(target));
            deleteQuietly(new File(dir, name + ".broken"));
        } else if (name.endsWith(".nx.broken")) {
            File base = new File(dir,
                    name.substring(0, name.length() - ".broken".length()));
            deleteQuietly(refusedFile(base));
        }
        QUARANTINED.removeIf(q -> q.file.equals(f));
    }

    /** Remove a loaded module's file after its onRemove hook has
     *  succeeded (or was force-skipped by the user, M14). The
     *  class stays in memory unreachable until the process dies;
     *  every slot hook stops reaching it now. */
    public static synchronized void deleteFile(Context c, Loaded loaded) throws IOException {
        // Deleting a Themes module restores the previous theme.
        if (c != null) ThemeEngine.clear(c, loaded.manifest.id);
        // Force-stop any module foreground service first, so no
        // server/socket outlives its module (delete flow already
        // ran onRemove; this is the host-side belt and braces).
        ModuleForegroundService.forceStop(loaded.manifest.id, "delete");
        // 5.1: the module's feature switches go with it.
        if (c != null) ModuleFeatureStore.wipe(c, loaded.manifest.id);
        // 5.1: its attention dot goes with it.
        ModuleAttention.clear(c, loaded.manifest.id);
        PlayerEventHub.DEFAULT.register(loaded.manifest.id, null, null);
        // 7.6: the profiles and their PIN go with the Privacy module.
        if (c != null && loaded.manifest.permissions.contains(ProfileLock.PERMISSION)
                && isOfficial(loaded.fingerprint))
            ProfileLock.wipe(c);
        // 5.3: its LAN searches stop with it.
        LanMedia.stopAll(loaded.manifest.id);
        // Its media-details read thread goes with it too.
        MediaDetailsReader.forget(loaded.manifest.id);
        LOADED.remove(loaded.manifest.id);
        loaded.file.setWritable(true);
        if (loaded.file.exists() && !loaded.file.delete())
            throw new IOException("Could not delete module file");
        deleteQuietly(bakFile(loaded.file));
        deleteQuietly(new File(loaded.file.getParentFile(),
                loaded.file.getName() + ".broken"));
        clearRefused(loaded.file);
    }

    static byte[] readFile(File f) throws IOException {
        if (f.length() > NxPackage.MAX_BYTES) throw new IOException("Module file too large");
        byte[] data = new byte[(int) f.length()];
        try (FileInputStream in = new FileInputStream(f)) {
            int off = 0, n;
            while (off < data.length && (n = in.read(data, off, data.length - off)) > 0)
                off += n;
            if (off != data.length || in.read() != -1)
                throw new IOException("Module file changed while reading");
        }
        return data;
    }
}
