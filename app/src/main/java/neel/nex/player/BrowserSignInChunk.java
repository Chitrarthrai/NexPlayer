package neel.nex.player;

import android.app.AlertDialog;
import android.view.View;
import android.widget.Button;
import android.widget.TextView;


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
abstract class BrowserSignInChunk extends BrowserAutoplayChunk {
    protected void openAfterSignIn(String host) {
        // v15: the adapter still holds the onCreate credentials —
        // re-sync now, or thumbnails in the reloaded folder load as
        // guest and fail even though the user just signed in.
        syncAdapterCreds();
        // v2.5-phone: a batch COPY that waited on sign-in — retry
        // it now with the login just typed, on the side that needed
        // it (source or destination); a second failure reports
        // instead of asking again (allowSignInAsk=false). Only when
        // the flag says the pending items really came from the batch
        // copy flow.
        if (selection.pendingCopyItems != null && selection.pendingCopyBatchNeedsSignIn) {
            selection.pendingCopyBatchNeedsSignIn = false;
            if (FileCopier.SIDE_SOURCE.equals(selection.pendingCopySide)) {
                selection.pendingCopySrcUser = smbUser;
                selection.pendingCopySrcPass = smbPass;
            } else {
                selection.pendingCopyDestUser = smbUser;
                selection.pendingCopyDestPass = smbPass;
            }
            selection.copyItemsNow(false);
            return;
        }
        // v2.5-phone: a batch DELETE that waited on sign-in — retry
        // it now with the login just typed; a second failure reports
        // instead of asking again (allowSignInAsk=false). Only when
        // the flag says the pending items really came from the batch
        // delete flow.
        if (selection.pendingDeleteItems != null && selection.pendingDeleteBatchNeedsSignIn) {
            java.util.List<MediaItem> batch = selection.pendingDeleteItems;
            selection.pendingDeleteItems = null;
            selection.pendingDeleteBatchNeedsSignIn = false;
            selection.deleteItemsNow(batch, false);
            return;
        }
        // v2.4-phone: a copy that waited on sign-in — retry it now
        // with the login just typed, on the side that needed it
        // (source or destination); a second failure reports instead
        // of asking again (allowSignInAsk=false). Only when the
        // flag says the pending item really came from the copy flow.
        if (selection.pendingCopyItem != null && selection.pendingCopyNeedsSignIn) {
            MediaItem cp = selection.pendingCopyItem;
            selection.pendingCopyNeedsSignIn = false;
            if (FileCopier.SIDE_SOURCE.equals(selection.pendingCopySide)) {
                selection.pendingCopySrcUser = smbUser;
                selection.pendingCopySrcPass = smbPass;
            } else {
                selection.pendingCopyDestUser = smbUser;
                selection.pendingCopyDestPass = smbPass;
            }
            selection.copyFileNow(cp, false);
            return;
        }
        // v2.2-phone: a delete that waited on sign-in — retry it now
        // with the login just typed; a second failure reports instead
        // of asking again (allowSignInAsk=false). Only when the flag
        // says the pending item really came from the delete flow.
        if (selection.pendingDeleteItem != null && selection.pendingDeleteNeedsSignIn) {
            MediaItem del = selection.pendingDeleteItem;
            selection.pendingDeleteItem = null;
            selection.pendingDeleteNeedsSignIn = false;
            selection.deleteFileNow(del, false);
            return;
        }
        // v1.4: an APK was tapped with no login on file — the dialog
        // above just supplied one (or Guest). Carry on with the
        // install now, with the login just typed; the folder is
        // already showing, so no list reload is needed.
        if (pendingApkItem != null) {
            MediaItem apk = pendingApkItem;
            pendingApkItem = null;
            ApkInstaller.promptInstall(this, apk, smbUser, smbPass, smb);
            return;
        }
        if (!sharesHost.isEmpty() || SmbClient.isServerRoot(currentUri)) {
            showingShares = true;
            if (!pickMode) ((TextView) findViewById(R.id.tvTitle)).setText(
                    getString(R.string.browser_shares_on, host));
            loadShares(host);
        } else {
            load();
        }
    }

