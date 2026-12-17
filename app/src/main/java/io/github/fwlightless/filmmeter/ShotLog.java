package io.github.fwlightless.filmmeter;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * Shots the user chose to record after a Measure, one roll after another, kept in a JSON file with a small
 * picture of the frozen frame beside it. Newest last.
 */
final class ShotLog {
    static final class Shot {
        int roll;
        int frame;
        long time;
        String film = "";
        int iso;
        /** Compensation and filter factor on the wheels, in stops. */
        double comp;
        double filter;
        /** "推荐" or "测光": which value was on the scale. */
        String source = "";
        /** EV100 on the scale (fine offset included), the plain reading, the suggestion (NaN if none). */
        double ev = Double.NaN;
        double meteredEv = Double.NaN;
        double suggestedEv = Double.NaN;
        String scene = "";
        String extras = "";
        double kelvin = Double.NaN;
        /** Aperture and shutter as set on the camera; empty when not recorded. */
        String aperture = "";
        String shutter = "";
        String mode = "";
        String note = "";
        /** 5x5 zone EV100 values, or null. */
        double[] zones;
        /** File name of the picture in the log's folder, or empty. */
        String picture = "";

        JSONObject toJson() throws JSONException {
            JSONObject o = new JSONObject();
            o.put("roll", roll);
            o.put("frame", frame);
            o.put("time", time);
            o.put("film", film);
            o.put("iso", iso);
            o.put("comp", comp);
            o.put("filter", filter);
            o.put("source", source);
            putNumber(o, "ev", ev);
            putNumber(o, "meteredEv", meteredEv);
            putNumber(o, "suggestedEv", suggestedEv);
            o.put("scene", scene);
            o.put("extras", extras);
            putNumber(o, "kelvin", kelvin);
            o.put("aperture", aperture);
            o.put("shutter", shutter);
            o.put("mode", mode);
            o.put("note", note);
            if (zones != null) {
                JSONArray z = new JSONArray();
                for (double v : zones) z.put(Double.isNaN(v) ? JSONObject.NULL : Math.round(v * 10) / 10.0);
                o.put("zones", z);
            }
            o.put("picture", picture);
            return o;
        }

        static Shot fromJson(JSONObject o) {
            Shot s = new Shot();
            s.roll = o.optInt("roll", 1);
            s.frame = o.optInt("frame", 1);
            s.time = o.optLong("time");
            s.film = o.optString("film");
            s.iso = o.optInt("iso");
            s.comp = o.optDouble("comp", 0);
            s.filter = o.optDouble("filter", 0);
            s.source = o.optString("source");
            s.ev = o.optDouble("ev", Double.NaN);
            s.meteredEv = o.optDouble("meteredEv", Double.NaN);
            s.suggestedEv = o.optDouble("suggestedEv", Double.NaN);
            s.scene = o.optString("scene");
            s.extras = o.optString("extras");
            s.kelvin = o.optDouble("kelvin", Double.NaN);
            s.aperture = o.optString("aperture");
            s.shutter = o.optString("shutter");
            s.mode = o.optString("mode");
            s.note = o.optString("note");
            JSONArray z = o.optJSONArray("zones");
            if (z != null && z.length() == 25) {
                s.zones = new double[25];
                for (int i = 0; i < 25; i++) s.zones[i] = z.isNull(i) ? Double.NaN : z.optDouble(i, Double.NaN);
            }
            s.picture = o.optString("picture");
            return s;
        }

        /** One line for the list: "#12 · f/8 1/125 · 推荐 EV 10.2". */
        String title() {
            StringBuilder b = new StringBuilder("#").append(frame);
            if (!aperture.isEmpty()) b.append(" · ").append(aperture).append(' ').append(shutter);
            if (!Double.isNaN(ev)) b.append(String.format(Locale.US, " · %s EV %.1f", source, ev));
            return b.toString();
        }

        String detail() {
            List<String> parts = new ArrayList<>();
            if (!scene.isEmpty()) parts.add(scene);
            if ("推荐".equals(source) && !Double.isNaN(meteredEv)) {
                parts.add(String.format(Locale.US, "测光 EV %.1f", meteredEv));
            } else if ("测光".equals(source) && !Double.isNaN(suggestedEv)) {
                parts.add(String.format(Locale.US, "推荐 EV %.1f", suggestedEv));
            }
            if (!extras.isEmpty()) parts.add("含" + extras);
            parts.add(film + " · ISO " + iso);
            parts.add(new SimpleDateFormat("MM-dd HH:mm", Locale.US).format(new Date(time)));
            if (!note.isEmpty()) parts.add(note);
            return String.join(" · ", parts);
        }
    }

