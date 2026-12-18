package io.github.fwlightless.filmmeter;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import org.junit.Test;

public class SceneTest {
    /** Sunset over a field, zone readings from the app (2026-12-10). */
    private static final double[] SUNSET = {16.0, 16.4, 17.7, 17.3, 16.5, 15.1, 16.1, 17.1, 16.1, 15.5,
            11.3, 12.1, 13.0, 12.7, 12.0, 11.1, 11.8, 12.4, 12.0, 11.5, 10.7, 11.3, 11.6, 11.2, 10.7};

    private static double[] skyTopRows(int rows) {
        double[] s = new double[25];
        for (int i = 0; i < rows * 5; i++) s[i] = 1;
        return s;
    }

    @Test
    public void sunsetOnNegativeKeepsTheField() {
        ExposureAdvisor.Advice a = ExposureAdvisor.advise(SUNSET, skyTopRows(2), new ArrayList<>(),
                Collections.emptyList(), ExposureAdvisor.FilmKind.NEGATIVE, ExposureAdvisor.Intent.AUTO);
        // The matrix reads about 14.5; for negative film the field must not sink more than 2 stops.
        assertTrue("suggested " + a.ev, a.ev < a.matrixEv - 1);
        assertTrue("shadows " + a.shadowStops, a.shadowStops >= -2.05);
        assertTrue(a.scene, a.scene.contains("逆光"));
    }

    @Test
    public void sunsetOnSlideProtectsTheSky() {
        ExposureAdvisor.Advice a = ExposureAdvisor.advise(SUNSET, skyTopRows(2), new ArrayList<>(),
                Collections.emptyList(), ExposureAdvisor.FilmKind.SLIDE, ExposureAdvisor.Intent.AUTO);
        assertTrue("highlights " + a.highlightStops, a.highlightStops <= 2.35);
    }

    @Test
    public void nightSkylineKeepsTheSkyBlack() {
        // Toronto skyline at night, zone readings from the app (2026-12-17): the dark zones are night sky.
        double[] z = {-3.3, -3.3, -3.2, -3.4, -3.5, -2.6, -2.3, -1.8, -2.8, -3.0, -0.6, -0.3, -0.6, -0.6, -1.0,
                -1.1, -0.9, 1.4, 0.3, -0.2, -2.8, -0.5, -0.1, -0.1, 0.2};
        for (ExposureAdvisor.FilmKind k : ExposureAdvisor.FilmKind.values()) {
            ExposureAdvisor.Advice a = ExposureAdvisor.advise(z, null, new ArrayList<>(), Collections.emptyList(),
                    k, ExposureAdvisor.Intent.AUTO);
            assertEquals(k + " night follows the matrix", a.matrixEv, a.ev, 1e-9);
            assertEquals("夜景", a.scene);
        }
    }

    @Test
    public void evenSceneIsLeftAlone() {
        double[] z = new double[25];
        java.util.Arrays.fill(z, 10);
        ExposureAdvisor.Advice a = ExposureAdvisor.advise(z, null, new ArrayList<>(), Collections.emptyList(),
                ExposureAdvisor.FilmKind.SLIDE, ExposureAdvisor.Intent.AUTO);
        assertEquals(10, a.ev, 0.01);
        assertTrue(a.summaryLines()[0].endsWith("按矩阵"));
    }

    @Test
    public void snowGetsMoreExposure() {
        double[] z = new double[25];
        java.util.Arrays.fill(z, 14);
        ExposureAdvisor.Advice a = ExposureAdvisor.advise(z, null, new ArrayList<>(),
                Collections.singletonList("snow"), ExposureAdvisor.FilmKind.NEGATIVE, ExposureAdvisor.Intent.AUTO);
        assertEquals(14 - 1.3, a.ev, 0.01);
    }

    @Test
    public void overcastSkylinesThatLookAlikeGetAlikeSuggestions() {
        // Two overcast skylines from the same balcony, zone readings from the app (2026-12-17). The sky is a
        // stop and a half above the ground in both; they used to fall either side of the threshold.
        double[] a = {14.0, 14.0, 14.0, 13.9, 13.1, 13.7, 13.7, 13.7, 13.6, 13.7, 12.6, 12.8, 12.8, 12.7, 12.8,
                11.6, 11.6, 11.8, 11.6, 12.0, 11.6, 11.4, 11.3, 11.5, 11.7};
        double[] b = {14.3, 14.3, 14.2, 14.1, 14.1, 13.9, 13.9, 13.8, 13.8, 13.8, 12.7, 12.9, 12.8, 12.8, 12.7,
                12.0, 11.6, 11.5, 11.7, 11.8, 12.1, 12.0, 11.8, 11.8, 11.5};
        for (ExposureAdvisor.FilmKind k : ExposureAdvisor.FilmKind.values()) {
            ExposureAdvisor.Advice x = ExposureAdvisor.advise(a, skyTopRows(2), new ArrayList<>(),
                    Collections.emptyList(), k, ExposureAdvisor.Intent.AUTO);
            ExposureAdvisor.Advice y = ExposureAdvisor.advise(b, skyTopRows(2), new ArrayList<>(),
                    Collections.emptyList(), k, ExposureAdvisor.Intent.AUTO);
            double dx = x.matrixEv - x.ev;
            double dy = y.matrixEv - y.ev;
            assertEquals(k + " " + dx + " vs " + dy, dx, dy, 0.25);
        }
    }

