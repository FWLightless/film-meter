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
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ScrollView;
import android.widget.SeekBar;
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

    private static final int BG = Color.BLACK;
    private static final int CARD = Color.rgb(30, 30, 32);
    private static final int CARD_LIGHT = Color.rgb(214, 214, 214);
    private static final int LABEL = Color.rgb(170, 170, 170);
    private static final int AMBER = Color.rgb(255, 196, 0);
    private static final int RED = Color.rgb(255, 90, 80);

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
    private static final String[] FLICKER_NAMES = {"60Hz（北美）", "50Hz", "关"};
    private static final double[] FLICKER_HALF_PERIOD = {1.0 / 120, 1.0 / 100, 0};
    private static final String[] FILTER_NAMES = {"无", "ND2（1 档）", "ND4（2 档）", "ND8（3 档）", "ND16（4 档）",
            "ND64（6 档）", "ND1000（10 档）", "偏振镜（约 1.5 档）", "黄色（1 档）", "橙色（2 档）", "红色 25（3 档）",
            "绿色（2 档）", "80A 蓝色（2 档）", "85B 琥珀（⅔ 档）", "81A 暖色（⅓ 档）"};
    private static final double[] FILTER_STOPS = {0, 1, 2, 3, 4, 6, 10, 1.5, 1, 2, 3, 2, 2, 2.0 / 3, 1.0 / 3};
    private static final String[] STEP_NAMES = {"整档", "半档", "1/3 档"};
    private static final double SLIDE_LATITUDE = 2.5;
    private static final float SPOT_HALF_WIDTH = 0.05f;
    private static final double MAX_FOCAL_EQ = 300;

    private SharedPreferences prefs;

    // Views
    private TextureView textureView;
    private SpotOverlay overlay;
    private LinearLayout leftColumn;
    private LinearLayout pairsList;
    private TextView fastestText, slowestText, profileText, filmText, filmTypeText, isoText, isoNoteText, filterText;
    private TextView orientationButton, thirdsButton;
    private TextView modeButton, focalText, focalSubText, compText, hintText, evValue, evLabel, lockButton;
    private LinearLayout hintCard;
    private SeekBar focalBar, compBar;

    // Camera
    private MeterEngine engine;
    private boolean resumed;
    private boolean surfaceReady;
    private List<String> cameraIds;

    // Settings
    private int modeIndex, flickerMode, cameraIndex, compThirds, filterIndex;
    private float spotX, spotY;
    private double focalEq;
    private boolean expanded;
    private boolean landscapeFrame;
    private boolean thirds;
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
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(BG);
        root.setOnApplyWindowInsetsListener((v, insets) -> {
            android.graphics.Insets bars = insets.getInsets(WindowInsets.Type.systemBars());
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom);
            return WindowInsets.CONSUMED;
        });

        LinearLayout columns = new LinearLayout(this);
        columns.setOrientation(LinearLayout.HORIZONTAL);
        columns.setPadding(dp(8), dp(8), dp(8), 0);
        root.addView(columns, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        // ---- Left column
        leftColumn = new LinearLayout(this);
        leftColumn.setOrientation(LinearLayout.VERTICAL);
        columns.addView(leftColumn, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));

        LinearLayout pairsCard = card(true);
        TextView pairsTitle = label("曝光对", Color.rgb(40, 40, 40));
        pairsCard.addView(pairsTitle);
        ScrollView pairsScroll = new ScrollView(this);
        pairsScroll.setVerticalScrollBarEnabled(false);
        pairsList = new LinearLayout(this);
        pairsList.setOrientation(LinearLayout.VERTICAL);
        pairsScroll.addView(pairsList);
        pairsCard.addView(pairsScroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        leftColumn.addView(pairsCard, cardParams(0, 1f));

        LinearLayout extremes = card(false);
        extremes.addView(label("最快", LABEL));
        fastestText = value(20);
        extremes.addView(fastestText);
        TextView slowLabel = label("最慢", LABEL);
        slowLabel.setPadding(0, dp(6), 0, 0);
        extremes.addView(slowLabel);
        slowestText = value(20);
        extremes.addView(slowestText);
        leftColumn.addView(extremes, cardParams(ViewGroup.LayoutParams.WRAP_CONTENT, 0));

        LinearLayout profileCard = card(false);
        profileCard.addView(label("设备配置", LABEL));
        profileText = value(18);
        profileCard.addView(profileText);
        profileCard.setOnClickListener(v -> showProfiles());
        leftColumn.addView(profileCard, cardParams(ViewGroup.LayoutParams.WRAP_CONTENT, 0));

        LinearLayout filmCard = card(false);
        filmCard.addView(label("胶片", LABEL));
        filmText = value(18);
        filmCard.addView(filmText);
        filmTypeText = label("", LABEL);
        filmCard.addView(filmTypeText);
        filmCard.setOnClickListener(v -> showFilmPicker());
        leftColumn.addView(filmCard, cardParams(ViewGroup.LayoutParams.WRAP_CONTENT, 0));

        LinearLayout isoRow = new LinearLayout(this);
        isoRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout isoCard = card(false);
        isoCard.addView(label("ISO", LABEL));
        isoText = value(22);
        isoCard.addView(isoText);
        isoNoteText = label("", LABEL);
        isoCard.addView(isoNoteText);
        isoCard.setOnClickListener(v -> showIsoPicker());
        LinearLayout filterCard = card(false);
        filterCard.addView(label("滤镜", LABEL));
        filterText = value(18);
        filterCard.addView(filterText);
        filterCard.setOnClickListener(v -> showFilterPicker());
        isoRow.addView(isoCard, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
        isoRow.addView(filterCard, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
        leftColumn.addView(isoRow, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));

        // ---- Right column
        ScrollView rightScroll = new ScrollView(this);
        rightScroll.setVerticalScrollBarEnabled(false);
        LinearLayout right = new LinearLayout(this);
        right.setOrientation(LinearLayout.VERTICAL);
        rightScroll.addView(right);
        columns.addView(rightScroll, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));

        AspectFrame preview = new AspectFrame(this);
        preview.setBackgroundColor(Color.rgb(12, 12, 12));
        preview.setClipToOutline(true);
        preview.setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View view, Outline outline) {
                outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), dp(22));
            }
        });
        textureView = new TextureView(this);
        textureView.setSurfaceTextureListener(this);
        preview.addView(textureView, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        overlay = new SpotOverlay(this);
        overlay.setListener(this::onSpotTapped);
        preview.addView(overlay, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        preview.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, orr, ob) -> applyZoomAndRegions());
        right.addView(preview, cardParams(ViewGroup.LayoutParams.WRAP_CONTENT, 0));

        modeButton = pill("", v -> showModePicker());
        LinearLayout.LayoutParams modeParams = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(52));
        modeParams.setMargins(dp(4), dp(4), dp(4), dp(4));
        right.addView(modeButton, modeParams);
        LinearLayout buttons = new LinearLayout(this);
        buttons.setOrientation(LinearLayout.HORIZONTAL);
        orientationButton = pill("", v -> {
            landscapeFrame = !landscapeFrame;
            save();
            applyZoomAndRegions();
            refreshAll();
        });
        thirdsButton = pill("", v -> {
            thirds = !thirds;
            save();
            applyZoomAndRegions();
            refreshAll();
        });
        TextView expand = pill("⤢", v -> {
            expanded = !expanded;
            leftColumn.setVisibility(expanded ? View.GONE : View.VISIBLE);
        });
        buttons.addView(orientationButton, pillParams());
        buttons.addView(thirdsButton, pillParams());
        buttons.addView(expand, pillParams());
        right.addView(buttons);

        LinearLayout focalCard = card(false);
        focalText = value(20);
        focalText.setGravity(Gravity.CENTER);
        focalCard.addView(focalText);
        focalSubText = label("", LABEL);
        focalSubText.setGravity(Gravity.CENTER);
        focalCard.addView(focalSubText);
        focalBar = new SeekBar(this);
        focalBar.setMax(1000);
        tint(focalBar);
        focalBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar s, int progress, boolean fromUser) {
                if (!fromUser) return;
                focalEq = phoneEq * Math.pow(MAX_FOCAL_EQ / phoneEq, progress / 1000.0);
                applyZoomAndRegions();
                refreshFocal();
            }

            @Override
            public void onStartTrackingTouch(SeekBar s) {
            }

            @Override
            public void onStopTrackingTouch(SeekBar s) {
                save();
            }
        });
        focalCard.addView(focalBar);
        right.addView(focalCard, cardParams(ViewGroup.LayoutParams.WRAP_CONTENT, 0));

        LinearLayout compCard = card(false);
        compText = value(20);
        compText.setGravity(Gravity.CENTER);
        compCard.addView(compText);
        compBar = new SeekBar(this);
        compBar.setMax(18);
        tint(compBar);
        compBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar s, int progress, boolean fromUser) {
                if (!fromUser) return;
                compThirds = progress - 9;
                refreshAll();
            }

            @Override
            public void onStartTrackingTouch(SeekBar s) {
            }

            @Override
            public void onStopTrackingTouch(SeekBar s) {
                save();
            }
        });
        compCard.addView(compBar);
        right.addView(compCard, cardParams(ViewGroup.LayoutParams.WRAP_CONTENT, 0));

        hintCard = card(false);
        hintText = new TextView(this);
        hintText.setTextColor(Color.WHITE);
        hintText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        hintCard.addView(hintText);
        right.addView(hintCard, cardParams(ViewGroup.LayoutParams.WRAP_CONTENT, 0));

        // ---- Bottom bar
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER);
        bar.setPadding(dp(24), dp(10), dp(24), dp(12));
        GradientDrawable barBg = new GradientDrawable();
        barBg.setColor(Color.rgb(24, 24, 26));
        barBg.setCornerRadii(new float[]{dp(28), dp(28), dp(28), dp(28), 0, 0, 0, 0});
        bar.setBackground(barBg);

        lockButton = squareButton("锁定", v -> toggleHold());
        bar.addView(lockButton, new LinearLayout.LayoutParams(dp(72), dp(72)));
        View gapA = new View(this);
        bar.addView(gapA, new LinearLayout.LayoutParams(0, 1, 1f));

        LinearLayout ev = new LinearLayout(this);
        ev.setOrientation(LinearLayout.VERTICAL);
        ev.setGravity(Gravity.CENTER);
        GradientDrawable ring = new GradientDrawable();
        ring.setShape(GradientDrawable.OVAL);
        ring.setColor(Color.rgb(240, 240, 240));
        ring.setStroke(dp(4), Color.rgb(24, 24, 26));
        GradientDrawable outer = new GradientDrawable();
        outer.setShape(GradientDrawable.OVAL);
        outer.setColor(Color.rgb(240, 240, 240));
        ev.setBackground(new android.graphics.drawable.LayerDrawable(new android.graphics.drawable.Drawable[]{outer, ring}));
        ((android.graphics.drawable.LayerDrawable) ev.getBackground()).setLayerInset(1, dp(5), dp(5), dp(5), dp(5));
        evValue = new TextView(this);
        evValue.setTextColor(Color.rgb(20, 20, 20));
        evValue.setTextSize(TypedValue.COMPLEX_UNIT_SP, 26);
        evValue.setGravity(Gravity.CENTER);
        evLabel = new TextView(this);
        evLabel.setTextColor(Color.rgb(60, 60, 60));
        evLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        evLabel.setGravity(Gravity.CENTER);
        ev.addView(evValue);
        ev.addView(evLabel);
        ev.setOnClickListener(v -> toggleHold());
        bar.addView(ev, new LinearLayout.LayoutParams(dp(112), dp(112)));

        View gapB = new View(this);
        bar.addView(gapB, new LinearLayout.LayoutParams(0, 1, 1f));
        TextView settings = squareButton("⚙", v -> showSettings());
        settings.setTextSize(TypedValue.COMPLEX_UNIT_SP, 30);
        bar.addView(settings, new LinearLayout.LayoutParams(dp(72), dp(72)));
        root.addView(bar, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));

        setContentView(root);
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

    private LinearLayout card(boolean light) {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setPadding(dp(16), dp(14), dp(16), dp(14));
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(light ? CARD_LIGHT : CARD);
        shape.setCornerRadius(dp(22));
        GradientDrawable mask = new GradientDrawable();
        mask.setColor(Color.WHITE);
        mask.setCornerRadius(dp(22));
        c.setBackground(new RippleDrawable(ColorStateList.valueOf(Color.argb(50, 255, 255, 255)), shape, mask));
        return c;
    }

    private LinearLayout.LayoutParams cardParams(int height, float weight) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, height, weight);
        p.setMargins(dp(4), dp(4), dp(4), dp(4));
        return p;
    }

    private TextView pill(String text, View.OnClickListener l) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextColor(Color.WHITE);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        t.setGravity(Gravity.CENTER);
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(CARD);
        shape.setCornerRadius(dp(22));
        t.setBackground(new RippleDrawable(ColorStateList.valueOf(Color.argb(50, 255, 255, 255)), shape, null));
        t.setOnClickListener(l);
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, dp(56), 1f);
        p.setMargins(dp(4), dp(4), dp(4), dp(4));
        t.setLayoutParams(p);
        return t;
    }

    private LinearLayout.LayoutParams pillParams() {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, dp(52), 1f);
        p.setMargins(dp(4), dp(4), dp(4), dp(4));
        return p;
    }

    private TextView squareButton(String text, View.OnClickListener l) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextColor(Color.WHITE);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        t.setGravity(Gravity.CENTER);
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(Color.rgb(110, 110, 112));
        shape.setCornerRadius(dp(22));
        t.setBackground(new RippleDrawable(ColorStateList.valueOf(Color.argb(60, 255, 255, 255)), shape, null));
        t.setOnClickListener(l);
        return t;
    }

    private TextView label(String text, int color) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextColor(color);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        return t;
    }

    private TextView value(float sp) {
        TextView t = new TextView(this);
        t.setTextColor(Color.WHITE);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setMaxLines(2);
        return t;
    }

    private void tint(SeekBar bar) {
        bar.setProgressTintList(ColorStateList.valueOf(Color.WHITE));
        bar.setThumbTintList(ColorStateList.valueOf(Color.WHITE));
        bar.setProgressBackgroundTintList(ColorStateList.valueOf(Color.rgb(90, 90, 90)));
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
        profileText.setText(p != null ? p.title() : "无");
        Film film = currentFilm();
        filmText.setText(film != null ? film.displayName() : "无");
        filmTypeText.setText(film != null ? film.type + " · 盒标 ISO " + film.iso : "点按选择胶卷");
        int iso = currentIso();
        isoText.setText(String.valueOf(iso));
        if (film != null && film.iso != iso) {
            double stops = ExposureMath.log2((double) iso / film.iso);
            isoNoteText.setText(String.format(Locale.US, "%s %s 档", stops > 0 ? "增感" : "减感",
                    ExposureMath.stopTag(stops).replace("+", "").replace("−", "")));
        } else {
            isoNoteText.setText("");
        }
        filterText.setText(filterIndex == 0 ? "无" : FILTER_NAMES[filterIndex].replaceAll("（.*", ""));
        modeButton.setText("▦ " + MODE_NAMES[modeIndex]);
        orientationButton.setText(landscapeFrame ? "横构图" : "竖构图");
        thirdsButton.setText(thirds ? "三分线 开" : "三分线");
        compBar.setProgress(compThirds + 9);
        compText.setText(String.format(Locale.US, "☀ %s EV", compThirds == 0 ? "0.0"
                : String.format(Locale.US, "%+.1f", compThirds / 3.0)));
        refreshFocal();
        refreshReading();
    }

    private void refreshFocal() {
        if (focalText == null) return;
        double eq = framingEq();
        CameraProfile p = activeProfile();
        if (p != null) {
            double real = eq * CameraProfile.diagonal(p.format) / CameraProfile.FULL_FRAME_DIAGONAL;
            focalText.setText(String.format(Locale.US, "🔍 %.0fmm", real));
            focalSubText.setText(p.format.equals("135") ? "" : String.format(Locale.US, "%s · 等效 %.0fmm", p.format, eq));
        } else {
            focalText.setText(String.format(Locale.US, "🔍 %.0fmm", eq));
            focalSubText.setText("35mm 等效");
        }
        if (frameWiderThanPhone()) focalSubText.setText("比手机主摄更广，框线超出取景范围，测光只算可见部分");
        focalBar.setProgress((int) Math.round(1000 * Math.log(Math.max(eq, phoneEq) / phoneEq)
                / Math.log(MAX_FOCAL_EQ / phoneEq)));
    }

    private void refreshReading() {
        if (pairsList == null) return;
        double ev = currentEv();
        evValue.setText(Double.isNaN(ev) ? "—" : String.format(Locale.US, "%.1f", ev));
        evLabel.setText(hold ? "已锁定" : "EV100");
        lockButton.setText(hold ? "解锁" : "锁定");
        lockButton.setTextColor(hold ? AMBER : Color.WHITE);
        buildPairs(ev);
        refreshHints(ev);
        refreshPointOverlay();
    }

    /** Fills the exposure-pairs card and the fastest / slowest card for [ev]. */
    private void buildPairs(double ev) {
        pairsList.removeAllViews();
        CameraProfile p = activeProfile();
        Film film = currentFilm();
        int iso = currentIso();
        double comp = totalCompStops();
        ExposureMath.Scale apertures = ExposureMath.apertureScale(p != null ? p.apertureStep : ExposureMath.STEP_THIRD)
                .between(p != null ? p.maxAperture : 1.0, p != null ? p.minAperture : 64);
        ExposureMath.Scale shutters = ExposureMath.shutterScale(p != null ? p.shutterStep : ExposureMath.STEP_THIRD)
                .between(p != null ? p.fastest : 1.0 / 8000, p != null ? p.slowest : 60);
        boolean bulb = p == null || p.bulb;
        String first = null;
        String last = null;
        boolean anyCorrected = false;
        boolean anyUnsupported = false;
        for (int i = 0; i < apertures.size(); i++) {
            double n = apertures.values[i];
            String shutterText;
            String tag = "";
            boolean exact = false;
            boolean usable = false;
            if (Double.isNaN(ev)) {
                shutterText = "—";
            } else {
                double metered = ExposureMath.shutterFor(ev, iso, n, comp);
                Film.Correction c = film != null ? film.correct(metered)
                        : new Film.Correction(metered, false, false);
                double actual = c.seconds;
                double fastest = shutters.values[0];
                double slowest = shutters.values[shutters.size() - 1];
                if (actual < fastest / Math.pow(2, 1.0 / 6)) {
                    shutterText = "—";
                } else if (actual <= slowest * Math.pow(2, 1.0 / 6)) {
                    int k = shutters.nearest(actual);
                    shutterText = shutters.names[k];
                    double dev = ExposureMath.log2(shutters.values[k] / actual);
                    tag = ExposureMath.stopTag(dev);
                    exact = tag.isEmpty();
                    usable = true;
                } else if (bulb) {
                    shutterText = "B " + ExposureMath.formatDuration(actual);
                    exact = true;
                    usable = true;
                } else {
                    shutterText = "—";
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
            String apertureText = "f/" + apertures.names[i];
            if (usable) {
                String pair = apertureText + " – " + shutterText + (tag.isEmpty() ? "" : " " + tag);
                if (first == null) first = pair;
                last = pair;
            }
            pairsList.addView(pairRow(apertureText, shutterText, tag, apertures.full[i], exact, usable));
        }
        fastestText.setText(first != null ? first : "—");
        slowestText.setText(last != null ? last : "—");
        pairsList.setTag(new boolean[]{anyCorrected, anyUnsupported});
    }

    private View pairRow(String aperture, String shutter, String tag, boolean full, boolean exact, boolean usable) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(full ? 3 : 1), 0, dp(full ? 3 : 1));
        int color = !usable ? Color.rgb(150, 150, 150) : exact ? Color.rgb(15, 15, 15) : Color.rgb(90, 90, 90);
        float size = full ? 22 : 15;
        TextView a = new TextView(this);
        a.setText(aperture);
        a.setTextColor(color);
        a.setTextSize(TypedValue.COMPLEX_UNIT_SP, size);
        a.setGravity(Gravity.END);
        TextView line = new TextView(this);
        line.setText(full ? "——" : "–");
        line.setTextColor(Color.rgb(60, 60, 60));
        line.setTextSize(TypedValue.COMPLEX_UNIT_SP, full ? 16 : 13);
        line.setGravity(Gravity.CENTER);
        TextView s = new TextView(this);
        s.setText(shutter);
        s.setTextColor(color);
        s.setTextSize(TypedValue.COMPLEX_UNIT_SP, size);
        TextView t = new TextView(this);
        t.setText(tag);
        t.setTextColor(Color.rgb(170, 90, 0));
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        row.addView(a, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.1f));
        row.addView(line, new LinearLayout.LayoutParams(dp(full ? 40 : 28), ViewGroup.LayoutParams.WRAP_CONTENT));
        row.addView(s, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.3f));
        row.addView(t, new LinearLayout.LayoutParams(dp(26), ViewGroup.LayoutParams.WRAP_CONTENT));
        return row;
    }

    private void refreshHints(double ev) {
        List<String> lines = new ArrayList<>();
        if (!calibrated && engineKey != null) lines.add("⚠ 未校准：点右下 ⚙ → 校准");
        MeterEngine.Reading r = lastReading;
        if (r != null && !hold) {
            if (r.saturated) lines.add("画面过亮，正在调整…");
            if (r.belowRange) lines.add("光线低于测量下限");
            if (r.gainRaised) lines.add("光线极暗，手机已提高 ISO，读数可能偏差，建议用参考表核对");
            if (!Double.isNaN(r.ev100) && !r.stable && !r.belowRange) lines.add("○ 测量中");
        }
        if (Double.isNaN(ev) && modeIndex == MeterEngine.METER_MULTI && multiPoints.isEmpty()) {
            lines.add("点按取景画面添加测光点（最多 " + MeterEngine.MAX_POINTS + " 个）");
        }
        String points = pointSummary(ev, totalCompStops());
        if (points != null) lines.add(points);
        Object tag = pairsList.getTag();
        Film film = currentFilm();
        if (tag instanceof boolean[] && film != null) {
            boolean[] flags = (boolean[]) tag;
            if (flags[0]) lines.add("* 已按 " + film.displayName() + " 的倒易律补偿");
            if (flags[1]) {
                lines.add("! 超出 " + film.displayName() + " 的倒易律数据范围：" + film.reciprocitySummary()
                        + (film.note.isEmpty() ? "" : "。" + film.note));
            }
        }
        if (filterIndex != 0) lines.add("已计入滤镜 " + FILTER_NAMES[filterIndex]);
        hintText.setText(String.join("\n", lines));
        hintCard.setVisibility(lines.isEmpty() ? View.GONE : View.VISIBLE);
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
    // Pickers

    private void showModePicker() {
        CharSequence[] items = new CharSequence[MODE_NAMES.length];
        for (int i = 0; i < items.length; i++) {
            android.text.SpannableString item = new android.text.SpannableString(MODE_NAMES[i] + "\n" + MODE_DESCRIPTIONS[i]);
            item.setSpan(new android.text.style.StyleSpan(Typeface.BOLD), 0, MODE_NAMES[i].length(), 0);
            item.setSpan(new android.text.style.RelativeSizeSpan(0.8f), MODE_NAMES[i].length() + 1, item.length(), 0);
            items[i] = item;
        }
        new AlertDialog.Builder(this)
                .setTitle("测光模式")
                .setSingleChoiceItems(items, modeIndex, (d, which) -> {
                    modeIndex = which;
                    save();
                    applyZoomAndRegions();
                    refreshAll();
                    d.dismiss();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void showIsoPicker() {
        Film film = currentFilm();
        int[] values = ExposureMath.ISO_VALUES;
        String[] items = new String[values.length];
        int checked = 0;
        for (int i = 0; i < values.length; i++) {
            String note = "";
            if (film != null) {
                if (values[i] == film.iso) note = "（盒标）";
                else {
                    double stops = ExposureMath.log2((double) values[i] / film.iso);
                    note = String.format(Locale.US, "（%s %s 档）", stops > 0 ? "增感" : "减感",
                            ExposureMath.stopTag(stops).replace("+", "").replace("−", ""));
                }
            }
            items[i] = values[i] + note;
            if (values[i] == currentIso()) checked = i;
        }
        new AlertDialog.Builder(this)
                .setTitle("ISO / EI")
                .setSingleChoiceItems(items, checked, (d, which) -> {
                    setIso(values[which]);
                    d.dismiss();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void showFilterPicker() {
        new AlertDialog.Builder(this)
                .setTitle("滤镜（按厂商常用系数计入曝光）")
                .setSingleChoiceItems(FILTER_NAMES, filterIndex, (d, which) -> {
                    filterIndex = which;
                    save();
                    refreshAll();
                    d.dismiss();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void showFilmPicker() {
        List<Film> all = new ArrayList<>(Film.catalogue());
        all.addAll(customFilms);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(16), dp(8), dp(16), 0);
        EditText search = new EditText(this);
        search.setHint("搜索，例如 Provia、反转、400");
        search.setSingleLine(true);
        box.addView(search);
        ListView list = new ListView(this);
        List<Film> shown = new ArrayList<>();
        List<String> labels = new ArrayList<>();
        ArrayAdapter<String> adapter = new ArrayAdapter<>(this, android.R.layout.simple_list_item_1, labels);
        list.setAdapter(adapter);
        Runnable filter = () -> {
            String q = search.getText().toString().trim().toLowerCase(Locale.ROOT);
            shown.clear();
            labels.clear();
            for (Film f : all) {
                String text = (f.displayName() + " " + f.type + " " + f.iso).toLowerCase(Locale.ROOT);
                if (q.isEmpty() || text.contains(q)) {
                    shown.add(f);
                    labels.add(f.displayName() + "\n" + f.type + " · ISO " + f.iso);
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
        box.addView(list, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(420)));
        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle("选择胶卷")
                .setView(box)
                .setNeutralButton("自定义胶卷", (d, w) -> showCustomFilm())
                .setNegativeButton("不选胶卷", (d, w) -> setFilm(null))
                .create();
        list.setOnItemClickListener((parent, view, position, id) -> {
            Film f = shown.get(position);
            dialog.dismiss();
            showFilmDetail(f);
        });
        dialog.show();
    }

    private void showFilmDetail(Film f) {
        StringBuilder sb = new StringBuilder();
        sb.append(f.type).append(" · 盒标 ISO ").append(f.iso).append("\n\n倒易律：").append(f.reciprocitySummary());
        if (!f.note.isEmpty()) sb.append("\n").append(f.note);
        if (f.source != null) sb.append("\n\n来源：").append(f.source);
        new AlertDialog.Builder(this)
                .setTitle(f.displayName())
                .setMessage(sb.toString())
                .setPositiveButton("使用这款胶卷", (d, w) -> setFilm(f))
                .setNegativeButton("返回", (d, w) -> showFilmPicker())
                .show();
    }

    private void showCustomFilm() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(8), dp(20), dp(8));
        EditText name = field("名称", InputType.TYPE_CLASS_TEXT);
        EditText iso = field("ISO", InputType.TYPE_CLASS_NUMBER);
        Spinner type = spinner(new String[]{Film.SLIDE, Film.NEGATIVE, Film.BW, Film.CINE}, 0);
        EditText power = field("倒易律指数 p（可空，例如 1.31）",
                InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL);
        box.addView(name);
        box.addView(iso);
        box.addView(type);
        box.addView(power);
        new AlertDialog.Builder(this)
                .setTitle("自定义胶卷")
                .setView(box)
                .setPositiveButton("保存并使用", (d, w) -> {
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
                })
                .setNegativeButton("取消", null)
                .show();
    }

    // ---- Camera profiles

    private void showProfiles() {
        List<String> items = new ArrayList<>();
        items.add((activeProfileId == null ? "✓ " : "") + "无（不限制光圈和快门）");
        for (CameraProfile p : profiles) items.add((p.id.equals(activeProfileId) ? "✓ " : "") + p.title());
        items.add("＋ 添加相机");
        CameraProfile active = activeProfile();
        if (active != null) items.add("✎ 编辑当前相机");
        new AlertDialog.Builder(this)
                .setTitle("设备配置")
                .setItems(items.toArray(new String[0]), (d, which) -> {
                    if (which == 0) {
                        selectProfile(null);
                    } else if (which <= profiles.size()) {
                        selectProfile(profiles.get(which - 1));
                    } else if (which == profiles.size() + 1) {
                        editProfile(null);
                    } else if (active != null) {
                        editProfile(active);
                    }
                })
                .show();
    }

    private void selectProfile(CameraProfile p) {
        activeProfileId = p != null ? p.id : null;
        focalEq = p != null ? p.equivalentFocal() : 0;
        save();
        applyZoomAndRegions();
        refreshAll();
    }

    private void editProfile(CameraProfile existing) {
        CameraProfile p = existing != null ? existing : new CameraProfile();
        ExposureMath.Scale apertures = ExposureMath.apertureScale(ExposureMath.STEP_THIRD);
        ExposureMath.Scale shutters = ExposureMath.shutterScale(ExposureMath.STEP_THIRD);

        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(8), dp(20), dp(8));
        EditText body = field("机身，例如 Nikon FM2", InputType.TYPE_CLASS_TEXT);
        body.setText(p.body);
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
        bulb.setChecked(p.bulb);

        box.addView(body);
        box.addView(lens);
        box.addView(focal);
        box.addView(formRow("画幅", format));
        box.addView(formRow("最大光圈", maxAp));
        box.addView(formRow("最小光圈", minAp));
        box.addView(formRow("光圈步进", apStep));
        box.addView(formRow("最快快门", fast));
        box.addView(formRow("最慢快门", slow));
        box.addView(formRow("快门档位", shStep));
        box.addView(bulb);
        TextView filmNote = label("胶卷在主界面的「胶片」卡片里选择，会保存到这台相机。", LABEL);
        filmNote.setPadding(0, dp(8), 0, 0);
        box.addView(filmNote);
        ScrollView scroll = new ScrollView(this);
        scroll.addView(box);

        AlertDialog.Builder b = new AlertDialog.Builder(this)
                .setTitle(existing == null ? "添加相机" : "编辑相机")
                .setView(scroll)
                .setPositiveButton("保存", (d, w) -> {
                    p.body = body.getText().toString().trim();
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
                })
                .setNegativeButton("取消", null);
        if (existing != null) {
            b.setNeutralButton("删除", (d, w) -> {
                profiles.remove(existing);
                if (existing.id.equals(activeProfileId)) activeProfileId = null;
                save();
                applyZoomAndRegions();
                refreshAll();
            });
        }
        b.show();
    }

    private View formRow(String name, View control) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        TextView l = new TextView(this);
        l.setText(name);
        row.addView(l, new LinearLayout.LayoutParams(dp(88), ViewGroup.LayoutParams.WRAP_CONTENT));
        row.addView(control, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        return row;
    }

    private Spinner spinner(String[] items, int selected) {
        Spinner s = new Spinner(this);
        ArrayAdapter<String> a = new ArrayAdapter<>(this, android.R.layout.simple_spinner_item, items);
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

    private EditText field(String hint, int type) {
        EditText e = new EditText(this);
        e.setHint(hint);
        e.setInputType(type);
        e.setSingleLine(true);
        return e;
    }

    // =========================================================================================================
    // Settings, calibration, diagnostics

    private void showSettings() {
        String lens = cameraIds != null && cameraIndex < cameraIds.size() ? cameraIds.get(cameraIndex) : "?";
        String[] items = {
                "校准" + (calibrated ? "（已校准）" : "（未校准）"),
                "防频闪：" + FLICKER_NAMES[flickerMode],
                "手机镜头：" + lens,
                "诊断信息"};
        new AlertDialog.Builder(this)
                .setTitle("设置")
                .setItems(items, (d, which) -> {
                    switch (which) {
                        case 0:
                            showCalibrationDialog();
                            break;
                        case 1:
                            flickerMode = (flickerMode + 1) % FLICKER_NAMES.length;
                            save();
                            if (engine != null) engine.setFlickerHalfPeriod(FLICKER_HALF_PERIOD[flickerMode]);
                            showSettings();
                            break;
                        case 2:
                            switchCamera();
                            break;
                        default:
                            showDiagnostics();
                            break;
                    }
                })
                .show();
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
        Toast.makeText(this, "已切换到镜头 " + cameraIds.get(cameraIndex) + "，每个镜头需要单独校准", Toast.LENGTH_LONG).show();
    }

    private void showDiagnostics() {
        StringBuilder sb = new StringBuilder();
        if (engineKey == null) {
            sb.append("相机还没打开");
        } else {
            sb.append(String.format(Locale.US, "测光引擎 %s · 手机光圈 f/%.2f · 主摄等效 %.0fmm", engineLabel,
                    phoneAperture, phoneEq));
            MeterEngine.Reading r = lastReading;
            if (r != null) {
                sb.append(String.format(Locale.US, "\n手机曝光 %s · ISO %d", ExposureMath.formatDuration(r.phoneSeconds),
                        r.phoneIso));
                sb.append(String.format(Locale.US, "\n信号 %.4f / 基准 %.4f", r.signal, r.reference));
                if ("RAW".equals(engineLabel)) sb.append(r.shadingCorrected ? "\n暗角已校正" : "\n无暗角数据");
                if (r.gainRaised) sb.append("\n已提高手机 ISO（高 ISO 增益未经验证）");
            }
            sb.append(String.format(Locale.US, "\n微调 %+.2f 档 · %s", fineSixths / 6.0, calibrated ? "已校准" : "未校准"));
            sb.append(String.format(Locale.US, "\n取景放大 %.2f×", zoom()));
        }
        new AlertDialog.Builder(this).setTitle("诊断信息").setMessage(sb.toString()).setPositiveButton("好", null).show();
    }

    private void showCalibrationDialog() {
        if (engineKey == null) {
            Toast.makeText(this, "相机还没准备好", Toast.LENGTH_SHORT).show();
            return;
        }
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(8), dp(20), dp(8));

        TextView intro = new TextView(this);
        intro.setText("方法一（推荐）：用单点模式对准参考测光表测过的同一区域，等读数稳定后，"
                + "填入参考表给出的正确曝光，点「用参考读数校准」。\n\n"
                + "方法二：白天户外光线充足时，对准均匀的灰卡或墙面，点「日光自动校准」。\n\n"
                + "当前基准 " + String.format(Locale.US, "%.4f", reference)
                + (calibrated ? "（已校准）" : "（默认值）"));
        box.addView(intro);

        EditText isoField = field("ISO（例如 800）", InputType.TYPE_CLASS_NUMBER);
        EditText apField = field("光圈（例如 2.8）", InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL);
        EditText shField = field("快门（例如 1/100 或 0.5）", InputType.TYPE_CLASS_TEXT);
        isoField.setText(prefs.getString("calIso", ""));
        apField.setText(prefs.getString("calAp", ""));
        shField.setText(prefs.getString("calSh", ""));
        box.addView(isoField);
        box.addView(apField);
        box.addView(shField);

        LinearLayout fineRow = new LinearLayout(this);
        fineRow.setOrientation(LinearLayout.HORIZONTAL);
        fineRow.setGravity(Gravity.CENTER_VERTICAL);
        TextView fineLabel = new TextView(this);
        fineLabel.setText("微调");
        TextView fineValue = new TextView(this);
        fineValue.setGravity(Gravity.CENTER);
        Runnable showFine = () -> fineValue.setText(String.format(Locale.US, "%+.2f 档", fineSixths / 6.0));
        showFine.run();
        Button minus = new Button(this);
        minus.setText("−");
        minus.setOnClickListener(v -> {
            fineSixths = Math.max(-12, fineSixths - 1);
            prefs.edit().putInt("fine_" + engineKey, fineSixths).apply();
            showFine.run();
            refreshReading();
        });
        Button plus = new Button(this);
        plus.setText("+");
        plus.setOnClickListener(v -> {
            fineSixths = Math.min(12, fineSixths + 1);
            prefs.edit().putInt("fine_" + engineKey, fineSixths).apply();
            showFine.run();
            refreshReading();
        });
        fineRow.addView(fineLabel, new LinearLayout.LayoutParams(dp(56), ViewGroup.LayoutParams.WRAP_CONTENT));
        fineRow.addView(minus, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        fineRow.addView(fineValue, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        fineRow.addView(plus, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        box.addView(fineRow);

        Button reset = new Button(this);
        reset.setText("恢复默认基准");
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
                refreshReading();
                dialog.dismiss();
            });
        });
        dialog.show();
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
