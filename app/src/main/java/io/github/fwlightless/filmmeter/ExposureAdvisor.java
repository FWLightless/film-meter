package io.github.fwlightless.filmmeter;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Turns the 5x5 zone readings plus what scene recognition found (sky, subjects, scene tags) into a suggested
 * exposure for the film in use. The exposure always comes from the measured zones; recognition only decides
 * which zones matter and what must be kept.
 */
final class ExposureAdvisor {
    private ExposureAdvisor() {
    }

    enum Intent { AUTO, HIGHLIGHTS, SHADOWS }

    enum FilmKind { SLIDE, NEGATIVE, BW }

    static final class Subject {
        /** Left, top, right, bottom in 0..1 of the frame. */
        final double[] box;
        final String label;
        final double score;
        final boolean face;
        /** Whether it may be the subject the exposure is for (street furniture is shown but never chosen). */
        final boolean eligible;
        /** EV100 of the subject itself from the fine metering cells, or NaN to use the zones it covers. */
        double ev = Double.NaN;

        Subject(double[] box, String label, double score, boolean face) {
            this(box, label, score, face, true);
        }

        Subject(double[] box, String label, double score, boolean face, boolean eligible) {
            this.box = box;
            this.label = label;
            this.score = score;
            this.face = face;
            this.eligible = eligible;
        }

        double area() {
            return Math.max(0, box[2] - box[0]) * Math.max(0, box[3] - box[1]);
        }
    }

    static final class Advice {
        /** Suggested EV100 (fine offset not applied). */
        double ev;
        /** The plain matrix EV100 of the same zones. */
        double matrixEv;
        String scene;
        String basis;
        /** Brightest zones and darkest (non-sky) zones relative to the suggestion, in stops. */
        double highlightStops;
        double shadowStops;
        boolean clipsHighlights;
        boolean blocksShadows;
        Subject subject;
        /** Extra exposure (stops, included in ev) for how the film likes to be exposed. */
        double filmComp;
        /** Extra exposure (stops, included in ev) for light of the wrong colour for the film. */
        double colourComp;
        /** True when the light is bluer than the film is balanced for (tungsten film in daylight). */
        boolean colourTooBlue;
        /** Lamps in the frame were left out of the metering. */
        boolean lightsLeftOut;
        /** Colour temperature of the light the suggestion assumed, or NaN. */
        double kelvin = Double.NaN;
        /**
         * The reading the suggestion is compared with on screen (the metering mode's own reading), or NaN to
         * compare with the matrix value of the zones.
         */
        double meteredEv = Double.NaN;

        /**
         * Two short lines for the screen (about eleven characters each fit): the scene and suggestion, then
         * where the brightest and darkest zones land, with "!" when they fall outside what the film holds.
         */
        String[] summaryLines() {
            double d = (Double.isNaN(meteredEv) ? matrixEv : meteredEv) - ev; // more exposure = positive
            String first = scene + (lightsLeftOut ? " · 避开灯" : "")
                    + (Math.abs(d) >= 1.0 / 6 ? " · 建议" + thirds(d) : " · 按矩阵");
            String second = String.format(Locale.US, "高光%+.1f%s 暗部%+.1f%s", highlightStops,
                    clipsHighlights ? "!" : "", shadowStops, blocksShadows ? "!" : "").replace('-', '−');
            return new String[]{first, second};
        }

        /** The film and light-colour parts of the suggestion, e.g. "胶卷+⅓ 光偏冷+⅔", or "" when none. */
        String extras() {
            StringBuilder b = new StringBuilder();
            if (Math.round(filmComp * 3) != 0) b.append("胶卷").append(thirds(filmComp));
            if (Math.round(colourComp * 3) != 0) {
                if (b.length() > 0) b.append(' ');
                // Relative to the film's balance: LED room light can be too cold for a tungsten stock.
                b.append(colourTooBlue ? "光偏冷" : "光偏暖").append(thirds(colourComp));
            }
            return b.toString();
        }
    }

    /** Highest stops above mid-grey that still hold detail, and lowest below. */
    static double headroom(FilmKind kind) {
        return kind == FilmKind.SLIDE ? 2.3 : kind == FilmKind.BW ? 3.5 : 4.5;
    }

    static double footroom(FilmKind kind) {
        return kind == FilmKind.SLIDE ? 2.5 : kind == FilmKind.BW ? 2.5 : 2.0;
    }

