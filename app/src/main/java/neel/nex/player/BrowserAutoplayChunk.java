package neel.nex.player;

import android.app.AlertDialog;
import android.view.View;
import android.widget.Toast;

import androidx.recyclerview.widget.LinearLayoutManager;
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
abstract class BrowserAutoplayChunk extends BrowserPickChunk {
    // Cross-chunk declarations (implemented in a later chunk).
    protected abstract void loadShares(final String host);
    /** 5.3: this screen is the Network list (saved servers + module rows). */
    protected abstract boolean isNetworkRoot();
    /** 5.3: tell network-source modules whether the Network list shows. */
    protected abstract void syncNetworkVisible(boolean on);
    protected abstract void openAfterSignIn(String host);
    protected abstract void showListingError(String shortText, String details, boolean showSignInHint);
    protected abstract void updateBreadcrumb();
    protected void autoplayFirst(List<MediaItem> items) {
        MediaItem target = null;
        MediaItem last = history.lastPlayed(items);
        if (last != null && !history.isWatched(last.uri)) target = last;
        if (target == null && adapter.getNextIndex() >= 0) target = items.get(adapter.getNextIndex());
        if (target == null) {
            // R4: first in natural (episode) order, not display order.
            for (MediaItem it : items) {
                if (it.isDirectory || !it.isVideo()) continue;
                if (target == null || ItemSource.naturalCompare(it.name, target.name) < 0) {
                    target = it;
                }
            }
        }
        if (target == null) {
            Toast.makeText(this, R.string.menu_no_videos, Toast.LENGTH_SHORT).show();
            return;
        }
        playback.onItemClick(target);
    }

