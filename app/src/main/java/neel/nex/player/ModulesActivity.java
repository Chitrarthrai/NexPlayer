package neel.nex.player;

import android.app.ProgressDialog;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.text.Editable;
import android.text.TextWatcher;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AlertDialog;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.util.List;
import java.util.Locale;

import neel.nex.player.modules.host.ModuleRegistry;
import neel.nex.player.modules.host.NxPackage;

/** Modules screen: Installed | Library (BI). Installed .nx
 *  modules as plain rows; the Library syncs every official
 *  module from the module repo's latest release (search,
 *  version/size/info, one-tap install/remove). Install module
 *  loads one from a file. Tapping a row opens its detail page.
 *  No placeholders. Deleting runs the module's onRemove hook
 *  first (Vault restores its files); failure keeps the module. */
public class ModulesActivity extends ThemedActivity {
    /** Intent extra: open straight into the Library tab. */
    static final String EXTRA_LIBRARY = "library";
    private static final int REQ_PICK_NX = 91;
    private LinearLayout listBox;
    private String detailId;
    /** Browse library state (8.0.6 BH/BI). */
    private boolean browseTab;
    private String libraryDetailFile;
    private String query = "";
    private ModuleLibrary.Catalog catalog;
    private boolean syncing;
    private boolean syncFailed;
    /** BJ: real sync error detail (e.g. "HTTP 403") shown
     *  with the failure line instead of being swallowed. */
    private String syncError;
    private static final java.util.concurrent.atomic.AtomicBoolean
            SYNCING = new java.util.concurrent.atomic.AtomicBoolean();
    /** One library download at a time, across rotation: a double
     *  tap must not stack downloads/dialogs. */
    private static final java.util.concurrent.atomic.AtomicBoolean
            DOWNLOADING = new java.util.concurrent.atomic.AtomicBoolean();
    private ProgressDialog deleteDialog;
    /** One delete at a time, across rotation (D13). */
    private static final java.util.concurrent.atomic.AtomicBoolean
            DELETING = new java.util.concurrent.atomic.AtomicBoolean();

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_modules);
        SecUtil.guardSensitiveWindow(getWindow());
        listBox = findViewById(R.id.modulesList);
        catalog = ModuleLibrary.lastCatalog();
        if (catalog == null) catalog = ModuleLibrary.loadCache(this);
        findViewById(R.id.tabInstalled).setOnClickListener(v -> {
            browseTab = false; libraryDetailFile = null; refresh();
        });
        findViewById(R.id.tabBrowse).setOnClickListener(v -> {
            browseTab = true; detailId = null; refresh();
            maybeSync(false);
        });
        findViewById(R.id.moduleRefresh).setOnClickListener(
                v -> maybeSync(true));
        EditText search = findViewById(R.id.moduleSearch);
        search.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence c,
                    int a, int b, int d) {}
            @Override public void onTextChanged(CharSequence c,
                    int a, int b, int d) {
                query = c == null ? "" : c.toString();
                refresh();
            }
            @Override public void afterTextChanged(Editable e) {}
        });
        findViewById(R.id.moduleAdd).setOnClickListener(v -> pickModule());
        BottomNav.attach(this, BottomNav.MODULES);
        CastHeader.attach(this, findViewById(R.id.btnCast),
                false);
        RemoteHeaderChunk.attach(this,
                findViewById(R.id.btnRemote), false);
        if (savedInstanceState != null) {
            detailId = savedInstanceState.getString("detailId");
            browseTab = savedInstanceState.getBoolean("browseTab");
            libraryDetailFile =
                    savedInstanceState.getString("libraryDetailFile");
        }
        if (getIntent() != null && getIntent()
                .getBooleanExtra(EXTRA_LIBRARY, false))
            browseTab = true;
        refresh();
        if (browseTab) maybeSync(false);
    }

    @Override protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putString("detailId", detailId);
        outState.putBoolean("browseTab", browseTab);
        outState.putString("libraryDetailFile", libraryDetailFile);
    }

    @Override protected void onDestroy() {
        if (deleteDialog != null) {
            try { deleteDialog.dismiss(); } catch (Exception ignored) {}
            deleteDialog = null;
        }
        super.onDestroy();
    }

    private boolean uiAlive() { return !isFinishing() && !isDestroyed(); }

    @Override protected void onResume() {
        super.onResume();
        CastHeader.refresh(this, findViewById(R.id.btnCast),
                false);
        RemoteHeaderChunk.refresh(this,
                findViewById(R.id.btnRemote), false);
        BottomNav.attach(this, BottomNav.MODULES);
        BottomNav.showBarAnimated(this);
        refresh();
        if (browseTab) maybeSync(false);
    }

    private float dp(float v) { return v * getResources().getDisplayMetrics().density; }

    private void refresh() {
        if (listBox == null) return;
        List<ModuleLoader.Loaded> modules = ModuleRegistry.installed(this);
        TextView sub = findViewById(R.id.modulesSubtitle);
        if (sub != null) sub.setText(getString(
                R.string.library_subtitle, modules.size()));
        boolean inDetail = detailId != null
                || libraryDetailFile != null;
        findViewById(R.id.moduleActions).setVisibility(
                !browseTab && !inDetail ? View.VISIBLE : View.GONE);
        findViewById(R.id.moduleTabs).setVisibility(
                inDetail ? View.GONE : View.VISIBLE);
        findViewById(R.id.moduleSearchRow).setVisibility(
                inDetail ? View.GONE : View.VISIBLE);
        findViewById(R.id.moduleRefresh).setVisibility(
                browseTab && !inDetail ? View.VISIBLE : View.GONE);
        styleTabs();
        updateLibraryStatus();
        listBox.removeAllViews();
        if (browseTab && libraryDetailFile != null
                && catalog != null) {
            for (ModuleLibrary.Entry e : catalog.entries) {
                if (libraryDetailFile.equals(e.fileName)) {
                    listBox.addView(libraryDetail(e, modules));
                    return;
                }
            }
            libraryDetailFile = null;
        }
        if (browseTab) { refreshBrowse(modules); return; }
        if (detailId != null) {
            for (ModuleLoader.Loaded l : modules) {
                if (detailId.equals(l.manifest.id)) {
                    listBox.addView(ModuleDetailView.build(this, l,
                            new ModuleDetailView.Actions() {
                                @Override public void open(ModuleLoader.Loaded m) {
                                    ModuleRegistry.open(ModulesActivity.this,
                                            m.manifest.id);
                                }
                                @Override public void delete(ModuleLoader.Loaded m) {
                                    confirmDelete(m);
                                }
                                @Override public void back() {
                                    detailId = null;
                                    refresh();
                                }
                            }));
                    return;
                }
            }
            detailId = null; // module gone (deleted): back to list
            findViewById(R.id.moduleActions).setVisibility(View.VISIBLE);
        }
        java.util.List<ModuleLoader.Quarantined> quarantined =
                ModuleLoader.quarantined(this);
        if (modules.isEmpty() && quarantined.isEmpty()) {
            TextView empty = new TextView(this);
            empty.setText(R.string.modules_empty);
            empty.setGravity(Gravity.CENTER);
            empty.setTextColor(Themes.color(this, R.attr.nexText2));
            empty.setTextSize(15);
            empty.setLineSpacing(0, 1.3f);
            empty.setPadding(0, (int) dp(64), 0, 0);
            listBox.addView(empty);
            return;
        }
        boolean first = true;
        boolean anyShown = false;
        for (ModuleLoader.Loaded l : modules) {
            if (!installedMatches(l, query)) continue;
            anyShown = true;
            if (!first) listBox.addView(hairline());
            first = false;
            listBox.addView(ModuleRowView.build(this, l,
                    m -> { detailId = m.manifest.id; refresh(); }));
        }
        if (!anyShown && quarantined.isEmpty()
                && !query.trim().isEmpty()) {
            listBox.addView(emptyText(
                    getString(R.string.library_no_results, query.trim())));
            return;
        }
        // M14: refused modules stay visible and deletable.
        for (ModuleLoader.Quarantined q : quarantined) {
            if (!first) listBox.addView(hairline());
            first = false;
            TextView row = new TextView(this);
            row.setText(getString(R.string.modules_quarantined_row,
                    q.file.getName(), q.reason));
            row.setTextSize(15);
            row.setTextColor(Themes.color(this, R.attr.nexText2));
            row.setPadding(0, (int) dp(14), 0, (int) dp(14));
            row.setClickable(true);
            row.setFocusable(true);
            row.setOnClickListener(v -> confirmDeleteQuarantined(q));
            listBox.addView(row);
        }
    }

    /** Installed-tab search: every token must appear in the
     *  name, short line, description, id or version. */
    private boolean installedMatches(ModuleLoader.Loaded l,
                                     String query) {
        String q = ModuleLibrary.normalize(query);
        if (q.isEmpty()) return true;
        String hay = ModuleLibrary.normalize(l.manifest.name + " "
                + ModuleRowView.shortLine(this, l) + " "
                + l.manifest.description + " " + l.manifest.id
                + " " + l.manifest.version);
        for (String token : q.split(" "))
            if (!hay.contains(token)) return false;
        return true;
    }

    private void confirmDeleteQuarantined(ModuleLoader.Quarantined q) {
        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle(R.string.modules_delete_refused_title)
                .setMessage(getString(R.string.modules_delete_refused_msg,
                        q.file.getName(), q.reason))
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.delete_button, (d, w) -> {
                    try {
                        ModuleLoader.deleteQuarantined(this, q.file);
                        toast(getString(R.string.modules_deleted_file, q.file.getName()));
                    } catch (Exception e) {
                        toast(getString(R.string.modules_delete_failed, e.getMessage()));
                    }
                    refresh();
                })
                .create();
        dialog.show();
        SecUtil.guardSensitiveWindow(dialog.getWindow());
    }

    /** Hairline between plain rows, inset to the text column
     *  (44dp tile + 14dp gap) so it never crosses the tile. */
    private View hairline() {
        View v = new View(this);
        v.setBackgroundColor(Themes.color(this, R.attr.nexDivider));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                Math.max(1, (int) dp(1)));
        lp.leftMargin = (int) dp(58);
        v.setLayoutParams(lp);
        return v;
    }

    @Override public void onBackPressed() {
        if (libraryDetailFile != null) {
            libraryDetailFile = null; refresh(); return;
        }
        if (detailId != null) { detailId = null; refresh(); return; }
        super.onBackPressed();
    }

    // ------------------------------------------------ library

    private void styleTabs() {
        TextView installed = findViewById(R.id.tabInstalled);
        TextView browse = findViewById(R.id.tabBrowse);
        if (installed == null || browse == null) return;
        installed.setBackgroundResource(browseTab
                ? android.R.color.transparent : R.drawable.btn_muted);
        browse.setBackgroundResource(browseTab
                ? R.drawable.btn_muted : android.R.color.transparent);
        installed.setTextColor(Themes.color(this, browseTab
                ? R.attr.nexText2 : R.attr.nexText));
        browse.setTextColor(Themes.color(this, browseTab
                ? R.attr.nexText : R.attr.nexText2));
    }

    private void updateLibraryStatus() {
        TextView status = findViewById(R.id.moduleLibraryStatus);
        if (status == null) return;
        if (!browseTab || libraryDetailFile != null) {
            status.setVisibility(View.GONE);
            return;
        }
        status.setVisibility(View.VISIBLE);
        if (syncing) {
            status.setText(R.string.library_syncing);
        } else if (catalog != null && catalog.syncedAt > 0) {
            String when = android.text.format.DateUtils
                    .getRelativeTimeSpanString(catalog.syncedAt,
                            System.currentTimeMillis(),
                            android.text.format.DateUtils.MINUTE_IN_MILLIS)
                    .toString();
            status.setText(syncFailed
                    ? getString(R.string.library_offline_cached, when)
                    : getString(R.string.library_updated, when));
        } else if (syncFailed) {
            status.setText(syncError == null || syncError.isEmpty()
                    ? getString(R.string.library_sync_failed)
                    : getString(R.string.library_sync_failed)
                            + " (" + syncError + ")");
        } else {
            status.setText(R.string.library_syncing);
        }
    }

    private TextView emptyText(String text) {
        TextView empty = new TextView(this);
        empty.setText(text);
        empty.setGravity(Gravity.CENTER);
        empty.setTextColor(Themes.color(this, R.attr.nexText2));
        empty.setTextSize(15);
        empty.setLineSpacing(0, 1.3f);
        empty.setPadding(0, (int) dp(64), 0, 0);
        return empty;
    }

    /** Auto-sync when Browse opens with a stale/empty catalog;
     *  the refresh button forces. One sync at a time. */
    private void maybeSync(boolean force) {
        if (!force && !ModuleLibrary.stale(catalog,
                System.currentTimeMillis())) return;
        if (!SYNCING.compareAndSet(false, true)) {
            // A sync from before rotation is still running; wait
            // for it and pick its catalog up instead of spinning
            // forever on this recreated screen.
            syncing = true;
            updateLibraryStatus();
            new Thread(() -> {
                while (SYNCING.get()) {
                    try { Thread.sleep(200); }
                    catch (InterruptedException e) { return; }
                }
                runOnUiThread(() -> {
                    syncing = false;
                    ModuleLibrary.Catalog last =
                            ModuleLibrary.lastCatalog();
                    if (last != null) {
                        catalog = last;
                        syncFailed = false;
                    }
                    if (uiAlive()) refresh();
                });
            }, "nex-module-library-wait").start();
            return;
        }
        syncing = true;
        updateLibraryStatus();
        new Thread(() -> {
            ModuleLibrary.Catalog fresh = null;
            String error = null;
            try {
                fresh = ModuleLibrary.sync(this);
            } catch (Throwable e) {
                // BJ: keep the real reason (HTTP code etc.)
                // for the status line; never swallow it.
                error = e.getMessage();
            }
            final ModuleLibrary.Catalog result = fresh;
            final String syncErr = error;
            runOnUiThread(() -> {
                SYNCING.set(false);
                syncing = false;
                if (result != null) {
                    catalog = result;
                    syncFailed = false;
                    syncError = null;
                } else {
                    syncFailed = true;
                    syncError = syncErr;
                }
                if (uiAlive()) refresh();
            });
        }, "nex-module-library-sync").start();
    }

    private void refreshBrowse(List<ModuleLoader.Loaded> modules) {
        if (catalog == null || catalog.entries.isEmpty()) {
            if (syncing || !syncFailed) {
                ProgressBar bar = new ProgressBar(this);
                LinearLayout.LayoutParams lp =
                        new LinearLayout.LayoutParams(
                                LinearLayout.LayoutParams.WRAP_CONTENT,
                                LinearLayout.LayoutParams.WRAP_CONTENT);
                lp.gravity = Gravity.CENTER_HORIZONTAL;
                lp.topMargin = (int) dp(64);
                bar.setLayoutParams(lp);
                listBox.addView(bar);
                listBox.addView(emptyText(
                        getString(R.string.library_syncing)));
            } else {
                // BJ: no duplicate failure text here — the
                // status line above already says it (with
                // the error detail); just offer the retry.
                TextView retry = new TextView(this);
                retry.setText(R.string.library_retry);
                retry.setTextSize(15);
                retry.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
                retry.setTextColor(Themes.color(this,
                        R.attr.nexAccentInk));
                retry.setGravity(Gravity.CENTER);
                retry.setPadding(0, (int) dp(64), 0, (int) dp(16));
                retry.setClickable(true);
                retry.setFocusable(true);
                retry.setOnClickListener(v -> maybeSync(true));
                listBox.addView(retry);
            }
            return;
        }
        boolean first = true;
        for (ModuleLibrary.Entry e : catalog.entries) {
            if (!ModuleLibrary.matches(e, query)) continue;
            if (!first) listBox.addView(hairline());
            first = false;
            ModuleLoader.Loaded installed =
                    ModuleLibrary.installedFor(e, modules);
            boolean update = ModuleLibrary.updateAvailable(e, installed);
            String label = installed == null
                    ? getString(R.string.library_install)
                    : update ? getString(R.string.library_update)
                    : getString(R.string.library_remove);
            listBox.addView(ModuleRowView.buildCatalog(this, e, label,
                    installed == null || update,
                    new ModuleRowView.CatalogActions() {
                        @Override public void detail(
                                ModuleLibrary.Entry entry) {
                            libraryDetailFile = entry.fileName;
                            refresh();
                        }
                        @Override public void action(
                                ModuleLibrary.Entry entry) {
                            catalogAction(entry);
                        }
                    }));
        }
        if (first) listBox.addView(emptyText(
                getString(R.string.library_no_results, query.trim())));
    }

    /** One tap: Install/Update downloads and installs;
     *  Remove goes straight to the existing delete flow
     *  (onRemove hook + its prompt, e.g. Vault restore). */
    private void catalogAction(ModuleLibrary.Entry e) {
        List<ModuleLoader.Loaded> modules =
                ModuleRegistry.installed(this);
        ModuleLoader.Loaded installed =
                ModuleLibrary.installedFor(e, modules);
        if (installed != null
                && !ModuleLibrary.updateAvailable(e, installed)) {
            confirmDelete(installed);
            return;
        }
        downloadAndInstall(e);
    }

    /** Download, inspect, install in one tap. Direct install
     *  only for a package signed with the official module key
     *  from the pinned repo — the row/detail already showed what
     *  it does. Anything else (never expected from this repo)
     *  falls back to the full consent dialog, exactly like a
     *  picked file. ModuleLoader.install re-verifies signature,
     *  reserved id, contract, host, author pin, no downgrade. */
    private void downloadAndInstall(ModuleLibrary.Entry e) {
        if (!DOWNLOADING.compareAndSet(false, true)) {
            toast(getString(R.string.modules_install_running));
            return;
        }
        ProgressDialog pd = new ProgressDialog(this);
        pd.setTitle(e.name);
        pd.setMessage(getString(R.string.library_downloading));
        pd.setProgressStyle(ProgressDialog.STYLE_HORIZONTAL);
        pd.setMax(100);
        pd.setCancelable(false);
        pd.show();
        SecUtil.guardSensitiveWindow(pd.getWindow());
        new Thread(() -> {
            try {
                byte[] bytes = ModuleLibrary.download(e,
                        (done, total) -> runOnUiThread(() -> {
                            if (total > 0) pd.setProgress(
                                    (int) (done * 100 / total));
                        }));
                NxPackage.Parsed p = ModuleLoader.inspect(bytes);
                NxPackage.Parsed old =
                        ModuleLoader.existing(this, p.manifest.id);
                boolean corrupt = ModuleLoader.existingCorrupt(
                        this, p.manifest.id);
                runOnUiThread(() -> {
                    DOWNLOADING.set(false);
                    try { pd.dismiss(); } catch (Exception ignored) {}
                    if (!uiAlive()) return;
                    if (ModuleLoader.isOfficial(p.fingerprint))
                        install(bytes, p);
                    else
                        warnAndInstall(bytes, p, old, corrupt);
                });
            } catch (Throwable ex) {
                runOnUiThread(() -> {
                    DOWNLOADING.set(false);
                    try { pd.dismiss(); } catch (Exception ignored) {}
                    if (uiAlive()) toast(getString(
                            R.string.library_download_failed,
                            ex.getMessage()));
                });
            }
        }, "nex-module-library-download").start();
    }

    /** Catalog detail: identity, version/size/needs, full info,
     *  primary Install/Update/Open, Remove inside when installed
     *  (same delete flow, onRemove hook included). */
    private View libraryDetail(ModuleLibrary.Entry e,
            List<ModuleLoader.Loaded> modules) {
        int text = Themes.color(this, R.attr.nexText);
        int text2 = Themes.color(this, R.attr.nexText2);
        ModuleLoader.Loaded installed =
                ModuleLibrary.installedFor(e, modules);
        boolean update = ModuleLibrary.updateAvailable(e, installed);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(0, (int) dp(8), 0, (int) dp(16));

        TextView back = new TextView(this);
        back.setText(R.string.module_detail_back);
        back.setTextSize(15);
        back.setTextColor(Themes.color(this, R.attr.nexAccentInk));
        back.setPadding(0, (int) dp(8), (int) dp(16), (int) dp(8));
        back.setClickable(true);
        back.setFocusable(true);
        back.setContentDescription(
                getString(R.string.module_detail_back_desc));
        back.setOnClickListener(v -> {
            libraryDetailFile = null; refresh();
        });
        root.addView(back);

        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        hlp.topMargin = (int) dp(8);
        header.setLayoutParams(hlp);
        header.addView(installed != null
                ? ModuleRowView.tile(this, installed, 56)
                : ModuleRowView.catalogTile(this, e.name, 56));
        LinearLayout titles = new LinearLayout(this);
        titles.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        tp.leftMargin = (int) dp(14);
        titles.setLayoutParams(tp);
        TextView name = new TextView(this);
        name.setText(e.name);
        name.setTextSize(20);
        name.setTextColor(text);
        name.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        titles.addView(name);
        String meta = getString(R.string.library_detail_meta,
                e.version);
        String size = ModuleLibrary.formatSize(e.size);
        if (!size.isEmpty()) meta = meta + " \u00b7 " + size;
        if (!e.needs.isEmpty()) meta = meta + "\n" + getString(
                R.string.library_needs, e.needs);
        if (installed != null) meta = meta + "\n" + getString(
                R.string.library_installed_version,
                installed.manifest.version);
        TextView metaView = new TextView(this);
        metaView.setText(meta);
        metaView.setTextSize(13);
        metaView.setTextColor(text2);
        metaView.setLineSpacing(0, 1.2f);
        titles.addView(metaView);
        header.addView(titles);
        root.addView(header);

        TextView primary = new TextView(this);
        primary.setText(installed == null
                ? getString(R.string.library_install)
                : update ? getString(R.string.library_update_to,
                        e.version)
                : getString(R.string.module_detail_open, e.name));
        primary.setTextSize(16);
        primary.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        primary.setTextColor(Themes.color(this, R.attr.nexOnAccent));
        primary.setGravity(Gravity.CENTER);
        primary.setBackgroundResource(R.drawable.btn_primary);
        primary.setClickable(true);
        primary.setFocusable(true);
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, (int) dp(52));
        plp.topMargin = (int) dp(20);
        primary.setLayoutParams(plp);
        primary.setOnClickListener(v -> {
            if (installed != null && !update)
                ModuleRegistry.open(this, installed.manifest.id);
            else downloadAndInstall(e);
        });
        root.addView(primary);

        if (!e.description.isEmpty()) {
            TextView desc = new TextView(this);
            desc.setText(e.description);
            desc.setTextSize(15);
            desc.setTextColor(text);
            desc.setLineSpacing(0, 1.25f);
            LinearLayout.LayoutParams dlp =
                    new LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT,
                            LinearLayout.LayoutParams.WRAP_CONTENT);
            dlp.topMargin = (int) dp(20);
            desc.setLayoutParams(dlp);
            root.addView(desc);
        }

        if (installed != null) {
            View divider = new View(this);
            divider.setBackgroundColor(
                    Themes.color(this, R.attr.nexDivider));
            LinearLayout.LayoutParams vlp =
                    new LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT,
                            Math.max(1, (int) dp(1)));
            vlp.topMargin = (int) dp(24);
            divider.setLayoutParams(vlp);
            root.addView(divider);
            TextView remove = new TextView(this);
            remove.setText(R.string.module_detail_delete);
            remove.setTextSize(16);
            remove.setTextColor(getColor(R.color.nex_red));
            remove.setPadding(0, (int) dp(16), (int) dp(16),
                    (int) dp(16));
            remove.setClickable(true);
            remove.setFocusable(true);
            remove.setContentDescription(getString(
                    R.string.module_detail_delete_desc, e.name));
            remove.setOnClickListener(v -> confirmDelete(installed));
            root.addView(remove);
        }
        return root;
    }

    // ------------------------------------------------ install
    private void pickModule() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("*/*");
        startActivityForResult(i, REQ_PICK_NX);
    }

    @Override protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req != REQ_PICK_NX || res != RESULT_OK || data == null
                || data.getData() == null) return;
        Uri uri = data.getData();
        new Thread(() -> {
            try {
                byte[] bytes = readAll(uri);
                NxPackage.Parsed p = ModuleLoader.inspect(bytes);
                NxPackage.Parsed old =
                        ModuleLoader.existing(this, p.manifest.id);
                boolean corrupt = ModuleLoader.existingCorrupt(
                        this, p.manifest.id);
                runOnUiThread(() -> {
                    if (uiAlive()) warnAndInstall(bytes, p, old, corrupt);
                });
            } catch (Throwable e) {
                runOnUiThread(() -> {
                    if (uiAlive())
                        toast(getString(R.string.modules_refused, e.getMessage()));
                });
            }
        }, "nex-module-inspect").start();
    }

    private byte[] readAll(Uri uri) throws Exception {
        try (InputStream in = getContentResolver().openInputStream(uri)) {
            if (in == null) throw new IllegalStateException("cannot open file");
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[64 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
                if (out.size() > NxPackage.MAX_BYTES)
                    throw new IllegalStateException("module file too large");
            }
            return out.toByteArray();
        }
    }

    private void warnAndInstall(byte[] bytes, NxPackage.Parsed p,
            NxPackage.Parsed old, boolean corruptRepair) {
        boolean official = ModuleLoader.isOfficial(p.fingerprint);
        // Verdict is the fixed dialog title, above module text;
        // AlertDialog message scrolls (H6/C1).
        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle(ModuleConsent.verdict(this, official))
                .setMessage(ModuleConsent.body(this, p, old, official, corruptRepair))
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.apk_install_install, (d, w) -> install(bytes, p))
                .create();
        dialog.show();
        SecUtil.guardSensitiveWindow(dialog.getWindow()); // C6
    }

    private void install(byte[] bytes, NxPackage.Parsed p) {
        if (!ModuleLoader.tryBeginInstall()) {
            toast(getString(R.string.modules_install_running));
            return;
        }
        new Thread(() -> {
            try {
                boolean live = ModuleLoader.install(this, bytes);
                runOnUiThread(() -> {
                    if (!uiAlive()) return;
                    toast(live ? getString(R.string.modules_installed_toast, p.manifest.name)
                            : getString(R.string.modules_updated_restart, p.manifest.name));
                    refresh();
                });
            } catch (Throwable e) {
                runOnUiThread(() -> {
                    if (uiAlive())
                        toast(getString(R.string.modules_install_failed, e.getMessage()));
                });
            } finally {
                ModuleLoader.endInstall();
            }
        }, "nex-module-install").start();
    }

    // ------------------------------------------------ delete
    private void confirmDelete(ModuleLoader.Loaded l) {
        String prompt;
        try {
            prompt = l.module.removalPrompt(this);
        } catch (Throwable t) {
            // D3: a broken module must stay deletable.
            prompt = null;
        }
        new AlertDialog.Builder(this)
                .setTitle(getString(R.string.modules_delete_title, l.manifest.name))
                .setMessage(prompt != null ? prompt
                        : getString(R.string.modules_delete_default_msg))
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.delete_button, (d, w) -> delete(l))
                .show();
    }

    private void delete(ModuleLoader.Loaded l) {
        if (!DELETING.compareAndSet(false, true)) {
            toast(getString(R.string.modules_delete_running));
            return;
        }
        ProgressDialog pd = new ProgressDialog(this);
        deleteDialog = pd;
        pd.setTitle(l.manifest.name);
        pd.setMessage(getString(R.string.modules_removing));
        pd.setProgressStyle(ProgressDialog.STYLE_HORIZONTAL);
        pd.setMax(100);
        pd.setCancelable(false);
        pd.show();
        new Thread(() -> {
            String[] err = {""};
            int[] r;
            try {
                r = l.module.onRemove(this, (done, total, mbps) -> runOnUiThread(() -> {
                    int pct = total <= 0 ? 100 : (int) (done * 100 / total);
                    pd.setProgress(pct);
                    pd.setMessage(getString(R.string.modules_restoring_progress, pct, mbps));
                }), err);
            } catch (Throwable e) {
                // D3: an Error from module code must not kill
                // this thread with the dialog up.
                r = new int[]{0, 1};
                err[0] = String.valueOf(e.getMessage());
            }
            if (r == null || r.length < 2) r = new int[]{0, 1};
            final int ok = Math.max(0, r[0]);
            final int failed = Math.max(0, r[1]);
            final String error = err[0] == null ? "" : err[0];
            runOnUiThread(() -> {
                DELETING.set(false);
                if (deleteDialog == pd) deleteDialog = null;
                try { pd.dismiss(); } catch (Exception ignored) {}
                if (!uiAlive()) {
                    // Rotated away mid-delete: onRemove already
                    // ran, so finish the file delete silently on
                    // success; on failure the module is kept and
                    // the user can retry from the new screen.
                    if (failed == 0) {
                        try {
                            ModuleLoader.deleteFile(this, l);
                            CastHostState.moduleRemoved(this, l);
                        } catch (Exception ignored) {}
                    }
                    return;
                }
                if (failed > 0) {
                    // M14: a failing onRemove must not make the
                    // module undeletable forever. Offer force
                    // delete, naming what is skipped (e.g. Vault
                    // files stay encrypted in place).
                    AlertDialog dialog = new AlertDialog.Builder(this)
                            .setTitle(R.string.modules_delete_stopped_title)
                            .setMessage(getString(R.string.modules_delete_stopped_msg, failed, error))
                            .setNegativeButton(R.string.modules_keep_module, null)
                            .setPositiveButton(R.string.modules_force_delete, (d, w) -> {
                                try {
                                    ModuleLoader.deleteFile(this, l);
                                    CastHostState.moduleRemoved(this, l);
                                    detailId = null;
                                    toast(getString(R.string.modules_deleted_restart, l.manifest.name));
                                } catch (Exception e) {
                                    toast(getString(R.string.modules_delete_failed, e.getMessage()));
                                }
                                refresh();
                            })
                            .create();
                    dialog.show();
                    SecUtil.guardSensitiveWindow(dialog.getWindow());
                    refresh();
                    return;
                }
                try {
                    ModuleLoader.deleteFile(this, l);
                    // 5.4.13: removing the Cast enabler stops
                    // the host cast session/discovery at once.
                    CastHostState.moduleRemoved(this, l);
                    detailId = null;
                    toast(ok > 0
                            ? getString(R.string.modules_deleted_restored_restart, l.manifest.name, ok)
                            : getString(R.string.modules_deleted_restart, l.manifest.name));
                } catch (Exception e) {
                    toast(getString(R.string.modules_restored_delete_failed, e.getMessage()));
                }
                refresh();
            });
        }, "nex-module-delete").start();
    }

    private void toast(String m) { Toast.makeText(this, m, Toast.LENGTH_LONG).show(); }
}
