package neel.nex.player;

import android.content.BroadcastReceiver;
import android.os.Bundle;
import android.widget.Button;
import android.widget.TextView;

import androidx.recyclerview.widget.RecyclerView;

import java.util.ArrayList;
import java.util.List;

/**
 * Folder browser — internal storage, Local Network (SMB servers/shares) and
 * SMB shares. List + grid views, local thumbnails, next-episode
 * auto-highlight, pin-to-home favourites. v8: the blurred glimpse header
 * is DELETED (it was a 140dp band that showed a black cached frame —
 * "why does it exist?" — it served no purpose the list itself does not).
 */
/** Chunk of BrowserActivity — split for size only; behavior identical to the
 *  original single file. See BrowserActivity for the assembled class. */
abstract class BrowserStateChunk extends ThemedActivity {
    protected abstract BrowserActivity selfBrowserActivity();
    // Cross-chunk declarations for state restore below
    // (implemented in later chunks / BrowserActivity).
    protected abstract void load();
    protected abstract void loadShares(final String host);
    protected abstract void updateCopyHereButton();
    protected abstract void buildPickTabs();
    protected abstract void updateBreadcrumb();
    public static final String EXTRA_MODE = "mode";
    public static final String EXTRA_URI = "uri";
    public static final String EXTRA_TITLE = "title";
    public static final String EXTRA_SMB_USER = "smb_user";
    public static final String EXTRA_SMB_PASS = "smb_pass";
    /** 4.1: set when opened from the bottom tab bar (BottomNav.VIDEOS /
     *  NETWORK) — that root screen then shows the tab bar. */
    public static final String EXTRA_TAB = "tab";
    /** 4.1: ⋮ › Play all — play this folder's next video once listed. */
    public static final String EXTRA_AUTOPLAY = "autoplay";
    /** 4.1: play this video (a credentials-free URI / path) once the
     *  folder has listed — Home's Continue watching / Recently added. */
    public static final String EXTRA_PLAY_URI = "play_uri";
    protected String playUriPending = null;
    protected boolean autoplayPending = false;
    /** v2.4-phone: launch this browser as a DESTINATION picker for
     *  a file copy (EXTRA_PICK_MODE=true). The picker navigates
     *  in-place (no new activities per folder), shows only folders,
     *  and returns the chosen folder via setResult — see
     *  EXTRA_DEST_* below. The caller starts it with
     *  startActivityForResult(REQ_PICK_DEST). */
    public static final String EXTRA_PICK_MODE = "pick_mode";
    /** 4.1 Phase 4: picker header line ("3 items · 6.0 GB") and
     *  whether it is a Move ("Move to…", "Move here"). */
    public static final String EXTRA_PICK_SUMMARY = "pick_summary";
    public static final String EXTRA_PICK_MOVE = "pick_move";
    /** 5.0.14-test module folder picker: local/internal storage
     *  only — no SMB/USB tabs, result is a plain local path in
     *  ModuleHost.EXTRA_PICKED_FOLDER. */
    public static final String EXTRA_PICK_LOCAL_ONLY = "pick_local_only";
    /** v2.4-phone: pick-mode root — the picker opens on the
     *  three-way root (Internal storage / Local Network / USB
     *  storage) instead of a folder. Pass as EXTRA_URI. */
    public static final String PICK_ROOT_URI = "nexplayer://pick-root";
    /** v2.4-phone: result extras of a picked destination folder. */
    public static final String EXTRA_DEST_URI = "dest_uri";
    public static final String EXTRA_DEST_IS_SMB = "dest_is_smb";
    public static final String EXTRA_DEST_USER = "dest_user";
    public static final String EXTRA_DEST_PASS = "dest_pass";
    public static final String EXTRA_DEST_TITLE = "dest_title";
    /** v2.4-phone: request code for the destination picker. */
    static final int REQ_PICK_DEST = 2103;

