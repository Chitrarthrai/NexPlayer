package neel.nex.player;

import android.app.Activity;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;
import android.graphics.Rect;
import android.graphics.RectF;
import android.view.View;
import android.view.ViewOutlineProvider;
import android.widget.ImageView;

import java.util.Locale;

/** User-chosen app icon (7.0.0).
 *
 *  Android launcher icons must be APK resources, so each choice is a
 *  predeclared activity-alias with its own adaptive icon (API 26+)
 *  and legacy PNGs. Stock is always the default. Exactly one alias
 *  is enabled at a time: the chosen alias is enabled first, then the
 *  others are disabled, so there is never a moment with no launcher
 *  entry. MainActivity itself is never disabled.
 *
 *  The same choice drives every in-app use of the stock icon (Home,
 *  Welcome, About, Cast artwork fallback) through the borderless
 *  full-bleed preview resources, always circle-cropped there so the
 *  in-app mark keeps one shape whichever variant is selected. Only
 *  the picker preview/options use the launcher rounded square. A module theme's custom Home header
 *  asset, when present, still replaces the Home mark only; it can no
 *  longer change or reset the launcher icon.
 *
 *  Apply commits the preference before touching PackageManager and
 *  restarts the app task/process, as the picker promises. Reconcile
 *  heals alias drift after updates without writes when already right.

  Aliases must never be removed/renamed in an update once shipped:
 *  if the enabled alias disappears while LauncherDefault is disabled,
 *  there is no launcher entry left to start from (the
 *  MY_PACKAGE_REPLACED receiver covers the launchability half).
 *  setAlias()/reconcile() therefore tolerate a missing alias and
 *  fall back to LauncherDefault instead of aborting. */
final class AppIcons {
    static final String STOCK = "stock";
    static final String SIMPLE_LIGHT = "simple_light";
    static final String SIMPLE_DARK = "simple_dark";
    static final String AURORA_LIGHT = "aurora_light";
    static final String AURORA_DARK = "aurora_dark";

    static final String[] VALUES = {
            STOCK, SIMPLE_LIGHT, SIMPLE_DARK, AURORA_LIGHT, AURORA_DARK};
    private static final String[] COMPONENTS = {
            ".LauncherDefault", ".LauncherSimpleLight",
            ".LauncherSimpleDark", ".LauncherAuroraLight",
            ".LauncherAuroraDark"};
    /** M: Remote Mode launcher identity only (coral remote
     *  icon + NexRemote label). Regular mode restores the
     *  picked/stock NexPlayer alias; the picker preference
     *  itself is never overwritten by a mode switch. */
    static final String REMOTE_COMPONENT = ".LauncherNexRemote";
    private static final String[] ALL_COMPONENTS = {
            ".LauncherDefault", ".LauncherSimpleLight",
            ".LauncherSimpleDark", ".LauncherAuroraLight",
            ".LauncherAuroraDark", REMOTE_COMPONENT};
    private static final int[] LABELS = {
            R.string.icon_stock, R.string.icon_simple_light,
            R.string.icon_simple_dark, R.string.icon_aurora_light,
            R.string.icon_aurora_dark};
    private static final int[] PREVIEWS = {
            R.drawable.app_icon_preview_stock,
            R.drawable.app_icon_preview_simple_light,
            R.drawable.app_icon_preview_simple_dark,
            R.drawable.app_icon_preview_aurora_light,
            R.drawable.app_icon_preview_aurora_dark};

    private static String cachedRoundValue;
    private static Bitmap cachedRoundBitmap;

    private AppIcons() {}

    static String normalize(String value) {
        String v = value == null ? "" : value.trim().toLowerCase(Locale.ROOT);
        for (String known : VALUES) if (known.equals(v)) return known;
        return STOCK;
    }

    static int indexOf(String value) {
        String v = normalize(value);
        for (int i = 0; i < VALUES.length; i++) {
            if (VALUES[i].equals(v)) return i;
        }
        return 0;
    }

    static String componentFor(String value) {
        return COMPONENTS[indexOf(value)];
    }

    /** M: Remote Mode -> NexRemote alias; Regular -> the
     *  picked/stock NexPlayer alias. Pure. */
    static String desiredComponent(boolean remoteMode,
                                   String picked) {
        return remoteMode ? REMOTE_COMPONENT
                : componentFor(picked);
    }

    static int labelRes(String value) {
        return LABELS[indexOf(value)];
    }

    static int previewRes(String value) {
        return PREVIEWS[indexOf(value)];
    }

