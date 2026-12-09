package io.github.fwlightless.filmmeter;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.RectF;
import android.graphics.SurfaceTexture;
import android.graphics.Typeface;
import android.os.Bundle;
import android.text.InputType;
import android.util.DisplayMetrics;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.TextureView;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.List;
import java.util.Locale;

public class MainActivity extends Activity implements MeterEngine.Listener, TextureView.SurfaceTextureListener {
    private static final int REQUEST_CAMERA = 1;
    private static final int AMBER = Color.rgb(255, 196, 0);
    private static final int GREY = Color.rgb(150, 150, 150);

    // Indexes match MeterEngine.METER_*.
    private static final String[] REGION_NAMES = {"单点", "中央重点", "全画面平均", "矩阵（评价）", "高光优先", "多点",
            "自动分区"};
    private static final String[] REGION_DESCRIPTIONS = {
            "点按取景画面测一小块区域，并把它放在中间灰。",
            "高斯加权的平均亮度，偏重画面中央三分之一。",
            "整个画面的无加权平均亮度。",
            "5×5 分区，剔除比中位数亮或暗 2.5 档以上的分区，再去掉余下最亮和最暗各两个，取其余平均。",
            "按第 95 百分位的高光曝光，把它放在中间灰以上 2 档，保留明亮细节（适合反转片）。",
            "点按放置最多 5 个测光点，再点一下删除。读数取各点平均，并显示亮度范围（SBR）和每个点的位置。",
            "在 9×9 亮度网格中自动把三个点放在最暗、中间调和最亮的格子上，给出同样的 SBR 读数，无需点按。"};
    /** Slide film keeps detail roughly this many stops either side of mid-grey. */
    private static final double SLIDE_LATITUDE = 2.5;
    private static final int RED = Color.rgb(255, 80, 70);
    private static final float SPOT_HALF_WIDTH = 0.05f;
    private static final String[] FLICKER_NAMES = {"防频闪 60Hz", "防频闪 50Hz", "防频闪 关"};
    private static final double[] FLICKER_HALF_PERIOD = {1.0 / 120, 1.0 / 100, 0};
    private static final double[] EQUIV_APERTURES = {1.4, 2, 2.8, 4, 5.6, 8, 11, 16};

    private SharedPreferences prefs;
    private TextureView textureView;
    private SpotOverlay overlay;
    private TextView mainText, subText, evText, hintText, equivText, diagText, banner, secondLabel, secondValue;
    private TextView isoValue, compValue;
    private Button priorityButton, holdButton, regionButton, flickerButton, lensButton;

    private MeterEngine engine;
    private boolean resumed;
    private boolean surfaceReady;
    private List<String> cameraIds;

    // Settings
    private int isoIndex, apertureIndex, shutterIndex, compThirds, regionMode, flickerMode, cameraIndex;
    private boolean aperturePriority;
    private float spotX, spotY;

