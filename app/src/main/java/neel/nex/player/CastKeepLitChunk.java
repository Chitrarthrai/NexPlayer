package neel.nex.player;

import android.app.Activity;
import android.view.WindowManager;

/** BB: Cast control "Keep Screen Lit". ON keeps the page
 *  lit (no idle black, no screen timeout); OFF is the
 *  current black-after-idle behaviour. Default OFF. */
final class CastKeepLitChunk {
    private CastKeepLitChunk() {}

    static boolean on(Activity a) {
        return new Prefs(a).castKeepScreenLit();
    }

    static void apply(Activity a) {
        try {
            if (on(a))
                a.getWindow().addFlags(
                        WindowManager.LayoutParams
                                .FLAG_KEEP_SCREEN_ON);
            else clear(a);
        } catch (Throwable ignored) {}
    }

    static void clear(Activity a) {
        try {
            a.getWindow().clearFlags(
                    WindowManager.LayoutParams
                            .FLAG_KEEP_SCREEN_ON);
        } catch (Throwable ignored) {}
    }

    static void set(Activity a, boolean on) {
        new Prefs(a).setCastKeepScreenLit(on);
        apply(a);
    }
}