    static String current(Context c) {
        return normalize(new Prefs(c).appIcon());
    }

    /** Picker preview/options: full-bleed artwork clipped to the
     *  same soft rounded square a launcher would use, never the
     *  raw file with its baked corners/white edge. */
    static void show(ImageView view, String value) {
        show(view, value, false);
    }

    /** In-app mark (Home, Welcome, About): the selected variant,
     *  always circle-cropped — Stock was round in-app, so a square
     *  variant must not change the UI shape. A theme header asset
     *  replacing the Home bitmap keeps this same round outline. */
    static void showCurrentRound(ImageView view) {
        if (view == null) return;
        if (new Prefs(view.getContext()).remoteMode()) {
            view.setImageResource(
                    R.drawable.app_icon_preview_nexremote);
            view.setScaleType(ImageView.ScaleType.CENTER_CROP);
            view.setBackground(null);
            view.setOutlineProvider(new ViewOutlineProvider() {
                @Override public void getOutline(
                        View v, Outline outline) {
                    int size = Math.min(v.getWidth(), v.getHeight());
                    if (size <= 0) {
                        outline.setRect(0, 0, Math.max(1, v.getWidth()),
                                Math.max(1, v.getHeight()));
                        return;
                    }
                    int left = (v.getWidth() - size) / 2;
                    int top = (v.getHeight() - size) / 2;
                    outline.setOval(left, top, left + size, top + size);
                }
            });
            view.setClipToOutline(true);
            return;
        }
        show(view, current(view.getContext()), true);
    }

    private static void show(ImageView view, String value,
                             boolean round) {
        if (view == null) return;
        view.setImageResource(previewRes(value));
        view.setScaleType(ImageView.ScaleType.CENTER_CROP);
        view.setBackground(null);
        view.setOutlineProvider(new ViewOutlineProvider() {
            @Override public void getOutline(View v, Outline outline) {
                int w = v.getWidth(), h = v.getHeight();
                if (w <= 0 || h <= 0) {
                    outline.setRect(0, 0, Math.max(1, w), Math.max(1, h));
                    return;
                }
                if (round) {
                    int size = Math.min(w, h);
                    int left = (w - size) / 2, top = (h - size) / 2;
                    outline.setOval(left, top, left + size, top + size);
                } else {
                    float radius = Math.min(w, h) * 0.225f;
                    outline.setRoundRect(0, 0, w, h, radius);
                }
            }
        });
        view.setClipToOutline(true);
    }

