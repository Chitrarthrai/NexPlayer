package neel.nex.player.modules.watchstats;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.View;

import java.util.List;

/** Plain bar chart: one rounded bar per day, month or year with its label
 *  below; labels are thinned out when they don't all fit. */
final class BarsView extends View {
    private final List<Period.Bar> bars;
    private final Paint bar = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint track = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint label = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF r = new RectF();
    private final float dp;
    private long max;

    BarsView(Context c, List<Period.Bar> bars, int barColor, int trackColor, int labelColor) {
        super(c);
        this.bars = bars;
        dp = c.getResources().getDisplayMetrics().density;
        bar.setColor(barColor);
        track.setColor(trackColor);
        label.setColor(labelColor);
        label.setTextAlign(Paint.Align.CENTER);
        label.setTextSize(11 * c.getResources().getDisplayMetrics().scaledDensity);
        for (Period.Bar b : bars) max = Math.max(max, b.ms);
    }

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        if (bars.isEmpty() || getWidth() == 0) return;
        float slot = getWidth() / (float) bars.size();
        float width = Math.min(slot * 0.62f, 28 * dp);
        float bottom = getHeight() - label.getTextSize() - 8 * dp;
        float round = Math.min(width / 2, 5 * dp);
        float widest = 0;
        for (Period.Bar b : bars) widest = Math.max(widest, label.measureText(b.label));
        int step = Math.max(1, (int) Math.ceil((widest + 4 * dp) / slot));
        for (int i = 0; i < bars.size(); i++) {
            Period.Bar b = bars.get(i);
            float mid = slot * (i + 0.5f);
            r.set(mid - width / 2, bottom - 3 * dp, mid + width / 2, bottom);
            canvas.drawRoundRect(r, round, round, track);
            if (b.ms > 0) {
                r.top = bottom - Math.max(4 * dp, bottom * b.ms / max);
                canvas.drawRoundRect(r, round, round, bar);
            }
            if (i % step == 0) canvas.drawText(b.label, mid, getHeight() - 3 * dp, label);
        }
    }
}
