package io.github.fwlightless.filmmeter;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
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
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Bundle;
import android.text.Editable;
import android.text.InputType;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.TextureView;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.NumberPicker;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONException;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/**
 * The meter screen and its pages, laid out after the Lightme light meter: a fixed shutter/aperture scale on one side,
 * the viewfinder with frame lines, a measure button and ISO / compensation / filter wheels.
 */
public class MainActivity extends Activity implements MeterEngine.Listener, TextureView.SurfaceTextureListener {
    private static final int REQUEST_CAMERA = 1;

    // Palette
    private static final int DARK = Color.rgb(32, 32, 34);
    private static final int CHIP = Color.rgb(20, 20, 21);
    private static final int CARD = Color.rgb(34, 37, 43);
    private static final int CARD_HI = Color.rgb(44, 47, 54);
    private static final int OUTLINE = Color.rgb(64, 68, 76);
    private static final int LIGHT = Color.rgb(230, 230, 230);
    private static final int INK = Color.rgb(24, 24, 24);
    private static final int MUTED = Color.rgb(150, 150, 150);
    private static final int MUTED_INK = Color.rgb(120, 120, 120);
    private static final int TAN = Color.rgb(216, 181, 150);
    private static final int TAN_SOFT = Color.rgb(234, 219, 204);
    private static final int DOT = Color.rgb(222, 196, 170);
    private static final int AMBER = Color.rgb(255, 196, 0);
    private static final int RED = Color.rgb(255, 90, 80);

    // Type scale (dp, fixed: does not grow with the system font size)
    private static final float T_CHIP = 15;
    private static final float T_BODY = 14;
    private static final float T_TITLE = 20;
    private static final float T_SMALL = 11;
    private static final float T_WHEEL = 13;
    private static final float T_LABEL = 13;

    private static final float SPOT_HALF_WIDTH = 0.05f;
    private static final double SLIDE_LATITUDE = 2.5;

    // Indexes match MeterEngine.METER_*.
    private static final String[] MODE_NAMES = {"单点", "中央重点", "全画面平均", "矩阵（评价）", "高光优先", "多点",
            "自动分区"};
    private static final String[] MODE_SHORT = {"单点", "中央", "平均", "矩阵", "高光", "多点", "分区"};
    private static final String[] MODE_DESCRIPTIONS = {
            "点按取景画面测量一小块区域，并将其置于中间灰。",
            "高斯加权的平均亮度，偏重画面中央三分之一。",
            "整个画面的无加权平均亮度。",
            "5×5 分区网格，剔除最亮 / 最暗的异常值后取其余平均。",
            "按画面最亮的 1%（窗户、天空）曝光，放在中间灰以上 2 档，保留高光细节。",
            "放置多个测光点，读数取其平均值并显示 SBR。点按添加，再点一下删除。",
            "在 9×9 亮度网格中自动把三个测光点放在最暗、中间调和最亮的格子上，提供与多点相同的 SBR 读数。"};
    private static final String[] FLICKER_NAMES = {"60Hz", "50Hz", "关"};
    private static final double[] FLICKER_HALF_PERIOD = {1.0 / 120, 1.0 / 100, 0};
    private static final String[] STEP_NAMES = {"整档", "半档", "1/3 档"};
    private static final String[] PREVIEW_NAMES = {"匹配胶卷", "自动", "日光（5600K）", "钨丝灯（3200K）"};
    private static final double EV_MIN = -6;
    private static final double EV_MAX = 20;

    private SharedPreferences prefs;

    // Views
    private LinearLayout root;
    private ScaleView scaleView;
    private CoverFrame previewBox;
    private HistogramView histView;
    private TextureView textureView;
    private SpotOverlay overlay;
    private boolean lumaMode = false;
    private boolean shadingMode = true;
    private boolean zoneDiag;
    // Scene recognition on Measure
    private boolean sceneOn = true;
    private boolean skyOn = true;
    private boolean classifyOn = true;
    private boolean objectsOn = true;
    private boolean facesOn = true;
    /** Recommendation adds what the film likes and what the light colour costs it. */
    private boolean filmCompOn = true;
    /** Light for the colour compensation: 0 measured, 1 daylight, 2 tungsten / warm lamps. */
    private int lightSource;
    private LightSensors lightSensors;
    /** Sky segmentation model, loaded on first use on the analysis thread; the colour rules if it fails. */
    private SkySegmenter skySegmenter;
    private boolean skyModelFailed;
    /** Shots recorded after Measure; the roll in the camera and the next frame number on it. */
    private ShotLog shotLog;
    private int rollNo = 1;
    private int nextFrame = 1;
    private double lastAperture = 8;
    /** Bottom of the panel: the wheels, or after a Measure the record / continue buttons. */
    private View paramsBox;
    private View actionBox;
    private TextView recordSub;
    private TextView rollLine;
    private int sceneIntent;
    private SceneAnalyzer analyzer;
    private final java.util.concurrent.ExecutorService analysisThread =
            java.util.concurrent.Executors.newSingleThreadExecutor();
    private android.widget.ImageView frozenView;
    private boolean analyzing;
    private ExposureAdvisor.Advice advice;
    private double adviceRawEv = Double.NaN;
    private boolean adviceShowingRaw;
    /** Which value Measure puts on the scale when there is a recognition result: the suggestion or the reading. */
    private boolean preferAdvice = true;
    /** Short progress label for the slot beside Measure, and a longer line for the status; null when idle. */
    private String progressLabel;
    private String progressLine;
    private final Runnable unfreeze = this::unfreeze;
    /** Waiting for a precise (long, base-ISO) reading after Measure in low light; the frame is frozen. */
    private boolean preciseWaiting;
    private long preciseSince;
    private android.graphics.Bitmap pendingFrame;
    private static final long PRECISE_WAIT_MS = 6000;
    private static final double[] HIGHLIGHT_PLACES = {1.5, 2.0, 2.5};
    private int highlightPlace = 1;
    private TextView settingsChip, modeChip, formatText, measureTitle, measureStatus, busyText;
    private LinearLayout sourceSwitch;
    private TextView sourceMeter, sourceAdvice;
    private IconView gridIcon, lockIcon;
    private FocalPill focalPill;
    private NumberPicker evWheel, isoWheel, compWheel, filterWheel;
    private IconView isoLock, compLock, filterLock;

    // Camera
    private MeterEngine engine;
    private boolean resumed;
    private boolean surfaceReady;
    private List<String> cameraIds;

    // Settings
    private int modeIndex, flickerMode, cameraIndex, compThirds, filterThirds, apertureStep, shutterStep, previewMode;
    private float spotX, spotY;
    private double focalMm;
    private String looseFormat;
    private boolean landscapeFrame, thirds, interLabels, leftHand, pinhole, mono, histogram, live;
    private boolean isoLocked, compLocked, filterLocked;
    private final ArrayList<float[]> multiPoints = new ArrayList<>();
    private List<CameraProfile> profiles = new ArrayList<>();
    private final List<Film> customFilms = new ArrayList<>();
    private String activeProfileId;
    private String looseFilmId;
    private int looseIso;