    /** Cast artwork fallback: selected variant as a circle-cropped
     *  bitmap (transparent corners), matching the in-app mark.
     *  Cached per choice; publish() runs on every state tick. */
    static synchronized Bitmap currentRoundBitmap(Context c) {
        String value = current(c);
        if (cachedRoundBitmap != null
                && value.equals(cachedRoundValue)) {
            return cachedRoundBitmap;
        }
        Bitmap src = BitmapFactory.decodeResource(
                c.getResources(), previewRes(value));
        if (src == null) return null;
        int size = Math.min(src.getWidth(), src.getHeight());
        int left = (src.getWidth() - size) / 2;
        int top = (src.getHeight() - size) / 2;
        Bitmap out = Bitmap.createBitmap(
                size, size, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(out);
        Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        canvas.drawOval(new RectF(0, 0, size, size), paint);
        paint.setXfermode(
                new PorterDuffXfermode(PorterDuff.Mode.SRC_IN));
        canvas.drawBitmap(src,
                new Rect(left, top, left + size, top + size),
                new RectF(0, 0, size, size), paint);
        cachedRoundValue = value;
        cachedRoundBitmap = out;
        return out;
    }

    /** Enable exactly the chosen alias. Returns false only when the
     *  chosen alias could not be verified enabled. */
    static boolean setAlias(Context c, String value) {
        try {
            PackageManager pm = c.getPackageManager();
            // M: mode decides; picked value untouched.
            String chosen = desiredComponent(
                    new Prefs(c).remoteMode(), value);
            // Enable first so there is never a moment with no
            // launcher entry at all. If the chosen alias was
            // deleted from the manifest in an update, enabling
            // it throws; fall back to LauncherDefault (which a
            // previous icon choice may have disabled) rather
            // than leaving the app with no launcher entry.
            try {
                setState(pm, c, chosen,
                        PackageManager.COMPONENT_ENABLED_STATE_ENABLED);
            } catch (Exception missing) {
                if (COMPONENTS[0].equals(chosen)) throw missing;
                chosen = COMPONENTS[0];
                setState(pm, c, chosen,
                        PackageManager.COMPONENT_ENABLED_STATE_ENABLED);
            }
            for (String component : ALL_COMPONENTS) {
                if (!component.equals(chosen)) {
                    // A missing non-chosen alias is already
                    // effectively disabled; it must not abort
                    // the switch after the chosen one is on.
                    try {
                        setState(pm, c, component,
                                PackageManager.COMPONENT_ENABLED_STATE_DISABLED);
                    } catch (Exception ignored) {}
                }
            }
            // Verify the whole set, not just the chosen alias: a
            // failure mid-loop must not leave two launcher entries.
            for (int attempt = 0; attempt < 2; attempt++) {
                boolean ok = true;
                for (String component : ALL_COMPONENTS) {
                    int want = component.equals(chosen)
                            ? PackageManager.COMPONENT_ENABLED_STATE_ENABLED
                            : PackageManager.COMPONENT_ENABLED_STATE_DISABLED;
                    int state;
                    try {
                        state = pm.getComponentEnabledSetting(
                                new ComponentName(c,
                                        c.getPackageName() + component));
                    } catch (Exception missing) {
                        // Deleted alias: not enabled. Wanted
                        // disabled is satisfied; wanted enabled
                        // cannot be (chosen already fell back to
                        // LauncherDefault above, so this is a
                        // genuinely broken install).
                        if (want == PackageManager
                                .COMPONENT_ENABLED_STATE_DISABLED) continue;
                        ok = false;
                        continue;
                    }
                    if (state != want) {
                        ok = false;
                        try { setState(pm, c, component, want); }
                        catch (Exception ignored) {}
                    }
                }
                if (ok) return true;
            }
            return false;
        } catch (Exception e) {
            NexLog.survived("app icon alias", e);
            return false;
        }
    }

    /** Make the enabled alias match the saved user choice. Cheap when
     *  already correct; safe on every app/themed-screen start. */
    static void reconcile(Context c) {
        try {
            String desired = desiredComponent(
                    new Prefs(c).remoteMode(), current(c));
            PackageManager pm = c.getPackageManager();
            // A desired alias deleted in an update can never be
            // enabled; the heal target is LauncherDefault (via
            // setAlias's fallback). Comparing against Default
            // also stops reconcile rewriting component state on
            // every start once Default is correctly on.
            if (!componentExists(pm, c, desired)) {
                desired = COMPONENTS[0];
            }
            for (String component : ALL_COMPONENTS) {
                boolean enabled;
                try {
                    int state = pm.getComponentEnabledSetting(
                            new ComponentName(c,
                                    c.getPackageName() + component));
                    enabled = state == PackageManager
                                .COMPONENT_ENABLED_STATE_ENABLED
                            || (state == PackageManager
                                .COMPONENT_ENABLED_STATE_DEFAULT
                                && COMPONENTS[0].equals(component));
                } catch (Exception missing) {
                    // Alias deleted in an update: not enabled.
                    // For the others that is the wanted state.
                    // (Previously this threw out of reconcile,
                    // so a disabled LauncherDefault was never
                    // re-enabled.)
                    enabled = false;
                }
                if (enabled != component.equals(desired)) {
                    setAlias(c, current(c));
                    return;
                }
            }
        } catch (Exception ignored) {}
    }

    private static boolean componentExists(PackageManager pm,
                                           Context c, String component) {
        try {
            pm.getComponentEnabledSetting(new ComponentName(c,
                    c.getPackageName() + component));
            return true;
        } catch (Exception missing) {
            return false;
        }
    }

    /** Commit + switch alias + restart. On failure the previous
     *  preference and alias are restored and false is returned. */
    static boolean applyAndRestart(Activity activity, String value) {
        String chosen = normalize(value);
        String previous = current(activity);
        Prefs prefs = new Prefs(activity);
        if (!prefs.setAppIcon(chosen)) return false;
        if (!setAlias(activity, chosen)) {
            prefs.setAppIcon(previous);
            setAlias(activity, previous);
            return false;
        }
        Intent restart = Intent.makeRestartActivityTask(
                new ComponentName(activity, MainActivity.class));
        activity.startActivity(restart);
        activity.finishAffinity();
        Runtime.getRuntime().exit(0);
        return true;
    }

    private static void setState(PackageManager pm, Context c,
                                 String component, int state) {
        pm.setComponentEnabledSetting(
                new ComponentName(c, c.getPackageName() + component),
                state, PackageManager.DONT_KILL_APP);
    }
}
