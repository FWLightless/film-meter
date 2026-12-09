package io.github.fwlightless.filmmeter;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class ExposureMathTest {
    private static final double EPS = 1e-6;

    @Test
    public void sunny16IsEv15() {
        // f/16, 1/100 at ISO 100 is about EV 14.6; f/16, 1/128 is exactly EV 15.
        assertEquals(15.0, ExposureMath.exposureEv100(16, 1.0 / 128, 100), EPS);
    }

    @Test
    public void userReferenceScene() {
        // The user's reference: ISO 1600, f/1.8, 1/250 is correct, i.e. EV(ISO1600) 9.66, EV100 5.66.
        double ev100 = ExposureMath.exposureEv100(1.8, 1.0 / 250, 1600);
        assertEquals(5.66, ev100, 0.01);
        // Same scene at f/1.4, ISO 1600 should give about 1/400.
        double t = ExposureMath.shutterFor(ev100, 1600, 1.4, 0);
        assertEquals("1/400", ExposureMath.shutterName(t));
        // Phone auto exposure chose 1/100 there: 1.32 stops slower.
        double aeEv100 = ExposureMath.exposureEv100(1.8, 1.0 / 100, 1600);
        assertEquals(1.32, ev100 - aeEv100, 0.01);
    }

    @Test
    public void signalAtReferenceGivesExposureEv() {
        double ev = ExposureMath.sceneEv100(1.8, 0.05, 1600, 0.125, 0.125);
        assertEquals(ExposureMath.exposureEv100(1.8, 0.05, 1600), ev, EPS);
        // Twice the reference signal means the scene is one stop brighter.
        assertEquals(ev + 1, ExposureMath.sceneEv100(1.8, 0.05, 1600, 0.25, 0.125), EPS);
    }

    @Test
    public void compensationGivesMoreExposure() {
        double base = ExposureMath.shutterFor(8, 100, 2.8, 0);
        assertEquals(base * 2, ExposureMath.shutterFor(8, 100, 2.8, 1), 1e-9);
        assertEquals(2.8, ExposureMath.apertureFor(8, 100, base, 0), 1e-9);
    }

    @Test
    public void recalibrationMakesReadingMatch() {
        double ref = 0.125;
        double s = 0.2;
        double current = ExposureMath.sceneEv100(1.8, 0.05, 800, s, ref);
        double truth = current + 1.3;
        double newRef = ExposureMath.recalibratedReference(ref, current, truth);
        assertEquals(truth, ExposureMath.sceneEv100(1.8, 0.05, 800, s, newRef), EPS);
    }

    @Test
    public void ladderKeepsBaseIsoAndChangesTime() {
        // Dim room: 0.15 s at ISO 100.
        ExposureMath.Setting s = ExposureMath.choose(0.15, 100, 6400, 1e-4, 0.5, 1.0 / 120);
        assertEquals(100, s.iso);
        assertEquals(18.0 / 120, s.seconds, 1e-9);
        // Bright room: still ISO 100, shutter snapped to whole flicker half-periods.
        ExposureMath.Setting b = ExposureMath.choose(0.03, 100, 6400, 1e-4, 0.5, 1.0 / 120);
        assertEquals(100, b.iso);
        assertEquals(3.0 / 120, b.seconds, 1e-9);
        // Daylight: shorter than a half period, no snapping.
        ExposureMath.Setting d = ExposureMath.choose(0.001, 100, 6400, 1e-4, 0.5, 1.0 / 120);
        assertEquals(100, d.iso);
        assertEquals(0.001, d.seconds, 1e-9);
    }

    @Test
    public void ladderRaisesGainOnlyPastTheLongestShutter() {
        ExposureMath.Setting s = ExposureMath.choose(2.0, 100, 6400, 1e-4, 0.5, 1.0 / 120);
        assertEquals(0.5, s.seconds, 1e-9);
        assertEquals(400, s.iso);
        ExposureMath.Setting capped = ExposureMath.choose(1000, 100, 6400, 1e-4, 0.5, 1.0 / 120);
        assertEquals(0.5, capped.seconds, 1e-9);
        assertEquals(6400, capped.iso);
    }

    @Test
    public void namesRoundTrip() {
        assertEquals("1/250", ExposureMath.shutterName(1.0 / 250));
        assertEquals("1/15", ExposureMath.shutterName(1.0 / 16));
        assertEquals("1\"", ExposureMath.shutterName(1.0));
        assertEquals("30\"", ExposureMath.shutterName(32));
        assertEquals("2", ExposureMath.apertureName(2.0));
        assertEquals("1.8", ExposureMath.apertureName(1.78));
        assertEquals("5.6", ExposureMath.apertureName(5.66));
        assertEquals("16", ExposureMath.apertureName(16));
        assertEquals("1/8000", ExposureMath.SHUTTER_NAMES[0]);
        assertEquals("1\"", ExposureMath.SHUTTER_NAMES[ExposureMath.SHUTTER_ONE_SECOND]);
        assertEquals(1.0 / 8192, ExposureMath.shutterSeconds(0), 1e-9);
    }

    @Test
    public void fullStopHint() {
        // 1/13 is one third slower than 1/15 at the same aperture, so open the aperture by one third.
        int[] hint = ExposureMath.fullStopHint(ExposureMath.shutterSeconds(ExposureMath.nearestShutterIndex(1.0 / 13)));
        assertNotNull(hint);
        assertEquals("1/15", ExposureMath.SHUTTER_NAMES[hint[0]]);
        assertEquals(1, hint[1]);
        assertTrue(ExposureMath.isFullStopShutter(hint[0]));
    }

    @Test
    public void parseShutter() {
        assertEquals(1.0 / 250, ExposureMath.parseShutter("1/250"), EPS);
        assertEquals(0.5, ExposureMath.parseShutter("0.5"), EPS);
        assertEquals(2.0, ExposureMath.parseShutter("2\""), EPS);
        assertEquals(2.0, ExposureMath.parseShutter("2s"), EPS);
        assertTrue(Double.isNaN(ExposureMath.parseShutter("abc")));
    }

    @Test
    public void uniformSceneIsTheSameInEveryPattern() {
        double[] fine = new double[20 * 15];
        java.util.Arrays.fill(fine, 0.125);
        assertEquals(0.125, ExposureMath.averageSignal(fine), 1e-9);
        assertEquals(0.125, ExposureMath.centerWeightedSignal(fine, 20, 15), 1e-9);
        assertEquals(0.125, ExposureMath.matrixSignal(ExposureMath.regroup(fine, 20, 15, 5, 5)), 1e-9);
    }

    @Test
    public void regroupAveragesBlocks() {
        double[] fine = new double[20 * 15];
        for (int r = 0; r < 15; r++) for (int c = 0; c < 20; c++) fine[r * 20 + c] = c < 4 ? 1.0 : 0.0;
        double[] coarse = ExposureMath.regroup(fine, 20, 15, 5, 5);
        assertEquals(1.0, coarse[0], 1e-9);
        assertEquals(0.0, coarse[1], 1e-9);
        assertEquals(1.0, coarse[20], 1e-9);
    }

    @Test
    public void lampsDoNotRunAwayWithTheReading() {
        double[] z = new double[25];
        java.util.Arrays.fill(z, 0.1);
        z[0] = 1.0;  // lamp, more than 2.5 stops above the median
        z[24] = 0.001; // deep shadow
        assertEquals(0.1, ExposureMath.matrixSignal(z), 0.01);
        double avg = ExposureMath.averageSignal(z);
        assertTrue(avg > 0.08 && avg < 0.11); // a linear mean would read 0.136
    }

    @Test
    public void averageIsNotPulledByASmallWindow() {
        // Room at 0.1; a window 5.7 stops brighter over 4 of 100 zones. Linear mean: about 3x (+1.6 stops).
        double[] z = new double[100];
        java.util.Arrays.fill(z, 0.1);
        for (int i = 0; i < 4; i++) z[i] = 0.1 * 52;
        double stops = ExposureMath.log2(ExposureMath.averageSignal(z) / 0.1);
        assertTrue(stops > 0 && stops < 0.15);
    }

    @Test
    public void halfBrightFrameIsSteady() {
        // Half room, half sunlit window 4 stops brighter: one zone more or less must not swing the reading.
        double[] a = new double[25];
        double[] b = new double[25];
        for (int i = 0; i < 25; i++) {
            a[i] = i < 12 ? 0.1 : 1.6;
            b[i] = i < 13 ? 0.1 : 1.6;
        }
        double avgSwing = Math.abs(ExposureMath.log2(ExposureMath.averageSignal(a) / ExposureMath.averageSignal(b)));
        double matSwing = Math.abs(ExposureMath.log2(ExposureMath.matrixSignal(a) / ExposureMath.matrixSignal(b)));
        assertTrue("average swing " + avgSwing, avgSwing < 0.3);
        // Zone 12 is the centre zone, which the matrix weights most, so a whole zone flipping by 4 stops moves it
        // more; in practice zone means change gradually as the phone moves (see matrixHasNoJumpsAsAZoneBrightens).
        assertTrue("matrix swing " + matSwing, matSwing < 0.6);
    }

    @Test
    public void matrixHasNoJumpsAsAZoneBrightens() {
        // One zone brightening steadily (a lamp coming into a zone as the phone moves) must move the reading
        // smoothly: no step of more than a few hundredths of a stop between neighbouring brightnesses.
        double[] z = new double[25];
        for (int i = 0; i < 25; i++) z[i] = 0.1 * Math.pow(2, (i % 5 - 2) * 0.5);
        double last = Double.NaN;
        for (double stops = 0; stops <= 7; stops += 0.05) {
            z[12] = 0.1 * Math.pow(2, stops);
            z[13] = 0.1 * Math.pow(2, stops * 0.8);
            z[14] = 0.1 * Math.pow(2, stops * 0.6);
            double ev = ExposureMath.log2(ExposureMath.matrixSignal(z));
            if (!Double.isNaN(last)) assertTrue("step at " + stops + ": " + (ev - last), Math.abs(ev - last) < 0.04);
            last = ev;
        }
    }

    @Test
    public void matrixHoldsExposureDownForBrightWindows() {
        // Bedroom against a Sony ZV-E10 II in multi-segment: windows about five stops over the wall across a
        // fifth of the frame. Sony read 0.9 stop more light than a matrix that dropped the windows.
        double[] z = new double[25];
        for (int i = 0; i < 25; i++) z[i] = i % 5 == 1 ? 1.6 : 0.05;
        double stops = ExposureMath.log2(ExposureMath.matrixSignal(z) / 0.05);
        assertTrue("matrix sits " + stops + " stops above the room", stops > 0.8 && stops < 2.3);
    }

    /** Zones in EV100, row-major, as the app's zone diagnostics showed them. */
    private static double matrixEv(double... ev) {
        double[] z = new double[ev.length];
        for (int i = 0; i < ev.length; i++) z[i] = Math.pow(2, ev[i]);
        return ExposureMath.log2(ExposureMath.matrixSignal(z));
    }

    @Test
    public void matrixMatchesSonyInHighContrastScenes() {
        // Bathroom lights: Sony ZV-E10 II multi-segment 1/500 f/2.8 ISO 200 = EV100 10.9.
        double lamp = matrixEv(7.4, 7.5, 8.1, 8.2, 9.0, 7.3, 8.1, 9.0, 13.5, 10.8, 7.6, 13.3, 10.8, 14.3, 11.8,
                9.3, 11.5, 10.5, 11.1, 10.8, 9.5, 8.3, 6.9, 6.4, 6.7);
        assertEquals(10.94, lamp, 0.35);
        // Dining room seen from a dark living room: 1/10 = EV100 5.3.
        double dining = matrixEv(1.5, 0.7, 2.2, 3.8, 3.5, 1.3, 0.8, 4.3, 7.5, 7.1, 1.4, 0.8, 3.8, 7.4, 6.4,
                1.7, 2.0, 4.4, 7.1, 7.3, 0.8, 1.9, 3.0, 6.6, 6.0);
        assertEquals(5.29, dining, 0.35);
        // Front door with bright glass panels: 1/100 = EV100 8.6.
        double door = matrixEv(4.3, 8.6, 8.2, 9.7, 8.0, 4.4, 9.1, 8.3, 10.3, 8.8, 4.4, 8.4, 8.0, 8.8, 8.0,
                4.4, 8.3, 7.8, 8.6, 7.7, 4.4, 4.9, 4.5, 4.7, 4.5);
        assertEquals(8.61, door, 0.5);
        // Bedroom facing two windows with open shutters: 1/500 = EV100 10.9.
        double bedroom = matrixEv(10.5, 11.8, 11.8, 12.6, 10.9, 10.6, 12.6, 11.8, 13.5, 11.8, 8.4, 10.0, 10.2, 10.4,
                9.6, 8.4, 9.7, 8.9, 9.1, 9.4, 7.2, 8.5, 8.2, 7.8, 7.9);
        assertEquals(10.94, bedroom, 0.3);
        // Street with a row of sky along the top: 1/400 = EV100 10.6.
        double street = matrixEv(13.8, 13.8, 13.9, 14.1, 14.2, 10.5, 10.2, 10.2, 10.4, 12.1, 10.4, 10.0, 9.9, 10.3,
                9.7, 9.4, 9.4, 9.8, 9.2, 9.2, 9.9, 9.8, 9.8, 9.7, 9.8);
        assertEquals(10.61, street, 0.3);
    }

    @Test
    public void matrixOfAnEvenFrameIsThatValue() {
        double[] z = new double[25];
        java.util.Arrays.fill(z, 0.1);
        assertEquals(0.1, ExposureMath.matrixSignal(z), 1e-9);
    }

    @Test
    public void matrixDoesNotLetAWindowLeadTheReading() {
        // A third of the frame is a window three stops brighter than the room.
        double[] z = new double[25];
        for (int i = 0; i < 25; i++) z[i] = i < 8 ? 0.8 : 0.1;
        double stops = ExposureMath.log2(ExposureMath.matrixSignal(z) / 0.1);
        assertTrue("matrix sits " + stops + " stops above the room", stops > 0.5 && stops < 1.4);
    }

    @Test
    public void centerWeightingFavoursTheMiddle() {
        double[] centre = new double[20 * 15];
        double[] edge = new double[20 * 15];
        java.util.Arrays.fill(centre, 0.1);
        java.util.Arrays.fill(edge, 0.1);
        for (int r = 6; r <= 8; r++) for (int c = 9; c <= 11; c++) centre[r * 20 + c] = 0.4;
        for (int r = 0; r <= 2; r++) for (int c = 0; c <= 2; c++) edge[r * 20 + c] = 0.4;
        assertTrue(ExposureMath.centerWeightedSignal(centre, 20, 15)
                > ExposureMath.centerWeightedSignal(edge, 20, 15) * 1.1);
    }

    @Test
    public void percentileFromHistogram() {
        long[] h = new long[100];
        for (int i = 0; i < 100; i++) h[i] = 1;
        assertEquals(0.945, ExposureMath.percentile(h, 0.95, 1.0), 1e-9);
        long[] dark = new long[100];
        dark[10] = 96;
        dark[90] = 4;
        assertEquals(0.105, ExposureMath.percentile(dark, 0.95, 1.0), 1e-9);
    }

    @Test
    public void autoZonePicksDarkMidBright() {
        double[] z = new double[81];
        for (int i = 0; i < 81; i++) z[i] = 0.1;
        z[5] = 0.001;
        z[70] = 0.8;
        z[40] = Double.NaN;
        int[] picks = ExposureMath.autoZonePicks(z);
        assertNotNull(picks);
        assertEquals(5, picks[0]);
        assertEquals(70, picks[2]);
        assertEquals(0.1, z[picks[1]], 1e-12);
    }

    @Test
    public void brightnessRangeInStops() {
        assertEquals(4.5, ExposureMath.brightnessRange(new double[]{6.0, 10.5, 8.0}), 1e-12);
    }
}
