package io.github.fwlightless.filmmeter;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.view.MotionEvent;
import android.view.View;

/**
 * Draws the film frame lines, the metering pattern and the metering points over the preview, and reports taps.
 * All coordinates are normalized to the view (0..1).
 */
final class SpotOverlay extends View {
    interface Listener {
        void onSpotMoved(float x, float y);
    }

    private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint shadow = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint thin = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint frameLine = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint guide = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint dim = new Paint();
    private final Paint label = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint labelShadow = new Paint(Paint.ANTI_ALIAS_FLAG);

    private RectF region = new RectF(0.45f, 0.46f, 0.55f, 0.54f);
    private RectF frame = new RectF(0f, 0f, 1f, 1f);
    private boolean thirds;
    private int mode = MeterEngine.METER_SPOT;
    private float[] pointX = new float[0];
    private float[] pointY = new float[0];
    private String[] pointLabels = new String[0];
    private int[] pointColors = new int[0];
    private float pointRadius = 0.05f;
    private Listener listener;
    private int[] histogram;
    private final Paint histBg = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint histBar = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint histMark = new Paint(Paint.ANTI_ALIAS_FLAG);

    SpotOverlay(Context context) {
        super(context);
        float density = context.getResources().getDisplayMetrics().density;
        stroke.setStyle(Paint.Style.STROKE);
        stroke.setStrokeWidth(2 * density);
        stroke.setColor(Color.rgb(255, 196, 0));
        shadow.setStyle(Paint.Style.STROKE);
        shadow.setStrokeWidth(4 * density);
        shadow.setColor(Color.argb(120, 0, 0, 0));
        thin.setStyle(Paint.Style.STROKE);
        thin.setStrokeWidth(1 * density);
        thin.setColor(Color.argb(120, 255, 196, 0));
        frameLine.setStyle(Paint.Style.STROKE);
        frameLine.setStrokeWidth(1.5f * density);
        frameLine.setColor(Color.argb(230, 255, 255, 255));
        guide.setStyle(Paint.Style.STROKE);
        guide.setStrokeWidth(1 * density);
        guide.setColor(Color.argb(110, 255, 255, 255));
        dim.setColor(Color.argb(140, 0, 0, 0));
        label.setTextSize(13 * density);
        label.setFakeBoldText(true);
        labelShadow.set(label);
        labelShadow.setStyle(Paint.Style.STROKE);
        labelShadow.setStrokeWidth(4 * density);
        labelShadow.setColor(Color.argb(180, 0, 0, 0));
        histBg.setColor(Color.argb(120, 0, 0, 0));
        histBar.setColor(Color.argb(210, 255, 255, 255));
        histMark.setStyle(Paint.Style.STROKE);
        histMark.setStrokeWidth(1 * density);
        histMark.setColor(Color.rgb(222, 196, 170));
    }

    /** Luminance histogram in stops relative to mid-grey (see MeterEngine.HISTOGRAM_*), or null to hide. */
    void setHistogram(int[] bins) {
        histogram = bins;
        invalidate();
    }

    private void drawHistogram(Canvas canvas, float w, float h) {
        int[] bins = histogram;
        if (bins == null || bins.length == 0) return;
        float density = getResources().getDisplayMetrics().density;
        float hw = w * 0.42f;
        float hh = h * 0.12f;
        float left = 10 * density;
        float bottom = h - 10 * density;
        RectF box = new RectF(left, bottom - hh, left + hw, bottom);
        canvas.drawRoundRect(box, 6 * density, 6 * density, histBg);
        int max = 1;
        for (int b : bins) max = Math.max(max, b);
        float bw = (hw - 8 * density) / bins.length;
        for (int i = 0; i < bins.length; i++) {
            float bh = (hh - 8 * density) * (float) Math.sqrt((double) bins[i] / max);
            float x = box.left + 4 * density + i * bw;
            canvas.drawRect(x, box.bottom - 4 * density - bh, x + bw * 0.8f, box.bottom - 4 * density, histBar);
        }
        // Marks at mid-grey and at the slide-film limits of +/- 2.5 stops.
        for (double stops : new double[]{-2.5, 0, 2.5}) {
            float x = box.left + 4 * density
                    + (float) ((stops - MeterEngine.HISTOGRAM_MIN) / MeterEngine.HISTOGRAM_STEP) * bw;
            canvas.drawLine(x, box.top + 3 * density, x, box.bottom - 3 * density, histMark);
        }
    }

    void setListener(Listener l) {
        listener = l;
    }