    /**
     * @param zoneEv  EV100 of the 5x5 zones, row-major (NaN where unknown)
     * @param skyFrac share of each zone that is sky, or null
     * @param tags    scene tags from classification ("snow", "beach")
     */
    static Advice advise(double[] zoneEv, double[] skyFrac, List<Subject> subjects, List<String> tags,
                         FilmKind kind, Intent intent) {
        return advise(zoneEv, skyFrac, subjects, tags, kind, intent, 0, false, Double.NaN);
    }

    /**
     * Extra exposure for light whose colour does not match the film's balance, in stops: a colour negative
     * exposed without a correction filter starves the layer that sees the missing colour (blue under tungsten
     * light, red in daylight for a tungsten stock), and a little more exposure keeps that layer off the toe.
     * Two thirds of a stop at full mismatch, as an 85 or 80A filter would cost, eased in over the colours in
     * between (sunrise light is already warm). Slide and black-and-white films get none: slide film just takes
     * the cast, and black-and-white film barely notices.
     */
    static double colourComp(FilmKind kind, boolean tungstenFilm, double kelvin) {
        if (kind != FilmKind.NEGATIVE || Double.isNaN(kelvin)) return 0;
        double f = tungstenFilm ? (kelvin - 4000) / (5300 - 4000) : (4200 - kelvin) / (4200 - 3000);
        double c = 2.0 / 3 * Math.max(0, Math.min(1, f));
        return Math.round(c * 3) / 3.0;
    }

    /**
     * Brightness says something the colour of the frame cannot: above about EV 12 the light is the sky's, which
     * is at least 4500 K even at sunrise, and in full sun it is 5000 K or more. Indoor light (dim) can be any
     * colour, so dim scenes keep the estimate.
     */
    static double brightnessPrior(double kelvin, double ev) {
        if (Double.isNaN(kelvin) || Double.isNaN(ev)) return kelvin;
        double floor = ev >= 14 ? 5000 : ev >= 12 ? 4500 + (ev - 12) * 250 : 0;
        return Math.max(kelvin, floor);
    }

    /**
     * @param filmOver     extra exposure the film likes beyond what its rating already gives, in stops
     * @param tungstenFilm the film is balanced for tungsten light
     * @param kelvin       colour temperature of the light, or NaN
     */
    static Advice advise(double[] zoneEv, double[] skyFrac, List<Subject> subjects, List<String> tags,
                         FilmKind kind, Intent intent, double filmOver, boolean tungstenFilm, double kelvin) {
        return advise(zoneEv, skyFrac, subjects, tags, kind, intent, filmOver, tungstenFilm, kelvin, null);
    }

    /**
     * Zones that are mostly a lamp in a dim scene, left out of the metering: the lamp burns out whatever the
     * exposure, and metering it only darkens the room. Null when there are none to leave out.
     */
    static double[] withoutLights(double[] zoneEv, double[] lightFrac) {
        if (lightFrac == null) return null;
        double m = matrixEv(zoneEv, null);
        if (Double.isNaN(m) || m >= 10) return null;
        double[] out = zoneEv.clone();
        int removed = 0;
        int left = 0;
        for (int i = 0; i < out.length && i < lightFrac.length; i++) {
            if (Double.isNaN(out[i])) continue;
            if (lightFrac[i] >= 0.25) {
                out[i] = Double.NaN;
                removed++;
            } else {
                left++;
            }
        }
        return removed > 0 && left >= 10 ? out : null;
    }

    /** @param lightFrac share of each zone that is a light source (from scene segmentation), or null */
    static Advice advise(double[] zoneEv, double[] skyFrac, List<Subject> subjects, List<String> tags,
                         FilmKind kind, Intent intent, double filmOver, boolean tungstenFilm, double kelvin,
                         double[] lightFrac) {
        return advise(zoneEv, skyFrac, subjects, tags, kind, intent, filmOver, tungstenFilm, kelvin, lightFrac,
                null, null);
    }

    /** Fewest fine cells of plain ground (or plain sky) worth measuring it from rather than the zones. */
    private static final int MIN_FINE_CELLS = 8;