    protected void loadShares(final String host) {
        // Forgotten this session and not answered yet: ask NOW,
        // before any listing. Without this the Browser tap fell
        // into guest-first, the server root listed its shares
        // as guest (extra page), and only tapping a share hit
        // STATUS_ACCESS_DENIED and popped the sign-in — the
        // fixed4 device log exactly. Login/Guest/manual connect
        // clears the marker (DataWipe.clearForgotten), a saved
        // login in smbUser skips it, and credPromptShown stops
        // a dismissed dialog re-popping on resume.
        if ((smbUser == null || smbUser.isEmpty())
                && DataWipe.wasForgotten(host) && !credPromptShown) {
            credPromptShown = true;
            guestFirstAttempt = false;
            loading = false;
            askCredentialsForServer(host);
            return;
        }
        // A listing carrying a login is by definition not a
        // guest-first attempt. Clear any stale flag (an earlier
        // guest attempt that ended empty-without-error, was
        // superseded, or never prompted), or the failure path
        // below would treat a proven auth failure as guest and
        // skip wiping the bad saved login.
        if (smbUser != null && !smbUser.isEmpty()) guestFirstAttempt = false;
        loading = true;
        final int gen = ++listingGen;
        final String fUser = smbUser, fPass = smbPass;
        if (btnSignIn != null) btnSignIn.setVisibility(View.GONE);
        new Thread(new Runnable() {
            @Override public void run() {
                // v12 safety net: never let a listing failure crash the app.
                // (Non-final locals — see load() above for why.)
                List<String> shares;
                String err;
                String diag;
                try {
                    shares = smb.listShares(selfBrowserActivity(), host, fUser, fPass);
                    err = smb.lastError();
                    diag = smb.lastDiagnostics();
                } catch (Throwable t) {
                    shares = new ArrayList<>();
                    err = getString(R.string.browser_listing_failed);
                    diag = "unexpected error: " + String.valueOf(t.getMessage());
                }
                final List<String> fShares = shares;
                final String fErr = err;
                final String fDiag = diag;
                final List<MediaItem> items = new ArrayList<>();
                boolean showHidden = new Prefs(selfBrowserActivity()).showNomediaVideos();
                for (String s : fShares) {
                    // Bug 2: dot shares follow the same hidden toggle.
                    if (!showHidden && s != null && s.startsWith(".")) continue;
                    if (!NetworkGuard.validShareName(s)) continue;
                    items.add(new MediaItem(s, "smb://" + host + "/"
                            + NetworkGuard.encodeSegment(s) + "/", true, true, 0));
                }
                runOnUiThread(new Runnable() {
                    @Override public void run() {
                        // v3.4: the screen may have closed while the work ran.
                        if (isFinishing() || isDestroyed()) return;
                        // R4: a newer listing started meanwhile — this
                        // result is stale and must not overwrite it.
                        if (gen != listingGen) return;
                        loading = false;
                        updateListBottomPadding();
                        adapter.setItems(items);
                        // 4.1.4: same open-at-top rule as load().
                        String sharesKey = "shares|" + host;
                        if (!sharesKey.equals(shownListingKey)) {
                            shownListingKey = sharesKey;
                            listView.scrollToPosition(0);
                        }
                        playback.updateLastPlayedChip(); // shares are folders — hides the chip
                        // v2.4-phone: in pick mode the shares list is
                        // not a folder — "Copy here" stays disabled.
                        if (pickMode) updateCopyHereButton();
                        emptyView.setVisibility(items.isEmpty() ? View.VISIBLE : View.GONE);
                        if (!items.isEmpty()) {
                            // v5: credentials proved good — save them now.
                            // (Guest success saves nothing — saveServer
                            // skips empty usernames.) This re-save must
                            // NOT record the network identity: this
                            // listing also re-runs automatically on
                            // resume, so success here does not prove
                            // the user chose to connect on this
                            // network (see PrefsServersChunk).
                            guestFirstAttempt = false;
                            new Prefs(selfBrowserActivity()).saveServer(host, "", smbUser, smbPass);
                            // Record-on-proof: a user-armed connect
                            // whose listing just succeeded WITH a
                            // login records this network as trusted.
                            // An automatic resume re-listing was
                            // never armed, so it records nothing.
                            if (smbUser != null && !smbUser.isEmpty()) {
                                SecUtil.recordIdentityIfArmed(
                                        selfBrowserActivity(), host);
                            }
                            if (smb.lastListTruncated()) {
                                android.widget.Toast.makeText(
                                        selfBrowserActivity(),
                                        getString(R.string.browser_list_truncated,
                                                VlcSmb.MAX_BROWSE_ENTRIES),
                                        android.widget.Toast.LENGTH_LONG).show();
                            }
                        }
                        if (items.isEmpty() && fErr != null && !fErr.isEmpty()) {
                            // Failed listing: the armed identity
                            // record dies with it.
                            SecUtil.disarmIdentityRecord(host);
                            // v13: SHORT error on screen; the full
                            // diagnostics wall lives behind Details.
                            showListingError(fErr, fDiag, false);
                            // v11 fix 1: same bridge flaw as setup —
                            // the old gate only prompted on "denied",
                            // but a guest attempt that got an empty
                            // list ends in "Connected … did not list
                            // any shares", so no dialog ever appeared.
                            // Now ANY failure where credentials were
                            // not yet tried offers sign-in, and the
                            // "Sign in" button stays visible for a
                            // retry after the dialog is dismissed.
                            boolean credsTried = smbUser != null && !smbUser.isEmpty();
                            boolean needsCreds = smb.lastNeedsCredentials()
                                    || guestFirstAttempt || !credsTried
                                    || fErr.toLowerCase().contains("denied");
                            if (btnSignIn != null) btnSignIn.setVisibility(View.VISIBLE); // any failed listing: Sign in is always offered (v11 fix 1)
                            if (needsCreds && !credPromptShown) {
                                credPromptShown = true;
                                if (guestFirstAttempt) {
                                    guestFirstAttempt = false;
                                } else if (smb.lastProvenAuthFailure()
                                        // 7.6: a profile can't sign in again, so it
                                        // must not remove the owner's login.
                                        && !ProfileLock.on()) {
                                    // v13: only a PROVEN credential
                                    // rejection wipes a saved login —
                                    // an "empty" listing or "share not
                                    // found" must never do it (the v12
                                    // recording showed the saved login
                                    // vanishing after a failed folder
                                    // open that was not an auth failure).
                                    // 4.5.0: credential-only removal
                                    // (saved login + libVLC keystore),
                                    // NOT the Forget total wipe — a
                                    // changed password must not delete
                                    // history/favourites. Sequenced
                                    // before the re-prompt so it can
                                    // never delete the login the user
                                    // is about to type.
                                    smbUser = "";
                                    smbPass = "";
                                    if (adapter != null) adapter.setSmbCreds("", "");
                                    new Thread(new Runnable() {
                                        @Override public void run() {
                                            DataWipe.forgetCredentialsOnly(
                                                    selfBrowserActivity(), host);
                                            runOnUiThread(new Runnable() {
                                                @Override public void run() {
                                                    if (!isFinishing() && !isDestroyed()) {
                                                        askCredentialsForServer(host);
                                                    }
                                                }
                                            });
                                        }
                                    }).start();
                                    return;
                                }
                                askCredentialsForServer(host);
                            } else {
                                // No prompt will follow (already
                                // shown, or credentials not the
                                // problem): the guest attempt is
                                // over — do not leave the flag set
                                // for the next server/listing.
                                guestFirstAttempt = false;
                            }
                            // No share-name popup: login alone, VLC
                            // handles the root listing. A server that
                            // enumerates nothing stays on this error
                            // + Sign in; a known share name still
                            // opens directly from the manual form.
                        } else {
                            // Success, or empty with no error: the
                            // guest attempt (if any) is over.
                            guestFirstAttempt = false;
                            emptyView.setText(R.string.browser_nothing_here);
                        }
                    }
                });
            }
        }).start();
    }

