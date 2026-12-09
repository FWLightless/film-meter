package io.github.fwlightless.filmmeter;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** A film camera set-up: body, lens, film format and the film loaded. */
public final class CameraProfile {
    public static final String[] FORMATS = {"135", "半格", "645", "6×6", "6×7", "6×9", "4×5"};
    /** Frame diagonals in millimetres, matching FORMATS. */
    private static final double[] DIAGONALS = {43.27, 30.0, 69.7, 79.2, 89.6, 101.0, 154.0};
    public static final double FULL_FRAME_DIAGONAL = 43.27;

    public String id = UUID.randomUUID().toString();
    public String body = "";
    public String lens = "";
    public double focal = 50;
    public String format = "135";
    public double maxAperture = 1.4;
    public double minAperture = 16;
    public int apertureStep = ExposureMath.STEP_THIRD;
    public double fastest = 1.0 / 1000;
    public double slowest = 1;
    public int shutterStep = ExposureMath.STEP_FULL;
    public boolean bulb = true;
    public String filmId;
    public int iso = 100;

    public String title() {
        String b = body.isEmpty() ? "未命名相机" : body;
        return lens.isEmpty() ? b : b + " · " + lens;
    }

    /** Film frame long and short side in millimetres, matching FORMATS. */
    private static final double[][] SIZES = {{36, 24}, {24, 18}, {56, 41.5}, {56, 56}, {69.5, 56}, {84, 56}, {120, 96}};

    public static double[] frameSize(String format) {
        for (int i = 0; i < FORMATS.length; i++) if (FORMATS[i].equals(format)) return SIZES[i].clone();
        return SIZES[0].clone();
    }

    public static double diagonal(String format) {
        for (int i = 0; i < FORMATS.length; i++) if (FORMATS[i].equals(format)) return DIAGONALS[i];
        return FULL_FRAME_DIAGONAL;
    }

    /** 35 mm equivalent focal length of the lens on this format. */
    public double equivalentFocal() {
        return focal * FULL_FRAME_DIAGONAL / diagonal(format);
    }

    public JSONObject toJson() throws JSONException {
        JSONObject o = new JSONObject();
        o.put("id", id);
        o.put("body", body);
        o.put("lens", lens);
        o.put("focal", focal);
        o.put("format", format);
        o.put("maxAperture", maxAperture);
        o.put("minAperture", minAperture);
        o.put("apertureStep", apertureStep);
        o.put("fastest", fastest);
        o.put("slowest", slowest);
        o.put("shutterStep", shutterStep);
        o.put("bulb", bulb);
        if (filmId != null) o.put("filmId", filmId);
        o.put("iso", iso);
        return o;
    }

    public static CameraProfile fromJson(JSONObject o) {
        CameraProfile p = new CameraProfile();
        p.id = o.optString("id", p.id);
        p.body = o.optString("body", "");
        p.lens = o.optString("lens", "");
        p.focal = o.optDouble("focal", 50);
        p.format = o.optString("format", "135");
        p.maxAperture = o.optDouble("maxAperture", 1.4);
        p.minAperture = o.optDouble("minAperture", 16);
        p.apertureStep = o.optInt("apertureStep", ExposureMath.STEP_THIRD);
        p.fastest = o.optDouble("fastest", 1.0 / 1000);
        p.slowest = o.optDouble("slowest", 1);
        p.shutterStep = o.optInt("shutterStep", ExposureMath.STEP_FULL);
        p.bulb = o.optBoolean("bulb", true);
        p.filmId = o.has("filmId") ? o.optString("filmId") : null;
        p.iso = o.optInt("iso", 100);
        return p;
    }

    public static List<CameraProfile> listFromJson(String json) {
        List<CameraProfile> list = new ArrayList<>();
        if (json == null || json.isEmpty()) return list;
        try {
            JSONArray a = new JSONArray(json);
            for (int i = 0; i < a.length(); i++) list.add(fromJson(a.getJSONObject(i)));
        } catch (JSONException ignored) {
        }
        return list;
    }

    public static String listToJson(List<CameraProfile> list) {
        JSONArray a = new JSONArray();
        try {
            for (CameraProfile p : list) a.put(p.toJson());
        } catch (JSONException ignored) {
        }
        return a.toString();
    }
}
