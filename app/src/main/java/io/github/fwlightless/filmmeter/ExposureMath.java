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

    /** Base phone exposure: 50 ms is a whole number of flicker half-periods for both 50 Hz and 60 Hz mains. */
    public static final double BASE_SECONDS = 0.05;

    /**
     * Picks phone sensor settings that deliver [h] ISO-100 seconds. Gain moves first around a 50 ms shutter;
     * the shutter only gets longer once gain is at its ceiling, and only gets shorter once gain is at its floor.
     * When [flickerHalfPeriod] is positive, shutter times shorter than the base are rounded down to a whole number
     * of half-periods (1/120 s for 60 Hz, 1/100 s for 50 Hz) so artificial light does not beat with the exposure.
     */
    public static Setting choose(double h, int isoMin, int isoMax, double tMin, double tMax,
                                 double flickerHalfPeriod) {
        double t = Math.min(BASE_SECONDS, tMax);
        double iso = h * 100.0 / t;
        if (iso > isoMax) {
            iso = isoMax;
            t = clamp(h * 100.0 / iso, tMin, tMax);
        } else if (iso < isoMin) {
            iso = isoMin;
            t = h * 100.0 / iso;
            if (flickerHalfPeriod > 0 && t >= flickerHalfPeriod) {
                double snapped = Math.floor(t / flickerHalfPeriod + 1e-9) * flickerHalfPeriod;
                double snappedIso = h * 100.0 / snapped;
                if (snappedIso <= isoMax) {
                    t = snapped;
                    iso = snappedIso;
                }
            }
            t = clamp(t, tMin, tMax);
        }
        int isoInt = (int) Math.round(clamp(iso, isoMin, isoMax));
        return new Setting(t, isoInt);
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
            "16", "18", "20", "22", "25", "29", "32", "36", "40", "45", "51", "57", "64"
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
        if (i >= APERTURE_NAMES.length) return ">64";
        return APERTURE_NAMES[i];
    }

    /** Third-stop film speeds. */
    public static final int[] ISO_VALUES = {
            3, 4, 5, 6, 8, 10, 12, 16, 20, 25, 32, 40, 50, 64, 80, 100, 125, 160, 200, 250, 320, 400,
            500, 640, 800, 1000, 1250, 1600, 2000, 2500, 3200, 4000, 5000, 6400
    };

    public static int isoIndexOf(int iso) {
        for (int i = 0; i < ISO_VALUES.length; i++) if (ISO_VALUES[i] == iso) return i;
        return 15; // ISO 100
    }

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
    // Matrix metering

    /**
     * Matrix metering: a centre-weighted mean of zone brightness in which zones far brighter than the scene's
     * median (lamps, sky) are limited to 1.5 stops above it and very dark zones to 3 stops below, so neither
     * drags the reading. [zoneSignals] are linear signals (black level already removed).
     */
    public static double matrixSignal(double[] zoneSignals, int cols, int rows) {
        double[] logs = new double[zoneSignals.length];
        int n = 0;
        for (double z : zoneSignals) if (!Double.isNaN(z)) logs[n++] = log2(Math.max(z, 1e-6));
        if (n == 0) return Double.NaN;
        double med = median(java.util.Arrays.copyOf(logs, n));
        double lo = Math.pow(2, med - 3);
        double hi = Math.pow(2, med + 1.5);
        double sum = 0;
        double weights = 0;
        for (int r = 0; r < rows; r++) {
            for (int c = 0; c < cols; c++) {
                double z = zoneSignals[r * cols + c];
                if (Double.isNaN(z)) continue;
                double dx = (c + 0.5) / cols * 2 - 1;
                double dy = (r + 0.5) / rows * 2 - 1;
                double w = 0.35 + Math.exp(-(dx * dx + dy * dy) / (2 * 0.45 * 0.45));
                sum += w * clamp(Math.max(z, 1e-6), lo, hi);
                weights += w;
            }
        }
        return weights > 0 ? sum / weights : Double.NaN;
    }

    public static double median(double[] v) {
        double[] c = v.clone();
        java.util.Arrays.sort(c);
        int n = c.length;
        return n % 2 == 1 ? c[n / 2] : (c[n / 2 - 1] + c[n / 2]) / 2.0;
    }
}
