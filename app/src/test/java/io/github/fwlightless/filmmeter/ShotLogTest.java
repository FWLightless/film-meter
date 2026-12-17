package io.github.fwlightless.filmmeter;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.util.Collections;

import org.junit.Test;

public class ShotLogTest {
    @Test
    public void csvRowHasEveryColumnAndQuotesCommas() {
        ShotLog.Shot s = new ShotLog.Shot();
        s.roll = 2;
        s.frame = 7;
        s.film = "Reflx Lab 640T AHU";
        s.iso = 500;
        s.source = "推荐";
        s.ev = 10.2;
        s.meteredEv = 11.0;
        s.suggestedEv = 10.2;
        s.aperture = "f/8";
        s.shutter = "1/125";
        s.note = "逆光, 楼";
        s.zones = new double[25];
        for (int i = 0; i < 25; i++) s.zones[i] = i;
        s.zones[3] = Double.NaN;
        String csv = ShotLog.csv(Collections.singletonList(s));
        String[] lines = csv.split("\n");
        assertEquals(2, lines.length);
        assertTrue(lines[1], lines[1].startsWith("2,7,"));
        assertTrue(lines[1], lines[1].contains(",f/8,1/125,\"逆光, 楼\","));
        assertTrue(lines[1], lines[1].endsWith("0.0 1.0 2.0 - 4.0 / 5.0 6.0 7.0 8.0 9.0 / 10.0 11.0 12.0 13.0 14.0"
                + " / 15.0 16.0 17.0 18.0 19.0 / 20.0 21.0 22.0 23.0 24.0"));
        assertEquals("#7 · f/8 1/125 · 推荐 EV 10.2", s.title());
    }
}
