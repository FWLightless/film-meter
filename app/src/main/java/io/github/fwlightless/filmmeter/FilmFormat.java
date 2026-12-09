package io.github.fwlightless.filmmeter;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Picture formats for frame lines, grouped like a format picker. Sizes are the frame's short x long side in mm. */
public final class FilmFormat {
    public final String id;
    public final String group;
    public final String name;
    public final double shortSide;
    public final double longSide;

    private FilmFormat(String id, String group, String name, double shortSide, double longSide) {
        this.id = id;
        this.group = group;
        this.name = name;
        this.shortSide = shortSide;
        this.longSide = longSide;
    }

    public boolean isNone() {
        return shortSide <= 0;
    }

    public double diagonal() {
        return isNone() ? CameraProfile.FULL_FRAME_DIAGONAL : Math.hypot(shortSide, longSide);
    }

    public String sizeText() {
        if (isNone()) return "不显示框线";
        return trim(shortSide) + " × " + trim(longSide) + " mm";
    }

    private static String trim(double v) {
        return v == Math.rint(v) ? String.valueOf((long) v) : String.valueOf(v);
    }

    public static final String NONE_ID = "none";
    public static final String DEFAULT_ID = "135_ff";

    private static List<FilmFormat> all;

    public static synchronized List<FilmFormat> all() {
        if (all != null) return all;
        List<FilmFormat> f = new ArrayList<>();
        f.add(new FilmFormat(NONE_ID, "", "无", 0, 0));
        f.add(new FilmFormat("110", "110 胶片", "110", 13, 17));
        f.add(new FilmFormat("135_ff", "135 胶片", "FF", 24, 36));
        f.add(new FilmFormat("135_hf", "135 胶片", "HF", 18, 24));
        f.add(new FilmFormat("135_24x24", "135 胶片", "24x24", 24, 24));
        f.add(new FilmFormat("135_xpan", "135 胶片", "XPAN", 24, 65));
        f.add(new FilmFormat("127_4x4", "127 胶片", "4x4", 40, 40));
        f.add(new FilmFormat("127_4x6", "127 胶片", "4x6.5", 40, 65));
        f.add(new FilmFormat("120_645", "120 胶片", "6x4.5", 41.5, 56));
        f.add(new FilmFormat("120_6x6", "120 胶片", "6x6", 56, 56));
        f.add(new FilmFormat("120_6x7", "120 胶片", "6x7", 56, 70));
        f.add(new FilmFormat("120_6x8", "120 胶片", "6x8", 56, 77));
        f.add(new FilmFormat("120_6x9", "120 胶片", "6x9", 56, 84));
        f.add(new FilmFormat("120_6x12", "120 胶片", "6x12", 56, 112));
        f.add(new FilmFormat("120_6x17", "120 胶片", "6x17", 56, 168));
        f.add(new FilmFormat("lf_4x5", "大画幅", "4x5\"", 96, 120));
        f.add(new FilmFormat("lf_5x7", "大画幅", "5x7\"", 120, 170));
        f.add(new FilmFormat("lf_8x10", "大画幅", "8x10\"", 194, 245));
        f.add(new FilmFormat("lf_2x3", "大画幅", "2¼x3¼\"", 52, 76));
        f.add(new FilmFormat("lf_4x10", "大画幅", "4x10\"", 95, 240));
        f.add(new FilmFormat("instant_600", "拍立得", "Pol600", 76.8, 78.9));
        f.add(new FilmFormat("instant_mini", "拍立得", "Mini", 46, 62));
        f.add(new FilmFormat("instant_square", "拍立得", "Square", 62, 62));
        f.add(new FilmFormat("instant_wide", "拍立得", "Wide", 62, 99));
        f.add(new FilmFormat("cine_std8", "电影胶片", "STD8", 3.5, 4.8));
        f.add(new FilmFormat("cine_super8", "电影胶片", "SUPER8", 4.01, 5.79));
        f.add(new FilmFormat("cine_16", "电影胶片", "16mm", 7.49, 10.26));
        f.add(new FilmFormat("cine_std35", "电影胶片", "STD35", 18, 24));
        f.add(new FilmFormat("cine_super35", "电影胶片", "SUPER35", 18.66, 24.89));
        f.add(new FilmFormat("digital_ff", "数码", "FF", 24, 36));
        f.add(new FilmFormat("digital_apsc", "数码", "APS-C", 15.6, 23.6));
        f.add(new FilmFormat("digital_m43", "数码", "M4/3", 13, 17.3));
        all = Collections.unmodifiableList(f);
        return all;
    }

    /** Looks up a format by id, accepting the older format names stored by earlier versions. */
    public static FilmFormat byId(String id) {
        if (id == null) return byId(DEFAULT_ID);
        switch (id) {
            case "135":
                id = "135_ff";
                break;
            case "半格":
                id = "135_hf";
                break;
            case "645":
                id = "120_645";
                break;
            case "6×6":
                id = "120_6x6";
                break;
            case "6×7":
                id = "120_6x7";
                break;
            case "6×9":
                id = "120_6x9";
                break;
            case "4×5":
                id = "lf_4x5";
                break;
            default:
                break;
        }
        for (FilmFormat f : all()) if (f.id.equals(id)) return f;
        return byId(DEFAULT_ID);
    }
}
