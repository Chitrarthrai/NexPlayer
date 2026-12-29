package neel.nex.player;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.Properties;

import neel.nex.player.modules.host.ModuleHost;

/** Host theme engine (5.0.15-test, extended 5.0.16-test): a
 *  Themes module supplies a generic ThemeSpec — palette colours,
 *  blur|solid mode, blur intensity, signed wallpaper/accent and
 *  icon-slot assets — through the contract; the host applies it
 *  app-wide and remembers the previous host theme so removing the
 *  theme — or deleting the module — restores it cleanly. The
 *  launcher icon is the user's Settings > Icons choice and is
 *  never changed by a module theme.
 *  State lives in private files/module-theme plus a version
 *  counter in prefs, so an app update keeps the applied theme
 *  and installed modules untouched; a spec stored by an older
 *  host loads with defaults for the new fields. */
public final class ThemeEngine {
    static final String PREF_VERSION = "module_theme_version";
    private static final String DIR = "module-theme";

    public static final class Active {
        public final String moduleId, themeId, name;
        public final ModuleHost.Palette palette;
        public final int cornerRadiusDp;
        public final File wallpaper, accent;
        /** ModuleHost.ThemeSpec.MODE_BLUR / MODE_SOLID. */
        public final String mode;
        /** 0..100, blur mode only. */
        public final int blurIntensity;
        /** Legacy stored launcher slot; inert since 7.0.0. */
        public final String launcherAlias;
        /** Icon slot (ThemeIcons.SLOT_*) -> stored asset file;
         *  only slots the maker filled are present. */
        public final Map<String, File> icons;
        /** BLUR_* style; frost for specs stored before 5.0.18. */
        public final String blurStyle;
        public final boolean refreshInvert;
        /** Nav pill colour; 0 = palette surface. */
        public final int navColor;
        Active(String moduleId, String themeId, String name,
               ModuleHost.Palette palette, int cornerRadiusDp,
               File wallpaper, File accent, String mode, int blurIntensity,
               String launcherAlias, Map<String, File> icons) {
            this(moduleId, themeId, name, palette, cornerRadiusDp, wallpaper,
                    accent, mode, blurIntensity, launcherAlias, icons,
                    ModuleHost.ThemeSpec.BLUR_FROST, false, 0);
        }
        Active(String moduleId, String themeId, String name,
               ModuleHost.Palette palette, int cornerRadiusDp,
               File wallpaper, File accent, String mode, int blurIntensity,
               String launcherAlias, Map<String, File> icons,
               String blurStyle, boolean refreshInvert, int navColor) {
            this.moduleId = moduleId; this.themeId = themeId; this.name = name;
            this.palette = palette; this.cornerRadiusDp = cornerRadiusDp;
            this.wallpaper = wallpaper; this.accent = accent;
            this.mode = ModuleHost.ThemeSpec.normalizeMode(mode);
            this.blurIntensity = Math.max(0, Math.min(100, blurIntensity));
            this.launcherAlias =
                    ModuleHost.ThemeSpec.normalizeLauncher(launcherAlias);
            this.icons = icons == null ? new HashMap<>() : icons;
            this.blurStyle = ModuleHost.ThemeSpec.normalizeBlurStyle(blurStyle);
            this.refreshInvert = refreshInvert;
            this.navColor = navColor;
        }
        public boolean blurMode() {
            return ModuleHost.ThemeSpec.MODE_BLUR.equals(mode);
        }
    }

    /** Asset-slot keys shared by HostBridge/apply/storage. */
    static final String ASSET_WALLPAPER = "wallpaper";
    static final String ASSET_ACCENT = "accent";
    private static final String[] ICON_SLOTS = {
            ThemeIcons.SLOT_HEADER, ThemeIcons.SLOT_REFRESH,
            ThemeIcons.SLOT_NAV_HOME,
            ThemeIcons.SLOT_NAV_VIDEOS, ThemeIcons.SLOT_NAV_NETWORK,
            ThemeIcons.SLOT_NAV_MODULES, ThemeIcons.SLOT_NAV_SETTINGS};

