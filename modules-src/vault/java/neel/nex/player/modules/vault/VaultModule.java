package neel.nex.player.modules.vault;

import android.app.Activity;
import android.app.ProgressDialog;
import android.content.Intent;
import android.view.View;
import android.widget.Toast;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

import neel.nex.player.modules.host.ModuleHost;
import neel.nex.player.modules.host.NexModule;

/** Private Vault module entry point, shipped inside vault.nx.
 *  The host loader instantiates this class from the .nx dex and
 *  reaches the vault only through the NexModule contract.
 *  Everything vault-specific (UI, crypto, storage, session)
 *  lives in this package; vault data stays in host private
 *  storage (files/vault + Keystore alias) so deleting the
 *  module can restore files and reinstalling sees them again. */
public final class VaultModule implements NexModule {
    private ModuleHost host;
    /** Weak: the module instance outlives its screen (host
     *  LOADED map), so a strong screen would hold the dead
     *  Activity + view tree until the next open. The root
     *  view's tag keeps the screen alive exactly as long as
     *  its Activity does. */
    private java.lang.ref.WeakReference<VaultScreen> screenRef;
    private VaultScreen screen() {
        return screenRef == null ? null : screenRef.get();
    }

    public VaultModule() {}

    @Override public void onLoad(ModuleHost host) { this.host = host; }

    @Override public View createScreen(Activity activity) {
        VaultScreen screen = new VaultScreen(activity, host);
        screenRef = new java.lang.ref.WeakReference<>(screen);
        View root = screen.buildView();
        root.setTag(screen);
        return root;
    }
    @Override public void onScreenResume() {
        VaultScreen s = screen(); if (s != null) s.onResume();
    }
    @Override public void onScreenPause() {
        VaultScreen s = screen(); if (s != null) s.onPause();
    }
    @Override public boolean onBackPressed() {
        VaultScreen s = screen();
        return s != null && s.onBackPressed();
    }
    @Override public void onActivityResult(int req, int res, Intent data) {
        VaultScreen s = screen();
        if (s != null) s.onActivityResult(req, res, data);
    }

    @Override public String itemMenuLabel() { return "Hide in Vault"; }
    @Override public void onItemMenu(Activity activity, File root, boolean isDirectory,
                                     String displayName, Runnable onDone) {
        hide(activity, root, isDirectory, displayName, onDone);
    }

    @Override public String removalPrompt(Activity activity) {
        int count;
        boolean empty;
        try {
            VaultStore store = new VaultStore(activity);
            count = store.entries().size();
            empty = store.isEmpty();
        } catch (Exception e) { count = -1; empty = false; }
        if (count == 0 && empty)
            return "The vault is empty. The module will be removed.";
        return "All " + (count > 0 ? count + " " : "")
                + "vaulted file(s) will be restored to their original "
                + "places first, then the module is deleted. "
                + (biometricUsable(activity)
                        ? "Biometric confirmation is asked before restoring. "
                        : "No biometric is enrolled, so no confirmation "
                                + "can be asked before restoring. ")
                + "If any restore fails, the module and files stay.";
    }

    /** Delete hook: restore everything first; failure keeps both
     *  module and files (host deletes the .nx only on success).
     *  B-02: restore-all is a decrypt-everything path, so it asks
     *  for the same biometric as opening the vault whenever one
     *  is available — deleting the module is no longer a
     *  fingerprint-free way out. When NO biometric is available
     *  (none enrolled / hardware gone) restore still proceeds:
     *  that is the documented anti-stranding escape hatch, and
     *  the module copy says so. The key itself is not yet
     *  auth-bound (design item, see VAPT report). */
    @Override public int[] onRemove(Activity activity, ModuleHost.Progress progress,
                                    String[] errorOut) {
        if (!new VaultStore(activity).isEmpty() && !confirmBiometric(activity)) {
            if (errorOut != null && errorOut.length > 0)
                errorOut[0] = "biometric confirmation not completed";
            return new int[]{0, 1};
        }
        int[] r = restoreAll(activity, progress, errorOut);
        if (r[1] == 0) VaultSession.lock();
        return r;
    }

    /** Block the (background) removal thread on a biometric
     *  prompt shown on the UI thread. True when confirmed, or
     *  when no biometric exists to confirm with (escape hatch
     *  above). False on cancel/error/timeout — module is kept. */
    private boolean biometricUsable(Activity activity) {
        try {
            return host != null && activity != null
                    && host.biometricAvailable(activity);
        } catch (Exception e) {
            return false;
        }
    }

