package io.github.fwlightless.filmmeter;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.Collections;

import org.junit.Test;

public class FilmColourTest {
    /** XYZ to linear sRGB: a stand-in camera whose white under D65 is (1, 1, 1). */
    private static final double[][] SRGB = {
            {3.2406, -1.5372, -0.4986},
            {-0.9689, 1.8758, 0.0415},
            {0.0557, -0.2040, 1.0570}};

    private static double[] camera(double x, double y) {
        double[] xyz = {x / y, 1, (1 - x - y) / y};
        double[] c = new double[3];
        for (int r = 0; r < 3; r++) c[r] = SRGB[r][0] * xyz[0] + SRGB[r][1] * xyz[1] + SRGB[r][2] * xyz[2];
        return c;
    }

    @Test
    public void colourTemperatureOfDaylightAndTungsten() {
        ColourTemperature ct = new ColourTemperature(SRGB, 6504, SRGB, 2856);
        double[] d65 = camera(0.3127, 0.3290);
        assertEquals(6500, ct.kelvin(d65[0], d65[1], d65[2]), 100);
        double[] a = camera(0.4476, 0.4074);
        assertEquals(2856, ct.kelvin(a[0], a[1], a[2]), 60);
        // Scale does not matter.
        assertEquals(ct.kelvin(a[0], a[1], a[2]), ct.kelvin(a[0] * 7, a[1] * 7, a[2] * 7), 1e-6);
        assertTrue(Double.isNaN(ct.kelvin(0, 1, 1)));
    }

    @Test
    public void brightScenesAreLitByTheSky() {
        assertEquals(5000, ExposureAdvisor.brightnessPrior(3800, 14.5), 1e-9);
        assertEquals(4750, ExposureAdvisor.brightnessPrior(3800, 13), 1e-9);
        assertEquals(6200, ExposureAdvisor.brightnessPrior(6200, 15), 1e-9);
        assertEquals(3800, ExposureAdvisor.brightnessPrior(3800, 6), 1e-9);
        assertTrue(Double.isNaN(ExposureAdvisor.brightnessPrior(Double.NaN, 15)));
    }

    @Test
    public void tungstenStocksAreRecognised() {
        assertTrue(Film.byId(id("Reflx Lab", "640T AHU"), null).tungsten());
        assertTrue(Film.byId(id("Reflx Lab", "800 Tungsten"), null).tungsten());
        assertTrue(Film.byId(id("CineStill", "800T"), null).tungsten());
        assertTrue(Film.byId(id("Kodak", "Vision3 200T"), null).tungsten());
        assertFalse(Film.byId(id("Reflx Lab", "320D AHU"), null).tungsten());
        assertFalse(Film.byId(id("Kodak", "Portra 400"), null).tungsten());
        assertFalse(Film.byId(id("Ilford", "Delta 3200"), null).tungsten());
    }

    @Test
    public void filmPreferenceCountsTheChosenIso() {
        Film t640 = Film.byId(id("Reflx Lab", "640T AHU"), null);
        assertEquals(2.0 / 3, t640.overStopsAt(640), 1e-9);
        assertEquals(1.0 / 3, t640.overStopsAt(500), 0.02);
        assertEquals(0, t640.overStopsAt(400), 0.02);
        assertEquals(0, t640.overStopsAt(1600), 1e-9);
        Film gold = Film.byId(id("Kodak", "Gold 200"), null);
        assertEquals(2.0 / 3, gold.overStopsAt(200), 1e-9);
        assertEquals(0, Film.byId(id("Fujifilm", "Velvia 50"), null).overStopsAt(50), 1e-9);
        assertEquals(0, Film.byId(id("Kodak", "Tri-X 400"), null).overStopsAt(400), 1e-9);
    }

    private static double[] even(double ev) {
        double[] z = new double[25];
        java.util.Arrays.fill(z, ev);
        return z;
    }

