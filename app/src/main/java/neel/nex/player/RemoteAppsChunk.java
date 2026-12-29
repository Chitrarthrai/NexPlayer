package neel.nex.player;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.ColorMatrix;
import android.graphics.ColorMatrixColorFilter;
import android.graphics.Paint;
import android.graphics.RenderEffect;
import android.graphics.Shader;
import android.os.Build;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.OvershootInterpolator;
import android.view.animation.PathInterpolator;
import android.widget.ImageView;

/**
 * Apps side panel on the remote page (Neel's fascinating
 * feature): the Apps button in the old voice slot opens a
 * thin, low right panel — Crunchyroll, YouTube, NexPlayer
 * vertically, cross at the panel bottom — over the whole
 * remote frosted-blurred. Tapping an app launches it on the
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
 * Frame rate (same rules as the page transition): the
 * frosted blur: remote snapshotted once on open at 1/3
 * scale, native GPU RenderEffect blur on API 31+ (stronger
 * pre-calculated box blur below), only alpha crossfades. The animator touches alpha/scale
 * only (zero layout calls), panel + snapshot ride hardware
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

    private static final long OPEN_MS = 480L;
    private static final long CLOSE_MS = 320L;
    private static final float START_SCALE = 0.58f;

    private final Activity a;
    private final Host host;
    private final View overlay;
    private final ImageView blur;
    private final View panel;
    private final View appsButton;
    private final View pagePad;
    private final View[] items;

    private boolean open;
    private float openness;
    private ValueAnimator anim;
    private int animGen;
    private Bitmap snapshot;

    RemoteAppsChunk(Activity activity, Host host) {
        this.a = activity;
        this.host = host;
        overlay = a.findViewById(R.id.remoteAppsOverlay);
        blur = a.findViewById(R.id.remoteAppsBlur);
        panel = a.findViewById(R.id.remoteAppsPanel);
        appsButton = a.findViewById(R.id.remoteApps);
        pagePad = a.findViewById(R.id.remotePagePad);
        items = new View[]{
                a.findViewById(R.id.remoteAppCrunchyroll),
                a.findViewById(R.id.remoteAppYoutube),
                a.findViewById(R.id.remoteAppNexplayer),
                a.findViewById(R.id.remoteAppsClose)};
        appsButton.setOnClickListener(v -> toggle());
        blur.setOnClickListener(v -> close());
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
            // Pre-calculated frosted blur: snapshot + blur the
            // remote ONCE, before the first frame. Also shift
            // the panel bottom by any extra nav clearance the
            // pad page carries, so panel mid stays on the
            // button centre. Both are one-time layout/draw
            // work outside the animator.
            captureSnapshot();
            syncPanelBottom();
        }
        setItemsEnabled(false);
        setLayers(true);
        applyFrame(from);
        overlay.setVisibility(View.VISIBLE);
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
     *  no animation, snapshot recycled, transforms exact. */
    void closeInstant() {
        animGen++;
        cancelAnim();
        open = false;
        openness = 0f;
        setLayers(false);
        applyFrame(0f);
        overlay.setVisibility(View.GONE);
        recycleSnapshot();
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
        blur.setAlpha(alpha);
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
        recycleSnapshot();
    }

    private void cancelAnim() {
        if (anim != null) {
            anim.cancel();
            anim = null;
        }
    }

    private void setLayers(boolean on) {
        int type = on ? View.LAYER_TYPE_HARDWARE
                : View.LAYER_TYPE_NONE;
        panel.setLayerType(type, null);
        blur.setLayerType(type, null);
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
        if (lp.bottomMargin != margin) {
            lp.bottomMargin = margin;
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

    // ---- pre-calculated frosted blur ---------------------------

    /** Snapshot the WHOLE remote page once at 1/4 scale and
     *  blur it before the animation starts.
     *
     *  7.0.14 bug (Neel's marked shot): the snapshot bitmap
     *  was transparent wherever the page itself has no
     *  background (pagePad is transparent over the root's
     *  nexBg), so the sharp live UI showed straight through
     *  the frost — "Connected" stayed readable, button edges
     *  stayed crisp, only opaque glyphs blurred. Fix: fill
     *  the bitmap OPAQUE with nexBg before drawing the page,
     *  and give the blur view the same opaque background, so
     *  nothing behind can show through anywhere. Stronger
     *  frost on top: smaller snapshot, bigger native radius,
     *  heavier theme wash. Still one pre-calculated snapshot,
     *  only alpha crossfades — no live per-frame blur. */
    private void captureSnapshot() {
        recycleSnapshot();
        int bg = Themes.color(a, R.attr.nexBg) | 0xFF000000;
        int w = pagePad.getWidth();
        int h = pagePad.getHeight();
        if (w <= 0 || h <= 0) {
            blur.setImageBitmap(null);
            blur.setBackgroundColor(bg);
            return;
        }
        // Cap the snapshot (A23): the frost needs no more,
        // and the cap bounds the main-thread draw + pre-31
        // box blur on large/low-memory displays.
        int sw = Math.max(1, w / 4);
        int sh = Math.max(1, h / 4);
        float cap = Math.min(1f, Math.min(360f / sw, 640f / sh));
        sw = Math.max(1, Math.round(sw * cap));
        sh = Math.max(1, Math.round(sh * cap));
        Bitmap bmp;
        try {
            bmp = Bitmap.createBitmap(sw, sh,
                    Bitmap.Config.ARGB_8888);
            Canvas canvas = new Canvas(bmp);
            canvas.drawColor(bg);
            canvas.scale(sw / (float) w, sh / (float) h);
            pagePad.draw(canvas);
            if (Build.VERSION.SDK_INT < 31) {
                // Pre-31 fallback: stronger pre-calculated blur.
                boxBlur(bmp, 12);
                boxBlur(bmp, 12);
                boxBlur(bmp, 12);
            }
        } catch (OutOfMemoryError oom) {
            // Frost degrades to the opaque theme wash; opening
            // the panel must never crash for a backdrop.
            blur.setImageBitmap(null);
            blur.setBackgroundColor(bg);
            return;
        }
        int lum = (((bg >> 16) & 0xFF) * 299
                + ((bg >> 8) & 0xFF) * 587
                + (bg & 0xFF) * 114) / 1000;
        Paint wash = new Paint();
        wash.setColor(lum < 90 ? 0x61000000 : 0x47FFFFFF);
        new Canvas(bmp).drawRect(0, 0, sw, sh, wash);
        snapshot = bmp;
        blur.setBackgroundColor(bg);
        blur.setImageBitmap(bmp);
        if (Build.VERSION.SDK_INT >= 31) {
            // Native Android blur (GPU RenderEffect), static
            // radius on the snapshot; only alpha crossfades,
            // so it stays light during the animation.
            ColorMatrix sat = new ColorMatrix();
            sat.setSaturation(1.18f);
            blur.setRenderEffect(RenderEffect.createChainEffect(
                    RenderEffect.createBlurEffect(
                            45f, 45f, Shader.TileMode.CLAMP),
                    RenderEffect.createColorFilterEffect(
                            new ColorMatrixColorFilter(sat))));
        }
    }

    private void recycleSnapshot() {
        if (Build.VERSION.SDK_INT >= 31) {
            blur.setRenderEffect(null);
        }
        blur.setImageBitmap(null);
        if (snapshot != null) {
            snapshot.recycle();
            snapshot = null;
        }
    }

    /** Separable box blur in place (horizontal then vertical),
     *  edge-clamped. Runs on the 1/3 snapshot only, once. */
    private static void boxBlur(Bitmap bmp, int radius) {
        int w = bmp.getWidth();
        int h = bmp.getHeight();
        int[] px = new int[w * h];
        bmp.getPixels(px, 0, w, 0, 0, w, h);
        int[] tmp = new int[w * h];
        blurAxis(px, tmp, w, h, radius, true);
        blurAxis(tmp, px, w, h, radius, false);
        bmp.setPixels(px, 0, w, 0, 0, w, h);
    }

    private static void blurAxis(int[] src, int[] dst,
            int w, int h, int radius, boolean horizontal) {
        int window = radius * 2 + 1;
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                long a = 0, r = 0, g = 0, b = 0;
                for (int k = -radius; k <= radius; k++) {
                    int sx = horizontal
                            ? clamp(x + k, w) : x;
                    int sy = horizontal
                            ? y : clamp(y + k, h);
                    int c = src[sy * w + sx];
                    a += (c >>> 24) & 0xFF;
                    r += (c >> 16) & 0xFF;
                    g += (c >> 8) & 0xFF;
                    b += c & 0xFF;
                }
                dst[y * w + x] = (int) ((a / window) << 24
                        | (r / window) << 16
                        | (g / window) << 8
                        | (b / window));
            }
        }
    }

    private static int clamp(int v, int size) {
        return v < 0 ? 0 : (v >= size ? size - 1 : v);
    }
}
