package neel.nex.player;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.InputFilter;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Remote page 1: the paired-TV list, the Add-TV sheet
 * (discovery: "Searching…" then TVs as they are found, plus a
 * manual-IP fallback), and the pairing-code dialog (waiting
 * state, then six code boxes + Cancel/Pair, Google-TV shaped in
 * NexPlayer theme colours). Tapping a saved TV opens the remote
 * page via the host; long-press opens its menu (Wake-on-LAN
 * MAC entry, Remove). Pairing success
 * saves the TV (RemoteStoreChunk) and returns to this list.
 * Discovery runs only while the Add sheet is open.
 */
final class RemoteListChunk {

    /** Shown whenever a TV has no real name. The host/IP is
     *  never displayed anywhere in this UI. */
    private static final String GENERIC_NAME = "Android TV";

    /** Display name with the IP stripped out: empty, missing,
     *  equal to the host, or a bare IPv4 address (e.g. saved by
     *  an older manual-IP pairing) all become the generic name. */
    static String displayName(String name, String hostAddr) {
        // Sanitise + cap whatever arrived (mDNS/store) before
        // it reaches a row, dialog or saved record (VAPT L7).
        String n = RemoteStoreChunk.sanitizeName(name);
        if (n.isEmpty() || n.equals(hostAddr) || isIpv4(n)) {
            return GENERIC_NAME;
        }
        return n;
    }

    private static boolean isIpv4(String n) {
        String[] parts = n.split("\\.", -1);
        if (parts.length != 4) return false;
        for (String part : parts) {
            if (part.isEmpty() || part.length() > 3) return false;
            for (int i = 0; i < part.length(); i++) {
                if (!Character.isDigit(part.charAt(i))) return false;
            }
        }
        return true;
    }

    interface Host {
        RemoteUiChunk.Controller controller();
        void openRemote(RemoteStoreChunk.Tv tv);
        /** I: list-row Power, same action as pad Power. */
        default boolean powerTv(RemoteStoreChunk.Tv tv) { return false; }
        void onTvRemoved(String host);
    }

    private final Activity a;
    private final Host host;
    private final LinearLayout list;
    private final View empty;

    private Dialog addSheet;
    private LinearLayout addList;
    private TextView addEmpty;
    private TextView addStatus;
    private View addSpinner;
    private final Map<String, String> found = new LinkedHashMap<>();

    private AlertDialog pairDialog;
    // A17: every dialog this chunk shows, dismissed by
    // closeAll() so none leaks past the activity.
    private final java.util.Set<Dialog> openDialogs =
            new java.util.HashSet<>();
    // A25: last store snapshot (loaded off-main); click
    // paths read this instead of decrypting on main.
    private volatile java.util.List<RemoteStoreChunk.Tv>
            savedCache = new java.util.ArrayList<>();
    private int refreshGen;
    private String pairingName;
    private String pairingHost;
    private boolean codeReady;
    private boolean pairSubmitting;
    private boolean pairRetryArmed;
    private long pairingSecretGen;
    // Debounced Add-sheet rebuilds (VAPT M4).
    private final Handler main = new Handler(Looper.getMainLooper());
    private boolean rebuildQueued;
    private final Runnable rebuildFoundRunnable = new Runnable() {
        @Override public void run() {
            rebuildQueued = false;
            rebuildFound();
        }
    };

    RemoteListChunk(Activity activity, Host host) {
        this.a = activity;
        this.host = host;
        list = a.findViewById(R.id.remoteTvList);
        empty = a.findViewById(R.id.remoteEmpty);
        a.findViewById(R.id.remoteAddTv).setOnClickListener(
                new View.OnClickListener() {
                    @Override public void onClick(View v) { showAddSheet(); }
                });
    }

    /** Track a dialog for closeAll() (A17). */
    private <T extends Dialog> T track(T d) {
        openDialogs.add(d);
        d.setOnDismissListener(dialog -> openDialogs.remove(d));
        return d;
    }

    /** Rebuilds the saved-TV rows. The sealed-store decrypt
     *  runs off-main (A25); rows post back generation-guarded
     *  so a stale load never overwrites a newer refresh. */
    void refresh() {
        final int gen = ++refreshGen;
        Thread t = new Thread(new Runnable() {
            @Override public void run() {
                final java.util.List<RemoteStoreChunk.Tv> tvs =
                        RemoteStoreChunk.list(a);
                main.post(new Runnable() {
                    @Override public void run() {
                        if (gen != refreshGen) return;
                        savedCache = tvs;
                        rebuildRows(tvs);
                    }
                });
            }
        }, "nexplayer-remote-list");
        t.setDaemon(true);
        t.start();
    }

