package io.github.fwlightless.filmmeter;

import java.util.Locale;

/**
 * Pure exposure arithmetic, free of Android types so it can be unit tested on the JVM.
 *
 * Conventions:
 *  - EV100 is the scene exposure value at ISO 100: EV100 = log2(N^2 / t) for a correct exposure at ISO 100.
 *  - "H" is an exposure expressed as ISO-100 seconds: H = t * ISO / 100. A correct exposure at aperture N
 *    satisfies H = N^2 / 2^EV100.
 */
public final class ExposureMath {
    private ExposureMath() {}

    public static double log2(double x) {
        return Math.log(x) / Math.log(2.0);
    }

    /** EV100 that the exposure (N, t, iso) itself represents. */
    public static double exposureEv100(double aperture, double seconds, double iso) {
        return log2(aperture * aperture / seconds) - log2(iso / 100.0);
    }

    /**
     * Scene EV100 from a linear signal. If the frame was exposed at (N, t, iso) and the metered area produced
     * [signal], while a correctly exposed mid-grey produces [reference], the scene is brighter than the
     * exposure by log2(signal / reference) stops.
     */
    public static double sceneEv100(double aperture, double seconds, double iso, double signal, double reference) {
        return exposureEv100(aperture, seconds, iso) + log2(signal / reference);
    }

    /** ISO-100 seconds for a correct exposure of a scene at [ev100] through aperture [aperture]. */
    public static double iso100Seconds(double aperture, double ev100) {
        return aperture * aperture / Math.pow(2.0, ev100);
    }

    /** Shutter time for the film camera. Positive [compStops] gives more exposure. */
    public static double shutterFor(double ev100, double iso, double aperture, double compStops) {
        double ev = ev100 + log2(iso / 100.0) - compStops;
        return aperture * aperture / Math.pow(2.0, ev);
    }

    /** Aperture for the film camera at a fixed shutter time. Positive [compStops] gives more exposure. */
    public static double apertureFor(double ev100, double iso, double seconds, double compStops) {
        double ev = ev100 + log2(iso / 100.0) - compStops;
        return Math.sqrt(seconds * Math.pow(2.0, ev));
    }

    /** New mid-grey reference so that the current reading becomes [trueEv100]. */
    public static double recalibratedReference(double oldReference, double currentEv100, double trueEv100) {
        return oldReference * Math.pow(2.0, currentEv100 - trueEv100);
    }

    // ---------------------------------------------------------------------------------------------------------
    // Phone sensor settings

    public static final class Setting {
        public final double seconds;
        public final int iso;

        public Setting(double seconds, int iso) {
            this.seconds = seconds;
            this.iso = iso;
        }

        public double h() {
            return seconds * iso / 100.0;
        }

        @Override
        public String toString() {
            return String.format(Locale.US, "t=%.6f iso=%d", seconds, iso);
        }
    }

    /**
     * Picks phone sensor settings that deliver [h] ISO-100 seconds.
     *
     * Gain stays at the sensor's base ISO and only the shutter time changes, because phones' reported ISO does not
     * always match the gain actually applied (a OnePlus 15R read about half a stop low at ISO 450 against ISO 110),
     * while shutter time is exact. Gain only rises once the shutter reaches [tMax], in very dark scenes.
     * When [flickerHalfPeriod] is positive, shutter times are rounded down to a whole number of half-periods
     * (1/120 s for 60 Hz, 1/100 s for 50 Hz) so artificial light does not beat with the exposure.
     */
    public static Setting choose(double h, int isoMin, int isoMax, double tMin, double tMax,
                                 double flickerHalfPeriod) {
        double iso = isoMin;
        double t = h * 100.0 / iso;
        if (t > tMax) {
            t = tMax;
            iso = clamp(h * 100.0 / t, isoMin, isoMax);
        } else {
            if (flickerHalfPeriod > 0 && t >= flickerHalfPeriod) {
                t = Math.floor(t / flickerHalfPeriod + 1e-9) * flickerHalfPeriod;
            }
            t = clamp(t, tMin, tMax);
        }
        return new Setting(t, (int) Math.round(clamp(iso, isoMin, isoMax)));
    }

    public static double clamp(double v, double lo, double hi) {
        return Math.max(lo, Math.min(hi, v));
    }

    // ---------------------------------------------------------------------------------------------------------
    // Third-stop scales

