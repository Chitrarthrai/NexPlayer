package neel.nex.player;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;

/** AU: exact-size frosted widget background rendered per placed size.
 *  No nine-patch and no crop: the whole showcase design is
 *  scaled proportionally to the placed aspect, so the
 *  top-right pattern always stays visible (scaled by width
 *  and height) and the bottom wave keeps its showcase share
 *  of the height at every size. Bitmap size is bounded for
 *  RemoteViews transport. */
final class RemoteWidgetBgChunk {
    private RemoteWidgetBgChunk() {}
    private static final int[] SRC = {R.drawable.widget_bg_warm_arcs, R.drawable.widget_bg_warm_dots,
            R.drawable.widget_bg_warm_blob, R.drawable.widget_bg_coral,
            R.drawable.widget_bg_sage, R.drawable.widget_bg_ocean,
            R.drawable.widget_bg_lavender, R.drawable.widget_bg_charcoal};

    static Bitmap render(Context ctx, int style, int wDp, int hDp) {
        float density = ctx.getResources().getDisplayMetrics().density;
        float scale = Math.min(density, 3f);
        int w = Math.max(80, Math.round(wDp * scale));
        int h = Math.max(56, Math.round(hDp * scale));
        // Bound RemoteViews bitmap (~1.2M px max).
        while ((long) w * h > 1_200_000L) { w = w * 3 / 4; h = h * 3 / 4; }
        Bitmap out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(out);
        float radius = Math.min(14f * scale, h * 0.18f);
        Path clip = new Path();
        clip.addRoundRect(new RectF(0, 0, w, h), radius, radius,
                Path.Direction.CW);
        c.clipPath(clip);
        Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG
                | Paint.FILTER_BITMAP_FLAG);
        style = Math.max(0, Math.min(style, SRC.length - 1));
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inScaled = false;
        Bitmap src = BitmapFactory.decodeResource(
                ctx.getResources(), SRC[style], o);
        if (src == null) return out;
        // AS: draw the full design into the exact placed rect.
        // Pattern occupies the same share of width/height and
        // wave the same share of height as the showcase, so
        // nothing is cropped or shifted at any aspect; the
        // layout ImageView is fitXY so the launcher cannot
        // centre-crop it either.
        // AW: frost is baked into the source design (inset edge
        // removed from assets); overscan 2% so no fixed frost
        // layer line can show at corners/edges on any launcher.
        float ox = w * 0.02f, oy = h * 0.02f;
        c.drawBitmap(src, null,
                new RectF(-ox, -oy, w + ox, h + oy), paint);
        src.recycle();
        return out;
    }

}
