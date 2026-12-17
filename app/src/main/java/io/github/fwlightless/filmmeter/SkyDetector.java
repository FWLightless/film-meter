package io.github.fwlightless.filmmeter;

/**
 * Finds the sky in a small picture of the film frame: smooth, bright cells connected to the top edge.
 *
 * There is no ready-made on-device sky segmentation model, so this is the classic rule-based approach. The
 * preview picture is tone mapped, so brightness is only trusted relative to the rest of the frame, and a 5x5
 * zone only counts as sky when the RAW zone reading also says it is brighter than the frame as a whole (a white
 * wall touching the top of the frame is smooth and bright in the preview, but no brighter than the rest).
 */
final class SkyDetector {
    private SkyDetector() {
    }

    static final class Result {
        /** Sky cells, row-major, cols x rows over the frame. */
        final boolean[] mask;
        final int cols;
        final int rows;
        /** Share of each of the 5x5 metering zones that is sky (0..1), row-major. */
        final double[] zoneFraction;
        /** Share of the whole frame that is sky. */
        final double share;

        Result(boolean[] mask, int cols, int rows, double[] zoneFraction, double share) {
            this.mask = mask;
            this.cols = cols;
            this.rows = rows;
            this.zoneFraction = zoneFraction;
            this.share = share;
        }
    }

    /**
     * @param argb   the frame, w x h pixels, row-major ARGB
     * @param zoneEv EV100 of the 5x5 zones in the same orientation (NaN where unknown), or null
     */
    static Result detect(int[] argb, int w, int h, double[] zoneEv) {
        int cols = 24;
        int rows = Math.max(8, Math.min(36, Math.round(cols * (float) h / Math.max(1, w))));
        int n = cols * rows;
        double[] lum = new double[n];
        double[] tex = new double[n];
        double[] red = new double[n];
        double[] blue = new double[n];
        int[] count = new int[n];
        for (int y = 0; y < h; y++) {
            int cy = Math.min(rows - 1, y * rows / h);
            for (int x = 0; x < w; x++) {
                int cx = Math.min(cols - 1, x * cols / w);
                int c = cy * cols + cx;
                int p = argb[y * w + x];
                double yv = luma(p);
                lum[c] += yv;
                red[c] += (p >> 16) & 0xFF;
                blue[c] += p & 0xFF;
                if (x + 1 < w) tex[c] += Math.abs(luma(argb[y * w + x + 1]) - yv);
                if (y + 1 < h) tex[c] += Math.abs(luma(argb[(y + 1) * w + x]) - yv);
                count[c]++;
            }
        }
        for (int c = 0; c < n; c++) {
            int k = Math.max(1, count[c]);
            lum[c] /= k;
            tex[c] /= k;
            red[c] /= k;
            blue[c] /= k;
        }
        double median = median(lum);

        boolean[] candidate = new boolean[n];
        for (int c = 0; c < n; c++) {
            boolean smooth = tex[c] < 9;
            boolean bright = lum[c] >= median * 1.05 + 4;
            // Blue or neutral sky, or a bright warm one (sunset): not a mid-bright warm surface.
            boolean skyColour = blue[c] >= red[c] - 12 || lum[c] >= median * 1.4 + 10;
            candidate[c] = smooth && bright && skyColour;
        }
        // Flood fill from candidate cells on the top row, between neighbours of similar brightness.
        boolean[] sky = new boolean[n];
        int[] stack = new int[n];
        int top = 0;
        for (int x = 0; x < cols; x++) {
            if (candidate[x]) {
                sky[x] = true;
                stack[top++] = x;
            }
        }
        while (top > 0) {
            int c = stack[--top];
            int cx = c % cols;
            int cy = c / cols;
            int[][] nb = {{cx - 1, cy}, {cx + 1, cy}, {cx, cy - 1}, {cx, cy + 1}};
            for (int[] q : nb) {
                if (q[0] < 0 || q[0] >= cols || q[1] < 0 || q[1] >= rows) continue;
                int d = q[1] * cols + q[0];
                if (sky[d] || !candidate[d]) continue;
                if (Math.abs(lum[d] - lum[c]) > 45) continue;
                sky[d] = true;
                stack[top++] = d;
            }
        }

        double[] zone = new double[25];
        int[] zoneCells = new int[25];
        for (int c = 0; c < n; c++) {
            int zx = Math.min(4, (c % cols) * 5 / cols);
            int zy = Math.min(4, (c / cols) * 5 / rows);
            zone[zy * 5 + zx] += sky[c] ? 1 : 0;
            zoneCells[zy * 5 + zx]++;
        }
        double logMean = Double.NaN;
        if (zoneEv != null) {
            double sum = 0;
            int k = 0;
            for (double e : zoneEv) {
                if (!Double.isNaN(e)) {
                    sum += e;
                    k++;
                }
            }
            if (k > 0) logMean = sum / k;
        }
        double share = 0;
        for (int i = 0; i < 25; i++) {
            zone[i] = zoneCells[i] > 0 ? zone[i] / zoneCells[i] : 0;
            // The RAW reading must agree: sky is brighter than the frame as a whole.
            if (zoneEv != null && !Double.isNaN(logMean)
                    && (Double.isNaN(zoneEv[i]) || zoneEv[i] < logMean + 0.5)) {
                zone[i] = 0;
            }
            share += zone[i] / 25;
        }
        // Clear cells whose zone was ruled out, so the overlay shows what was used.
        for (int c = 0; c < n; c++) {
            int zx = Math.min(4, (c % cols) * 5 / cols);
            int zy = Math.min(4, (c / cols) * 5 / rows);
            if (zone[zy * 5 + zx] == 0) sky[c] = false;
        }
        return new Result(sky, cols, rows, zone, share);
    }

    private static double luma(int p) {
        return 0.299 * ((p >> 16) & 0xFF) + 0.587 * ((p >> 8) & 0xFF) + 0.114 * (p & 0xFF);
    }

    private static double median(double[] v) {
        double[] s = v.clone();
        java.util.Arrays.sort(s);
        return s[s.length / 2];
    }
}