    /** Third-stop shutter speeds; index i has exact value 2^((i - SHUTTER_ONE_SECOND) / 3). */
    public static final String[] SHUTTER_NAMES = {
            "1/8000", "1/6400", "1/5000", "1/4000", "1/3200", "1/2500", "1/2000", "1/1600", "1/1250",
            "1/1000", "1/800", "1/640", "1/500", "1/400", "1/320", "1/250", "1/200", "1/160",
            "1/125", "1/100", "1/80", "1/60", "1/50", "1/40", "1/30", "1/25", "1/20",
            "1/15", "1/13", "1/10", "1/8", "1/6", "1/5", "1/4", "1/3", "1/2.5",
            "1/2", "1/1.6", "1/1.3", "1\"", "1.3\"", "1.6\"", "2\"", "2.5\"", "3.2\"",
            "4\"", "5\"", "6\"", "8\"", "10\"", "13\"", "15\"", "20\"", "25\"",
            "30\"", "40\"", "50\"", "60\""
    };
    public static final int SHUTTER_ONE_SECOND = 39;

    public static double shutterSeconds(int index) {
        return Math.pow(2.0, (index - SHUTTER_ONE_SECOND) / 3.0);
    }

    /** Index of the nearest third-stop shutter, or -1 / length when out of range by more than 1/6 stop. */
    public static int nearestShutterIndex(double seconds) {
        double thirds = log2(seconds) * 3.0 + SHUTTER_ONE_SECOND;
        int i = (int) Math.round(thirds);
        if (i < 0) return -1;
        if (i >= SHUTTER_NAMES.length) return SHUTTER_NAMES.length;
        return i;
    }

    public static String shutterName(double seconds) {
        if (!(seconds > 0) || Double.isInfinite(seconds)) return "—";
        int i = nearestShutterIndex(seconds);
        if (i < 0) return "<1/8000";
        if (i >= SHUTTER_NAMES.length) {
            if (seconds < 120) return String.format(Locale.US, "%.0f\"", seconds);
            return String.format(Locale.US, "%.1f′", seconds / 60.0);
        }
        return SHUTTER_NAMES[i];
    }

    /** Full-stop shutter speeds found on mechanical cameras, as indexes into SHUTTER_NAMES. */
    public static boolean isFullStopShutter(int index) {
        return (index - SHUTTER_ONE_SECOND) % 3 == 0;
    }

    /** Third-stop apertures; index i has exact value 2^(i / 6). */
    public static final String[] APERTURE_NAMES = {
            "1.0", "1.1", "1.2", "1.4", "1.6", "1.8", "2", "2.2", "2.5", "2.8", "3.2", "3.5",
            "4", "4.5", "5", "5.6", "6.3", "7.1", "8", "9", "10", "11", "13", "14",
            "16", "18", "20", "22", "25", "29", "32", "36", "40", "45", "51", "57", "64",
            "72", "80", "90", "100", "115", "128", "145", "160", "180", "200", "230", "256", "290", "320", "360",
            "410", "460", "512"
    };

    public static double apertureValue(int index) {
        return Math.pow(2.0, index / 6.0);
    }

    public static int nearestApertureIndex(double aperture) {
        return (int) Math.round(log2(aperture) * 6.0);
    }

    public static String apertureName(double aperture) {
        if (!(aperture > 0) || Double.isInfinite(aperture)) return "—";
        int i = nearestApertureIndex(aperture);
        if (i < 0) return "<1.0";
        if (i >= APERTURE_NAMES.length) return ">512";
        return APERTURE_NAMES[i];
    }

    /** Third-stop film speeds. */
    public static final int[] ISO_VALUES = {
            3, 4, 5, 6, 8, 10, 12, 16, 20, 25, 32, 40, 50, 64, 80, 100, 125, 160, 200, 250, 320, 400,
            500, 640, 800, 1000, 1250, 1600, 2000, 2500, 3200, 4000, 5000, 6400
    };

    /**
     * For mechanical cameras with full-stop speeds: the nearest full-stop speed and how many thirds the aperture
     * must open (+) or close (-) to make up the difference. Returns {shutterIndex, thirds}, or null if out of range.
     */
    public static int[] fullStopHint(double seconds) {
        double thirds = log2(seconds) * 3.0 + SHUTTER_ONE_SECOND;
        int nearestFull = (int) (Math.round((thirds - SHUTTER_ONE_SECOND) / 3.0) * 3 + SHUTTER_ONE_SECOND);
        if (nearestFull < 0 || nearestFull >= SHUTTER_NAMES.length) return null;
        int residual = (int) Math.round(thirds - nearestFull);
        return new int[]{nearestFull, residual};
    }

