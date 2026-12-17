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
}