    // Engine state
    private String engineKey;
    private String engineLabel = "";
    private double phoneAperture = 1.8;
    private double reference = Double.NaN;
    private int fineSixths;
    private boolean calibrated;
    private MeterEngine.Reading lastReading;
    private boolean hold;
    private double heldEv = Double.NaN;
    private MeterEngine.Reading heldReading;
    private final java.util.ArrayList<float[]> multiPoints = new java.util.ArrayList<>();

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        prefs = getSharedPreferences("meter", MODE_PRIVATE);
        isoIndex = prefs.getInt("iso", ExposureMath.isoIndexOf(100));
        apertureIndex = prefs.getInt("aperture", 9);
        shutterIndex = prefs.getInt("shutter", 21);
        compThirds = prefs.getInt("comp", 0);
        regionMode = Math.max(0, Math.min(REGION_NAMES.length - 1, prefs.getInt("region", 0)));
        flickerMode = prefs.getInt("flicker", 0);
        cameraIndex = prefs.getInt("camera", 0);
        aperturePriority = prefs.getBoolean("aperturePriority", true);
        spotX = prefs.getFloat("spotX", 0.5f);
        spotY = prefs.getFloat("spotY", 0.5f);
        for (String pair : prefs.getString("points", "").split(";")) {
            String[] xy = pair.split(",");
            if (xy.length != 2) continue;
            try {
                multiPoints.add(new float[]{Float.parseFloat(xy[0]), Float.parseFloat(xy[1])});
            } catch (NumberFormatException ignored) {
            }
        }
        buildUi();
        refreshControls();
        updateDisplay();
    }

    // ---------------------------------------------------------------------------------------------------------
    // UI construction

    private void buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.BLACK);
        root.setOnApplyWindowInsetsListener((v, insets) -> {
            android.graphics.Insets bars = insets.getInsets(WindowInsets.Type.systemBars());
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom);
            return WindowInsets.CONSUMED;
        });

        DisplayMetrics dm = getResources().getDisplayMetrics();
        int previewHeight = (int) Math.min(dm.widthPixels * 4f / 3f, dm.heightPixels * 0.42f);
        int previewWidth = previewHeight * 3 / 4;

        FrameLayout previewFrame = new FrameLayout(this);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(previewWidth, previewHeight,
                Gravity.CENTER_HORIZONTAL);
        textureView = new TextureView(this);
        textureView.setSurfaceTextureListener(this);
        previewFrame.addView(textureView, lp);
        overlay = new SpotOverlay(this);
        overlay.setListener(this::onSpotMoved);
        previewFrame.addView(overlay, new FrameLayout.LayoutParams(lp));
        root.addView(previewFrame, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, previewHeight));

        banner = text(13, Color.BLACK);
        banner.setBackgroundColor(AMBER);
        banner.setPadding(dp(8), dp(4), dp(8), dp(4));
        banner.setText("未校准：读数仅供参考，请先点「校准」");
        banner.setOnClickListener(v -> showCalibrationDialog());
        root.addView(banner);

        ScrollView scroll = new ScrollView(this);
        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(dp(14), dp(6), dp(14), dp(14));
        scroll.addView(panel);
        root.addView(scroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        mainText = text(56, AMBER);
        mainText.setTypeface(Typeface.DEFAULT_BOLD);
        mainText.setGravity(Gravity.CENTER);
        panel.addView(mainText);
        subText = text(15, Color.WHITE);
        subText.setGravity(Gravity.CENTER);
        panel.addView(subText);
        evText = text(17, Color.WHITE);
        evText.setGravity(Gravity.CENTER);
        panel.addView(evText);
        hintText = text(14, AMBER);
        hintText.setGravity(Gravity.CENTER);
        panel.addView(hintText);

        LinearLayout row = hrow();
        priorityButton = button("", v -> {
            aperturePriority = !aperturePriority;
            save();
            refreshControls();
            updateDisplay();
        });
        holdButton = button("锁定读数", v -> toggleHold());
        row.addView(priorityButton, weight());
        row.addView(holdButton, weight());
        panel.addView(row);

        isoValue = stepper(panel, "胶卷 ISO", v -> {
            isoIndex = Math.max(0, isoIndex - 1);
            changed();
        }, v -> {
            isoIndex = Math.min(ExposureMath.ISO_VALUES.length - 1, isoIndex + 1);
            changed();
        });
        LinearLayout second = hrow();
        secondLabel = text(16, Color.WHITE);
        second.addView(secondLabel, new LinearLayout.LayoutParams(dp(96), ViewGroup.LayoutParams.WRAP_CONTENT));
        second.addView(button("−", v -> stepSecond(-1)), weight());
        secondValue = text(20, Color.WHITE);
        secondValue.setGravity(Gravity.CENTER);
        second.addView(secondValue, weight());
        second.addView(button("+", v -> stepSecond(1)), weight());
        panel.addView(second);
        compValue = stepper(panel, "曝光补偿", v -> {
            compThirds = Math.max(-9, compThirds - 1);
            changed();
        }, v -> {
            compThirds = Math.min(9, compThirds + 1);
            changed();
        });

        LinearLayout row2 = hrow();
        regionButton = button("", v -> showMeteringModeDialog());
        flickerButton = button("", v -> {
            flickerMode = (flickerMode + 1) % FLICKER_NAMES.length;
            save();
            if (engine != null) engine.setFlickerHalfPeriod(FLICKER_HALF_PERIOD[flickerMode]);
            refreshControls();
        });
        row2.addView(regionButton, weight());
        row2.addView(flickerButton, weight());
        panel.addView(row2);

        LinearLayout row3 = hrow();
        lensButton = button("", v -> switchCamera());
        row3.addView(lensButton, weight());
        row3.addView(button("校准", v -> showCalibrationDialog()), weight());
        panel.addView(row3);

        TextView equivTitle = text(13, GREY);
        equivTitle.setText("等效组合");
        equivTitle.setPadding(0, dp(10), 0, 0);
        panel.addView(equivTitle);
        equivText = text(15, Color.WHITE);
        equivText.setTypeface(Typeface.MONOSPACE);
        panel.addView(equivText);
        diagText = text(12, GREY);
        diagText.setPadding(0, dp(10), 0, 0);
        panel.addView(diagText);
        TextView tip = text(12, GREY);
        tip.setText("单点模式下轻点预览可移动测光点；多点模式下轻点添加或删除测光点；音量下键可锁定读数。"
                + "多点和自动分区按反转片宽容度 ±2.5 档标色：超出的点显示为红色。");
        panel.addView(tip);

        setContentView(root);
        applyRegion();
    }

    private TextView stepper(LinearLayout parent, String label, View.OnClickListener minus, View.OnClickListener plus) {
        LinearLayout r = hrow();
        TextView l = text(16, Color.WHITE);
        l.setText(label);
        r.addView(l, new LinearLayout.LayoutParams(dp(96), ViewGroup.LayoutParams.WRAP_CONTENT));
        r.addView(button("−", minus), weight());
        TextView value = text(20, Color.WHITE);
        value.setGravity(Gravity.CENTER);
        r.addView(value, weight());
        r.addView(button("+", plus), weight());
        parent.addView(r);
        return value;
    }

    private LinearLayout hrow() {
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(0, dp(3), 0, dp(3));
        return r;
    }

    private LinearLayout.LayoutParams weight() {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        p.setMargins(dp(3), 0, dp(3), 0);
        return p;
    }

    private TextView text(float sp, int color) {
        TextView t = new TextView(this);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(color);
        return t;
    }

    private Button button(String label, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(label);
        b.setAllCaps(false);
        b.setOnClickListener(l);
        return b;
    }

    private int dp(float v) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics()));
    }

    // ---------------------------------------------------------------------------------------------------------
    // Lifecycle and camera

    @Override
    protected void onResume() {
        super.onResume();
        resumed = true;
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.CAMERA}, REQUEST_CAMERA);
        } else {
            startEngineIfReady();
        }
    }

    @Override
    protected void onPause() {
        resumed = false;
        stopEngine();
        super.onPause();
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(requestCode, permissions, results);
        if (requestCode == REQUEST_CAMERA) {
            if (results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED) {
                startEngineIfReady();
            } else {
                diagText.setText("需要相机权限才能测光。");
            }
        }
    }

    private void startEngineIfReady() {
        if (!resumed || !surfaceReady || engine != null) return;
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) return;
        cameraIds = MeterEngine.backCameras(this);
        if (cameraIds.isEmpty()) {
            diagText.setText("没有找到支持手动曝光的后置摄像头。");
            return;
        }
        if (cameraIndex >= cameraIds.size()) cameraIndex = 0;
        refreshControls();
        engine = new MeterEngine(this, this);
        engine.setRegion(currentRegion());
        java.util.ArrayList<RectF> rects = new java.util.ArrayList<>();
        for (float[] p : multiPoints) rects.add(spotRect(p[0], p[1]));
        engine.setPoints(rects);
        engine.setMeteringMode(regionMode);
        engine.setFlickerHalfPeriod(FLICKER_HALF_PERIOD[flickerMode]);
        engine.open(cameraIds.get(cameraIndex), textureView.getSurfaceTexture());
    }

    private void stopEngine() {
        if (engine != null) {
            engine.close();
            engine = null;
        }
        engineKey = null;
        lastReading = null;
    }

    private void switchCamera() {
        if (cameraIds == null || cameraIds.size() < 2) {
            Toast.makeText(this, "只有一个可用的后置摄像头", Toast.LENGTH_SHORT).show();
            return;
        }
        cameraIndex = (cameraIndex + 1) % cameraIds.size();
        save();
        stopEngine();
        updateDisplay();
        startEngineIfReady();
    }

    @Override
    public void onSurfaceTextureAvailable(SurfaceTexture surface, int width, int height) {
        surfaceReady = true;
        startEngineIfReady();
    }

    @Override
    public void onSurfaceTextureSizeChanged(SurfaceTexture surface, int width, int height) {
    }

    @Override
    public boolean onSurfaceTextureDestroyed(SurfaceTexture surface) {
        surfaceReady = false;
        stopEngine();
        return true;
    }

    @Override
    public void onSurfaceTextureUpdated(SurfaceTexture surface) {
    }

    // ---------------------------------------------------------------------------------------------------------
    // Engine callbacks

    @Override
    public void onEngineReady(String cameraId, String key, String label, double aperture) {
        engineKey = key;
        engineLabel = label;
        phoneAperture = aperture;
        String refKey = "ref_" + key;
        calibrated = prefs.contains(refKey);
        reference = calibrated ? prefs.getFloat(refKey, 0f) : MeterEngine.defaultReference(key);
        fineSixths = prefs.getInt("fine_" + key, 0);
        if (engine != null) engine.setReference(reference);
        refreshControls();
        updateDisplay();
    }

    @Override
    public void onReading(MeterEngine.Reading reading) {
        lastReading = reading;
        updateDisplay();
    }

    @Override
    public void onCalibrationDone(boolean ok, double ref, double aeEv100, String message) {
        if (!ok) {
            new AlertDialog.Builder(this).setTitle("校准失败").setMessage(message).setPositiveButton("好", null).show();
            return;
        }
        fineSixths = 0;
        if (engineKey != null) prefs.edit().putInt("fine_" + engineKey, 0).apply();
        storeReference(ref);
        String note = String.format(Locale.CHINA, "已按系统自动曝光校准（当时 EV100 %.1f）。", aeEv100);
        if (aeEv100 < 9) {
            note += "\n\n当时光线偏暗，系统自动曝光在暗光下本身就有偏差。建议在白天户外重新校准，或用参考测光表校准。";
        }
        new AlertDialog.Builder(this).setTitle("校准完成").setMessage(note).setPositiveButton("好", null).show();
    }

    @Override
    public void onEngineError(String message) {
        diagText.setText(message);
    }

    // ---------------------------------------------------------------------------------------------------------
    // Display

    private double currentEv() {
        if (hold) return heldEv;
        if (lastReading == null || Double.isNaN(lastReading.ev100)) return Double.NaN;
        return lastReading.ev100 + fineSixths / 6.0;
    }

    private void updateDisplay() {
        double ev = currentEv();
        int iso = ExposureMath.ISO_VALUES[isoIndex];
        double comp = compThirds / 3.0;
        banner.setVisibility(calibrated ? View.GONE : View.VISIBLE);

        StringBuilder equiv = new StringBuilder();
        if (Double.isNaN(ev)) {
            mainText.setText("—");
            subText.setText(aperturePriority
                    ? "f/" + ExposureMath.APERTURE_NAMES[apertureIndex] + " · ISO " + iso
                    : ExposureMath.SHUTTER_NAMES[shutterIndex] + " · ISO " + iso);
            evText.setText(lastReading != null && lastReading.saturated ? "画面过亮，正在调整…" : "测光中…");
            hintText.setText("");
        } else {
            if (aperturePriority) {
                double n = ExposureMath.apertureValue(apertureIndex);
                double t = ExposureMath.shutterFor(ev, iso, n, comp);
                mainText.setText(ExposureMath.shutterName(t));
                subText.setText(String.format(Locale.US, "f/%s · ISO %d · 精确 %s",
                        ExposureMath.APERTURE_NAMES[apertureIndex], iso, exactSeconds(t)));
                hintText.setText(shutterHints(t));
            } else {
                double t = ExposureMath.shutterSeconds(shutterIndex);
                double n = ExposureMath.apertureFor(ev, iso, t, comp);
                mainText.setText("f/" + ExposureMath.apertureName(n));
                subText.setText(String.format(Locale.US, "%s · ISO %d · 精确 f/%.2f",
                        ExposureMath.SHUTTER_NAMES[shutterIndex], iso, n));
                hintText.setText(t > 1 ? "曝光超过 1 秒：请按胶卷说明补偿倒易律失效" : "");
            }
            String state;
            if (hold) state = "已锁定";
            else if (lastReading != null && lastReading.belowRange) state = "低于测量下限";
            else if (lastReading != null && lastReading.stable) state = "● 稳定";
            else state = "○ 测量中";
            evText.setText(String.format(Locale.US, "EV100 %.1f   ·   %s", ev, state));
            for (int i = 0; i < EQUIV_APERTURES.length; i++) {
                double t = ExposureMath.shutterFor(ev, iso, EQUIV_APERTURES[i], comp);
                equiv.append(String.format(Locale.US, "f/%-4s %-8s", ExposureMath.apertureName(EQUIV_APERTURES[i]),
                        ExposureMath.shutterName(t)));
                equiv.append(i % 2 == 1 ? "\n" : "   ");
            }
        }
        equivText.setText(equiv.toString().trim());
        if (pointMode()) {
            String pointSummary = pointSummary(ev, comp);
            if (pointSummary != null) hintText.setText(pointSummary);
            else if (regionMode == MeterEngine.METER_MULTI && multiPoints.isEmpty()) {
                evText.setText("点按预览添加测光点（最多 " + MeterEngine.MAX_POINTS + " 个）");
            }
        }
        refreshPointOverlay();

        StringBuilder diag = new StringBuilder();
        if (engineKey == null) {
            diag.append("正在打开相机…");
        } else {
            diag.append(String.format(Locale.US, "测光引擎 %s · 镜头 %s · 手机光圈 f/%.2f", engineLabel,
                    cameraIds != null && cameraIndex < cameraIds.size() ? cameraIds.get(cameraIndex) : "?",
                    phoneAperture));
            if (lastReading != null) {
                diag.append(String.format(Locale.US, "\n手机曝光 %s s · ISO %d · 信号 %.4f / 基准 %.4f",
                        exactSeconds(lastReading.phoneSeconds), lastReading.phoneIso, lastReading.signal,
                        lastReading.reference));
                if ("RAW".equals(engineLabel)) {
                    diag.append(lastReading.shadingCorrected ? " · 暗角已校正" : " · 无暗角数据");
                }
                if (lastReading.gainRaised) {
                    diag.append("\n光线极暗，手机已提高 ISO：这台手机高 ISO 下的增益可能不准，建议用参考表核对");
                }
            }
            if (fineSixths != 0) {
                diag.append(String.format(Locale.US, "\n微调 %+.2f 档", fineSixths / 6.0));
            }
        }
        diagText.setText(diag.toString());
    }

    private MeterEngine.Reading pointReading() {
        MeterEngine.Reading r = hold ? heldReading : lastReading;
        if (r == null || r.pointEv == null || r.pointEv.length == 0) return null;
        if (regionMode == MeterEngine.METER_MULTI && r.pointEv.length != multiPoints.size()) return null;
        if (regionMode == MeterEngine.METER_AUTO_ZONE && r.pointX == null) return null;
        return r;
    }

    /** Stops each point sits above (+) or below (-) mid-grey at the exposure being shown. */
    private double[] pointPlacements(double ev, double comp) {
        MeterEngine.Reading r = pointReading();
        if (r == null || Double.isNaN(ev)) return null;
        double[] rel = new double[r.pointEv.length];
        for (int i = 0; i < rel.length; i++) rel[i] = r.pointEv[i] + fineSixths / 6.0 - ev + comp;
        return rel;
    }

    private String pointLabel(int i) {
        if (regionMode == MeterEngine.METER_AUTO_ZONE) return new String[]{"暗", "中", "亮"}[Math.min(i, 2)];
        return String.valueOf(i + 1);
    }

    private String pointSummary(double ev, double comp) {
        double[] rel = pointPlacements(ev, comp);
        if (rel == null) return null;
        MeterEngine.Reading r = pointReading();
        StringBuilder sb = new StringBuilder();
        if (rel.length >= 2) {
            sb.append(String.format(Locale.US, "亮度范围 SBR %.1f 档（反转片约 %.0f 档）",
                    ExposureMath.brightnessRange(r.pointEv), SLIDE_LATITUDE * 2));
        }
        boolean over = false;
        boolean under = false;
        StringBuilder each = new StringBuilder();
        for (int i = 0; i < rel.length; i++) {
            if (each.length() > 0) each.append("   ");
            boolean below = r.pointBelowRange != null && i < r.pointBelowRange.length && r.pointBelowRange[i];
            each.append(pointLabel(i)).append(' ').append(below ? "≤" : "")
                    .append(String.format(Locale.US, "%+.1f", rel[i]));
            if (rel[i] > SLIDE_LATITUDE) over = true;
            if (rel[i] < -SLIDE_LATITUDE) under = true;
        }
        if (sb.length() > 0) sb.append('\n');
        sb.append(each);
        if (over) sb.append("\n高光点超过 +2.5 档，反转片上会死白");
        if (under) sb.append("\n暗部点低于 −2.5 档，反转片上会死黑");
        if (rel.length >= 2 && ExposureMath.brightnessRange(r.pointEv) > SLIDE_LATITUDE * 2) {
            sb.append("\n亮度范围超出反转片宽容度：需要取舍高光或暗部，或者补光");
        }
        return sb.toString();
    }

    private void refreshPointOverlay() {
        if (overlay == null) return;
        if (!pointMode()) {
            overlay.setPoints(new float[0], new float[0], new String[0], new int[0], SPOT_HALF_WIDTH);
            return;
        }
        double ev = currentEv();
        double[] rel = pointPlacements(ev, compThirds / 3.0);
        MeterEngine.Reading r = pointReading();
        float[] xs;
        float[] ys;
        if (regionMode == MeterEngine.METER_MULTI) {
            xs = new float[multiPoints.size()];
            ys = new float[multiPoints.size()];
            for (int i = 0; i < xs.length; i++) {
                xs[i] = multiPoints.get(i)[0];
                ys[i] = multiPoints.get(i)[1];
            }
        } else if (r != null) {
            xs = r.pointX;
            ys = r.pointY;
        } else {
            xs = new float[0];
            ys = new float[0];
        }
        String[] labels = new String[xs.length];
        int[] colors = new int[xs.length];
        for (int i = 0; i < xs.length; i++) {
            boolean known = rel != null && i < rel.length;
            labels[i] = pointLabel(i) + (known ? String.format(Locale.US, " %+.1f", rel[i]) : "");
            colors[i] = known && Math.abs(rel[i]) > SLIDE_LATITUDE ? RED : AMBER;
        }
        overlay.setPoints(xs, ys, labels, colors, SPOT_HALF_WIDTH);
    }

    private String shutterHints(double t) {
        StringBuilder sb = new StringBuilder();
        int[] hint = ExposureMath.fullStopHint(t);
        if (hint != null && hint[1] != 0) {
            sb.append("整档快门 ").append(ExposureMath.SHUTTER_NAMES[hint[0]]).append("：光圈")
                    .append(hint[1] > 0 ? "开大 " : "收小 ").append(thirdsText(Math.abs(hint[1])));
        }
        if (t > 1) {
            if (sb.length() > 0) sb.append("\n");
            sb.append("曝光超过 1 秒：请按胶卷说明补偿倒易律失效");
        }
        return sb.toString();
    }

    private static String thirdsText(int thirds) {
        switch (thirds) {
            case 1:
                return "1/3 档";
            case 2:
                return "2/3 档";
            default:
                return thirds / 3 + " 档";
        }
    }

    private static String exactSeconds(double t) {
        if (t >= 1) return String.format(Locale.US, "%.1fs", t);
        return String.format(Locale.US, "1/%.0f", 1.0 / t);
    }

    private void refreshControls() {
        isoValue.setText(String.valueOf(ExposureMath.ISO_VALUES[isoIndex]));
        compValue.setText(compThirds == 0 ? "0" : String.format(Locale.US, "%+d/3", compThirds));
        if (aperturePriority) {
            priorityButton.setText("光圈优先");
            secondLabel.setText("光圈");
            secondValue.setText("f/" + ExposureMath.APERTURE_NAMES[apertureIndex]);
        } else {
            priorityButton.setText("快门优先");
            secondLabel.setText("快门");
            secondValue.setText(ExposureMath.SHUTTER_NAMES[shutterIndex]);
        }
        regionButton.setText("测光：" + REGION_NAMES[regionMode]);
        flickerButton.setText(FLICKER_NAMES[flickerMode]);
        String id = cameraIds != null && cameraIndex < cameraIds.size() ? cameraIds.get(cameraIndex) : "?";
        lensButton.setText("镜头 " + id);
        holdButton.setText(hold ? "解除锁定" : "锁定读数");
    }

    private void stepSecond(int delta) {
        if (aperturePriority) {
            apertureIndex = Math.max(0, Math.min(ExposureMath.APERTURE_NAMES.length - 1, apertureIndex + delta));
        } else {
            shutterIndex = Math.max(0, Math.min(ExposureMath.SHUTTER_NAMES.length - 1, shutterIndex + delta));
        }
        changed();
    }

    private void changed() {
        save();
        refreshControls();
        updateDisplay();
    }

    private void toggleHold() {
        if (!hold) {
            double ev = currentEv();
            if (Double.isNaN(ev)) {
                Toast.makeText(this, "还没有读数", Toast.LENGTH_SHORT).show();
                return;
            }
            heldEv = ev;
            heldReading = lastReading;
            hold = true;
        } else {
            hold = false;
        }
        refreshControls();
        updateDisplay();
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (keyCode == KeyEvent.KEYCODE_VOLUME_DOWN) {
            if (event.getRepeatCount() == 0) toggleHold();
            return true;
        }
        return super.onKeyDown(keyCode, event);
    }

    // ---------------------------------------------------------------------------------------------------------
    // Metering region

    private boolean wholeFrame() {
        return regionMode != MeterEngine.METER_SPOT && regionMode != MeterEngine.METER_MULTI;
    }

    private boolean pointMode() {
        return regionMode == MeterEngine.METER_MULTI || regionMode == MeterEngine.METER_AUTO_ZONE;
    }

    private void showMeteringModeDialog() {
        CharSequence[] items = new CharSequence[REGION_NAMES.length];
        for (int i = 0; i < items.length; i++) {
            android.text.SpannableString item = new android.text.SpannableString(
                    REGION_NAMES[i] + "\n" + REGION_DESCRIPTIONS[i]);
            item.setSpan(new android.text.style.StyleSpan(Typeface.BOLD), 0, REGION_NAMES[i].length(), 0);
            item.setSpan(new android.text.style.RelativeSizeSpan(0.8f), REGION_NAMES[i].length() + 1,
                    item.length(), 0);
            items[i] = item;
        }
        new AlertDialog.Builder(this)
                .setTitle("测光模式")
                .setSingleChoiceItems(items, regionMode, (d, which) -> {
                    regionMode = which;
                    save();
                    applyRegion();
                    refreshControls();
                    d.dismiss();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void onSpotMoved(float x, float y) {
        if (regionMode == MeterEngine.METER_MULTI) {
            float aspect = 3f / 4f; // preview width / height
            for (int i = 0; i < multiPoints.size(); i++) {
                float[] p = multiPoints.get(i);
                float dx = p[0] - x;
                float dy = (p[1] - y) / aspect;
                if (dx * dx + dy * dy < 0.07f * 0.07f) {
                    multiPoints.remove(i);
                    save();
                    applyRegion();
                    updateDisplay();
                    return;
                }
            }
            if (multiPoints.size() >= MeterEngine.MAX_POINTS) {
                Toast.makeText(this, "最多 " + MeterEngine.MAX_POINTS + " 个点，点已有的点可删除", Toast.LENGTH_SHORT).show();
                return;
            }
            multiPoints.add(new float[]{x, y});
            save();
            applyRegion();
            updateDisplay();
            return;
        }
        if (wholeFrame()) return;
        spotX = x;
        spotY = y;
        save();
        applyRegion();
    }

    private RectF spotRect(float x, float y) {
        float hw = SPOT_HALF_WIDTH;
        float hh = hw * 3f / 4f; // the preview is 3:4, so this keeps the area square on screen
        float cx = Math.max(hw, Math.min(1f - hw, x));
        float cy = Math.max(hh, Math.min(1f - hh, y));
        return new RectF(cx - hw, cy - hh, cx + hw, cy + hh);
    }

    private RectF currentRegion() {
        if (wholeFrame()) return new RectF(0f, 0f, 1f, 1f);
        return spotRect(spotX, spotY);
    }

    private void applyRegion() {
        RectF r = currentRegion();
        overlay.setRegion(r, regionMode);
        java.util.ArrayList<RectF> rects = new java.util.ArrayList<>();
        for (float[] p : multiPoints) rects.add(spotRect(p[0], p[1]));
        if (engine != null) {
            engine.setRegion(r);
            engine.setPoints(rects);
            engine.setMeteringMode(regionMode);
        }
        refreshPointOverlay();
    }

    // ---------------------------------------------------------------------------------------------------------
    // Calibration

    private void showCalibrationDialog() {
        if (engineKey == null) {
            Toast.makeText(this, "相机还没准备好", Toast.LENGTH_SHORT).show();
            return;
        }
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(8), dp(20), dp(8));

        TextView intro = new TextView(this);
        intro.setText("方法一（推荐）：用测光点对准你的参考测光表测过的同一区域，等读数稳定后，"
                + "填入参考表给出的正确曝光，点「用参考读数校准」。\n\n"
                + "方法二：白天户外光线充足时，对准均匀的灰卡或墙面，点「日光自动校准」。"
                + "系统自动曝光在亮光下是准的，可以借来定一次基准。\n\n"
                + "当前基准 " + String.format(Locale.US, "%.4f", reference)
                + (calibrated ? "（已校准）" : "（默认值）"));
        box.addView(intro);

        EditText isoField = field("ISO（例如 1600）", InputType.TYPE_CLASS_NUMBER);
        EditText apField = field("光圈（例如 1.8）", InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL);
        EditText shField = field("快门（例如 1/250 或 0.5）", InputType.TYPE_CLASS_TEXT);
        isoField.setText(prefs.getString("calIso", ""));
        apField.setText(prefs.getString("calAp", ""));
        shField.setText(prefs.getString("calSh", ""));
        box.addView(isoField);
        box.addView(apField);
        box.addView(shField);

        LinearLayout fineRow = hrow();
        TextView fineLabel = new TextView(this);
        fineLabel.setText("微调");
        TextView fineValue = new TextView(this);
        fineValue.setGravity(Gravity.CENTER);
        Runnable showFine = () -> fineValue.setText(String.format(Locale.US, "%+.2f 档", fineSixths / 6.0));
        showFine.run();
        fineRow.addView(fineLabel, new LinearLayout.LayoutParams(dp(56), ViewGroup.LayoutParams.WRAP_CONTENT));
        fineRow.addView(button("−", v -> {
            fineSixths = Math.max(-12, fineSixths - 1);
            prefs.edit().putInt("fine_" + engineKey, fineSixths).apply();
            showFine.run();
            updateDisplay();
        }), weight());
        fineRow.addView(fineValue, weight());
        fineRow.addView(button("+", v -> {
            fineSixths = Math.min(12, fineSixths + 1);
            prefs.edit().putInt("fine_" + engineKey, fineSixths).apply();
            showFine.run();
            updateDisplay();
        }), weight());
        box.addView(fineRow);

        Button reset = button("恢复默认基准", null);
        box.addView(reset);

        ScrollView scroll = new ScrollView(this);
        scroll.addView(box);
        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle("校准")
                .setView(scroll)
                .setPositiveButton("用参考读数校准", null)
                .setNeutralButton("日光自动校准", null)
                .setNegativeButton("关闭", null)
                .create();
        dialog.setOnShowListener(d -> {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
                if (calibrateFromReference(isoField.getText().toString(), apField.getText().toString(),
                        shField.getText().toString())) {
                    dialog.dismiss();
                }
            });
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(v -> {
                if (engine != null) {
                    engine.startAutoExposureCalibration();
                    Toast.makeText(this, "保持对准，约 3 秒…", Toast.LENGTH_LONG).show();
                }
                dialog.dismiss();
            });
            reset.setOnClickListener(v -> {
                prefs.edit().remove("ref_" + engineKey).remove("fine_" + engineKey).apply();
                calibrated = false;
                fineSixths = 0;
                reference = MeterEngine.defaultReference(engineKey);
                if (engine != null) engine.setReference(reference);
                updateDisplay();
                dialog.dismiss();
            });
        });
        dialog.show();
    }

    private EditText field(String hint, int type) {
        EditText e = new EditText(this);
        e.setHint(hint);
        e.setInputType(type);
        e.setSingleLine(true);
        return e;
    }

    private boolean calibrateFromReference(String isoText, String apText, String shutterText) {
        double iso, n;
        try {
            iso = Double.parseDouble(isoText.trim());
            n = Double.parseDouble(apText.trim());
        } catch (NumberFormatException e) {
            Toast.makeText(this, "请填写 ISO 和光圈", Toast.LENGTH_SHORT).show();
            return false;
        }
        double t = ExposureMath.parseShutter(shutterText);
        if (!(iso > 0) || !(n > 0) || !(t > 0)) {
            Toast.makeText(this, "快门格式例如 1/250 或 0.5", Toast.LENGTH_SHORT).show();
            return false;
        }
        if (lastReading == null || Double.isNaN(lastReading.ev100) || !lastReading.stable) {
            Toast.makeText(this, "请先对准参考区域，等读数显示「稳定」", Toast.LENGTH_LONG).show();
            return false;
        }
        double truth = ExposureMath.exposureEv100(n, t, iso);
        double newRef = ExposureMath.recalibratedReference(reference, lastReading.ev100, truth);
        prefs.edit().putString("calIso", isoText.trim()).putString("calAp", apText.trim())
                .putString("calSh", shutterText.trim()).apply();
        fineSixths = 0;
        prefs.edit().putInt("fine_" + engineKey, 0).apply();
        storeReference(newRef);
        Toast.makeText(this, String.format(Locale.CHINA, "已校准：EV100 %.1f", truth), Toast.LENGTH_SHORT).show();
        return true;
    }

    private void storeReference(double ref) {
        reference = ref;
        calibrated = true;
        if (engineKey != null) prefs.edit().putFloat("ref_" + engineKey, (float) ref).apply();
        if (engine != null) engine.setReference(ref);
        updateDisplay();
    }

    private void save() {
        prefs.edit()
                .putInt("iso", isoIndex)
                .putInt("aperture", apertureIndex)
                .putInt("shutter", shutterIndex)
                .putInt("comp", compThirds)
                .putInt("region", regionMode)
                .putInt("flicker", flickerMode)
                .putInt("camera", cameraIndex)
                .putBoolean("aperturePriority", aperturePriority)
                .putFloat("spotX", spotX)
                .putFloat("spotY", spotY)
                .putString("points", pointsString())
                .apply();
    }

    private String pointsString() {
        StringBuilder sb = new StringBuilder();
        for (float[] p : multiPoints) {
            if (sb.length() > 0) sb.append(';');
            sb.append(p[0]).append(',').append(p[1]);
        }
        return sb.toString();
    }
}
