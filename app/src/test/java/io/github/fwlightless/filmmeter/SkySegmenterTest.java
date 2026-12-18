package io.github.fwlightless.filmmeter;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class SkySegmenterTest {
    @Test
    public void topTwoFifthsOfSkyFillTheTopTwoZoneRows() {
        int w = 96, h = 96;
        float[] p = new float[w * h];
        for (int y = 0; y < h * 2 / 5; y++) {
            for (int x = 0; x < w; x++) p[y * w + x] = 0.9f;
        }
        SkyDetector.Result r = SkySegmenter.toResult(p, w, h);
        for (int c = 0; c < 5; c++) {
            assertEquals(1.0, r.zoneFraction[c], 0.05);
            assertEquals(1.0, r.zoneFraction[5 + c], 0.1);
            assertEquals(0.0, r.zoneFraction[10 + c], 1e-9);
        }
        assertEquals(0.4, r.share, 0.02);
        assertEquals(48, r.cols);
        assertTrue(r.mask[0]);
        assertFalse(r.mask[47 * 48]);
    }

    @Test
    public void fineCellsGetTheirOwnSkyShare() {
        int size = 96;
        float[][] prob = new float[SkySegmenter.GROUPS][size * size];
        // Sky over the top half of the frame.
        for (int y = 0; y < size / 2; y++) for (int x = 0; x < size; x++) prob[SkySegmenter.SKY][y * size + x] = 0.9f;
        SkySegmenter.Map m = new SkySegmenter.Map(null, null, null, prob, size);
        int cols = 15;
        int rows = 20;
        float[] fx = new float[cols * rows];
        float[] fy = new float[cols * rows];
        for (int r = 0; r < rows; r++) {
            for (int c = 0; c < cols; c++) {
                fx[r * cols + c] = (c + 0.5f) / cols;
                fy[r * cols + c] = (r + 0.5f) / rows;
            }
        }
        double[] f = m.cellFractions(SkySegmenter.SKY, fx, fy);
        org.junit.Assert.assertEquals(1, f[0], 1e-9);
        org.junit.Assert.assertEquals(1, f[9 * cols + 3], 1e-9);
        org.junit.Assert.assertEquals(0, f[10 * cols + 3], 1e-9);
        org.junit.Assert.assertEquals(0, f[12 * cols + 3], 1e-9);
    }
}
