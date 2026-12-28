package neel.nex.player;

import android.animation.ValueAnimator;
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
 * lifecycle: session/discovery close when the page leaves, and
 * the controller registers itself so Settings toggle-off can
 * shut it down before wiping paired TVs + identity.
 */
public class RemoteActivity extends ThemedActivity
        implements RemoteListChunk.Host, RemotePadChunk.Host {

    private static final String STATE_PAD_HOST = "remote_pad_host";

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
    private boolean wasStopped;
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

        controller = RemoteUiChunk.create(this);
        controller.setListener(listener);
        RemoteUiChunk.registerActive(controller);
        listChunk = new RemoteListChunk(this, this);
        padChunk = new RemotePadChunk(this, this);
        listChunk.refresh();
        BottomNav.attach(this, BottomNav.REMOTE);

        if (savedInstanceState != null) {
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

    @Override protected void onResume() {
        super.onResume();
        // Re-attach so toggling the tab off elsewhere (or a
        // theme change) settles/strands exactly like Modules —
        // including from the pad page, where the pill itself
        // stays faded out (attach never touches its alpha).
        BottomNav.attach(this, BottomNav.REMOTE);
        if (!padOpen) listChunk.refresh();
    }

    @Override protected void onStop() {
        // Nothing network runs while the page is not visible:
        // session closes, discovery stops, held keys release.
        // The pad page reconnects on return via onStart.
        wasStopped = true;
        settlePageState();
        controller.releaseAllKeys();
        controller.disconnect();
        listChunk.closeAll();
        padChunk.closeAll();
        super.onStop();
    }

    @Override protected void onStart() {
        super.onStart();
        if (wasStopped && padOpen && padChunk.currentTv() != null
                && BottomNav.remoteTabShown(this)) {
            controller.connect(padChunk.currentTv());
        }
        wasStopped = false;
    }

    @Override protected void onDestroy() {
        RemoteUiChunk.unregisterActive(controller);
        controller.shutdown();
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

    @Override public void openRemote(RemoteStoreChunk.Tv tv) {
        padOpen = true;
        padHost = tv.host;
        padChunk.open(tv);
        controller.connect(tv);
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

    @Override public void closeRemote() {
        if (!padOpen) return;
        padOpen = false;
        padHost = null;
        controller.releaseAllKeys();
        controller.disconnect();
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
                    if (padOpen) padChunk.setStatus(state, message);
                }

                @Override public void onVolume(int level, int max,
                                               boolean muted) {
                    if (padOpen) padChunk.onVolume(level, max, muted);
                }

                @Override public void onPower(boolean on) {
                    // Power state has no dedicated UI; the status
                    // line already tells the truth about the link.
                }

                @Override public void onKeyboardRequested() {
                    if (padOpen) padChunk.openKeyboard();
                }

                @Override public void onImeText(String text,
                        boolean passwordLikely) {
                    if (padOpen) {
                        padChunk.onImeText(text, passwordLikely);
                    }
                }

                @Override public void onTvAddressChanged(
                        RemoteStoreChunk.Tv tv) {
                    padHost = tv.host;
                    padChunk.onTvAddressChanged(tv);
                }
            };
}
