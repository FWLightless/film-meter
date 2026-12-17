package io.github.fwlightless.filmmeter;

import java.util.ArrayList;
import java.util.List;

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
    private double[] zoneEv;
    private boolean[] skyMask;
    private int skyCols;
    private int skyRows;
    private java.util.List<ExposureAdvisor.Subject> subjects;
    private ExposureAdvisor.Subject chosen;
    private final Paint skyFill = new Paint();
    private final Paint boxPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint boxChosen = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint boxFaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint zoneText = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint zoneShadow = new Paint(Paint.ANTI_ALIAS_FLAG);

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
        skyFill.setColor(Color.argb(70, 80, 160, 255));
        boxPaint.setStyle(Paint.Style.STROKE);
        boxPaint.setStrokeWidth(1.5f * density);
        boxPaint.setColor(Color.argb(200, 255, 255, 255));
        boxFaint.setStyle(Paint.Style.STROKE);
        boxFaint.setStrokeWidth(1f * density);
        boxFaint.setColor(Color.argb(110, 255, 255, 255));
        boxFaint.setPathEffect(new android.graphics.DashPathEffect(new float[]{6 * density, 4 * density}, 0));
        boxChosen.setStyle(Paint.Style.STROKE);
        boxChosen.setStrokeWidth(2.5f * density);
        boxChosen.setColor(Color.rgb(255, 196, 0));
        zoneText.setTextSize(11 * density);
        zoneText.setColor(Color.WHITE);
        zoneText.setTextAlign(Paint.Align.CENTER);
        zoneShadow.set(zoneText);
        zoneShadow.setStyle(Paint.Style.STROKE);
        zoneShadow.setStrokeWidth(3 * density);
        zoneShadow.setColor(Color.argb(200, 0, 0, 0));
    }

    /**
     * Scene recognition result to show over the frame: sky cells (cols x rows over the frame) and detected
     * subjects (boxes in 0..1 of the frame), the one metering followed marked. Null to clear.
     */
    void setAnalysis(boolean[] sky, int cols, int rows, java.util.List<ExposureAdvisor.Subject> found,
                     ExposureAdvisor.Subject used) {
        skyMask = sky;
        skyCols = cols;
        skyRows = rows;
        subjects = found;
        chosen = used;
        invalidate();
    }

    private void drawAnalysis(Canvas canvas, RectF f) {
        label.setColor(Color.WHITE);
        if (skyMask != null && skyCols > 0 && skyRows > 0) {
            float cw = f.width() / skyCols;
            float ch = f.height() / skyRows;
            for (int i = 0; i < skyMask.length; i++) {
                if (!skyMask[i]) continue;
                float x = f.left + (i % skyCols) * cw;
                float y = f.top + (i / skyCols) * ch;
                canvas.drawRect(x, y, x + cw + 0.5f, y + ch + 0.5f, skyFill);
            }
        }
        if (subjects != null) {
            // The chosen subject first, so its label gets its natural place; the rest move down out of its way.
            List<ExposureAdvisor.Subject> order = new ArrayList<>(subjects);
            if (chosen != null && order.remove(chosen)) order.add(0, chosen);
            List<RectF> placed = new ArrayList<>();
            float th = label.getTextSize();
            for (ExposureAdvisor.Subject s : order) {
                RectF b = new RectF((float) (f.left + s.box[0] * f.width()), (float) (f.top + s.box[1] * f.height()),
                        (float) (f.left + s.box[2] * f.width()), (float) (f.top + s.box[3] * f.height()));
                // Things that can never be the subject (furniture, screens) are only sketched in.
                Paint p = s == chosen ? boxChosen : s.eligible ? boxPaint : boxFaint;
                canvas.drawRect(b, shadow);
                canvas.drawRect(b, p);
                String text = s.label;
                float tw = label.measureText(text);
                float ty = b.top - 6 > f.top + th ? b.top - 6 : b.top + th + 4;
                RectF r = new RectF(b.left + 2, ty - th, b.left + 6 + tw, ty + 4);
                for (int tries = 0; tries < 6 && overlapsAny(r, placed); tries++) r.offset(0, th + 4);
                placed.add(r);
                label.setAlpha(s.eligible || s == chosen ? 255 : 150);
                canvas.drawText(text, b.left + 4, r.bottom - 4, labelShadow);
                canvas.drawText(text, b.left + 4, r.bottom - 4, label);
            }
            label.setAlpha(255);
        }
    }

    private static boolean overlapsAny(RectF r, List<RectF> placed) {
        for (RectF p : placed) if (RectF.intersects(r, p)) return true;
        return false;
    }

    /** Diagnostics: EV100 of each cell of a 5x5 grid over the frame (row-major), or null to hide. */
    void setZoneEv(double[] evs) {
        zoneEv = evs;
        invalidate();
    }

    private void drawZoneEv(Canvas canvas, RectF f) {
        double[] evs = zoneEv;
        if (evs == null || evs.length != 25) return;
        for (int i = 1; i < 5; i++) {
            canvas.drawLine(f.left + f.width() * i / 5, f.top, f.left + f.width() * i / 5, f.bottom, thin);
            canvas.drawLine(f.left, f.top + f.height() * i / 5, f.right, f.top + f.height() * i / 5, thin);
        }
        for (int i = 0; i < 25; i++) {
            if (Double.isNaN(evs[i])) continue;
            float x = f.left + f.width() * ((i % 5) + 0.5f) / 5;
            float y = f.top + f.height() * ((i / 5) + 0.5f) / 5 + zoneText.getTextSize() / 3;
            String t = String.format(java.util.Locale.US, "%.1f", evs[i]);
            canvas.drawText(t, x, y, zoneShadow);
            canvas.drawText(t, x, y, zoneText);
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
        drawAnalysis(canvas, f);
        if (zoneEv != null && (mode == MeterEngine.METER_MATRIX || mode == MeterEngine.METER_AVERAGE
                || mode == MeterEngine.METER_CENTER)) {
            drawZoneEv(canvas, f);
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