    @Test
    public void passersByAreNotTheSubject() {
        // A pedestrian and a scooter in a street scene (2026-12-17): part of the scene, not the subject.
        List<ExposureAdvisor.Subject> s = new ArrayList<>();
        s.add(new ExposureAdvisor.Subject(new double[]{0.07, 0.57, 0.25, 0.83}, "行人", 0.8, false));
        s.add(new ExposureAdvisor.Subject(new double[]{0.45, 0.58, 0.62, 0.78}, "摩托车", 0.8, false));
        assertNull(ExposureAdvisor.pickSubject(s));
        // A car filling the lower left of the frame is.
        s.add(new ExposureAdvisor.Subject(new double[]{0.0, 0.55, 0.52, 1.0}, "汽车", 0.8, false));
        assertEquals("汽车", ExposureAdvisor.pickSubject(s).label);
    }

    @Test
    public void smallFaceIsMeteredFromTheFineCells() {
        // A 15 x 20 grid: dark wall at EV 4, a face of EV 6 in one cell, a bright laptop of EV 8 beside it.
        int cols = 15, rows = 20;
        double[] ev = new double[cols * rows];
        float[] fx = new float[ev.length];
        float[] fy = new float[ev.length];
        for (int r = 0; r < rows; r++) {
            for (int c = 0; c < cols; c++) {
                int i = r * cols + c;
                fx[i] = (c + 0.5f) / cols;
                fy[i] = (r + 0.5f) / rows;
                ev[i] = 4;
            }
        }
        ev[9 * cols + 8] = 6;   // face
        ev[10 * cols + 8] = 8;  // laptop just below
        ev[10 * cols + 9] = 8;
        double[] face = {8.1 / cols, 9.1 / rows, 8.9 / cols, 9.9 / rows};
        assertEquals(6, ExposureAdvisor.fineMean(ev, fx, fy, face), 1e-9);
        assertTrue(Double.isNaN(ExposureAdvisor.fineMean(null, fx, fy, face)));
    }

    @Test
    public void facesFoundTwiceAreKeptOnce() {
        List<ExposureAdvisor.Subject> found = new ArrayList<>();
        SceneAnalyzer.mergeFace(found, new ExposureAdvisor.Subject(new double[]{0.70, 0.40, 0.80, 0.47}, "人脸", 0.7, true));
        SceneAnalyzer.mergeFace(found, new ExposureAdvisor.Subject(new double[]{0.71, 0.41, 0.80, 0.48}, "人脸", 0.9, true));
        SceneAnalyzer.mergeFace(found, new ExposureAdvisor.Subject(new double[]{0.10, 0.40, 0.20, 0.47}, "人脸", 0.8, true));
        assertEquals(2, found.size());
        assertEquals(0.9, found.get(0).score, 1e-9);
        // A face of a person sitting a few metres away at 50 mm (about 0.7% of the frame) is the subject.
        assertEquals("人脸", ExposureAdvisor.pickSubject(found).label);
    }

    @Test
    public void lampsInADimRoomAreLeftOut() {
        // A room at EV 5 with a lamp shade (zones at EV 8, three stops up) across two central zones.
        double[] z = new double[25];
        java.util.Arrays.fill(z, 5);
        z[12] = 8;
        z[13] = 8;
        double[] lights = new double[25];
        lights[12] = 0.6;
        lights[13] = 0.4;
        ExposureAdvisor.Advice with = ExposureAdvisor.advise(z, null, new ArrayList<>(), Collections.emptyList(),
                ExposureAdvisor.FilmKind.NEGATIVE, ExposureAdvisor.Intent.AUTO, 0, false, Double.NaN, lights);
        ExposureAdvisor.Advice without = ExposureAdvisor.advise(z, null, new ArrayList<>(), Collections.emptyList(),
                ExposureAdvisor.FilmKind.NEGATIVE, ExposureAdvisor.Intent.AUTO, 0, false, Double.NaN, null);
        assertTrue(with.lightsLeftOut);
        assertEquals(5, with.ev, 0.05);
        assertTrue("lamps pull the plain reading up: " + without.ev, without.ev > with.ev + 0.2);
        assertTrue(with.summaryLines()[0], with.summaryLines()[0].contains("避开灯"));
        // In daylight lamps are not left out.
        double[] bright = new double[25];
        java.util.Arrays.fill(bright, 12);
        assertFalse(ExposureAdvisor.advise(bright, null, new ArrayList<>(), Collections.emptyList(),
                ExposureAdvisor.FilmKind.NEGATIVE, ExposureAdvisor.Intent.AUTO, 0, false, Double.NaN, lights)
                .lightsLeftOut);
    }

