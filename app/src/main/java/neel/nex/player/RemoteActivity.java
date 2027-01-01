package neel.nex.player;

import android.animation.ValueAnimator;
import android.content.Intent;
import android.os.Bundle;
import android.view.ViewGroup;
import android.view.animation.PathInterpolator;
import android.view.KeyEvent;
import android.view.View;

/**
 * TV Remote page (test): reached from the Remote bottom-nav tab,
 * which only exists while the Settings toggle is on (default
 * off). Two pages in one activity:
 *
 *  1. Paired-TV list (RemoteListChunk) with the Add-TV sheet and
 *     pairing-code dialog. Bottom pill visible.
 *  2. Full-page remote (RemotePadChunk) for the tapped TV: the
 *     pill fades out, the session connects, Back/X fades the
 *     pill back in and returns to the list.
 *
 * All protocol work routes through RemoteUiChunk.Controller;
 * this activity owns page state, the pill fade, the phone
 * volume rocker (TV volume while the remote page is open) and
 * lifecycle. Leaving with the pad open arms a 12-minute grace
 * session (RemoteGraceChunk, no foreground service): the
 * controller is retained but paused/disconnected, and returning —
 * same instance, recreated instance, or notification tap —
 * reattaches to it without reconnecting if it is still live.
 * Leaving from the list, closing the pad, toggle-off, unpair
 * and grace expiry all close the session as before. The
 * controller registers itself so Settings toggle-off can shut
 * it down before wiping paired TVs + identity, including
 * while retained with no live activity.
 */
