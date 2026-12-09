package io.github.fwlightless.filmmeter;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.Outline;
import android.graphics.RectF;
import android.graphics.SurfaceTexture;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Bundle;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.TextureView;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.widget.ArrayAdapter;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONException;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

public class MainActivity extends Activity implements MeterEngine.Listener, TextureView.SurfaceTextureListener {
    private static final int REQUEST_CAMERA = 1;

    private static final int DARK = Color.rgb(32, 32, 34);
    private static final int LIGHT = Color.rgb(230, 230, 230);
    private static final int INK = Color.rgb(24, 24, 24);
    private static final int MUTED_INK = Color.rgb(110, 110, 110);
    private static final int ACCENT = Color.rgb(222, 184, 150);
    private static final int AMBER = Color.rgb(255, 196, 0);
    private static final int RED = Color.rgb(255, 90, 80);
    /** Share of the scale's width taken by the light shutter column. */
    private static final float SCALE_SPLIT = 0.55f;

    // Indexes match MeterEngine.METER_*.
    private static final String[] MODE_NAMES = {"单点", "中央重点", "全画面平均", "矩阵（评价）", "高光优先", "多点",
            "自动分区"};
    private static final String[] MODE_DESCRIPTIONS = {
            "点按取景画面测一小块区域，并把它放在中间灰。",
            "高斯加权的平均亮度，偏重画面中央三分之一。",
            "整个画面的无加权平均亮度。",
            "5×5 分区，剔除比中位数亮或暗 2.5 档以上的分区，再去掉余下最亮和最暗各两个，取其余平均。",
            "按第 95 百分位的高光曝光，把它放在中间灰以上 2 档，保留明亮细节（适合反转片）。",
            "点按放置最多 5 个测光点，再点一下删除。读数取各点平均，并显示亮度范围（SBR）和每个点的位置。",
            "在 9×9 亮度网格中自动把三个点放在最暗、中间调和最亮的格子上，给出同样的 SBR 读数，无需点按。"};
    private static final String[] MODE_SHORT = {"单点", "中央", "平均", "矩阵", "高光", "多点", "自动分区"};
    private static final String[] FILTER_SHORT = {"无", "ND2", "ND4", "ND8", "ND16", "ND64", "ND1000", "CPL", "黄",
            "橙", "红", "绿", "80A", "85B", "81A"};
    private static final String[] FLICKER_NAMES = {"60Hz（北美）", "50Hz", "关"};
    private static final double[] FLICKER_HALF_PERIOD = {1.0 / 120, 1.0 / 100, 0};
    private static final String[] FILTER_NAMES = {"无", "ND2（1 档）", "ND4（2 档）", "ND8（3 档）", "ND16（4 档）",
            "ND64（6 档）", "ND1000（10 档）", "偏振镜（约 1.5 档）", "黄色（1 档）", "橙色（2 档）", "红色 25（3 档）",
            "绿色（2 档）", "80A 蓝色（2 档）", "85B 琥珀（⅔ 档）", "81A 暖色（⅓ 档）"};
    private static final double[] FILTER_STOPS = {0, 1, 2, 3, 4, 6, 10, 1.5, 1, 2, 3, 2, 2, 2.0 / 3, 1.0 / 3};
    private static final String[] STEP_NAMES = {"整档", "半档", "1/3 档"};
    private static final double SLIDE_LATITUDE = 2.5;
    private static final float SPOT_HALF_WIDTH = 0.05f;

    private SharedPreferences prefs;

    // Views
    private TextureView textureView;
    private SpotOverlay overlay;
    private LinearLayout scaleRows;
    private TextView profileChip, filmChip, focalText, modeText, orientationText, evValue, statusText;
    private android.widget.NumberPicker isoWheel, compWheel, filterWheel;
    private boolean[] scaleFlags = {false, false};

    // Camera
    private MeterEngine engine;
    private boolean resumed;
    private boolean surfaceReady;
    private List<String> cameraIds;

    // Settings
    private int modeIndex, flickerMode, cameraIndex, compThirds, filterIndex;
    private float spotX, spotY;
    private double focalEq;
    private boolean landscapeFrame;
    private boolean thirds;
    private boolean interLabels;
    private final ArrayList<float[]> multiPoints = new ArrayList<>();
    private List<CameraProfile> profiles = new ArrayList<>();
    private final List<Film> customFilms = new ArrayList<>();
    private String activeProfileId;
    private String looseFilmId;
    private int looseIso;