    public static final int MODE_INTERNAL = 0;
    public static final int MODE_LOCAL = 1;
    public static final int MODE_SMB = 2;
    /** v2.5.8-phone: All Videos — ONE flat list of every video
     *  under internal storage, most recent first, with search.
     *  currentUri is the storage root (the containment check in
     *  FileDeleter and the pin button's entry both read it); the
     *  videos' own folders are used for subtitle memory and
     *  external subtitles instead (see onItemClick /
     *  collectSubtitles). */
    public static final int MODE_ALL_VIDEOS = 3;
    /** 5.3: a network-source module's folder (DLNA), read-only. */
    public static final int MODE_MODULE = 4;
    /** 5.3: with MODE_MODULE, the module that lists the folder. */
    public static final String EXTRA_SOURCE_MODULE = "source_module";
    /** 5.3: with MODE_MODULE, the trail of names to this folder. */
    public static final String EXTRA_MODULE_CRUMB = "module_crumb";

    int mode;
    /** 5.3: MODE_MODULE only: the module that lists this folder. */
    String sourceModuleId;
    /** 5.3: MODE_MODULE only: "Server › Folder › …" shown under the title. */
    String moduleCrumb;

    /** 5.3: the trail for a folder opened from one whose trail is {@code parent}. */
    static String childCrumb(String parent, String name) {
        String n = name == null ? "" : name;
        return parent == null || parent.isEmpty() ? n : parent + " \u203a " + n;
    }
    String currentUri;
    String smbUser = "", smbPass = "";
    /** 4.5.0: DataWipe generation when this screen's SMB login was
     *  obtained. If the host is forgotten while this screen sits in
     *  the back stack, onResume drops the stale login + listing
     *  instead of reloading the old folder with it. */
    protected long credGen = DataWipe.generation();
    /** v1.4: APK tapped while no login was on file for its server —
     *  the sign-in dialog is showing; when it closes, install this
     *  APK with the login just typed instead of reloading the list. */
    MediaItem pendingApkItem = null;
    /** v2.4-phone: pick mode — this activity IS the destination
     *  picker for a copy. Navigation is in-place (see pickStack),
     *  only folders are shown, and the "Copy here" button returns
     *  the current folder as the destination. */
    boolean pickMode = false;
    /** 4.1 Phase 4: picker state — the storage tab shown ("internal",
     *  "usb", "smb:<host>"), Move vs Copy, the header summary, and a
     *  generation counter so a slow free-space read can't overwrite
     *  the one for the folder now shown. */
    protected String pickTab = "internal";
    protected boolean pickMove = false;
    protected boolean pickLocalOnly = false;
    protected String pickSummary = null;
    protected int freeSpaceGen = 0;
    /** v2.4-phone: pick-mode root state — the three-way root
     *  (Internal / Local Network / USB) or the USB volume list.
     *  Both are shown by loadItems() instead of a real listing. */
    boolean pickRoot = false;
    boolean pickUsbList = false;
    /** v2.4-phone: in-place navigation stack for pick mode — one
     *  entry per folder level, so Back walks up instead of
     *  finishing the picker. */
    protected final java.util.ArrayList<PickNav> pickStack = new java.util.ArrayList<>();
    /** v2.4-phone: one pick-mode navigation level. */
    protected static final class PickNav {
        final int mode;
        final String uri;
        final boolean showingShares;
        final String sharesHost;
        final boolean pickRoot;
        final boolean pickUsbList;
        final String title;
        PickNav(int m, String u, boolean s, String h, boolean r, boolean ul, String t) {
            mode = m; uri = u; showingShares = s; sharesHost = h;
            pickRoot = r; pickUsbList = ul; title = t;
        }
    }
    MediaAdapter adapter;
    ThumbnailLoader thumbs; // package-visible: ItemMenu loads sheet thumbnails
    /** 4.1: the ⋮ menu and its actions. */
    ItemMenu itemMenu;
    HistoryStore history;
    SmbClient smb; // H1: built in onCreate with Context (Prefer SMB 1)
    protected ItemSource itemSource;
    SelectionManager selection; // package-visible: SearchFilter prunes through it
    protected SearchFilter searchFilter;
    PlaybackLauncher playback; // package-visible: SelectionManager + SearchFilter reach the return flag / chip through it
    protected RecyclerView listView;
    TextView emptyView;
    boolean showingShares = false;
    /** True while the current share listing is a guest-first attempt —
     *  an auth failure on it means "ask for credentials", not "give up". */
    boolean guestFirstAttempt = false;
    String sharesHost = "";
    /** Only auto-prompt for credentials once per server, so a wrong password cannot loop dialogs. */
    boolean credPromptShown = false;
    /** v11: explicit "Sign in" action on the error screen (fix 1). */
    protected android.widget.Button btnSignIn;
    /** v13: "Details" button — shows the full diagnostics wall in a
     *  dialog (with Copy) instead of dumping it on screen. */
    protected android.widget.Button btnDetails;
    /** v13: full diagnostics text for the last failed listing, shown
     *  only behind the Details button — never on screen by default. */
    protected String lastErrorDetails;
    /** v11: true while a listing is running — progress posts go to the empty view only then. */
    protected boolean loading = false;
    /** 4.1 R4: listing generation — every load / share list / re-sort
     *  bumps it, and a result that finishes after a newer one started
     *  is dropped instead of overwriting the newer listing. */
    protected int listingGen = 0;
    /** 4.1.4: identity of the listing currently shown (mode + URI +
     *  picker/share state). A load for a DIFFERENT listing is a
     *  folder/list open and starts at the top; a reload of the SAME
     *  listing (returning from the player, rename, mark watched…)
     *  keeps the scroll position where the user left it. */
    protected String shownListingKey = null;
    /** 4.1 perf: onCreate already loads; the first onResume right
     *  after it must not start a second (network) listing. */
    protected boolean resumedOnce = false;
    /** Gesture/navigation-bar bottom inset, for the list's bottom
     *  padding on screens with no bottom bar of their own. */
    protected int navBarInset = 0;
    /** v2.0: USB mount/unmount monitor — if the volume this folder
     *  lives on is unplugged, go back Home instead of showing a
     *  dead folder. Registered in onResume, unregistered in onPause. */
    protected BroadcastReceiver usbReceiver;