    private static ExposureAdvisor.Advice advise(double[] z, ExposureAdvisor.FilmKind kind, double filmOver,
                                                 boolean tungsten, double kelvin) {
        return ExposureAdvisor.advise(z, null, new ArrayList<>(), Collections.emptyList(), kind,
                ExposureAdvisor.Intent.AUTO, filmOver, tungsten, kelvin);
    }

    @Test
    public void tungstenFilmInDaylightGetsTwoThirds() {
        ExposureAdvisor.Advice a = advise(even(13), ExposureAdvisor.FilmKind.NEGATIVE, 0, true, 5600);
        assertEquals(13 - 2.0 / 3, a.ev, 1e-9);
        assertEquals("光偏冷+⅔", a.extras());
        // The placement on the film is unchanged.
        assertEquals(0, a.highlightStops, 1e-9);
        // Sunrise light is already warm: little or nothing.
        assertTrue(advise(even(10), ExposureAdvisor.FilmKind.NEGATIVE, 0, true, 4000).colourComp < 0.01);
        // Under its own light: nothing.
        assertEquals(0, advise(even(7), ExposureAdvisor.FilmKind.NEGATIVE, 0, true, 3000).colourComp, 1e-9);
        // Unknown colour: nothing.
        assertEquals(0, advise(even(13), ExposureAdvisor.FilmKind.NEGATIVE, 0, true, Double.NaN).colourComp, 1e-9);
    }

    @Test
    public void daylightFilmUnderLampsGetsTwoThirds() {
        ExposureAdvisor.Advice a = advise(even(7), ExposureAdvisor.FilmKind.NEGATIVE, 0, false, 2900);
        assertEquals(2.0 / 3, a.colourComp, 1e-9);
        assertEquals("光偏暖+⅔", a.extras());
        assertEquals(0, advise(even(13), ExposureAdvisor.FilmKind.NEGATIVE, 0, false, 5600).colourComp, 1e-9);
    }

    @Test
    public void slideAndBlackAndWhiteGetNoColourCompensation() {
        assertEquals(0, advise(even(13), ExposureAdvisor.FilmKind.SLIDE, 0, true, 5600).colourComp, 1e-9);
        assertEquals(0, advise(even(7), ExposureAdvisor.FilmKind.BW, 0, false, 2900).colourComp, 1e-9);
        // Slide film never gets the film preference either.
        assertEquals(13, advise(even(13), ExposureAdvisor.FilmKind.SLIDE, 2.0 / 3, false, 5600).ev, 1e-9);
    }

    @Test
    public void filmPreferenceStopsAtTheHighlights() {
        ExposureAdvisor.Advice a = advise(even(12), ExposureAdvisor.FilmKind.NEGATIVE, 2.0 / 3, false, 5600);
        assertEquals(12 - 2.0 / 3, a.ev, 1e-9);
        assertEquals(2.0 / 3, a.highlightStops, 1e-9);
        assertEquals("胶卷+⅔", a.extras());
        // A scene with highlights far above the suggestion has room for only a little more.
        double[] z = even(8);
        z[0] = 13.0;
        z[1] = 13.0;
        z[2] = 13.0;
        z[3] = 13.0;
        ExposureAdvisor.Advice b = advise(z, ExposureAdvisor.FilmKind.NEGATIVE, 2.0 / 3, false, Double.NaN);
        assertTrue("highlights " + b.highlightStops, b.highlightStops <= ExposureAdvisor.headroom(
                ExposureAdvisor.FilmKind.NEGATIVE) + 1e-9);
        assertTrue(b.filmComp < 2.0 / 3);
    }

    @Test
    public void bothTogether() {
        ExposureAdvisor.Advice a = advise(even(13), ExposureAdvisor.FilmKind.NEGATIVE, 1.0 / 3, true, 5800);
        assertEquals(13 - 1, a.ev, 1e-9);
        assertEquals("胶卷+⅓ 光偏冷+⅔", a.extras());
        assertEquals("普通场景 · 建议+1", a.summaryLines()[0]);
    }

    private static String id(String brand, String name) {
        return (brand + "_" + name).toLowerCase(java.util.Locale.US).replaceAll("[^a-z0-9]+", "_");
    }
}