    // Engine state
    private String engineKey;
    private String engineLabel = "";
    private double phoneAperture = 1.8;
    private double phoneEq = 24;
    private double reference = Double.NaN;
    private int fineSixths;
    private boolean calibrated;
    private MeterEngine.Reading lastReading;
    private boolean hold;
    private double heldEv = Double.NaN;
    private MeterEngine.Reading heldReading;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        prefs = getSharedPreferences("meter", MODE_PRIVATE);
        loadSettings();
        buildUi();
        applyZoomAndRegions();
        refreshAll();
    }

    // =========================================================================================================
    // Settings

    private void loadSettings() {
        modeIndex = clampInt(prefs.getInt("region", 0), 0, MODE_NAMES.length - 1);
        flickerMode = clampInt(prefs.getInt("flicker", 0), 0, FLICKER_NAMES.length - 1);
        cameraIndex = prefs.getInt("camera", 0);
        compThirds = prefs.getInt("comp", 0);
        filterIndex = clampInt(prefs.getInt("filter", 0), 0, FILTER_NAMES.length - 1);
        spotX = prefs.getFloat("spotX", 0.5f);
        spotY = prefs.getFloat("spotY", 0.5f);
        focalEq = prefs.getFloat("focalEq", 0f);
        landscapeFrame = prefs.getBoolean("landscapeFrame", false);
        thirds = prefs.getBoolean("thirds", false);
        interLabels = prefs.getBoolean("interLabels", false);
        looseFilmId = prefs.getString("filmId", null);
        looseIso = prefs.getInt("isoValue", 0);
        if (looseIso <= 0) {
            int oldIndex = prefs.getInt("iso", -1);
            looseIso = oldIndex >= 0 && oldIndex < ExposureMath.ISO_VALUES.length ? ExposureMath.ISO_VALUES[oldIndex] : 100;
        }
        profiles = CameraProfile.listFromJson(prefs.getString("profiles", ""));
        activeProfileId = prefs.getString("activeProfile", null);
        customFilms.clear();
        try {
            JSONArray a = new JSONArray(prefs.getString("customFilms", "[]"));
            for (int i = 0; i < a.length(); i++) customFilms.add(Film.fromJson(a.getJSONObject(i)));
        } catch (JSONException ignored) {
        }
        for (String pair : prefs.getString("points", "").split(";")) {
            String[] xy = pair.split(",");
            if (xy.length != 2) continue;
            try {
                multiPoints.add(new float[]{Float.parseFloat(xy[0]), Float.parseFloat(xy[1])});
            } catch (NumberFormatException ignored) {
            }
        }
    }

    private void save() {
        StringBuilder points = new StringBuilder();
        for (float[] p : multiPoints) {
            if (points.length() > 0) points.append(';');
            points.append(p[0]).append(',').append(p[1]);
        }
        JSONArray films = new JSONArray();
        try {
            for (Film f : customFilms) films.put(f.toJson());
        } catch (JSONException ignored) {
        }
        prefs.edit()
                .putInt("region", modeIndex)
                .putInt("flicker", flickerMode)
                .putInt("camera", cameraIndex)
                .putInt("comp", compThirds)
                .putInt("filter", filterIndex)
                .putFloat("spotX", spotX)
                .putFloat("spotY", spotY)
                .putFloat("focalEq", (float) focalEq)
                .putBoolean("landscapeFrame", landscapeFrame)
                .putBoolean("thirds", thirds)
                .putBoolean("interLabels", interLabels)
                .putString("filmId", looseFilmId)
                .putInt("isoValue", looseIso)
                .putString("profiles", CameraProfile.listToJson(profiles))
                .putString("activeProfile", activeProfileId)
                .putString("customFilms", films.toString())
                .putString("points", points.toString())
                .apply();
    }

    private CameraProfile activeProfile() {
        if (activeProfileId == null) return null;
        for (CameraProfile p : profiles) if (p.id.equals(activeProfileId)) return p;
        return null;
    }

    private Film currentFilm() {
        CameraProfile p = activeProfile();
        return Film.byId(p != null ? p.filmId : looseFilmId, customFilms);
    }

    private int currentIso() {
        CameraProfile p = activeProfile();
        return p != null ? p.iso : looseIso;
    }

    private void setFilm(Film film) {
        CameraProfile p = activeProfile();
        String id = film != null ? film.id : null;
        if (p != null) {
            p.filmId = id;
            if (film != null) p.iso = film.iso;
        } else {
            looseFilmId = id;
            if (film != null) looseIso = film.iso;
        }
        save();
        refreshAll();
    }

    private void setIso(int iso) {
        CameraProfile p = activeProfile();
        if (p != null) p.iso = iso;
        else looseIso = iso;
        save();
        refreshAll();
    }

    // =========================================================================================================
    // UI construction

    private void buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.HORIZONTAL);
        root.setBackgroundColor(DARK);
        root.setOnApplyWindowInsetsListener((v, insets) -> {
            android.graphics.Insets bars = insets.getInsets(WindowInsets.Type.systemBars());
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom);
            return WindowInsets.CONSUMED;
        });

        // ---- Left: shutter / aperture scale, fixed to the screen height
        scaleRows = new LinearLayout(this);
        scaleRows.setOrientation(LinearLayout.VERTICAL);
        scaleRows.setPadding(0, dp(16), 0, dp(16));
        scaleRows.setBackground(splitBackground());
        root.addView(scaleRows, new LinearLayout.LayoutParams(dp(128), ViewGroup.LayoutParams.MATCH_PARENT));

        // ---- Right: chips, preview, controls, measure, wheels
        LinearLayout right = new LinearLayout(this);
        right.setOrientation(LinearLayout.VERTICAL);
        right.setPadding(dp(12), dp(10), dp(12), dp(10));
        root.addView(right, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));

        LinearLayout chips = new LinearLayout(this);
        chips.setOrientation(LinearLayout.HORIZONTAL);
        profileChip = chip(v -> showProfiles());
        filmChip = chip(v -> showFilmPicker());
        TextView settings = chip(v -> showSettings());
        settings.setText("⚙");
        chips.addView(profileChip, chipParams(1f));
        chips.addView(filmChip, chipParams(1f));
        chips.addView(settings, chipParams(0f));
        right.addView(chips);

        LinearLayout viewer = new LinearLayout(this);
        viewer.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable viewerBg = new GradientDrawable();
        viewerBg.setColor(LIGHT);
        viewerBg.setCornerRadius(dp(28));
        viewer.setBackground(viewerBg);
        viewer.setClipToOutline(true);
        viewer.setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View view, Outline outline) {
                outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), dp(28));
            }
        });
        LinearLayout.LayoutParams viewerParams = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        viewerParams.setMargins(0, dp(10), 0, dp(10));
        right.addView(viewer, viewerParams);

        AspectFrame preview = new AspectFrame(this);
        preview.setBackgroundColor(Color.BLACK);
        textureView = new TextureView(this);
        textureView.setSurfaceTextureListener(this);
        preview.addView(textureView, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        overlay = new SpotOverlay(this);
        overlay.setListener(this::onSpotTapped);
        preview.addView(overlay, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        preview.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, orr, ob) -> applyZoomAndRegions());
        viewer.addView(preview);

        LinearLayout tools = new LinearLayout(this);
        tools.setOrientation(LinearLayout.HORIZONTAL);
        tools.setGravity(Gravity.CENTER_VERTICAL);
        tools.setPadding(dp(14), dp(6), dp(8), dp(6));
        focalText = tool(v -> cycleFocal());
        modeText = tool(v -> cycleMode());
        modeText.setOnLongClickListener(v -> {
            showModePage();
            return true;
        });
        orientationText = tool(v -> {
            landscapeFrame = !landscapeFrame;
            save();
            applyZoomAndRegions();
            refreshAll();
        });
        tools.addView(focalText, new LinearLayout.LayoutParams(0, dp(40), 1.2f));
        tools.addView(modeText, new LinearLayout.LayoutParams(0, dp(40), 1f));
        tools.addView(orientationText, new LinearLayout.LayoutParams(dp(44), dp(40)));
        viewer.addView(tools);

        LinearLayout measure = new LinearLayout(this);
        measure.setOrientation(LinearLayout.VERTICAL);
        measure.setGravity(Gravity.CENTER);
        measure.setPadding(dp(12), dp(4), dp(12), dp(10));
        measure.setBackground(new RippleDrawable(ColorStateList.valueOf(Color.argb(40, 0, 0, 0)), null,
                new android.graphics.drawable.ColorDrawable(Color.WHITE)));
        measure.setOnClickListener(v -> toggleHold());
        evValue = new TextView(this);
        evValue.setTextColor(INK);
        evValue.setTextSize(TypedValue.COMPLEX_UNIT_SP, 40);
        evValue.setGravity(Gravity.CENTER);
        evValue.setSingleLine(true);
        statusText = new TextView(this);
        statusText.setTextColor(MUTED_INK);
        statusText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        statusText.setGravity(Gravity.CENTER);
        statusText.setMaxLines(3);
        measure.addView(evValue);
        measure.addView(statusText);
        viewer.addView(measure, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        LinearLayout wheels = new LinearLayout(this);
        wheels.setOrientation(LinearLayout.HORIZONTAL);
        GradientDrawable wheelsBg = new GradientDrawable();
        wheelsBg.setColor(Color.WHITE);
        wheelsBg.setCornerRadius(dp(28));
        wheels.setBackground(wheelsBg);
        wheels.setPadding(dp(6), 0, dp(6), 0);
        String[] isoNames = new String[ExposureMath.ISO_VALUES.length];
        for (int i = 0; i < isoNames.length; i++) isoNames[i] = String.valueOf(ExposureMath.ISO_VALUES[i]);
        String[] compNames = new String[19];
        for (int i = 0; i < compNames.length; i++) {
            String tag = ExposureMath.stopTag((i - 9) / 3.0);
            compNames[i] = tag.isEmpty() ? "0" : tag;
        }
        isoWheel = wheel(isoNames, (p, o, n) -> setIso(ExposureMath.ISO_VALUES[n]));
        compWheel = wheel(compNames, (p, o, n) -> {
            compThirds = n - 9;
            save();
            refreshReading();
        });
        filterWheel = wheel(FILTER_SHORT, (p, o, n) -> {
            filterIndex = n;
            save();
            refreshReading();
        });
        wheels.addView(wheelColumn(isoWheel, "ISO"), new LinearLayout.LayoutParams(0, dp(150), 1f));
        wheels.addView(wheelColumn(compWheel, "补偿"), new LinearLayout.LayoutParams(0, dp(150), 1f));
        wheels.addView(wheelColumn(filterWheel, "滤镜"), new LinearLayout.LayoutParams(0, dp(150), 1f));
        right.addView(wheels, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));

        setContentView(root);
    }

    /** Light shutter column on the left, dark aperture column on the right. */
    private android.graphics.drawable.Drawable splitBackground() {
        return new android.graphics.drawable.Drawable() {
            private final android.graphics.Paint light = new android.graphics.Paint();

            {
                light.setColor(LIGHT);
            }

            @Override
            public void draw(android.graphics.Canvas c) {
                android.graphics.Rect b = getBounds();
                c.drawColor(DARK);
                c.drawRect(b.left, b.top, b.left + b.width() * SCALE_SPLIT, b.bottom, light);
            }

            @Override
            public void setAlpha(int alpha) {
            }

            @Override
            public void setColorFilter(android.graphics.ColorFilter f) {
            }

            @Override
            public int getOpacity() {
                return android.graphics.PixelFormat.OPAQUE;
            }
        };
    }

    /** A frame whose height is 4/3 of its width (the phone sensor in portrait). */
    private static final class AspectFrame extends FrameLayout {
        AspectFrame(Context c) {
            super(c);
        }

        @Override
        protected void onMeasure(int widthSpec, int heightSpec) {
            int w = MeasureSpec.getSize(widthSpec);
            int h = w * 4 / 3;
            super.onMeasure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY));
        }
    }

    private TextView chip(View.OnClickListener l) {
        TextView t = new TextView(this);
        t.setTextColor(Color.WHITE);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        t.setGravity(Gravity.CENTER);
        t.setSingleLine(true);
        t.setEllipsize(android.text.TextUtils.TruncateAt.END);
        t.setPadding(dp(14), 0, dp(14), 0);
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(Color.rgb(14, 14, 15));
        shape.setCornerRadius(dp(24));
        t.setBackground(new RippleDrawable(ColorStateList.valueOf(Color.argb(60, 255, 255, 255)), shape, null));
        t.setOnClickListener(l);
        return t;
    }

    private LinearLayout.LayoutParams chipParams(float weight) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(
                weight > 0 ? 0 : dp(48), dp(48), weight);
        p.setMargins(dp(3), 0, dp(3), 0);
        return p;
    }

    private TextView tool(View.OnClickListener l) {
        TextView t = new TextView(this);
        t.setTextColor(INK);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        t.setGravity(Gravity.CENTER_VERTICAL);
        t.setSingleLine(true);
        t.setEllipsize(android.text.TextUtils.TruncateAt.END);
        t.setBackground(new RippleDrawable(ColorStateList.valueOf(Color.argb(40, 0, 0, 0)), null,
                new android.graphics.drawable.ColorDrawable(Color.WHITE)));
        t.setOnClickListener(l);
        return t;
    }

    private android.widget.NumberPicker wheel(String[] values, android.widget.NumberPicker.OnValueChangeListener l) {
        android.widget.NumberPicker np = new android.widget.NumberPicker(this);
        np.setMinValue(0);
        np.setMaxValue(values.length - 1);
        np.setDisplayedValues(values);
        np.setWrapSelectorWheel(false);
        np.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
        np.setTextColor(INK);
        np.setTextSize(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 20, getResources().getDisplayMetrics()));
        np.setSelectionDividerHeight(0);
        np.setOnValueChangedListener(l);
        return np;
    }

    private View wheelColumn(android.widget.NumberPicker picker, String name) {
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setGravity(Gravity.CENTER_HORIZONTAL);
        col.addView(picker, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, 0, 1f));
        TextView t = new TextView(this);
        t.setText(name);
        t.setTextColor(MUTED_INK);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        t.setPadding(0, 0, 0, dp(8));
        col.addView(t);
        return col;
    }

    private TextView label(String text, int color) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextColor(color);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        return t;
    }

    private int dp(float v) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics()));
    }

    private static int clampInt(int v, int lo, int hi) {
        return Math.max(lo, Math.min(hi, v));
    }

    // =========================================================================================================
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
            if (results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED) startEngineIfReady();
            else Toast.makeText(this, "需要相机权限才能测光", Toast.LENGTH_LONG).show();
        }
    }

    private void startEngineIfReady() {
        if (!resumed || !surfaceReady || engine != null) return;
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) return;
        cameraIds = MeterEngine.backCameras(this);
        if (cameraIds.isEmpty()) {
            Toast.makeText(this, "没有找到支持手动曝光的后置摄像头", Toast.LENGTH_LONG).show();
            return;
        }
        if (cameraIndex >= cameraIds.size()) cameraIndex = 0;
        engine = new MeterEngine(this, this);
        engine.setFlickerHalfPeriod(FLICKER_HALF_PERIOD[flickerMode]);
        sendRegions();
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

    @Override
    public void onSurfaceTextureAvailable(SurfaceTexture surface, int width, int height) {
        surfaceReady = true;
        applyZoomAndRegions();
        startEngineIfReady();
    }

    @Override
    public void onSurfaceTextureSizeChanged(SurfaceTexture surface, int width, int height) {
        applyZoomAndRegions();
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

    // =========================================================================================================
    // Engine callbacks

    @Override
    public void onEngineReady(String cameraId, String key, String label, double aperture, double equivalentFocal) {
        engineKey = key;
        engineLabel = label;
        phoneAperture = aperture;
        phoneEq = equivalentFocal;
        String refKey = "ref_" + key;
        calibrated = prefs.contains(refKey);
        reference = calibrated ? prefs.getFloat(refKey, 0f) : MeterEngine.defaultReference(key);
        fineSixths = prefs.getInt("fine_" + key, 0);
        if (engine != null) engine.setReference(reference);
        applyZoomAndRegions();
        refreshAll();
    }

    @Override
    public void onReading(MeterEngine.Reading reading) {
        lastReading = reading;
        refreshReading();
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
        Toast.makeText(this, message, Toast.LENGTH_LONG).show();
    }

    // =========================================================================================================
    // Focal length crop and metering regions

    /** 35 mm equivalent focal length the preview is framed for. */
    private double framingEq() {
        if (focalEq > 0) return focalEq;
        CameraProfile p = activeProfile();
        return p != null ? p.equivalentFocal() : phoneEq;
    }

    /** Film frame size as fractions of the phone's full frame (width, height), for the current lens and format. */
    private double[] frameFraction() {
        CameraProfile p = activeProfile();
        String format = p != null ? p.format : "135";
        double lensFocal = framingEq() * CameraProfile.diagonal(format) / CameraProfile.FULL_FRAME_DIAGONAL;
        double[] size = CameraProfile.frameSize(format);
        double w = landscapeFrame ? size[0] : size[1];
        double h = landscapeFrame ? size[1] : size[0];
        return ExposureMath.frameFraction(w, h, lensFocal, phoneEq);
    }

    /** How much the preview is magnified so the film frame nearly fills it. */
    private double zoom() {
        double[] f = frameFraction();
        return Math.max(1, Math.min(12, 0.94 / Math.max(f[0], f[1])));
    }

    /** True when the film lens sees more than the phone camera can show. */
    private boolean frameWiderThanPhone() {
        double[] f = frameFraction();
        return Math.max(f[0], f[1]) > 1.0;
    }

    /** The film frame in view coordinates. */
    private RectF frameView() {
        double[] f = frameFraction();
        double z = zoom();
        return clampUnit(new RectF((float) (0.5 - f[0] * z / 2), (float) (0.5 - f[1] * z / 2),
                (float) (0.5 + f[0] * z / 2), (float) (0.5 + f[1] * z / 2)));
    }

    /** The film frame in full-frame coordinates: the area whole-frame metering reads. */
    private RectF frameFull() {
        double[] f = frameFraction();
        return clampUnit(new RectF((float) (0.5 - f[0] / 2), (float) (0.5 - f[1] / 2),
                (float) (0.5 + f[0] / 2), (float) (0.5 + f[1] / 2)));
    }

    private static RectF clampUnit(RectF r) {
        return new RectF(Math.max(0f, r.left), Math.max(0f, r.top), Math.min(1f, r.right), Math.min(1f, r.bottom));
    }

    /** View coordinate (0..1) to full-frame coordinate. */
    private float toFrame(float v) {
        return (float) (0.5 + (v - 0.5) / zoom());
    }

    /** Full-frame coordinate to view coordinate. */
    private float toView(float v) {
        return (float) (0.5 + (v - 0.5) * zoom());
    }

    private RectF toFrame(RectF r) {
        return new RectF(toFrame(r.left), toFrame(r.top), toFrame(r.right), toFrame(r.bottom));
    }

    private void applyZoomAndRegions() {
        if (textureView != null && textureView.getWidth() > 0) {
            float z = (float) zoom();
            Matrix m = new Matrix();
            m.setScale(z, z, textureView.getWidth() / 2f, textureView.getHeight() / 2f);
            textureView.setTransform(m);
        }
        if (overlay != null) {
            overlay.setRegion(viewRegion(), modeIndex);
            overlay.setFrame(frameView(), thirds);
        }
        sendRegions();
        refreshFocal();
        refreshPointOverlay();
    }

    private boolean wholeFrame() {
        return modeIndex != MeterEngine.METER_SPOT && modeIndex != MeterEngine.METER_MULTI;
    }

    private boolean pointMode() {
        return modeIndex == MeterEngine.METER_MULTI || modeIndex == MeterEngine.METER_AUTO_ZONE;
    }

    private RectF spotRect(float x, float y) {
        float hw = SPOT_HALF_WIDTH;
        float hh = hw * 3f / 4f; // the preview is 3:4, so this keeps the area square on screen
        float cx = Math.max(hw, Math.min(1f - hw, x));
        float cy = Math.max(hh, Math.min(1f - hh, y));
        return new RectF(cx - hw, cy - hh, cx + hw, cy + hh);
    }

    /** Metering area in view coordinates. */
    private RectF viewRegion() {
        if (wholeFrame() || modeIndex == MeterEngine.METER_MULTI) return frameView();
        return spotRect(spotX, spotY);
    }

    private void sendRegions() {
        if (engine == null) return;
        engine.setFrameRegion(frameFull());
        engine.setRegion(toFrame(viewRegion()));
        ArrayList<RectF> rects = new ArrayList<>();
        for (float[] p : multiPoints) rects.add(toFrame(spotRect(p[0], p[1])));
        engine.setPoints(rects);
        engine.setMeteringMode(modeIndex);
    }

    private void onSpotTapped(float x, float y) {
        if (modeIndex == MeterEngine.METER_MULTI) {
            for (int i = 0; i < multiPoints.size(); i++) {
                float[] p = multiPoints.get(i);
                float dx = p[0] - x;
                float dy = (p[1] - y) * 4f / 3f;
                if (dx * dx + dy * dy < 0.07f * 0.07f) {
                    multiPoints.remove(i);
                    save();
                    applyZoomAndRegions();
                    refreshReading();
                    return;
                }
            }
            if (multiPoints.size() >= MeterEngine.MAX_POINTS) {
                Toast.makeText(this, "最多 " + MeterEngine.MAX_POINTS + " 个点，点已有的点可删除", Toast.LENGTH_SHORT).show();
                return;
            }
            multiPoints.add(new float[]{x, y});
            save();
            applyZoomAndRegions();
            refreshReading();
            return;
        }
        if (wholeFrame()) return;
        spotX = x;
        spotY = y;
        save();
        applyZoomAndRegions();
    }

    // =========================================================================================================
    // Display

    private double currentEv() {
        if (hold) return heldEv;
        if (lastReading == null || Double.isNaN(lastReading.ev100)) return Double.NaN;
        return lastReading.ev100 + fineSixths / 6.0;
    }

    private double totalCompStops() {
        return compThirds / 3.0 + FILTER_STOPS[filterIndex];
    }

    private void refreshAll() {
        CameraProfile p = activeProfile();
        profileChip.setText(p != null ? (p.body.isEmpty() ? p.title() : p.body) : "相机");
        Film film = currentFilm();
        filmChip.setText(film != null ? film.name : "胶卷");
        modeText.setText("▦ " + MODE_SHORT[modeIndex]);
        orientationText.setText(landscapeFrame ? "横" : "竖");
        orientationText.setGravity(Gravity.CENTER);
        isoWheel.setValue(nearestIsoIndex(currentIso()));
        compWheel.setValue(clampInt(compThirds + 9, 0, 18));
        filterWheel.setValue(filterIndex);
        refreshFocal();
        refreshReading();
    }

    private static int nearestIsoIndex(int iso) {
        int best = 0;
        for (int i = 0; i < ExposureMath.ISO_VALUES.length; i++) {
            if (Math.abs(ExposureMath.log2((double) ExposureMath.ISO_VALUES[i] / iso))
                    < Math.abs(ExposureMath.log2((double) ExposureMath.ISO_VALUES[best] / iso))) best = i;
        }
        return best;
    }

    /** Real focal length of the film lens the preview is framed for. */
    private double framingFocal() {
        CameraProfile p = activeProfile();
        String format = p != null ? p.format : "135";
        return framingEq() * CameraProfile.diagonal(format) / CameraProfile.FULL_FRAME_DIAGONAL;
    }

    private void refreshFocal() {
        if (focalText == null) return;
        CameraProfile p = activeProfile();
        String format = p != null ? p.format : "135";
        focalText.setText(String.format(Locale.US, "%s %.0fmm%s", format, framingFocal(),
                frameWiderThanPhone() ? " ⚠" : ""));
    }

    private void refreshReading() {
        if (scaleRows == null) return;
        double ev = currentEv();
        evValue.setText(Double.isNaN(ev) ? "—" : String.format(Locale.US, "EV %.1f", ev));
        buildScale(ev);
        refreshStatus(ev);
        refreshPointOverlay();
    }

    /** Fills the shutter / aperture scale for [ev]. */
    private void buildScale(double ev) {
        scaleRows.removeAllViews();
        CameraProfile p = activeProfile();
        Film film = currentFilm();
        int iso = currentIso();
        double comp = totalCompStops();
        ExposureMath.Scale apertures = ExposureMath.apertureScale(p != null ? p.apertureStep : ExposureMath.STEP_THIRD)
                .between(p != null ? p.maxAperture : 1.4, p != null ? p.minAperture : 22);
        ExposureMath.Scale shutters = ExposureMath.shutterScale(p != null ? p.shutterStep : ExposureMath.STEP_THIRD)
                .between(p != null ? p.fastest : 1.0 / 8000, p != null ? p.slowest : 60);
        boolean bulb = p == null || p.bulb;
        boolean anyCorrected = false;
        boolean anyUnsupported = false;
        for (int i = 0; i < apertures.size(); i++) {
            String shutterText = "";
            String tag = "";
            boolean boxed = false;
            if (!Double.isNaN(ev)) {
                double metered = ExposureMath.shutterFor(ev, iso, apertures.values[i], comp);
                Film.Correction c = film != null ? film.correct(metered) : new Film.Correction(metered, false, false);
                double actual = c.seconds;
                double fastest = shutters.values[0];
                double slowest = shutters.values[shutters.size() - 1];
                boolean usable = true;
                if (actual < fastest / Math.pow(2, 1.0 / 6)) {
                    usable = false;
                } else if (actual <= slowest * Math.pow(2, 1.0 / 6)) {
                    int k = shutters.nearest(actual);
                    shutterText = shortShutter(shutters.names[k]);
                    tag = ExposureMath.stopTag(ExposureMath.log2(shutters.values[k] / actual));
                } else if (bulb) {
                    shutterText = ExposureMath.formatDuration(actual).replace(" ", "");
                    boxed = true;
                } else {
                    usable = false;
                }
                if (usable && c.corrected) {
                    shutterText += "*";
                    anyCorrected = true;
                }
                if (usable && c.unsupported) {
                    shutterText += "!";
                    anyUnsupported = true;
                }
            }
            scaleRows.addView(scaleRow(shutterText, tag, boxed, apertures.names[i], apertures.full[i]));
        }
        scaleFlags = new boolean[]{anyCorrected, anyUnsupported};
    }

    /** "1/125" → "125", seconds keep their mark, as on a shutter dial. */
    private static String shortShutter(String name) {
        return name.startsWith("1/") ? name.substring(2) : name;
    }

    private View scaleRow(String shutter, String tag, boolean boxed, String aperture, boolean full) {
        boolean labelled = full || interLabels;
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        float size = full ? 20 : 13;

        LinearLayout left = new LinearLayout(this);
        left.setOrientation(LinearLayout.HORIZONTAL);
        left.setGravity(Gravity.CENTER_VERTICAL | Gravity.END);
        left.setPadding(0, 0, dp(8), 0);
        if (labelled && !shutter.isEmpty()) {
            TextView tagView = new TextView(this);
            tagView.setText(tag);
            tagView.setTextColor(Color.rgb(170, 90, 0));
            tagView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
            tagView.setPadding(0, 0, dp(2), 0);
            TextView s = new TextView(this);
            s.setText(shutter);
            s.setTextColor(INK);
            s.setTextSize(TypedValue.COMPLEX_UNIT_SP, boxed ? 13 : size);
            s.setSingleLine(true);
            s.setIncludeFontPadding(false);
            if (boxed) {
                GradientDrawable box = new GradientDrawable();
                box.setStroke(dp(1.5f), INK);
                box.setCornerRadius(dp(10));
                s.setBackground(box);
                s.setPadding(dp(6), dp(3), dp(6), dp(3));
            }
            left.addView(tagView);
            left.addView(s);
        }

        View dot = new View(this);
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.OVAL);
        d.setColor(Color.rgb(222, 196, 170));
        dot.setBackground(d);

        TextView a = new TextView(this);
        a.setText(labelled ? aperture : "");
        a.setTextColor(full ? Color.WHITE : Color.rgb(170, 170, 170));
        a.setTextSize(TypedValue.COMPLEX_UNIT_SP, size);
        a.setSingleLine(true);
        a.setIncludeFontPadding(false);
        a.setGravity(Gravity.CENTER_VERTICAL);
        a.setPadding(dp(8), 0, 0, 0);

        row.addView(left, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, SCALE_SPLIT));
        int dotSize = dp(full ? 8 : 6);
        LinearLayout.LayoutParams dotParams = new LinearLayout.LayoutParams(dotSize, dotSize);
        dotParams.setMargins(-dotSize / 2, 0, -dotSize / 2, 0);
        row.addView(dot, dotParams);
        row.addView(a, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f - SCALE_SPLIT));
        return row;
    }

    private void refreshStatus(double ev) {
        List<String> lines = new ArrayList<>();
        String points = pointSummary(ev, totalCompStops());
        if (points != null) lines.add(points);
        MeterEngine.Reading r = lastReading;
        if (hold) {
            lines.add("已锁定 · 点按解锁");
        } else if (r != null) {
            if (r.saturated) lines.add("画面过亮，正在调整");
            else if (r.belowRange) lines.add("光线低于测量下限");
            else if (!Double.isNaN(r.ev100)) lines.add(r.stable ? "点按锁定" : "测量中");
            if (r.gainRaised) lines.add("极暗：手机已提高 ISO，建议用参考表核对");
        } else if (Double.isNaN(ev) && modeIndex == MeterEngine.METER_MULTI && multiPoints.isEmpty()) {
            lines.add("点按取景画面添加测光点");
        }
        if (!calibrated && engineKey != null) lines.add("未校准：⚙ → 校准");
        if (scaleFlags[0]) lines.add("* 已按倒易律补偿");
        if (scaleFlags[1]) lines.add("! 超出胶卷的倒易律数据，点胶卷查看");
        statusText.setText(String.join("\n", lines.subList(0, Math.min(3, lines.size()))));
    }

    // ---- Multi-spot and auto-zone

    private MeterEngine.Reading pointReading() {
        MeterEngine.Reading r = hold ? heldReading : lastReading;
        if (r == null || r.pointEv == null || r.pointEv.length == 0) return null;
        if (modeIndex == MeterEngine.METER_MULTI && r.pointEv.length != multiPoints.size()) return null;
        if (modeIndex == MeterEngine.METER_AUTO_ZONE && r.pointX == null) return null;
        if (!pointMode()) return null;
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
        if (modeIndex == MeterEngine.METER_AUTO_ZONE) return new String[]{"暗", "中", "亮"}[Math.min(i, 2)];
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
        double[] rel = pointPlacements(currentEv(), totalCompStops());
        MeterEngine.Reading r = pointReading();
        float[] xs;
        float[] ys;
        if (modeIndex == MeterEngine.METER_MULTI) {
            xs = new float[multiPoints.size()];
            ys = new float[multiPoints.size()];
            for (int i = 0; i < xs.length; i++) {
                xs[i] = multiPoints.get(i)[0];
                ys[i] = multiPoints.get(i)[1];
            }
        } else if (r != null) {
            xs = new float[r.pointX.length];
            ys = new float[r.pointY.length];
            for (int i = 0; i < xs.length; i++) {
                xs[i] = toView(r.pointX[i]);
                ys[i] = toView(r.pointY[i]);
            }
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

    // ---- Hold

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
        refreshReading();
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (keyCode == KeyEvent.KEYCODE_VOLUME_DOWN) {
            if (event.getRepeatCount() == 0) toggleHold();
            return true;
        }
        return super.onKeyDown(keyCode, event);
    }

    // =========================================================================================================
    // Pages: complex settings open as full-screen pages; simple ones toggle with one tap.

    /** A full-screen page with a back arrow, a title and an optional action on the right. */
    private android.app.Dialog page(String title, View body, boolean scroll, String action, Runnable onAction) {
        android.app.Dialog d = new android.app.Dialog(this, android.R.style.Theme_DeviceDefault_NoActionBar);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(DARK);
        root.setOnApplyWindowInsetsListener((v, insets) -> {
            android.graphics.Insets bars = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.ime());
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom);
            return WindowInsets.CONSUMED;
        });
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(dp(8), dp(8), dp(16), dp(8));
        TextView back = new TextView(this);
        back.setText("←");
        back.setTextColor(Color.WHITE);
        back.setTextSize(TypedValue.COMPLEX_UNIT_SP, 26);
        back.setGravity(Gravity.CENTER);
        back.setOnClickListener(v -> d.dismiss());
        header.addView(back, new LinearLayout.LayoutParams(dp(52), dp(52)));
        TextView t = new TextView(this);
        t.setText(title);
        t.setTextColor(Color.WHITE);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 22);
        header.addView(t, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        if (action != null) {
            TextView a = new TextView(this);
            a.setText(action);
            a.setTextColor(ACCENT);
            a.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17);
            a.setPadding(dp(12), dp(10), dp(4), dp(10));
            a.setOnClickListener(v -> onAction.run());
            header.addView(a);
        }
        root.addView(header);
        if (scroll) {
            ScrollView sv = new ScrollView(this);
            sv.addView(body);
            root.addView(sv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        } else {
            root.addView(body, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        }
        d.setContentView(root);
        if (d.getWindow() != null) {
            d.getWindow().setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
            d.getWindow().setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(DARK));
        }
        d.show();
        return d;
    }

    private LinearLayout pageBody() {
        LinearLayout b = new LinearLayout(this);
        b.setOrientation(LinearLayout.VERTICAL);
        b.setPadding(dp(20), dp(4), dp(20), dp(24));
        return b;
    }

    /** A tappable row: title on the left, value on the right, optional detail line below. */
    private LinearLayout pageRow(String title, String value, String detail, View.OnClickListener l) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.VERTICAL);
        row.setPadding(dp(4), dp(14), dp(4), dp(14));
        if (l != null) {
            row.setBackground(new RippleDrawable(ColorStateList.valueOf(Color.argb(50, 255, 255, 255)), null,
                    new android.graphics.drawable.ColorDrawable(Color.WHITE)));
            row.setOnClickListener(l);
        }
        LinearLayout line = new LinearLayout(this);
        line.setOrientation(LinearLayout.HORIZONTAL);
        TextView t = new TextView(this);
        t.setText(title);
        t.setTextColor(Color.WHITE);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17);
        line.addView(t, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        if (value != null) {
            TextView v = new TextView(this);
            v.setText(value);
            v.setTextColor(ACCENT);
            v.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
            line.addView(v);
        }
        row.addView(line);
        if (detail != null && !detail.isEmpty()) {
            TextView d = new TextView(this);
            d.setText(detail);
            d.setTextColor(Color.rgb(150, 150, 150));
            d.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
            d.setPadding(0, dp(4), 0, 0);
            row.addView(d);
        }
        return row;
    }

    private TextView sectionTitle(String text) {
        TextView t = label(text, ACCENT);
        t.setPadding(dp(4), dp(18), 0, dp(2));
        return t;
    }

    private TextView pageButton(String text, View.OnClickListener l) {
        TextView b = new TextView(this);
        b.setText(text);
        b.setTextColor(INK);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        b.setGravity(Gravity.CENTER);
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(LIGHT);
        shape.setCornerRadius(dp(24));
        b.setBackground(new RippleDrawable(ColorStateList.valueOf(Color.argb(40, 0, 0, 0)), shape, null));
        b.setOnClickListener(l);
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(50));
        p.setMargins(0, dp(10), 0, 0);
        b.setLayoutParams(p);
        return b;
    }

    private EditText field(String hint, int type) {
        EditText e = new EditText(this);
        e.setHint(hint);
        e.setInputType(type);
        e.setSingleLine(true);
        e.setTextColor(Color.WHITE);
        e.setHintTextColor(Color.rgb(120, 120, 120));
        return e;
    }

    // ---- One-tap toggles

    private void cycleMode() {
        modeIndex = (modeIndex + 1) % MODE_NAMES.length;
        save();
        applyZoomAndRegions();
        refreshAll();
        Toast.makeText(this, MODE_NAMES[modeIndex], Toast.LENGTH_SHORT).show();
    }

    /** Common focal lengths for the current format, the profile's own lens first. */
    private double[] focalPresets() {
        CameraProfile p = activeProfile();
        String format = p != null ? p.format : "135";
        double scale = CameraProfile.diagonal(format) / CameraProfile.FULL_FRAME_DIAGONAL;
        double[] base135 = {28, 35, 40, 50, 85, 135};
        List<Double> list = new ArrayList<>();
        if (p != null) list.add(p.focal);
        for (double f : base135) {
            double v = Math.round(f * scale);
            boolean dup = false;
            for (double x : list) if (Math.abs(x - v) < 1) dup = true;
            if (!dup) list.add(v);
        }
        double[] out = new double[list.size()];
        for (int i = 0; i < out.length; i++) out[i] = list.get(i);
        java.util.Arrays.sort(out);
        return out;
    }

    private void cycleFocal() {
        double[] presets = focalPresets();
        double current = framingFocal();
        double next = presets[0];
        for (double f : presets) {
            if (f > current + 0.5) {
                next = f;
                break;
            }
        }
        CameraProfile p = activeProfile();
        String format = p != null ? p.format : "135";
        focalEq = next * CameraProfile.FULL_FRAME_DIAGONAL / CameraProfile.diagonal(format);
        save();
        applyZoomAndRegions();
        refreshFocal();
    }

    // ---- Metering modes page (long-press the mode button)

    private void showModePage() {
        LinearLayout body = pageBody();
        android.app.Dialog[] d = new android.app.Dialog[1];
        for (int i = 0; i < MODE_NAMES.length; i++) {
            final int index = i;
            body.addView(pageRow(MODE_NAMES[i], i == modeIndex ? "✓" : null, MODE_DESCRIPTIONS[i], v -> {
                modeIndex = index;
                save();
                applyZoomAndRegions();
                refreshAll();
                d[0].dismiss();
            }));
        }
        d[0] = page("测光模式", body, true, null, null);
    }

    // ---- Film page

    private void showFilmPicker() {
        List<Film> all = new ArrayList<>(customFilms);
        all.addAll(Film.catalogue());
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(dp(20), 0, dp(20), 0);
        EditText search = field("搜索：Provia、反转片、400…", InputType.TYPE_CLASS_TEXT);
        body.addView(search);
        ListView list = new ListView(this);
        list.setDivider(null);
        List<Film> shown = new ArrayList<>();
        List<String> labels = new ArrayList<>();
        Film current = currentFilm();
        ArrayAdapter<String> adapter = new ArrayAdapter<String>(this, android.R.layout.simple_list_item_2,
                android.R.id.text1, labels) {
            @Override
            public View getView(int position, View convertView, ViewGroup parent) {
                View v = super.getView(position, convertView, parent);
                Film f = shown.get(position);
                TextView t1 = v.findViewById(android.R.id.text1);
                TextView t2 = v.findViewById(android.R.id.text2);
                t1.setText(f.displayName() + (current != null && current.id.equals(f.id) ? "  ✓" : ""));
                t1.setTextColor(Color.WHITE);
                t2.setText(f.type + " · ISO " + f.iso + " · " + f.reciprocitySummary());
                t2.setTextColor(Color.rgb(150, 150, 150));
                return v;
            }
        };
        list.setAdapter(adapter);
        Runnable filter = () -> {
            String q = search.getText().toString().trim().toLowerCase(Locale.ROOT);
            shown.clear();
            labels.clear();
            for (Film f : all) {
                String text = (f.displayName() + " " + f.type + " " + f.iso).toLowerCase(Locale.ROOT);
                if (q.isEmpty() || text.contains(q)) {
                    shown.add(f);
                    labels.add(f.displayName());
                }
            }
            adapter.notifyDataSetChanged();
        };
        filter.run();
        search.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int a, int b, int c) {
            }

            @Override
            public void onTextChanged(CharSequence s, int a, int b, int c) {
                filter.run();
            }

            @Override
            public void afterTextChanged(Editable s) {
            }
        });
        body.addView(list, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        LinearLayout bottom = new LinearLayout(this);
        bottom.setOrientation(LinearLayout.HORIZONTAL);
        android.app.Dialog[] d = new android.app.Dialog[1];
        TextView none = pageButton("不用胶卷", v -> {
            setFilm(null);
            d[0].dismiss();
        });
        TextView custom = pageButton("＋ 自定义", v -> showCustomFilm(d[0]));
        LinearLayout.LayoutParams half = new LinearLayout.LayoutParams(0, dp(50), 1f);
        half.setMargins(dp(4), dp(8), dp(4), dp(12));
        bottom.addView(none, half);
        bottom.addView(custom, new LinearLayout.LayoutParams(half));
        body.addView(bottom);
        list.setOnItemClickListener((parent, view, position, id) -> {
            setFilm(shown.get(position));
            d[0].dismiss();
        });
        d[0] = page("胶卷", body, false, null, null);
    }

    private void showCustomFilm(android.app.Dialog filmPage) {
        LinearLayout body = pageBody();
        EditText name = field("名称", InputType.TYPE_CLASS_TEXT);
        EditText iso = field("ISO", InputType.TYPE_CLASS_NUMBER);
        Spinner type = spinner(new String[]{Film.SLIDE, Film.NEGATIVE, Film.BW, Film.CINE}, 0);
        EditText power = field("倒易律指数 p（可空，例如 1.31）",
                InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL);
        body.addView(name);
        body.addView(iso);
        body.addView(formRow("类型", type));
        body.addView(power);
        android.app.Dialog[] d = new android.app.Dialog[1];
        d[0] = page("自定义胶卷", body, true, "保存", () -> {
            int isoValue;
            try {
                isoValue = Integer.parseInt(iso.getText().toString().trim());
            } catch (NumberFormatException e) {
                Toast.makeText(this, "请填写 ISO", Toast.LENGTH_SHORT).show();
                return;
            }
            double p = 0;
            try {
                p = Double.parseDouble(power.getText().toString().trim());
            } catch (NumberFormatException ignored) {
            }
            String n = name.getText().toString().trim();
            Film f = Film.custom("custom_" + UUID.randomUUID(), n.isEmpty() ? "自定义胶卷" : n, isoValue,
                    (String) type.getSelectedItem(), p);
            customFilms.add(f);
            setFilm(f);
            d[0].dismiss();
            filmPage.dismiss();
        });
    }

    // ---- Camera profiles page

    private void showProfiles() {
        LinearLayout body = pageBody();
        android.app.Dialog[] d = new android.app.Dialog[1];
        body.addView(pageRow("不指定相机", activeProfileId == null ? "✓" : null, "光圈和快门不受限制", v -> {
            selectProfile(null);
            d[0].dismiss();
        }));
        for (CameraProfile p : profiles) {
            Film f = Film.byId(p.filmId, customFilms);
            String detail = String.format(Locale.US, "%s · %.0fmm · f/%s–%s · %s–%s%s",
                    p.format, p.focal, ExposureMath.apertureName(p.maxAperture), ExposureMath.apertureName(p.minAperture),
                    ExposureMath.shutterName(p.fastest), ExposureMath.shutterName(p.slowest),
                    f != null ? " · " + f.name + " @ " + p.iso : "");
            LinearLayout row = pageRow(p.title(), p.id.equals(activeProfileId) ? "✓" : null, detail, v -> {
                selectProfile(p);
                d[0].dismiss();
            });
            row.setOnLongClickListener(v -> {
                editProfile(p, d[0]);
                return true;
            });
            body.addView(row);
        }
        TextView hint = label("长按一台相机可以编辑或删除", Color.rgb(130, 130, 130));
        hint.setPadding(dp(4), dp(8), 0, 0);
        body.addView(hint);
        body.addView(pageButton("＋ 添加相机", v -> editProfile(null, d[0])));
        d[0] = page("相机", body, true, null, null);
    }

    private void selectProfile(CameraProfile p) {
        activeProfileId = p != null ? p.id : null;
        focalEq = p != null ? p.equivalentFocal() : 0;
        save();
        applyZoomAndRegions();
        refreshAll();
    }

    private void editProfile(CameraProfile existing, android.app.Dialog listPage) {
        CameraProfile p = existing != null ? existing : new CameraProfile();
        ExposureMath.Scale apertures = ExposureMath.apertureScale(ExposureMath.STEP_THIRD);
        ExposureMath.Scale shutters = ExposureMath.shutterScale(ExposureMath.STEP_THIRD);

        LinearLayout body = pageBody();
        EditText bodyName = field("机身，例如 Nikon FM2", InputType.TYPE_CLASS_TEXT);
        bodyName.setText(p.body);
        EditText lens = field("镜头，例如 Nikkor 50mm f/1.4", InputType.TYPE_CLASS_TEXT);
        lens.setText(p.lens);
        EditText focal = field("焦距 mm", InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL);
        focal.setText(trim(p.focal));
        Spinner format = spinner(CameraProfile.FORMATS, indexOf(CameraProfile.FORMATS, p.format));
        Spinner maxAp = spinner(prefix("f/", apertures.names), apertures.nearest(p.maxAperture));
        Spinner minAp = spinner(prefix("f/", apertures.names), apertures.nearest(p.minAperture));
        Spinner apStep = spinner(STEP_NAMES, p.apertureStep - 1);
        Spinner fast = spinner(shutters.names, shutters.nearest(p.fastest));
        Spinner slow = spinner(shutters.names, shutters.nearest(p.slowest));
        Spinner shStep = spinner(STEP_NAMES, p.shutterStep - 1);
        CheckBox bulb = new CheckBox(this);
        bulb.setText("有 B 门");
        bulb.setTextColor(Color.WHITE);
        bulb.setChecked(p.bulb);

        body.addView(sectionTitle("机身和镜头"));
        body.addView(bodyName);
        body.addView(lens);
        body.addView(focal);
        body.addView(formRow("画幅", format));
        body.addView(sectionTitle("光圈"));
        body.addView(formRow("最大", maxAp));
        body.addView(formRow("最小", minAp));
        body.addView(formRow("步进", apStep));
        body.addView(sectionTitle("快门"));
        body.addView(formRow("最快", fast));
        body.addView(formRow("最慢", slow));
        body.addView(formRow("档位", shStep));
        body.addView(bulb);
        TextView filmNote = label("胶卷在主界面点「胶卷」选择，会保存到当前相机。", Color.rgb(130, 130, 130));
        filmNote.setPadding(0, dp(10), 0, 0);
        body.addView(filmNote);
        android.app.Dialog[] d = new android.app.Dialog[1];
        if (existing != null) {
            body.addView(pageButton("删除这台相机", v -> {
                profiles.remove(existing);
                if (existing.id.equals(activeProfileId)) activeProfileId = null;
                save();
                applyZoomAndRegions();
                refreshAll();
                d[0].dismiss();
                if (listPage != null) listPage.dismiss();
            }));
        }
        d[0] = page(existing == null ? "添加相机" : "编辑相机", body, true, "保存", () -> {
            p.body = bodyName.getText().toString().trim();
            p.lens = lens.getText().toString().trim();
            try {
                p.focal = Double.parseDouble(focal.getText().toString().trim());
            } catch (NumberFormatException e) {
                p.focal = 50;
            }
            p.format = CameraProfile.FORMATS[format.getSelectedItemPosition()];
            double a = apertures.values[maxAp.getSelectedItemPosition()];
            double z = apertures.values[minAp.getSelectedItemPosition()];
            p.maxAperture = Math.min(a, z);
            p.minAperture = Math.max(a, z);
            p.apertureStep = apStep.getSelectedItemPosition() + 1;
            double f = shutters.values[fast.getSelectedItemPosition()];
            double s = shutters.values[slow.getSelectedItemPosition()];
            p.fastest = Math.min(f, s);
            p.slowest = Math.max(f, s);
            p.shutterStep = shStep.getSelectedItemPosition() + 1;
            p.bulb = bulb.isChecked();
            if (existing == null) {
                p.filmId = activeProfile() != null ? activeProfile().filmId : looseFilmId;
                p.iso = currentIso();
                profiles.add(p);
            }
            selectProfile(p);
            d[0].dismiss();
            if (listPage != null) listPage.dismiss();
        });
    }

    private View formRow(String name, View control) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(4), 0, dp(4));
        TextView l = new TextView(this);
        l.setText(name);
        l.setTextColor(Color.WHITE);
        l.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        row.addView(l, new LinearLayout.LayoutParams(dp(72), ViewGroup.LayoutParams.WRAP_CONTENT));
        row.addView(control, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        return row;
    }

    private Spinner spinner(String[] items, int selected) {
        Spinner s = new Spinner(this);
        ArrayAdapter<String> a = new ArrayAdapter<String>(this, android.R.layout.simple_spinner_item, items) {
            @Override
            public View getView(int position, View convertView, ViewGroup parent) {
                View v = super.getView(position, convertView, parent);
                ((TextView) v).setTextColor(Color.WHITE);
                return v;
            }
        };
        a.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        s.setAdapter(a);
        s.setSelection(clampInt(selected, 0, items.length - 1));
        return s;
    }

    private static String[] prefix(String p, String[] names) {
        String[] out = new String[names.length];
        for (int i = 0; i < names.length; i++) out[i] = p + names[i];
        return out;
    }

    private static int indexOf(String[] items, String v) {
        for (int i = 0; i < items.length; i++) if (items[i].equals(v)) return i;
        return 0;
    }

    private static String trim(double v) {
        return v == Math.rint(v) ? String.valueOf((long) v) : String.valueOf(v);
    }

    // =========================================================================================================
    // Settings, calibration, diagnostics

    private void showSettings() {
        LinearLayout body = pageBody();
        android.app.Dialog[] d = new android.app.Dialog[1];
        Runnable[] rebuild = new Runnable[1];
        rebuild[0] = () -> {
            body.removeAllViews();
            body.addView(sectionTitle("测光"));
            body.addView(pageRow("校准", calibrated ? "已校准" : "未校准", "用参考测光表或日光校准一次即可", v -> showCalibration()));
            body.addView(pageRow("测光模式", MODE_SHORT[modeIndex], "取景下方的模式按钮：点按切换，长按看说明", v -> showModePage()));
            body.addView(pageRow("防频闪", FLICKER_NAMES[flickerMode], "北美用 60Hz", v -> {
                flickerMode = (flickerMode + 1) % FLICKER_NAMES.length;
                save();
                if (engine != null) engine.setFlickerHalfPeriod(FLICKER_HALF_PERIOD[flickerMode]);
                rebuild[0].run();
            }));
            String lens = cameraIds != null && cameraIndex < cameraIds.size() ? cameraIds.get(cameraIndex) : "?";
            body.addView(pageRow("手机镜头", lens, "每个镜头需要单独校准", v -> {
                switchCamera();
                rebuild[0].run();
            }));
            body.addView(sectionTitle("取景"));
            body.addView(pageRow("三分线", thirds ? "开" : "关", null, v -> {
                thirds = !thirds;
                save();
                applyZoomAndRegions();
                rebuild[0].run();
            }));
            body.addView(pageRow("中间档标签", interLabels ? "显示" : "只显示圆点", "左侧刻度上 1/3 档、1/2 档的数字", v -> {
                interLabels = !interLabels;
                save();
                rebuild[0].run();
            }));
            body.addView(sectionTitle("器材"));
            body.addView(pageRow("相机", activeProfile() != null ? activeProfile().title() : "不指定", null, v -> showProfiles()));
            body.addView(sectionTitle("诊断"));
            TextView diag = label(diagnostics(), Color.rgb(150, 150, 150));
            diag.setPadding(dp(4), dp(6), 0, 0);
            body.addView(diag);
        };
        rebuild[0].run();
        d[0] = page("设置", body, true, null, null);
        d[0].setOnDismissListener(x -> refreshAll());
    }

    private void switchCamera() {
        if (cameraIds == null || cameraIds.size() < 2) {
            Toast.makeText(this, "只有一个可用的后置摄像头", Toast.LENGTH_SHORT).show();
            return;
        }
        cameraIndex = (cameraIndex + 1) % cameraIds.size();
        save();
        stopEngine();
        startEngineIfReady();
    }

    private String diagnostics() {
        StringBuilder sb = new StringBuilder();
        if (engineKey == null) return "相机还没打开";
        sb.append(String.format(Locale.US, "测光引擎 %s · 手机光圈 f/%.2f · 主摄等效 %.0fmm", engineLabel, phoneAperture, phoneEq));
        MeterEngine.Reading r = lastReading;
        if (r != null) {
            sb.append(String.format(Locale.US, "\n手机曝光 %s · ISO %d", ExposureMath.formatDuration(r.phoneSeconds), r.phoneIso));
            sb.append(String.format(Locale.US, "\n信号 %.4f / 基准 %.4f", r.signal, r.reference));
            if ("RAW".equals(engineLabel)) sb.append(r.shadingCorrected ? " · 暗角已校正" : " · 无暗角数据");
            if (r.gainRaised) sb.append("\n已提高手机 ISO（高 ISO 增益未经验证）");
        }
        sb.append(String.format(Locale.US, "\n微调 %+.2f 档 · 取景放大 %.2f×", fineSixths / 6.0, zoom()));
        return sb.toString();
    }

    private void showCalibration() {
        if (engineKey == null) {
            Toast.makeText(this, "相机还没准备好", Toast.LENGTH_SHORT).show();
            return;
        }
        LinearLayout body = pageBody();
        TextView intro = label("方法一（推荐）：用单点模式对准参考测光表测过的同一区域，等读数稳定后，"
                + "填入参考表给出的正确曝光，点「用参考读数校准」。\n\n"
                + "方法二：白天户外光线充足时，对准均匀的灰卡或墙面，点「日光自动校准」。\n\n"
                + "当前基准 " + String.format(Locale.US, "%.4f", reference) + (calibrated ? "（已校准）" : "（默认值）"),
                Color.rgb(200, 200, 200));
        intro.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        body.addView(intro);
        EditText isoField = field("ISO（例如 800）", InputType.TYPE_CLASS_NUMBER);
        EditText apField = field("光圈（例如 2.8）", InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL);
        EditText shField = field("快门（例如 1/100 或 0.5）", InputType.TYPE_CLASS_TEXT);
        isoField.setText(prefs.getString("calIso", ""));
        apField.setText(prefs.getString("calAp", ""));
        shField.setText(prefs.getString("calSh", ""));
        body.addView(isoField);
        body.addView(apField);
        body.addView(shField);
        android.app.Dialog[] d = new android.app.Dialog[1];
        body.addView(pageButton("用参考读数校准", v -> {
            if (calibrateFromReference(isoField.getText().toString(), apField.getText().toString(),
                    shField.getText().toString())) d[0].dismiss();
        }));
        body.addView(pageButton("日光自动校准", v -> {
            if (engine != null) {
                engine.startAutoExposureCalibration();
                Toast.makeText(this, "保持对准，约 3 秒…", Toast.LENGTH_LONG).show();
            }
            d[0].dismiss();
        }));
        TextView fine = label("", Color.WHITE);
        fine.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        fine.setGravity(Gravity.CENTER);
        fine.setPadding(0, dp(18), 0, 0);
        Runnable showFine = () -> fine.setText(String.format(Locale.US, "微调 %+.2f 档", fineSixths / 6.0));
        showFine.run();
        body.addView(fine);
        LinearLayout fineRow = new LinearLayout(this);
        fineRow.setOrientation(LinearLayout.HORIZONTAL);
        TextView minus = pageButton("−", v -> {
            fineSixths = Math.max(-12, fineSixths - 1);
            prefs.edit().putInt("fine_" + engineKey, fineSixths).apply();
            showFine.run();
            refreshReading();
        });
        TextView plus = pageButton("+", v -> {
            fineSixths = Math.min(12, fineSixths + 1);
            prefs.edit().putInt("fine_" + engineKey, fineSixths).apply();
            showFine.run();
            refreshReading();
        });
        LinearLayout.LayoutParams half = new LinearLayout.LayoutParams(0, dp(50), 1f);
        half.setMargins(dp(4), dp(8), dp(4), 0);
        fineRow.addView(minus, half);
        fineRow.addView(plus, new LinearLayout.LayoutParams(half));
        body.addView(fineRow);
        body.addView(pageButton("恢复默认基准", v -> {
            prefs.edit().remove("ref_" + engineKey).remove("fine_" + engineKey).apply();
            calibrated = false;
            fineSixths = 0;
            reference = MeterEngine.defaultReference(engineKey);
            if (engine != null) engine.setReference(reference);
            refreshReading();
            d[0].dismiss();
        }));
        d[0] = page("校准", body, true, null, null);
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
            Toast.makeText(this, "请先对准参考区域，等读数稳定", Toast.LENGTH_LONG).show();
            return false;
        }
        double truth = ExposureMath.exposureEv100(n, t, iso);
        double newRef = ExposureMath.recalibratedReference(reference, lastReading.ev100, truth);
        prefs.edit().putString("calIso", isoText.trim()).putString("calAp", apText.trim())
                .putString("calSh", shutterText.trim()).putInt("fine_" + engineKey, 0).apply();
        fineSixths = 0;
        storeReference(newRef);
        Toast.makeText(this, String.format(Locale.CHINA, "已校准：EV100 %.1f", truth), Toast.LENGTH_SHORT).show();
        return true;
    }

    private void storeReference(double ref) {
        reference = ref;
        calibrated = true;
        if (engineKey != null) prefs.edit().putFloat("ref_" + engineKey, (float) ref).apply();
        if (engine != null) engine.setReference(ref);
        refreshReading();
    }
}
