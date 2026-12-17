package io.github.fwlightless.filmmeter;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * A film stock and its reciprocity behaviour.
 *
 * The preset list and the manufacturer reciprocity data are adapted from LuxMeter
 * (https://github.com/gdwrd/LuxMeter, Apache License 2.0, see third_party/LuxMeter-LICENSE),
 * translated to Java and Chinese, with additional stocks (Fujifilm Provia 100F, Velvia 100 and others).
 */
public final class Film {
    public static final String NEGATIVE = "彩色负片";
    public static final String SLIDE = "反转片";
    public static final String BW = "黑白";
    public static final String CINE = "电影卷";

    enum Kind { POWER, TABLE, RANGE, NONE }

    public final String id;
    public final String brand;
    public final String name;
    public final int iso;
    public final String type;
    final Kind kind;
    /** POWER: Tc = threshold * (Tm / threshold)^power above threshold. */
    final double power;
    final double threshold;
    /** Shortest and longest metered time the data covers (RANGE: no correction inside). */
    final double minSeconds;
    final double maxSeconds;
    /** TABLE: metered and actual times, interpolated in log space. */
    final double[] tableMetered;
    final double[] tableActual;
    /** Extra guidance in Chinese, shown with the film. */
    public final String note;
    public final String source;
    public final boolean custom;

    private Film(String id, String brand, String name, int iso, String type, Kind kind, double power, double threshold,
                 double minSeconds, double maxSeconds, double[] tableMetered, double[] tableActual, String note,
                 String source, boolean custom) {
        this.id = id;
        this.brand = brand;
        this.name = name;
        this.iso = iso;
        this.type = type;
        this.kind = kind;
        this.power = power;
        this.threshold = threshold;
        this.minSeconds = minSeconds;
        this.maxSeconds = maxSeconds;
        this.tableMetered = tableMetered;
        this.tableActual = tableActual;
        this.note = note;
        this.source = source;
        this.custom = custom;
    }

    public String displayName() {
        return brand + " " + name;
    }

    // ---------------------------------------------------------------------------------------------------------
    // Reciprocity

    /** Result of applying reciprocity to a metered time. */
    public static final class Correction {
        /** Time to actually expose, in seconds. */
        public final double seconds;
        /** True when the time differs from the metered time because of reciprocity. */
        public final boolean corrected;
        /** True when the time lies outside what the film's data covers (the metered time is returned). */
        public final boolean unsupported;

        Correction(double seconds, boolean corrected, boolean unsupported) {
            this.seconds = seconds;
            this.corrected = corrected;
            this.unsupported = unsupported;
        }
    }

    public Correction correct(double metered) {
        if (!(metered > 0)) return new Correction(metered, false, true);
        switch (kind) {
            case POWER:
                if (metered < minSeconds) return new Correction(metered, false, true);
                if (metered <= threshold) return new Correction(metered, false, false);
                return new Correction(threshold * Math.pow(metered / threshold, power), true, false);
            case TABLE: {
                if (metered < minSeconds || metered > tableMetered[tableMetered.length - 1]) {
                    return new Correction(metered, false, true);
                }
                if (metered <= tableMetered[0]) return new Correction(metered, false, false);
                for (int i = 1; i < tableMetered.length; i++) {
                    if (metered <= tableMetered[i]) {
                        double slope = Math.log(tableActual[i] / tableActual[i - 1])
                                / Math.log(tableMetered[i] / tableMetered[i - 1]);
                        double t = tableActual[i - 1] * Math.pow(metered / tableMetered[i - 1], slope);
                        return new Correction(t, true, false);
                    }
                }
                return new Correction(metered, false, true);
            }
            case RANGE:
                boolean inside = metered >= minSeconds && metered <= maxSeconds;
                return new Correction(metered, false, !inside);
            default:
                // Unknown data: short exposures are ordinary for every film, long ones are flagged.
                return new Correction(metered, false, metered > 1.0);
        }
    }

    /** One line describing the reciprocity data, in Chinese. */
    private static String seconds(double s) {
        if (s >= 60) return String.format(Locale.US, "%.0f 分钟", s / 60);
        if (s >= 1) return String.format(Locale.US, "%.0f 秒", s);
        return String.format(Locale.US, "1/%.0f 秒", 1 / s);
    }

    // ---------------------------------------------------------------------------------------------------------
    // How the film likes to be exposed

    /** Balanced for tungsten light (3200 K): the T stocks. */
    public boolean tungsten() {
        String n = name.toUpperCase(Locale.US);
        return n.matches(".*\\b\\d+T\\b.*") || n.contains("TUNGSTEN");
    }

    /**
     * Stops of extra exposure over box speed that usually give this film its best result in a C-41 lab scan:
     * consumer and cross-processed motion-picture negatives get thin and grainy in the shadows at box speed.
     * 0 for slide film, most black-and-white film and anything unknown.
     */
    public double preferredOverStops() {
        if (custom) return 0;
        Double v = PREFERRED_OVER.get(brand + " " + name);
        return v != null ? v : 0;
    }

    /**
     * Extra exposure the film likes beyond what [iso] already gives: rating 640T at 500 is already a third of
     * the two thirds of a stop it likes. Rating it faster than the box (pushing) is left alone.
     */
    public double overStopsAt(int iso) {
        if (!(iso > 0) || !(this.iso > 0)) return 0;
        double want = preferredOverStops();
        // ISO steps are nominal thirds (640 to 500 is a third of a stop).
        double already = Math.round(3 * Math.log((double) this.iso / iso) / Math.log(2)) / 3.0;
        if (already < -1.0 / 6) return 0;
        return Math.max(0, Math.min(want, want - already));
    }

    private static final java.util.Map<String, Double> PREFERRED_OVER = new java.util.HashMap<>();

    static {
        double third = 1.0 / 3;
        double twoThirds = 2.0 / 3;
        String[][] table = {
                // Consumer colour negative: plenty of room above, little below.
                {"Kodak Gold 200", "2"}, {"Kodak UltraMax 400", "2"}, {"Kodak ColorPlus 200", "2"},
                {"Kodak Pro Image 100", "1"},
                {"Fujifilm Fujicolor 200", "2"}, {"Fujifilm Fujicolor C200", "2"},
                {"Fujifilm Superia X-TRA 400", "2"}, {"Fujifilm Superia Premium 400", "2"},
                {"Lomography Color Negative 100", "1"}, {"Lomography Color Negative 400", "1"},
                {"Lomography Color Negative 800", "2"},
                // Professional colour negative.
                {"Kodak Portra 160", "1"}, {"Kodak Portra 400", "2"}, {"Kodak Portra 800", "1"},
                {"Kodak Ektar 100", "1"},
                {"Harman Phoenix 125", "2"}, {"Harman Phoenix II 200", "1"},
                {"Lomography LomoChrome Purple", "3"}, {"Lomography LomoChrome Metropolis", "3"},
                // Vision3 in C-41 (cross-processed) loses some speed; the ECN-2 originals are rated true.
                {"CineStill 50D", "1"}, {"CineStill 400D", "1"}, {"CineStill 800T", "2"},
                {"Reflx Lab 800 Tungsten", "2"}, {"Reflx Lab 400 Daylight", "2"},
                {"Reflx Lab 640T AHU", "2"}, {"Reflx Lab 320D AHU", "1"},
                // Chromogenic black and white.
                {"Ilford XP2 Super 400", "2"},
        };
        for (String[] row : table) {
            int thirds = Integer.parseInt(row[1]);
            PREFERRED_OVER.put(row[0], thirds == 1 ? third : thirds == 2 ? twoThirds : thirds / 3.0);
        }
    }

    // ---------------------------------------------------------------------------------------------------------
    // Custom films

    public static Film custom(String id, String name, int iso, String type, double power) {
        Kind kind = power >= 1.0 ? Kind.POWER : Kind.NONE;
        return new Film(id, "自定义", name, iso, type, kind, Math.max(1.0, power), 1.0, 0, Double.MAX_VALUE, null,
                null, power >= 1.0 ? "你填写的倒易律指数" : "", null, true);
    }

    public JSONObject toJson() throws JSONException {
        JSONObject o = new JSONObject();
        o.put("id", id);
        o.put("name", name);
        o.put("iso", iso);
        o.put("type", type);
        o.put("power", kind == Kind.POWER ? power : 0);
        return o;
    }

    public static Film fromJson(JSONObject o) {
        return custom(o.optString("id"), o.optString("name", "自定义胶卷"), o.optInt("iso", 100),
                o.optString("type", NEGATIVE), o.optDouble("power", 0));
    }

    // ---------------------------------------------------------------------------------------------------------
    // Catalogue

    private static Film power(String brand, String name, int iso, String type, double p, double min, String note,
                              String source) {
        return new Film(id(brand, name), brand, name, iso, type, Kind.POWER, p, 1.0, min, Double.MAX_VALUE, null,
                null, note, source, false);
    }

    private static Film range(String brand, String name, int iso, String type, double min, double max, String note,
                              String source) {
        return new Film(id(brand, name), brand, name, iso, type, Kind.RANGE, 1, 1, min, max, null, null, note,
                source, false);
    }

    private static Film none(String brand, String name, int iso, String type, String note, String source) {
        return new Film(id(brand, name), brand, name, iso, type, Kind.NONE, 1, 1, 0, 1, null, null, note, source,
                false);
    }

    private static String id(String brand, String name) {
        return (brand + "_" + name).toLowerCase(Locale.US).replaceAll("[^a-z0-9]+", "_");
    }

    private static final String ILFORD = "https://www.ilfordphoto.com/wp/wp-content/uploads/2024/05/Reciprocity-Failure-Compensation-v2.pdf";
    private static final String CINESTILL_RECIP = "https://help.cinestillfilm.com/hc/en-us/articles/4407453578893-What-are-the-reciprocity-failure-details-for-CineStill-films";
    private static final String REFLX = "https://reflxlab.com/collections/135-film";
    private static final String LOMO_COLOR = "https://www.lomography.com/magazine/346332-a-guide-for-newbies-using-lomography-films-effectively-pt-ii";
    private static final String LOMO_BW = "https://www.lomography.com/magazine/357064-tipster-lomography-black-white-film-comparison-guide";

    private static List<Film> catalogue;

    public static synchronized List<Film> catalogue() {
        if (catalogue != null) return catalogue;
        List<Film> f = new ArrayList<>();
        // Slide films first: the user shoots slide.
        f.add(range("Fujifilm", "Velvia 50", 50, SLIDE, 1.0 / 4000, 1,
                "超过 1 秒需加光圈并加品红滤镜；64 秒以上厂商不推荐",
                "https://www.fujifilm.com.hk/products/professional_films/pdf/velvia_50_datasheet.pdf"));
        f.add(range("Fujifilm", "Velvia 100", 100, SLIDE, 1.0 / 4000, 60,
                "2 分钟及以上需要色彩和曝光补偿",
                "https://archive.org/download/manualsonline-id-8a2be063-a576-9414-fd21-a085127eed70/8a2be063-a576-9414-fd21-a085127eed70.pdf"));
        f.add(range("Fujifilm", "Provia 100F", 100, SLIDE, 1.0 / 4000, 128,
                "4 分钟：+1/3 档并加 2.5G；8 分钟：+1/2 档并加 5G（厂商数据）",
                "https://www.digitaltruth.com/products/fuji_tech/Provia100f.pdf"));
        f.add(range("Kodak", "Ektachrome E100", 100, SLIDE, 1.0 / 10000, 10,
                "日光、标准冲洗下 1/10000 到 10 秒无需补偿；更长需按颜色滤镜指引",
                "https://www.kodakprofessional.com/sites/default/files/wysiwyg/pro/resources/e4000_ektachrome_100.pdf"));
        f.add(none("AgfaPhoto", "CT Precisa 100", 100, SLIDE, "", null));
        f.add(none("Lomography", "LomoChrome Purple", 400, NEGATIVE, "官方建议 EI 100–400", null));
        f.add(none("Lomography", "LomoChrome Metropolis", 400, NEGATIVE, "官方建议 EI 100–400", null));

        // Kodak colour negative
        f.add(range("Kodak", "Portra 160", 160, NEGATIVE, 1.0 / 10000, 1, "", "https://www.kodakprofessional.com/sites/default/files/2025-07/e4051.pdf"));
        f.add(range("Kodak", "Portra 400", 400, NEGATIVE, 1.0 / 10000, 1, "", "https://www.kodakprofessional.com/sites/default/files/wysiwyg/pro/resources/e4050_portra_400.pdf"));
        f.add(range("Kodak", "Portra 800", 800, NEGATIVE, 1.0 / 10000, 1, "", "https://www.kodakprofessional.com/sites/default/files/2025-07/e4040.pdf"));
        f.add(range("Kodak", "Ektar 100", 100, NEGATIVE, 1.0 / 10000, 1, "", "https://www.kodakprofessional.com/sites/default/files/2025-07/e4046.pdf"));
        f.add(range("Kodak", "Gold 200", 200, NEGATIVE, 1.0 / 10000, 1, "", "https://www.kodakprofessional.com/sites/default/files/wysiwyg/pro/resources/E7022_Gold_200.pdf"));
        f.add(range("Kodak", "UltraMax 400", 400, NEGATIVE, 1.0 / 10000, 1, "", "https://www.kodakprofessional.com/sites/default/files/wysiwyg/pro/resources/E7023_max_400.pdf"));
        f.add(range("Kodak", "ColorPlus 200", 200, NEGATIVE, 0, 1, "厂商没有公布倒易律范围，1 秒以内按正常曝光估算", null));
        f.add(none("Kodak", "Pro Image 100", 100, NEGATIVE, "", null));

        // Fujifilm colour negative
        f.add(range("Fujifilm", "Superia X-TRA 400", 400, NEGATIVE, 1.0 / 4000, 2, "更长曝光按厂商光圈补偿表",
                "https://asset.fujifilm.com/www/us/files/2025-06/8abba3dd9d004f44d1e9c7fdbdf5c520/films_superia-xtra400_datasheet_01.pdf"));
        f.add(none("Fujifilm", "Fujicolor 200", 200, NEGATIVE, "", null));
        f.add(none("Fujifilm", "Fujicolor C200", 200, NEGATIVE, "", null));
        f.add(none("Fujifilm", "Superia Premium 400", 400, NEGATIVE, "", null));

        // Other colour negative
        // CineStill: no published reciprocity data; the official guideline for over 1 second is Tc = Tm^1.3.
        String csNote = "1 秒以上按官方经验公式 Tc≈Tm^1.3，请包围曝光";
        f.add(power("CineStill", "50D", 50, CINE, 1.3, 0, "日光型；可在 EI 12–100 拍摄；" + csNote, CINESTILL_RECIP));
        f.add(power("CineStill", "400D", 400, NEGATIVE, 1.3, 0, "日光型；" + csNote, CINESTILL_RECIP));
        f.add(power("CineStill", "800T", 800, CINE, 1.3, 0, "灯光型，光源周围有红色光晕；" + csNote, CINESTILL_RECIP));
        f.add(power("CineStill", "Red Rum 200", 200, NEGATIVE, 1.3, 0, "红调胶片（120）；" + csNote, CINESTILL_RECIP));

        // Reflx Lab: respooled Kodak Vision3 and other stocks. No published reciprocity data; the Vision3 ones
        // use the same rule of thumb as CineStill's Vision3 films.
        String rlNote = "1 秒以上参考 CineStill 同类经验公式 Tc≈Tm^1.3，请包围曝光";
        f.add(power("Reflx Lab", "800 Tungsten", 800, CINE, 1.3, 0,
                "Vision3 500T 去防光晕层，C-41 冲洗；灯光型，有光晕；" + rlNote, REFLX));
        f.add(power("Reflx Lab", "400 Daylight", 400, CINE, 1.3, 0,
                "Vision3 250D 去防光晕层，C-41 冲洗；日光型；" + rlNote, REFLX));
        f.add(power("Reflx Lab", "640T AHU", 640, CINE, 1.3, 0,
                "Vision3 500T AHU；C-41 按 640，ECN-2 按 500（DX 码为 400，请手动设置）；灯光型；" + rlNote, REFLX));
        f.add(power("Reflx Lab", "320D AHU", 320, CINE, 1.3, 0,
                "Vision3 250D AHU；C-41 按 320，ECN-2 按 250（DX 码为 400，请手动设置）；日光型；" + rlNote, REFLX));
        f.add(power("Reflx Lab", "50D AHU", 50, CINE, 1.3, 0,
                "Vision3 50D AHU；C-41 或 ECN-2 冲洗；日光型；" + rlNote, REFLX));
        f.add(power("Reflx Lab", "500T", 500, CINE, 1.3, 0,
                "Vision3 500T 原片，带防光晕层，需 ECN-2 冲洗；灯光型；" + rlNote, REFLX));
        f.add(power("Reflx Lab", "250D", 250, CINE, 1.3, 0,
                "Vision3 250D 原片，需 ECN-2 冲洗；日光型；" + rlNote, REFLX));
        f.add(power("Reflx Lab", "200T", 200, CINE, 1.3, 0,
                "Vision3 200T 原片，需 ECN-2 冲洗；灯光型；" + rlNote, REFLX));
        f.add(power("Reflx Lab", "50D", 50, CINE, 1.3, 0,
                "Vision3 50D 原片，需 ECN-2 冲洗；日光型；" + rlNote, REFLX));
        f.add(none("Reflx Lab", "Pro 100", 100, NEGATIVE, "Kodak Aerocolor IV 2460，C-41 冲洗", REFLX));
        f.add(none("Reflx Lab", "Diablo 100", 100, NEGATIVE, "红调胶片，C-41 冲洗", REFLX));
        f.add(none("Reflx Lab", "100R", 100, SLIDE, "彩色反转片（110 画幅），E-6 冲洗", REFLX));
        f.add(none("Reflx Lab", "Pan 400", 400, BW, "", REFLX));
        f.add(none("Reflx Lab", "Double X 5222", 250, BW, "Eastman Double-X 5222，日光 EI 250", REFLX));
        f.add(none("Reflx Lab", "Zarya 100", 100, BW, "", REFLX));
        f.add(none("Reflx Lab", "Zarya 400", 400, BW, "", REFLX));

        f.add(none("Harman", "Phoenix 125", 125, NEGATIVE, "", "https://www.harmanphoto.co.uk/amfile/file/download/file/1973/product/2277/"));
        f.add(power("Harman", "Phoenix II 200", 200, NEGATIVE, 1.31, 1.0 / 10000, "", "https://www.harmanphoto.co.uk/amfile/file/download/file/1968/product/2208/"));
        f.add(none("Harman", "RED 125", 125, NEGATIVE, "", "https://www.harmanphoto.co.uk/amfile/file/download/file/1965/product/2170/"));
        f.add(power("Harman", "Switch Azure 125", 125, NEGATIVE, 1.31, 1.0 / 10000, "", "https://www.harmanphoto.co.uk/amfile/file/download/file/1969/product/2229/"));
        f.add(none("Lomography", "Color Negative 100", 100, NEGATIVE, "", LOMO_COLOR));
        f.add(none("Lomography", "Color Negative 400", 400, NEGATIVE, "", LOMO_COLOR));
        f.add(none("Lomography", "Color Negative 800", 800, NEGATIVE, "", LOMO_COLOR));

        // Motion picture
        f.add(none("Kodak", "Vision3 50D", 50, CINE, "需去除防光晕层后冲洗", null));
        f.add(none("Kodak", "Vision3 250D", 250, CINE, "需去除防光晕层后冲洗", null));
        f.add(none("Kodak", "Vision3 200T", 200, CINE, "灯光型；需去除防光晕层后冲洗", null));
        f.add(none("Kodak", "Vision3 500T", 500, CINE, "灯光型；需去除防光晕层后冲洗", null));

        // Kodak black and white
        f.add(new Film(id("Kodak", "Tri-X 400"), "Kodak", "Tri-X 400", 400, BW, Kind.TABLE, 1, 1, 0.001, 100,
                new double[]{0.1, 1, 10, 100}, new double[]{0.1, 2, 50, 1200},
                "长曝光同时需要调整显影", "https://www.kodakprofessional.com/sites/default/files/wysiwyg/pro/resources/f4017_TriX.pdf", false));
        f.add(range("Kodak", "T-MAX 100", 100, BW, 0.001, 0.1, "其余曝光时间请查厂商曝光与显影表",
                "https://www.kodakprofessional.com/sites/default/files/wysiwyg/pro/resources/f4016_TMax_100.pdf"));
        f.add(range("Kodak", "T-MAX 400", 400, BW, 1.0 / 10000, 1, "更长曝光请查厂商曝光与显影表",
                "https://www.kodakprofessional.com/sites/default/files/wysiwyg/pro/resources/f4043_TMax_400.pdf"));

        // Ilford, Kentmere
        f.add(power("Ilford", "HP5 Plus 400", 400, BW, 1.31, 0, "", ILFORD));
        f.add(power("Ilford", "FP4 Plus 125", 125, BW, 1.26, 0, "", ILFORD));
        f.add(power("Ilford", "Pan F Plus 50", 50, BW, 1.33, 0, "", ILFORD));
        f.add(power("Ilford", "Delta 100", 100, BW, 1.26, 0, "", ILFORD));
        f.add(power("Ilford", "Delta 400", 400, BW, 1.41, 0, "", ILFORD));
        f.add(power("Ilford", "Delta 3200", 3200, BW, 1.33, 0, "", ILFORD));
        f.add(power("Ilford", "XP2 Super 400", 400, BW, 1.31, 0, "", ILFORD));
        f.add(power("Ilford", "SFX 200", 200, BW, 1.43, 0, "", ILFORD));
        f.add(power("Ilford", "Ortho Plus 80", 80, BW, 1.25, 0, "", ILFORD));
        f.add(power("Kentmere", "Pan 100", 100, BW, 1.26, 0, "", ILFORD));
        f.add(power("Kentmere", "Pan 200", 200, BW, 1.26, 1.0 / 10000, "", "https://www.ilfordphoto.com/wp/wp-content/uploads/2025/05/KENTMERE-PAN-200-260325.pdf"));
        f.add(power("Kentmere", "Pan 400", 400, BW, 1.30, 0, "", ILFORD));

        // Fujifilm black and white
        f.add(range("Fujifilm", "Acros II", 100, BW, 0, 119.9, "120 秒及以上请查厂商光圈补偿",
                "https://asset.fujifilm.com/www/us/files/2020-08/73080443d0289b1a7b116add14a9bdfc/films_neopan100acros2_135_01_0.pdf"));

        // Foma
        String foma = "1/2 秒以上请查厂商曝光表";
        f.add(range("Foma", "Fomapan 100", 100, BW, 0.001, 0.5, foma, "https://www.foma.cz/en/fomapan-100"));
        f.add(range("Foma", "Fomapan 200", 200, BW, 0.001, 0.5, foma, "https://www.foma.cz/en/fomapan-200"));
        f.add(range("Foma", "Fomapan 400", 400, BW, 0.001, 0.5, foma, "https://www.foma.cz/en/fomapan-400"));
        f.add(range("Foma", "Retropan 320", 320, BW, 0.001, 0.5, foma, "https://www.foma.cz/en/retropan320"));
        f.add(range("Foma", "Ortho 400", 400, BW, 0.001, 0.5, foma, "https://www.foma.cz/en/fomaortho"));
        f.add(none("Foma", "Fomapan R 100", 100, BW, "黑白反转片", "https://www.foma.cz/en/fomapan-R-100"));

        // Rollei, Agfa, Adox and others
        f.add(none("Rollei", "RPX 25", 25, BW, "", "https://www.rolleianalog.com/products/rollei-rpx-25/?lang=en"));
        f.add(none("Rollei", "RPX 100", 100, BW, "", "https://www.rolleianalog.com/products/rollei-rpx-100/?lang=en"));
        f.add(none("Rollei", "RPX 400", 400, BW, "", "https://www.rolleianalog.com/products/rollei-rpx-400/?lang=en"));
        f.add(none("Rollei", "Retro 80S", 80, BW, "", "https://www.rolleianalog.com/products/rollei-retro-80s/?lang=en"));
        f.add(none("Rollei", "Retro 400S", 400, BW, "", "https://www.rolleianalog.com/products/rollei-retro-400s/?lang=en"));
        f.add(none("Rollei", "Superpan 200", 200, BW, "", "https://www.rolleianalog.com/products/rollei-superpan-200/?lang=en"));
        f.add(none("Rollei", "Infrared 400", 400, BW, "", "https://www.rolleianalog.com/rollei-infrared/?lang=en"));
        f.add(none("Rollei", "Ortho 25 Plus", 25, BW, "", "https://www.rolleianalog.com/products/rollei-ortho-25-plus/?lang=en"));
        f.add(none("AgfaPhoto", "APX 100", 100, BW, "", null));
        f.add(none("AgfaPhoto", "APX 400", 400, BW, "", null));
        f.add(none("Adox", "CHS 100 II", 100, BW, "", null));
        f.add(none("Adox", "Silvermax 100", 100, BW, "", null));
        f.add(none("CineStill", "BwXX", 250, BW, "", "https://help.cinestillfilm.com/hc/en-us/articles/360025489552-What-is-CineStill-BwXX-and-what-EI-ISO-should-I-rate-it-at"));
        f.add(none("Lomography", "Earl Grey 100", 100, BW, "", LOMO_BW));
        f.add(none("Lomography", "Lady Grey 400", 400, BW, "", LOMO_BW));
        f.add(none("Lomography", "Potsdam Kino 100", 100, BW, "", LOMO_BW));
        f.add(none("Lomography", "Berlin Kino 400", 400, BW, "", LOMO_BW));
        f.add(none("Ferrania", "P30", 80, BW, "", null));
        f.add(none("Shanghai", "GP3 100", 100, BW, "", null));
        catalogue = Collections.unmodifiableList(f);
        return catalogue;
    }

    public static Film byId(String id, List<Film> customFilms) {
        if (id == null) return null;
        for (Film f : catalogue()) if (f.id.equals(id)) return f;
        if (customFilms != null) for (Film f : customFilms) if (f.id.equals(id)) return f;
        return null;
    }
}