    private void rebuildRows(
            java.util.List<RemoteStoreChunk.Tv> tvs) {
        list.removeAllViews();
        empty.setVisibility(tvs.isEmpty() ? View.VISIBLE : View.GONE);
        for (final RemoteStoreChunk.Tv tv : tvs) {
            String name = displayName(tv.name, tv.host);
            View row = tvRow(name, tv);
            row.setContentDescription(
                    a.getString(R.string.remote_tv_row_desc, name));
            row.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    host.openRemote(tv);
                }
            });
            row.setOnLongClickListener(new View.OnLongClickListener() {
                @Override public boolean onLongClick(View v) {
                    showTvMenu(tv);
                    return true;
                }
            });
            list.addView(row);
        }
    }

    private View tvRow(String name, RemoteStoreChunk.Tv powerTv) {
        View row = LayoutInflater.from(a)
                .inflate(R.layout.item_remote_tv, list, false);
        ((TextView) row.findViewById(R.id.remoteTvName)).setText(name);
        if (powerTv != null) {
            row.findViewById(R.id.remoteTvChevron)
                    .setVisibility(View.GONE);
            View power = row.findViewById(R.id.remoteTvPower);
            power.setVisibility(View.VISIBLE);
            power.setOnClickListener(v -> {
                // Fade feedback, fixed icon (A/I).
                v.animate().cancel();
                v.setAlpha(0.3f);
                v.animate().alpha(1f).setDuration(260L).start();
                if (host.powerTv(powerTv)) {
                    v.performHapticFeedback(android.view
                            .HapticFeedbackConstants.VIRTUAL_KEY);
                }
            });
        }
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = Math.round(10f
                * a.getResources().getDisplayMetrics().density);
        row.setLayoutParams(lp);
        return row;
    }

    /** Long-press menu for a saved TV (existing dialog style,
     *  no new layout): Wake-on-LAN MAC entry or Remove. */
    private void showTvMenu(final RemoteStoreChunk.Tv tv) {
        track(new AlertDialog.Builder(a)
                .setTitle(displayName(tv.name, tv.host))
                .setItems(new CharSequence[]{
                        a.getString(R.string.remote_tv_menu_mac),
                        a.getString(R.string.remote_pair_again_menu),
                        a.getString(R.string.remote_forget)},
                        (d, which) -> {
                            if (which == 0) showMacEntry(tv);
                            else if (which == 1) beginRepair(tv);
                            else confirmForget(tv);
                        })
                .create()).show();
    }

    /**
     * Manual Wake-on-LAN MAC entry. Manual is the only honest
     * route: Android blocks ARP/neighbour reads for apps and
     * the mDNS TXT address is Bluetooth, not the NIC MAC
     * (RemoteWakeChunk). Empty clears. Invalid input keeps the
     * dialog open with the error shown.
     */
    private void showMacEntry(final RemoteStoreChunk.Tv tv) {
        final EditText input = new EditText(a);
        input.setHint(R.string.remote_mac_hint);
        input.setText(tv.mac);
        input.setSelection(input.getText().length());
        input.setSingleLine(true);
        input.setSaveEnabled(false);
        input.setInputType(android.text.InputType.TYPE_CLASS_TEXT
                | android.text.InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS);
        int pad = Math.round(20f
                * a.getResources().getDisplayMetrics().density);
        android.widget.FrameLayout wrap =
                new android.widget.FrameLayout(a);
        wrap.setPadding(pad, pad / 2, pad, 0);
        wrap.addView(input);
        final AlertDialog d = new AlertDialog.Builder(a)
                .setTitle(a.getString(R.string.remote_mac_title,
                        displayName(tv.name, tv.host)))
                .setMessage(R.string.remote_mac_note)
                .setView(wrap)
                .setNegativeButton(R.string.remote_cancel, null)
                .setPositiveButton(android.R.string.ok, null)
                .create();
        track(d);
        d.show();
        d.getButton(AlertDialog.BUTTON_POSITIVE)
                .setOnClickListener(v -> {
                    String text = input.getText().toString().trim();
                    if (!text.isEmpty()
                            && RemoteWakeChunk.parseMac(text) == null) {
                        input.setError(a.getString(
                                R.string.remote_mac_bad));
                        return; // stay open, nothing saved
                    }
                    boolean ok = RemoteStoreChunk.setMac(a, tv.host, text);
                    Toast.makeText(a, ok
                                    ? a.getString(text.isEmpty()
                                            ? R.string.remote_mac_cleared
                                            : R.string.remote_mac_saved)
                                    : a.getString(
                                            R.string.remote_save_failed),
                            Toast.LENGTH_SHORT).show();
                    if (ok) {
                        d.dismiss();
                        refresh();
                    }
                });
        focusWithKeyboard(input);
    }

    private void confirmForget(final RemoteStoreChunk.Tv tv) {
        track(new AlertDialog.Builder(a)
                .setTitle(a.getString(R.string.remote_forget_title,
                        displayName(tv.name, tv.host)))
                .setMessage(R.string.remote_forget_note)
                .setNegativeButton(R.string.remote_cancel, null)
                .setPositiveButton(R.string.remote_forget,
                        (d, w) -> {
                            boolean removed = RemoteStoreChunk
                                    .remove(a, tv.host);
                            if (!removed) {
                                Toast.makeText(a,
                                        R.string.remote_save_failed,
                                        Toast.LENGTH_SHORT).show();
                                return;
                            }
                            host.onTvRemoved(tv.host);
                            refresh();
                        })
                .create()).show();
    }

    // ---- Add-TV sheet / discovery ------------------------------

    private void showAddSheet() {
        found.clear();
        final Dialog d = new Dialog(a, R.style.NexSheet);
        View root = LayoutInflater.from(d.getContext())
                .inflate(R.layout.sheet_remote_add, null);
        d.setContentView(root);
        Window w = d.getWindow();
        if (w != null) {
            w.setLayout(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            w.setGravity(Gravity.BOTTOM);
        }
        addSheet = d;
        addList = root.findViewById(R.id.remoteAddList);
        addEmpty = root.findViewById(R.id.remoteAddEmpty);
        addStatus = root.findViewById(R.id.remoteAddStatus);
        addSpinner = root.findViewById(R.id.remoteAddSpinner);
        addStatus.setText(R.string.remote_searching);
        addSpinner.setVisibility(View.VISIBLE);
        addEmpty.setVisibility(View.VISIBLE);
        root.findViewById(R.id.remoteManualIp).setOnClickListener(
                new View.OnClickListener() {
                    @Override public void onClick(View v) {
                        showManualIp();
                    }
                });
        openDialogs.add(d);
        d.setOnDismissListener(dialog -> {
            openDialogs.remove(d);
            host.controller().stopDiscovery();
            main.removeCallbacks(rebuildFoundRunnable);
            rebuildQueued = false;
            found.clear();
            if (addSheet == d) addSheet = null;
        });
        d.show();
        host.controller().startDiscovery();
    }

    /** Discovery callbacks, forwarded by the activity listener. */
    void onTvFound(String name, String hostAddr) {
        if (addSheet == null || !addSheet.isShowing()) return;
        if (hostAddr == null) return;
        if (!found.containsKey(hostAddr)
                && found.size() >= RemoteStoreChunk.MAX_TVS) {
            return;
        }
        found.put(hostAddr, RemoteStoreChunk.sanitizeName(name));
        if (addStatus != null) {
            addStatus.setText(R.string.remote_searching);
        }
        if (addSpinner != null) {
            addSpinner.setVisibility(View.VISIBLE);
        }
        queueRebuildFound();
    }

    void onTvLost(String name, String hostAddr) {
        if (found.remove(hostAddr) != null) queueRebuildFound();
    }

    /** One rebuild per burst, not one per arrival (VAPT M4):
     *  rebuildFound is O(n) view inflation. */
    private void queueRebuildFound() {
        if (rebuildQueued) return;
        rebuildQueued = true;
        main.postDelayed(rebuildFoundRunnable, 150L);
    }

    void onDiscoveryFailed(String message) {
        if (addSheet == null || !addSheet.isShowing()) return;
        addSpinner.setVisibility(View.GONE);
        addStatus.setText(message);
    }

    private void rebuildFound() {
        if (addList == null) return;
        addList.removeAllViews();
        addEmpty.setVisibility(found.isEmpty() ? View.VISIBLE : View.GONE);
        // Duplicate advertised names (VAPT L7): identical rows
        // invite pairing the wrong/spoofed TV, so repeats get
        // an ordinal. The saved name stays the clean one; the
        // pin still decides identity after pairing.
        java.util.Map<String, Integer> nameCounts =
                new java.util.HashMap<>();
        for (Map.Entry<String, String> e : found.entrySet()) {
            String n = displayName(e.getValue(), e.getKey());
            Integer count = nameCounts.get(n);
            nameCounts.put(n, count == null ? 1 : count + 1);
        }
        java.util.Map<String, Integer> nameSeen =
                new java.util.HashMap<>();
        for (Map.Entry<String, String> e : found.entrySet()) {
            final String hostAddr = e.getKey();
            final String name = displayName(e.getValue(), hostAddr);
            Integer seen = nameSeen.get(name);
            int ordinal = seen == null ? 1 : seen + 1;
            nameSeen.put(name, ordinal);
            String rowName = nameCounts.get(name) > 1
                    ? name + " (" + ordinal + ")" : name;
            View row = tvRow(rowName, null);
            row.setContentDescription(rowName);
            row.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    RemoteStoreChunk.Tv saved = savedFor(hostAddr);
                    if (saved != null) {
                        dismissAddSheet();
                        host.openRemote(saved);
                    } else {
                        showPairing(name, hostAddr);
                    }
                }
            });
            addList.addView(row);
        }
    }

    private RemoteStoreChunk.Tv savedFor(String hostAddr) {
        // Cache only (A25): no sealed decrypt on the click.
        for (RemoteStoreChunk.Tv tv : savedCache) {
            if (tv.host.equals(hostAddr)) return tv;
        }
        return null;
    }

    private void dismissAddSheet() {
        if (addSheet != null) addSheet.dismiss();
    }

    // ---- manual IP ---------------------------------------------

    private void showManualIp() {
        View root = LayoutInflater.from(a)
                .inflate(R.layout.dialog_remote_manual_ip, null);
        final AlertDialog d = track(
                new AlertDialog.Builder(a).setView(root).create());
        styleDialogWindow(d);
        final EditText input = root.findViewById(R.id.remoteManualIpInput);
        input.setSaveEnabled(false);
        // Digits and dots only (typing + paste); the layout's
        // textUri inputType is what lets every dot through —
        // numberDecimal refused the 2nd/3rd dot (A20).
        input.setKeyListener(android.text.method.DigitsKeyListener
                .getInstance("0123456789."));
        final TextView error = root.findViewById(R.id.remoteManualIpError);
        root.findViewById(R.id.remoteManualIpCancel).setOnClickListener(
                v -> d.dismiss());
        View.OnClickListener go = new View.OnClickListener() {
            @Override public void onClick(View v) {
                String hostAddr = input.getText().toString().trim();
                // Private LAN only — the same gate every connect
                // enforces; a public address never gets paired.
                if (!LanMedia.isPrivateV4(hostAddr)) {
                    error.setText(R.string.remote_manual_ip_bad);
                    error.setVisibility(View.VISIBLE);
                    return;
                }
                d.dismiss();
                RemoteStoreChunk.Tv saved = savedFor(hostAddr);
                if (saved != null) {
                    dismissAddSheet();
                    host.openRemote(saved);
                } else {
                    // Generic name: the typed IP is never
                    // shown back or saved as the TV's name.
                    showPairing(GENERIC_NAME, hostAddr);
                }
            }
        };
        root.findViewById(R.id.remoteManualIpGo).setOnClickListener(go);
        input.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_DONE) {
                go.onClick(v);
                return true;
            }
            return false;
        });
        d.show();
        focusWithKeyboard(input);
    }

    // ---- pairing dialog ----------------------------------------

    /** Re-pair a saved TV in place (pin mismatch / user
     *  request): bypasses the saved-host shortcut that would
     *  otherwise just reopen the dead pad. Success replaces
     *  name+pin by host and keeps the saved MAC. */
    void beginRepair(RemoteStoreChunk.Tv tv) {
        if (tv == null) return;
        dismissAddSheet();
        showPairing(displayName(tv.name, tv.host), tv.host);
    }

    private void showPairing(String name, String hostAddr) {
        pairingName = displayName(name, hostAddr);
        pairingHost = hostAddr;
        pairingSecretGen = RemoteIdentityChunk.generation();
        codeReady = false;
        View root = LayoutInflater.from(a)
                .inflate(R.layout.dialog_remote_pair, null);
        final AlertDialog d = new AlertDialog.Builder(a).setView(root).create();
        styleDialogWindow(d);
        pairDialog = d;
        openDialogs.add(d);
        ((TextView) root.findViewById(R.id.remotePairNote)).setText(
                a.getString(R.string.remote_pair_note, pairingName));
        final View waiting = root.findViewById(R.id.remotePairWaiting);
        final View codeArea = root.findViewById(R.id.remotePairCodeArea);
        final TextView error = root.findViewById(R.id.remotePairError);
        final EditText input = root.findViewById(R.id.remoteCodeInput);
        // The pairing code is a secret: no saved state, no
        // personalized learning, private IME (VAPT M5).
        input.setSaveEnabled(false);
        input.setPrivateImeOptions("nm");
        input.setImeOptions(input.getImeOptions()
                | EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        final TextView confirm = root.findViewById(R.id.remotePairConfirm);
        final TextView[] boxes = new TextView[6];
        int[] boxIds = {R.id.remoteCode0, R.id.remoteCode1, R.id.remoteCode2,
                R.id.remoteCode3, R.id.remoteCode4, R.id.remoteCode5};
        for (int i = 0; i < 6; i++) boxes[i] = root.findViewById(boxIds[i]);
        confirm.setAlpha(0.4f);
        confirm.setEnabled(false);

        // Strip-then-cap (A31): a pasted "AB CD EF" must not
        // lose characters to the length filter before the
        // watcher strips separators. The watcher caps the
        // cleaned code at 6.
        input.setFilters(new InputFilter[]{new InputFilter.LengthFilter(32)});
        input.addTextChangedListener(new TextWatcher() {
            private boolean rewriting;
            @Override public void beforeTextChanged(CharSequence s,
                    int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s,
                    int start, int before, int count) {}
            @Override public void afterTextChanged(Editable s) {
                if (rewriting) return;
                String clean = s.toString().toUpperCase(Locale.ROOT)
                        .replaceAll("[^0-9A-F]", "");
                if (clean.length() > 6) clean = clean.substring(0, 6);
                if (!clean.equals(s.toString())) {
                    rewriting = true;
                    s.replace(0, s.length(), clean);
                    rewriting = false;
                }
                paintBoxes(boxes, clean);
                boolean full = codeReady && !pairSubmitting
                        && clean.length() == 6;
                confirm.setEnabled(full);
                confirm.setAlpha(full ? 1f : 0.4f);
            }
        });
        paintBoxes(boxes, "");
        root.findViewById(R.id.remoteCodeBoxes).setOnClickListener(
                v -> focusWithKeyboard(input));
        input.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_DONE
                    && confirm.isEnabled()) {
                confirm.performClick();
                return true;
            }
            return false;
        });
        root.findViewById(R.id.remotePairCancel).setOnClickListener(v -> {
            host.controller().cancelPairing();
            d.dismiss();
        });
        confirm.setOnClickListener(v -> {
            if (pairRetryArmed) {
                // User-tapped retry (A18): only now does the
                // TV show a fresh code.
                pairRetryArmed = false;
                error.setVisibility(View.GONE);
                waiting.setVisibility(View.VISIBLE);
                codeArea.setVisibility(View.GONE);
                confirm.setEnabled(false);
                confirm.setAlpha(0.4f);
                beginPairing(waiting, codeArea, error, input,
                        confirm, boxes);
                return;
            }
            if (pairSubmitting || !codeReady) return;
            pairSubmitting = true;
            confirm.setEnabled(false);
            confirm.setAlpha(0.4f);
            error.setVisibility(View.GONE);
            host.controller().submitPairingCode(
                    input.getText().toString());
        });
        d.setOnDismissListener(dialog -> {
            // ANY dismissal — Back, Cancel, success, activity
            // teardown — closes the pairing socket (VAPT L1).
            // Before, Back-dismiss left the TV session open
            // until its 120s code-entry timeout. Cancelling
            // after success is a no-op (already closed).
            host.controller().cancelPairing();
            openDialogs.remove(d);
            input.setText("");
            paintBoxes(boxes, "");
            codeReady = false;
            pairSubmitting = false;
            pairRetryArmed = false;
            pairingHost = null;
            if (pairDialog == d) pairDialog = null;
        });
        d.setCanceledOnTouchOutside(false);
        d.show();
        beginPairing(waiting, codeArea, error, input, confirm, boxes);
    }

    private void beginPairing(final View waiting, final View codeArea,
                              final TextView error, final EditText input,
                              final TextView confirm,
                              final TextView[] boxes) {
        pairSubmitting = false;
        pairRetryArmed = false;
        host.controller().beginPairing(pairingName, pairingHost,
                new RemoteUiChunk.PairCallback() {
                    @Override public void onCodeShown() {
                        if (pairDialog == null || !pairDialog.isShowing()) {
                            return;
                        }
                        codeReady = true;
                        waiting.setVisibility(View.GONE);
                        codeArea.setVisibility(View.VISIBLE);
                        boolean full = input.getText().length() == 6;
                        confirm.setEnabled(full);
                        confirm.setAlpha(full ? 1f : 0.4f);
                        focusWithKeyboard(input);
                    }

                    @Override public void onPaired(String pinHex) {
                        pairSubmitting = false;
                        if (pairDialog == null
                                || !pairDialog.isShowing()) {
                            // Backed out already (A17): save
                            // and toast nothing.
                            return;
                        }
                        RemoteStoreChunk.Tv tv = new RemoteStoreChunk.Tv(
                                pairingName, pairingHost, pinHex);
                        boolean saved = RemoteStoreChunk.save(
                                a, tv, pairingSecretGen);
                        if (pairDialog != null) pairDialog.dismiss();
                        dismissAddSheet();
                        refresh();
                        Toast.makeText(a, saved
                                        ? a.getString(R.string.remote_paired,
                                                displayName(tv.name,
                                                        tv.host))
                                        : a.getString(
                                                R.string.remote_save_failed),
                                Toast.LENGTH_SHORT).show();
                    }

                    @Override public void onCodeRejected(String message) {
                        pairSubmitting = false;
                        if (pairDialog == null || !pairDialog.isShowing()) {
                            return;
                        }
                        // Same code still on the TV: clear the
                        // boxes, show why, let the user retype.
                        input.setText("");
                        paintBoxes(boxes, "");
                        error.setText(message);
                        error.setVisibility(View.VISIBLE);
                        focusWithKeyboard(input);
                    }

                    @Override public void onPairFailed(String message) {
                        pairSubmitting = false;
                        if (pairDialog == null || !pairDialog.isShowing()) {
                            return;
                        }
                        // No auto-restart (A18): the error
                        // stays and Pair becomes the
                        // user-tapped retry — a fresh TV code
                        // appears only then, never behind the
                        // user's back.
                        codeReady = false;
                        pairRetryArmed = true;
                        input.setText("");
                        paintBoxes(boxes, "");
                        waiting.setVisibility(View.GONE);
                        codeArea.setVisibility(View.VISIBLE);
                        error.setText(message);
                        error.setVisibility(View.VISIBLE);
                        confirm.setEnabled(true);
                        confirm.setAlpha(1f);
                    }
                });
    }

    private void paintBoxes(TextView[] boxes, String code) {
        for (int i = 0; i < boxes.length; i++) {
            boxes[i].setText(i < code.length()
                    ? String.valueOf(code.charAt(i)) : "");
            boxes[i].setBackgroundResource(i == code.length()
                    ? R.drawable.remote_code_box_active
                    : R.drawable.remote_code_box);
        }
    }

    // ---- shared dialog helpers ---------------------------------

    /** Rounded-card dialogs: transparent window, capped width. */
    private void styleDialogWindow(AlertDialog d) {
        Window w = d.getWindow();
        if (w == null) return;
        w.setBackgroundDrawableResource(android.R.color.transparent);
        int screen = a.getResources().getDisplayMetrics().widthPixels;
        float density = a.getResources().getDisplayMetrics().density;
        int width = Math.min(screen - Math.round(32f * density),
                Math.round(420f * density));
        w.setLayout(width, WindowManager.LayoutParams.WRAP_CONTENT);
    }

    private void focusWithKeyboard(final EditText input) {
        input.requestFocus();
        input.post(new Runnable() {
            @Override public void run() {
                InputMethodManager imm = (InputMethodManager)
                        a.getSystemService(Context.INPUT_METHOD_SERVICE);
                if (imm != null) {
                    imm.showSoftInput(input,
                            InputMethodManager.SHOW_IMPLICIT);
                }
            }
        });
    }

    /** Activity leaving: no sheet/dialog/discovery outlives it. */
    void closeAll() {
        refreshGen++;
        host.controller().cancelPairing();
        host.controller().stopDiscovery();
        for (Dialog d : new java.util.ArrayList<>(openDialogs)) {
            d.dismiss();
        }
        openDialogs.clear();
        main.removeCallbacks(rebuildFoundRunnable);
        rebuildQueued = false;
        found.clear();
        pairingName = null;
        pairingHost = null;
        codeReady = false;
        if (pairDialog != null) pairDialog.dismiss();
        dismissAddSheet();
    }
}
