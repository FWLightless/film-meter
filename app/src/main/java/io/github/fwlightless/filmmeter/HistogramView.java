package io.github.fwlightless.filmmeter;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.View;

/** A small luminance histogram in stops around mid-grey, with marks at -2.5, 0 and +2.5 stops. */
final class HistogramView extends View {
    private final Paint bg = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint bar = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint mark = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final float density;
    private int[] bins;

    HistogramView(Context c) {
        super(c);
        density = c.getResources().getDisplayMetrics().density;
        bg.setColor(Color.rgb(214, 214, 214));
        bar.setColor(Color.rgb(40, 40, 40));
        mark.setStyle(Paint.Style.STROKE);
        mark.setStrokeWidth(1 * density);
        mark.setColor(Color.rgb(196, 140, 90));
    }

    void setBins(int[] b) {
        bins = b;
        invalidate();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        float w = getWidth();
        float h = getHeight();
        canvas.drawRoundRect(new RectF(0, 0, w, h), 6 * density, 6 * density, bg);
        int[] b = bins;
        if (b == null || b.length == 0) return;
        float inset = 3 * density;
        int max = 1;
        for (int v : b) max = Math.max(max, v);
        float bw = (w - 2 * inset) / b.length;
        for (int i = 0; i < b.length; i++) {
            float bh = (h - 2 * inset) * (float) Math.sqrt((double) b[i] / max);
            float x = inset + i * bw;
            canvas.drawRect(x, h - inset - bh, x + bw * 0.8f, h - inset, bar);
        }
        for (double stops : new double[]{-2.5, 0, 2.5}) {
            float x = inset + (float) ((stops - MeterEngine.HISTOGRAM_MIN) / MeterEngine.HISTOGRAM_STEP) * bw;
            canvas.drawLine(x, inset, x, h - inset, mark);
        }
    }
}