    private final File dir;
    private final File file;
    private final List<Shot> shots = new ArrayList<>();

    ShotLog(File dir) {
        this.dir = dir;
        this.file = new File(dir, "log.json");
        load();
    }

    File dir() {
        return dir;
    }

    List<Shot> shots() {
        return shots;
    }

    /** Shots of one roll, in frame order. */
    List<Shot> roll(int roll) {
        List<Shot> out = new ArrayList<>();
        for (Shot s : shots) if (s.roll == roll) out.add(s);
        out.sort((a, b) -> a.frame != b.frame ? Integer.compare(a.frame, b.frame) : Long.compare(a.time, b.time));
        return out;
    }

    int count(int roll) {
        int n = 0;
        for (Shot s : shots) if (s.roll == roll) n++;
        return n;
    }

    void add(Shot s) {
        shots.add(s);
        store();
    }

    void remove(Shot s) {
        shots.remove(s);
        if (!s.picture.isEmpty()) {
            //noinspection ResultOfMethodCallIgnored
            new File(dir, s.picture).delete();
        }
        store();
    }

    void clear() {
        for (Shot s : new ArrayList<>(shots)) {
            if (!s.picture.isEmpty()) {
                //noinspection ResultOfMethodCallIgnored
                new File(dir, s.picture).delete();
            }
        }
        shots.clear();
        store();
    }

    private void load() {
        shots.clear();
        if (!file.exists()) return;
        try (FileInputStream in = new FileInputStream(file)) {
            byte[] data = new byte[(int) file.length()];
            int off = 0;
            while (off < data.length) {
                int n = in.read(data, off, data.length - off);
                if (n < 0) break;
                off += n;
            }
            JSONArray a = new JSONArray(new String(data, 0, off, StandardCharsets.UTF_8));
            for (int i = 0; i < a.length(); i++) shots.add(Shot.fromJson(a.getJSONObject(i)));
        } catch (IOException | JSONException ignored) {
        }
    }

    private void store() {
        try {
            JSONArray a = new JSONArray();
            for (Shot s : shots) a.put(s.toJson());
            //noinspection ResultOfMethodCallIgnored
            dir.mkdirs();
            File tmp = new File(dir, "log.json.tmp");
            try (FileOutputStream out = new FileOutputStream(tmp)) {
                out.write(a.toString().getBytes(StandardCharsets.UTF_8));
            }
            //noinspection ResultOfMethodCallIgnored
            tmp.renameTo(file);
        } catch (IOException | JSONException ignored) {
        }
    }

    /** The roll as a table (CSV), for sharing. */
    static String csv(List<Shot> shots) {
        StringBuilder b = new StringBuilder(
                "卷,张,时间,胶卷,ISO,补偿,滤镜,模式,来源,刻度EV,测光EV,推荐EV,场景,补偿项,色温K,光圈,快门,备注,分区EV(5x5)\n");
        SimpleDateFormat fmt = new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US);
        for (Shot s : shots) {
            StringBuilder z = new StringBuilder();
            if (s.zones != null) {
                for (int i = 0; i < s.zones.length; i++) {
                    if (i > 0) z.append(i % 5 == 0 ? " / " : " ");
                    z.append(Double.isNaN(s.zones[i]) ? "-" : String.format(Locale.US, "%.1f", s.zones[i]));
                }
            }
            String[] cells = {String.valueOf(s.roll), String.valueOf(s.frame), fmt.format(new Date(s.time)), s.film,
                    String.valueOf(s.iso), num(s.comp, "%+.2f"), num(s.filter, "%.2f"), s.mode, s.source,
                    num(s.ev, "%.1f"), num(s.meteredEv, "%.1f"), num(s.suggestedEv, "%.1f"), s.scene, s.extras,
                    num(s.kelvin, "%.0f"), s.aperture, s.shutter, s.note, z.toString()};
            for (int i = 0; i < cells.length; i++) {
                if (i > 0) b.append(',');
                b.append(quote(cells[i]));
            }
            b.append('\n');
        }
        return b.toString();
    }

    private static String num(double v, String f) {
        return Double.isNaN(v) ? "" : String.format(Locale.US, f, v);
    }

    private static String quote(String s) {
        if (s == null) return "";
        if (s.indexOf(',') < 0 && s.indexOf('"') < 0 && s.indexOf('\n') < 0) return s;
        return '"' + s.replace("\"", "\"\"") + '"';
    }

    private static void putNumber(JSONObject o, String key, double v) throws JSONException {
        if (!Double.isNaN(v) && !Double.isInfinite(v)) o.put(key, v);
    }
}