    private static Active cached;
    private static boolean cacheLoaded;

    private ThemeEngine() {}

    static File dir(Context c) {
        File d = new File(c.getFilesDir(), DIR);
        if (!d.exists()) d.mkdirs();
        return d;
    }

    public static synchronized Active active(Context c) {
        if (!cacheLoaded) { cacheLoaded = true; cached = load(c); }
        return cached;
    }

    private static Active load(Context c) {
        try {
            File f = new File(dir(c), "spec.properties");
            if (!f.isFile()) return null;
            Properties p = new Properties();
            try (FileInputStream in = new FileInputStream(f)) { p.load(in); }
            ModuleHost.Palette pal = new ModuleHost.Palette(
                    getInt(p, "background"), getInt(p, "surface"),
                    getInt(p, "text"), getInt(p, "secondary"),
                    getInt(p, "accent"), getInt(p, "focus"),
                    getInt(p, "border"), getInt(p, "accentSoft"),
                    getInt(p, "onAccent"));
            // D6 heal: a truncated/corrupt spec (missing owner
            // or all-zero palette) is absent, not a theme with
            // invisible text that module deletion cannot clear.
            if (!specUsable(p)) {
                healBrokenSpec(c);
                return null;
            }
            File wall = assetFile(c, p, "wallpaperFile", "wallpaper.bin");
            File acc = assetFile(c, p, "accentFile", "accent.bin");
            Map<String, File> icons = new HashMap<>();
            for (String slot : ICON_SLOTS) {
                File iconFile = assetFile(c, p, "icon-" + slot + "File",
                        "icon-" + slot + ".bin");
                if (iconFile.isFile()) icons.put(slot, iconFile);
            }
            // Fields added in 5.0.16 default when an older host
            // stored the spec, so an applied theme survives the
            // app update untouched.
            return new Active(p.getProperty("moduleId", ""),
                    p.getProperty("themeId", ""), p.getProperty("name", ""),
                    pal, getInt(p, "cornerRadiusDp", 20),
                    wall.isFile() ? wall : null, acc.isFile() ? acc : null,
                    p.getProperty("mode", ModuleHost.ThemeSpec.MODE_BLUR),
                    getInt(p, "blurIntensity", 35),
                    p.getProperty("launcherAlias",
                            ModuleHost.ThemeSpec.LAUNCHER_DEFAULT),
                    icons,
                    p.getProperty("blurStyle",
                            ModuleHost.ThemeSpec.BLUR_FROST),
                    "1".equals(p.getProperty("refreshInvert", "0")),
                    getInt(p, "navColor", 0));
        } catch (Exception e) { return null; }
    }

    static boolean specUsable(Properties p) {
        if (p == null) return false;
        String moduleId = p.getProperty("moduleId", "");
        String themeId = p.getProperty("themeId", "");
        if (moduleId.isEmpty() || themeId.isEmpty()) return false;
        String[] roles = {"background", "surface", "text", "secondary",
                "accent", "focus", "border", "accentSoft", "onAccent"};
        for (String role : roles)
            if (getInt(p, role) != 0) return true;
        return false;
    }

    private static File assetFile(Context c, Properties p, String key,
                                  String fallback) {
        String name = p.getProperty(key, fallback);
        // Explicit empty = slot left empty by the maker; never
        // fall back to a previous theme's fixed-name asset.
        if (name != null && name.isEmpty())
            return new File(dir(c), ".absent");
        if (name == null || !name.matches("[A-Za-z0-9._-]+")
                || name.contains(".."))
            name = fallback;
        return new File(dir(c), name);
    }

    /** Spec is unusable: drop it and, if the theme pref still
     *  points at the module theme, restore the previous one. */
    private static void healBrokenSpec(Context c) {
        try {
            new File(dir(c), "spec.properties").delete();
            Prefs prefs = new Prefs(c);
            if (Themes.MODULE.equals(prefs.theme())) {
                String prev = previousTheme(c);
                prefs.setTheme(prev);
                Themes.applyNightMode(prev);
            }
        } catch (Exception ignored) {}
    }

