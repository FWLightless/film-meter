package io.github.fwlightless.filmmeter;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.View;
import android.view.animation.DecelerateInterpolator;

import java.util.Locale;

/**
 * An exposure slide rule. The aperture column is fixed; the shutter column slides with the reading so that each
 * shutter speed sits level with the aperture it pairs with. Times longer than the slowest marked speed are shown
 * as boxes on the aperture rows, with the film's reciprocity correction applied.
 */
final class ScaleView extends View {
    private static final int LIGHT = Color.rgb(230, 230, 230);
    private static final int DARK = Color.rgb(32, 32, 34);
    private static final int INK = Color.rgb(24, 24, 24);
    private static final int DOT = Color.rgb(222, 196, 170);
    private static final float SPLIT = 0.54f;

    private final float density;
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint shutterText = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint apertureText = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint minorText = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint boxText = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint box = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint dot = new Paint(Paint.ANTI_ALIAS_FLAG);

    // Configuration
    private ExposureMath.Scale apertures = ExposureMath.apertureScale(ExposureMath.STEP_THIRD).between(1.4, 22);
    private ExposureMath.Scale shutters = ExposureMath.shutterScale(ExposureMath.STEP_THIRD).between(1.0 / 8000, 60);
    private boolean bulb = true;
    private boolean interLabels;
    private boolean mirrored;
    private Film film;

    /** Exposure value at the film's ISO with compensation applied; NaN hides the shutter column. */
    private double evAtIso = Double.NaN;
    private double shownEv = Double.NaN;
    private ValueAnimator animator;

    /** Results for the caller's status line. */
    boolean anyCorrected;
    boolean anyUnsupported;

    ScaleView(Context c) {
        super(c);
        density = c.getResources().getDisplayMetrics().density;
        shutterText.setColor(INK);
        shutterText.setTextSize(13 * density);
        apertureText.setColor(Color.WHITE);
        apertureText.setTextSize(14 * density);
        minorText.setColor(Color.rgb(160, 160, 160));
        minorText.setTextSize(9 * density);
        boxText.setColor(INK);
        boxText.setTextSize(10.5f * density);
        boxText.setTextAlign(Paint.Align.CENTER);
        box.setStyle(Paint.Style.STROKE);
        box.setStrokeWidth(1.3f * density);
        box.setColor(INK);
        dot.setColor(DOT);
    }

    void configure(ExposureMath.Scale apertureScale, ExposureMath.Scale shutterScale, boolean hasBulb, Film f,
                   boolean labels, boolean mirror) {
        apertures = apertureScale;
        shutters = shutterScale;
        bulb = hasBulb;
        film = f;
        interLabels = labels;
        mirrored = mirror;
        invalidate();
    }

    /** Sets the exposure value at the film's ISO (compensation included); animates the slide. */
    void setEv(double ev) {
        if (Double.isNaN(ev)) {
            if (animator != null) animator.cancel();
            evAtIso = shownEv = Double.NaN;
            invalidate();
            return;
        }
        if (Double.isNaN(shownEv) || Math.abs(ev - shownEv) > 12) {
            evAtIso = shownEv = ev;
            invalidate();
            return;
        }
        if (Math.abs(ev - evAtIso) < 1e-6) return;
        evAtIso = ev;
        if (animator != null) animator.cancel();
        animator = ValueAnimator.ofFloat((float) shownEv, (float) ev);
        animator.setDuration(260);
        animator.setInterpolator(new DecelerateInterpolator());
        animator.addUpdateListener(a -> {
            shownEv = (float) a.getAnimatedValue();
            invalidate();
        });
        animator.start();
    }

    // Vertical layout: one row per aperture step, positions in stops of log2(N^2).

    private double topStop() {
        return ExposureMath.log2(apertures.values[0] * apertures.values[0]);
    }

    private double bottomStop() {
        double n = apertures.values[apertures.size() - 1];
        return ExposureMath.log2(n * n);
    }

    /** Blank space above the first and below the last aperture row, as on Lightme. */
    private float pad() {
        return Math.max(40 * density, getHeight() * 0.07f);
    }

    private float yOfStop(double stop) {
        double span = Math.max(1, bottomStop() - topStop());
        return (float) (pad() + (stop - topStop()) / span * (getHeight() - 2 * pad()));
    }