    @Test
    public void compensationIsShownAgainstTheModesOwnReading() {
        double[] z = new double[25];
        java.util.Arrays.fill(z, 10);
        ExposureAdvisor.Advice a = ExposureAdvisor.advise(z, null, new ArrayList<>(), Collections.emptyList(),
                ExposureAdvisor.FilmKind.NEGATIVE, ExposureAdvisor.Intent.AUTO);
        // Centre-weighted read a third brighter than the zones' matrix value: the suggestion is a third more.
        a.meteredEv = 10 + 1.0 / 3;
        assertTrue(a.summaryLines()[0], a.summaryLines()[0].endsWith("建议+⅓"));
    }

    @Test
    public void skylineGroundComesFromCellsThatAreGround() {
        // An overcast skyline: the middle row is mostly buildings with sky above them and reads like the sky.
        double[] z = {12.6, 12.8, 12.8, 12.9, 13.0,
                13.5, 13.6, 13.8, 14.3, 14.5,
                13.1, 12.9, 13.4, 13.8, 13.1,
                10.6, 10.1, 10.6, 10.7, 10.4,
                10.3, 10.1, 9.2, 9.7, 10.1};
        double[] skyFrac = new double[25];
        for (int i = 0; i < 10; i++) skyFrac[i] = 1;
        for (int i = 10; i < 15; i++) skyFrac[i] = 0.4;
        // 15 x 20 fine cells: sky down to row 9, a mixed band, then buildings.
        int cols = 15;
        int rows = 20;
        double[] fine = new double[cols * rows];
        double[] fineSky = new double[cols * rows];
        for (int r = 0; r < rows; r++) {
            for (int c = 0; c < cols; c++) {
                int i = r * cols + c;
                if (r < 10) {
                    fine[i] = 13.4;
                    fineSky[i] = 1;
                } else if (r < 12) {
                    fine[i] = 12.5;
                    fineSky[i] = 0.5;
                } else {
                    fine[i] = 10.3;
                    fineSky[i] = 0;
                }
            }
        }
        ExposureAdvisor.Advice coarse = ExposureAdvisor.advise(z, skyFrac, new ArrayList<>(), Collections.emptyList(),
                ExposureAdvisor.FilmKind.NEGATIVE, ExposureAdvisor.Intent.AUTO, 0, false, Double.NaN, null);
        ExposureAdvisor.Advice fineA = ExposureAdvisor.advise(z, skyFrac, new ArrayList<>(), Collections.emptyList(),
                ExposureAdvisor.FilmKind.NEGATIVE, ExposureAdvisor.Intent.AUTO, 0, false, Double.NaN, null,
                fine, fineSky);
        assertTrue("zones mix sky into the ground: " + coarse.ev, coarse.ev > 11);
        assertEquals(10.3, fineA.ev, 0.05);
        assertEquals("强逆光", fineA.scene);
        // Too few plain cells: stays with the zones.
        double[] few = new double[fine.length];
        java.util.Arrays.fill(few, 0.5);
        assertEquals(coarse.ev, ExposureAdvisor.advise(z, skyFrac, new ArrayList<>(), Collections.emptyList(),
                ExposureAdvisor.FilmKind.NEGATIVE, ExposureAdvisor.Intent.AUTO, 0, false, Double.NaN, null,
                fine, few).ev, 1e-9);
    }

    @Test
    public void brightWaterGetsAThird() {
        double[] z = new double[25];
        java.util.Arrays.fill(z, 13);
        ExposureAdvisor.Advice a = ExposureAdvisor.advise(z, null, new ArrayList<>(),
                Collections.singletonList("water"), ExposureAdvisor.FilmKind.NEGATIVE, ExposureAdvisor.Intent.AUTO);
        assertEquals("水面", a.scene);
        assertEquals(13 - 1.0 / 3, a.ev, 1e-9);
    }