    /** Parses "1/250", "0.5", "2", "2s" or 2" into seconds; returns NaN when it cannot. */
    public static double parseShutter(String text) {
        if (text == null) return Double.NaN;
        String s = text.trim().replace("\"", "").replace("s", "").replace("S", "").replace("″", "");
        try {
            if (s.contains("/")) {
                String[] parts = s.split("/");
                if (parts.length != 2) return Double.NaN;
                double a = Double.parseDouble(parts[0].trim());
                double b = Double.parseDouble(parts[1].trim());
                return b > 0 ? a / b : Double.NaN;
            }
            return Double.parseDouble(s);
        } catch (NumberFormatException e) {
            return Double.NaN;
        }
    }

    // ---------------------------------------------------------------------------------------------------------
    // Whole-frame metering patterns. Zone values are linear signals (black level removed), row-major.

    /**
     * Average of the frame, taken the way the eye and camera meters judge brightness: in stops (a log mean), with
     * each zone held to at most 3 stops above the frame's mean. A plain linear mean lets a window or lamp
     * covering a few percent of the frame pull the reading one to two stops too bright.
     */
    public static double averageSignal(double[] zones) {
        return weightedLogMean(zones, null);
    }

    /**
     * Centre-weighted mean in stops: Gaussian weights over the frame (coordinates -1..1 on each axis, sigma 0.35),
     * so the central third carries most of the reading and the edges still count a little. Bright zones are held
     * as in {@link #averageSignal}.
     */
    public static double centerWeightedSignal(double[] zones, int cols, int rows) {
        double[] w = new double[zones.length];
        for (int r = 0; r < rows; r++) {
            for (int c = 0; c < cols; c++) {
                double dx = (c + 0.5) / cols * 2 - 1;
                double dy = (r + 0.5) / rows * 2 - 1;
                w[r * cols + c] = Math.exp(-(dx * dx + dy * dy) / (2 * 0.35 * 0.35));
            }
        }
        return weightedLogMean(zones, w);
    }

    private static double weightedLogMean(double[] zones, double[] weights) {
        // Start from the plain log mean, then hold zones to 3 stops above (and 6 below) it and average again.
        // Anchoring on the mean rather than the median keeps a half-bright, half-dark frame steady: the
        // median there flips between the two halves from frame to frame and the reading jumped with it.
        double centre = Double.NaN;
        for (int pass = 0; pass < 3; pass++) {
            double hi = Double.isNaN(centre) ? Double.MAX_VALUE : centre * 8;
            double lo = Double.isNaN(centre) ? 1e-6 : centre / 64;
            double sum = 0;
            double wsum = 0;
            for (int i = 0; i < zones.length; i++) {
                double z = zones[i];
                if (Double.isNaN(z)) continue;
                double w = weights != null ? weights[i] : 1.0;
                sum += w * Math.log(clamp(Math.max(z, 1e-6), lo, hi));
                wsum += w;
            }
            if (wsum <= 0) return Double.NaN;
            centre = Math.exp(sum / wsum);
        }
        return centre;
    }


    /** Groups a fine grid into a coarse grid of [outCols] x [outRows] by averaging blocks. */
    public static double[] regroup(double[] zones, int cols, int rows, int outCols, int outRows) {
        double[] out = new double[outCols * outRows];
        int[] counts = new int[out.length];
        for (int r = 0; r < rows; r++) {
            for (int c = 0; c < cols; c++) {
                double z = zones[r * cols + c];
                if (Double.isNaN(z)) continue;
                int i = (r * outRows / rows) * outCols + (c * outCols / cols);
                out[i] += z;
                counts[i]++;
            }
        }
        for (int i = 0; i < out.length; i++) out[i] = counts[i] > 0 ? out[i] / counts[i] : Double.NaN;
        return out;
    }

