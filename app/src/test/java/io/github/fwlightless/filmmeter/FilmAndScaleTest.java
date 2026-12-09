package io.github.fwlightless.filmmeter;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.HashSet;
import java.util.Set;

public class FilmAndScaleTest {
    private static Film film(String name) {
        for (Film f : Film.catalogue()) if (f.displayName().equals(name)) return f;
        throw new AssertionError("missing " + name);
    }

    @Test
    public void catalogueIsLargeAndIdsAreUnique() {
        assertTrue(Film.catalogue().size() >= 70);
        Set<String> ids = new HashSet<>();
        for (Film f : Film.catalogue()) assertTrue(f.id, ids.add(f.id));
    }

    @Test
    public void slideFilmsArePresent() {
        assertEquals(Film.SLIDE, film("Fujifilm Provia 100F").type);
        assertEquals(Film.SLIDE, film("Fujifilm Velvia 50").type);
        assertEquals(Film.SLIDE, film("Fujifilm Velvia 100").type);
        assertEquals(Film.SLIDE, film("Kodak Ektachrome E100").type);
    }

    @Test
    public void proviaNeedsNoCorrectionUpTo128Seconds() {
        Film.Correction c = film("Fujifilm Provia 100F").correct(60);
        assertEquals(60, c.seconds, 1e-9);
        assertTrue(!c.corrected && !c.unsupported);
        assertTrue(film("Fujifilm Provia 100F").correct(200).unsupported);
        assertTrue(film("Fujifilm Velvia 50").correct(4).unsupported);
    }

    @Test
    public void ilfordPowerLaw() {
        Film hp5 = film("Ilford HP5 Plus 400");
        assertEquals(0.5, hp5.correct(0.5).seconds, 1e-9);
        assertEquals(Math.pow(10, 1.31), hp5.correct(10).seconds, 1e-6);
        assertTrue(hp5.correct(10).corrected);
    }

    @Test
    public void triXTable() {
        Film trix = film("Kodak Tri-X 400");
        assertEquals(2, trix.correct(1).seconds, 1e-9);
        assertEquals(50, trix.correct(10).seconds, 1e-9);
        assertEquals(1200, trix.correct(100).seconds, 1e-6);
        assertTrue(trix.correct(200).unsupported);
    }

    @Test
    public void unknownFilmsFlagOnlyLongExposures() {
        Film f = film("Rollei RPX 100");
        assertTrue(!f.correct(0.5).unsupported);
        assertTrue(f.correct(4).unsupported);
    }

    @Test
    public void scales() {
        ExposureMath.Scale full = ExposureMath.shutterScale(ExposureMath.STEP_FULL).between(1.0 / 1000, 1);
        assertEquals("1/1000", full.names[0]);
        assertEquals("1\"", full.names[full.size() - 1]);
        assertEquals(11, full.size());
        ExposureMath.Scale half = ExposureMath.apertureScale(ExposureMath.STEP_HALF).between(1.4, 16);
        assertEquals("1.4", half.names[0]);
        assertEquals("16", half.names[half.size() - 1]);
        assertEquals(15, half.size());
        ExposureMath.Scale third = ExposureMath.apertureScale(ExposureMath.STEP_THIRD).between(2.8, 4);
        assertEquals(4, third.size());
        assertEquals("1/60", full.names[full.nearest(1.0 / 64)]);
    }

    @Test
    public void tagsAndDurations() {
        assertEquals("+⅓", ExposureMath.stopTag(1.0 / 3));
        assertEquals("−½", ExposureMath.stopTag(-0.5));
        assertEquals("+1⅔", ExposureMath.stopTag(5.0 / 3));
        assertEquals("", ExposureMath.stopTag(0.05));
        assertEquals("2m 17s", ExposureMath.formatDuration(137));
        assertEquals("1/250", ExposureMath.formatDuration(1.0 / 250));
        assertEquals("2.5s", ExposureMath.formatDuration(2.5));
        assertEquals("2h 17m", ExposureMath.formatDuration(8220));
    }

    @Test
    public void equivalentFocal() {
        CameraProfile p = new CameraProfile();
        p.focal = 80;
        p.format = "120_6x6";
        assertEquals(80 * 43.27 / Math.hypot(56, 56), p.equivalentFocal(), 1e-9);
        assertNotNull(p.title());
    }

    @Test
    public void frameFractionMatchesFieldOfView() {
        // A 24 mm equivalent phone and a 24 mm lens on 135, portrait: 24 mm wide over the 25.96 mm phone width.
        double[] f = ExposureMath.frameFraction(24, 36, 24, 24);
        assertEquals(24 / 25.962, f[0], 1e-3);
        assertEquals(36 / 34.616, f[1], 1e-3);
        // A 50 mm lens shows roughly half of that.
        double[] g = ExposureMath.frameFraction(24, 36, 50, 24);
        assertEquals(f[0] * 24 / 50, g[0], 1e-9);
        assertEquals(36, CameraProfile.frameSize("135")[0], 1e-9);
        assertEquals("135_ff", FilmFormat.byId("135").id);
        assertEquals(79.2, FilmFormat.byId("6×6").diagonal(), 0.05);
        assertEquals(65, FilmFormat.byId("135_xpan").longSide, 1e-9);
        assertTrue(FilmFormat.byId("none").isNone());
    }
}
