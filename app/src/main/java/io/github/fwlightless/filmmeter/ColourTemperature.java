package io.github.fwlightless.filmmeter;

/**
 * Correlated colour temperature of the light from the RAW colour of the measured area, using the camera's own
 * colour matrices (CIE XYZ to camera RGB, as in a DNG file), interpolated between the two reference illuminants
 * the way DNG readers do. The area is assumed grey on average, so a strongly coloured scene (a red wall, green
 * foliage) shifts the estimate; it is good enough to tell daylight from tungsten light.
 */
final class ColourTemperature {
    private final double[][] m1;
    private final double[][] m2;
    private final double cct1;
    private final double cct2;

    /**
     * @param m1   XYZ to camera RGB under the first reference illuminant (calibration applied)
     * @param cct1 colour temperature of that illuminant, in kelvin
     * @param m2   the same for the second illuminant, or null
     */
    ColourTemperature(double[][] m1, double cct1, double[][] m2, double cct2) {
        this.m1 = m1;
        this.cct1 = cct1;
        this.m2 = m2;
        this.cct2 = cct2;
    }

    /** Kelvin for camera RGB (black removed; any common scale), or NaN. */
    double kelvin(double r, double g, double b) {
        if (!(r > 0) || !(g > 0) || !(b > 0)) return Double.NaN;
        double cct = 5000;
        int rounds = m2 == null || !(cct1 > 0) || !(cct2 > 0) || Math.abs(cct1 - cct2) < 1 ? 1 : 6;
        for (int i = 0; i < rounds; i++) {
            double[][] m = m1;
            if (rounds > 1) {
                // Interpolate in inverse temperature, held at the ends.
                double w = (1 / cct - 1 / cct2) / (1 / cct1 - 1 / cct2);
                w = Math.max(0, Math.min(1, w));
                m = new double[3][3];
                for (int a = 0; a < 3; a++) {
                    for (int c = 0; c < 3; c++) m[a][c] = w * m1[a][c] + (1 - w) * m2[a][c];
                }
            }
            double[][] inv = invert(m);
            if (inv == null) return Double.NaN;
            double x = inv[0][0] * r + inv[0][1] * g + inv[0][2] * b;
            double y = inv[1][0] * r + inv[1][1] * g + inv[1][2] * b;
            double z = inv[2][0] * r + inv[2][1] * g + inv[2][2] * b;
            double next = mcCamy(x, y, z);
            if (Double.isNaN(next)) return Double.NaN;
            cct = next;
        }
        return cct;
    }

    /** McCamy's approximation from CIE XYZ; NaN outside about 1700 K to 25000 K. */
    static double mcCamy(double x, double y, double z) {
        double s = x + y + z;
        if (!(s > 0) || !(y > 0)) return Double.NaN;
        double cx = x / s;
        double cy = y / s;
        double n = (cx - 0.3320) / (0.1858 - cy);
        double t = 449 * n * n * n + 3525 * n * n + 6823.3 * n + 5520.33;
        return t >= 1700 && t <= 25000 ? t : Double.NaN;
    }

    /** Colour temperature of an EXIF / Camera2 reference illuminant code, or NaN. */
    static double illuminantKelvin(int code) {
        switch (code) {
            case 1: return 5500;  // daylight
            case 2: return 4150;  // fluorescent
            case 3: return 2856;  // tungsten
            case 4: return 5500;  // flash
            case 9: return 5500;  // fine weather
            case 10: return 6500; // cloudy
            case 11: return 7500; // shade
            case 12: return 6430; // daylight fluorescent
            case 13: return 5000; // day white fluorescent
            case 14: return 4150; // cool white fluorescent
            case 15: return 3525; // white fluorescent
            case 17: return 2856; // standard A
            case 18: return 4874; // standard B
            case 19: return 6774; // standard C
            case 20: return 5503; // D55
            case 21: return 6504; // D65
            case 22: return 7504; // D75
            case 23: return 5003; // D50
            case 24: return 3200; // ISO studio tungsten
            default: return Double.NaN;
        }
    }

    static double[][] invert(double[][] m) {
        double det = m[0][0] * (m[1][1] * m[2][2] - m[1][2] * m[2][1])
                - m[0][1] * (m[1][0] * m[2][2] - m[1][2] * m[2][0])
                + m[0][2] * (m[1][0] * m[2][1] - m[1][1] * m[2][0]);
        if (Math.abs(det) < 1e-12) return null;
        double[][] o = new double[3][3];
        o[0][0] = (m[1][1] * m[2][2] - m[1][2] * m[2][1]) / det;
        o[0][1] = (m[0][2] * m[2][1] - m[0][1] * m[2][2]) / det;
        o[0][2] = (m[0][1] * m[1][2] - m[0][2] * m[1][1]) / det;
        o[1][0] = (m[1][2] * m[2][0] - m[1][0] * m[2][2]) / det;
        o[1][1] = (m[0][0] * m[2][2] - m[0][2] * m[2][0]) / det;
        o[1][2] = (m[0][2] * m[1][0] - m[0][0] * m[1][2]) / det;
        o[2][0] = (m[1][0] * m[2][1] - m[1][1] * m[2][0]) / det;
        o[2][1] = (m[0][1] * m[2][0] - m[0][0] * m[2][1]) / det;
        o[2][2] = (m[0][0] * m[1][1] - m[0][1] * m[1][0]) / det;
        return o;
    }
}