    /**
     * Matrix (evaluative) metering on a 5 x 5 grid: zones more than 2.5 stops brighter or darker than the median
     * zone are outliers (lamps, windows, deep shadow) and are dropped; of the rest, the two brightest and two
     * darkest are also dropped; the remaining zones are averaged.
     */
    public static double matrixSignal(double[] zones5x5) {
        int side = (int) Math.round(Math.sqrt(zones5x5.length));
        double[] value = new double[zones5x5.length];
        double[] weight = new double[zones5x5.length];
        int n = 0;
        double logSum = 0;
        for (int i = 0; i < zones5x5.length; i++) {
            double z = zones5x5[i];
            if (Double.isNaN(z)) continue;
            value[n] = Math.max(z, 1e-6);
            // Centre weighting, fitted to a Sony ZV-E10 II in multi-segment metering: in a door with bright
            // glass panels Sony read brighter than even a plain mean of the whole frame, which only weighting
            // the middle of the frame can give. Weight 1 at the centre, 0.61 one zone out, 0.14 at the edge
            // midpoints and 0.02 in the corners.
            double dx = side > 1 ? ((i % side) - (side - 1) / 2.0) / ((side - 1) / 2.0) : 0;
            double dy = side > 1 ? ((i / side) - (side - 1) / 2.0) / ((side - 1) / 2.0) : 0;
            weight[n] = Math.exp(-(dx * dx + dy * dy) / (2 * MATRIX_SIGMA * MATRIX_SIGMA));
            logSum += log2(value[n]);
            n++;
        }
        if (n == 0) return Double.NaN;
        // Outliers are judged against the log mean, not the median: in a frame that is half window, half room
        // the median jumps between the two halves and the reading jumped by the whole difference.
        double centre = logSum / n;
        // No zones are dropped by rank: with unequal weights, which zone is dropped switches as the phone moves
        // and the reading jumped. Zones far from the log mean instead fade out smoothly (a zone crossing a hard
        // limit made the reading jump the same way): bright zones count fully to 3 stops above the
        // mean and fade out by 5, dark zones fade from 1.5 to 3.5 under. The kept zones are averaged with a power
        // of MATRIX_POWER, between a mean in stops (0) and a plain mean (1).
        double sum = 0;
        double wsum = 0;
        for (int i = 0; i < n; i++) {
            double w = weight[i] * outlierWeight(log2(value[i]) - centre);
            sum += w * Math.pow(value[i], MATRIX_POWER);
            wsum += w;
        }
        if (wsum < 1e-12) return Math.pow(2, centre);
        return Math.pow(sum / wsum, 1 / MATRIX_POWER);
    }

    static final double MATRIX_POWER = 0.8;
    /** Width of the matrix centre weighting, in half-frames (the edge zones sit at 1). */
    static final double MATRIX_SIGMA = 0.5;

    /** Weight of a zone [stops] from the log mean: 1 from -1.5 to +3, falling smoothly (cosine) to 0 at -3.5 / +5. */
    static double outlierWeight(double stops) {
        double x;
        if (stops > 3) x = (stops - 3) / 2;
        else if (stops < -1.5) x = (-1.5 - stops) / 2;
        else return 1;
        if (x >= 1) return 0;
        return 0.5 * (1 + Math.cos(Math.PI * x));
    }

    /** How far above mid-grey highlight-priority metering places the brightest 1% of the frame, in stops. */
    public static final double HIGHLIGHT_PLACEMENT_STOPS = 2.0;

    /** Value (as a fraction of [maxValue]) below which [fraction] of the histogram's samples fall. */
    public static double percentile(long[] histogram, double fraction, double maxValue) {
        long total = 0;
        for (long h : histogram) total += h;
        if (total == 0) return Double.NaN;
        long target = (long) Math.ceil(total * fraction);
        long running = 0;
        for (int i = 0; i < histogram.length; i++) {
            running += histogram[i];
            if (running >= target) return (i + 0.5) / histogram.length * maxValue;
        }
        return maxValue;
    }

    /**
     * Auto-zone: indexes of the darkest, the middle (median) and the brightest zone of a grid, in that order.
     * Returns null when there are no valid zones.
     */
    public static int[] autoZonePicks(double[] zones) {
        Integer[] order = new Integer[zones.length];
        int n = 0;
        for (int i = 0; i < zones.length; i++) if (!Double.isNaN(zones[i])) order[n++] = i;
        if (n == 0) return null;
        Integer[] valid = java.util.Arrays.copyOf(order, n);
        java.util.Arrays.sort(valid, (a, b) -> Double.compare(zones[a], zones[b]));
        return new int[]{valid[0], valid[n / 2], valid[n - 1]};
    }