    /**
     * EV of the fine cells that are plainly ground (sky share at most 5%) and of those plainly sky (at least
     * 90%): {ground, sky}, either NaN when too few cells are plain enough. The ground is averaged in light
     * (as a zone reading is), the sky in stops.
     */
    static double[] fineGroundAndSky(double[] fineEv, double[] fineSky) {
        double[] out = {Double.NaN, Double.NaN};
        if (fineEv == null || fineSky == null || fineSky.length != fineEv.length) return out;
        double ground = 0;
        int nGround = 0;
        double sky = 0;
        int nSky = 0;
        for (int i = 0; i < fineEv.length; i++) {
            if (Double.isNaN(fineEv[i])) continue;
            if (fineSky[i] <= 0.05) {
                ground += Math.pow(2, fineEv[i]);
                nGround++;
            } else if (fineSky[i] >= 0.9) {
                sky += fineEv[i];
                nSky++;
            }
        }
        if (nGround >= MIN_FINE_CELLS) out[0] = ExposureMath.log2(ground / nGround);
        if (nSky >= MIN_FINE_CELLS) out[1] = sky / nSky;
        return out;
    }

    /**
     * @param fineEv  EV of the fine metering cells, or null
     * @param fineSky share of each fine cell that is sky (from scene segmentation), or null
     */
    static Advice advise(double[] rawZoneEv, double[] skyFrac, List<Subject> subjects, List<String> tags,
                         FilmKind kind, Intent intent, double filmOver, boolean tungstenFilm, double kelvin,
                         double[] lightFrac, double[] fineEv, double[] fineSky) {
        Advice a = new Advice();
        a.matrixEv = matrixEv(rawZoneEv, null);
        if (Double.isNaN(a.matrixEv)) {
            a.ev = Double.NaN;
            a.scene = "没有读数";
            a.basis = "";
            return a;
        }
        double[] unlit = withoutLights(rawZoneEv, lightFrac);
        a.lightsLeftOut = unlit != null;
        double[] zoneEv = unlit != null ? unlit : rawZoneEv;
        double m0 = unlit != null ? matrixEv(zoneEv, null) : a.matrixEv;
        double skyShare = 0;
        if (skyFrac != null) for (double s : skyFrac) skyShare += s / 25;
        boolean hasSky = skyShare >= 0.08;
        double landEv = hasSky ? matrixEv(zoneEv, skyFrac) : m0;
        if (Double.isNaN(landEv)) landEv = m0;
        double skyEv = hasSky ? weightedLogMean(zoneEv, skyFrac) : Double.NaN;
        if (hasSky) {
            // Where the segmentation is fine enough, take the ground and the sky from cells that are plainly
            // one or the other: a zone at the skyline mixes both and reads nearly as bright as the sky.
            double[] gs = fineGroundAndSky(fineEv, fineSky);
            if (!Double.isNaN(gs[0])) landEv = gs[0];
            if (!Double.isNaN(gs[1])) skyEv = gs[1];
        }

        List<Double> all = new ArrayList<>();
        List<Double> land = new ArrayList<>();
        for (int i = 0; i < zoneEv.length; i++) {
            if (Double.isNaN(zoneEv[i])) continue;
            all.add(zoneEv[i]);
            if (skyFrac == null || skyFrac[i] < 0.5) land.add(zoneEv[i]);
        }
        if (land.size() < 3) land = all;
        double hi = percentile(all, 0.9);
        double lo = percentile(land, 0.1);
        double head = headroom(kind);
        double foot = footroom(kind);

        Subject subject = pickSubject(subjects);
        double e;
        if (subject != null && subject.face) {
            // Skin sits about two thirds of a stop above mid-grey.
            e = subjectEv(zoneEv, subject) - 2.0 / 3;
            a.scene = "人像";
            a.basis = "按人脸测光";
        } else if (subject != null) {
            double s = subjectEv(zoneEv, subject);
            // An object is not necessarily mid-grey: meet the scene half way.
            e = (s + landEv) / 2;
            a.scene = subject.label;
            a.basis = "偏向主体测光";
        } else if (tags.contains("snow") && m0 >= 11.5 && brightDominated(all, hi)) {
            e = m0 - (kind == FilmKind.SLIDE ? 1.0 : 1.3);
            a.scene = "雪地";
            a.basis = "雪是白的，按中灰测会发灰";
        } else if (tags.contains("beach") && m0 >= 11.5 && brightDominated(all, hi)) {
            e = m0 - 2.0 / 3;
            a.scene = "海边沙滩";
            a.basis = "亮沙和水面会让测光偏暗";
        } else if (tags.contains("water") && m0 >= 11.5 && brightDominated(all, hi)) {
            e = m0 - 1.0 / 3;
            a.scene = "水面";
            a.basis = "反光的水面会让测光偏暗";
        } else if (hasSky && (skyEv - landEv >= 1.5 || (m0 >= 5 && skyEv - landEv >= 0))) {
            // Expose for the ground, eased in with how much brighter the sky is, so two nearly identical
            // frames never land on either side of a threshold a stop apart.
            double d = skyEv - landEv;
            a.scene = d >= 3 ? "强逆光" : d >= 1.5 ? "天空较亮" : "风景";
            if (kind == FilmKind.SLIDE) {
                // Reversal film: meet the sky half way once it is well above the ground.
                double w = Math.max(0, Math.min(1, d - 1));
                e = m0 + w * (landEv - m0) / 2;
                a.basis = "地面和天空折中";
            } else {
                // Negative film keeps the sky anyway; the ground needs the density.
                e = landEv;
                a.basis = "按地面测光，天空交给扫描";
            }
        } else if (m0 < 5) {
            e = m0;
            a.scene = hi - lo >= 3 ? "夜景" : "弱光";
            a.basis = "按矩阵";
        } else {
            e = m0;
            a.scene = hasSky ? "风景" : "普通场景";
            a.basis = "按矩阵";
        }

        switch (intent) {
            case HIGHLIGHTS:
                e = Math.max(e, hi - head);
                a.basis = "保高光";
                break;
            case SHADOWS:
                e = Math.min(e, lo + foot);
                a.basis = "保暗部";
                break;
            default:
                if (m0 < 5) {
                    // Night: the darkest zones are night sky and unlit areas, which should stay black. Lifting
                    // them would only burn out the lights.
                    break;
                }
                if (kind == FilmKind.SLIDE) {
                    // Reversal film: blown highlights are clear film and cannot be saved.
                    if (hi - e > head) e = hi - head;
                } else {
                    // Negative: thin shadows are the risk; highlights have room.
                    if (lo - e < -foot) e = lo + foot;
                    if (hi - e > head) e = hi - head;
                }
        }
        e = ExposureMath.clamp(e, m0 - 4, m0 + 4);
        // How the film likes to be exposed: more density, but never past what the highlights can take.
        double filmComp = Math.max(0, filmOver);
        if (kind != FilmKind.SLIDE && filmComp > 0) {
            filmComp = Math.min(filmComp, Math.max(0, head - (hi - e)));
            filmComp = Math.floor(filmComp * 3 + 1e-6) / 3.0;
        } else {
            filmComp = 0;
        }
        e -= filmComp;
        // The wrong light colour costs the film speed; the placement on the film stays where it is.
        double colour = colourComp(kind, tungstenFilm, kelvin);
        a.filmComp = filmComp;
        a.colourComp = colour;
        a.colourTooBlue = tungstenFilm;
        a.kelvin = kelvin;
        a.ev = e - colour;
        a.subject = subject;
        a.highlightStops = hi - e;
        a.shadowStops = lo - e;
        a.clipsHighlights = a.highlightStops > head + 0.3;
        // At night the darkest zones are night sky; black is what they should be.
        a.blocksShadows = m0 >= 5 && a.shadowStops < -(foot + 0.3);
        return a;
    }