    private static String previousTheme(Context c) {
        try {
            File f = new File(dir(c), "previous-theme.txt");
            if (f.isFile()) {
                String s = new String(readBytes(f),
                        StandardCharsets.UTF_8).trim();
                if (!s.isEmpty() && !Themes.MODULE.equals(s)) return s;
            }
        } catch (Exception ignored) {}
        return "white";
    }

    private static int getInt(Properties p, String k) { return getInt(p, k, 0); }
    private static int getInt(Properties p, String k, int def) {
        try { return Integer.parseInt(p.getProperty(k, "")); }
        catch (Exception e) { return def; }
    }

    public static int version(Context c) {
        return c.getSharedPreferences("nexplayer", Context.MODE_PRIVATE)
                .getInt(PREF_VERSION, 0);
    }

    private static void bump(Context c) {
        SharedPreferences sp = c.getSharedPreferences("nexplayer",
                Context.MODE_PRIVATE);
        sp.edit().putInt(PREF_VERSION, sp.getInt(PREF_VERSION, 0) + 1).commit();
    }

    /** Apply a module theme. Asset bytes come from the module's
     *  signed .nx, keyed by slot (wallpaper/accent/icon slots);
     *  absent key = maker left that slot empty. Contrast guard
     *  adjusts text roles before anything is stored, and the
     *  user's launcher icon choice is left untouched. */
    public static synchronized boolean apply(Context c, String moduleId,
            ModuleHost.ThemeSpec spec, Map<String, byte[]> assets) {
        if (spec == null || spec.palette == null || spec.themeId.isEmpty())
            return false;
        try {
            ModuleHost.Palette pal = guardPalette(spec.palette);
            File d = dir(c);
            Prefs prefs = new Prefs(c);
            String prev = prefs.theme();
            if (!Themes.MODULE.equals(prev)) {
                writeText(new File(d, "previous-theme.txt"), prev);
            }
            // D6: assets land under a fresh generation name and
            // the spec (renamed last) points at them, so a kill
            // mid-apply leaves the OLD theme whole — never an
            // old spec over new/missing assets.
            String gen = Long.toString(System.currentTimeMillis(), 36)
                    + Integer.toString(
                            (int) (Math.random() * Integer.MAX_VALUE), 36);
            java.util.Set<String> keep = new java.util.HashSet<>();
            Map<String, String> assetNames = new HashMap<>();
            assetNames.put("wallpaperFile", storeAsset(d,
                    "wallpaper-" + gen + ".bin",
                    assets.get(ASSET_WALLPAPER), keep));
            assetNames.put("accentFile", storeAsset(d,
                    "accent-" + gen + ".bin",
                    assets.get(ASSET_ACCENT), keep));
            for (String slot : ICON_SLOTS) {
                assetNames.put("icon-" + slot + "File", storeAsset(d,
                        "icon-" + slot + "-" + gen + ".bin",
                        assets.get(slot), keep));
            }
            Properties p = new Properties();
            p.setProperty("moduleId", moduleId);
            p.setProperty("themeId", spec.themeId);
            p.setProperty("name", spec.name);
            p.setProperty("cornerRadiusDp",
                    String.valueOf(Math.max(0, Math.min(40, spec.cornerRadiusDp))));
            p.setProperty("mode", spec.mode);
            p.setProperty("blurIntensity", String.valueOf(spec.blurIntensity));
            p.setProperty("launcherAlias", spec.launcherAlias);
            p.setProperty("blurStyle", spec.blurStyle);
            p.setProperty("refreshInvert", spec.refreshInvert ? "1" : "0");
            p.setProperty("navColor", String.valueOf(
                    guardNavColor(pal, spec.navColor)));
            p.setProperty("background", String.valueOf(pal.background));
            p.setProperty("surface", String.valueOf(pal.surface));
            p.setProperty("text", String.valueOf(pal.text));
            p.setProperty("secondary", String.valueOf(pal.secondary));
            p.setProperty("accent", String.valueOf(pal.accent));
            p.setProperty("focus", String.valueOf(pal.focus));
            p.setProperty("border", String.valueOf(pal.border));
            p.setProperty("accentSoft", String.valueOf(pal.accentSoft));
            p.setProperty("onAccent", String.valueOf(pal.onAccent));
            for (Map.Entry<String, String> e : assetNames.entrySet())
                p.setProperty(e.getKey(), e.getValue());
            writeProperties(new File(d, "spec.properties"), p);
            prefs.setTheme(Themes.MODULE);
            // Old-generation assets are unreferenced now.
            File[] stale = d.listFiles((dir2, name) ->
                    name.endsWith(".bin") && !keep.contains(name));
            if (stale != null) for (File f : stale) f.delete();
            Themes.applyNightMode(Themes.MODULE);
            AppIcons.reconcile(c);
            cacheLoaded = false; cached = null;
            bump(c);
            return true;
        } catch (Exception e) { return false; }
    }