    /** Subject brightness range: the spread between the brightest and darkest point, in stops. */
    public static double brightnessRange(double[] pointEv) {
        double lo = Double.POSITIVE_INFINITY;
        double hi = Double.NEGATIVE_INFINITY;
        for (double e : pointEv) {
            lo = Math.min(lo, e);
            hi = Math.max(hi, e);
        }
        return hi - lo;
    }

    // ---------------------------------------------------------------------------------------------------------
    // Full / half / third stop scales for cameras and lenses

    public static final int STEP_FULL = 1;
    public static final int STEP_HALF = 2;
    public static final int STEP_THIRD = 3;

    private static final String[] HALF_SHUTTER_NAMES = {
            "1/8000", "1/6000", "1/4000", "1/3000", "1/2000", "1/1500", "1/1000", "1/750", "1/500", "1/350",
            "1/250", "1/180", "1/125", "1/90", "1/60", "1/45", "1/30", "1/20", "1/15", "1/10", "1/8", "1/6",
            "1/4", "1/3", "1/2", "0.7\"", "1\"", "1.5\"", "2\"", "3\"", "4\"", "6\"", "8\"", "12\"", "15\"",
            "20\"", "30\"", "45\"", "60\""
    };
    private static final String[] HALF_APERTURE_NAMES = {
            "1.0", "1.2", "1.4", "1.7", "2", "2.4", "2.8", "3.3", "4", "4.8", "5.6", "6.7", "8", "9.5", "11", "13",
            "16", "19", "22", "27", "32", "38", "45", "54", "64", "76", "90", "108", "128", "152", "180", "215",
            "256", "304", "360", "430", "512"
    };

    /** An ordered list of settings (shortest shutter or widest aperture first) with their markings. */
    public static final class Scale {
        public final double[] values;
        public final String[] names;
        /** Whether each entry is a full stop (drawn larger). */
        public final boolean[] full;

        Scale(double[] values, String[] names, boolean[] full) {
            this.values = values;
            this.names = names;
            this.full = full;
        }

        public int size() {
            return values.length;
        }

        /** Index of the entry nearest to [v] in stops. */
        public int nearest(double v) {
            int best = 0;
            double bestDiff = Double.MAX_VALUE;
            for (int i = 0; i < values.length; i++) {
                double d = Math.abs(log2(values[i] / v));
                if (d < bestDiff) {
                    bestDiff = d;
                    best = i;
                }
            }
            return best;
        }

        /** Entries from [lo] to [hi] inclusive (by value, tolerant of marking rounding). */
        public Scale between(double lo, double hi) {
            double a = Math.min(lo, hi) / Math.pow(2, 1.0 / 12);
            double b = Math.max(lo, hi) * Math.pow(2, 1.0 / 12);
            int n = 0;
            for (double v : values) if (v >= a && v <= b) n++;
            double[] vs = new double[n];
            String[] ns = new String[n];
            boolean[] fs = new boolean[n];
            int k = 0;
            for (int i = 0; i < values.length; i++) {
                if (values[i] >= a && values[i] <= b) {
                    vs[k] = values[i];
                    ns[k] = names[i];
                    fs[k] = full[i];
                    k++;
                }
            }
            return new Scale(vs, ns, fs);
        }
    }

    public static Scale shutterScale(int step) {
        if (step == STEP_HALF) {
            int n = HALF_SHUTTER_NAMES.length;
            double[] v = new double[n];
            boolean[] f = new boolean[n];
            for (int j = 0; j < n; j++) {
                v[j] = Math.pow(2, (j - 26) / 2.0);
                f[j] = j % 2 == 0;
            }
            return new Scale(v, HALF_SHUTTER_NAMES.clone(), f);
        }
        java.util.List<Double> vs = new java.util.ArrayList<>();
        java.util.List<String> ns = new java.util.ArrayList<>();
        java.util.List<Boolean> fs = new java.util.ArrayList<>();
        for (int i = 0; i < SHUTTER_NAMES.length; i++) {
            boolean isFull = isFullStopShutter(i);
            if (step == STEP_FULL && !isFull) continue;
            vs.add(shutterSeconds(i));
            ns.add(SHUTTER_NAMES[i]);
            fs.add(isFull);
        }
        return toScale(vs, ns, fs);
    }