    /** v13: show a SHORT error in the empty view; the full diagnostics
     *  wall is stored for the Details button — never dumped on screen
     *  (the user asked for simple, not huge long lines). Call on the
     *  UI thread. */
    protected void showListingError(String shortText, String details, boolean showSignInHint) {
        lastErrorDetails = SecUtil.redact(details);
        String text = shortText;
        if (showSignInHint) text += "\n" + getString(R.string.browser_sign_in_retry_hint);
        emptyView.setText(text);
        if (btnDetails != null) {
            btnDetails.setVisibility(
                    details != null && !details.isEmpty() ? View.VISIBLE : View.GONE);
        }
    }

    /** 4.1 bug 14: in portrait the sort button shows the short
     *  label ("A–Z", not "Name A–Z") so the Last-played pill can
     *  never squeeze it into a truncated fragment; landscape keeps
     *  the full label. The content description always reads full. */
    protected void updateSortButtonLabel() {
        android.widget.Button btn = findViewById(R.id.btnSort);
        if (btn == null || btn.getVisibility() != View.VISIBLE) return;
        int order = ItemSource.clampSort(new Prefs(this).folderSort());
        boolean portrait = getResources().getConfiguration().orientation
                == android.content.res.Configuration.ORIENTATION_PORTRAIT;
        btn.setText(portrait ? ItemSource.SORT_LABELS_SHORT[order]
                : ItemSource.SORT_LABELS[order]);
        btn.setContentDescription(getString(R.string.sort_title) + ": "
                + getString(ItemSource.SORT_LABELS[order]));
    }