    /**
     * Snow and beach compensation is for frames filled with bright snow, sand or water. A city with a strip of
     * lake, or a street with some snow, is metered as usual: at least 40% of the zones must lie within a stop
     * of the bright end.
     */
    static boolean brightDominated(List<Double> zones, double hi) {
        if (zones.isEmpty() || Double.isNaN(hi)) return false;
        int n = 0;
        for (double z : zones) if (z >= hi - 1.0) n++;
        return n >= 0.4 * zones.size();
    }

    /** The largest, most confident subject near the middle; null if none is big enough to matter. */
    static Subject pickSubject(List<Subject> subjects) {
        Subject best = null;
        double bestScore = 0;
        for (Subject s : subjects) {
            if (!s.eligible) continue;
            // Only something that fills a good part of the frame is what the picture is about: a passer-by or a
            // parked car in a street scene is part of the scene and is metered with it.
            double minArea = s.face ? 0.005 : 0.08;
            if (s.area() < minArea) continue;
            double cx = (s.box[0] + s.box[2]) / 2 - 0.5;
            double cy = (s.box[1] + s.box[3]) / 2 - 0.5;
            double centrality = 1 - Math.min(0.7, Math.sqrt(cx * cx + cy * cy));
            double score = Math.sqrt(s.area()) * s.score * centrality * (s.face ? 2 : 1);
            if (score > bestScore) {
                bestScore = score;
                best = s;
            }
        }
        return best;
    }