    @Test
    public void streetFurnitureIsNeverTheSubject() {
        List<ExposureAdvisor.Subject> s = new ArrayList<>();
        s.add(new ExposureAdvisor.Subject(new double[]{0.4, 0.3, 0.6, 0.9}, "停车计费器", 0.9, false, false));
        assertNull(ExposureAdvisor.pickSubject(s));
        assertFalse(SceneAnalyzer.canBeSubject("parking meter"));
        assertTrue(SceneAnalyzer.canBeSubject("person"));
        assertFalse(SceneAnalyzer.canBeSubject("bed"));
        assertFalse(SceneAnalyzer.canBeSubject("chair"));
        assertEquals("停车计费器", SceneAnalyzer.chinese("parking meter"));
    }

    @Test
    public void cityWithAStripOfLakeIsNotABeach() {
        // Toronto from above with Lake Ontario along one side, zone readings from the app (2026-12-17).
        double[] z = {12.1, 12.3, 11.9, 13.0, 14.0, 12.0, 12.0, 12.2, 12.6, 14.0, 11.2, 11.9, 12.4, 12.7, 13.9,
                11.6, 11.8, 12.3, 12.7, 13.9, 11.2, 12.0, 12.2, 12.7, 13.8};
        ExposureAdvisor.Advice a = ExposureAdvisor.advise(z, null, new ArrayList<>(),
                Collections.singletonList("beach"), ExposureAdvisor.FilmKind.NEGATIVE, ExposureAdvisor.Intent.AUTO);
        assertFalse(a.scene, a.scene.contains("海边"));
        assertEquals(a.matrixEv, a.ev, 1e-9);
    }

    @Test
    public void faceIsPlacedAboveMidGrey() {
        double[] z = new double[25];
        java.util.Arrays.fill(z, 12);
        z[12] = 9; // a face in shade in the middle
        List<ExposureAdvisor.Subject> s = new ArrayList<>();
        s.add(new ExposureAdvisor.Subject(new double[]{0.42, 0.42, 0.58, 0.58}, "face", 0.9, true));
        ExposureAdvisor.Advice a = ExposureAdvisor.advise(z, null, s, Collections.emptyList(),
                ExposureAdvisor.FilmKind.NEGATIVE, ExposureAdvisor.Intent.AUTO);
        assertEquals(9 - 2.0 / 3, a.ev, 0.15);
    }

    @Test
    public void tinySubjectsAreIgnored() {
        List<ExposureAdvisor.Subject> s = new ArrayList<>();
        s.add(new ExposureAdvisor.Subject(new double[]{0.5, 0.5, 0.55, 0.55}, "car", 0.9, false));
        assertNull(ExposureAdvisor.pickSubject(s));
    }

    @Test
    public void thirdsText() {
        assertEquals("+1⅔", ExposureAdvisor.thirds(5.0 / 3));
        assertEquals("−⅓", ExposureAdvisor.thirds(-1.0 / 3));
        assertEquals("+2", ExposureAdvisor.thirds(2));
    }

    // ---- Sky detection on synthetic pictures

    private static int[] picture(int w, int h, boolean skyAbove) {
        int[] p = new int[w * h];
        java.util.Random rnd = new java.util.Random(1);
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                if (skyAbove && y < h * 2 / 5) {
                    int b = 230 - y / 4;
                    p[y * w + x] = 0xFF000000 | (150 << 16) | (190 << 8) | b; // smooth blue
                } else {
                    int v = 60 + rnd.nextInt(70); // textured ground
                    p[y * w + x] = 0xFF000000 | (v << 16) | ((v - 10) << 8) | (v - 30);
                }
            }
        }
        return p;
    }

    @Test
    public void findsSkyAboveTexturedGround() {
        int w = 120;
        int h = 80;
        double[] ev = new double[25];
        for (int i = 0; i < 25; i++) ev[i] = i < 10 ? 14 : 11;
        SkyDetector.Result r = SkyDetector.detect(picture(w, h, true), w, h, ev);
        assertTrue("top zone " + r.zoneFraction[2], r.zoneFraction[2] > 0.8);
        assertTrue("bottom zone " + r.zoneFraction[22], r.zoneFraction[22] < 0.05);
        assertTrue("share " + r.share, r.share > 0.3 && r.share < 0.5);
    }

    @Test
    public void smoothWallIsNotSkyWhenTheReadingDisagrees() {
        int w = 120;
        int h = 80;
        int[] p = picture(w, h, true);
        double[] ev = new double[25];
        java.util.Arrays.fill(ev, 9); // as bright as the rest: a wall, not the sky
        SkyDetector.Result r = SkyDetector.detect(p, w, h, ev);
        assertEquals(0, r.share, 1e-9);
    }

    @Test
    public void noSkyInTexturedPicture() {
        int w = 120;
        int h = 80;
        SkyDetector.Result r = SkyDetector.detect(picture(w, h, false), w, h, null);
        assertTrue("share " + r.share, r.share < 0.05);
    }
}