    /** Metering area (single spot) and metering pattern. */
    void setRegion(RectF r, int meteringMode) {
        region = new RectF(r);
        mode = meteringMode;
        invalidate();
    }

    /** The film frame within the view, and whether to draw rule-of-thirds guides inside it. */
    void setFrame(RectF f, boolean showThirds) {
        frame = new RectF(f);
        thirds = showThirds;
        invalidate();
    }

    /** Points for multi-spot and auto-zone, with labels and colours. */
    void setPoints(float[] xs, float[] ys, String[] labels, int[] colors, float radiusOfWidth) {
        pointX = xs;
        pointY = ys;
        pointLabels = labels;
        pointColors = colors;
        pointRadius = radiusOfWidth;
        invalidate();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        float w = getWidth();
        float h = getHeight();
        RectF f = new RectF(frame.left * w, frame.top * h, frame.right * w, frame.bottom * h);

        // Outside the film frame: darkened, so the frame reads as the picture.
        Path outside = new Path();
        outside.setFillType(Path.FillType.EVEN_ODD);
        outside.addRect(0, 0, w, h, Path.Direction.CW);
        outside.addRect(f, Path.Direction.CW);
        canvas.drawPath(outside, dim);
        canvas.drawRect(f, frameLine);
        if (thirds) {
            for (int i = 1; i < 3; i++) {
                canvas.drawLine(f.left + f.width() * i / 3, f.top, f.left + f.width() * i / 3, f.bottom, guide);
                canvas.drawLine(f.left, f.top + f.height() * i / 3, f.right, f.top + f.height() * i / 3, guide);
            }
        }

        drawHistogram(canvas, w, h);
        if (mode == MeterEngine.METER_MULTI || mode == MeterEngine.METER_AUTO_ZONE) {
            float radius = pointRadius * w;
            Paint ring = new Paint(stroke);
            for (int i = 0; i < pointX.length; i++) {
                float cx = pointX[i] * w;
                float cy = pointY[i] * h;
                ring.setColor(pointColors[i]);
                canvas.drawCircle(cx, cy, radius, shadow);
                canvas.drawCircle(cx, cy, radius, ring);
                String text = pointLabels[i];
                float tx = cx + radius + 6;
                if (tx + label.measureText(text) > w) tx = cx - radius - 6 - label.measureText(text);
                float ty = cy + label.getTextSize() / 3;
                label.setColor(pointColors[i]);
                canvas.drawText(text, tx, ty, labelShadow);
                canvas.drawText(text, tx, ty, label);
            }
            return;
        }
        if (mode == MeterEngine.METER_MATRIX) {
            for (int i = 1; i < 5; i++) {
                canvas.drawLine(f.left + f.width() * i / 5, f.top, f.left + f.width() * i / 5, f.bottom, thin);
                canvas.drawLine(f.left, f.top + f.height() * i / 5, f.right, f.top + f.height() * i / 5, thin);
            }
            return;
        }
        if (mode == MeterEngine.METER_CENTER) {
            canvas.drawCircle(f.centerX(), f.centerY(), Math.min(f.width(), f.height()) / 3f, thin);
            return;
        }
        if (mode != MeterEngine.METER_SPOT) return; // average and highlight use the whole frame

        RectF r = new RectF(region.left * w, region.top * h, region.right * w, region.bottom * h);
        float cx = r.centerX();
        float cy = r.centerY();
        float radius = Math.min(r.width(), r.height()) / 2f;
        canvas.drawCircle(cx, cy, radius, shadow);
        canvas.drawCircle(cx, cy, radius, stroke);
        float tick = radius * 0.35f;
        canvas.drawLine(cx - radius - tick, cy, cx - radius + tick, cy, stroke);
        canvas.drawLine(cx + radius - tick, cy, cx + radius + tick, cy, stroke);
        canvas.drawLine(cx, cy - radius - tick, cx, cy - radius + tick, stroke);
        canvas.drawLine(cx, cy + radius - tick, cx, cy + radius + tick, stroke);
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (event.getAction() == MotionEvent.ACTION_DOWN) return true;
        if (event.getAction() == MotionEvent.ACTION_UP && listener != null && getWidth() > 0 && getHeight() > 0) {
            listener.onSpotMoved(event.getX() / getWidth(), event.getY() / getHeight());
            performClick();
            return true;
        }
        return super.onTouchEvent(event);
    }

    @Override
    public boolean performClick() {
        return super.performClick();
    }
}