    private static String storeAsset(File dir, String name, byte[] data,
                                     java.util.Set<String> keep)
            throws IOException {
        if (data == null) return "";
        writeBytes(new File(dir, name), data);
        keep.add(name);
        return name;
    }

    private static void writeProperties(File f, Properties p)
            throws IOException {
        File tmp = new File(f.getParentFile(), f.getName() + ".tmp");
        try (FileOutputStream out = new FileOutputStream(tmp)) {
            p.store(out, "NexPlayer module theme");
            out.getFD().sync();
        }
        if (!tmp.renameTo(f)) {
            tmp.delete();
            throw new IOException("theme spec commit");
        }
    }

    /** Restore the previous host theme. When moduleId is given,
     *  only clears if that module owns the active theme (delete
     *  path); null clears unconditionally (user picked a built-in
     *  theme in Settings). */
    public static synchronized boolean clear(Context c, String moduleId) {
        Active a = active(c);
        if (a == null) {
            // No theme; heal only the user's icon alias drift.
            AppIcons.reconcile(c);
            return false;
        }
        if (moduleId != null && !moduleId.equals(a.moduleId)) return false;
        String prev = previousTheme(c);
        // Commit point first: rename the spec away, then flip
        // the pref, then delete the rest. A kill anywhere here
        // heals on next load instead of stranding pref=MODULE
        // with no spec (or a spec with no assets).
        File spec = new File(dir(c), "spec.properties");
        File clearing = new File(dir(c), "spec.properties.clearing");
        clearing.delete();
        if (spec.isFile() && !spec.renameTo(clearing)) spec.delete();
        new Prefs(c).setTheme(prev);
        File[] files = dir(c).listFiles();
        if (files != null) for (File f : files) f.delete();
        Themes.applyNightMode(prev);
        AppIcons.reconcile(c);
        cacheLoaded = false; cached = null;
        bump(c);
        return true;
    }

    public static String activeThemeId(Context c) {
        Active a = active(c);
        return a == null ? "" : a.themeId;
    }

    /** Decorate a themed activity with the active module theme
     *  (wallpaper + frosted recolor). No-op without one. */
    public static void decorate(Activity a) {
        // Heal user-icon alias drift on every themed screen, not
        // only app start — an update or launcher that dropped the
        // switch gets corrected without changing the choice.
        AppIcons.reconcile(a);
        Active act = active(a);
        if (act != null) ThemeDecor.decorate(a, act);
    }

    /** Accent-tint player controls only (no wallpaper in player). */
    public static void tintPlayer(Activity a) {
        Active act = active(a);
        if (act != null) ThemeDecor.tintControls(a, act);
    }

    // ---- user-loaded asset validation (5.0.18) ----

    static final int MAX_WALLPAPER_BYTES = 8 * 1024 * 1024;
    static final int MAX_ICON_BYTES = 2 * 1024 * 1024;
    static final int MAX_TOTAL_BYTES = 12 * 1024 * 1024;
    static final int MAX_WALLPAPER_DIM = 8192;
    static final int MAX_ICON_DIM = 2048;