    protected void bindSortButton() {
        final android.widget.Button btn = findViewById(R.id.btnSort);
        if (btn == null) return;
        if (mode != MODE_INTERNAL && mode != MODE_SMB) { btn.setVisibility(View.GONE); return; }
        final Prefs p = new Prefs(this);
        btn.setVisibility(View.VISIBLE);
        updateSortButtonLabel();
        btn.setOnClickListener(v -> {
            // Newest / Oldest need file dates — local folders only.
            final int[] orders = mode == MODE_SMB
                    ? new int[]{ItemSource.SORT_NAME, ItemSource.SORT_NAME_DESC, ItemSource.SORT_LARGEST}
                    : new int[]{ItemSource.SORT_NAME, ItemSource.SORT_NAME_DESC,
                        ItemSource.SORT_NEWEST, ItemSource.SORT_OLDEST, ItemSource.SORT_LARGEST};
            String[] names = new String[orders.length];
            int checked = 0;
            for (int i = 0; i < orders.length; i++) {
                names[i] = getString(ItemSource.SORT_LABELS[orders[i]]);
                if (orders[i] == ItemSource.clampSort(p.folderSort())) checked = i;
            }
            new android.app.AlertDialog.Builder(this)
                    .setTitle(R.string.sort_title)
                    .setSingleChoiceItems(names, checked, (d, which) -> {
                        d.dismiss();
                        final int order = orders[which];
                        p.setFolderSort(order);
                        updateSortButtonLabel();
                        final List<MediaItem> items = new ArrayList<>(adapter.getItems());
                        // R4: a re-sort is a listing too — if a newer
                        // load started meanwhile, drop this result.
                        final int gen = ++listingGen;
                        new Thread(() -> {
                            ItemSource.sortItems(items, order);
                            runOnUiThread(() -> {
                                if (isFinishing() || isDestroyed()) return;
                                if (gen != listingGen) return;
                                adapter.setItems(items);
                                listView.scrollToPosition(0);
                            });
                        }).start();
                    })
                    .setNegativeButton(R.string.browser_cancel, null)
                    .show();
        });
    }

    /** v4.0: naturalCompare now lives in ItemSource — this
     *  delegate keeps VideoIndex's BrowserActivity.naturalCompare
     *  call working unchanged. */
    static int naturalCompare(String a, String b) {
        return ItemSource.naturalCompare(a, b);
    }
}
