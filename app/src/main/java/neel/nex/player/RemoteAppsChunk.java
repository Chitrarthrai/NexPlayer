package neel.nex.player;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.app.Activity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.animation.OvershootInterpolator;
import android.view.animation.PathInterpolator;

import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.view.WindowInsetsControllerCompat;

/**
 * Apps side panel on the remote page (Neel's fascinating
 * feature): the Apps button in the old voice slot opens a
 * thin, low right panel — Crunchyroll, YouTube, NexPlayer
 * vertically, cross at the panel bottom — over a flat
 * solid theme backdrop (white light / dark dark /
 * dimm dimm, nexBg). No blur. Tapping an app launches it on the
 * TV (app-link, RemoteSessionChunk.launchApp) and the panel
 * auto-returns to the normal remote; X / outside tap / Back
 * close it the same way.
 *
 * Geometry (Neel's corrections to the approved preview):
 * panel 104dp wide, 260dp tall, bottom margin 53dp
 * (raised ~15% per Neel, 7.0.13 feedback), still covering
 * the Apps button at rest. The animation
 * origin is that button centre: the panel scales up about
 * it with a bouncy overshoot, so it grows out of the button
 * it covers. Extra nav-inset clearance on the pad page
 * shifts the panel bottom by the same amount, once, before
 * the animation starts.
 *
 * Frame rate: flat solid backdrop,
 * only alpha crossfades. The animator touches alpha/scale
 * only (zero layout calls), panel + backdrop ride hardware
 * layers during the animation, start frame is seeded before
 * anything becomes visible, reversal continues from the
 * current openness with proportional duration, and item
 * taps are disabled while animating so nothing lands on a
 * half-open panel.
 *
 * Packages verified (APKMirror Android TV listings, both
 * halves of the 50/50 split): Crunchyroll TV and YouTube
 * for Android TV; NexPlayer is our TV applicationId. The
 * launch link needs nothing else, and no acknowledgement
 * comes back over Remote v2, so auto-return never waits.
 */
final class RemoteAppsChunk {

    interface Host {
        /** Launch pkg on the TV; false = not connected. */
        boolean launchApp(String pkg);
        /** Panel opened: wake/reconnect hint, no frame. */
        default void onPanelOpen() {}
    }

    static final String PKG_CRUNCHYROLL = "com.crunchyroll.crunchyroid";
    /** YouTube for Android TV (not the paid YouTube TV service). */
    static final String PKG_YOUTUBE = "com.google.android.youtube.tv";
    /** NexPlayerTV applicationId (never the phone test id). */
    static final String PKG_NEXPLAYER = "neel.nex.player";

    /**
     * Package-id gate (VAPT L8): dot-separated segments of
     * letters/digits/underscore, each starting with a letter,
     * at least two segments, sane length. Anything else —
     * query/fragment smuggling, slashes, spaces — is refused
     * before it can become a launch link. Pure, guard-tested.
     */
    static boolean isValidPackage(String pkg) {
        if (pkg == null || pkg.length() < 3 || pkg.length() > 255) {
            return false;
        }
        String[] parts = pkg.split("\\.", -1);
        if (parts.length < 2) return false;
        for (String part : parts) {
            if (part.isEmpty() || !Character.isLetter(part.charAt(0))) {
                return false;
            }
            for (int i = 1; i < part.length(); i++) {
                char c = part.charAt(i);
                if (!Character.isLetterOrDigit(c) && c != '_') {
                    return false;
                }
            }
        }
        return true;
    }

    static String launchLink(String pkg) {
        if (!isValidPackage(pkg)) {
            throw new IllegalArgumentException("bad package id");
        }
        return "market://launch?id=" + pkg;
    }

    /** Pivot fraction of {@code point} inside [start, start+size],
     *  clamped 0..1; degenerate size centres. Pure, guard-tested. */
    static float pivotFraction(float point, float start, float size) {
        if (size <= 0f) return 0.5f;
        float f = (point - start) / size;
        return Math.max(0f, Math.min(1f, f));
    }

    /** K: how far the overlay must extend past the padded
     *  root on one side to reach the physical screen edge:
     *  the larger of the system-bar and cutout insets on
     *  that side (the root is padded by exactly that much).
     *  Pure, guard-tested. */
    static int edgeExtension(int barInset, int cutoutInset) {
        return Math.max(0, Math.max(barInset, cutoutInset));
    }