    /** Matrix EV of the zones, with sky zones left out in proportion to [skyFrac] (null: all zones). */
    static double matrixEv(double[] zoneEv, double[] skyFrac) {
        double[] z = new double[zoneEv.length];
        int valid = 0;
        for (int i = 0; i < z.length; i++) {
            boolean sky = skyFrac != null && skyFrac[i] >= 0.5;
            z[i] = Double.isNaN(zoneEv[i]) || sky ? Double.NaN : Math.pow(2, zoneEv[i]);
            if (!Double.isNaN(z[i])) valid++;
        }
        if (valid == 0) return Double.NaN;
        return ExposureMath.log2(ExposureMath.matrixSignal(z));
    }

    private static double weightedLogMean(double[] ev, double[] w) {
        double s = 0;
        double ws = 0;
        for (int i = 0; i < ev.length; i++) {
            if (Double.isNaN(ev[i]) || w[i] <= 0) continue;
            s += ev[i] * w[i];
            ws += w[i];
        }
        return ws > 0 ? s / ws : Double.NaN;
    }

    private static double subjectEv(double[] zoneEv, Subject s) {
        return Double.isNaN(s.ev) ? zoneMean(zoneEv, s.box) : s.ev;
    }

    /**
     * Mean EV (in stops) of the fine metering cells whose centres fall in [box] (0..1 of the frame); NaN if
     * none do. A face a few metres away covers a cell or two of these but a sliver of a 5x5 zone, where the
     * wall and a bright laptop screen beside it would swamp it.
     */
    static double fineMean(double[] fineEv, float[] fx, float[] fy, double[] box) {
        if (fineEv == null || fx == null || fy == null) return Double.NaN;
        // Grow tiny boxes to at least one cell across so a small face still catches the nearest cell.
        double cw = 1.0 / Math.sqrt(fineEv.length * 0.75);
        double cx = (box[0] + box[2]) / 2;
        double cy = (box[1] + box[3]) / 2;
        double hw = Math.max((box[2] - box[0]) / 2, cw * 0.6);
        double hh = Math.max((box[3] - box[1]) / 2, cw * 0.6);
        double sum = 0;
        int n = 0;
        for (int i = 0; i < fineEv.length && i < fx.length && i < fy.length; i++) {
            if (Double.isNaN(fineEv[i])) continue;
            if (Math.abs(fx[i] - cx) > hw || Math.abs(fy[i] - cy) > hh) continue;
            sum += fineEv[i];
            n++;
        }
        return n > 0 ? sum / n : Double.NaN;
    }

    /** Mean EV (in stops) of the zones a box covers, weighted by how much of each zone it covers. */
    static double zoneMean(double[] zoneEv, double[] box) {
        double s = 0;
        double ws = 0;
        for (int i = 0; i < 25; i++) {
            if (Double.isNaN(zoneEv[i])) continue;
            double zl = (i % 5) / 5.0;
            double zt = (i / 5) / 5.0;
            double ox = Math.max(0, Math.min(zl + 0.2, box[2]) - Math.max(zl, box[0]));
            double oy = Math.max(0, Math.min(zt + 0.2, box[3]) - Math.max(zt, box[1]));
            double w = ox * oy;
            s += w * zoneEv[i];
            ws += w;
        }
        return ws > 0 ? s / ws : Double.NaN;
    }

    private static double percentile(List<Double> v, double p) {
        if (v.isEmpty()) return Double.NaN;
        List<Double> s = new ArrayList<>(v);
        java.util.Collections.sort(s);
        int k = (int) Math.round(p * (s.size() - 1));
        return s.get(Math.max(0, Math.min(s.size() - 1, k)));
    }

    /** Compensation in thirds, e.g. "+1⅔". */
    static String thirds(double stops) {
        int t = (int) Math.round(stops * 3);
        String sign = t > 0 ? "+" : t < 0 ? "−" : "±";
        t = Math.abs(t);
        int whole = t / 3;
        int rest = t % 3;
        String frac = rest == 1 ? "⅓" : rest == 2 ? "⅔" : "";
        if (whole == 0 && rest == 0) return "±0";
        return sign + (whole > 0 ? String.valueOf(whole) : "") + frac;
    }
}
