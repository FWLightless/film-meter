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
    private boolean whole;
    private boolean grid;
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
    }

    void setListener(Listener l) {
        listener = l;
    }

    void setRegion(RectF r, boolean wholeFrame, boolean matrixGrid) {
        region = new RectF(r);
        whole = wholeFrame;
        grid = matrixGrid;
        invalidate();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        float w = getWidth();
        float h = getHeight();
        if (whole) {
            RectF frame = new RectF(6, 6, w - 6, h - 6);
            canvas.drawRect(frame, shadow);
            canvas.drawRect(frame, stroke);
            if (grid) {
                // Portrait view of the 7 x 5 sensor zones: 5 columns, 7 rows.
                for (int i = 1; i < 5; i++) {
                    float x = w * i / 5f;
                    canvas.drawLine(x, 6, x, h - 6, thin);
                }
                for (int i = 1; i < 7; i++) {
                    float y = h * i / 7f;
                    canvas.drawLine(6, y, w - 6, y, thin);
                }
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
