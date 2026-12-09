package io.github.fwlightless.filmmeter;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.view.View;

/** Small line icons drawn in code, so the app needs no image assets. */
final class IconView extends View {
    static final int GRID = 0;
    static final int LOCK_OPEN = 1;
    static final int LOCK_CLOSED = 2;
    static final int ROTATE = 3;

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private int icon;

    IconView(Context c, int icon, int color) {
        super(c);
        this.icon = icon;
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setStrokeJoin(Paint.Join.ROUND);
        paint.setColor(color);
    }

    void setIcon(int icon) {
        this.icon = icon;
        invalidate();
    }

    void setColor(int color) {
        paint.setColor(color);
        invalidate();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        float s = Math.min(getWidth(), getHeight()) * 0.56f;
        float cx = getWidth() / 2f;
        float cy = getHeight() / 2f;
        float l = cx - s / 2;
        float t = cy - s / 2;
        paint.setStrokeWidth(s * 0.09f);
        switch (icon) {
            case GRID: {
                RectF r = new RectF(l, t, l + s, t + s);
                canvas.drawRoundRect(r, s * 0.12f, s * 0.12f, paint);
                for (int i = 1; i < 3; i++) {
                    canvas.drawLine(l + s * i / 3, t, l + s * i / 3, t + s, paint);
                    canvas.drawLine(l, t + s * i / 3, l + s, t + s * i / 3, paint);
                }
                break;
            }
            case ROTATE: {
                RectF r = new RectF(l + s * 0.18f, t + s * 0.05f, l + s * 0.82f, t + s * 0.95f);
                canvas.drawRoundRect(r, s * 0.08f, s * 0.08f, paint);
                Path arrow = new Path();
                RectF arc = new RectF(l - s * 0.1f, t + s * 0.2f, l + s * 1.1f, t + s * 1.4f);
                arrow.addArc(arc, 200, 140);
                canvas.drawPath(arrow, paint);
                break;
            }
            default: {
                boolean open = icon == LOCK_OPEN;
                RectF body = new RectF(l + s * 0.12f, t + s * 0.45f, l + s * 0.88f, t + s);
                canvas.drawRoundRect(body, s * 0.1f, s * 0.1f, paint);
                Path shackle = new Path();
                float sx = l + s * 0.28f;
                float ex = l + s * 0.72f;
                shackle.moveTo(sx, t + s * 0.45f);
                shackle.lineTo(sx, t + s * 0.25f);
                shackle.arcTo(new RectF(sx, t, ex, t + s * 0.44f), 180, 180);
                shackle.lineTo(ex, open ? t + s * 0.18f : t + s * 0.45f);
                canvas.drawPath(shackle, paint);
                canvas.drawCircle(cx, t + s * 0.72f, s * 0.04f, paint);
                break;
            }
        }
    }
}