    public static Scale apertureScale(int step) {
        if (step == STEP_HALF) {
            int n = HALF_APERTURE_NAMES.length;
            double[] v = new double[n];
            boolean[] f = new boolean[n];
            for (int j = 0; j < n; j++) {
                v[j] = Math.pow(2, j / 4.0);
                f[j] = j % 2 == 0;
            }
            return new Scale(v, HALF_APERTURE_NAMES.clone(), f);
        }
        java.util.List<Double> vs = new java.util.ArrayList<>();
        java.util.List<String> ns = new java.util.ArrayList<>();
        java.util.List<Boolean> fs = new java.util.ArrayList<>();
        for (int i = 0; i < APERTURE_NAMES.length; i++) {
            boolean isFull = i % 3 == 0;
            if (step == STEP_FULL && !isFull) continue;
            vs.add(apertureValue(i));
            ns.add(APERTURE_NAMES[i]);
            fs.add(isFull);
        }
        return toScale(vs, ns, fs);
    }

    private static Scale toScale(java.util.List<Double> vs, java.util.List<String> ns, java.util.List<Boolean> fs) {
        double[] v = new double[vs.size()];
        boolean[] f = new boolean[vs.size()];
        for (int i = 0; i < v.length; i++) {
            v[i] = vs.get(i);
            f[i] = fs.get(i);
        }
        return new Scale(v, ns.toArray(new String[0]), f);
    }

    /** "1/250", "4\"", "2m 17s", "1h 05m". */
    public static String formatDuration(double seconds) {
        if (!(seconds > 0) || Double.isInfinite(seconds)) return "—";
        if (seconds < 0.95) return String.format(Locale.US, "1/%.0f", 1 / seconds);
        if (seconds < 60) {
            return seconds < 10 ? String.format(Locale.US, "%.1fs", seconds).replace(".0s", "s")
                    : String.format(Locale.US, "%.0fs", seconds);
        }
        long s = Math.round(seconds);
        if (s < 3600) return String.format(Locale.US, "%dm %02ds", s / 60, s % 60);
        return String.format(Locale.US, "%dh %02dm", s / 3600, (s % 3600) / 60);
    }

    /** A deviation in stops as a short tag: "+⅓", "−½", "" when under 1/12 stop. */
    public static String stopTag(double stops) {
        double sixths = Math.round(stops * 6);
        if (sixths == 0) return "";
        String sign = sixths > 0 ? "+" : "−";
        double a = Math.abs(sixths) / 6.0;
        int whole = (int) Math.floor(a + 1e-9);
        double frac = a - whole;
        String f;
        if (Math.abs(frac) < 1e-6) f = "";
        else if (Math.abs(frac - 1.0 / 6) < 1e-6) f = "⅙";
        else if (Math.abs(frac - 1.0 / 3) < 1e-6) f = "⅓";
        else if (Math.abs(frac - 0.5) < 1e-6) f = "½";
        else if (Math.abs(frac - 2.0 / 3) < 1e-6) f = "⅔";
        else f = "⅚";
        return sign + (whole > 0 ? String.valueOf(whole) : "") + f;
    }

    // ---------------------------------------------------------------------------------------------------------
    // Framing

    /** The phone frame in portrait, expressed as a 4:3 frame with a full-frame diagonal (mm). */
    public static final double PHONE_SHORT_MM = 43.27 * 0.6;
    public static final double PHONE_LONG_MM = 43.27 * 0.8;

    /**
     * Size of a film frame ([filmWidth] x [filmHeight] mm, as it should appear on screen) behind a lens of
     * [lensFocal] mm, as fractions of the phone's portrait frame width and height, given the phone camera's
     * 35 mm equivalent focal length [phoneEq].
     */
    public static double[] frameFraction(double filmWidth, double filmHeight, double lensFocal, double phoneEq) {
        double w = (filmWidth / lensFocal) / (PHONE_SHORT_MM / phoneEq);
        double h = (filmHeight / lensFocal) / (PHONE_LONG_MM / phoneEq);
        return new double[]{w, h};
    }

    public static double median(double[] v) {
        double[] c = v.clone();
        java.util.Arrays.sort(c);
        int n = c.length;
        return n % 2 == 1 ? c[n / 2] : (c[n / 2 - 1] + c[n / 2]) / 2.0;
    }
}