    private static final long OPEN_MS = 480L;
    private static final long CLOSE_MS = 320L;
    private static final float START_SCALE = 0.58f;

    private final Activity a;
    private final Host host;
    private final View overlay;
    private final View backdrop;
    private final View panel;
    private final View appsButton;
    private final View pagePad;
    private final View[] items;

    private boolean open;
    private float openness;
    private ValueAnimator anim;
    private int animGen;
    // K: overlay extension past the padded root (px), so the
    // flat backdrop reaches the physical edges under the transparent
    // bars instead of stopping at the root padding and
    // leaving a black status strip. rightExt also shifts the
    // panel's end margin so it stays on the Apps button.
    private int rightExt;

    RemoteAppsChunk(Activity activity, Host host) {
        this.a = activity;
        this.host = host;
        overlay = a.findViewById(R.id.remoteAppsOverlay);
        backdrop = a.findViewById(R.id.remoteAppsBackdrop);
        panel = a.findViewById(R.id.remoteAppsPanel);
        appsButton = a.findViewById(R.id.remoteApps);
        pagePad = a.findViewById(R.id.remotePagePad);
        items = new View[]{
                a.findViewById(R.id.remoteAppCrunchyroll),
                a.findViewById(R.id.remoteAppYoutube),
                a.findViewById(R.id.remoteAppNexplayer),
                a.findViewById(R.id.remoteAppsClose)};
        appsButton.setOnClickListener(v -> toggle());
        backdrop.setOnClickListener(v -> close());
        items[0].setOnClickListener(v -> launch(PKG_CRUNCHYROLL));
        items[1].setOnClickListener(v -> launch(PKG_YOUTUBE));
        items[2].setOnClickListener(v -> launch(PKG_NEXPLAYER));
        items[3].setOnClickListener(v -> close());
    }

    /** Open OR still closing: Back during the close
     *  animation closes just the panel, not the whole pad
     *  (A23). toggle() reads the raw field, so tapping Apps
     *  mid-close still reverses into opening. */
    boolean isOpen() { return open || anim != null; }

    private void toggle() {
        if (open) close(); else openPanel();
    }

    private void launch(String pkg) {
        // Launch first, then the same close animation back to
        // the normal remote (auto-return, no waiting for an
        // ack that never comes).
        host.launchApp(pkg);
        close();
    }

    void openPanel() {
        if (open && anim == null) return;
        host.onPanelOpen();
        boolean reversing = anim != null;
        float from = reversing ? openness : 0f;
        cancelAnim();
        open = true;
        if (!reversing) {
            syncPanelBottom();
        }
        setItemsEnabled(false);
        setLayers(true);
        applyFrame(from);
        // K: extend under the bars BEFORE the overlay shows
        // or the bars hide, so no frame ever draws the black
        // strip the padded root used to leave at the top.
        extendOverlayToEdges();
        overlay.setVisibility(View.VISIBLE);
        setStatusBarHidden(true);
        // Pivot = clicked button centre, in panel coordinates,
        // measured after the overlay is laid out; seed again
        // with the real pivot before the animator's first tick
        // so no frame draws at the wrong origin.
        overlay.post(() -> {
            if (!open) return;
            seedPivot();
            applyFrame(openness);
        });
        seedPivot();
        animateTo(1f, from, true);
    }

    void close() {
        if (!open && anim == null) return;
        // X: status stays gone over the fading backdrop;
        // it returns at settleClosed, nothing shifts.
        float from = openness;
        cancelAnim();
        open = false;
        setItemsEnabled(false);
        setLayers(true);
        applyFrame(from);
        overlay.setVisibility(View.VISIBLE);
        animateTo(0f, from, false);
    }

    /** Instant settled-closed (onStop / page close / typing):
     *  no animation, transforms exact. */
    void closeInstant() {
        setStatusBarHidden(false);
        resetOverlayExtension();
        cancelAnim();
        open = false;
        openness = 0f;
        setLayers(false);
        applyFrame(0f);
        overlay.setVisibility(View.GONE);
    }