    // ---- recreation state (rotation / font-scale / process death) ----
    // Selection, pending copy/delete, picker stack and search
    // used to live only in memory: rotating while the destination
    // picker was open recreated the caller with an empty
    // SelectionManager, the picker result then found no pending
    // copy and silently dropped it. State below is saved in
    // onSaveInstanceState and restored in onRestoreInstanceState,
    // which Android delivers before onActivityResult /
    // onRequestPermissionsResult, so a pending operation resumes
    // exactly as if no recreation happened. Credentials are
    // NEVER put in the Bundle: SMB logins are re-resolved from
    // the saved-login store on restore (or re-asked by the
    // existing sign-in flow when none is saved).
    private static final int MAX_SAVED_ITEMS = 2000;
    private static final int MAX_SAVED_PICK_STACK = 64;

    @Override protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putInt("bs_mode", mode);
        out.putString("bs_uri", currentUri);
        out.putBoolean("bs_showingShares", showingShares);
        out.putString("bs_sharesHost", sharesHost);
        out.putString("bs_sourceModule", sourceModuleId);
        out.putString("bs_moduleCrumb", moduleCrumb);
        try {
            android.widget.TextView tv = findViewById(R.id.tvTitle);
            if (tv != null) out.putString("bs_title",
                    tv.getText() == null ? "" : tv.getText().toString());
        } catch (Exception ignored) {}
        out.putBoolean("bs_pickMode", pickMode);
        if (pickMode) {
            out.putString("bs_pickTab", pickTab);
            out.putBoolean("bs_pickMove", pickMove);
            out.putBoolean("bs_pickLocalOnly", pickLocalOnly);
            out.putString("bs_pickSummary", pickSummary);
            out.putBoolean("bs_pickRoot", pickRoot);
            out.putBoolean("bs_pickUsbList", pickUsbList);
            int from = Math.max(0, pickStack.size() - MAX_SAVED_PICK_STACK);
            int n = pickStack.size() - from;
            int[] modes = new int[n];
            boolean[] shares = new boolean[n];
            boolean[] roots = new boolean[n];
            boolean[] usbs = new boolean[n];
            ArrayList<String> uris = new ArrayList<>();
            ArrayList<String> hosts = new ArrayList<>();
            ArrayList<String> titles = new ArrayList<>();
            for (int i = 0; i < n; i++) {
                PickNav nav = pickStack.get(from + i);
                modes[i] = nav.mode;
                shares[i] = nav.showingShares;
                roots[i] = nav.pickRoot;
                usbs[i] = nav.pickUsbList;
                uris.add(nav.uri);
                hosts.add(nav.sharesHost);
                titles.add(nav.title);
            }
            out.putIntArray("bs_pickModes", modes);
            out.putBooleanArray("bs_pickShares", shares);
            out.putBooleanArray("bs_pickRoots", roots);
            out.putBooleanArray("bs_pickUsbs", usbs);
            out.putStringArrayList("bs_pickUris", uris);
            out.putStringArrayList("bs_pickHosts", hosts);
            out.putStringArrayList("bs_pickTitles", titles);
        }
        if (searchFilter != null) {
            out.putString("bs_searchQuery", searchFilter.searchQuery);
            out.putInt("bs_searchFilter", searchFilter.filter);
        }
        if (selection != null) {
            out.putBoolean("bs_selectionMode", selection.selectionMode);
            ArrayList<String> sel = new ArrayList<>();
            for (String uri : selection.selectedUris) {
                if (sel.size() >= MAX_SAVED_ITEMS) break;
                sel.add(uri);
            }
            out.putStringArrayList("bs_selected", sel);
            // Pending operations waiting on the picker or a
            // permission resume after recreation. One waiting on
            // a sign-in dialog does not: the dialog is gone, and
            // resurrecting it could fire on a later unrelated
            // sign-in. The restored selection lets the user redo
            // it in two taps. Oversize pendings are not saved
            // either — a truncated copy/move/delete subset must
            // never run silently.
            if (!selection.pendingCopyNeedsSignIn
                    && !selection.pendingCopyBatchNeedsSignIn) {
                saveItems(out, "bs_pcopy", selection.pendingCopyItems);
                saveItems(out, "bs_pcopy1", selection.pendingCopyItem == null
                        ? null : java.util.Collections.singletonList(
                                selection.pendingCopyItem));
                out.putBoolean("bs_pcopyMove", selection.pendingIsMove);
                out.putString("bs_pcopyDest", selection.pendingCopyDestUri);
                out.putBoolean("bs_pcopyDestSmb", selection.pendingCopyDestIsSmb);
                out.putString("bs_pcopyDestTitle", selection.pendingCopyDestTitle);
            }
            if (!selection.pendingDeleteNeedsSignIn) {
                saveItems(out, "bs_pdel1", selection.pendingDeleteItem == null
                        ? null : java.util.Collections.singletonList(
                                selection.pendingDeleteItem));
            }
            if (!selection.pendingDeleteBatchNeedsSignIn) {
                saveItems(out, "bs_pdel", selection.pendingDeleteItems);
            }
        }
    }

    private static void saveItems(Bundle out, String key, List<MediaItem> items) {
        if (items == null || items.isEmpty() || items.size() > MAX_SAVED_ITEMS)
            return;
        ArrayList<String> names = new ArrayList<>(), uris = new ArrayList<>();
        ArrayList<String> kinds = new ArrayList<>(), badges = new ArrayList<>();
        ArrayList<String> srcIds = new ArrayList<>(), rowIds = new ArrayList<>();
        ArrayList<String> subs = new ArrayList<>();
        boolean[] dirs = new boolean[items.size()];
        boolean[] smbs = new boolean[items.size()];
        long[] sizes = new long[items.size()];
        for (int i = 0; i < items.size(); i++) {
            MediaItem it = items.get(i);
            names.add(it.name); uris.add(it.uri);
            kinds.add(it.kind); badges.add(it.moduleBadge);
            srcIds.add(it.sourceModuleId); rowIds.add(it.sourceRowId);
            subs.add(it.subLine);
            dirs[i] = it.isDirectory; smbs[i] = it.isSmb; sizes[i] = it.size;
        }
        out.putStringArrayList(key + "_names", names);
        out.putStringArrayList(key + "_uris", uris);
        out.putStringArrayList(key + "_kinds", kinds);
        out.putStringArrayList(key + "_badges", badges);
        out.putStringArrayList(key + "_srcIds", srcIds);
        out.putStringArrayList(key + "_rowIds", rowIds);
        out.putStringArrayList(key + "_subs", subs);
        out.putBooleanArray(key + "_dirs", dirs);
        out.putBooleanArray(key + "_smbs", smbs);
        out.putLongArray(key + "_sizes", sizes);
    }

    private static List<MediaItem> restoreItems(Bundle in, String key) {
        ArrayList<String> uris = in.getStringArrayList(key + "_uris");
        if (uris == null || uris.isEmpty()) return null;
        ArrayList<String> names = in.getStringArrayList(key + "_names");
        ArrayList<String> kinds = in.getStringArrayList(key + "_kinds");
        ArrayList<String> badges = in.getStringArrayList(key + "_badges");
        ArrayList<String> srcIds = in.getStringArrayList(key + "_srcIds");
        ArrayList<String> rowIds = in.getStringArrayList(key + "_rowIds");
        ArrayList<String> subs = in.getStringArrayList(key + "_subs");
        boolean[] dirs = in.getBooleanArray(key + "_dirs");
        boolean[] smbs = in.getBooleanArray(key + "_smbs");
        long[] sizes = in.getLongArray(key + "_sizes");
        List<MediaItem> out = new ArrayList<>();
        for (int i = 0; i < uris.size(); i++) {
            MediaItem it = new MediaItem(
                    names != null && i < names.size() ? names.get(i) : "",
                    uris.get(i),
                    dirs != null && i < dirs.length && dirs[i],
                    smbs != null && i < smbs.length && smbs[i],
                    sizes != null && i < sizes.length ? sizes[i] : 0);
            if (kinds != null && i < kinds.size()) it.kind = kinds.get(i);
            if (badges != null && i < badges.size()) it.moduleBadge = badges.get(i);
            if (srcIds != null && i < srcIds.size()) it.sourceModuleId = srcIds.get(i);
            if (rowIds != null && i < rowIds.size()) it.sourceRowId = rowIds.get(i);
            if (subs != null && i < subs.size()) it.subLine = subs.get(i);
            out.add(it);
        }
        return out;
    }

    /** Re-resolve a saved SMB login for a host; "" when none. */
    private String[] savedCreds(String host) {
        if (host == null || host.isEmpty()) return new String[]{"", ""};
        String[] saved = new Prefs(this).credsFor(host);
        return saved == null ? new String[]{"", ""} : saved;
    }

    @Override protected void onRestoreInstanceState(Bundle in) {
        super.onRestoreInstanceState(in);
        if (in == null || selection == null) return;
        // Selection + search first: the listing load started in
        // onCreate prunes/applies against these when it lands.
        ArrayList<String> sel = in.getStringArrayList("bs_selected");
        if (sel != null && !sel.isEmpty()) {
            selection.selectedUris.clear();
            selection.selectedUris.addAll(sel);
            selection.selectionMode = in.getBoolean("bs_selectionMode", true);
            if (adapter != null) adapter.setSelectedUris(selection.selectedUris);
            selection.updateSelectionBar();
        }
        if (searchFilter != null && in.containsKey("bs_searchQuery")) {
            searchFilter.filter = in.getInt("bs_searchFilter", SearchFilter.FILTER_ALL);
            searchFilter.bindChips();
            String q = in.getString("bs_searchQuery", "");
            android.widget.EditText et = findViewById(R.id.etSearch);
            if (et != null && !q.equals(et.getText().toString())) {
                et.setText(q); // TextWatcher re-applies the filter
            } else {
                searchFilter.searchQuery = q;
                searchFilter.applySearchFilter();
            }
        }
        // Pending copy/delete (picker / permission resume).
        List<MediaItem> pcopy = restoreItems(in, "bs_pcopy");
        List<MediaItem> pcopy1 = restoreItems(in, "bs_pcopy1");
        if (pcopy != null || pcopy1 != null) {
            selection.pendingCopyItems = pcopy;
            selection.pendingCopyItem = pcopy1 == null ? null : pcopy1.get(0);
            selection.pendingIsMove = in.getBoolean("bs_pcopyMove", false);
            selection.pendingCopyDestUri = in.getString("bs_pcopyDest");
            selection.pendingCopyDestIsSmb = in.getBoolean("bs_pcopyDestSmb", false);
            selection.pendingCopyDestTitle = in.getString("bs_pcopyDestTitle", "");
            String srcHost = SmbClient.hostOf(currentUri);
            if ((srcHost == null || srcHost.isEmpty()) && pcopy != null)
                srcHost = SmbClient.hostOf(pcopy.get(0).uri);
            String[] src = savedCreds(srcHost);
            selection.pendingCopySrcUser = src[0];
            selection.pendingCopySrcPass = src[1];
            String[] dest = selection.pendingCopyDestIsSmb
                    ? savedCreds(SmbClient.hostOf(selection.pendingCopyDestUri))
                    : new String[]{"", ""};
            selection.pendingCopyDestUser = dest[0];
            selection.pendingCopyDestPass = dest[1];
        }
        List<MediaItem> pdel = restoreItems(in, "bs_pdel");
        List<MediaItem> pdel1 = restoreItems(in, "bs_pdel1");
        if (pdel != null) selection.pendingDeleteItems = pdel;
        if (pdel1 != null) selection.pendingDeleteItem = pdel1.get(0);
        // Folder / picker position.
        boolean savedPick = in.getBoolean("bs_pickMode", false);
        int savedMode = in.getInt("bs_mode", mode);
        String savedUri = in.getString("bs_uri");
        boolean savedShares = in.getBoolean("bs_showingShares", false);
        String savedSharesHost = in.getString("bs_sharesHost", "");
        if (savedPick && pickMode) {
            pickTab = in.getString("bs_pickTab", pickTab);
            pickMove = in.getBoolean("bs_pickMove", pickMove);
            pickLocalOnly = in.getBoolean("bs_pickLocalOnly", pickLocalOnly);
            pickSummary = in.getString("bs_pickSummary", pickSummary);
            pickRoot = in.getBoolean("bs_pickRoot", false);
            pickUsbList = in.getBoolean("bs_pickUsbList", false);
            mode = savedMode;
            currentUri = savedUri;
            showingShares = savedShares;
            sharesHost = savedSharesHost == null ? "" : savedSharesHost;
            pickStack.clear();
            int[] modes = in.getIntArray("bs_pickModes");
            ArrayList<String> uris = in.getStringArrayList("bs_pickUris");
            if (modes != null && uris != null) {
                boolean[] shares = in.getBooleanArray("bs_pickShares");
                boolean[] roots = in.getBooleanArray("bs_pickRoots");
                boolean[] usbs = in.getBooleanArray("bs_pickUsbs");
                ArrayList<String> hosts = in.getStringArrayList("bs_pickHosts");
                ArrayList<String> titles = in.getStringArrayList("bs_pickTitles");
                for (int i = 0; i < modes.length && i < uris.size(); i++) {
                    pickStack.add(new PickNav(modes[i], uris.get(i),
                            shares != null && i < shares.length && shares[i],
                            hosts != null && i < hosts.size() ? hosts.get(i) : "",
                            roots != null && i < roots.length && roots[i],
                            usbs != null && i < usbs.length && usbs[i],
                            titles != null && i < titles.size() ? titles.get(i) : ""));
                }
            }
            // Destination login re-resolved, never restored from
            // the Bundle; no saved login = guest attempt, which
            // offers sign-in on auth failure as a first connect.
            String host = showingShares ? sharesHost : SmbClient.hostOf(currentUri);
            if (host != null && !host.isEmpty()) {
                String[] saved = savedCreds(host);
                smbUser = saved[0]; smbPass = saved[1];
                guestFirstAttempt = saved[0].isEmpty();
                credPromptShown = false;
                if (adapter != null) adapter.setSmbCreds(smbUser, smbPass);
            }
            buildPickTabs();
            if (adapter != null)
                adapter.setPickKind(showingShares ? "share"
                        : pickUsbList ? "drive" : "");
            updateCopyHereButton();
            if (showingShares) loadShares(sharesHost); else load();
        } else if (savedMode != mode || savedShares != showingShares
                || (savedUri != null && !savedUri.equals(currentUri))) {
            mode = savedMode;
            currentUri = savedUri;
            showingShares = savedShares;
            sharesHost = savedSharesHost == null ? "" : savedSharesHost;
            sourceModuleId = in.getString("bs_sourceModule", sourceModuleId);
            moduleCrumb = in.getString("bs_moduleCrumb", moduleCrumb);
            String title = in.getString("bs_title");
            if (title != null) {
                android.widget.TextView tv = findViewById(R.id.tvTitle);
                if (tv != null) tv.setText(title);
            }
            shownListingKey = null;
            updateBreadcrumb();
            if (showingShares) loadShares(sharesHost); else load();
        }
    }
}