public class RemoteActivity extends ThemedActivity
        implements RemoteListChunk.Host, RemotePadChunk.Host {

    private static final String STATE_PAD_HOST = "remote_pad_host";
    /** AJ widget redirect: selected TV host tag (never IP). */
    static final String EXTRA_WIDGET_TV_TAG = "nexremote_widget_tv_tag";

    private RemoteUiChunk.Controller controller;
    private RemoteListChunk listChunk;
    private RemotePadChunk padChunk;
    private View header;
    private View pageList;
    private View pagePad;
    private View bottomNav;
    private View listContent;
    private View addTv;
    private boolean padOpen;
    private String padHost;
    // Page-transition state. The layout root is a FrameLayout:
    // the pages frame is always full-height and header/pill
    // overlay it, so a transition frame is alpha/translation/
    // scale ONLY (render-node work). The previous design
    // collapsed header/pill layout height every frame, which
    // forced a full measure/layout of the whole tree per
    // frame and read as low frame rate on device (7.0.11).
    private ValueAnimator pageAnim;
    private int pageAnimGen;

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_remote);
        header = findViewById(R.id.remoteHeader);
        pageList = findViewById(R.id.remotePageList);
        pagePad = findViewById(R.id.remotePagePad);
        bottomNav = findViewById(R.id.bottomNav);
        listContent = findViewById(R.id.remoteListContent);
        addTv = findViewById(R.id.remoteAddTv);
        // Reserve the overlay chrome's space inside the list
        // page (content padding + Add-TV margin), synced to
        // the measured header/pill heights whenever they
        // actually change (first layout, insets, font scale)
        // — once per change, never per animation frame.
        View.OnLayoutChangeListener chromeSpace =
                (v, l, t, r, b, ol, ot, or, ob) -> {
                    if (b - t != ob - ot) syncListChromeSpace();
                };
        header.addOnLayoutChangeListener(chromeSpace);
        bottomNav.addOnLayoutChangeListener(chromeSpace);
        // Overlay z-order puts header/pill after the pages in
        // the hierarchy; keep the logical traversal order
        // header -> list -> pill for accessibility.
        header.setAccessibilityTraversalBefore(
                R.id.remotePageList);
        bottomNav.setAccessibilityTraversalAfter(
                R.id.remotePageList);

        // Grace/instant-resume: adopt a retained pad session
        // (return after Home, rotation, task removal, or the
        // grace notification tap) instead of building a fresh
        // controller and reconnecting from zero. adopt()
        // validates toggle + pairing and tears down anything
        // expired/invalid; a null controller in the result
        // means the session expired but the TV may resume on
        // a fresh controller, straight onto the pad.
        RemoteGraceChunk.consumePrepared(this);
        RemoteGraceChunk.Resume resume =
                RemoteGraceChunk.adopt(this, this);
        controller = resume != null && resume.controller != null
                ? resume.controller
                : RemoteUiChunk.create(this);
        controller.setListener(listener);
        RemoteUiChunk.registerActive(controller);
        listChunk = new RemoteListChunk(this, this);
        padChunk = new RemotePadChunk(this, this);
        listChunk.refresh();
        BottomNav.attach(this, BottomNav.REMOTE);
        if (BottomNav.remoteTabShown(this)) {
            RemoteGraceChunk.ensureNetworkCallback(this);
        }

        RemoteStoreChunk.Tv widgetTv = widgetTv(getIntent());
        if (widgetTv != null) {
            openRemote(widgetTv);
        } else if (resume != null) {
            // Prefer the current store record for this host
            // (pin/MAC may have been re-paired since the
            // retained record was captured).
            RemoteStoreChunk.Tv tv = resume.tv;
            for (RemoteStoreChunk.Tv paired
                    : RemoteStoreChunk.list(this)) {
                if (paired.host.equals(tv.host)) {
                    tv = paired;
                    break;
                }
            }
            openRemote(tv);
        } else if (savedInstanceState != null) {
            // Saved state carries only the host's SHA-256 tag,
            // never the TV's IP itself (VAPT L6). A legacy raw
            // host from an older build still matches once.
            String tag = savedInstanceState.getString(STATE_PAD_HOST);
            if (tag != null) {
                for (RemoteStoreChunk.Tv tv : RemoteStoreChunk.list(this)) {
                    if (tv.host.equals(tag)
                            || RemoteIdentityChunk.hostTag(tv.host)
                                    .equals(tag)) {
                        openRemote(tv);
                        break;
                    }
                }
            }
        }
    }

    private RemoteStoreChunk.Tv widgetTv(Intent intent) {
        if (intent == null) return null;
        String tag = intent.getStringExtra(EXTRA_WIDGET_TV_TAG);
        if (tag == null || tag.isEmpty()) return null;
        for (RemoteStoreChunk.Tv tv : RemoteStoreChunk.list(this)) {
            if (tag.equals(RemoteIdentityChunk.hostTag(tv.host))) return tv;
        }
        return null;
    }
    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        RemoteStoreChunk.Tv tv = widgetTv(intent);
        if (tv != null && !(padOpen && tv.host.equals(padHost))) {
            openRemote(tv);
        }
    }
    @Override protected void onResume() {
        super.onResume();
        // Toggle-off dead page (A7): Remote was turned off
        // (and paired TVs wiped) while this page sat in the
        // back stack. Its controller is shut down and every
        // control would silently no-op, so leave instead of
        // stranding the user on a dead pad/list.
        if (!BottomNav.remoteTabShown(this)) {
            finish();
            return;
        }
        // Re-attach so toggling the tab off elsewhere (or a
        // theme change) settles/strands exactly like Modules —
        // including from the pad page, where the pill itself
        // stays faded out (attach never touches its alpha).
        BottomNav.attach(this, BottomNav.REMOTE);
        RemoteStoreChunk.noteEnabled();
        // Re-register after a non-grace stop released it;
        // Wi-Fi returning then kicks a dropped pad session.
        RemoteGraceChunk.ensureNetworkCallback(this);
        if (controller.isShutdown()) {
            // Toggle-off killed this controller while the page
            // was in the back stack; even if the tab is back
            // on, this instance can never connect again (A7).
            finish();
            return;
        }
        if (!padOpen) {
            listChunk.refresh();
        }
        if (padOpen) {
            // BK: countdown is live on return (lock/leave
            // stopped the ticker in closeAll; without this
            // the chip showed the stale pre-lock value).
            padChunk.refreshSleepChip();
        }
        if (padOpen && !controller.isConnectingOrConnected()
                && padChunk.currentTv() != null) {
            // Resume reconnect (A12): multi-window/PiP/dialog
            // returns that never went through onStop/onStart
            // still revive a dead session. Live attempts are
            // untouched.
            controller.connectQuiet(padChunk.currentTv());
        }
    }

    @Override protected void onStop() {
        settlePageState();
        // Held keys always release: a key must never stick on
        // the TV while the page is gone, grace or not.
        controller.releaseAllKeys();
        // Grace: pad open + toggle on + TV still paired + FGS
        // running (started at pad-open, while foreground)
        // retains the session for 12 minutes instead of
        // disconnecting. Anything else keeps the old rule —
        // nothing network runs while the page is not visible:
        // session closes, discovery stops. A stale instance
        // whose session a newer instance adopted must not
        // disconnect the shared controller.
        boolean grace = padOpen && padChunk.currentTv() != null
                && BottomNav.remoteTabShown(this)
                && RemoteGraceChunk.armGrace(this, this);
        if (!grace
                && !RemoteGraceChunk.ownedByOther(this, controller)) {
            controller.disconnect();
            if (padOpen) {
                // No grace will protect this session, so the
                // FGS/holder must not outlive the stop either.
                RemoteGraceChunk.onPadClosed(this);
            }
            RemoteGraceChunk.releaseNetworkCallbackIfIdle(this);
        }
        // UI hygiene either way: dialogs/sheets/keyboard close,
        // typed text clears, add-TV discovery/pairing stops.
        // Session rediscovery (wantConnected && !ready) is
        // unaffected by stopDiscovery and continues in grace.
        listChunk.closeAll();
        padChunk.closeAll();
        // BQ: widget pill appear/cancel-fade replays now
        // that the home screen is becoming visible (the
        // animation used to run unseen inside the app and
        // the pill teleported in).
        RemoteWidgetProvider.appBackgrounded(this);
        super.onStop();
    }

    @Override protected void onStart() {
        super.onStart();
        if (!padOpen || padChunk.currentTv() == null
                || !BottomNav.remoteTabShown(this)) {
            return;
        }
        if (controller.isShutdown()) {
            // Grace expired while away (toggle-off is handled
            // by the onResume finish below): if the TV is
            // still paired, swap in a fresh controller and
            // reconnect on the same pad page instead of
            // stranding the user. Wiped/unpaired stays on the
            // A7 finish path.
            if (!padTvStillPaired()) return;
            RemoteUiChunk.unregisterActive(controller);
            controller = RemoteUiChunk.create(this);
            controller.setListener(listener);
            RemoteUiChunk.registerActive(controller);
        }
        // Instant resume: cancel the grace deadline, make sure
        // the FGS/holder describe this pad again, and connect
        // only if the retained session is not already
        // connecting/connected — connect() tears a live
        // session down first, so calling it unconditionally
        // (the old onStart) destroyed the very session grace
        // kept alive.
        // Reattach the listener for the resumed pad.
        controller.setListener(listener);
        RemoteGraceChunk.onPadOpened(this, this, controller,
                padChunk.currentTv());
        if (!controller.isConnectingOrConnected()) {
            controller.connectQuiet(padChunk.currentTv());
        }
    }

    private boolean padTvStillPaired() {
        if (padHost == null) return false;
        for (RemoteStoreChunk.Tv tv : RemoteStoreChunk.list(this)) {
            if (padHost.equals(tv.host)) return true;
        }
        return false;
    }

    @Override protected void onDestroy() {
        if (RemoteGraceChunk.ownedByOther(this, controller)) {
            // A newer instance adopted this controller
            // (CLEAR_TOP recreation): it owns the listener,
            // the active registration and the session now.
            super.onDestroy();
            return;
        }
        boolean retained = RemoteGraceChunk.onActivityDestroyed(
                this, this, controller, isFinishing());
        if (!retained) {
            RemoteUiChunk.unregisterActive(controller);
            controller.shutdown();
        }
        // Retained: controller stays registered as active so
        // toggle-off can still shut it down, listener already
        // nulled by the grace chunk, deadline bounds it.
        super.onDestroy();
    }

    @Override protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        if (padOpen && padHost != null) {
            outState.putString(STATE_PAD_HOST,
                    RemoteIdentityChunk.hostTag(padHost));
        }
    }

    @Override public void onBackPressed() {
        if (padOpen && padChunk.appsOpen()) {
            // Apps panel: Back closes the panel only, same
            // animation as X / outside tap.
            padChunk.closeApps();
        } else if (padOpen && padChunk.typingOpen()) {
            // Typing page: Back returns to the pad (keyboard
            // already down; while it is up, Back dismisses it).
            padChunk.closeKeyboard();
        } else if (padOpen) {
            closeRemote();
        } else {
            super.onBackPressed();
        }
    }

    /** No touches land on fading chrome or the half-open pad
     *  mid-transition (300ms); Back still reverses. */
    @Override public boolean dispatchTouchEvent(
            android.view.MotionEvent event) {
        if (pageAnim != null) return true;
        return super.dispatchTouchEvent(event);
    }

    /** Phone volume rocker drives TV volume on the pad page. */
    @Override public boolean dispatchKeyEvent(KeyEvent event) {
        if (padOpen && (event.getKeyCode() == KeyEvent.KEYCODE_VOLUME_UP
                || event.getKeyCode() == KeyEvent.KEYCODE_VOLUME_DOWN)) {
            if (event.getAction() == KeyEvent.ACTION_DOWN) {
                controller.sendKey(
                        event.getKeyCode() == KeyEvent.KEYCODE_VOLUME_UP
                                ? RemoteUiChunk.KEY_VOLUME_UP
                                : RemoteUiChunk.KEY_VOLUME_DOWN,
                        RemoteUiChunk.DIR_SHORT);
            }
            return true;
        }
        return super.dispatchKeyEvent(event);
    }

    // ---- Host ---------------------------------------------------

    @Override public RemoteUiChunk.Controller controller() {
        return controller;
    }

    @Override public boolean powerTv(RemoteStoreChunk.Tv tv) {
        // L/BR: exactly inside Power logic — the same
        // evidence-based sendPowerToggle as pad/notification
        // (fast first tap screen-off). Else one-shot
        // two-phase probe/wake (RemoteNotifyChunk).
        if (padOpen && tv.host.equals(padHost)
                && controller.isConnected()) {
            return controller.sendPowerToggle();
        }
        return RemoteNotifyChunk.sendOneShot(
                this, tv, RemoteUiChunk.KEY_POWER, null);
    }

    @Override public void openRemote(RemoteStoreChunk.Tv tv) {
        padOpen = true;
        padHost = tv.host;
        // Instant resume: a retained session for this same TV
        // that is already connecting/connected must not be
        // connect()ed again — Impl.connect() closes the
        // session first, which would throw away the grace
        // window's whole point. Switching TVs, or a dropped
        // session, connects as before. Retaining + starting
        // the grace FGS happens here, while the activity is
        // foreground (an onStop FGS start can be refused on
        // Android 12+); onStop only arms the deadline.
        boolean alreadyLive = RemoteGraceChunk
                .sessionWantedFor(controller, tv.host)
                && controller.isConnectingOrConnected();
        padChunk.open(tv);
        RemoteGraceChunk.onPadOpened(this, this, controller, tv);
        requestNotifPermissionOnce(tv);
        if (!alreadyLive) {
            controller.connectQuiet(tv);
        } else if (controller.isConnected()) {
            // padChunk.open() seeds "Connecting…" and a live
            // retained session fires no new state event, so
            // sync the status explicitly or instant resume
            // would show Connecting forever on a working pad.
            padChunk.setStatus(RemoteUiChunk.STATE_CONNECTED, null);
        }
        if (pageList.getHeight() <= 0) {
            // Restored before first layout: nothing on screen
            // to crossfade from, settle instantly.
            settlePageState();
            return;
        }
        // Transform-only crossfade in place: header/list rise
        // and fade out, pill sinks and fades out, pad fades/
        // rises in. The pages frame never changes size and
        // nothing is GONE until the end, so no frame
        // teleports and no frame pays for a layout pass.
        final int gen = ++pageAnimGen;
        boolean wasAnimating = pageAnim != null;
        float startAlpha = pagePad.getAlpha();
        cancelPageAnim();
        // Start from wherever a reversed close left it, so a
        // fast re-tap never jumps. Seed that exact frame BEFORE
        // anything becomes visible: the animator's first tick
        // is not guaranteed to beat the next draw, and an
        // unseeded frame shows settled geometry that then
        // jumps to the animation's start (the back-direction
        // teleport Neel saw; opening got away with it only
        // because no heavy work ran before its first tick).
        float from = wasAnimating
                ? Math.max(0f, Math.min(1f, startAlpha)) : 0f;
        float d = getResources().getDisplayMetrics().density;
        setPageLayers(true);
        applyPageFrame(from, d);
        header.setVisibility(View.VISIBLE);
        pageList.setVisibility(View.VISIBLE);
        bottomNav.setVisibility(View.VISIBLE);
        pagePad.setVisibility(View.VISIBLE);
        pageAnim = ValueAnimator.ofFloat(from, 1f);
        pageAnim.setDuration(Math.round(300L * (1f - from)));
        pageAnim.setInterpolator(
                new PathInterpolator(0.2f, 0f, 0f, 1f));
        pageAnim.addUpdateListener(a -> {
            if (gen != pageAnimGen) return;
            applyPageFrame((float) a.getAnimatedValue(), d);
        });
        pageAnim.addListener(new android.animation.AnimatorListenerAdapter() {
            @Override public void onAnimationEnd(
                    android.animation.Animator a) {
                if (gen == pageAnimGen && padOpen) settlePageState();
            }
        });
        pageAnim.start();
    }

    /** A: notification was missing because POST_NOTIFICATIONS
     *  was only ever asked in Settings. Ask once when the pad
     *  first opens; on grant, show it immediately. */
    private RemoteStoreChunk.Tv notifTv;
    private void requestNotifPermissionOnce(
            RemoteStoreChunk.Tv tv) {
        if (android.os.Build.VERSION.SDK_INT < 33) return;
        if (checkSelfPermission(
                android.Manifest.permission.POST_NOTIFICATIONS)
                == android.content.pm.PackageManager
                        .PERMISSION_GRANTED) return;
        android.content.SharedPreferences sp =
                getSharedPreferences("remote_notify", MODE_PRIVATE);
        if (sp.getBoolean("asked", false)) return;
        sp.edit().putBoolean("asked", true).apply();
        notifTv = tv;
        requestPermissions(new String[]{
                android.Manifest.permission.POST_NOTIFICATIONS},
                0x524d);
    }

    @Override public void onRequestPermissionsResult(int req,
            String[] perms, int[] grants) {
        super.onRequestPermissionsResult(req, perms, grants);
        if (req == 0x524d && grants.length > 0
                && grants[0] == android.content.pm.PackageManager
                        .PERMISSION_GRANTED && notifTv != null) {
            RemoteNotifyChunk.show(this, notifTv, true);
        }
        notifTv = null;
    }

    @Override public void closeRemote() {
        if (!padOpen) return;
        padOpen = false;
        padHost = null;
        controller.releaseAllKeys();
        controller.disconnect();
        // User closed the pad: grace ends immediately, FGS
        // stops, holder clears. Controller stays alive for
        // the list page.
        RemoteGraceChunk.onPadClosed(this);
        padChunk.closeAll();
        // The saved-TV list rebuild runs while header/list/
        // pill are still GONE, so even if it crosses a vsync
        // the drawn frame is still the settled pad — the
        // animation's true start. Before, close-only work ran
        // after the chrome was set VISIBLE at full height/
        // alpha, so that frame could draw and then jump to
        // near-zero height and grow back: back looked unfluid
        // while opening (no such work) was smooth.
        // No nav re-attach here (close-audit correction): the
        // pill was wired in onCreate/onResume and neither tab
        // state nor theme can change while the pad is open, so
        // a full attach only added heavy rewire work plus an
        // async insets request that could land mid-animation.
        listChunk.refresh();
        if (pagePad.getHeight() <= 0) {
            settlePageState(false);
            return;
        }
        // Reverse of open: pad fades/sinks out while header,
        // list and pill fade/slide back into their space.
        // Same 300ms as opening so both directions feel alike.
        final int gen = ++pageAnimGen;
        boolean wasAnimating = pageAnim != null;
        float startAlpha = pagePad.getAlpha();
        cancelPageAnim();
        float d = getResources().getDisplayMetrics().density;
        float from = wasAnimating
                ? Math.max(0f, Math.min(1f, startAlpha)) : 1f;
        // Seed the start frame before visibility flips (see
        // openRemote): no settled-geometry flash frame.
        setPageLayers(true);
        applyPageFrame(from, d);
        header.setVisibility(View.VISIBLE);
        pageList.setVisibility(View.VISIBLE);
        bottomNav.setVisibility(View.VISIBLE);
        pagePad.setVisibility(View.VISIBLE);
        pageAnim = ValueAnimator.ofFloat(from, 0f);
        pageAnim.setDuration(Math.round(300L * from));
        pageAnim.setInterpolator(
                new PathInterpolator(0.2f, 0f, 0f, 1f));
        pageAnim.addUpdateListener(a -> {
            if (gen != pageAnimGen) return;
            applyPageFrame((float) a.getAnimatedValue(), d);
        });
        pageAnim.addListener(new android.animation.AnimatorListenerAdapter() {
            @Override public void onAnimationEnd(
                    android.animation.Animator a) {
                // List was already rebuilt above; rebuilding
                // again here would pop the settled frame.
                if (gen == pageAnimGen && !padOpen) {
                    settlePageState(false);
                }
            }
        });
        pageAnim.start();
    }

    /** One transition frame at pad-openness {@code t}
     *  (0 = list page, 1 = pad page). Transform/alpha only —
     *  no layout params, no requestLayout — so every frame is
     *  render-node compositing of the hardware layers and the
     *  animation runs at display frame rate. Chrome motion is
     *  the exact complement of the pad's, so open and close
     *  are true reverses and a seeded start frame matches the
     *  animator's first tick pixel-for-pixel. */
    private void applyPageFrame(float t, float d) {
        float out = 1f - t;
        header.setAlpha(out);
        header.setTranslationY(-12f * d * t);
        pageList.setAlpha(out);
        pageList.setTranslationY(-8f * d * t);
        bottomNav.setAlpha(out);
        bottomNav.setTranslationY(24f * d * t);
        pagePad.setAlpha(t);
        pagePad.setTranslationY(10f * d * out);
        float scale = 0.99f + 0.01f * t;
        pagePad.setScaleX(scale);
        pagePad.setScaleY(scale);
    }

    /** Hardware layers for the four transitioning surfaces,
     *  so per-frame alpha/translation/scale composites cached
     *  rasters instead of redrawing nine-patches, text and
     *  the jelly pill every frame. Cleared on settle so
     *  steady-state drawing (status text, pressed states)
     *  never pays layer invalidation. */
    private void setPageLayers(boolean on) {
        int type = on ? View.LAYER_TYPE_HARDWARE
                : View.LAYER_TYPE_NONE;
        header.setLayerType(type, null);
        pageList.setLayerType(type, null);
        bottomNav.setLayerType(type, null);
        pagePad.setLayerType(type, null);
    }

    /** List-page space reservation for the overlay chrome:
     *  content starts below the header and can scroll clear
     *  of the pill; Add TV rests 12dp above the pill, exactly
     *  as in the old in-flow layout. Runs on chrome height
     *  change only; a GONE chrome (pad open) keeps the last
     *  measured reservation. */
    private void syncListChromeSpace() {
        // Never re-pad mid-transition (that would reintroduce
        // a layout pass inside the animation); settle re-syncs.
        if (pageAnim != null) return;
        float d = getResources().getDisplayMetrics().density;
        int headerH = header.getHeight();
        int navH = bottomNav.getHeight();
        if (headerH > 0) {
            int top = headerH + Math.round(20f * d);
            if (listContent.getPaddingTop() != top) {
                listContent.setPadding(
                        listContent.getPaddingLeft(), top,
                        listContent.getPaddingRight(),
                        listContent.getPaddingBottom());
            }
        }
        if (navH > 0) {
            int bottom = navH + Math.round(96f * d);
            if (listContent.getPaddingBottom() != bottom) {
                listContent.setPadding(
                        listContent.getPaddingLeft(),
                        listContent.getPaddingTop(),
                        listContent.getPaddingRight(), bottom);
            }
            ViewGroup.MarginLayoutParams lp =
                    (ViewGroup.MarginLayoutParams)
                            addTv.getLayoutParams();
            int margin = navH + Math.round(12f * d);
            if (lp.bottomMargin != margin) {
                lp.bottomMargin = margin;
                addTv.setLayoutParams(lp);
            }
        }
    }

    private void cancelPageAnim() {
        if (pageAnim != null) {
            pageAnim.cancel();
            pageAnim = null;
        }
        header.animate().cancel();
        pageList.animate().cancel();
        pagePad.animate().cancel();
        bottomNav.animate().cancel();
    }

    private void settlePageState() {
        settlePageState(true);
    }

    /** Final geometry for whichever page is current; also the
     *  instant path for restore-before-layout and onStop.
     *  {@code refreshList} false when the caller just rebuilt
     *  the list (close path) — a second rebuild on the settled
     *  frame can pop. */
    private void settlePageState(boolean refreshList) {
        pageAnimGen++;
        cancelPageAnim();
        setPageLayers(false);
        header.setAlpha(1f);
        header.setTranslationY(0f);
        pageList.setAlpha(1f);
        pageList.setTranslationY(0f);
        bottomNav.setAlpha(1f);
        bottomNav.setTranslationY(0f);
        pagePad.setAlpha(1f);
        pagePad.setTranslationY(0f);
        pagePad.setScaleX(1f);
        pagePad.setScaleY(1f);
        header.setVisibility(padOpen ? View.GONE : View.VISIBLE);
        pageList.setVisibility(padOpen ? View.GONE : View.VISIBLE);
        bottomNav.setVisibility(padOpen ? View.GONE : View.VISIBLE);
        pagePad.setVisibility(padOpen ? View.VISIBLE : View.GONE);
        syncListChromeSpace();
        if (!padOpen && refreshList) listChunk.refresh();
    }

    @Override public void onTvRemoved(String host) {
        // Unpairing the current TV stops grace + FGS as well
        // as the session (the service tick's paired-check is
        // the backstop for removals that bypass this page).
        RemoteGraceChunk.onTvRemoved(this, host);
        if (host != null && host.equals(padHost)) {
            controller.disconnect();
        }
    }

    // ---- controller listener (main thread) ----------------------

    private final RemoteUiChunk.Listener listener =
            new RemoteUiChunk.Listener() {
                @Override public void onTvFound(String name, String host) {
                    listChunk.onTvFound(name, host);
                }

                @Override public void onTvLost(String name, String host) {
                    listChunk.onTvLost(name, host);
                }

                @Override public void onDiscoveryFailed(String message) {
                    listChunk.onDiscoveryFailed(message);
                }

                @Override public void onConnectionState(int state,
                                                        String message) {
                    if (padOpen) {
                        padChunk.setStatus(state, message);
                    } else if (state
                            == RemoteUiChunk.STATE_DISCONNECTED) {
                        // Mute dimming must not survive into the
                        // next pad open (A28).
                        padChunk.resetMute();
                    }
                }

                @Override public void onVolume(int level, int max,
                                               boolean muted) {
                    if (padOpen) padChunk.onVolume(level, max, muted);
                }

                @Override public void onPower(boolean on) {
                    if (padOpen) padChunk.onPower(on);
                }

                @Override public void onKeyboardRequested() {
                    if (padOpen) padChunk.openKeyboard();
                }

                @Override public void onImeText(String text,
                        boolean passwordLikely) {
                    onImeText(text, passwordLikely,
                            text.length(), text.length());
                }

                @Override public void onImeText(String text,
                        boolean passwordLikely,
                        int selStart, int selEnd) {
                    if (padOpen) {
                        padChunk.onImeText(text, passwordLikely,
                                selStart, selEnd);
                    }
                }

                @Override public void onTvAddressChanged(
                        RemoteStoreChunk.Tv tv) {
                    padHost = tv.host;
                    // Keep the grace holder on the proven new
                    // record, or its paired-check would kill
                    // the session as "unpaired".
                    RemoteGraceChunk.onTvAddressChanged(tv);
                    padChunk.onTvAddressChanged(tv);
                }

                @Override public void onPairAgainNeeded(
                        RemoteStoreChunk.Tv tv) {
                    // Pin no longer matches: straight into
                    // re-pairing this TV (Cancel stays
                    // available) instead of a dead status line
                    // with no route forward (A8).
                    if (padOpen) closeRemote();
                    listChunk.beginRepair(tv);
                }
            };
}