    // X (1368, Neel's call): the status bar GOES while
    // the panel is open — its icons over the backdrop were
    // the red-marked strip. What shows instead is the
    // theme background picked from the app UI: the flat
    // backdrop + overlay are opaque nexBg (white light /
    // black dark / ivory dimm) extended under the notch
    // (W cutout mode + extendOverlayToEdges), and the
    // window background is nexBg too, so the notch area
    // is seamless theme colour, never a black letterbox.
    // Status only: the gesture/nav bar stays. Insets are
    // read ignoring visibility (BottomNav), so hiding
    // shifts nothing — no V flicker. Restored on settle
    // close / instant close, never mid-animation.
    private boolean statusHidden;

    private void setStatusBarHidden(boolean hide) {
        if (hide == statusHidden) return;
        Window window = a.getWindow();
        if (window == null) return;
        statusHidden = hide;
        int bg = Themes.color(a, R.attr.nexBg) | 0xFF000000;
        window.setStatusBarColor(bg);
        overlay.setBackgroundColor(bg);
        backdrop.setBackgroundColor(bg);
        WindowInsetsControllerCompat ctl =
                WindowCompat.getInsetsController(
                        window, window.getDecorView());
        ctl.setSystemBarsBehavior(WindowInsetsControllerCompat
                .BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
        if (hide) {
            ctl.hide(WindowInsetsCompat.Type.statusBars());
        } else {
            ctl.show(WindowInsetsCompat.Type.statusBars());
            window.setStatusBarColor(
                    android.graphics.Color.TRANSPARENT);
        }
    }

    /** K zoom-fill geometry, once on open (never per frame):
     *  the activity root is padded by the status/cutout
     *  insets (BottomNav), so a match_parent overlay stops
     *  below the status bar — that gap was the black border
     *  in Neel's shot. Negative top/start/end margins grow
     *  the overlay back out to the physical edges; the flat
     *  solid backdrop fills the taller area, and the panel
     *  end margin grows by
     *  the same right extension so it stays exactly on the
     *  Apps button. Bottom needs none: the root has no
     *  bottom padding, the overlay already reaches the
     *  navigation area. */
    private void extendOverlayToEdges() {
        WindowInsetsCompat insets =
                ViewCompat.getRootWindowInsets(overlay);
        if (insets == null) {
            insets = ViewCompat.getRootWindowInsets(pagePad);
        }
        int top = 0, left = 0, right = 0;
        if (insets != null) {
            Insets bars = insets.getInsetsIgnoringVisibility(
                    WindowInsetsCompat.Type.systemBars());
            Insets cutout = insets.getInsets(
                    WindowInsetsCompat.Type.displayCutout());
            top = edgeExtension(bars.top, cutout.top);
            left = edgeExtension(bars.left, cutout.left);
            right = edgeExtension(bars.right, cutout.right);
        }
        rightExt = right;
        ViewGroup.MarginLayoutParams lp =
                (ViewGroup.MarginLayoutParams)
                        overlay.getLayoutParams();
        if (lp.topMargin != -top || lp.leftMargin != -left
                || lp.rightMargin != -right) {
            lp.topMargin = -top;
            lp.leftMargin = -left;
            lp.rightMargin = -right;
            overlay.setLayoutParams(lp);
        }
        syncPanelBottom();
    }

    /** Settled closed / instant close: overlay back to the
     *  padded root exactly, so nothing about the resting
     *  layout changed while the panel was away. */
    private void resetOverlayExtension() {
        rightExt = 0;
        ViewGroup.MarginLayoutParams lp =
                (ViewGroup.MarginLayoutParams)
                        overlay.getLayoutParams();
        if (lp.topMargin != 0 || lp.leftMargin != 0
                || lp.rightMargin != 0) {
            lp.topMargin = 0;
            lp.leftMargin = 0;
            lp.rightMargin = 0;
            overlay.setLayoutParams(lp);
        }
        syncPanelBottom();
    }


    private void animateTo(final float target, float from,
            boolean opening) {
        final int gen = ++animGen;
        long full = opening ? OPEN_MS : CLOSE_MS;
        long duration = Math.max(1L,
                Math.round(full * Math.abs(target - from)));
        anim = ValueAnimator.ofFloat(from, target);
        anim.setDuration(duration);
        // Bouncy on the way in (overshoot past full size, then
        // settle), smooth fast-out on the way back.
        anim.setInterpolator(opening
                ? new OvershootInterpolator(1.35f)
                : new PathInterpolator(0.2f, 0f, 0f, 1f));
        anim.addUpdateListener(an -> {
            if (gen != animGen) return;
            applyFrame((float) an.getAnimatedValue());
        });
        anim.addListener(new AnimatorListenerAdapter() {
            @Override public void onAnimationEnd(Animator an) {
                if (gen != animGen) return;
                anim = null;
                if (target == 1f && open) settleOpen();
                else if (target == 0f && !open) settleClosed();
            }
        });
        anim.start();
    }

    /** One animation frame at openness {@code t} (overshoot
     *  may push it past 1 while opening). Alpha/scale ONLY —
     *  no layout params, no padding, no requestLayout — so
     *  every frame is render-node compositing. */
    private void applyFrame(float t) {
        openness = t;
        float alpha = Math.max(0f, Math.min(1f, t));
        backdrop.setAlpha(alpha);
        panel.setAlpha(alpha);
        float scale = START_SCALE + (1f - START_SCALE) * t;
        panel.setScaleX(scale);
        panel.setScaleY(scale);
    }

    private void settleOpen() {
        openness = 1f;
        applyFrame(1f);
        setLayers(false);
        setItemsEnabled(true);
        panel.requestFocus();
    }

    private void settleClosed() {
        openness = 0f;
        applyFrame(0f);
        setLayers(false);
        overlay.setVisibility(View.GONE);
        setStatusBarHidden(false);
        // X: status returns only once settled, so settle only shrinks the
        // overlay back inside the padded root — invisible
        // while the overlay is gone.
        resetOverlayExtension();
    }

    private void cancelAnim() {
        // V flicker fix: ValueAnimator.cancel() fires
        // onAnimationEnd synchronously. Bump the generation
        // FIRST so the cancelled animator's listener is
        // stale and cannot settleClosed()/settleOpen()
        // mid-reversal — that showed the bars and hid the overlay
        // for a frame on every direction change (7.7.6
        // video: open/close flicker loop, status flicker).
        animGen++;
        if (anim != null) {
            anim.cancel();
            anim = null;
        }
    }

    private void setLayers(boolean on) {
        int type = on ? View.LAYER_TYPE_HARDWARE
                : View.LAYER_TYPE_NONE;
        panel.setLayerType(type, null);
        backdrop.setLayerType(type, null);
    }

    private void setItemsEnabled(boolean enabled) {
        for (View item : items) item.setEnabled(enabled);
    }

    /** Raised panel position holds even when the pad page
     *  carries extra nav-inset clearance beyond the 40dp
     *  reference: shift the panel bottom by the same extra.
     *  Runs once on open, never per frame. */
    private void syncPanelBottom() {
        float d = a.getResources().getDisplayMetrics().density;
        int extra = Math.max(0,
                pagePad.getPaddingBottom() - Math.round(40f * d));
        ViewGroup.MarginLayoutParams lp =
                (ViewGroup.MarginLayoutParams) panel.getLayoutParams();
        int margin = Math.round(53f * d) + extra;
        // K: overlay grew rightExt past the root's end edge;
        // the panel margin grows by the same amount so the
        // panel stays pixel-on the Apps button.
        int endMargin = Math.round(12f * d) + rightExt;
        if (lp.bottomMargin != margin
                || lp.getMarginEnd() != endMargin) {
            lp.bottomMargin = margin;
            lp.setMarginEnd(endMargin);
            panel.setLayoutParams(lp);
        }
    }

    /** Scale origin = the clicked button's centre. Measured
     *  in window coordinates so overlay/pad offsets cancel. */
    private void seedPivot() {
        if (panel.getWidth() <= 0 || panel.getHeight() <= 0) return;
        int[] btn = new int[2];
        int[] pnl = new int[2];
        appsButton.getLocationInWindow(btn);
        panel.getLocationInWindow(pnl);
        float btnCx = btn[0] + appsButton.getWidth() / 2f;
        float btnCy = btn[1] + appsButton.getHeight() / 2f;
        panel.setPivotX(pivotFraction(btnCx, pnl[0],
                panel.getWidth()) * panel.getWidth());
        panel.setPivotY(pivotFraction(btnCy, pnl[1],
                panel.getHeight()) * panel.getHeight());
    }

}