    /** Image kind from magic bytes, or null. Pure, unit-tested:
     *  user files are never trusted by extension or MIME. */
    static String imageKind(byte[] d) {
        if (d == null || d.length < 12) return null;
        if ((d[0] & 0xFF) == 0x89 && d[1] == 'P' && d[2] == 'N'
                && d[3] == 'G') return "png";
        if ((d[0] & 0xFF) == 0xFF && (d[1] & 0xFF) == 0xD8
                && (d[2] & 0xFF) == 0xFF) return "jpeg";
        if (d[0] == 'R' && d[1] == 'I' && d[2] == 'F' && d[3] == 'F'
                && d[8] == 'W' && d[9] == 'E' && d[10] == 'B'
                && d[11] == 'P') return "webp";
        if (d[0] == 'G' && d[1] == 'I' && d[2] == 'F' && d[3] == '8')
            return "gif";
        return null;
    }

    /** Size/magic gate for one user image. Pure, unit-tested. */
    static boolean userImageSizeOk(String slot, byte[] d) {
        if (d == null || imageKind(d) == null) return false;
        int cap = ASSET_WALLPAPER.equals(slot)
                ? MAX_WALLPAPER_BYTES : MAX_ICON_BYTES;
        return d.length <= cap;
    }

    /** Full gate: every slot known, size/magic ok, total capped,
     *  and each image actually decodes within dimension caps
     *  (bounds only, never a full decode of untrusted pixels). */
    static boolean validateUserAssets(Map<String, byte[]> assets) {
        if (assets == null) return false;
        long total = 0;
        for (Map.Entry<String, byte[]> e : assets.entrySet()) {
            String slot = e.getKey();
            boolean known = ASSET_WALLPAPER.equals(slot)
                    || ASSET_ACCENT.equals(slot);
            for (String icon : ICON_SLOTS) known |= icon.equals(slot);
            if (!known || !userImageSizeOk(slot, e.getValue())) return false;
            total += e.getValue().length;
            if (total > MAX_TOTAL_BYTES) return false;
            android.graphics.BitmapFactory.Options bounds =
                    new android.graphics.BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            android.graphics.BitmapFactory.decodeByteArray(
                    e.getValue(), 0, e.getValue().length, bounds);
            int cap = ASSET_WALLPAPER.equals(slot)
                    ? MAX_WALLPAPER_DIM : MAX_ICON_DIM;
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0
                    || bounds.outWidth > cap || bounds.outHeight > cap)
                return false;
        }
        return true;
    }

    /** Nav pill colour guard: 0 stays 0 (surface); a chosen nav
     *  colour is blended toward surface until focus text on it
     *  reaches 3:1, so nav labels never vanish. Pure. */
    static int guardNavColor(ModuleHost.Palette p, int navColor) {
        if (navColor == 0) return 0;
        int nav = 0xFF000000 | (navColor & 0x00FFFFFF);
        for (int alpha = 255; alpha > 0; alpha -= 15) {
            int blended = blendOver(nav, p.surface, alpha);
            if (contrastRatio(p.focus, blended) >= 3.0
                    && contrastRatio(p.secondary, blended) >= 3.0)
                return blended;
        }
        return p.surface;
    }

    /** Blur-style strength factor for radius/scrim. Pure. */
    static float blurStyleFactor(String style) {
        if (ModuleHost.ThemeSpec.BLUR_SOFT.equals(style)) return 0.65f;
        if (ModuleHost.ThemeSpec.BLUR_DEEP.equals(style)) return 1.35f;
        return 1.0f;
    }

    // ---- contrast guard (pure ARGB math, unit-tested) ----

    /** Ensure text roles stay readable on surface/background:
     *  text >= 4.5:1, secondary >= 3:1, onAccent >= 4.5:1 against
     *  accent. Failing roles are replaced by cream or near-black,
     *  whichever contrasts better — a theme can be wild, never
     *  unreadable. */
    static ModuleHost.Palette guardPalette(ModuleHost.Palette p) {
        int text = ensureContrast(p.text, p.surface, 4.5);
        text = ensureContrast(text, p.background, 4.5);
        int secondary = ensureContrast(p.secondary, p.surface, 3.0);
        int onAccent = ensureContrast(p.onAccent, p.accent, 4.5);
        int focus = ensureContrast(p.focus, p.surface, 3.0);
        return new ModuleHost.Palette(p.background, p.surface, text, secondary,
                p.accent, focus, p.border, p.accentSoft, onAccent);
    }

    static int ensureContrast(int fg, int bg, double min) {
        if (contrastRatio(fg, bg) >= min) return fg;
        int cream = 0xFFF7EDE2, ink = 0xFF14100E;
        return contrastRatio(cream, bg) >= contrastRatio(ink, bg) ? cream : ink;
    }

    static double contrastRatio(int a, int b) {
        double la = luminance(a), lb = luminance(b);
        double hi = Math.max(la, lb), lo = Math.min(la, lb);
        return (hi + 0.05) / (lo + 0.05);
    }

    static double luminance(int argb) {
        double r = channel((argb >> 16) & 0xFF);
        double g = channel((argb >> 8) & 0xFF);
        double b = channel(argb & 0xFF);
        return 0.2126 * r + 0.7152 * g + 0.0722 * b;
    }

    private static double channel(int v) {
        double s = v / 255.0;
        return s <= 0.03928 ? s / 12.92 : Math.pow((s + 0.055) / 1.055, 2.4);
    }

    static int withAlpha(int argb, int alpha) {
        return (alpha << 24) | (argb & 0x00FFFFFF);
    }

    /** Alpha-composite fg (at alpha 0..255) over opaque bg. */
    static int blendOver(int fg, int bg, int alpha) {
        int a = Math.max(0, Math.min(255, alpha));
        int r = (((fg >> 16) & 0xFF) * a + ((bg >> 16) & 0xFF) * (255 - a)) / 255;
        int g = (((fg >> 8) & 0xFF) * a + ((bg >> 8) & 0xFF) * (255 - a)) / 255;
        int b = ((fg & 0xFF) * a + (bg & 0xFF) * (255 - a)) / 255;
        return 0xFF000000 | (r << 16) | (g << 8) | b;
    }

    /** Card/nav glass alpha for a surface whose resting alpha is
     *  baseAlpha. Solid mode is fully opaque. Blur mode gets
     *  glassier as intensity rises (the blurred wallpaper behind
     *  does more of the readability work), but never so
     *  transparent that text over the surface-composited-on-
     *  background blend drops under 4.5:1 (secondary 3:1) — the
     *  alpha is raised until it is contrast-safe again. */
    static int glassAlpha(ModuleHost.Palette p, boolean blurMode,
                          int blurIntensity, int baseAlpha) {
        if (!blurMode) return 0xFF;
        int intensity = Math.max(0, Math.min(100, blurIntensity));
        // 5.0.20: gentler slope + higher floor — stacked
        // scrim+glass alpha washed wallpaper colours out.
        int desired = baseAlpha - (intensity - 50) / 2;
        desired = Math.max(0x80, Math.min(0xF2, desired));
        for (int alpha = desired; alpha < 0xFF; alpha += 4) {
            int effective = blendOver(p.surface, p.background, alpha);
            if (contrastRatio(p.text, effective) >= 4.5
                    && contrastRatio(p.secondary, effective) >= 3.0) {
                return alpha;
            }
        }
        return 0xFF;
    }

    private static void writeBytes(File f, byte[] data) throws IOException {
        File tmp = new File(f.getParentFile(), f.getName() + ".tmp");
        try (FileOutputStream out = new FileOutputStream(tmp)) {
            out.write(data);
            out.getFD().sync();
        }
        if (!tmp.renameTo(f)) {
            tmp.delete();
            throw new IOException("theme asset commit");
        }
    }

    private static void writeText(File f, String s) throws IOException {
        writeBytes(f, s.getBytes(StandardCharsets.UTF_8));
    }

    private static byte[] readBytes(File f) throws IOException {
        byte[] data = new byte[(int) f.length()];
        try (FileInputStream in = new FileInputStream(f)) {
            int off = 0, n;
            while (off < data.length && (n = in.read(data, off, data.length - off)) > 0)
                off += n;
        }
        return data;
    }
}