    @Override
    protected void onDraw(Canvas canvas) {
        float w = getWidth();
        float h = getHeight();
        float seam = mirrored ? w * (1 - SPLIT) : w * SPLIT;
        canvas.drawColor(DARK);
        fill.setColor(LIGHT);
        if (mirrored) canvas.drawRect(seam, 0, w, h, fill);
        else canvas.drawRect(0, 0, seam, h, fill);

        float r = 2.6f * density;
        float gap = 5 * density;
        anyCorrected = false;
        anyUnsupported = false;

        // Aperture column: fixed.
        for (int i = 0; i < apertures.size(); i++) {
            double n = apertures.values[i];
            float y = yOfStop(ExposureMath.log2(n * n));
            float dx = mirrored ? seam - r - 1.5f * density : seam + r + 1.5f * density;
            canvas.drawCircle(dx, y, apertures.full[i] ? r : r * 0.75f, dot);
            boolean label = apertures.full[i] || interLabels;
            if (!label) continue;
            Paint p = apertures.full[i] ? apertureText : minorText;
            String s = apertures.names[i];
            float tx = mirrored ? seam - 2 * r - gap - p.measureText(s) : seam + 2 * r + gap;
            canvas.drawText(s, tx, y + p.getTextSize() * 0.36f, p);
        }

        if (Double.isNaN(shownEv)) return;

        // Shutter column: slides. A time t pairs with the aperture at log2(N^2) = log2(t) + EV.
        // Marked speeds stop at 1 s, at the camera's slowest speed, or where the film starts to need correction.
        double slowestMarked = shutters.values[0];
        for (int i = 0; i < shutters.size(); i++) {
            double t = shutters.values[i];
            if (t > 1.01) break;
            if (film != null && film.correct(t).corrected) break;
            slowestMarked = t;
        }
        for (int i = 0; i < shutters.size(); i++) {
            double t = shutters.values[i];
            if (t > slowestMarked * 1.01) break;
            double stop = ExposureMath.log2(t) + shownEv;
            float y = yOfStop(stop);
            if (y < -20 * density || y > h + 20 * density) continue;
            float dx = mirrored ? seam + r + 1.5f * density : seam - r - 1.5f * density;
            canvas.drawCircle(dx, y, shutters.full[i] ? r : r * 0.75f, dot);
            boolean label = shutters.full[i] || interLabels;
            if (!label) continue;
            Paint p = shutters.full[i] ? shutterText : minorText;
            String s = dialName(shutters.names[i]);
            if (!shutters.full[i]) p.setColor(Color.rgb(120, 120, 120));
            float tx = mirrored ? seam + 2 * r + gap : seam - 2 * r - gap - p.measureText(s);
            canvas.drawText(s, tx, y + p.getTextSize() * 0.36f, p);
            if (!shutters.full[i]) p.setColor(Color.rgb(160, 160, 160));
        }

        // Long exposures: boxes on aperture rows, reciprocity applied.
        double slowest = shutters.values[shutters.size() - 1];
        for (int i = 0; i < apertures.size(); i++) {
            if (!apertures.full[i] && !interLabels) continue;
            double n = apertures.values[i];
            double metered = n * n / Math.pow(2, shownEv);
            if (metered <= slowestMarked * 1.12) continue;
            Film.Correction c = film != null ? film.correct(metered) : new Film.Correction(metered, false, false);
            if (c.seconds > slowest * 1.12 && !bulb) continue;
            if (c.corrected) anyCorrected = true;
            if (c.unsupported) anyUnsupported = true;
            String s = ExposureMath.formatDuration(c.seconds).replace(" ", "") + (c.corrected ? "*" : "")
                    + (c.unsupported ? "!" : "");
            float y = yOfStop(ExposureMath.log2(n * n));
            float room = (mirrored ? w - seam : seam) - 2 * r - gap - 4 * density;
            float bw = Math.min(room, Math.max(boxText.measureText(s) + 12 * density, 40 * density));
            float bh = 22 * density;
            float textSize = boxText.getTextSize();
            float fit = (bw - 8 * density) / Math.max(1, boxText.measureText(s));
            if (fit < 1) boxText.setTextSize(textSize * fit);
            float cx = mirrored ? seam + 2 * r + gap + bw / 2 : seam - 2 * r - gap - bw / 2;
            RectF rect = new RectF(cx - bw / 2, y - bh / 2, cx + bw / 2, y + bh / 2);
            fill.setColor(LIGHT);
            canvas.drawRoundRect(rect, 7 * density, 7 * density, fill);
            canvas.drawRoundRect(rect, 7 * density, 7 * density, box);
            canvas.drawText(s, cx, y + boxText.getTextSize() * 0.36f, boxText);
            boxText.setTextSize(textSize);
        }
    }

    /** "1/125" → "125", "1\"" → "1", as engraved on a shutter dial. */
    private static String dialName(String name) {
        if (name.startsWith("1/")) return name.substring(2);
        return name.replace("\"", "");
    }

    @Override
    public String toString() {
        return String.format(Locale.US, "ScaleView ev=%.2f", shownEv);
    }
}