    private boolean confirmBiometric(Activity activity) {
        if (host == null || activity == null) return false;
        try {
            if (!host.biometricAvailable(activity)) return true;
        } catch (Exception e) {
            return false; // unknown state: keep module, retry
        }
        final java.util.concurrent.CountDownLatch latch =
                new java.util.concurrent.CountDownLatch(1);
        final boolean[] ok = {false};
        activity.runOnUiThread(() -> {
            try {
                host.authenticateBiometric(activity,
                        "Private Vault",
                        "Confirm restoring all vault files",
                        new ModuleHost.BiometricCallback() {
                            @Override public void onSuccess() {
                                ok[0] = true; latch.countDown();
                            }
                            @Override public void onError() {
                                latch.countDown();
                            }
                        });
            } catch (Throwable t) {
                latch.countDown();
            }
        });
        try {
            return latch.await(120, java.util.concurrent.TimeUnit.SECONDS) && ok[0];
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    @Override public void lock() { VaultSession.lock(); }

    public static boolean isEmpty(Activity activity) {
        return new VaultStore(activity).isEmpty();
    }

    /** Item-menu slot: hide local file/folder, batch encrypt with
     *  real progress, originals removed only after index commit. */
    public static void hide(Activity activity, File root, boolean isDirectory,
                            String displayName, Runnable onDone) {
        ProgressDialog pd = progressDialog(activity, "Private Vault", "Encrypting\u2026");
        new Thread(() -> {
            String msg;
            try {
                List<File> files = new ArrayList<>();
                int[] skipped = {0};
                collectLocal(root, files, 0, skipped);
                if (files.isEmpty()) {
                    msg = "No files to hide";
                } else {
                    List<String> rels = new ArrayList<>();
                    for (File f : files) {
                        rels.add(isDirectory
                                ? displayName + "/" + root.toPath().relativize(f.toPath())
                                : f.getName());
                    }
                    VaultStore.Result r = new VaultStore(activity)
                            .hideBatch(files, rels, progress(activity, pd, "Encrypting"));
                    if (isDirectory && r.failed == 0 && skipped[0] == 0)
                        deleteEmptyDirs(root, 0);
                    msg = r.ok + " file(s) hidden in vault"
                            + (r.failed > 0 ? "; stopped: " + r.firstError : "")
                            + (skipped[0] > 0
                                    ? "; " + skipped[0]
                                            + " item(s) skipped (links or unreadable)"
                                    : "");
                }
            } catch (Throwable t) {
                // D4: the dialog is non-cancelable — it must come
                // down even on Error (deep tree, OOM), never strand
                // the activity until force-stop.
                msg = "Hide failed: " + t;
            }
            final String doneMsg = msg;
            activity.runOnUiThread(() -> {
                try { pd.dismiss(); } catch (Exception ignored) {}
                Toast.makeText(activity, doneMsg, Toast.LENGTH_LONG).show();
                if (onDone != null) onDone.run();
            });
        }, "nex-vault-hide").start();
    }

    /** Module-removal slot: restore all, aggregate progress. */
    public static int[] restoreAll(Activity activity, ModuleHost.Progress progress,
                                   String[] errorOut) {
        VaultStore.Result r = new VaultStore(activity).restoreAll(progress);
        if (errorOut != null && errorOut.length > 0) errorOut[0] = r.firstError;
        return new int[]{r.ok, r.failed};
    }

    // ------------------------------------------------ progress UI
    static ProgressDialog progressDialog(Activity a, String title, String message) {
        ProgressDialog pd = new ProgressDialog(a);
        pd.setTitle(title);
        pd.setMessage(message);
        pd.setProgressStyle(ProgressDialog.STYLE_HORIZONTAL);
        pd.setMax(100);
        pd.setCancelable(false);
        pd.show();
        return pd;
    }

    /** Throttled by the pipeline (~250 ms); posts to UI thread. */
    static ModuleHost.Progress progress(Activity a, ProgressDialog pd, String verb) {
        return (done, total, mbps) -> a.runOnUiThread(() -> {
            int pct = total <= 0 ? 100 : (int) (done * 100 / total);
            pd.setProgress(pct);
            pd.setMessage(String.format(Locale.US, "%s… %d%% · %.0f / %.0f MiB · %.0f MiB/s",
                    verb, pct, done / 1048576.0, total / 1048576.0, mbps));
        });
    }

    private static boolean isLink(File f) {
        try {
            return java.nio.file.Files.isSymbolicLink(f.toPath());
        } catch (Exception e) {
            return false;
        }
    }
    /** D4 caps, mirroring FolderTree: a symlink cycle is never
     *  followed (links are skipped, counted, and left in place)
     *  and depth/count are bounded so a huge tree cannot stack-
     *  overflow or build an unbounded list. */
    static final int MAX_HIDE_DEPTH = 64;
    static final int MAX_HIDE_FILES = 100000;

    private static void collectLocal(File f, List<File> out,
                                     int depth, int[] skipped) {
        if (depth > MAX_HIDE_DEPTH || out.size() >= MAX_HIDE_FILES) {
            skipped[0]++;
            return;
        }
        if (isLink(f)) { skipped[0]++; return; }
        if (f.isFile()) { out.add(f); return; }
        File[] kids = f.listFiles();
        if (kids == null) { skipped[0]++; return; }
        Arrays.sort(kids, (x, y) -> x.getName().compareToIgnoreCase(y.getName()));
        for (File k : kids) collectLocal(k, out, depth + 1, skipped);
    }
    private static void deleteEmptyDirs(File f, int depth) {
        if (depth > MAX_HIDE_DEPTH) return;
        if (isLink(f)) { f.delete(); return; }
        File[] kids = f.listFiles();
        if (kids != null) for (File k : kids)
            if (k.isDirectory() || isLink(k)) deleteEmptyDirs(k, depth + 1);
        f.delete();
    }
}