    protected void load() {
        // Showing a server's shares is loadShares' job — a plain
        // load() here used to fall through to listing a local
        // directory ("/") under the shares title on resume.
        if (mode == MODE_LOCAL && showingShares && !pickRoot) {
            if (pickMode) adapter.setPickKind("share");
            loadShares(sharesHost);
            return;
        }
        loading = true;
        final int gen = ++listingGen;
        // 5.3: module rows (DLNA servers) are read here, on the UI
        // thread — modules are called on the main thread only.
        syncNetworkVisible(isNetworkRoot());
        final List<MediaItem> fModuleRows = isNetworkRoot()
                ? NetworkSourceSlots.rows(NetworkSourceSlots.active(this), this)
                : null;
        // Snapshot every input on the UI thread (see ItemSource).
        final int fMode = mode;
        final String fUri = currentUri, fUser = smbUser, fPass = smbPass;
        final boolean fPick = pickMode, fPickRoot = pickRoot;
        final boolean fPickUsb = pickUsbList, fShares = showingShares;
        final String fListingKey = fMode + "|" + fUri + "|" + fPick
                + "|" + fPickRoot + "|" + fPickUsb + "|" + fShares;
        if (pickMode) adapter.setPickKind(pickUsbList ? "drive" : "");
        updateBreadcrumb();
        if (btnSignIn != null) btnSignIn.setVisibility(View.GONE);
        new Thread(new Runnable() {
            @Override public void run() {
                // v12 safety net: never let a listing failure crash the app.
                // (Non-final locals: a blank final assigned in try
                // cannot also be assigned in catch — javac rejects
                // it as "might already have been assigned".)
                List<MediaItem> items;
                String err;
                String diag;
                try {
                    items = itemSource.loadItems(fMode, fUri, fUser, fPass, fPick, fPickRoot, fPickUsb, fShares, fModuleRows);
                    err = fMode == MODE_MODULE ? NetworkSourceSlots.lastError : smb.lastError();
                    diag = fMode == MODE_MODULE ? null : smb.lastDiagnostics();
                } catch (Throwable t) {
                    items = new ArrayList<>();
                    err = getString(R.string.browser_listing_failed);
                    diag = "unexpected error: " + String.valueOf(t.getMessage());
                }
                final List<MediaItem> fItems = items;
                final String fErr = err;
                final String fDiag = diag;
                runOnUiThread(new Runnable() {
                    @Override public void run() {
                        // v3.4: the screen may have closed while the work ran.
                        if (isFinishing() || isDestroyed()) return;
                        // R4: a newer listing started meanwhile — this
                        // result is stale and must not overwrite it.
                        if (gen != listingGen) return;
                        loading = false;
                        updateListBottomPadding();
                        // v2.5.8-phone: All Videos shows the live
                        // search filter, not the raw scan — the full
                        // list is kept for re-filtering on keystroke
                        // (applySearchFilter), and a reload must not
                        // wipe an active query.
                        final List<MediaItem> shownItems =
                                searchFilter.shownItemsFor(fMode, fItems);
                        adapter.setItems(shownItems);
                        // Record-on-proof (folder listing): only a
                        // user-armed connect that just listed
                        // successfully WITH a login records the
                        // trusted network; failure disarms. An
                        // automatic resume reload was never armed.
                        if (fMode == MODE_SMB) {
                            String proofHost = SmbClient.hostOf(fUri);
                            if ((fErr == null || fErr.isEmpty())
                                    && fUser != null && !fUser.isEmpty()) {
                                SecUtil.recordIdentityIfArmed(
                                        selfBrowserActivity(), proofHost);
                                if (smb.lastListTruncated()) {
                                    android.widget.Toast.makeText(
                                            selfBrowserActivity(),
                                            getString(R.string.browser_list_truncated,
                                                    VlcSmb.MAX_BROWSE_ENTRIES),
                                            android.widget.Toast.LENGTH_LONG).show();
                                }
                            } else if (fErr != null && !fErr.isEmpty()) {
                                SecUtil.disarmIdentityRecord(proofHost);
                            }
                        }
                        // 4.1.4: a newly opened folder/list (local,
                        // SMB, favourite, All Videos, picker level)
                        // opens at the top / first file. Reloading
                        // the same listing preserves position — in
                        // particular returning from the player no
                        // longer chases the Up-next episode (below).
                        if (!fListingKey.equals(shownListingKey)) {
                            shownListingKey = fListingKey;
                            listView.scrollToPosition(0);
                        }
                        if (autoplayPending) {
                            autoplayPending = false;
                            autoplayFirst(shownItems);
                        }
                        if (playUriPending != null) {
                            String want = playUriPending;
                            playUriPending = null;
                            for (MediaItem it : shownItems) {
                                if (it.isDirectory || it.uri == null) continue;
                                String u = it.isSmb ? SmbClient.stripCredentials(it.uri) : it.uri;
                                if (want.equals(u)) { playback.onItemClick(it); break; }
                            }
                        }
                        // v2.5-phone: a reload drops selected URIs
                        // that are no longer in this folder, and
                        // leaves selection mode if nothing is left.
                        selection.pruneSelection();
                        emptyView.setVisibility(shownItems.isEmpty() ? View.VISIBLE : View.GONE);
                        if (shownItems.isEmpty()) {
                            // v15 fix 4: a guest folder browse that
                            // COMPLETES with zero items and NO error is
                            // not "empty" — the server lists its shares
                            // to guests but will not show a share's
                            // contents without a login. Dead-ending on
                            // "Nothing here yet" with no prompt is the
                            // bug the author hit in v14 (tap the USB share as guest ->
                            // empty, never asked, had to find the
                            // manual form himself). Treat it as "needs
                            // credentials": offer sign-in right here,
                            // once per visit.
                            boolean guestEmpty = mode == MODE_SMB
                                    && (smbUser == null || smbUser.isEmpty())
                                    && smb.lastNeedsCredentials();
                            if (fErr != null && !fErr.isEmpty()) {
                                // v13: SHORT error on screen; the full
                                // diagnostics wall lives behind Details.
                                showListingError(fErr, fDiag, mode == MODE_SMB);
                                // 5.3: a module folder offers Try again.
                                if (mode == MODE_MODULE && btnSignIn != null) {
                                    btnSignIn.setVisibility(View.VISIBLE);
                                }
                                // v11 fix 1: a failed SMB listing that needs
                                // credentials gets an explicit "Sign in"
                                // button (the diagnostics for a manual
                                // CONNECT live here, in this empty view —
                                // not on the setup screen, whose guest
                                // diagnostics are stale by then).
                                if (mode == MODE_SMB && btnSignIn != null) {
                                    btnSignIn.setVisibility(View.VISIBLE);
                                }
                                // v12: a server-root listing that failed for
                                // credentials must OFFER sign-in by itself —
                                // the manual CONNECT flow lands here. Once
                                // per visit, so it can never loop.
                                if (mode == MODE_SMB && !credPromptShown
                                        && (smb.lastNeedsCredentials()
                                                || fErr.toLowerCase().contains("denied"))) {
                                    credPromptShown = true;
                                    askCredentialsForServer(SmbClient.hostOf(currentUri));
                                }
                            } else if (guestEmpty) {
                                emptyView.setText(R.string.browser_guest_empty);
                                if (btnSignIn != null) btnSignIn.setVisibility(View.VISIBLE);
                                if (btnDetails != null) btnDetails.setVisibility(View.GONE);
                                if (!credPromptShown) {
                                    credPromptShown = true;
                                    askCredentialsForServer(SmbClient.hostOf(currentUri));
                                }
                            } else {
                                // v2.5.8-phone: a search with no
                                // matches says so, instead of the
                                // generic "Nothing here yet".
                                if (mode == MODE_ALL_VIDEOS && searchFilter.searchQuery != null
                                        && !searchFilter.searchQuery.trim().isEmpty()) {
                                    emptyView.setText(getString(
                                            R.string.all_videos_no_match, searchFilter.searchQuery.trim()));
                                } else if (pickMode && isPickFolder()) {
                                    // 4.1 Phase 4: an empty folder is still a destination.
                                    emptyView.setText(R.string.pick_no_subfolders);
                                } else if (mode == MODE_MODULE) {
                                    emptyView.setText(R.string.browser_module_empty);
                                } else {
                                    emptyView.setText(R.string.browser_nothing_here);
                                }
                            }
                        }
                        // 4.1.4: NO auto-scroll to the Up-next episode
                        // on open/reload — the "Up next" badge and the
                        // Last played / Up next pill (a manual tap that
                        // resumes/plays, in PlaybackLauncher) are how
                        // the user jumps there. Next-episode playback
                        // and resume are untouched.
                        playback.updateLastPlayedChip();
                        // v2.4-phone: in pick mode the list change
                        // is also a folder change — refresh the
                        // "Copy here" button + destination title.
                        if (pickMode) updateCopyHereButton();
                        // v1.3: offer the next episode after
                        // coming back from the player — once per return.
                        playback.maybeShowUpNext();
                        // v1-tv3 (TV): after a (re)load the RecyclerView
                        // has no focused child — D-pad arrows do nothing
                        // and the user cannot tell where they are (the
                        // tv2 video opens on a list with NO focus
                        // indicator at all). Land focus on the first
                        // VISIBLE row whenever nothing in this activity
                        // has focus — the first row on open (4.1.4: no
                        // longer the Up-next row), and the row already
                        // on screen when coming back from the player,
                        // so focus never drags the list somewhere new.
                        // Never yank focus away from a header button.
                        if (TvUtil.isTelevision(selfBrowserActivity())
                                && getCurrentFocus() == null) {
                            int firstVisible = -1;
                            RecyclerView.LayoutManager lm0 = listView.getLayoutManager();
                            if (lm0 instanceof LinearLayoutManager) {
                                firstVisible = ((LinearLayoutManager) lm0)
                                        .findFirstVisibleItemPosition();
                            }
                            final int target = firstVisible >= 0 ? firstVisible : 0;
                            listView.post(new Runnable() {
                                @Override public void run() {
                                    if (getCurrentFocus() != null) return;
                                    androidx.recyclerview.widget.RecyclerView.LayoutManager lm =
                                            listView.getLayoutManager();
                                    View row = lm == null ? null
                                            : lm.findViewByPosition(target);
                                    if (row != null) row.requestFocus();
                                    else listView.requestFocus();
                                }
                            });
                        }
                    }
                });
            }
        }).start();
    }

