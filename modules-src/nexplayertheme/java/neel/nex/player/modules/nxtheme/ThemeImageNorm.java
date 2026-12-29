package neel.nex.player.modules.nxtheme;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Matrix;
import android.media.ExifInterface;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;

import neel.nex.player.modules.host.ModuleHost;

/** Module-side image normalization (1.0.1): picked images are
 *  downscaled/re-encoded to the host's stored caps instead of
 *  being refused at Apply. Originals already within caps are
 *  kept byte-exact. Runs at pick time and again at apply time
 *  so drafts saved by 1.0.0 (which had no dimension check)
 *  are repaired in place. */
final class ThemeImageNorm {
    private ThemeImageNorm() {}

    static String slotLabel(String slot) {
        if (ModuleHost.SLOT_WALLPAPER.equals(slot)) return "Wallpaper";
        if (ModuleHost.SLOT_HEADER.equals(slot)) return "Header logo";
        if (ModuleHost.SLOT_REFRESH.equals(slot)) return "Refresh icon";
        if (ModuleHost.SLOT_NAV_HOME.equals(slot)) return "Nav · Home icon";
        if (ModuleHost.SLOT_NAV_VIDEOS.equals(slot)) return "Nav · Videos icon";
        if (ModuleHost.SLOT_NAV_NETWORK.equals(slot)) return "Nav · Network icon";
        if (ModuleHost.SLOT_NAV_MODULES.equals(slot)) return "Nav · Modules icon";
        if (ModuleHost.SLOT_NAV_SETTINGS.equals(slot)) return "Nav · Settings icon";
        return "Image";
    }

    /** Normalized bytes, or null when unreadable. */
    static byte[] normalize(String slot, byte[] data) {
        if (data == null || data.length == 0) return null;
        boolean wallpaper = ModuleHost.SLOT_WALLPAPER.equals(slot);
        long byteCap = wallpaper ? ThemeDraft.WALLPAPER_MAX_BYTES
                : ThemeDraft.ICON_MAX_BYTES;
        int dimCap = wallpaper ? 8192 : 2048;
        int target = wallpaper ? 2560 : 1024;
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(data, 0, data.length, bounds);
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null;
        // EXIF: BitmapFactory ignores orientation, so a portrait
        // phone photo kept byte-exact would show sideways as a
        // wallpaper — and its GPS/camera metadata would be stored
        // with the theme. Any EXIF presence forces decode +
        // orient + re-encode, which strips the metadata.
        int orientation = exifOrientation(data);
        boolean hasExif = orientation != ExifInterface.ORIENTATION_UNDEFINED
                || exifHasMetadata(data);
        if (!hasExif && data.length <= byteCap
                && bounds.outWidth <= dimCap
                && bounds.outHeight <= dimCap
                && Math.max(bounds.outWidth, bounds.outHeight) <= target * 2)
            return data;
        int longest = Math.max(bounds.outWidth, bounds.outHeight);
        float f = longest > target ? (float) target / longest : 1f;
        int dw = Math.max(1, Math.round(bounds.outWidth * f));
        int dh = Math.max(1, Math.round(bounds.outHeight * f));
        int sample = 1;
        while (bounds.outWidth / (sample * 2) >= dw
                && bounds.outHeight / (sample * 2) >= dh)
            sample *= 2;
        BitmapFactory.Options opts = new BitmapFactory.Options();
        opts.inSampleSize = sample;
        Bitmap bmp = BitmapFactory.decodeByteArray(
                data, 0, data.length, opts);
        if (bmp == null) return null;
        try {
            if (bmp.getWidth() != dw || bmp.getHeight() != dh) {
                Bitmap scaled = Bitmap.createScaledBitmap(bmp, dw, dh, true);
                if (scaled != bmp) { bmp.recycle(); bmp = scaled; }
            }
            Bitmap oriented = applyOrientation(bmp, orientation);
            if (oriented != bmp) { bmp.recycle(); bmp = oriented; }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            boolean ok = (wallpaper && !bmp.hasAlpha())
                    ? bmp.compress(Bitmap.CompressFormat.JPEG, 92, out)
                    : bmp.compress(Bitmap.CompressFormat.PNG, 100, out);
            if (!ok) return null;
            byte[] encoded = out.toByteArray();
            if (!wallpaper && encoded.length > byteCap) {
                Bitmap smaller = Bitmap.createScaledBitmap(bmp,
                        Math.max(1, bmp.getWidth() / 2),
                        Math.max(1, bmp.getHeight() / 2), true);
                ByteArrayOutputStream out2 = new ByteArrayOutputStream();
                boolean ok2 = smaller.compress(
                        Bitmap.CompressFormat.PNG, 100, out2);
                smaller.recycle();
                if (ok2) encoded = out2.toByteArray();
            }
            return encoded;
        } catch (Throwable t) {
            return null;
        } finally {
            bmp.recycle();
        }
    }

    static int exifOrientation(byte[] data) {
        try {
            ExifInterface exif = new ExifInterface(
                    new ByteArrayInputStream(data));
            return exif.getAttributeInt(ExifInterface.TAG_ORIENTATION,
                    ExifInterface.ORIENTATION_UNDEFINED);
        } catch (Throwable t) {
            return ExifInterface.ORIENTATION_UNDEFINED;
        }
    }

    private static boolean exifHasMetadata(byte[] data) {
        try {
            ExifInterface exif = new ExifInterface(
                    new ByteArrayInputStream(data));
            String[] tags = {
                    ExifInterface.TAG_GPS_LATITUDE,
                    ExifInterface.TAG_GPS_LONGITUDE,
                    ExifInterface.TAG_DATETIME,
                    ExifInterface.TAG_MAKE, ExifInterface.TAG_MODEL,
                    ExifInterface.TAG_SOFTWARE,
                    ExifInterface.TAG_IMAGE_DESCRIPTION};
            for (String tag : tags)
                if (exif.getAttribute(tag) != null) return true;
        } catch (Throwable ignored) {}
        return false;
    }

    /** Pure orientation plan: {rotationDegrees, flipHorizontal}.
     *  Mirrors the EXIF spec for orientations 1-8. */
    static int[] orientationPlan(int orientation) {
        switch (orientation) {
            case ExifInterface.ORIENTATION_FLIP_HORIZONTAL:
                return new int[]{0, 1};
            case ExifInterface.ORIENTATION_ROTATE_180:
                return new int[]{180, 0};
            case ExifInterface.ORIENTATION_FLIP_VERTICAL:
                return new int[]{180, 1};
            case ExifInterface.ORIENTATION_TRANSPOSE:
                return new int[]{90, 1};
            case ExifInterface.ORIENTATION_ROTATE_90:
                return new int[]{90, 0};
            case ExifInterface.ORIENTATION_TRANSVERSE:
                return new int[]{270, 1};
            case ExifInterface.ORIENTATION_ROTATE_270:
                return new int[]{270, 0};
            default:
                return new int[]{0, 0};
        }
    }

    private static Bitmap applyOrientation(Bitmap bmp, int orientation) {
        int[] plan = orientationPlan(orientation);
        if (plan[0] == 0 && plan[1] == 0) return bmp;
        Matrix m = new Matrix();
        if (plan[1] == 1) m.postScale(-1, 1);
        if (plan[0] != 0) m.postRotate(plan[0]);
        return Bitmap.createBitmap(bmp, 0, 0,
                bmp.getWidth(), bmp.getHeight(), m, true);
    }
}
