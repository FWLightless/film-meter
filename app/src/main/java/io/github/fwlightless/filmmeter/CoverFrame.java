package io.github.fwlightless.filmmeter;

import android.content.Context;
import android.view.View;
import android.widget.FrameLayout;

/**
 * Fills the space it is given with a 3:4 (portrait sensor) child that covers it, centred and cropped, so the
 * viewfinder can be as large as the screen allows without distorting the image.
 */
final class CoverFrame extends FrameLayout {
    CoverFrame(Context c) {
        super(c);
        setClipChildren(true);
    }

    /** Visible part of the child: {width fraction, height fraction}. */
    float[] visibleFraction() {
        View child = getChildCount() > 0 ? getChildAt(0) : null;
        if (child == null || child.getWidth() == 0 || child.getHeight() == 0) return new float[]{1f, 1f};
        return new float[]{Math.min(1f, (float) getWidth() / child.getWidth()),
                Math.min(1f, (float) getHeight() / child.getHeight())};
    }

    @Override
    protected void onMeasure(int widthSpec, int heightSpec) {
        int w = MeasureSpec.getSize(widthSpec);
        int h = MeasureSpec.getSize(heightSpec);
        if (MeasureSpec.getMode(heightSpec) == MeasureSpec.UNSPECIFIED) h = w * 4 / 3;
        setMeasuredDimension(w, h);
        int cw = Math.max(w, h * 3 / 4);
        int ch = cw * 4 / 3;
        for (int i = 0; i < getChildCount(); i++) {
            getChildAt(i).measure(MeasureSpec.makeMeasureSpec(cw, MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(ch, MeasureSpec.EXACTLY));
        }
    }

    @Override
    protected void onLayout(boolean changed, int l, int t, int r, int b) {
        int w = r - l;
        int h = b - t;
        for (int i = 0; i < getChildCount(); i++) {
            View c = getChildAt(i);
            int left = (w - c.getMeasuredWidth()) / 2;
            int top = (h - c.getMeasuredHeight()) / 2;
            c.layout(left, top, left + c.getMeasuredWidth(), top + c.getMeasuredHeight());
        }
    }
}