    protected void askCredentialsForServer(final String host) {
        // 7.6: a profile uses saved logins; it can't add or change one.
        if (ProfileLock.on()) {
            Toast.makeText(this, R.string.profile_blocked, Toast.LENGTH_SHORT).show();
            return;
        }
        sharesHost = host;
        // One shared designed sign-in dialog (DialogInputs);
        // this caller keeps only its semantics: remember the
        // login now, then open shares/folder with it.
        AlertDialog dialog = DialogInputs.signInDialog(this, host, null, false,
                new DialogInputs.SignInCallback() {
                    @Override public void onConnect(String user, String pass,
                                                    boolean remember) {
                        // Answered: the forget marker never asks again.
                        DataWipe.clearForgotten(host);
                        // Explicit user sign-in: arm record-on-proof;
                        // the listing it opens records on success.
                        SecUtil.armIdentityRecordExplicit(host);
                        smbUser = user;
                        smbPass = pass; // never trimmed (helper)
                        credGen = DataWipe.generation();
                        SessionLogins.setRemember(host, remember);
                        if (!smbUser.isEmpty()) {
                            new Prefs(selfBrowserActivity())
                                    .saveServer(host, "", smbUser, smbPass);
                        }
                        openAfterSignIn(host);
                    }
                    @Override public void onGuest() {
                        DataWipe.clearForgotten(host);
                        smbUser = "";
                        smbPass = "";
                        credGen = DataWipe.generation();
                        openAfterSignIn(host);
                    }
                });
        SecUtil.guardSensitiveWindow(dialog.getWindow());
    }

    /** After sign-in (or Guest): open the server's shares when we are
     *  at a server root, otherwise retry the current folder with the
     *  new login. v12: the manual CONNECT flow lands in load() on a
     *  server root and must reach loadShares(), not just sit on an
     *  empty browser. */
}
