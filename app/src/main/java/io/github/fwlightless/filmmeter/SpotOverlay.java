package io.github.fwlightless.filmmeter;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.MotionEvent;
import android.view.View;

/** Draws the metering area over the preview and lets the user move it by tapping. */
final class SpotOverlay extends View {
    interface Listener {
        void onSpotMoved(float x, float y);
    }

    private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint shadow = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint thin = new Paint(Paint.ANTI_ALIAS_FLAG);
    private RectF region = new RectF(0.45f, 0.46f, 0.55f, 0.54f);
    private int mode = MeterEngine.METER_SPOT;
    private float[] pointX = new float[0];
    private float[] pointY = new float[0];
    private String[] pointLabels = new String[0];
    private int[] pointColors = new int[0];
    private float pointRadius = 0.05f;
    private final Paint label = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint labelShadow = new Paint(Paint.ANTI_ALIAS_FLAG);
    private Listener listener;

    SpotOverlay(Context context) {
        super(context);
        stroke.setStyle(Paint.Style.STROKE);
        stroke.setStrokeWidth(4f);
        stroke.setColor(Color.rgb(255, 196, 0));
        shadow.setStyle(Paint.Style.STROKE);
        shadow.setStrokeWidth(8f);
        shadow.setColor(Color.argb(120, 0, 0, 0));
        thin.setStyle(Paint.Style.STROKE);
        thin.setStrokeWidth(2f);
        thin.setColor(Color.argb(110, 255, 196, 0));
        float density = context.getResources().getDisplayMetrics().density;
        label.setTextSize(14 * density);
        label.setFakeBoldText(true);
        labelShadow.set(label);
        labelShadow.setStyle(Paint.Style.STROKE);
        labelShadow.setStrokeWidth(4 * density);
        labelShadow.setColor(Color.argb(180, 0, 0, 0));
    }

    void setListener(Listener l) {
        listener = l;
    }

    void setRegion(RectF r, int meteringMode) {
        region = new RectF(r);
        mode = meteringMode;
        invalidate();
    }

    /** Points (normalized display coordinates) for multi-spot and auto-zone, with labels and colours. */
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
        if (mode != MeterEngine.METER_SPOT) {
            RectF frame = new RectF(6, 6, w - 6, h - 6);
            canvas.drawRect(frame, shadow);
            canvas.drawRect(frame, stroke);
            if (mode == MeterEngine.METER_MATRIX) {
                for (int i = 1; i < 5; i++) {
                    canvas.drawLine(w * i / 5f, 6, w * i / 5f, h - 6, thin);
                    canvas.drawLine(6, h * i / 5f, w - 6, h * i / 5f, thin);
                }
            } else if (mode == MeterEngine.METER_CENTER) {
                canvas.drawCircle(w / 2f, h / 2f, Math.min(w, h) / 3f, thin);
            }
            return;
        }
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
