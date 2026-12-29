package neel.nex.player;

import android.widget.ImageView;

import androidx.core.widget.ImageViewCompat;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

/** Neel's thickened Cast icons (7.5.2, approved), used
 *  exactly as files everywhere in the host app: white on
 *  dark surfaces and black on light surfaces while normal /
 *  disconnected, orangish while a TV session is active
 *  (selecting/connecting included, matching the old accent
 *  state boundary in CastHeader.connected()) regardless of
 *  surface. NO backing disc anywhere — the light disc
 *  behind exact black on dark read blobby and was
 *  rejected; the white file replaces it.
 *
 *  No recolour and no redraw: the PNGs live byte-identical
 *  in drawable-nodpi, and every caller must clear BOTH the
 *  AppCompat image tint (styles/layouts tint header and
 *  sheet icons) and any color filter, or Android would
 *  SRC_IN-recolour the supplied artwork. apply() is the
 *  one place that guarantees that, and it never touches
 *  the view background (ripple stays as laid out).
 *
 *  Callers pass the actual surface colour behind the icon
 *  (header nexBg / player black, tile nexAccentSoft /
 *  palette accentSoft, sheet nexCard, cast screen palette
 *  background); apply() picks black vs white by that
 *  surface's luminance. */
final class CastIconChunk {
    private CastIconChunk() {}

    /** Relative-luminance crossover where black and white
     *  glyphs have equal contrast ((L+.05)^2 = .05*1.05):
     *  below it white wins, above it black wins. */
    private static final double DARK_SURFACE = 0.18;

    /** Light-surface default (layout placeholders); prefer
     *  the surface-aware overload at every real surface. */
    static int resource(boolean connected) {
        return resource(connected, 0xFFFFFFFF);
    }

    static int resource(boolean connected, int surfaceColor) {
        if (connected) return R.drawable.ic_cast_connected;
        return ThemeEngine.luminance(surfaceColor) < DARK_SURFACE
                ? R.drawable.ic_cast_normal_white
                : R.drawable.ic_cast_normal;
    }

    /** Engine stage -> active icon. Selected-or-beyond is
     *  the existing session boundary (error/device-lost keep
     *  the active icon until the session is cleared, exactly
     *  as the old accent tint behaved). */
    static boolean activeStage(String stage) {
        return CastUtil.isSelectedPlus(stage);
    }

    /** Non-header surfaces that must follow live state
     *  without a rebuild (Modules list/detail tile), each
     *  with the surface colour behind it so the black /
     *  white choice stays right on refresh. */
    private static final class Registered {
        final WeakReference<ImageView> view;
        final int surfaceColor;
        Registered(ImageView v, int surface) {
            view = new WeakReference<>(v);
            surfaceColor = surface;
        }
    }
    private static final List<Registered> REGISTERED =
            new ArrayList<>();

    static void register(ImageView view, int surfaceColor) {
        if (view == null) return;
        synchronized (REGISTERED) {
            for (Registered r : REGISTERED)
                if (r.view.get() == view) return;
            REGISTERED.add(new Registered(view, surfaceColor));
        }
    }

    static void refreshRegistered(boolean connected) {
        List<Registered> live = new ArrayList<>();
        synchronized (REGISTERED) {
            Iterator<Registered> it = REGISTERED.iterator();
            while (it.hasNext()) {
                Registered r = it.next();
                if (r.view.get() == null) it.remove();
                else live.add(r);
            }
        }
        for (Registered r : live)
            apply(r.view.get(), connected, r.surfaceColor);
    }

    /** Portrait cast screen: both icons follow engine stage. */
    static void applyStage(String stage, ImageView icon,
                           ImageView glyph, int iconSurface,
                           int glyphSurface) {
        boolean active = activeStage(stage);
        apply(icon, active, iconSurface);
        apply(glyph, active, glyphSurface);
    }

    /** Light-surface default; real surfaces pass theirs. */
    static void apply(ImageView view, boolean connected) {
        apply(view, connected, 0xFFFFFFFF);
    }

    static void apply(ImageView view, boolean connected,
                      int surfaceColor) {
        if (view == null) return;
        ImageViewCompat.setImageTintList(view, null);
        view.setColorFilter(null);
        view.setScaleType(ImageView.ScaleType.FIT_CENTER);
        view.setImageResource(resource(connected, surfaceColor));
    }
}