    // Metering state
    private String engineKey;
    private String engineLabel = "";
    private double phoneAperture = 1.8;
    private double phoneEq = 24;
    private double reference = Double.NaN;
    private int fineSixths;
    private boolean calibrated;
    private MeterEngine.Reading lastReading;
    /** The EV the scale shows: set by Measure, by the EV wheel, or continuously in live mode. */
    private double scaleEv = Double.NaN;
    /** The reading taken when Measure was pressed (for multi-spot placements). */
    private MeterEngine.Reading measuredReading;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        prefs = getSharedPreferences("meter", MODE_PRIVATE);
        loadSettings();
        buildUi();
        applyZoomAndRegions();
        refreshAll();
        if (!prefs.getBoolean("pinAsked", false)) {
            prefs.edit().putBoolean("pinAsked", true).apply();
            pinToHome(false);
        }
    }

    /**
     * Asks the launcher to put an icon for the app on the home screen. Some launchers (ColorOS among them) do not
     * place apps installed outside their store, and offer no way to add them from search.
     */
    private void pinToHome(boolean userAsked) {
        android.content.pm.ShortcutManager sm = getSystemService(android.content.pm.ShortcutManager.class);
        if (sm == null || !sm.isRequestPinShortcutSupported()) {
            if (userAsked) Toast.makeText(this, "这个桌面不支持添加图标", Toast.LENGTH_LONG).show();
            return;
        }
        android.content.Intent launch = new android.content.Intent(this, MainActivity.class)
                .setAction(android.content.Intent.ACTION_MAIN)
                .addCategory(android.content.Intent.CATEGORY_LAUNCHER);
        android.content.pm.ShortcutInfo info = new android.content.pm.ShortcutInfo.Builder(this, "meter")
                .setShortLabel("Lightless")
                .setIcon(android.graphics.drawable.Icon.createWithAdaptiveBitmap(launcherBitmap()))
                .setIntent(launch)
                .build();
        boolean ok = sm.requestPinShortcut(info, null);
        if (userAsked) {
            Toast.makeText(this, ok ? "已请求添加；如没有弹窗，请在系统设置里允许本应用“创建桌面快捷方式”"
                    : "桌面拒绝了请求，请在系统设置里允许本应用“创建桌面快捷方式”", Toast.LENGTH_LONG).show();
        }
    }

    /** The launcher icon drawn as an adaptive bitmap (108dp canvas, art in the middle 72dp). */
    private android.graphics.Bitmap launcherBitmap() {
        int size = dp(108);
        android.graphics.Bitmap b = android.graphics.Bitmap.createBitmap(size, size, android.graphics.Bitmap.Config.ARGB_8888);
        android.graphics.Canvas c = new android.graphics.Canvas(b);
        c.drawColor(Color.rgb(32, 32, 34));
        android.graphics.drawable.Drawable fg = getDrawable(getResources().getIdentifier("ic_launcher_foreground", "mipmap", getPackageName()));
        if (fg != null) {
            fg.setBounds(0, 0, size, size);
            fg.draw(c);
        }
        return b;
    }

    // =========================================================================================================
    // Settings

    private void loadSettings() {
        modeIndex = clampInt(prefs.getInt("region", 0), 0, MODE_NAMES.length - 1);
        flickerMode = clampInt(prefs.getInt("flicker", 0), 0, FLICKER_NAMES.length - 1);
        cameraIndex = prefs.getInt("camera", 0);
        compThirds = clampInt(prefs.getInt("comp", 0), -9, 9);
        filterThirds = clampInt(prefs.getInt("filterThirds", 0), 0, 30);
        apertureStep = clampInt(prefs.getInt("apertureStep", ExposureMath.STEP_THIRD), 1, 3);
        shutterStep = clampInt(prefs.getInt("shutterStep", ExposureMath.STEP_THIRD), 1, 3);
        previewMode = clampInt(prefs.getInt("previewMode", 1), 0, PREVIEW_NAMES.length - 1);
        spotX = prefs.getFloat("spotX", 0.5f);
        spotY = prefs.getFloat("spotY", 0.5f);
        focalMm = prefs.getFloat("focalMm", 0f);
        looseFormat = prefs.getString("format", FilmFormat.DEFAULT_ID);
        landscapeFrame = prefs.getBoolean("landscapeFrame", false);
        thirds = prefs.getBoolean("thirds", false);
        interLabels = prefs.getBoolean("interLabels", false);
        leftHand = prefs.getBoolean("leftHand", false);
        pinhole = prefs.getBoolean("pinhole", false);
        mono = prefs.getBoolean("mono", false);
        histogram = prefs.getBoolean("histogram", false);
        lumaMode = prefs.getBoolean("lumaMode2", false);
        shadingMode = prefs.getBoolean("shadingMode", true);
        zoneDiag = prefs.getBoolean("zoneDiag", false);
        sceneOn = prefs.getBoolean("sceneOn", true);
        skyOn = prefs.getBoolean("skyOn", true);
        classifyOn = prefs.getBoolean("classifyOn", true);
        objectsOn = prefs.getBoolean("objectsOn", true);
        facesOn = prefs.getBoolean("facesOn", true);
        filmCompOn = prefs.getBoolean("filmCompOn", true);
        lightSource = clampInt(prefs.getInt("lightSource", 0), 0, 2);
        rollNo = Math.max(1, prefs.getInt("rollNo", 1));
        nextFrame = Math.max(1, prefs.getInt("nextFrame", 1));
        lastAperture = prefs.getFloat("lastAperture", 8f);
        sceneIntent = clampInt(prefs.getInt("sceneIntent", 0), 0, 2);
        preferAdvice = prefs.getBoolean("preferAdvice", true);
        highlightPlace = clampInt(prefs.getInt("highlightPlace", 1), 0, HIGHLIGHT_PLACES.length - 1);
        live = prefs.getBoolean("live", false);
        isoLocked = prefs.getBoolean("isoLocked", false);
        compLocked = prefs.getBoolean("compLocked", false);
        filterLocked = prefs.getBoolean("filterLocked", false);
        scaleEv = prefs.getFloat("scaleEv", Float.NaN);
        looseFilmId = prefs.getString("filmId", null);
        looseIso = prefs.getInt("isoValue", 100);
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
        if (!(focalMm > 0)) {
            CameraProfile p = activeProfile();
            focalMm = p != null ? p.focal : 35;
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
                .putInt("filterThirds", filterThirds)
                .putInt("apertureStep", apertureStep)
                .putInt("shutterStep", shutterStep)
                .putInt("previewMode", previewMode)
                .putFloat("spotX", spotX)
                .putFloat("spotY", spotY)
                .putFloat("focalMm", (float) focalMm)
                .putString("format", looseFormat)
                .putBoolean("landscapeFrame", landscapeFrame)
                .putBoolean("thirds", thirds)
                .putBoolean("interLabels", interLabels)
                .putBoolean("leftHand", leftHand)
                .putBoolean("pinhole", pinhole)
                .putBoolean("mono", mono)
                .putBoolean("histogram", histogram)
                .putBoolean("lumaMode2", lumaMode)
                .putBoolean("shadingMode", shadingMode)
                .putBoolean("zoneDiag", zoneDiag)
                .putBoolean("sceneOn", sceneOn)
                .putBoolean("skyOn", skyOn)
                .putBoolean("classifyOn", classifyOn)
                .putBoolean("objectsOn", objectsOn)
                .putBoolean("facesOn", facesOn)
                .putBoolean("filmCompOn", filmCompOn)
                .putInt("lightSource", lightSource)
                .putInt("rollNo", rollNo)
                .putInt("nextFrame", nextFrame)
                .putFloat("lastAperture", (float) lastAperture)
                .putInt("sceneIntent", sceneIntent)
                .putBoolean("preferAdvice", preferAdvice)
                .putInt("highlightPlace", highlightPlace)
                .putBoolean("live", live)
                .putBoolean("isoLocked", isoLocked)
                .putBoolean("compLocked", compLocked)
                .putBoolean("filterLocked", filterLocked)
                .putFloat("scaleEv", (float) scaleEv)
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

    private FilmFormat currentFormat() {
        CameraProfile p = activeProfile();
        return FilmFormat.byId(p != null ? p.format : looseFormat);
    }

    private void setFilm(Film film) {
        Film old = currentFilm();
        if (film != null && (old == null || !old.id.equals(film.id)) && log().count(rollNo) > 0) {
            // A different film is a different roll.
            rollNo++;
            nextFrame = 1;
            Toast.makeText(this, "换了胶卷：从第 " + rollNo + " 卷第 1 张开始记录", Toast.LENGTH_SHORT).show();
        }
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
        applyPreviewLook();
        refreshAll();
    }

    private void setIso(int iso) {
        CameraProfile p = activeProfile();
        if (p != null) p.iso = iso;
        else looseIso = iso;
        save();
        refreshReading();
    }

    private void setFormat(FilmFormat f) {
        CameraProfile p = activeProfile();
        if (p != null) p.format = f.id;
        else looseFormat = f.id;
        save();
        applyZoomAndRegions();
        refreshAll();
    }

    private double totalCompStops() {
        return compThirds / 3.0 + filterThirds / 3.0;
    }

    private static int clampInt(int v, int lo, int hi) {
        return Math.max(lo, Math.min(hi, v));
    }

    private int dp(float v) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics()));
    }

    // =========================================================================================================
    // Main screen

    private void buildUi() {
        root = new LinearLayout(this);
        root.setOrientation(LinearLayout.HORIZONTAL);
        root.setBackgroundColor(DARK);
        root.setOnApplyWindowInsetsListener((v, insets) -> {
            android.graphics.Insets bars = insets.getInsets(WindowInsets.Type.systemBars());
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom);
            return WindowInsets.CONSUMED;
        });

        // ---- Scale: fixed to the screen height
        scaleView = new ScaleView(this);

        // ---- Panel
        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(dp(10), dp(10), dp(10), dp(8));

        LinearLayout chips = new LinearLayout(this);
        chips.setOrientation(LinearLayout.HORIZONTAL);
        settingsChip = chip("设置", v -> showSettings());
        modeChip = chip("", v -> cycleMode());
        modeChip.setOnLongClickListener(v -> {
            showModePage();
            return true;
        });
        sourceSwitch = buildSourceSwitch();
        chips.addView(settingsChip, chipParams(1f));
        chips.addView(modeChip, chipParams(1f));
        chips.addView(sourceSwitch, chipParams(1f));
        panel.addView(chips);

        LinearLayout viewer = new LinearLayout(this);
        viewer.setOrientation(LinearLayout.VERTICAL);
        viewer.setBackground(round(LIGHT, 30));
        viewer.setClipToOutline(true);
        viewer.setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View view, Outline outline) {
                outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), dp(30));
            }
        });
        LinearLayout.LayoutParams vp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        vp.setMargins(0, dp(10), 0, dp(16));
        panel.addView(viewer, vp);

        previewBox = new CoverFrame(this);
        previewBox.setBackgroundColor(Color.BLACK);
        FrameLayout preview = new FrameLayout(this);
        textureView = new TextureView(this);
        textureView.setSurfaceTextureListener(this);
        preview.addView(textureView, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        frozenView = new android.widget.ImageView(this);
        frozenView.setScaleType(android.widget.ImageView.ScaleType.MATRIX);
        frozenView.setVisibility(View.GONE);
        preview.addView(frozenView, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        overlay = new SpotOverlay(this);
        overlay.setListener(this::onSpotTapped);
        preview.addView(overlay, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        previewBox.addView(preview);
        previewBox.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, orr, ob) -> applyZoomAndRegions());
        viewer.addView(previewBox, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        LinearLayout tools = new LinearLayout(this);
        tools.setOrientation(LinearLayout.HORIZONTAL);
        tools.setGravity(Gravity.CENTER_VERTICAL);
        tools.setPadding(dp(10), dp(6), dp(4), dp(2));
        formatText = text("", T_LABEL, INK);
        formatText.setSingleLine(true);
        formatText.setEllipsize(TextUtils.TruncateAt.END);
        formatText.setOnClickListener(v -> showFormatPage());
        focalPill = new FocalPill(this);
        gridIcon = icon(IconView.GRID, v -> {
            thirds = !thirds;
            save();
            applyZoomAndRegions();
            refreshAll();
        });
        IconView rotate = icon(IconView.ROTATE, v -> {
            landscapeFrame = !landscapeFrame;
            save();
            applyZoomAndRegions();
        });
        lockIcon = icon(IconView.LOCK_OPEN, v -> {
            live = !live;
            measurePending = false;
            cancelPrecise();
            if (live) {
                clearAdvice();
                if (!analyzing) unfreeze();
            }
            save();
            refreshAll();
            Toast.makeText(this, live ? "实时：刻度跟随读数" : "锁定：点 Measure 更新读数", Toast.LENGTH_SHORT).show();
        });
        formatText.setGravity(Gravity.CENTER_VERTICAL);
        tools.addView(formatText, new LinearLayout.LayoutParams(0, dp(34), 1f));
        LinearLayout.LayoutParams pillParams = new LinearLayout.LayoutParams(dp(58), dp(30));
        pillParams.setMargins(dp(2), 0, dp(2), 0);
        tools.addView(focalPill, pillParams);
        tools.addView(gridIcon, new LinearLayout.LayoutParams(dp(30), dp(34)));
        tools.addView(rotate, new LinearLayout.LayoutParams(dp(30), dp(34)));
        tools.addView(lockIcon, new LinearLayout.LayoutParams(dp(30), dp(34)));
        viewer.addView(tools);

        // Measure card: a title row (histogram, Measure, and a fixed slot on the right for 测量中 or the
        // 测光 / 推荐 switch), then the status across the full width, always two lines so nothing moves.
        LinearLayout measure = new LinearLayout(this);
        measure.setOrientation(LinearLayout.VERTICAL);
        measure.setPadding(dp(10), dp(4), dp(10), dp(8));
        measure.setBackground(new RippleDrawable(ColorStateList.valueOf(Color.argb(40, 0, 0, 0)), null,
                new ColorDrawable(Color.WHITE)));
        measure.setOnClickListener(v -> measure());
        LinearLayout titleRow = new LinearLayout(this);
        titleRow.setOrientation(LinearLayout.HORIZONTAL);
        titleRow.setGravity(Gravity.CENTER_VERTICAL);
        histView = new HistogramView(this);
        titleRow.addView(histView, new LinearLayout.LayoutParams(dp(64), dp(30)));
        measureTitle = text("Measure", T_TITLE, INK);
        measureTitle.setGravity(Gravity.CENTER);
        measureTitle.setSingleLine(true);
        titleRow.addView(measureTitle, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        FrameLayout rightSlot = new FrameLayout(this);
        busyText = text("测量中", T_SMALL, MUTED_INK);
        busyText.setGravity(Gravity.CENTER);
        busyText.setSingleLine(true);
        busyText.setVisibility(View.INVISIBLE);
        rightSlot.addView(busyText, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        titleRow.addView(rightSlot, new LinearLayout.LayoutParams(dp(64), dp(30)));
        measure.addView(titleRow, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(40)));
        measureStatus = text("", T_SMALL, MUTED_INK);
        measureStatus.setGravity(Gravity.CENTER);
        measureStatus.setLines(2);
        measureStatus.setEllipsize(android.text.TextUtils.TruncateAt.END);
        measure.addView(measureStatus, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        viewer.addView(measure, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));

        // ---- Wheels
        FrameLayout wheels = new FrameLayout(this);
        wheels.setBackground(round(Color.WHITE, 30));
        wheels.setClipToOutline(true);
        wheels.setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View view, Outline outline) {
                outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), dp(30));
            }
        });
        LinearLayout band = new LinearLayout(this);
        band.setOrientation(LinearLayout.HORIZONTAL);
        View evColumn = new View(this);
        GradientDrawable evBg = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{Color.rgb(250, 250, 250), Color.rgb(232, 232, 232), Color.rgb(250, 250, 250)});
        evColumn.setBackground(evBg);
        band.addView(evColumn, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 0.8f));
        FrameLayout rest = new FrameLayout(this);
        View highlight = new View(this);
        highlight.setBackground(round(TAN_SOFT, 22));
        FrameLayout.LayoutParams hp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(38),
                Gravity.CENTER_VERTICAL);
        hp.setMargins(dp(6), 0, dp(6), 0);
        hp.height = dp(32);
        rest.addView(highlight, hp);
        band.addView(rest, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 3f));
        wheels.addView(band, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(108)));

        LinearLayout pickers = new LinearLayout(this);
        pickers.setOrientation(LinearLayout.HORIZONTAL);
        evWheel = wheel(evNames(), (p, o, n) -> {
            scaleEv = EV_MIN + n / 3.0;
            measuredReading = null;
            measurePending = false;
            cancelPrecise();
            clearAdvice();
            if (live) {
                live = false;
                refreshLockIcon();
            }
            save();
            refreshReading();
        });
        String[] isoNames = new String[ExposureMath.ISO_VALUES.length];
        for (int i = 0; i < isoNames.length; i++) isoNames[i] = String.valueOf(ExposureMath.ISO_VALUES[i]);
        isoWheel = wheel(isoNames, (p, o, n) -> setIso(ExposureMath.ISO_VALUES[n]));
        String[] compNames = new String[19];
        for (int i = 0; i < compNames.length; i++) {
            String tag = ExposureMath.stopTag((i - 9) / 3.0);
            compNames[i] = tag.isEmpty() ? "0" : tag;
        }
        compWheel = wheel(compNames, (p, o, n) -> {
            compThirds = n - 9;
            save();
            refreshReading();
        });
        String[] filterNames = new String[31];
        for (int i = 0; i < filterNames.length; i++) {
            String tag = ExposureMath.stopTag(i / 3.0);
            filterNames[i] = tag.isEmpty() ? "0" : tag.replace("+", "");
        }
        filterWheel = wheel(filterNames, (p, o, n) -> {
            filterThirds = n;
            save();
            refreshReading();
        });
        pickers.addView(evWheel, new LinearLayout.LayoutParams(0, dp(108), 0.8f));
        pickers.addView(isoWheel, new LinearLayout.LayoutParams(0, dp(108), 1f));
        pickers.addView(compWheel, new LinearLayout.LayoutParams(0, dp(108), 1f));
        pickers.addView(filterWheel, new LinearLayout.LayoutParams(0, dp(108), 1f));
        wheels.addView(pickers, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(108)));
        LinearLayout params = new LinearLayout(this);
        params.setOrientation(LinearLayout.VERTICAL);
        params.addView(wheels, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(108)));

        LinearLayout labels = new LinearLayout(this);
        labels.setOrientation(LinearLayout.HORIZONTAL);
        labels.setPadding(0, dp(6), 0, 0);
        isoLock = new IconView(this, IconView.LOCK_OPEN, MUTED);
        compLock = new IconView(this, IconView.LOCK_OPEN, MUTED);
        filterLock = new IconView(this, IconView.LOCK_OPEN, MUTED);
        labels.addView(wheelLabel("EV100", null, null), new LinearLayout.LayoutParams(0, dp(26), 0.8f));
        labels.addView(wheelLabel("ISO", isoLock, v -> {
            isoLocked = !isoLocked;
            save();
            refreshAll();
        }), new LinearLayout.LayoutParams(0, dp(26), 1f));
        labels.addView(wheelLabel("补偿", compLock, v -> {
            compLocked = !compLocked;
            save();
            refreshAll();
        }), new LinearLayout.LayoutParams(0, dp(26), 1f));
        labels.addView(wheelLabel("滤镜", filterLock, v -> {
            filterLocked = !filterLocked;
            save();
            refreshAll();
        }), new LinearLayout.LayoutParams(0, dp(26), 1f));
        params.addView(labels);
        paramsBox = params;
        actionBox = buildActionBox();
        actionBox.setVisibility(View.GONE);
        FrameLayout bottom = new FrameLayout(this);
        bottom.addView(params, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        bottom.addView(actionBox, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(140)));
        panel.addView(bottom);

        panelView = panel;
        arrangeSides();
        setContentView(root);
    }

    private View panelView;

    /** Puts the scale on the left (right-handed use) or the right (left-handed use). */
    private void arrangeSides() {
        root.removeAllViews();
        int scaleWidth = Math.round(getResources().getDisplayMetrics().widthPixels * 0.27f);
        LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(scaleWidth, ViewGroup.LayoutParams.MATCH_PARENT);
        LinearLayout.LayoutParams pp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
        if (leftHand) {
            root.addView(panelView, pp);
            root.addView(scaleView, sp);
        } else {
            root.addView(scaleView, sp);
            root.addView(panelView, pp);
        }
    }

    private static String[] evNames() {
        int n = (int) Math.round((EV_MAX - EV_MIN) * 3) + 1;
        String[] names = new String[n];
        for (int i = 0; i < n; i++) {
            double ev = EV_MIN + i / 3.0;
            names[i] = i % 3 == 0 ? String.valueOf((int) Math.round(ev)) : "·";
        }
        return names;
    }

    /** Focal lengths the pill steps through: 1 mm steps for short lenses, coarser for long ones. */
    private static final double[] FOCAL_STEPS = focalSteps();

    private static double[] focalSteps() {
        List<Double> v = new ArrayList<>();
        for (int f = 8; f <= 50; f++) v.add((double) f);
        for (int f = 52; f <= 100; f += 2) v.add((double) f);
        for (int f = 105; f <= 200; f += 5) v.add((double) f);
        for (int f = 210; f <= 400; f += 10) v.add((double) f);
        for (int f = 420; f <= 1200; f += 20) v.add((double) f);
        double[] out = new double[v.size()];
        for (int i = 0; i < out.length; i++) out[i] = v.get(i);
        return out;
    }

    private static int nearestFocalStep(double mm) {
        int best = 0;
        for (int i = 0; i < FOCAL_STEPS.length; i++) {
            if (Math.abs(FOCAL_STEPS[i] - mm) < Math.abs(FOCAL_STEPS[best] - mm)) best = i;
        }
        return best;
    }

    /**
     * A white pill that steps the focal length as it is dragged sideways. Each step clicks (haptic tick) and the
     * viewfinder jumps to the new crop, like the detents of a zoom ring.
     */
    private final class FocalPill extends View {
        private final android.graphics.Paint pill = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
        private final android.graphics.Paint dot = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
        private final android.graphics.Paint knob = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
        private final android.graphics.Paint label = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
        private float accumulated;
        private float lastX;

        FocalPill(Context c) {
            super(c);
            pill.setColor(Color.WHITE);
            dot.setColor(Color.rgb(110, 110, 110));
            knob.setColor(TAN_SOFT);
            label.setColor(INK);
            label.setTextAlign(android.graphics.Paint.Align.CENTER);
            label.setTextSize(dp(10));
        }

        @Override
        protected void onDraw(android.graphics.Canvas canvas) {
            float w = getWidth();
            float h = getHeight();
            canvas.drawRoundRect(new RectF(0, 0, w, h), h / 2, h / 2, pill);
            float r = h * 0.40f;
            canvas.drawCircle(w / 2 - r - dp(7), h / 2, dp(1.6f), dot);
            canvas.drawCircle(w / 2 + r + dp(7), h / 2, dp(1.6f), dot);
            canvas.drawCircle(w / 2, h / 2, r, knob);
            String s = String.valueOf(Math.round(focalMm));
            canvas.drawText(s, w / 2, h / 2 + label.getTextSize() * 0.36f, label);
        }

        @Override
        public boolean onTouchEvent(MotionEvent e) {
            switch (e.getAction()) {
                case MotionEvent.ACTION_DOWN:
                    lastX = e.getX();
                    accumulated = 0;
                    getParent().requestDisallowInterceptTouchEvent(true);
                    return true;
                case MotionEvent.ACTION_MOVE: {
                    accumulated += e.getX() - lastX;
                    lastX = e.getX();
                    float detent = dp(14);
                    int steps = (int) (accumulated / detent);
                    if (steps != 0) {
                        accumulated -= steps * detent;
                        int index = clampInt(nearestFocalStep(focalMm) + steps, 0, FOCAL_STEPS.length - 1);
                        if (FOCAL_STEPS[index] != focalMm) {
                            focalMm = FOCAL_STEPS[index];
                            performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK);
                            applyZoomAndRegions();
                            invalidate();
                        }
                    }
                    return true;
                }
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    save();
                    return true;
                default:
                    return super.onTouchEvent(e);
            }
        }
    }

    private GradientDrawable round(int color, float radiusDp) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(dp(radiusDp));
        return g;
    }

    private TextView text(String s, float sp, int color) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextColor(color);
        t.setTextSize(TypedValue.COMPLEX_UNIT_DIP, sp);
        t.setIncludeFontPadding(false);
        return t;
    }

    private TextView chip(String label, View.OnClickListener l) {
        TextView t = text(label, T_CHIP, Color.WHITE);
        t.setGravity(Gravity.CENTER);
        t.setSingleLine(true);
        t.setEllipsize(TextUtils.TruncateAt.END);
        t.setPadding(dp(6), 0, dp(6), 0);
        t.setBackground(new RippleDrawable(ColorStateList.valueOf(Color.argb(60, 255, 255, 255)), round(CHIP, 23), null));
        t.setOnClickListener(l);
        return t;
    }

    private LinearLayout.LayoutParams chipParams(float weight) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, dp(46), weight);
        p.setMargins(dp(3), 0, dp(3), 0);
        return p;
    }

    private IconView icon(int type, View.OnClickListener l) {
        IconView v = new IconView(this, type, INK);
        v.setBackground(new RippleDrawable(ColorStateList.valueOf(Color.argb(40, 0, 0, 0)), null,
                new ColorDrawable(Color.WHITE)));
        v.setOnClickListener(l);
        return v;
    }

    private NumberPicker wheel(String[] values, NumberPicker.OnValueChangeListener l) {
        NumberPicker np = new NumberPicker(this);
        np.setMinValue(0);
        np.setMaxValue(values.length - 1);
        np.setDisplayedValues(values);
        np.setWrapSelectorWheel(false);
        np.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
        np.setTextColor(INK);
        np.setTextSize(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, T_WHEEL, getResources().getDisplayMetrics()));
        np.setSelectionDividerHeight(0);
        np.setOnValueChangedListener(l);
        return np;
    }

    private View wheelLabel(String s, IconView lock, View.OnClickListener l) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.HORIZONTAL);
        box.setGravity(Gravity.CENTER);
        if (lock != null) box.addView(lock, new LinearLayout.LayoutParams(dp(16), dp(16)));
        TextView t = text(s, T_SMALL + 1, MUTED);
        t.setSingleLine(true);
        box.addView(t);
        if (l != null) box.setOnClickListener(l);
        return box;
    }

    // =========================================================================================================
    // Lifecycle and camera

    @Override
    protected void onResume() {
        super.onResume();
        resumed = true;
        if (lightSensors == null) lightSensors = new LightSensors(this);
        lightSensors.start();
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.CAMERA}, REQUEST_CAMERA);
        } else {
            startEngineIfReady();
        }
    }

    @Override
    protected void onDestroy() {
        analysisThread.execute(() -> {
            if (analyzer != null) analyzer.close();
            analyzer = null;
            if (skySegmenter != null) skySegmenter.close();
            skySegmenter = null;
        });
        analysisThread.shutdown();
        super.onDestroy();
    }

    @Override
    protected void onPause() {
        resumed = false;
        if (lightSensors != null) lightSensors.stop();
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
        engine.setHistogramEnabled(histogram);
        applyPreviewLook();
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
        measurePending = false;
        cancelPrecise();
    }

    /** Abandons a precise Measure in progress. */
    private void cancelPrecise() {
        if (!preciseWaiting && pendingFrame == null) return;
        progressLabel = null;
        endPrecise();
        pendingFrame = null;
        if (!analyzing && frozenView != null) unfreeze();
        if (measureTitle != null) refreshLockIcon();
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
        if (engine != null) {
            engine.setReference(reference);
            engine.setLuminanceMode(lumaMode);
            engine.setShadingMode(shadingMode);
            engine.setZoneDiagnostics(zoneDiag || sceneOn);
            engine.setHighlightPlacement(HIGHLIGHT_PLACES[highlightPlace]);
            applyColourCalibration();
            double[][] lin = loadLinearity(key);
            engine.setLinearity(lin == null ? null : lin[0], lin == null ? null : lin[1]);
        }
        applyZoomAndRegions();
        refreshAll();
    }

    private double[][] loadLinearity(String key) {
        String raw = prefs.getString("lin_" + key, "");
        if (raw.isEmpty()) return null;
        String[] parts = raw.split(",");
        double[] t = new double[parts.length];
        double[] e = new double[parts.length];
        try {
            for (int i = 0; i < parts.length; i++) {
                String[] te = parts[i].split(":");
                t[i] = Double.parseDouble(te[0]);
                e[i] = Double.parseDouble(te[1]);
            }
        } catch (RuntimeException ex) {
            return null;
        }
        return new double[][]{t, e};
    }

    /** "1/8 −0.1 · 1/4 −0.7" in stops, for the long exposures only. */
    private String linearitySummary(double[] t, double[] e) {
        List<String> out = new ArrayList<>();
        for (int i = 0; i < t.length; i++) {
            out.add(String.format(Locale.US, "%s %+.1f", ExposureMath.formatDuration(t[i]), ExposureMath.log2(e[i])));
        }
        return out.isEmpty() ? "无长曝光数据" : String.join(" · ", out) + " 档";
    }

    @Override
    public void onLinearityDone(boolean ok, double[] t, double[] e, String message) {
        if (!ok) {
            new AlertDialog.Builder(this).setTitle("长曝光检查失败").setMessage(message).setPositiveButton("好", null).show();
            return;
        }
        double worstStops = 0;
        for (double v : e) worstStops = Math.max(worstStops, Math.abs(ExposureMath.log2(v)));
        boolean apply = worstStops >= 0.15;
        if (!apply) {
            if (engineKey != null) prefs.edit().remove("lin_" + engineKey).apply();
            if (engine != null) engine.setLinearity(null, null);
        }
        if (apply && engineKey != null) {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < t.length; i++) {
                if (i > 0) sb.append(',');
                sb.append(t[i]).append(':').append(e[i]);
            }
            prefs.edit().putString("lin_" + engineKey, sb.toString()).apply();
        }
        String note = "实际进光（相对 " + ExposureMath.formatDuration(t[0]) + "）：\n" + linearitySummary(t, e)
                + (apply ? "\n\n不同曝光时间进光不成比例，已自动修正，暗处读数会更准。"
                : "\n\n各档都在 0.15 档以内，不需要修正（已清除旧的修正）。");
        new AlertDialog.Builder(this).setTitle("长曝光检查完成").setMessage(note).setPositiveButton("好", null).show();
    }

    @Override
    public void onReading(MeterEngine.Reading reading) {
        lastReading = reading;
        if (!reading.saturated) setPreviewGain(reading.previewUnderStops);
        if (zoneDiag && !frozen()) {
            double[] z = reading.zoneEv;
            if (z != null) {
                double[] shown = new double[z.length];
                for (int i = 0; i < z.length; i++) shown[i] = z[i] + fineSixths / 6.0;
                overlay.setZoneEv(shown);
            } else if (!reading.saturated) {
                overlay.setZoneEv(null);
            }
        }
        if (measurePending) {
            boolean waitedLong = android.os.SystemClock.uptimeMillis() - measurePendingSince > MEASURE_WAIT_MS;
            if ((reading.stable && !reading.saturated) || waitedLong) measure(waitedLong);
        }
        if (preciseWaiting) {
            boolean waitedLong = android.os.SystemClock.uptimeMillis() - preciseSince > PRECISE_WAIT_MS;
            if ((reading.precise && reading.stable && !reading.saturated) || waitedLong) {
                preciseWaiting = false;
                measure(true);
            }
            return;
        }
        if (analyzing) {
            refreshStatus();
            return;
        }
        boolean first = Double.isNaN(scaleEv) && reading.stable;
        double next = reading.ev100 + fineSixths / 6.0;
        // Live: ignore changes under about a sixth of a stop, so a reading sitting between two third-stop values does
        // not make the scale flick back and forth between them.
        boolean moved = Double.isNaN(scaleEv) || Math.abs(next - scaleEv) >= 0.15;
        if (((live && moved) || first) && !Double.isNaN(reading.ev100)) {
            scaleEv = next;
            measuredReading = reading;
            syncEvWheel();
        }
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
    // Framing: focal length crop, frame lines and metering regions

    /** 35 mm equivalent focal length the preview is framed for. */
    private double framingEq() {
        return focalMm * CameraProfile.FULL_FRAME_DIAGONAL / currentFormat().diagonal();
    }

    /** Film frame size as fractions of the phone's full frame (width, height). */
    private double[] frameFraction() {
        FilmFormat f = currentFormat();
        double eq = framingEq();
        if (f.isNone()) {
            double k = phoneEq / eq;
            return new double[]{k, k};
        }
        double w = landscapeFrame ? f.longSide : f.shortSide;
        double h = landscapeFrame ? f.shortSide : f.longSide;
        return ExposureMath.frameFraction(w, h, focalMm, phoneEq);
    }

    /** How much the preview is magnified so the frame nearly fills the visible part of the viewfinder. */
    private double zoom() {
        double[] f = frameFraction();
        float[] vis = previewBox != null ? previewBox.visibleFraction() : new float[]{1f, 1f};
        double fill = currentFormat().isNone() ? 1.0 : 0.94;
        return Math.max(1, Math.min(12, fill * Math.min(vis[0] / f[0], vis[1] / f[1])));
    }

    private boolean frameWiderThanPhone() {
        double[] f = frameFraction();
        return Math.max(f[0], f[1]) > 1.0;
    }

    /** The frame in view coordinates. */
    private RectF frameView() {
        double[] f = frameFraction();
        double z = zoom();
        return clampUnit(new RectF((float) (0.5 - f[0] * z / 2), (float) (0.5 - f[1] * z / 2),
                (float) (0.5 + f[0] * z / 2), (float) (0.5 + f[1] * z / 2)));
    }

    /** The frame in full-frame coordinates: the area whole-frame metering reads. */
    private RectF frameFull() {
        double[] f = frameFraction();
        return clampUnit(new RectF((float) (0.5 - f[0] / 2), (float) (0.5 - f[1] / 2),
                (float) (0.5 + f[0] / 2), (float) (0.5 + f[1] / 2)));
    }

    private static RectF clampUnit(RectF r) {
        return new RectF(Math.max(0f, r.left), Math.max(0f, r.top), Math.min(1f, r.right), Math.min(1f, r.bottom));
    }

    private float toFrame(float v) {
        return (float) (0.5 + (v - 0.5) / zoom());
    }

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
            overlay.setFrame(currentFormat().isNone() ? new RectF(0f, 0f, 1f, 1f) : frameView(), thirds);
        }
        sendRegions();
        refreshFormat();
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
        if (frozen() && !analyzing && !preciseWaiting) {
            unfreeze();
            refreshReading();
            return;
        }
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

    /** Preview white balance and black-and-white; the RAW metering itself is unaffected. */
    private void applyPreviewLook() {
        if (engine == null) return;
        int wb;
        switch (previewMode) {
            case 0: {
                Film f = currentFilm();
                boolean tungsten = f != null && f.type.equals(Film.CINE) && f.name.endsWith("T");
                wb = tungsten ? MeterEngine.WB_TUNGSTEN : MeterEngine.WB_DAYLIGHT;
                break;
            }
            case 2:
                wb = MeterEngine.WB_DAYLIGHT;
                break;
            case 3:
                wb = MeterEngine.WB_TUNGSTEN;
                break;
            default:
                wb = MeterEngine.WB_AUTO;
                break;
        }
        Film f = currentFilm();
        boolean bw = mono || (previewMode == 0 && f != null && f.type.equals(Film.BW));
        engine.setPreviewLook(wb, bw);
    }

    // =========================================================================================================
    // Display

    /** Live EV from the camera, with the calibration fine-tune applied. */
    private double liveEv() {
        if (lastReading == null || Double.isNaN(lastReading.ev100)) return Double.NaN;
        return lastReading.ev100 + fineSixths / 6.0;
    }

    private float previewGain = 1f;

    /**
     * Brightens the preview by [stops] (the phone exposure is held under mid-grey to keep lamps and windows from
     * clipping, which left the preview too dark to frame). Display only: the reading is unaffected.
     */
    private void setPreviewGain(double stops) {
        if (textureView == null) return;
        // The preview is gamma encoded, so a linear gain of 2^stops is about 2^(stops / 2.2) on its values.
        float g = (float) Math.pow(2, stops / 2.2);
        if (Math.abs(g / previewGain - 1) < 0.06f) return;
        previewGain = g;
        android.graphics.ColorMatrix cm = new android.graphics.ColorMatrix();
        cm.setScale(g, g, g, 1);
        android.graphics.Paint paint = new android.graphics.Paint();
        paint.setColorFilter(new android.graphics.ColorMatrixColorFilter(cm));
        textureView.setLayerPaint(paint);
    }

    /** Set when Measure is pressed while the reading is still settling; the next stable reading is taken. */
    private boolean measurePending;
    private long measurePendingSince;
    /** How long Measure waits for a settled reading before taking what there is (a scene can stay unsettled). */
    private static final long MEASURE_WAIT_MS = 2000;

    private void measure() {
        measure(false);
    }

    private void measure(boolean force) {
        if (preciseWaiting) return;
        if (!force && engine != null && lastReading != null && lastReading.timeCapped && startPrecise()) return;
        double ev = liveEv();
        if (!force && lastReading != null && (!lastReading.stable || lastReading.saturated)) {
            if (!measurePending) measurePendingSince = android.os.SystemClock.uptimeMillis();
            measurePending = true;
            setProgress("等待稳定", "读数还在变化，稳定后自动测光");
            return;
        }
        measurePending = false;
        if (Double.isNaN(ev)) {
            cancelPrecise();
            progressLabel = null;
            refreshLockIcon();
            Toast.makeText(this, "还没有读数", Toast.LENGTH_SHORT).show();
            return;
        }
        clearAdvice();
        if (sceneOn && lastReading != null && lastReading.zoneEv != null && wholeFrame() && startAnalysis(lastReading)) {
            return;
        }
        endPrecise();
        // Like a spot meter's hold: the frame and the reading stay frozen until the viewfinder is tapped, Live is
        // switched on, or Measure is pressed again.
        android.graphics.Bitmap still = pendingFrame != null ? pendingFrame : grabPreview();
        pendingFrame = null;
        if (still != null) showFrozen(still);
        live = false;
        progressLabel = null;
        showMeasuredZones(lastReading != null ? lastReading.zoneEv : null);
        measureTitle.performHapticFeedback(android.view.HapticFeedbackConstants.CONFIRM);
        refreshLockIcon();
        scaleEv = ev;
        measuredReading = lastReading;
        syncEvWheel();
        save();
        refreshReading();
    }

    /**
     * Low light: freeze the frame now (sharp, at the short framing exposure) and switch the phone to long
     * base-ISO exposures for the reading itself. False if the frame cannot be captured.
     */
    private boolean startPrecise() {
        android.graphics.Bitmap full = grabPreview();
        if (full == null || engine == null) return false;
        pendingFrame = full;
        showFrozen(full);
        preciseWaiting = true;
        preciseSince = android.os.SystemClock.uptimeMillis();
        measurePending = false;
        setProgress("精确测量", "暗光精确测量中，请拿稳手机");
        if (overlay != null) overlay.setZoneEv(null);
        engine.setPrecise(true);
        return true;
    }

    private void endPrecise() {
        preciseWaiting = false;
        if (engine != null) engine.setPrecise(false);
    }

    private android.graphics.Bitmap grabPreview() {
        int tw = textureView.getWidth();
        int th = textureView.getHeight();
        if (tw <= 0 || th <= 0) return null;
        try {
            return textureView.getBitmap(Math.max(1, tw / 2), Math.max(1, th / 2));
        } catch (Throwable e) {
            return null;
        }
    }

    private void showFrozen(android.graphics.Bitmap full) {
        frozenView.removeCallbacks(unfreeze);
        frozenView.setImageBitmap(full);
        // Show it zoomed like the live preview (the bitmap has no zoom transform).
        float z = (float) zoom();
        float vw = textureView.getWidth();
        float vh = textureView.getHeight();
        Matrix m = new Matrix();
        m.setScale(vw / full.getWidth(), vh / full.getHeight());
        m.postScale(z, z, vw / 2f, vh / 2f);
        frozenView.setImageMatrix(m);
        frozenView.setColorFilter(gainFilter(previewGain));
        frozenView.setVisibility(View.VISIBLE);
    }

    // =========================================================================================================
    // Scene recognition on Measure: freeze the frame and its zone readings, recognise the scene on device, then
    // suggest an exposure from the zones (the plain reading stays one tap away).

    private ExposureAdvisor.FilmKind filmKind() {
        Film f = currentFilm();
        if (f == null) return ExposureAdvisor.FilmKind.NEGATIVE;
        if (Film.SLIDE.equals(f.type)) return ExposureAdvisor.FilmKind.SLIDE;
        if (Film.BW.equals(f.type)) return ExposureAdvisor.FilmKind.BW;
        return ExposureAdvisor.FilmKind.NEGATIVE;
    }

    /**
     * Colour temperature of the light: the phone's colour sensor when it has one (it sees the light, not the
     * subject's colours), else the camera's white balance.
     */
    private double lightKelvin(MeterEngine.Reading r) {
        double k = lightSensors != null ? lightSensors.kelvin() : Double.NaN;
        return !Double.isNaN(k) ? k : r != null ? r.kelvin : Double.NaN;
    }

    /** Freezes the frame and starts recognition; false if there is no picture to work on. */
    private boolean startAnalysis(MeterEngine.Reading reading) {
        android.graphics.Bitmap full = pendingFrame != null ? pendingFrame : grabPreview();
        pendingFrame = null;
        endPrecise();
        if (full == null) return false;
        // getBitmap() returns the camera picture without the view's zoom transform: crop in full-frame
        // coordinates, the same area the zone readings cover.
        RectF fv = currentFormat().isNone() ? clampUnit(toFrame(new RectF(0f, 0f, 1f, 1f))) : frameFull();
        int x = Math.round(fv.left * full.getWidth());
        int y = Math.round(fv.top * full.getHeight());
        int cw = Math.max(1, Math.min(full.getWidth() - x, Math.round(fv.width() * full.getWidth())));
        int ch = Math.max(1, Math.min(full.getHeight() - y, Math.round(fv.height() * full.getHeight())));
        // The preview is held dark for highlights; brighten the picture the models see like the screen does.
        android.graphics.Bitmap crop = android.graphics.Bitmap.createBitmap(cw, ch, android.graphics.Bitmap.Config.ARGB_8888);
        android.graphics.Canvas c = new android.graphics.Canvas(crop);
        android.graphics.Paint paint = new android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG);
        paint.setColorFilter(gainFilter(previewGain));
        c.drawBitmap(full, new android.graphics.Rect(x, y, x + cw, y + ch), new android.graphics.Rect(0, 0, cw, ch), paint);

        showFrozen(full);
        analyzing = true;
        setProgress("识别中", "正在识别场景…");
        overlay.setAnalysis(null, 0, 0, null, null);

        final double[] zones = reading.zoneEv.clone();
        final double[] fineEv = reading.fineEv;
        final float[] fineX = reading.fineX;
        final float[] fineY = reading.fineY;
        lastAnalysedZones = zones;
        final double rawEv = reading.ev100;
        final ExposureAdvisor.FilmKind kind = filmKind();
        final ExposureAdvisor.Intent intent = ExposureAdvisor.Intent.values()[sceneIntent];
        final boolean sky = skyOn;
        final boolean classify = classifyOn;
        final boolean objects = objectsOn;
        final boolean faces = facesOn;
        Film film = currentFilm();
        final double filmOver = filmCompOn && film != null ? film.overStopsAt(currentIso()) : 0;
        final boolean tungstenFilm = film != null && film.tungsten();
        final double kelvin = !filmCompOn ? Double.NaN
                : lightSource == 1 ? 5500 : lightSource == 2 ? 3200
                : ExposureAdvisor.brightnessPrior(lightKelvin(reading), ExposureAdvisor.matrixEv(zones, null));
        analysisThread.execute(() -> {
            SkyDetector.Result skyResult = null;
            SceneAnalyzer.Result found;
            String skyError = null;
            SkySegmenter.Map sceneMap = null;
            try {
                if (!skyModelFailed) {
                    try {
                        if (skySegmenter == null) skySegmenter = new SkySegmenter(this);
                        sceneMap = skySegmenter.analyze(crop);
                        if (sky) skyResult = sceneMap.sky;
                    } catch (Throwable e) {
                        skyModelFailed = true;
                        skyError = "天空模型不可用，改用规则判断";
                        android.util.Log.w("Lightless", "sky model", e);
                    }
                }
                if (sky && skyResult == null) {
                    int sw = 120;
                    int sh = Math.max(1, Math.round(sw * (float) crop.getHeight() / crop.getWidth()));
                    android.graphics.Bitmap small = android.graphics.Bitmap.createScaledBitmap(crop, sw, sh, true);
                    int[] px = new int[sw * sh];
                    small.getPixels(px, 0, sw, 0, 0, sw, sh);
                    skyResult = SkyDetector.detect(px, sw, sh, zones);
                }
                if (analyzer == null) analyzer = new SceneAnalyzer(this);
                found = analyzer.analyze(crop, objects, faces, classify);
                for (ExposureAdvisor.Subject subject : found.subjects) {
                    subject.ev = ExposureAdvisor.fineMean(fineEv, fineX, fineY, subject.box);
                }
            } catch (Throwable e) {
                found = new SceneAnalyzer.Result();
                found.errors.add("识别出错");
            }
            if (skyError != null) found.errors.add(skyError);
            double[] lights = null;
            if (sceneMap != null) {
                // Beaches and water from how much of the frame they cover, not from a label for the whole picture.
                found.tags.remove("beach");
                if (classify) {
                    double sand = sceneMap.share[SkySegmenter.SAND];
                    double water = sceneMap.share[SkySegmenter.WATER];
                    if (sand >= 0.08 && sand + water >= 0.35) found.tags.add("beach");
                    else if (water >= 0.35) found.tags.add("water");
                }
                lights = sceneMap.zones[SkySegmenter.LIGHT];
            }
            ExposureAdvisor.Advice a = ExposureAdvisor.advise(zones, skyResult != null ? skyResult.zoneFraction : null,
                    found.subjects, found.tags, kind, intent, filmOver, tungstenFilm, kelvin, lights);
            final SkyDetector.Result skyFinal = skyResult;
            final SceneAnalyzer.Result foundFinal = found;
            runOnUiThread(() -> showAdvice(a, rawEv, skyFinal, foundFinal));
        });
        return true;
    }

    private static android.graphics.ColorMatrixColorFilter gainFilter(float g) {
        android.graphics.ColorMatrix cm = new android.graphics.ColorMatrix();
        cm.setScale(g, g, g, 1);
        return new android.graphics.ColorMatrixColorFilter(cm);
    }

    private void showAdvice(ExposureAdvisor.Advice a, double rawEv, SkyDetector.Result sky, SceneAnalyzer.Result found) {
        analyzing = false;
        if (isFinishing() || isDestroyed()) return;
        if (Double.isNaN(a.ev)) {
            // Nothing to suggest: fall back to the plain reading, as without recognition.
            progressLabel = null;
            unfreeze();
            live = false;
            measuredReading = lastReading;
            if (!Double.isNaN(rawEv)) scaleEv = rawEv + fineSixths / 6.0;
            syncEvWheel();
            refreshLockIcon();
            save();
            refreshReading();
            return;
        }
        advice = a;
        adviceRawEv = rawEv;
        adviceShowingRaw = !preferAdvice;
        live = false;
        measuredReading = lastReading;
        scaleEv = (preferAdvice ? a.ev : rawEv) + fineSixths / 6.0;
        progressLabel = null;
        showMeasuredZones(zonesOf(a));
        syncEvWheel();
        overlay.setAnalysis(sky != null ? sky.mask : null, sky != null ? sky.cols : 0, sky != null ? sky.rows : 0,
                found.subjects, a.subject);
        measureTitle.performHapticFeedback(android.view.HapticFeedbackConstants.CONFIRM);
        refreshLockIcon();
        save();
        refreshReading();
        if (!found.errors.isEmpty()) {
            Toast.makeText(this, TextUtils.join("，", found.errors), Toast.LENGTH_SHORT).show();
        }
    }

    /** The zone numbers of the measurement, frozen with the frame (diagnostics only). */
    private void showMeasuredZones(double[] zones) {
        if (!zoneDiag || overlay == null) return;
        if (zones == null) {
            overlay.setZoneEv(null);
            return;
        }
        double[] shown = new double[zones.length];
        for (int i = 0; i < zones.length; i++) shown[i] = zones[i] + fineSixths / 6.0;
        overlay.setZoneEv(shown);
    }

    private double[] lastAnalysedZones;

    private double[] zonesOf(ExposureAdvisor.Advice a) {
        return lastAnalysedZones;
    }

    private boolean frozen() {
        return frozenView != null && frozenView.getVisibility() == View.VISIBLE;
    }

    private void unfreeze() {
        frozenView.removeCallbacks(unfreeze);
        frozenView.setVisibility(View.GONE);
        frozenView.setImageBitmap(null);
        overlay.setAnalysis(null, 0, 0, null, null);
    }

    /**
     * The 测光 / 推荐 switch in the top bar: which value Measure puts on the scale, the meter reading or the
     * suggestion from scene recognition. It is a standing choice; after a Measure it also switches the value shown.
     */
    private LinearLayout buildSourceSwitch() {
        LinearLayout sw = new LinearLayout(this);
        sw.setOrientation(LinearLayout.HORIZONTAL);
        sw.setGravity(Gravity.CENTER);
        sw.setBackground(round(CHIP, 23));
        sw.setPadding(dp(4), dp(4), dp(4), dp(4));
        sourceMeter = text("测光", T_SMALL + 2, Color.WHITE);
        sourceAdvice = text("推荐", T_SMALL + 2, Color.WHITE);
        for (TextView t : new TextView[]{sourceMeter, sourceAdvice}) {
            t.setGravity(Gravity.CENTER);
            t.setSingleLine(true);
            sw.addView(t, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
        }
        sourceMeter.setOnClickListener(v -> setSource(false));
        sourceAdvice.setOnClickListener(v -> setSource(true));
        return sw;
    }

    private void setSource(boolean useAdvice) {
        boolean available = advice != null && !live;
        if (useAdvice && !available && !sceneOn) {
            Toast.makeText(this, "推荐需要打开 设置 → 场景识别", Toast.LENGTH_SHORT).show();
        }
        if (preferAdvice != useAdvice) {
            preferAdvice = useAdvice;
            save();
        }
        if (available && adviceShowingRaw == useAdvice) toggleAdvice();
        else refreshSourceSwitch();
    }

    private void refreshSourceSwitch() {
        if (sourceSwitch == null) return;
        boolean available = advice != null && !live;
        boolean showingAdvice = available ? !adviceShowingRaw : preferAdvice;
        for (TextView t : new TextView[]{sourceMeter, sourceAdvice}) {
            boolean on = (t == sourceAdvice) == showingAdvice;
            GradientDrawable bg = new GradientDrawable();
            bg.setColor(on ? TAN : Color.TRANSPARENT);
            bg.setCornerRadius(dp(19));
            t.setBackground(bg);
            t.setTextColor(on ? INK : Color.rgb(170, 170, 170));
        }
        // No suggestion to show right now: the 推荐 half is dimmed (it still applies to the next Measure).
        sourceAdvice.setAlpha(available || !preferAdvice ? 1f : 0.55f);
    }

    /** Shows progress beside Measure and in the status line; null to clear. */
    private void setProgress(String label, String line) {
        progressLabel = label;
        progressLine = line;
        refreshStatus();
    }

    /** Switches the scale between the suggestion and the plain reading. */
    private void toggleAdvice() {
        if (advice == null) return;
        adviceShowingRaw = !adviceShowingRaw;
        scaleEv = (adviceShowingRaw ? adviceRawEv : advice.ev) + fineSixths / 6.0;
        syncEvWheel();
        measureStatus.performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK);
        refreshReading();
    }

    private void clearAdvice() {
        advice = null;
        adviceShowingRaw = false;
        if (frozenView != null && !analyzing && pendingFrame == null) unfreeze();
    }

    private void syncEvWheel() {
        if (evWheel == null || Double.isNaN(scaleEv)) return;
        evWheel.setValue(clampInt((int) Math.round((scaleEv - EV_MIN) * 3), 0, evWheel.getMaxValue()));
    }

    private void refreshLockIcon() {
        lockIcon.setIcon(live ? IconView.LOCK_OPEN : IconView.LOCK_CLOSED);
        measureTitle.setText(live ? "Live" : "Measure");
    }

    private void refreshAll() {
        Film film = currentFilm();
        modeChip.setText(MODE_SHORT[modeIndex]);
        gridIcon.setColor(thirds ? INK : MUTED);
        refreshLockIcon();
        isoWheel.setValue(nearestIsoIndex(currentIso()));
        compWheel.setValue(clampInt(compThirds + 9, 0, 18));
        filterWheel.setValue(clampInt(filterThirds, 0, 30));
        isoWheel.setEnabled(!isoLocked);
        compWheel.setEnabled(!compLocked);
        filterWheel.setEnabled(!filterLocked);
        isoLock.setIcon(isoLocked ? IconView.LOCK_CLOSED : IconView.LOCK_OPEN);
        isoLock.setColor(isoLocked ? INK : MUTED);
        compLock.setIcon(compLocked ? IconView.LOCK_CLOSED : IconView.LOCK_OPEN);
        compLock.setColor(compLocked ? INK : MUTED);
        filterLock.setIcon(filterLocked ? IconView.LOCK_CLOSED : IconView.LOCK_OPEN);
        filterLock.setColor(filterLocked ? INK : MUTED);
        syncEvWheel();
        refreshFormat();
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

    private void refreshFormat() {
        if (formatText == null) return;
        FilmFormat f = currentFormat();
        String name = f.isNone() ? "无框线" : f.name;
        formatText.setText(String.format(Locale.US, "%s: %.0fmm%s", name, focalMm, frameWiderThanPhone() ? " ⚠" : ""));
        focalPill.invalidate();
    }

    private void refreshReading() {
        if (scaleView == null) return;
        refreshBottom();
        buildScale(scaleEv);
        refreshStatus();
        refreshPointOverlay();
        histView.setVisibility(histogram ? View.VISIBLE : View.INVISIBLE);
        MeterEngine.Reading shown = frozen() && measuredReading != null ? measuredReading : lastReading;
        histView.setBins(histogram && shown != null ? shown.histogram : null);
    }

    /** Updates the slide rule for [ev] (EV100). */
    private void buildScale(double ev) {
        CameraProfile p = activeProfile();
        double widest = pinhole ? 90 : p != null ? p.maxAperture : 1.4;
        double narrowest = pinhole ? 512 : p != null ? p.minAperture : 22;
        ExposureMath.Scale apertures = ExposureMath.apertureScale(apertureStep).between(widest, narrowest);
        ExposureMath.Scale shutters = ExposureMath.shutterScale(shutterStep)
                .between(p != null && !pinhole ? p.fastest : 1.0 / 8000, p != null && !pinhole ? p.slowest : 60);
        boolean bulb = pinhole || p == null || p.bulb;
        scaleView.configure(apertures, shutters, bulb, currentFilm(), interLabels, leftHand);
        double evAtIso = Double.isNaN(ev) ? Double.NaN
                : ev + ExposureMath.log2(currentIso() / 100.0) - totalCompStops();
        scaleView.setEv(evAtIso);
    }

    private void refreshStatus() {
        List<String> lines = new ArrayList<>();
        refreshSourceSwitch();
        if (progressLabel != null) {
            busyText.setText(progressLabel);
            busyText.setVisibility(View.VISIBLE);
            measureStatus.setText(progressLine);
            return;
        }
        busyText.setText("测量中");
        if (advice != null && !live) {
            double rec = advice.ev + fineSixths / 6.0;
            double met = adviceRawEv + fineSixths / 6.0;
            String[] l = advice.summaryLines();
            if (adviceShowingRaw) {
                measureStatus.setText(String.format(Locale.US, "测光读数 · EV %.1f\n推荐 EV %.1f · %s", met, rec, l[0]));
            } else {
                String extras = advice.extras();
                measureStatus.setText(extras.isEmpty()
                        ? String.format(Locale.US, "推荐 · EV %.1f · %s\n%s · 测光 EV %.1f", rec, l[0], l[1], met)
                        : String.format(Locale.US, "推荐 · EV %.1f · %s\n%s · 含%s", rec, l[0], l[1], extras));
            }
            busyText.setVisibility(View.INVISIBLE);
            return;
        }
        if (frozen() && !live && !Double.isNaN(scaleEv)) {
            measureStatus.setText(String.format(Locale.US, "测光读数 · EV %.1f（已定格）\n点画面继续取景", scaleEv));
            busyText.setVisibility(View.INVISIBLE);
            return;
        }
        String points = pointSummary(scaleEv, totalCompStops());
        if (points != null) lines.add(points);
        MeterEngine.Reading r = lastReading;
        double ev = liveEv();
        boolean busy = r == null || r.saturated || !r.stable || Double.isNaN(ev);
        boolean dark = r != null && r.belowRange;
        busyText.setVisibility(busy && !dark ? View.VISIBLE : View.INVISIBLE);
        if (r != null) {
            String state;
            if (r.saturated) state = "画面过亮，正在调整";
            else if (r.belowRange) state = "光线低于测量下限";
            else if (Double.isNaN(ev)) state = "EV —";
            else state = String.format(Locale.US, "EV %.1f", ev);
            // Show any colour correction on the main screen, so every screenshot carries it.
            if (Math.abs(r.colourStops) >= 0.05) {
                state += String.format(Locale.US, " · 光色修正 %+.1f", r.colourStops);
            }
            double k = lightKelvin(r);
            if (!Double.isNaN(k)) state += String.format(Locale.US, " · 约 %dK", Math.round(k / 100) * 100);
            else if (!Double.isNaN(r.redGreen)) state += String.format(Locale.US, " · R/G %.2f", r.redGreen);
            lines.add(state);
            if (r.gainRaised) lines.add("极暗：手机已提高 ISO，建议用参考表核对");
        } else if (modeIndex == MeterEngine.METER_MULTI && multiPoints.isEmpty()) {
            lines.add("点按取景画面添加测光点");
        }
        if (!calibrated && engineKey != null) lines.add("未校准：设置 → 校准");
        if (scaleView.anyCorrected) lines.add("* 已按倒易律补偿");
        if (scaleView.anyUnsupported) lines.add("! 超出胶卷的倒易律数据");
        measureStatus.setText(String.join("\n", lines.subList(0, Math.min(3, lines.size()))));
    }

    // ---- Multi-spot and auto-zone

    private MeterEngine.Reading pointReading() {
        MeterEngine.Reading r = live ? lastReading : measuredReading;
        if (r == null || r.pointEv == null || r.pointEv.length == 0 || !pointMode()) return null;
        if (modeIndex == MeterEngine.METER_MULTI && r.pointEv.length != multiPoints.size()) return null;
        if (modeIndex == MeterEngine.METER_AUTO_ZONE && r.pointX == null) return null;
        return r;
    }

    /** Stops each point sits above (+) or below (-) mid-grey at the exposure on the scale. */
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
        boolean over = false;
        boolean under = false;
        for (double v : rel) {
            if (v > SLIDE_LATITUDE) over = true;
            if (v < -SLIDE_LATITUDE) under = true;
        }
        StringBuilder sb = new StringBuilder();
        if (rel.length >= 2) sb.append(String.format(Locale.US, "SBR %.1f 档", ExposureMath.brightnessRange(r.pointEv)));
        if (over) sb.append(sb.length() > 0 ? " · " : "").append("高光会死白");
        if (under) sb.append(sb.length() > 0 ? " · " : "").append("暗部会死黑");
        return sb.length() > 0 ? sb.toString() : null;
    }

    private void refreshPointOverlay() {
        if (overlay == null) return;
        if (!pointMode()) {
            overlay.setPoints(new float[0], new float[0], new String[0], new int[0], SPOT_HALF_WIDTH);
            return;
        }
        double[] rel = pointPlacements(scaleEv, totalCompStops());
        MeterEngine.Reading r = live ? lastReading : measuredReading;
        float[] xs;
        float[] ys;
        if (modeIndex == MeterEngine.METER_MULTI) {
            xs = new float[multiPoints.size()];
            ys = new float[multiPoints.size()];
            for (int i = 0; i < xs.length; i++) {
                xs[i] = multiPoints.get(i)[0];
                ys[i] = multiPoints.get(i)[1];
            }
        } else if (r != null && r.pointX != null) {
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

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (keyCode == KeyEvent.KEYCODE_VOLUME_DOWN) {
            if (event.getRepeatCount() == 0) measure();
            return true;
        }
        return super.onKeyDown(keyCode, event);
    }

    private void cycleMode() {
        modeIndex = (modeIndex + 1) % MODE_NAMES.length;
        save();
        applyZoomAndRegions();
        refreshAll();
    }

    // =========================================================================================================
    // Recording shots: after a Measure the wheels give way to 记录 and 继续取景, as on Zone. A shot is recorded
    // only when the user says so, so repeated Measures to check the reading leave nothing behind.

    private ShotLog log() {
        if (shotLog == null) shotLog = new ShotLog(new java.io.File(getFilesDir(), "shots"));
        return shotLog;
    }

    private View buildActionBox() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);

        LinearLayout record = new LinearLayout(this);
        record.setOrientation(LinearLayout.VERTICAL);
        record.setGravity(Gravity.CENTER);
        record.setBackground(new RippleDrawable(ColorStateList.valueOf(Color.argb(40, 0, 0, 0)), round(TAN, 30), null));
        TextView recordTitle = text("记录", T_TITLE, INK);
        recordTitle.setGravity(Gravity.CENTER);
        record.addView(recordTitle);
        recordSub = text("", T_LABEL, INK);
        recordSub.setGravity(Gravity.CENTER);
        recordSub.setPadding(0, dp(6), 0, 0);
        recordSub.setSingleLine(true);
        record.addView(recordSub);
        record.setOnClickListener(v -> showRecordDialog());

        LinearLayout resume = new LinearLayout(this);
        resume.setOrientation(LinearLayout.VERTICAL);
        resume.setGravity(Gravity.CENTER);
        resume.setBackground(new RippleDrawable(ColorStateList.valueOf(Color.argb(40, 0, 0, 0)),
                round(Color.WHITE, 30), null));
        TextView resumeTitle = text("继续取景", T_TITLE, INK);
        resumeTitle.setGravity(Gravity.CENTER);
        resume.addView(resumeTitle);
        TextView resumeSub = text("读数保留在刻度上", T_LABEL, MUTED_INK);
        resumeSub.setGravity(Gravity.CENTER);
        resumeSub.setPadding(0, dp(6), 0, 0);
        resumeSub.setSingleLine(true);
        resume.addView(resumeSub);
        resume.setOnClickListener(v -> {
            if (analyzing || preciseWaiting) return;
            unfreeze();
            refreshReading();
        });

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
        lp.setMargins(0, 0, dp(5), 0);
        row.addView(record, lp);
        LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
        rp.setMargins(dp(5), 0, 0, 0);
        row.addView(resume, rp);
        box.addView(row, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(108)));

        rollLine = text("", T_SMALL + 1, MUTED);
        rollLine.setGravity(Gravity.CENTER);
        rollLine.setSingleLine(true);
        rollLine.setEllipsize(TextUtils.TruncateAt.END);
        rollLine.setOnClickListener(v -> showLogPage());
        box.addView(rollLine, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(32)));
        return box;
    }

    /** The record buttons while a Measure is held on screen; the wheels otherwise. */
    private void refreshBottom() {
        if (actionBox == null) return;
        boolean held = frozen() && !live && !analyzing && !preciseWaiting && progressLabel == null
                && !Double.isNaN(scaleEv);
        actionBox.setVisibility(held ? View.VISIBLE : View.GONE);
        paramsBox.setVisibility(held ? View.INVISIBLE : View.VISIBLE);
        if (held) {
            recordSub.setText("第 " + nextFrame + " 张");
            rollLine.setText("第 " + rollNo + " 卷 · 已记 " + log().count(rollNo) + " 张 · 查看记录 ›");
        }
    }

    /** Shutter time shown for [aperture] at the EV on the scale, as the camera would be set; null if none. */
    private String shutterAt(double aperture) {
        if (Double.isNaN(scaleEv)) return null;
        CameraProfile p = activeProfile();
        ExposureMath.Scale shutters = ExposureMath.shutterScale(shutterStep)
                .between(p != null && !pinhole ? p.fastest : 1.0 / 8000, p != null && !pinhole ? p.slowest : 60);
        double t = ExposureMath.shutterFor(scaleEv, currentIso(), aperture, totalCompStops());
        if (shutters.size() == 0) return ExposureMath.formatDuration(t);
        double fastest = shutters.values[0];
        double slowest = shutters.values[shutters.size() - 1];
        if (t < fastest / Math.pow(2, 1.0 / 6)) return "<" + shutters.names[0];
        if (t <= slowest * Math.pow(2, 1.0 / 6)) return shutters.names[shutters.nearest(t)];
        Film film = currentFilm();
        if (film != null) {
            Film.Correction c = film.correct(t);
            if (c.corrected) return ExposureMath.formatDuration(c.seconds) + "*";
        }
        return ExposureMath.formatDuration(t);
    }

    private void showRecordDialog() {
        if (Double.isNaN(scaleEv)) return;
        Dialog d = new Dialog(this);
        d.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE);
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(dp(18), dp(16), dp(18), dp(12));
        body.setBackground(round(CARD, 24));

        final int[] frame = {nextFrame};
        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = text("", 18, Color.WHITE);
        Runnable showFrame = () -> title.setText("第 " + rollNo + " 卷 · 第 " + frame[0] + " 张");
        showFrame.run();
        head.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView minus = text("−", 20, TAN);
        TextView plus = text("+", 20, TAN);
        for (TextView t : new TextView[]{minus, plus}) {
            t.setGravity(Gravity.CENTER);
            t.setBackground(round(CARD_HI, 18));
            LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(dp(40), dp(36));
            bp.setMargins(dp(6), 0, 0, 0);
            head.addView(t, bp);
        }
        minus.setOnClickListener(v -> {
            frame[0] = Math.max(1, frame[0] - 1);
            showFrame.run();
        });
        plus.setOnClickListener(v -> {
            frame[0]++;
            showFrame.run();
        });
        body.addView(head);

        Film film = currentFilm();
        String source = advice != null && !adviceShowingRaw ? "推荐" : "测光";
        TextView info = text(String.format(Locale.US, "%s EV %.1f · %s · ISO %d", source, scaleEv,
                film != null ? film.displayName() : "未选胶卷", currentIso()), 13, MUTED);
        info.setPadding(0, dp(8), 0, dp(4));
        body.addView(info);
        body.addView(caption("点你实际用的光圈（快门按刻度算好，* 为倒易律补偿后）"));

        CameraProfile p = activeProfile();
        double widest = pinhole ? 90 : p != null ? p.maxAperture : 1.4;
        double narrowest = pinhole ? 512 : p != null ? p.minAperture : 22;
        ExposureMath.Scale apertures = ExposureMath.apertureScale(ExposureMath.STEP_FULL).between(widest, narrowest);
        int pick = apertures.size() > 0 ? apertures.nearest(lastAperture) : -1;
        LinearLayout list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        EditText note = field("备注（可不填）", InputType.TYPE_CLASS_TEXT);
        for (int i = 0; i < apertures.size(); i++) {
            final double n = apertures.values[i];
            final String an = "f/" + apertures.names[i];
            final String sh = shutterAt(n);
            boolean on = i == pick;
            LinearLayout item = new LinearLayout(this);
            item.setOrientation(LinearLayout.HORIZONTAL);
            item.setGravity(Gravity.CENTER_VERTICAL);
            item.setPadding(dp(14), dp(10), dp(14), dp(10));
            item.setBackground(new RippleDrawable(ColorStateList.valueOf(Color.argb(40, 255, 255, 255)),
                    round(on ? Color.rgb(77, 60, 40) : CARD_HI, 14), null));
            item.addView(text(an, 16, on ? TAN : Color.WHITE),
                    new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            item.addView(text(sh != null ? sh : "—", 16, on ? TAN : Color.WHITE));
            item.setOnClickListener(v -> {
                lastAperture = n;
                saveShot(frame[0], an, sh != null ? sh : "", note.getText().toString().trim());
                d.dismiss();
            });
            LinearLayout.LayoutParams ip = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            ip.setMargins(0, 0, 0, dp(6));
            list.addView(item, ip);
        }
        ScrollView sv = new ScrollView(this);
        sv.addView(list);
        body.addView(sv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(250)));
        LinearLayout.LayoutParams np = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        np.setMargins(0, dp(10), 0, dp(4));
        body.addView(note, np);
        LinearLayout buttons = new LinearLayout(this);
        buttons.setOrientation(LinearLayout.HORIZONTAL);
        buttons.setGravity(Gravity.END);
        buttons.addView(outlineButton("取消", v -> d.dismiss()));
        View gap = new View(this);
        buttons.addView(gap, new LinearLayout.LayoutParams(dp(10), 1));
        buttons.addView(outlineButton("只记读数", v -> {
            saveShot(frame[0], "", "", note.getText().toString().trim());
            d.dismiss();
        }));
        body.addView(buttons);

        d.setContentView(body);
        if (d.getWindow() != null) {
            d.getWindow().setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            d.getWindow().setLayout(Math.round(getResources().getDisplayMetrics().widthPixels * 0.92f),
                    ViewGroup.LayoutParams.WRAP_CONTENT);
        }
        d.show();
    }

    private void saveShot(int frame, String aperture, String shutter, String note) {
        ShotLog.Shot s = new ShotLog.Shot();
        Film film = currentFilm();
        s.roll = rollNo;
        s.frame = frame;
        s.time = System.currentTimeMillis();
        s.film = film != null ? film.displayName() : "";
        s.iso = currentIso();
        s.comp = compThirds / 3.0;
        s.filter = filterThirds / 3.0;
        s.mode = MODE_SHORT[modeIndex];
        s.ev = scaleEv;
        boolean suggested = advice != null && !adviceShowingRaw;
        s.source = suggested ? "推荐" : "测光";
        if (advice != null) {
            s.meteredEv = adviceRawEv + fineSixths / 6.0;
            s.suggestedEv = advice.ev + fineSixths / 6.0;
            s.scene = advice.scene;
            s.extras = advice.extras();
        } else {
            s.meteredEv = scaleEv;
        }
        MeterEngine.Reading r = measuredReading != null ? measuredReading : lastReading;
        if (r != null) {
            s.kelvin = r.kelvin;
            if (r.zoneEv != null) s.zones = r.zoneEv.clone();
        }
        if (lastAnalysedZones != null && advice != null) s.zones = lastAnalysedZones.clone();
        s.aperture = aperture;
        s.shutter = shutter;
        s.note = note;
        s.picture = savePicture(s.time);
        log().add(s);
        nextFrame = frame + 1;
        save();
        refreshBottom();
        measureTitle.performHapticFeedback(android.view.HapticFeedbackConstants.CONFIRM);
        Toast.makeText(this, "已记录第 " + frame + " 张", Toast.LENGTH_SHORT).show();
    }

    /** A small picture of the frozen frame (the film's framing, brightened like the screen); "" if none. */
    private String savePicture(long time) {
        android.graphics.drawable.Drawable dr = frozenView.getDrawable();
        if (!(dr instanceof android.graphics.drawable.BitmapDrawable)) return "";
        android.graphics.Bitmap full = ((android.graphics.drawable.BitmapDrawable) dr).getBitmap();
        if (full == null) return "";
        try {
            RectF fv = currentFormat().isNone() ? clampUnit(toFrame(new RectF(0f, 0f, 1f, 1f))) : frameFull();
            int x = Math.round(fv.left * full.getWidth());
            int y = Math.round(fv.top * full.getHeight());
            int cw = Math.max(1, Math.min(full.getWidth() - x, Math.round(fv.width() * full.getWidth())));
            int ch = Math.max(1, Math.min(full.getHeight() - y, Math.round(fv.height() * full.getHeight())));
            int w = Math.min(360, cw);
            int h = Math.max(1, Math.round(w * (float) ch / cw));
            android.graphics.Bitmap out = android.graphics.Bitmap.createBitmap(w, h, android.graphics.Bitmap.Config.ARGB_8888);
            android.graphics.Canvas c = new android.graphics.Canvas(out);
            android.graphics.Paint paint = new android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG);
            paint.setColorFilter(gainFilter(previewGain));
            c.drawBitmap(full, new android.graphics.Rect(x, y, x + cw, y + ch), new android.graphics.Rect(0, 0, w, h), paint);
            java.io.File dir = log().dir();
            //noinspection ResultOfMethodCallIgnored
            dir.mkdirs();
            String name = "shot_" + time + ".jpg";
            try (java.io.FileOutputStream o = new java.io.FileOutputStream(new java.io.File(dir, name))) {
                out.compress(android.graphics.Bitmap.CompressFormat.JPEG, 82, o);
            }
            return name;
        } catch (Throwable e) {
            return "";
        }
    }

    // ---- Light sensors: what the phone offers beyond the camera (diagnostics on the settings page)

    private TextView sensorText;
    private android.hardware.SensorEventListener sensorListener;
    private final java.util.Map<android.hardware.Sensor, float[]> sensorValues = new java.util.LinkedHashMap<>();

    /** Sensors that measure light: the ambient light sensor and any colour, spectral or flicker sensors. */
    private List<android.hardware.Sensor> lightSensors() {
        android.hardware.SensorManager sm = (android.hardware.SensorManager) getSystemService(SENSOR_SERVICE);
        List<android.hardware.Sensor> out = new ArrayList<>();
        if (sm == null) return out;
        for (android.hardware.Sensor s : sm.getSensorList(android.hardware.Sensor.TYPE_ALL)) {
            String key = (s.getName() + " " + s.getStringType() + " " + s.getVendor()).toLowerCase(Locale.US);
            if (s.getType() == android.hardware.Sensor.TYPE_LIGHT || key.contains("light") || key.contains("color")
                    || key.contains("colour") || key.contains("rgb") || key.contains("cct")
                    || key.contains("spectr") || key.contains("flicker") || key.contains("als")
                    || key.contains("lux")) {
                out.add(s);
            }
        }
        return out;
    }

    private void startSensorProbe() {
        stopSensorProbe();
        android.hardware.SensorManager sm = (android.hardware.SensorManager) getSystemService(SENSOR_SERVICE);
        List<android.hardware.Sensor> list = lightSensors();
        sensorValues.clear();
        for (android.hardware.Sensor s : list) sensorValues.put(s, null);
        if (sm == null || list.isEmpty()) {
            if (sensorText != null) sensorText.setText("没有找到光线类传感器");
            return;
        }
        sensorListener = new android.hardware.SensorEventListener() {
            @Override
            public void onSensorChanged(android.hardware.SensorEvent e) {
                sensorValues.put(e.sensor, e.values.clone());
                showSensorValues();
            }

            @Override
            public void onAccuracyChanged(android.hardware.Sensor sensor, int accuracy) {
            }
        };
        for (android.hardware.Sensor s : list) {
            try {
                sm.registerListener(sensorListener, s, android.hardware.SensorManager.SENSOR_DELAY_UI);
            } catch (RuntimeException ignored) {
            }
        }
        showSensorValues();
    }

    private void stopSensorProbe() {
        android.hardware.SensorManager sm = (android.hardware.SensorManager) getSystemService(SENSOR_SERVICE);
        if (sm != null && sensorListener != null) sm.unregisterListener(sensorListener);
        sensorListener = null;
    }

    private void showSensorValues() {
        if (sensorText == null) return;
        StringBuilder b = new StringBuilder();
        for (java.util.Map.Entry<android.hardware.Sensor, float[]> e : sensorValues.entrySet()) {
            android.hardware.Sensor s = e.getKey();
            if (b.length() > 0) b.append("\n\n");
            b.append(s.getName()).append("（").append(s.getStringType()).append("，").append(s.getVendor()).append("）");
            float[] v = e.getValue();
            if (v == null) {
                b.append("\n  没有数据");
            } else {
                b.append("\n  ");
                for (int i = 0; i < v.length && i < 16; i++) {
                    if (i > 0) b.append(", ");
                    b.append(String.format(Locale.US, "%.1f", v[i]));
                }
            }
        }
        sensorText.setText(b.toString());
    }

    private void showLogPage() {
        LinearLayout body = pageBody();
        Dialog d = page("测光记录", body, true);
        Runnable[] rebuild = new Runnable[1];
        rebuild[0] = () -> {
            body.removeAllViews();
            Film film = currentFilm();
            LinearLayout now = card("正在拍");
            now.addView(text("第 " + rollNo + " 卷 · " + (film != null ? film.displayName() : "未选胶卷")
                    + " · 下一张第 " + nextFrame + " 张", 15, Color.WHITE));
            now.addView(caption("按 Measure 后点「记录」保存当时的读数和画面。换胶卷会自动开新卷。"));
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.addView(outlineButton("换新卷", v -> new AlertDialog.Builder(this)
                    .setMessage("开始第 " + (rollNo + 1) + " 卷，从第 1 张记起？")
                    .setPositiveButton("开始", (x, w) -> {
                        rollNo++;
                        nextFrame = 1;
                        save();
                        rebuild[0].run();
                    }).setNegativeButton("取消", null).show()));
            View gap = new View(this);
            row.addView(gap, new LinearLayout.LayoutParams(dp(10), 1));
            row.addView(outlineButton("导出本卷", v -> shareCsv(log().roll(rollNo), "第 " + rollNo + " 卷")));
            View gap2 = new View(this);
            row.addView(gap2, new LinearLayout.LayoutParams(dp(10), 1));
            row.addView(outlineButton("导出全部", v -> {
                List<ShotLog.Shot> all = new ArrayList<>(log().shots());
                all.sort((a, b) -> a.roll != b.roll ? Integer.compare(a.roll, b.roll) : Integer.compare(a.frame, b.frame));
                shareCsv(all, "全部记录");
            }));
            now.addView(row);
            body.addView(now, cardParams());

            List<ShotLog.Shot> shots = log().shots();
            if (shots.isEmpty()) {
                body.addView(caption("还没有记录。"));
                return;
            }
            java.util.TreeSet<Integer> rolls = new java.util.TreeSet<>(java.util.Collections.reverseOrder());
            for (ShotLog.Shot s : shots) rolls.add(s.roll);
            for (int roll : rolls) {
                List<ShotLog.Shot> list = log().roll(roll);
                TextView h = text("第 " + roll + " 卷 · " + list.size() + " 张"
                        + (list.isEmpty() ? "" : " · " + list.get(0).film), 14, TAN);
                h.setPadding(dp(4), dp(6), 0, dp(8));
                body.addView(h);
                for (int i = list.size() - 1; i >= 0; i--) {
                    ShotLog.Shot s = list.get(i);
                    body.addView(shotItem(s, () -> new AlertDialog.Builder(this)
                            .setMessage("删除第 " + s.roll + " 卷第 " + s.frame + " 张的记录？")
                            .setPositiveButton("删除", (x, w) -> {
                                log().remove(s);
                                rebuild[0].run();
                            }).setNegativeButton("取消", null).show()));
                }
            }
            View gap3 = new View(this);
            body.addView(gap3, new LinearLayout.LayoutParams(1, dp(12)));
            body.addView(outlineButton("清空全部记录", v -> new AlertDialog.Builder(this)
                    .setMessage("删除所有记录和图片？卷号从 1 重新开始。")
                    .setPositiveButton("清空", (x, w) -> {
                        log().clear();
                        rollNo = 1;
                        nextFrame = 1;
                        save();
                        rebuild[0].run();
                    }).setNegativeButton("取消", null).show()));
        };
        rebuild[0].run();
        d.setOnDismissListener(x -> refreshAll());
    }

    private View shotItem(ShotLog.Shot s, Runnable onLongPress) {
        LinearLayout item = new LinearLayout(this);
        item.setOrientation(LinearLayout.HORIZONTAL);
        item.setGravity(Gravity.CENTER_VERTICAL);
        item.setPadding(dp(10), dp(10), dp(14), dp(10));
        item.setBackground(new RippleDrawable(ColorStateList.valueOf(Color.argb(40, 255, 255, 255)), round(CARD, 18), null));
        android.widget.ImageView pic = new android.widget.ImageView(this);
        pic.setScaleType(android.widget.ImageView.ScaleType.CENTER_CROP);
        pic.setBackground(round(Color.BLACK, 8));
        pic.setClipToOutline(true);
        if (!s.picture.isEmpty()) {
            java.io.File f = new java.io.File(log().dir(), s.picture);
            if (f.exists()) pic.setImageBitmap(android.graphics.BitmapFactory.decodeFile(f.getPath()));
        }
        LinearLayout.LayoutParams pp = new LinearLayout.LayoutParams(dp(72), dp(54));
        pp.setMargins(0, 0, dp(12), 0);
        item.addView(pic, pp);
        LinearLayout texts = new LinearLayout(this);
        texts.setOrientation(LinearLayout.VERTICAL);
        texts.addView(text(s.title(), 15, Color.WHITE));
        TextView dt = text(s.detail(), 12, MUTED);
        dt.setPadding(0, dp(4), 0, 0);
        dt.setMaxLines(3);
        texts.addView(dt);
        item.addView(texts, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        item.setOnLongClickListener(v -> {
            onLongPress.run();
            return true;
        });
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        p.setMargins(0, 0, 0, dp(8));
        item.setLayoutParams(p);
        return item;
    }

    private void shareCsv(List<ShotLog.Shot> shots, String title) {
        if (shots.isEmpty()) {
            Toast.makeText(this, "没有可导出的记录", Toast.LENGTH_SHORT).show();
            return;
        }
        android.content.Intent send = new android.content.Intent(android.content.Intent.ACTION_SEND);
        send.setType("text/plain");
        send.putExtra(android.content.Intent.EXTRA_SUBJECT, "Lightless 测光记录 · " + title);
        send.putExtra(android.content.Intent.EXTRA_TEXT, ShotLog.csv(shots));
        startActivity(android.content.Intent.createChooser(send, "导出" + title));
    }

    // =========================================================================================================
    // Pages

    /** A full-screen page: back arrow and title on a dark bar, then the body. */
    private Dialog page(String title, View body, boolean scroll) {
        Dialog d = new Dialog(this, android.R.style.Theme_DeviceDefault_NoActionBar);
        LinearLayout pageRoot = new LinearLayout(this);
        pageRoot.setOrientation(LinearLayout.VERTICAL);
        pageRoot.setBackgroundColor(Color.rgb(17, 18, 20));
        pageRoot.setOnApplyWindowInsetsListener((v, insets) -> {
            android.graphics.Insets bars = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.ime());
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom);
            return WindowInsets.CONSUMED;
        });
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setBackgroundColor(Color.rgb(30, 32, 37));
        header.setPadding(dp(6), dp(10), dp(16), dp(10));
        TextView back = text("←", 22, Color.WHITE);
        back.setGravity(Gravity.CENTER);
        back.setOnClickListener(v -> d.dismiss());
        header.addView(back, new LinearLayout.LayoutParams(dp(48), dp(40)));
        header.addView(text(title, 20, Color.WHITE));
        pageRoot.addView(header);
        if (scroll) {
            ScrollView sv = new ScrollView(this);
            sv.addView(body);
            pageRoot.addView(sv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        } else {
            pageRoot.addView(body, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        }
        d.setContentView(pageRoot);
        if (d.getWindow() != null) {
            d.getWindow().setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
            d.getWindow().setBackgroundDrawable(new ColorDrawable(Color.rgb(17, 18, 20)));
        }
        d.show();
        return d;
    }

    private LinearLayout pageBody() {
        LinearLayout b = new LinearLayout(this);
        b.setOrientation(LinearLayout.VERTICAL);
        b.setPadding(dp(16), dp(16), dp(16), dp(32));
        return b;
    }

    /** A rounded card with a tan section title. */
    private LinearLayout card(String title) {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setPadding(dp(16), dp(14), dp(16), dp(14));
        c.setBackground(round(CARD, 22));
        if (title != null) {
            TextView t = text(title, 14, TAN);
            t.setPadding(0, 0, 0, dp(8));
            c.addView(t);
        }
        return c;
    }

    private LinearLayout.LayoutParams cardParams() {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        p.setMargins(0, 0, 0, dp(16));
        return p;
    }

    private TextView caption(String s) {
        TextView t = text(s, 12, MUTED);
        t.setPadding(0, dp(8), 0, dp(8));
        return t;
    }

    /** A segmented control; the selected option is tan with a check mark. */
    private View segmented(String[] options, int selected, java.util.function.IntConsumer onSelect) {
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        GradientDrawable outline = new GradientDrawable();
        outline.setCornerRadius(dp(21));
        outline.setStroke(dp(1.5f), OUTLINE);
        outline.setColor(Color.rgb(24, 26, 30));
        bar.setBackground(outline);
        bar.setClipToOutline(true);
        bar.setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View view, Outline o) {
                o.setRoundRect(0, 0, view.getWidth(), view.getHeight(), dp(21));
            }
        });
        for (int i = 0; i < options.length; i++) {
            final int index = i;
            boolean on = i == selected;
            TextView t = text((on ? "✓  " : "") + options[i], T_BODY, on ? INK : Color.WHITE);
            t.setGravity(Gravity.CENTER);
            t.setBackgroundColor(on ? TAN : Color.TRANSPARENT);
            t.setOnClickListener(v -> onSelect.accept(index));
            bar.addView(t, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
            if (i < options.length - 1) {
                View div = new View(this);
                div.setBackgroundColor(OUTLINE);
                bar.addView(div, new LinearLayout.LayoutParams(dp(1), ViewGroup.LayoutParams.MATCH_PARENT));
            }
        }
        bar.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(42)));
        return bar;
    }

    private View switchRow(String label, boolean on, java.util.function.Consumer<Boolean> onChange) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(6), 0, dp(6));
        row.addView(text(label, T_BODY, Color.WHITE), new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        Switch sw = new Switch(this);
        sw.setChecked(on);
        sw.setThumbTintList(new ColorStateList(new int[][]{{android.R.attr.state_checked}, {}},
                new int[]{INK, Color.rgb(140, 140, 140)}));
        sw.setTrackTintList(new ColorStateList(new int[][]{{android.R.attr.state_checked}, {}},
                new int[]{TAN, Color.rgb(50, 52, 58)}));
        sw.setOnCheckedChangeListener((b, checked) -> onChange.accept(checked));
        row.addView(sw);
        return row;
    }

    private View divider() {
        View v = new View(this);
        v.setBackgroundColor(OUTLINE);
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1));
        p.setMargins(0, dp(8), 0, dp(8));
        v.setLayoutParams(p);
        return v;
    }

    /** An outlined pill button with tan text, as on a settings card. */
    private TextView outlineButton(String label, View.OnClickListener l) {
        TextView t = text(label, T_BODY, TAN);
        t.setGravity(Gravity.CENTER);
        t.setPadding(dp(18), dp(9), dp(18), dp(9));
        GradientDrawable g = new GradientDrawable();
        g.setCornerRadius(dp(28));
        g.setStroke(dp(1.5f), OUTLINE);
        t.setBackground(new RippleDrawable(ColorStateList.valueOf(Color.argb(40, 255, 255, 255)), g, null));
        t.setOnClickListener(l);
        return t;
    }

    /** A labelled value with an outlined button on the right. */
    private View valueRow(String label, String value, String button, View.OnClickListener l) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout texts = new LinearLayout(this);
        texts.setOrientation(LinearLayout.VERTICAL);
        texts.addView(text(label, 12, MUTED));
        TextView v = text(value, 16, Color.WHITE);
        v.setPadding(0, dp(4), 0, 0);
        v.setSingleLine(true);
        v.setEllipsize(TextUtils.TruncateAt.END);
        texts.addView(v);
        row.addView(texts, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        row.addView(outlineButton(button, l));
        return row;
    }

    /** A selectable list item: title and detail, highlighted and checked when selected. */
    private LinearLayout listItem(String title, String detail, boolean selected, String badge, View.OnClickListener l) {
        LinearLayout item = new LinearLayout(this);
        item.setOrientation(LinearLayout.HORIZONTAL);
        item.setGravity(Gravity.CENTER_VERTICAL);
        item.setPadding(dp(16), dp(11), dp(16), dp(11));
        item.setBackground(new RippleDrawable(ColorStateList.valueOf(Color.argb(40, 255, 255, 255)),
                round(selected ? CARD_HI : CARD, 18), null));
        LinearLayout texts = new LinearLayout(this);
        texts.setOrientation(LinearLayout.VERTICAL);
        texts.addView(text(title, 16, selected ? TAN : Color.WHITE));
        if (detail != null) {
            LinearLayout line = new LinearLayout(this);
            line.setOrientation(LinearLayout.HORIZONTAL);
            line.setGravity(Gravity.CENTER_VERTICAL);
            line.setPadding(0, dp(4), 0, 0);
            TextView dt = text(detail, 13, MUTED);
            dt.setMaxLines(3);
            line.addView(dt, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            if (badge != null) {
                TextView b = text(badge, 11, TAN);
                b.setBackground(round(Color.rgb(77, 60, 40), 12));
                b.setPadding(dp(10), dp(3), dp(10), dp(3));
                LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT);
                bp.setMargins(dp(10), 0, 0, 0);
                line.addView(b, bp);
            }
            texts.addView(line);
        }
        item.addView(texts, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        if (selected) item.addView(text("✓", 18, TAN));
        item.setOnClickListener(l);
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        p.setMargins(0, 0, 0, dp(8));
        item.setLayoutParams(p);
        return item;
    }

    private EditText field(String hint, int type) {
        EditText e = new EditText(this);
        e.setHint(hint);
        e.setInputType(type);
        e.setSingleLine(true);
        e.setTextColor(Color.WHITE);
        e.setHintTextColor(Color.rgb(120, 120, 120));
        e.setTextSize(TypedValue.COMPLEX_UNIT_DIP, T_BODY + 1);
        GradientDrawable g = new GradientDrawable();
        g.setCornerRadius(dp(10));
        g.setStroke(dp(1.5f), OUTLINE);
        e.setBackground(g);
        e.setPadding(dp(14), dp(10), dp(14), dp(10));
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        p.setMargins(0, 0, 0, dp(12));
        e.setLayoutParams(p);
        return e;
    }

    private TextView filledButton(String label, View.OnClickListener l) {
        TextView t = text(label, T_BODY, INK);
        t.setGravity(Gravity.CENTER);
        t.setBackground(new RippleDrawable(ColorStateList.valueOf(Color.argb(40, 0, 0, 0)), round(TAN, 28), null));
        t.setOnClickListener(l);
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(46));
        p.setMargins(0, dp(6), 0, dp(10));
        t.setLayoutParams(p);
        return t;
    }

    // ---- Settings

    private void showSettings() {
        LinearLayout body = pageBody();
        Dialog d = page("设置", body, true);
        Runnable[] rebuild = new Runnable[1];
        rebuild[0] = () -> {
            body.removeAllViews();

            LinearLayout camera = card("相机配置");
            CameraProfile p = activeProfile();
            camera.addView(valueRow("当前配置", p != null ? p.title() : "默认", "管理", v -> showProfiles(rebuild[0])));
            camera.addView(caption("相机类型"));
            camera.addView(segmented(new String[]{"标准", "针孔"}, pinhole ? 1 : 0, i -> {
                pinhole = i == 1;
                save();
                refreshReading();
                rebuild[0].run();
            }));
            body.addView(camera, cardParams());

            LinearLayout gear = card("档位显示");
            gear.addView(caption("光圈步进"));
            gear.addView(segmented(STEP_NAMES, apertureStep - 1, i -> {
                apertureStep = i + 1;
                save();
                refreshReading();
                rebuild[0].run();
            }));
            gear.addView(caption("快门步进"));
            gear.addView(segmented(STEP_NAMES, shutterStep - 1, i -> {
                shutterStep = i + 1;
                save();
                refreshReading();
                rebuild[0].run();
            }));
            gear.addView(switchRow("显示中间档标签", interLabels, on -> {
                interLabels = on;
                save();
                refreshReading();
            }));
            gear.addView(divider());
            gear.addView(caption("使用习惯"));
            gear.addView(segmented(new String[]{"右手", "左手"}, leftHand ? 1 : 0, i -> {
                leftHand = i == 1;
                save();
                arrangeSides();
                refreshReading();
                rebuild[0].run();
            }));
            body.addView(gear, cardParams());

            LinearLayout preview = card("预览");
            preview.addView(caption("预览色彩"));
            for (int i = 0; i < PREVIEW_NAMES.length; i++) {
                final int index = i;
                LinearLayout item = listItem(PREVIEW_NAMES[i], null, i == previewMode, null, v -> {
                    previewMode = index;
                    save();
                    applyPreviewLook();
                    rebuild[0].run();
                });
                preview.addView(item);
            }
            preview.addView(switchRow("黑白", mono, on -> {
                mono = on;
                save();
                applyPreviewLook();
            }));
            preview.addView(switchRow("亮度直方图", histogram, on -> {
                histogram = on;
                save();
                if (engine != null) engine.setHistogramEnabled(on);
                refreshReading();
            }));
            body.addView(preview, cardParams());

            LinearLayout filmCard = card("胶卷");
            Film film = currentFilm();
            filmCard.addView(valueRow(film != null ? film.displayName() : "未选择胶卷", "ISO " + currentIso(), "更换",
                    v -> showFilmPage()));
            body.addView(filmCard, cardParams());

            LinearLayout meter = card("测光");
            meter.addView(valueRow("测光模式", MODE_NAMES[modeIndex], "选择", v -> showModePage()));
            meter.addView(divider());
            meter.addView(caption("高光优先：最亮处放在中灰以上（越小越保高光）"));
            meter.addView(segmented(new String[]{"+1½ 档", "+2 档", "+2½ 档"}, highlightPlace, i -> {
                highlightPlace = i;
                save();
                if (engine != null) engine.setHighlightPlacement(HIGHLIGHT_PLACES[i]);
            }));
            meter.addView(divider());
            meter.addView(valueRow("校准", calibrated ? "已校准" : "未校准", "校准", v -> showCalibration()));
            meter.addView(caption("防频闪（北美 60Hz）"));
            meter.addView(segmented(FLICKER_NAMES, flickerMode, i -> {
                flickerMode = i;
                save();
                if (engine != null) engine.setFlickerHalfPeriod(FLICKER_HALF_PERIOD[flickerMode]);
                rebuild[0].run();
            }));
            String lens = cameraIds != null && cameraIndex < cameraIds.size() ? cameraIds.get(cameraIndex) : "?";
            meter.addView(divider());
            meter.addView(switchRow("按亮度测光", lumaMode, on -> {
                lumaMode = on;
                save();
                if (engine != null) engine.setLuminanceMode(on);
            }));
            meter.addView(switchRow("暗角校正", shadingMode, on -> {
                shadingMode = on;
                save();
                if (engine != null) engine.setShadingMode(on);
            }));
            meter.addView(switchRow("显示分区读数（诊断）", zoneDiag, on -> {
                zoneDiag = on;
                save();
                if (engine != null) engine.setZoneDiagnostics(on || sceneOn);
                if (!on) overlay.setZoneEv(null);
            }));
            meter.addView(divider());
            meter.addView(valueRow("手机镜头", "镜头 " + lens, "切换", v -> {
                switchCamera();
                rebuild[0].run();
            }));
            body.addView(meter, cardParams());

            LinearLayout scene = card("场景识别");
            scene.addView(caption("按 Measure 时定格画面，在手机上识别天空、物体和场景，再按胶卷类型给出建议曝光。"
                    + "右上角的「测光 / 推荐」可在两者之间切换。只在平均、中央重点和矩阵模式下工作。"));
            scene.addView(switchRow("Measure 时识别场景", sceneOn, on -> {
                sceneOn = on;
                save();
                if (engine != null) engine.setZoneDiagnostics(zoneDiag || on);
                if (!on) clearAdvice();
                rebuild[0].run();
            }));
            if (sceneOn) {
                scene.addView(switchRow("天空检测（分割模型）", skyOn, on -> {
                    skyOn = on;
                    save();
                }));
                scene.addView(switchRow("场景分类（雪地、海边、水面）", classifyOn, on -> {
                    classifyOn = on;
                    save();
                }));
                scene.addView(switchRow("物体检测（街拍主体）", objectsOn, on -> {
                    objectsOn = on;
                    save();
                }));
                scene.addView(switchRow("人脸检测", facesOn, on -> {
                    facesOn = on;
                    save();
                }));
                scene.addView(switchRow("按胶卷特性和光色加曝光", filmCompOn, on -> {
                    filmCompOn = on;
                    save();
                }));
                scene.addView(caption("消费级负片和电影卷转 C-41 一般多给 ⅓–⅔ 档更好看（已按你设的 ISO 扣除）；"
                        + "灯光片在日光下、日光片在暖色灯光下，再多给最多 ⅔ 档。反转片不加。"));
                scene.addView(caption("光源（手机估的色温随画面内容会差上千度，知道是什么光时直接选更准）"));
                scene.addView(segmented(new String[]{"自动", "日光", "暖光灯"}, lightSource, i -> {
                    lightSource = i;
                    save();
                    rebuild[0].run();
                }));
                scene.addView(divider());
                scene.addView(caption("优先保住"));
                scene.addView(segmented(new String[]{"自动", "高光", "暗部"}, sceneIntent, i -> {
                    sceneIntent = i;
                    save();
                    rebuild[0].run();
                }));
            }
            body.addView(scene, cardParams());

            LinearLayout shots = card("测光记录");
            shots.addView(valueRow("第 " + rollNo + " 卷", "已记 " + log().count(rollNo) + " 张 · 下一张第 " + nextFrame + " 张",
                    "查看", v -> showLogPage()));
            body.addView(shots, cardParams());

            LinearLayout home = card("桌面");
            home.addView(valueRow("桌面图标", "放一个图标到桌面", "添加", v -> pinToHome(true)));
            body.addView(home, cardParams());

            LinearLayout diag = card("诊断");
            TextView dt = text(diagnostics(), 12, MUTED);
            dt.setIncludeFontPadding(true);
            diag.addView(dt);
            body.addView(diag, cardParams());

            LinearLayout sensors = card("光线传感器（实时）");
            sensors.addView(caption("手机上能读到的光线、颜色类传感器和它们的实时数值。"
                    + "有颜色或光谱传感器的话，可以用来判断光源。"));
            sensorText = text("", 12, MUTED);
            sensorText.setIncludeFontPadding(true);
            sensors.addView(sensorText);
            body.addView(sensors, cardParams());
            startSensorProbe();
        };
        rebuild[0].run();
        d.setOnDismissListener(x -> {
            stopSensorProbe();
            refreshAll();
        });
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
        if (engineKey == null) return "相机还没打开";
        StringBuilder sb = new StringBuilder();
        sb.append(String.format(Locale.US, "测光引擎 %s · 手机光圈 f/%.2f · 主摄等效 %.0fmm", engineLabel, phoneAperture, phoneEq));
        MeterEngine.Reading r = lastReading;
        if (r != null) {
            sb.append(String.format(Locale.US, "\n手机曝光 %s · ISO %d", ExposureMath.formatDuration(r.phoneSeconds), r.phoneIso));
            sb.append(String.format(Locale.US, "\n信号 %.4f / 基准 %.4f", r.signal, r.reference));
            if ("RAW".equals(engineLabel)) sb.append(r.shadingCorrected ? " · 暗角已校正" : " · 未做暗角校正");
            if (!Double.isNaN(r.shadingGain)) {
                sb.append(String.format(Locale.US, "\n测光区暗角增益 %.3f（%+.2f 档）", r.shadingGain,
                        ExposureMath.log2(r.shadingGain)));
            }
            if (r.gainRaised) sb.append("\n已提高手机 ISO（高 ISO 增益未经验证）");
            if (!Double.isNaN(r.redGreen)) {
                sb.append(String.format(Locale.US, "\n光色 R/G %.2f B/G %.2f · 亮度修正 %+.2f 档 · %s%s", r.redGreen,
                        r.blueGreen, r.colourStops, r.lumaSource, lumaMode ? "" : "（已关闭）"));
                if (!Double.isNaN(r.kelvin)) sb.append(String.format(Locale.US, " · 色温约 %.0fK", r.kelvin));
                if (!Double.isNaN(r.sceneKelvin)) sb.append(String.format(Locale.US, "（画面平均 %.0fK）", r.sceneKelvin));
                if (lightSensors != null && lightSensors.source() != null) {
                    sb.append(String.format(Locale.US, "\n颜色传感器（%s）%.0fK · 相机白平衡 %.0fK", lightSensors.source(),
                            lightSensors.kelvin(), r.kelvin));
                }
                if (lightSensors != null && !Double.isNaN(lightSensors.flickerHz())) {
                    sb.append(String.format(Locale.US, " · 频闪 %.0fHz", lightSensors.flickerHz()));
                }
            } else {
                sb.append("\n光色：没有拿到红蓝通道数据");
            }
        }
        sb.append(String.format(Locale.US, "\n微调 %+.2f 档 · 取景放大 %.2f×", fineSixths / 6.0, zoom()));
        double[][] lin = loadLinearity(engineKey);
        sb.append("\n长曝光修正 ").append(lin == null ? "未检查" : linearitySummary(lin[0], lin[1]));
        return sb.toString();
    }

    // ---- Metering modes

    private void showModePage() {
        LinearLayout body = pageBody();
        Dialog[] d = new Dialog[1];
        for (int i = 0; i < MODE_NAMES.length; i++) {
            final int index = i;
            body.addView(listItem(MODE_NAMES[i], MODE_DESCRIPTIONS[i], i == modeIndex, null, v -> {
                modeIndex = index;
                save();
                applyZoomAndRegions();
                refreshAll();
                d[0].dismiss();
            }));
        }
        d[0] = page("测光模式", body, true);
    }

    // ---- Film format

    private void showFormatPage() {
        LinearLayout body = pageBody();
        Dialog[] d = new Dialog[1];
        FilmFormat current = currentFormat();
        String group = null;
        for (FilmFormat f : FilmFormat.all()) {
            if (!f.group.isEmpty() && !f.group.equals(group)) {
                group = f.group;
                TextView g = text(group, 14, TAN);
                g.setPadding(dp(4), dp(12), 0, dp(8));
                body.addView(g);
            }
            body.addView(listItem(f.name, f.sizeText(), f.id.equals(current.id), null, v -> {
                setFormat(f);
                d[0].dismiss();
            }));
        }
        d[0] = page("画幅", body, true);
    }

    // ---- Film stock

    private void showFilmPage() {
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(dp(16), dp(16), dp(16), 0);
        EditText search = field("搜索", InputType.TYPE_CLASS_TEXT);
        body.addView(search);
        LinearLayout list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        ScrollView sv = new ScrollView(this);
        sv.addView(list);
        body.addView(sv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        Dialog[] d = new Dialog[1];
        List<Film> all = new ArrayList<>(customFilms);
        all.addAll(Film.catalogue());
        Film current = currentFilm();
        Runnable fill = () -> {
            list.removeAllViews();
            String q = search.getText().toString().trim().toLowerCase(Locale.ROOT);
            if (q.isEmpty()) {
                list.addView(listItem("无 · 未选择胶卷", "ISO " + currentIso(), current == null, null, v -> {
                    setFilm(null);
                    d[0].dismiss();
                }));
                list.addView(listItem("＋ 自定义胶卷", "填写名称、ISO 和倒易律指数", false, null, v -> showCustomFilm(d[0])));
            }
            for (Film f : all) {
                // "Reflex" is a common misspelling of Reflx.
                String hay = (f.displayName() + " " + f.type + " " + f.iso
                        + (f.brand.startsWith("Reflx") ? " reflex" : "")).toLowerCase(Locale.ROOT);
                if (!q.isEmpty() && !hay.contains(q)) continue;
                list.addView(listItem(f.displayName(), f.type + "  ISO " + f.iso,
                        current != null && current.id.equals(f.id), f.kind != Film.Kind.NONE ? "倒易律" : null, v -> {
                            setFilm(f);
                            d[0].dismiss();
                        }));
            }
        };
        fill.run();
        search.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int a, int b, int c) {
            }

            @Override
            public void onTextChanged(CharSequence s, int a, int b, int c) {
                fill.run();
            }

            @Override
            public void afterTextChanged(Editable s) {
            }
        });
        d[0] = page("胶卷", body, false);
    }

    private void showCustomFilm(Dialog filmPage) {
        LinearLayout body = pageBody();
        EditText name = field("名称", InputType.TYPE_CLASS_TEXT);
        EditText iso = field("ISO", InputType.TYPE_CLASS_NUMBER);
        EditText power = field("倒易律指数 p（可空，例如 1.31）", InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL);
        String[] types = {Film.SLIDE, Film.NEGATIVE, Film.BW, Film.CINE};
        int[] type = {0};
        body.addView(name);
        body.addView(iso);
        body.addView(caption("类型"));
        LinearLayout typeHolder = new LinearLayout(this);
        typeHolder.setOrientation(LinearLayout.VERTICAL);
        Runnable[] drawTypes = new Runnable[1];
        drawTypes[0] = () -> {
            typeHolder.removeAllViews();
            typeHolder.addView(segmented(types, type[0], i -> {
                type[0] = i;
                drawTypes[0].run();
            }));
        };
        drawTypes[0].run();
        body.addView(typeHolder);
        body.addView(caption("倒易律"));
        body.addView(power);
        Dialog[] d = new Dialog[1];
        body.addView(filledButton("保存并使用", v -> {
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
            Film f = Film.custom("custom_" + UUID.randomUUID(), n.isEmpty() ? "自定义胶卷" : n, isoValue, types[type[0]], p);
            customFilms.add(f);
            setFilm(f);
            d[0].dismiss();
            filmPage.dismiss();
        }));
        d[0] = page("自定义胶卷", body, true);
    }

    // ---- Camera profiles

    private void showProfiles(Runnable onChange) {
        LinearLayout body = pageBody();
        Dialog[] d = new Dialog[1];
        Runnable[] fill = new Runnable[1];
        fill[0] = () -> {
            body.removeAllViews();
            body.addView(listItem("默认", "光圈和快门不受限制", activeProfileId == null, null, v -> {
                selectProfile(null);
                onChange.run();
                d[0].dismiss();
            }));
            for (CameraProfile p : profiles) {
                Film f = Film.byId(p.filmId, customFilms);
                String detail = String.format(Locale.US, "%s %.0fmm · f/%s–%s · %s–%s%s", FilmFormat.byId(p.format).name,
                        p.focal, ExposureMath.apertureName(p.maxAperture), ExposureMath.apertureName(p.minAperture),
                        ExposureMath.shutterName(p.fastest), ExposureMath.shutterName(p.slowest),
                        f != null ? " · " + f.name : "");
                LinearLayout item = listItem(p.title(), detail, p.id.equals(activeProfileId), null, v -> {
                    selectProfile(p);
                    onChange.run();
                    d[0].dismiss();
                });
                item.setOnLongClickListener(v -> {
                    editProfile(p, () -> {
                        fill[0].run();
                        onChange.run();
                    });
                    return true;
                });
                body.addView(item);
            }
            TextView hint = text("长按一台相机可以编辑或删除", 12, MUTED);
            hint.setPadding(dp(4), dp(4), 0, dp(12));
            body.addView(hint);
            body.addView(filledButton("＋ 添加相机", v -> editProfile(null, () -> {
                fill[0].run();
                onChange.run();
            })));
        };
        fill[0].run();
        d[0] = page("相机配置", body, true);
    }

    private void selectProfile(CameraProfile p) {
        activeProfileId = p != null ? p.id : null;
        if (p != null) focalMm = p.focal;
        save();
        applyPreviewLook();
        applyZoomAndRegions();
        refreshAll();
    }

    private void editProfile(CameraProfile existing, Runnable onDone) {
        CameraProfile p = existing != null ? existing : new CameraProfile();
        ExposureMath.Scale apertures = ExposureMath.apertureScale(ExposureMath.STEP_THIRD);
        ExposureMath.Scale shutters = ExposureMath.shutterScale(ExposureMath.STEP_THIRD);
        int[] maxAp = {apertures.nearest(p.maxAperture)};
        int[] minAp = {apertures.nearest(p.minAperture)};
        int[] fast = {shutters.nearest(p.fastest)};
        int[] slow = {shutters.nearest(p.slowest)};
        String[] format = {p.format};
        boolean[] bulb = {p.bulb};

        LinearLayout body = pageBody();
        EditText bodyName = field("机身，例如 Nikon FM2", InputType.TYPE_CLASS_TEXT);
        bodyName.setText(p.body);
        EditText lens = field("镜头，例如 Nikkor 50mm f/1.4", InputType.TYPE_CLASS_TEXT);
        lens.setText(p.lens);
        EditText focal = field("焦距 mm", InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL);
        focal.setText(p.focal == Math.rint(p.focal) ? String.valueOf((long) p.focal) : String.valueOf(p.focal));
        body.addView(bodyName);
        body.addView(lens);
        body.addView(focal);

        LinearLayout values = card(null);
        Runnable[] draw = new Runnable[1];
        draw[0] = () -> {
            values.removeAllViews();
            values.addView(valueRow("画幅", FilmFormat.byId(format[0]).name + " · " + FilmFormat.byId(format[0]).sizeText(),
                    "选择", v -> pickFormat(f -> {
                        format[0] = f.id;
                        draw[0].run();
                    })));
            values.addView(divider());
            values.addView(stepperRow("最大光圈", "f/" + apertures.names[maxAp[0]], () -> {
                maxAp[0] = Math.max(0, maxAp[0] - 1);
                draw[0].run();
            }, () -> {
                maxAp[0] = Math.min(apertures.size() - 1, maxAp[0] + 1);
                draw[0].run();
            }));
            values.addView(stepperRow("最小光圈", "f/" + apertures.names[minAp[0]], () -> {
                minAp[0] = Math.max(0, minAp[0] - 1);
                draw[0].run();
            }, () -> {
                minAp[0] = Math.min(apertures.size() - 1, minAp[0] + 1);
                draw[0].run();
            }));
            values.addView(stepperRow("最快快门", shutters.names[fast[0]], () -> {
                fast[0] = Math.max(0, fast[0] - 1);
                draw[0].run();
            }, () -> {
                fast[0] = Math.min(shutters.size() - 1, fast[0] + 1);
                draw[0].run();
            }));
            values.addView(stepperRow("最慢快门", shutters.names[slow[0]], () -> {
                slow[0] = Math.max(0, slow[0] - 1);
                draw[0].run();
            }, () -> {
                slow[0] = Math.min(shutters.size() - 1, slow[0] + 1);
                draw[0].run();
            }));
            values.addView(switchRow("B 门", bulb[0], on -> bulb[0] = on));
        };
        draw[0].run();
        body.addView(values, cardParams());
        TextView note = text("胶卷在主界面点「胶卷」选择，会保存到当前相机。光圈和快门的步进在设置里统一调。", 12, MUTED);
        note.setPadding(dp(4), 0, 0, dp(12));
        body.addView(note);

        Dialog[] d = new Dialog[1];
        body.addView(filledButton("保存", v -> {
            p.body = bodyName.getText().toString().trim();
            p.lens = lens.getText().toString().trim();
            try {
                p.focal = Double.parseDouble(focal.getText().toString().trim());
            } catch (NumberFormatException e) {
                p.focal = 50;
            }
            p.format = format[0];
            double a = apertures.values[maxAp[0]];
            double z = apertures.values[minAp[0]];
            p.maxAperture = Math.min(a, z);
            p.minAperture = Math.max(a, z);
            double f = shutters.values[fast[0]];
            double s = shutters.values[slow[0]];
            p.fastest = Math.min(f, s);
            p.slowest = Math.max(f, s);
            p.bulb = bulb[0];
            if (existing == null) {
                p.filmId = activeProfile() != null ? activeProfile().filmId : looseFilmId;
                p.iso = currentIso();
                profiles.add(p);
            }
            selectProfile(p);
            onDone.run();
            d[0].dismiss();
        }));
        if (existing != null) {
            body.addView(outlineButton("删除这台相机", v -> {
                profiles.remove(existing);
                if (existing.id.equals(activeProfileId)) activeProfileId = null;
                save();
                applyZoomAndRegions();
                refreshAll();
                onDone.run();
                d[0].dismiss();
            }));
        }
        d[0] = page(existing == null ? "添加相机" : "编辑相机", body, true);
    }

    /** Opens the format list and hands the choice to [onPick] without changing the current set-up. */
    private void pickFormat(java.util.function.Consumer<FilmFormat> onPick) {
        LinearLayout body = pageBody();
        Dialog[] d = new Dialog[1];
        String group = null;
        for (FilmFormat f : FilmFormat.all()) {
            if (f.isNone()) continue;
            if (!f.group.equals(group)) {
                group = f.group;
                TextView g = text(group, 14, TAN);
                g.setPadding(dp(4), dp(12), 0, dp(8));
                body.addView(g);
            }
            body.addView(listItem(f.name, f.sizeText(), false, null, v -> {
                onPick.accept(f);
                d[0].dismiss();
            }));
        }
        d[0] = page("画幅", body, true);
    }

    private View stepperRow(String label, String value, Runnable minus, Runnable plus) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(8), 0, dp(8));
        row.addView(text(label, T_BODY, Color.WHITE), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView m = text("−", 20, TAN);
        m.setGravity(Gravity.CENTER);
        m.setOnClickListener(v -> minus.run());
        TextView val = text(value, 16, Color.WHITE);
        val.setGravity(Gravity.CENTER);
        TextView pl = text("+", 20, TAN);
        pl.setGravity(Gravity.CENTER);
        pl.setOnClickListener(v -> plus.run());
        row.addView(m, new LinearLayout.LayoutParams(dp(44), dp(44)));
        row.addView(val, new LinearLayout.LayoutParams(dp(96), ViewGroup.LayoutParams.WRAP_CONTENT));
        row.addView(pl, new LinearLayout.LayoutParams(dp(44), dp(44)));
        return row;
    }

    // ---- Calibration

    private void showCalibration() {
        if (engineKey == null) {
            Toast.makeText(this, "相机还没准备好", Toast.LENGTH_SHORT).show();
            return;
        }
        LinearLayout body = pageBody();
        LinearLayout intro = card("参考读数校准（推荐）");
        intro.addView(text("用单点模式对准参考测光表测过的同一区域，等读数稳定后，填入参考表给出的正确曝光。", 13, MUTED));
        body.addView(intro, cardParams());
        EditText isoField = field("ISO（例如 800）", InputType.TYPE_CLASS_NUMBER);
        EditText apField = field("光圈（例如 2.8）", InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL);
        EditText shField = field("快门（例如 1/100 或 0.5）", InputType.TYPE_CLASS_TEXT);
        isoField.setText(prefs.getString("calIso", ""));
        apField.setText(prefs.getString("calAp", ""));
        shField.setText(prefs.getString("calSh", ""));
        body.addView(isoField);
        body.addView(apField);
        body.addView(shField);
        Dialog[] d = new Dialog[1];
        body.addView(filledButton("用参考读数校准", v -> {
            if (calibrateFromReference(isoField.getText().toString(), apField.getText().toString(),
                    shField.getText().toString())) d[0].dismiss();
        }));

        LinearLayout day = card("日光自动校准");
        day.addView(text("白天户外光线充足时，对准均匀的灰卡或墙面。系统自动曝光在亮光下是准的，可以借来定一次基准。", 13, MUTED));
        day.addView(outlineButton("开始日光校准", v -> {
            if (engine != null) {
                engine.startAutoExposureCalibration();
                Toast.makeText(this, "保持对准，约 3 秒…", Toast.LENGTH_LONG).show();
            }
            d[0].dismiss();
        }));
        body.addView(day, cardParams());

        LinearLayout warm = card("暖光校准（第二点）");
        warm.addView(text("手机只看得准日光。先在日光下用上面的参考读数校准一次，再到暖色灯光下，对准同一块区域，"
                + "填入参考表在灯光下的读数。之后会按光的颜色自动在两点之间修正。", 13, MUTED));
        warm.addView(text(colourCalibrationSummary(), 13, Color.WHITE));
        EditText iso2 = field("ISO", InputType.TYPE_CLASS_NUMBER);
        EditText ap2 = field("光圈", InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL);
        EditText sh2 = field("快门（例如 1/8）", InputType.TYPE_CLASS_TEXT);
        iso2.setText(prefs.getString("calIso2", prefs.getString("calIso", "")));
        ap2.setText(prefs.getString("calAp2", prefs.getString("calAp", "")));
        sh2.setText(prefs.getString("calSh2", ""));
        warm.addView(iso2);
        warm.addView(ap2);
        warm.addView(sh2);
        warm.addView(outlineButton("用灯光下的参考读数校准", v -> {
            if (calibrateColour(iso2.getText().toString(), ap2.getText().toString(), sh2.getText().toString())) {
                d[0].dismiss();
            }
        }));
        body.addView(warm, cardParams());

        LinearLayout lin = card("长曝光检查");
        double[][] linNow = loadLinearity(engineKey);
        lin.addView(text("暗处读数偏差时用。对着一面均匀、亮度适中的墙（索尼在 f/2.8、ISO 400 下约 1/30～1/60），"
                + "手机放稳不动约 10 秒。会从 1/120 秒起逐级加长曝光，检查进光是否与时间成正比，并自动修正。", 13, MUTED));
        lin.addView(text(linNow == null ? "尚未检查" : "当前：" + linearitySummary(linNow[0], linNow[1]), 13, Color.WHITE));
        lin.addView(outlineButton("开始检查", v -> {
            if (engine != null) {
                engine.startLinearityTest();
                Toast.makeText(this, "保持不动，约 10 秒…", Toast.LENGTH_LONG).show();
            }
            d[0].dismiss();
        }));
        if (linNow != null) {
            lin.addView(outlineButton("清除修正", v -> {
                prefs.edit().remove("lin_" + engineKey).apply();
                if (engine != null) engine.setLinearity(null, null);
                d[0].dismiss();
            }));
        }
        body.addView(lin, cardParams());

        LinearLayout fine = card("微调");
        TextView value = text("", 15, Color.WHITE);
        Runnable showFine = () -> value.setText(String.format(Locale.US, "%+.2f 档 · 当前基准 %.4f%s", fineSixths / 6.0,
                reference, calibrated ? "" : "（默认值）"));
        showFine.run();
        fine.addView(value);
        fine.addView(stepperRow("1/6 档", "", () -> {
            fineSixths = Math.max(-12, fineSixths - 1);
            prefs.edit().putInt("fine_" + engineKey, fineSixths).apply();
            showFine.run();
            refreshReading();
        }, () -> {
            fineSixths = Math.min(12, fineSixths + 1);
            prefs.edit().putInt("fine_" + engineKey, fineSixths).apply();
            showFine.run();
            refreshReading();
        }));
        fine.addView(outlineButton("恢复默认基准", v -> {
            prefs.edit().remove("ref_" + engineKey).remove("fine_" + engineKey).apply();
            calibrated = false;
            fineSixths = 0;
            reference = MeterEngine.defaultReference(engineKey);
            if (engine != null) engine.setReference(reference);
            refreshReading();
            d[0].dismiss();
        }));
        body.addView(fine, cardParams());
        d[0] = page("校准", body, true);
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
        double newRef = ExposureMath.recalibratedReference(reference, lastReading.ev100 - lastReading.colourStops, truth);
        SharedPreferences.Editor ed = prefs.edit().putString("calIso", isoText.trim()).putString("calAp", apText.trim())
                .putString("calSh", shutterText.trim()).putInt("fine_" + engineKey, 0)
                .remove("rg2_" + engineKey).remove("cst_" + engineKey);
        if (!Double.isNaN(lastReading.redGreen)) ed.putFloat("rg1_" + engineKey, (float) lastReading.redGreen);
        else ed.remove("rg1_" + engineKey);
        ed.apply();
        if (engine != null) engine.setColourCalibration(Double.NaN, Double.NaN, Double.NaN);
        fineSixths = 0;
        storeReference(newRef);
        Toast.makeText(this, String.format(Locale.CHINA, "已校准：EV100 %.1f", truth), Toast.LENGTH_SHORT).show();
        return true;
    }

    private void applyColourCalibration() {
        if (engine == null || engineKey == null) return;
        engine.setColourCalibration(prefs.getFloat("rg1_" + engineKey, Float.NaN),
                prefs.getFloat("rg2_" + engineKey, Float.NaN), prefs.getFloat("cst_" + engineKey, Float.NaN));
    }

    private String colourCalibrationSummary() {
        float rg1 = prefs.getFloat("rg1_" + engineKey, Float.NaN);
        float rg2 = prefs.getFloat("rg2_" + engineKey, Float.NaN);
        float st = prefs.getFloat("cst_" + engineKey, Float.NaN);
        if (Float.isNaN(rg1)) return "第一点（日光）还没有记录光色：请先在日光下用参考读数校准一次";
        if (Float.isNaN(rg2) || Float.isNaN(st)) {
            return String.format(Locale.US, "已记录日光点 R/G %.2f；灯光点未设置", rg1);
        }
        return String.format(Locale.US, "日光点 R/G %.2f · 灯光点 R/G %.2f · 灯光下修正 %+.2f 档", rg1, rg2, st);
    }

    /** Second calibration point: the same reference meter under light of a different colour. */
    private boolean calibrateColour(String isoText, String apText, String shutterText) {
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
        MeterEngine.Reading r = lastReading;
        if (r == null || Double.isNaN(r.ev100) || !r.stable || Double.isNaN(r.redGreen)) {
            Toast.makeText(this, "请先对准参考区域，等读数稳定", Toast.LENGTH_LONG).show();
            return false;
        }
        float rg1 = prefs.getFloat("rg1_" + engineKey, Float.NaN);
        if (Float.isNaN(rg1)) {
            Toast.makeText(this, "请先在日光下用上面的参考读数校准一次", Toast.LENGTH_LONG).show();
            return false;
        }
        if (Math.abs(Math.log(r.redGreen / rg1)) < 0.1) {
            Toast.makeText(this, String.format(Locale.CHINA,
                    "现在的光色（R/G %.2f）和日光点（%.2f）太接近，请换到暖色灯光下", r.redGreen, rg1), Toast.LENGTH_LONG).show();
            return false;
        }
        double truth = ExposureMath.exposureEv100(n, t, iso);
        double uncorrected = r.ev100 - r.colourStops + fineSixths / 6.0;
        double stops = truth - uncorrected;
        prefs.edit().putFloat("rg2_" + engineKey, (float) r.redGreen).putFloat("cst_" + engineKey, (float) stops)
                .putString("calIso2", isoText.trim()).putString("calAp2", apText.trim())
                .putString("calSh2", shutterText.trim()).apply();
        applyColourCalibration();
        refreshReading();
        Toast.makeText(this, String.format(Locale.CHINA, "灯光下修正 %+.2f 档（R/G %.2f）", stops, r.redGreen),
                Toast.LENGTH_LONG).show();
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
