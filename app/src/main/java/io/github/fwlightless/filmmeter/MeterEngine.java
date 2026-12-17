package io.github.fwlightless.filmmeter;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.ImageFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.SurfaceTexture;
import android.hardware.camera2.CameraAccessException;
import android.hardware.camera2.CameraCaptureSession;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraDevice;
import android.hardware.camera2.CameraManager;
import android.hardware.camera2.CameraMetadata;
import android.hardware.camera2.CaptureRequest;
import android.hardware.camera2.CaptureResult;
import android.hardware.camera2.TotalCaptureResult;
import android.hardware.camera2.params.BlackLevelPattern;
import android.hardware.camera2.params.LensShadingMap;
import android.hardware.camera2.params.OutputConfiguration;
import android.hardware.camera2.params.SessionConfiguration;
import android.hardware.camera2.params.StreamConfigurationMap;
import android.hardware.camera2.params.TonemapCurve;
import android.media.Image;
import android.media.ImageReader;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.util.Range;
import android.util.Size;
import android.view.Surface;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executor;

/**
 * Camera2 metering with auto-exposure switched off.
 *
 * The phone never decides the exposure. The engine picks a known sensor exposure (shutter + gain), measures how
 * bright the metered area came out in the RAW data (or linear YUV as a fallback), and computes the scene EV from
 * that: EV = EV(exposure) + log2(signal / reference). The vendor's auto-exposure tuning, including any low-light
 * brightening, is never consulted. The exposure is steered so the metered area stays near the reference, where the
 * reading is most precise.
 */
final class MeterEngine {
    private static final String TAG = "Lightless";

    static final int METER_SPOT = 0;
    /**
     * Highlight priority meters this percentile of the frame: high enough that a window or sky covering a few
     * percent of the frame counts (the 95th percentile missed them), low enough to ignore tiny specular glints.
     */
    static final double HIGHLIGHT_PERCENTILE = 0.99;
    static final int METER_CENTER = 1;
    static final int METER_AVERAGE = 2;
    static final int METER_MATRIX = 3;
    static final int METER_HIGHLIGHT = 4;
    static final int METER_MULTI = 5;
    static final int METER_AUTO_ZONE = 6;
    static final int MAX_POINTS = 5;
    static final int WB_AUTO = 0;
    static final int WB_DAYLIGHT = 1;
    static final int WB_TUNGSTEN = 2;
    /** Luminance histogram: bins of HISTOGRAM_STEP stops from HISTOGRAM_MIN stops relative to mid-grey. */
    static final int HISTOGRAM_BINS = 40;
    static final double HISTOGRAM_MIN = -6;
    static final double HISTOGRAM_STEP = 0.25;
    private static final int AUTO_GRID = 9;
    /** Fine zone grid for whole-frame patterns, along the sensor's long and short side; divisible by 5. */
    private static final int ZONES_LONG = 20;
    private static final int ZONES_SHORT = 15;

    static final String MODE_RAW = "RAW";
    static final String MODE_YUV = "YUV";

    /** Longest phone exposure used while metering, to keep the preview usable. */
    private static final double MAX_METER_SECONDS = 0.5;
    /**
     * Longest phone exposure while framing: longer ones smear the preview when hand-held. Past it the phone's
     * ISO goes up; Measure switches to precise mode, which allows MAX_METER_SECONDS at base ISO again.
     */
    static final double LIVE_MAX_SECONDS = 1.0 / 15;
    /** Gain ceiling: beyond this most sensors only add digital gain and noise. */
    private static final int ISO_CAP = 6400;
    private static final long RAW_WATCHDOG_MS = 3000;

    interface Listener {
        void onEngineReady(String cameraId, String engineKey, String label, double aperture, double equivalentFocal);

        void onReading(Reading reading);

        void onCalibrationDone(boolean ok, double reference, double aeEv100, String message);

        /** Long-exposure check finished: per exposure time, the fraction of the expected light that arrived. */
        void onLinearityDone(boolean ok, double[] seconds, double[] efficiency, String message);

        void onEngineError(String message);
    }

    static final class Reading {
        /** Scene EV100 with the current reference (fine offset not applied). NaN when unknown. */
        double ev100 = Double.NaN;
        /**
         * Diagnostics: EV100 of each cell of a 5x5 grid over the film frame, row-major in display orientation
         * (fine offset not applied). Null unless switched on.
         */
        double[] zoneEv;
        /**
         * The fine metering cells behind zoneEv: EV100 of each and its centre in 0..1 of the frame (display
         * orientation), for metering a small subject; null when zoneEv is.
         */
        double[] fineEv;
        float[] fineX;
        float[] fineY;
        /**
         * Stops by which the phone exposure sits under mid-grey on purpose (to keep highlights linear, or at the
         * longest exposure in the dark), for brightening the preview; 0 when it does not.
         */
        double previewUnderStops;
        boolean stable;
        boolean saturated;
        boolean belowRange;
        double signal;
        double reference;
        double phoneSeconds;
        int phoneIso;
        String label = "";
        /** RAW only: whether the lens shading map was available to correct vignetting. */
        boolean shadingCorrected;
        /** Shading gain the phone reports for the measured area (whether or not it is applied). */
        double shadingGain = Double.NaN;
        /** The scene was too dark for base ISO, so phone gain was raised; its accuracy is unverified. */
        boolean gainRaised;
        /** Taken in precise mode (long exposures at base ISO allowed). */
        boolean precise;
        /** The exposure time was held at the framing limit: precise mode would read at a lower gain. */
        boolean timeCapped;
        /** Luminance correction applied for the light's colour, in stops (0 when off or unknown). */
        double colourStops;
        /** Red / green ratio of the measured area, black removed. */
        double redGreen = Double.NaN;
        double blueGreen = Double.NaN;
        /** Colour temperature of the light in kelvin, from the camera's colour matrices (NaN if unknown). */
        double kelvin = Double.NaN;
        /** Colour temperature from the average colour of the measured area alone (for diagnostics). */
        double sceneKelvin = Double.NaN;
        String lumaSource;
        /** Multi-spot / auto-zone: scene EV100 of each point (reference applied, fine offset not). */
        double[] pointEv;
        /** Auto-zone: point centres in normalized display coordinates (dark, mid, bright). */
        float[] pointX;
        float[] pointY;
        /** Luminance histogram of the frame in stops relative to mid-grey, or null when switched off. */
        int[] histogram;
        /** Points darker than the sensor can resolve at this exposure; their EV is only an upper bound. */
        boolean[] pointBelowRange;
    }

    private static final class FrameMeta {
        /** Colour temperature the phone's auto white balance settled on for this frame, or NaN. */
        double awbKelvin = Double.NaN;
        /** Exposure time corrected by the long-exposure table; what the light actually received. */
        double seconds;
        /** Exposure time as the camera reported it. */
        double reportedSeconds;
        int iso;
        int boost = 100;
        double black = Double.NaN;
        /** Per-photosite black levels of the 2x2 cell, row-major; null when the camera does not report them. */
        double[] blackCells;
        double white = Double.NaN;
        Integer aeState;
        /** RAW only: the lens shading (vignetting) gains the ISP would apply. */
        LensShadingMap shading;
    }

    private static final class FrameStat {
        double mean;
        double saturatedFraction;
        /** Per-zone means for matrix metering, row-major in sensor orientation; null otherwise. */
        double[] zoneMeans;
        int zoneCols = 1;
        int zoneRows = 1;
        /** Highlight priority: histogram of vignetting-corrected sample values; bins span 0..histogramMax. */
        long[] histogram;
        double histogramMax;
        /** The same samples uncorrected, to tell whether the brightest ones really clip on the sensor. */
        long[] rawHistogram;
        double rawHistogramMax;
        /** Multi-spot: raw mean and clipped fraction of each point. */
        double[] pointMeans;
        double[] pointSaturated;
        /** RAW: mean red, green and blue photosite values of the whole measured area (black included). */
        double rMean = Double.NaN;
        double gMean = Double.NaN;
        double bMean = Double.NaN;
        /** Measured area in normalized sensor coordinates (left, top, right, bottom). */
        double[] area;
        /** Multi-spot: centre of each point, normalized sensor coordinates. */
        double[] pointCx;
        double[] pointCy;
    }

    private final Context context;
    private final Listener listener;
    private final CameraManager manager;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private HandlerThread thread;
    private Handler handler;
    private Executor executor;

    // Configuration, read on the camera thread.
    private volatile RectF displayRegion = new RectF(0.45f, 0.46f, 0.55f, 0.54f);
    private volatile double flickerHalfPeriod = 1.0 / 120;
    private volatile int meteringMode = METER_SPOT;
    private volatile RectF[] points = new RectF[0];
    /** The part of the frame that is shown (focal-length crop), in normalized display coordinates. */
    private volatile RectF frameRegion = new RectF(0f, 0f, 1f, 1f);
    private volatile int whiteBalance = WB_AUTO;
    private volatile boolean mono;
    private volatile boolean histogramEnabled;
    private volatile int[] latestHistogram;
    /** Most recent lens shading map, for the histograms (which are built before the frame's metadata arrives). */
    private volatile LensShadingMap latestShading;
    /** Signal of the metered value at the current phone exposure: the histogram's zero. */
    private volatile double histogramRef = Double.NaN;
    private volatile double reference = Double.NaN;

    // Camera state (camera thread only).
    private String cameraId;
    private CameraCharacteristics chars;
    private CameraDevice device;
    private CameraCaptureSession session;
    private SurfaceTexture surfaceTexture;
    private Surface previewSurface;
    private ImageReader reader;
    private Size previewSize;
    private Size readerSize;
    private String mode;
    private boolean linearTonemap;
    private boolean closed;

    private double aperture = 1.8;
    private int isoMin = 100;
    private int isoMax = 3200;
    private double tMin = 1e-4;
    private double tMax = MAX_METER_SECONDS;
    private double sensorMaxSeconds = MAX_METER_SECONDS;

    // Long-exposure check: exposure times stepped at base ISO, light received per second compared.
    private static final double[] LIN_TIMES = {1 / 120.0, 1 / 60.0, 1 / 30.0, 1 / 15.0, 1 / 8.0, 1 / 4.0, 1 / 2.0};
    private boolean linTesting;
    private int linIndex;
    private int linSkip;
    private double linSum;
    private int linCount;
    private long linStartMs;
    private final List<double[]> linSamples = new ArrayList<>();
    /** Correction table: exposure time and the fraction of light received relative to short exposures. */
    private volatile double[] linTimes;
    private volatile double[] linEfficiency;
    private int sensorOrientation = 90;
    private int cfa = -1;
    private double staticWhite = 1023;
    private double[] staticBlack = {64, 64, 64, 64};
    /** Weights turning black-subtracted (R, G, B) into luminance, scaled so a daylight grey gives Y = G. */
    private double[] lumaWeights;
    private volatile boolean lumaMode = false;
    private volatile boolean shadingMode = true;
    private double lastShadingCentre = Double.NaN;

    /** Two-point colour calibration: no correction at red/green [rg1], [stops] at [rg2]; NaN clears it. */
    private volatile double[] colourCal;

    void setColourCalibration(double rg1, double rg2, double stops) {
        colourCal = Double.isNaN(rg1) || Double.isNaN(rg2) || Double.isNaN(stops) || Math.abs(Math.log(rg2 / rg1)) < 0.05
                ? null : new double[]{rg1, rg2, stops};
    }

    private volatile boolean zoneDiagnostics;

    /** Whether readings carry the EV100 of each cell of a 5x5 grid over the frame (see Reading.zoneEv). */
    void setZoneDiagnostics(boolean on) {
        zoneDiagnostics = on;
    }

    private volatile double highlightPlacement = ExposureMath.HIGHLIGHT_PLACEMENT_STOPS;

    /** Stops above mid-grey at which highlight priority places the brightest 1% of the frame. */
    void setHighlightPlacement(double stops) {
        highlightPlacement = stops;
    }

    void setShadingMode(boolean on) {
        shadingMode = on;
    }
    private String lumaSource = "无";
    private boolean boostSupported;
    private boolean zoomRatioSupported;
    private boolean afContinuous;
    private boolean shadingMapSupported;
    private long minFrameDurationNs;

    // Metering loop state.
    private double requestedH = Double.NaN;
    private final LinkedHashMap<Long, FrameMeta> pendingMeta = new LinkedHashMap<>();
    private final LinkedHashMap<Long, FrameStat> pendingStat = new LinkedHashMap<>();
    private int joinedFrames;
    private double ema = Double.NaN;
    private int emaCount;
    private long lastPublishMs;

    // Auto-exposure calibration.
    private boolean calibrating;
    private long calibrationStartMs;
    private final List<double[]> calibrationSamples = new ArrayList<>();
    private static final RectF CALIBRATION_REGION = new RectF(0.3f, 0.3f, 0.7f, 0.7f);

    MeterEngine(Context context, Listener listener) {
        this.context = context.getApplicationContext();
        this.listener = listener;
        this.manager = (CameraManager) context.getSystemService(Context.CAMERA_SERVICE);
    }

    // ---------------------------------------------------------------------------------------------------------
    // Public API (main thread)

    static List<String> backCameras(Context context) {
        CameraManager m = (CameraManager) context.getSystemService(Context.CAMERA_SERVICE);
        List<String> ids = new ArrayList<>();
        try {
            for (String id : m.getCameraIdList()) {
                CameraCharacteristics c = m.getCameraCharacteristics(id);
                Integer facing = c.get(CameraCharacteristics.LENS_FACING);
                if (facing == null || facing != CameraCharacteristics.LENS_FACING_BACK) continue;
                if (!hasCapability(c, CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR)) continue;
                ids.add(id);
            }
        } catch (CameraAccessException | RuntimeException e) {
            Log.w(TAG, "listing cameras failed", e);
        }
        return ids;
    }

    void open(String id, SurfaceTexture texture) {
        thread = new HandlerThread("meter-camera");
        thread.start();
        handler = new Handler(thread.getLooper());
        executor = handler::post;
        handler.post(() -> openOnThread(id, texture));
    }

    void close() {
        if (handler == null) return;
        Handler h = handler;
        HandlerThread t = thread;
        h.post(() -> {
            closed = true;
            releaseSession();
            if (device != null) {
                device.close();
                device = null;
            }
            if (previewSurface != null) {
                previewSurface.release();
                previewSurface = null;
            }
            t.quitSafely();
        });
        handler = null;
        thread = null;
    }

    void setRegion(RectF region) {
        displayRegion = new RectF(region);
        Handler h = handler;
        if (h != null) h.post(this::resetAverage);
    }

    void setMeteringMode(int mode) {
        meteringMode = mode;
        Handler h = handler;
        if (h != null) h.post(this::resetAverage);
    }

    /** Multi-spot points as rectangles in normalized display coordinates. */
    void setPoints(List<RectF> regions) {
        RectF[] copy = new RectF[regions.size()];
        for (int i = 0; i < copy.length; i++) copy[i] = new RectF(regions.get(i));
        points = copy;
        Handler h = handler;
        if (h != null) h.post(this::resetAverage);
    }

    void setFrameRegion(RectF region) {
        frameRegion = new RectF(region);
        Handler h = handler;
        if (h != null) h.post(this::resetAverage);
    }

    /** Preview look only: RAW metering is not affected. */
    void setPreviewLook(int wb, boolean monochrome) {
        whiteBalance = wb;
        mono = monochrome;
        Handler h = handler;
        if (h != null) h.post(this::applyRequest);
    }

    void setHistogramEnabled(boolean enabled) {
        histogramEnabled = enabled;
        if (!enabled) latestHistogram = null;
    }

    private volatile boolean precise;

    /**
     * Precise mode: allow exposures up to MAX_METER_SECONDS at base ISO (the preview smears), for a Measure in
     * low light. Off, exposures stop at LIVE_MAX_SECONDS and the gain rises instead.
     */
    void setPrecise(boolean on) {
        if (precise == on) return;
        precise = on;
        Handler h = handler;
        if (h != null) {
            h.post(() -> {
                resetAverage();
                applyRequest();
            });
        }
    }

    private double timeCap() {
        return precise ? tMax : Math.min(tMax, LIVE_MAX_SECONDS);
    }

    void setFlickerHalfPeriod(double seconds) {
        flickerHalfPeriod = seconds;
        Handler h = handler;
        if (h != null) h.post(this::applyRequest);
    }

    void setReference(double newReference) {
        Handler h = handler;
        if (h == null) {
            reference = newReference;
            return;
        }
        h.post(() -> {
            double old = reference;
            reference = newReference;
            if (!Double.isNaN(ema) && old > 0 && newReference > 0) {
                ema += ExposureMath.log2(old / newReference);
            }
        });
    }

    /** Sets the long-exposure correction measured earlier; null clears it. */
    void setLinearity(double[] times, double[] efficiency) {
        if (times == null || efficiency == null || times.length != efficiency.length || times.length == 0) {
            linTimes = null;
            linEfficiency = null;
        } else {
            linTimes = times.clone();
            linEfficiency = efficiency.clone();
        }
    }

    /** Fraction of the light a [seconds] exposure really collects, interpolated in log time. */
    private double efficiency(double seconds) {
        double[] t = linTimes;
        double[] e = linEfficiency;
        if (t == null || e == null || seconds <= t[0]) return 1.0;
        if (seconds >= t[t.length - 1]) return e[e.length - 1];
        for (int i = 1; i < t.length; i++) {
            if (seconds <= t[i]) {
                double f = ExposureMath.log2(seconds / t[i - 1]) / ExposureMath.log2(t[i] / t[i - 1]);
                return e[i - 1] + f * (e[i] - e[i - 1]);
            }
        }
        return 1.0;
    }

    /**
     * Steps the exposure time at base ISO over a steady, dimly lit surface and checks that the signal grows in
     * proportion. Some phones shorten long exposures without saying so.
     */
    void startLinearityTest() {
        Handler h = handler;
        if (h == null) return;
        h.post(() -> {
            if (session == null || !MODE_RAW.equals(mode)) {
                postLinearity(false, null, null, session == null ? "相机还没准备好" : "需要 RAW 测光引擎");
                return;
            }
            linTesting = true;
            linIndex = 0;
            linSkip = 0;
            linSum = 0;
            linCount = 0;
            linSamples.clear();
            linStartMs = SystemClock.elapsedRealtime();
            applyRequest();
        });
    }

    private void postLinearity(boolean ok, double[] t, double[] e, String message) {
        mainHandler.post(() -> listener.onLinearityDone(ok, t, e, message));
    }

    private void collectLinearity(FrameMeta meta, double signal, FrameStat stat) {
        if (SystemClock.elapsedRealtime() - linStartMs > 25_000) {
            finishLinearity();
            return;
        }
        double target = LIN_TIMES[linIndex];
        if (Math.abs(meta.reportedSeconds - target) > target * 0.05 || meta.iso > isoMin * 1.05) return;
        if (linSkip < 2) { // let the sensor settle on the new setting
            linSkip++;
            return;
        }
        linSum += signal;
        linCount++;
        if (linCount < 4) return;
        double mean = linSum / linCount;
        linSamples.add(new double[]{target, mean, stat.saturatedFraction});
        boolean clipped = mean > 0.7 || stat.saturatedFraction > 0.02;
        linIndex++;
        if (clipped || linIndex >= LIN_TIMES.length || LIN_TIMES[linIndex] > sensorMaxSeconds * 1.01) {
            finishLinearity();
            return;
        }
        linSkip = 0;
        linSum = 0;
        linCount = 0;
        applyRequest();
    }

    private void finishLinearity() {
        linTesting = false;
        applyRequest();
        // Reference: the shortest exposure with enough signal to trust. Daylight calibration and bright scenes
        // run at short exposures, so everything longer is compared against that.
        double[] ref = null;
        for (double[] sample : linSamples) {
            if (sample[1] >= 0.008 && sample[1] <= 0.7 && sample[2] <= 0.02) {
                ref = sample;
                break;
            }
        }
        if (ref == null) {
            postLinearity(false, null, null, linSamples.isEmpty() ? "没有拿到稳定的画面，请保持不动再试"
                    : "画面太暗或太亮，请换一面亮度适中的墙再试");
            return;
        }
        if (ref[0] > 1 / 60.0 * 1.01) {
            postLinearity(false, null, null, String.format(java.util.Locale.US,
                    "画面太暗：最短只能从 %s 开始比。请离灯近一些，找一面索尼读数在 f/2.8、ISO 400 下约 1/30～1/60 的墙再试",
                    ExposureMath.formatDuration(ref[0])));
            return;
        }
        List<double[]> good = new ArrayList<>();
        for (double[] sample : linSamples) {
            if (sample[0] < ref[0] || sample[1] > 0.7 || sample[2] > 0.02) continue;
            double e = (sample[1] / sample[0]) / (ref[1] / ref[0]);
            good.add(new double[]{sample[0], e});
        }
        if (good.size() < 3 || good.get(good.size() - 1)[0] < 1 / 8.0 * 0.99) {
            postLinearity(false, null, null, "画面太亮，长曝光会过曝：请对着稍暗一些的墙再试");
            return;
        }
        double[] t = new double[good.size()];
        double[] e = new double[good.size()];
        for (int i = 0; i < t.length; i++) {
            t[i] = good.get(i)[0];
            e[i] = ExposureMath.clamp(good.get(i)[1], 0.25, 2.0);
        }
        setLinearity(t, e);
        postLinearity(true, t, e, null);
    }

    void startAutoExposureCalibration() {
        Handler h = handler;
        if (h == null) return;
        h.post(() -> {
            if (session == null) {
                postCalibration(false, Double.NaN, Double.NaN, "相机还没准备好");
                return;
            }
            calibrating = true;
            calibrationStartMs = SystemClock.elapsedRealtime();
            calibrationSamples.clear();
            applyRequest();
        });
    }

    // ---------------------------------------------------------------------------------------------------------
    // Opening and configuring (camera thread)

    @SuppressLint("MissingPermission")
    private void openOnThread(String id, SurfaceTexture texture) {
        cameraId = id;
        surfaceTexture = texture;
        try {
            chars = manager.getCameraCharacteristics(id);
            readCharacteristics();
            manager.openCamera(id, new CameraDevice.StateCallback() {
                @Override
                public void onOpened(CameraDevice camera) {
                    if (closed) {
                        camera.close();
                        return;
                    }
                    device = camera;
                    boolean raw = hasCapability(chars, CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_RAW)
                            && largest43(map().getOutputSizes(ImageFormat.RAW_SENSOR), Integer.MAX_VALUE) != null;
                    configure(raw ? MODE_RAW : MODE_YUV);
                }

                @Override
                public void onDisconnected(CameraDevice camera) {
                    camera.close();
                    device = null;
                    postError("相机被其他应用占用或已断开");
                }

                @Override
                public void onError(CameraDevice camera, int error) {
                    camera.close();
                    device = null;
                    postError("无法打开相机（错误 " + error + "）");
                }
            }, handler);
        } catch (CameraAccessException | RuntimeException e) {
            postError("无法打开相机：" + e.getMessage());
        }
    }

    private StreamConfigurationMap map() {
        return chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
    }

    private void readCharacteristics() {
        float[] apertures = chars.get(CameraCharacteristics.LENS_INFO_AVAILABLE_APERTURES);
        if (apertures != null && apertures.length > 0 && apertures[0] > 0) aperture = apertures[0];

        Range<Integer> isoRange = chars.get(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE);
        if (isoRange != null) {
            isoMin = isoRange.getLower();
            isoMax = Math.min(isoRange.getUpper(), ISO_CAP);
            if (isoMax < isoMin) isoMax = isoMin;
        }
        Range<Long> expRange = chars.get(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE);
        if (expRange != null) {
            tMin = expRange.getLower() / 1e9;
            tMax = Math.min(expRange.getUpper() / 1e9, MAX_METER_SECONDS);
        }
        Long maxFrame = chars.get(CameraCharacteristics.SENSOR_INFO_MAX_FRAME_DURATION);
        if (maxFrame != null && maxFrame > 0) tMax = Math.min(tMax, maxFrame / 1e9);
        sensorMaxSeconds = expRange != null ? expRange.getUpper() / 1e9 : tMax;
        if (maxFrame != null && maxFrame > 0) sensorMaxSeconds = Math.min(sensorMaxSeconds, maxFrame / 1e9);
        Integer orientation = chars.get(CameraCharacteristics.SENSOR_ORIENTATION);
        if (orientation != null) sensorOrientation = orientation;

        Integer arrangement = chars.get(CameraCharacteristics.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT);
        cfa = arrangement != null ? arrangement : -1;
        Integer white = chars.get(CameraCharacteristics.SENSOR_INFO_WHITE_LEVEL);
        if (white != null && white > 0) staticWhite = white;
        lumaWeights = luminanceWeights(chars.get(CameraCharacteristics.SENSOR_COLOR_TRANSFORM1),
                chars.get(CameraCharacteristics.SENSOR_CALIBRATION_TRANSFORM1));
        lumaSource = "相机矩阵1";
        if (lumaWeights == null) {
            lumaWeights = luminanceWeights(chars.get(CameraCharacteristics.SENSOR_COLOR_TRANSFORM2),
                    chars.get(CameraCharacteristics.SENSOR_CALIBRATION_TRANSFORM2));
            lumaSource = "相机矩阵2";
        }
        colourTemp = colourTemperature(chars);
        if (lumaWeights == null) {
            // Typical Bayer sensor (from a published DNG colour matrix): good to about a tenth of a stop.
            lumaWeights = new double[]{0.953, 0.893, -0.295};
            lumaSource = "通用矩阵";
        }
        BlackLevelPattern pattern = chars.get(CameraCharacteristics.SENSOR_BLACK_LEVEL_PATTERN);
        if (pattern != null) {
            staticBlack = new double[]{
                    pattern.getOffsetForIndex(0, 0), pattern.getOffsetForIndex(1, 0),
                    pattern.getOffsetForIndex(0, 1), pattern.getOffsetForIndex(1, 1)};
        }

        Range<Integer> boostRange = chars.get(CameraCharacteristics.CONTROL_POST_RAW_SENSITIVITY_BOOST_RANGE);
        boostSupported = boostRange != null && boostRange.contains(100);
        zoomRatioSupported = chars.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE) != null;

        int[] afModes = chars.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES);
        shadingMapSupported = contains(chars.get(CameraCharacteristics.STATISTICS_INFO_AVAILABLE_LENS_SHADING_MAP_MODES),
                CameraMetadata.STATISTICS_LENS_SHADING_MAP_MODE_ON);
        afContinuous = false;
        if (afModes != null) {
            for (int m : afModes) {
                if (m == CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_PICTURE) afContinuous = true;
            }
        }
    }

    private void configure(String newMode) {
        if (device == null || closed) return;
        mode = newMode;
        releaseSession();
        try {
            StreamConfigurationMap m = map();
            previewSize = largest43(m.getOutputSizes(SurfaceTexture.class), 1920);
            if (previewSize == null) previewSize = m.getOutputSizes(SurfaceTexture.class)[0];
            int format = MODE_RAW.equals(mode) ? ImageFormat.RAW_SENSOR : ImageFormat.YUV_420_888;
            readerSize = MODE_RAW.equals(mode)
                    ? largest43(m.getOutputSizes(format), Integer.MAX_VALUE)
                    : largest43(m.getOutputSizes(format), 1280);
            if (readerSize == null) readerSize = m.getOutputSizes(format)[0];

            minFrameDurationNs = Math.max(
                    m.getOutputMinFrameDuration(SurfaceTexture.class, previewSize),
                    m.getOutputMinFrameDuration(format, readerSize));

            linearTonemap = MODE_YUV.equals(mode)
                    && hasCapability(chars, CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_POST_PROCESSING)
                    && contains(chars.get(CameraCharacteristics.TONEMAP_AVAILABLE_TONE_MAP_MODES),
                    CameraMetadata.TONEMAP_MODE_CONTRAST_CURVE);

            surfaceTexture.setDefaultBufferSize(previewSize.getWidth(), previewSize.getHeight());
            if (previewSurface == null) previewSurface = new Surface(surfaceTexture);
            reader = ImageReader.newInstance(readerSize.getWidth(), readerSize.getHeight(), format, 3);
            reader.setOnImageAvailableListener(this::onImageAvailable, handler);

            List<OutputConfiguration> outputs = Arrays.asList(
                    new OutputConfiguration(previewSurface), new OutputConfiguration(reader.getSurface()));
            final String configuredMode = mode;
            SessionConfiguration config = new SessionConfiguration(SessionConfiguration.SESSION_REGULAR, outputs,
                    executor, new CameraCaptureSession.StateCallback() {
                @Override
                public void onConfigured(CameraCaptureSession s) {
                    if (closed || !configuredMode.equals(mode)) {
                        s.close();
                        return;
                    }
                    session = s;
                    joinedFrames = 0;
                    resetAverage();
                    if (Double.isNaN(requestedH)) requestedH = ExposureMath.iso100Seconds(aperture, 7);
                    applyRequest();
                    postReady();
                    if (MODE_RAW.equals(configuredMode)) {
                        handler.postDelayed(() -> {
                            if (!closed && MODE_RAW.equals(mode) && session == s && joinedFrames == 0) {
                                Log.w(TAG, "no RAW frames, falling back to YUV");
                                configure(MODE_YUV);
                            }
                        }, RAW_WATCHDOG_MS);
                    }
                }

                @Override
                public void onConfigureFailed(CameraCaptureSession s) {
                    if (MODE_RAW.equals(configuredMode)) {
                        configure(MODE_YUV);
                    } else {
                        postError("相机配置失败");
                    }
                }
            });
            device.createCaptureSession(config);
        } catch (CameraAccessException | RuntimeException e) {
            if (MODE_RAW.equals(mode)) {
                Log.w(TAG, "RAW configuration failed", e);
                configure(MODE_YUV);
            } else {
                postError("相机配置失败：" + e.getMessage());
            }
        }
    }

    private void releaseSession() {
        if (session != null) {
            try {
                session.stopRepeating();
            } catch (CameraAccessException | RuntimeException ignored) {
            }
            session.close();
            session = null;
        }
        if (reader != null) {
            reader.close();
            reader = null;
        }
        pendingMeta.clear();
        pendingStat.clear();
    }

    private String engineKey() {
        return cameraId + "_" + mode + (linearTonemap ? "L" : "");
    }

    private String engineLabel() {
        if (MODE_RAW.equals(mode)) return "RAW";
        return linearTonemap ? "YUV 线性" : "YUV";
    }

    /** A sensible starting reference before the user calibrates. */
    static double defaultReference(String engineKey) {
        if (engineKey.endsWith(MODE_RAW)) return 0.125;
        if (engineKey.endsWith("L")) return 0.18;
        return 0.46;
    }

    // ---------------------------------------------------------------------------------------------------------
    // Requests

    private long lastExposureNs;

    private void applyRequest() {
        if (session == null || device == null || closed) return;
        try {
            CaptureRequest.Builder b = device.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW);
            b.addTarget(previewSurface);
            b.addTarget(reader.getSurface());
            b.set(CaptureRequest.CONTROL_MODE, CameraMetadata.CONTROL_MODE_AUTO);
            if (afContinuous) {
                b.set(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_PICTURE);
            }
            if (zoomRatioSupported) b.set(CaptureRequest.CONTROL_ZOOM_RATIO, 1.0f);
            int awb = whiteBalance == WB_DAYLIGHT ? CameraMetadata.CONTROL_AWB_MODE_DAYLIGHT
                    : whiteBalance == WB_TUNGSTEN ? CameraMetadata.CONTROL_AWB_MODE_INCANDESCENT
                    : CameraMetadata.CONTROL_AWB_MODE_AUTO;
            if (contains(chars.get(CameraCharacteristics.CONTROL_AWB_AVAILABLE_MODES), awb)) {
                b.set(CaptureRequest.CONTROL_AWB_MODE, awb);
            }
            if (mono && contains(chars.get(CameraCharacteristics.CONTROL_AVAILABLE_EFFECTS),
                    CameraMetadata.CONTROL_EFFECT_MODE_MONO)) {
                b.set(CaptureRequest.CONTROL_EFFECT_MODE, CameraMetadata.CONTROL_EFFECT_MODE_MONO);
            }
            if (boostSupported) b.set(CaptureRequest.CONTROL_POST_RAW_SENSITIVITY_BOOST, 100);
            if (MODE_RAW.equals(mode) && shadingMapSupported) {
                b.set(CaptureRequest.STATISTICS_LENS_SHADING_MAP_MODE,
                        CameraMetadata.STATISTICS_LENS_SHADING_MAP_MODE_ON);
            }
            if (linearTonemap) {
                float[] line = {0f, 0f, 1f, 1f};
                b.set(CaptureRequest.TONEMAP_MODE, CameraMetadata.TONEMAP_MODE_CONTRAST_CURVE);
                b.set(CaptureRequest.TONEMAP_CURVE, new TonemapCurve(line, line, line));
            }
            if (linTesting) {
                long exposureNs = Math.round(LIN_TIMES[linIndex] * 1e9);
                b.set(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_OFF);
                b.set(CaptureRequest.SENSOR_EXPOSURE_TIME, exposureNs);
                b.set(CaptureRequest.SENSOR_SENSITIVITY, isoMin);
                b.set(CaptureRequest.SENSOR_FRAME_DURATION,
                        Math.max(Math.max(exposureNs, minFrameDurationNs), 33_333_333L));
                lastExposureNs = exposureNs;
            } else if (calibrating) {
                b.set(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_ON);
                b.set(CaptureRequest.CONTROL_AE_ANTIBANDING_MODE, CameraMetadata.CONTROL_AE_ANTIBANDING_MODE_AUTO);
            } else {
                double minH = tMin * isoMin / 100.0;
                double maxH = tMax * isoMax / 100.0;
                requestedH = ExposureMath.clamp(requestedH, minH, maxH);
                // Raising the phone's ISO costs accuracy (its gain does not match the ISO it reports), so past
                // the longest base-ISO exposure, accept up to two stops less signal before touching the gain.
                double cap = timeCap();
                double baseH = cap * isoMin / 100.0;
                double h = requestedH <= baseH ? requestedH : Math.max(baseH, requestedH / 4);
                ExposureMath.Setting s = ExposureMath.choose(h, isoMin, isoMax, tMin, cap,
                        flickerHalfPeriod);
                long exposureNs = Math.round(s.seconds * 1e9);
                b.set(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_OFF);
                b.set(CaptureRequest.SENSOR_EXPOSURE_TIME, exposureNs);
                b.set(CaptureRequest.SENSOR_SENSITIVITY, s.iso);
                b.set(CaptureRequest.SENSOR_FRAME_DURATION,
                        Math.max(Math.max(exposureNs, minFrameDurationNs), 33_333_333L));
                // Long frames already queued would freeze the preview for a second or more after the scene
                // brightens; drop them so the shorter exposure takes effect at once.
                if (lastExposureNs > 60_000_000L && exposureNs < lastExposureNs / 2) {
                    try {
                        session.abortCaptures();
                    } catch (CameraAccessException | RuntimeException ignored) {
                    }
                }
                lastExposureNs = exposureNs;
            }
            session.setRepeatingRequest(b.build(), captureCallback, handler);
        } catch (CameraAccessException | RuntimeException e) {
            Log.w(TAG, "request failed", e);
        }
    }

    private final CameraCaptureSession.CaptureCallback captureCallback = new CameraCaptureSession.CaptureCallback() {
        @Override
        public void onCaptureCompleted(CameraCaptureSession s, CaptureRequest request, TotalCaptureResult result) {
            Long ts = result.get(CaptureResult.SENSOR_TIMESTAMP);
            Long exposure = result.get(CaptureResult.SENSOR_EXPOSURE_TIME);
            Integer iso = result.get(CaptureResult.SENSOR_SENSITIVITY);
            if (ts == null || exposure == null || iso == null || exposure <= 0 || iso <= 0) return;
            FrameMeta meta = new FrameMeta();
            meta.reportedSeconds = exposure / 1e9;
            meta.seconds = linTesting ? meta.reportedSeconds : meta.reportedSeconds * efficiency(meta.reportedSeconds);
            meta.iso = iso;
            Integer boost = result.get(CaptureResult.CONTROL_POST_RAW_SENSITIVITY_BOOST);
            if (boost != null && boost > 0) meta.boost = boost;
            meta.aeState = result.get(CaptureResult.CONTROL_AE_STATE);
            // The phone's own white balance judges the light far better than the average colour of the frame
            // (a black wall or a wooden one sways that by a thousand kelvin); read the light it corrected for.
            ColourTemperature ct = colourTemp;
            android.hardware.camera2.params.RggbChannelVector gains = result.get(CaptureResult.COLOR_CORRECTION_GAINS);
            if (whiteBalance == WB_AUTO && ct != null && gains != null && gains.getRed() > 0 && gains.getBlue() > 0
                    && gains.getGreenEven() + gains.getGreenOdd() > 0) {
                meta.awbKelvin = ct.kelvin(1.0 / gains.getRed(), 2.0 / (gains.getGreenEven() + gains.getGreenOdd()),
                        1.0 / gains.getBlue());
            }
            if (MODE_RAW.equals(mode)) {
                meta.shading = result.get(CaptureResult.STATISTICS_LENS_SHADING_CORRECTION_MAP);
                if (meta.shading != null) latestShading = meta.shading;
            }
            if (MODE_RAW.equals(mode)) {
                float[] black = result.get(CaptureResult.SENSOR_DYNAMIC_BLACK_LEVEL);
                if (black != null && black.length == 4) {
                    meta.blackCells = toDouble(black);
                    meta.black = greenBlack(meta.blackCells);
                }
                Integer white = result.get(CaptureResult.SENSOR_DYNAMIC_WHITE_LEVEL);
                if (white != null && white > 0) meta.white = white;
            }
            FrameStat stat = pendingStat.remove(ts);
            if (stat != null) {
                process(meta, stat);
            } else {
                put(pendingMeta, ts, meta);
            }
        }
    };

    private void onImageAvailable(ImageReader r) {
        Image image;
        try {
            image = r.acquireLatestImage();
        } catch (RuntimeException e) {
            return;
        }
        if (image == null) return;
        try {
            long ts = image.getTimestamp();
            if (histogramEnabled && !calibrating) latestHistogram = histogram(image);
            FrameStat stat = measure(image);
            if (stat == null) return;
            FrameMeta meta = pendingMeta.remove(ts);
            if (meta != null) {
                process(meta, stat);
            } else {
                put(pendingStat, ts, stat);
            }
        } finally {
            image.close();
        }
    }

    private FrameStat measure(Image image) {
        int w = image.getWidth();
        int h = image.getHeight();
        boolean landscape = w >= h;
        int pattern = calibrating ? METER_SPOT : meteringMode;
        if (pattern == METER_MULTI) {
            RectF[] pts = points;
            if (pts.length == 0) {
                // Nothing placed yet: still deliver a frame so the engine knows the stream is alive.
                FrameStat empty = stat(image, mapRegion(displayRegion, sensorOrientation, w, h), 1, 1, false);
                if (empty == null) return null;
                empty.pointMeans = new double[0];
                empty.pointSaturated = new double[0];
                return empty;
            }
            FrameStat stat = new FrameStat();
            stat.pointMeans = new double[pts.length];
            stat.pointSaturated = new double[pts.length];
            stat.pointCx = new double[pts.length];
            stat.pointCy = new double[pts.length];
            double rSum = 0, gSum = 0, bSum = 0;
            int nColour = 0;
            for (int i = 0; i < pts.length; i++) {
                FrameStat one = stat(image, mapRegion(pts[i], sensorOrientation, w, h), 1, 1, false);
                if (one == null) return null;
                stat.pointMeans[i] = one.mean;
                stat.pointCx[i] = (one.area[0] + one.area[2]) / 2;
                stat.pointCy[i] = (one.area[1] + one.area[3]) / 2;
                stat.pointSaturated[i] = one.saturatedFraction;
                if (!Double.isNaN(one.rMean)) {
                    rSum += one.rMean;
                    gSum += one.gMean;
                    bSum += one.bMean;
                    nColour++;
                }
            }
            if (nColour > 0) {
                stat.rMean = rSum / nColour;
                stat.gMean = gSum / nColour;
                stat.bMean = bSum / nColour;
            }
            return stat;
        }
        RectF region = calibrating ? CALIBRATION_REGION
                : (pattern == METER_SPOT ? displayRegion : frameRegion);
        Rect rect = mapRegion(region, sensorOrientation, w, h);
        if (pattern == METER_SPOT) return stat(image, rect, 1, 1, false);
        if (pattern == METER_AUTO_ZONE) return stat(image, rect, AUTO_GRID, AUTO_GRID, false);
        return stat(image, rect, landscape ? ZONES_LONG : ZONES_SHORT, landscape ? ZONES_SHORT : ZONES_LONG,
                pattern == METER_HIGHLIGHT);
    }

    /** Histogram of the frame region in stops relative to the reference (mid-grey). */
    private int[] histogram(Image image) {
        // Zero on the histogram is the metered value, which whole-frame patterns may hold below the reference.
        double ref = histogramRef > 0 ? histogramRef : reference;
        if (!(ref > 0)) return null;
        int w = image.getWidth();
        int h = image.getHeight();
        Rect rect = mapRegion(frameRegion, sensorOrientation, w, h);
        Image.Plane plane = image.getPlanes()[0];
        ByteBuffer buf = plane.getBuffer();
        int rowStride = plane.getRowStride();
        int pixelStride = plane.getPixelStride();
        int limit = buf.limit();
        int[] bins = new int[HISTOGRAM_BINS];
        boolean raw = MODE_RAW.equals(mode);
        if (raw) buf.order(ByteOrder.LITTLE_ENDIAN);
        double black = raw ? greenBlack(staticBlack) : 0;
        double scale = raw ? Math.max(1, staticWhite - black) : 255.0;
        int[][] offsets = raw ? greenOffsets() : new int[][]{{0, 0}};
        double[] gains = raw ? shadingGrid(rect, w, h) : null;
        double area = (double) rect.width() * rect.height();
        int step = (int) Math.max(2, Math.round(Math.sqrt(area / 12000.0)));
        if (raw) step += step & 1;
        for (int y = rect.top & ~1; y < rect.bottom - 1; y += step) {
            for (int x = rect.left & ~1; x < rect.right - 1; x += step) {
                int[] o = offsets[0];
                int index = (y + o[1]) * rowStride + (x + o[0]) * pixelStride;
                if (index < 0 || index + 1 >= limit) continue;
                int v = raw ? buf.getShort(index) & 0xFFFF : buf.get(index) & 0xFF;
                double sig = (v - black) / scale * (gains != null ? gains[gridCell(rect, x, y)] : 1.0);
                double stops = sig > 0 ? ExposureMath.log2(sig / ref) : HISTOGRAM_MIN;
                int bin = (int) Math.floor((stops - HISTOGRAM_MIN) / HISTOGRAM_STEP);
                bins[Math.max(0, Math.min(HISTOGRAM_BINS - 1, bin))]++;
            }
        }
        return bins;
    }

    private FrameStat stat(Image image, Rect rect, int cols, int rows, boolean histogram) {
        FrameStat stat = MODE_RAW.equals(mode) ? rawStat(image, rect, cols, rows, histogram)
                : yuvStat(image, rect, cols, rows, histogram);
        if (stat != null) {
            double w = image.getWidth();
            double h = image.getHeight();
            stat.area = new double[]{rect.left / w, rect.top / h, rect.right / w, rect.bottom / h};
        }
        return stat;
    }

    /**
     * Vignetting gain of the green channel at a normalized sensor position, from the lens shading map that the
     * phone's own processing would apply. RAW is not shading-corrected, so without this the frame edges read dark.
     */
    static double greenShadingGain(LensShadingMap map, double x, double y) {
        if (map == null) return 1.0;
        int cols = map.getColumnCount();
        int rows = map.getRowCount();
        if (cols < 2 || rows < 2) return 1.0;
        double fx = ExposureMath.clamp(x, 0, 1) * (cols - 1);
        double fy = ExposureMath.clamp(y, 0, 1) * (rows - 1);
        int x0 = (int) Math.floor(fx);
        int y0 = (int) Math.floor(fy);
        int x1 = Math.min(x0 + 1, cols - 1);
        int y1 = Math.min(y0 + 1, rows - 1);
        double tx = fx - x0;
        double ty = fy - y0;
        double g00 = green(map, x0, y0);
        double g10 = green(map, x1, y0);
        double g01 = green(map, x0, y1);
        double g11 = green(map, x1, y1);
        double gain = (g00 * (1 - tx) + g10 * tx) * (1 - ty) + (g01 * (1 - tx) + g11 * tx) * ty;
        return gain > 0 && !Double.isInfinite(gain) ? gain : 1.0;
    }

    private static double green(LensShadingMap map, int col, int row) {
        return (map.getGainFactor(android.hardware.camera2.params.RggbChannelVector.GREEN_EVEN, col, row)
                + map.getGainFactor(android.hardware.camera2.params.RggbChannelVector.GREEN_ODD, col, row)) / 2.0;
    }

    /** Shading gain for zone (col, row) of a grid laid over [area]. */
    private static double zoneGain(LensShadingMap map, double[] area, int col, int row, int cols, int rows) {
        if (map == null || area == null) return 1.0;
        double x = area[0] + (col + 0.5) / cols * (area[2] - area[0]);
        double y = area[1] + (row + 0.5) / rows * (area[3] - area[1]);
        return greenShadingGain(map, x, y);
    }

    private static <V> void put(LinkedHashMap<Long, V> m, long key, V value) {
        m.put(key, value);
        while (m.size() > 16) {
            Iterator<Map.Entry<Long, V>> it = m.entrySet().iterator();
            it.next();
            it.remove();
        }
    }

    // ---------------------------------------------------------------------------------------------------------
    // Measurement

    private static final int GAIN_COLS = 16;
    private static final int GAIN_ROWS = 12;

    /** Vignetting gains on a GAIN_COLS x GAIN_ROWS grid over [rect], or null when not correcting. */
    private double[] shadingGrid(Rect rect, int width, int height) {
        LensShadingMap map = MODE_RAW.equals(mode) && shadingMode ? latestShading : null;
        if (map == null || rect.width() <= 0 || rect.height() <= 0) return null;
        double[] g = new double[GAIN_COLS * GAIN_ROWS];
        for (int r = 0; r < GAIN_ROWS; r++) {
            for (int c = 0; c < GAIN_COLS; c++) {
                double x = (rect.left + (c + 0.5) / GAIN_COLS * rect.width()) / width;
                double y = (rect.top + (r + 0.5) / GAIN_ROWS * rect.height()) / height;
                g[r * GAIN_COLS + c] = greenShadingGain(map, x, y);
            }
        }
        return g;
    }

    private static int gridCell(Rect rect, int x, int y) {
        int c = Math.min(GAIN_COLS - 1, Math.max(0, (x - rect.left) * GAIN_COLS / Math.max(1, rect.width())));
        int r = Math.min(GAIN_ROWS - 1, Math.max(0, (y - rect.top) * GAIN_ROWS / Math.max(1, rect.height())));
        return r * GAIN_COLS + c;
    }

    /** Mean green photosite value inside [rect], and the fraction of samples near the white level. */
    private FrameStat rawStat(Image image, Rect rect, int cols, int rows, boolean histogram) {
        Image.Plane plane = image.getPlanes()[0];
        ByteBuffer buf = plane.getBuffer().order(ByteOrder.LITTLE_ENDIAN);
        int rowStride = plane.getRowStride();
        int pixelStride = plane.getPixelStride();
        int[][] offsets = greenOffsets();
        int step = samplingStep(rect, 2);
        double saturation = staticWhite * 0.97;
        // Highlight priority reads the brightest 1% of the frame, which is often near an edge: correct those
        // samples for vignetting like the zones are, or a bright edge reads darker than it is.
        double[] gains = histogram ? shadingGrid(rect, image.getWidth(), image.getHeight()) : null;
        double maxGain = 1;
        if (gains != null) for (double g : gains) maxGain = Math.max(maxGain, g);
        double hBlack = greenBlack(staticBlack);
        ZoneGrid grid = new ZoneGrid(rect, cols, rows, staticWhite, histogram);
        if (histogram) grid.setHistogramMax(staticWhite * maxGain);
        int saturated = 0;
        int limit = buf.limit();
        int[][] rb = redBlueOffsets();
        long sumR = 0, sumB = 0, sumG = 0;
        int nR = 0, nB = 0, nG = 0;
        for (int y = rect.top & ~1; y < rect.bottom - 1; y += step) {
            for (int x = rect.left & ~1; x < rect.right - 1; x += step) {
                int zone = grid.zoneOf(x, y);
                double gain = gains != null ? gains[gridCell(rect, x, y)] : 1.0;
                for (int[] o : offsets) {
                    int index = (y + o[1]) * rowStride + (x + o[0]) * pixelStride;
                    if (index < 0 || index + 1 >= limit) continue;
                    int v = buf.getShort(index) & 0xFFFF;
                    grid.add(zone, v, hBlack + (v - hBlack) * gain);
                    sumG += v;
                    nG++;
                    if (v >= saturation) saturated++;
                }
                if (rb != null) {
                    int ri = (y + rb[0][1]) * rowStride + (x + rb[0][0]) * pixelStride;
                    int bi = (y + rb[1][1]) * rowStride + (x + rb[1][0]) * pixelStride;
                    if (ri >= 0 && ri + 1 < limit) {
                        sumR += buf.getShort(ri) & 0xFFFF;
                        nR++;
                    }
                    if (bi >= 0 && bi + 1 < limit) {
                        sumB += buf.getShort(bi) & 0xFFFF;
                        nB++;
                    }
                }
            }
        }
        FrameStat stat = grid.toStat(saturated);
        if (stat != null && nR > 0 && nB > 0 && nG > 0) {
            stat.rMean = (double) sumR / nR;
            stat.gMean = (double) sumG / nG;
            stat.bMean = (double) sumB / nB;
        }
        return stat;
    }

    /** Accumulates samples into one zone, or into a matrix of zones laid over [rect]. */
    private static final class ZoneGrid {
        final Rect rect;
        final int cols;
        final int rows;
        final long[] sums;
        final int[] counts;
        final long[] histogram;
        double histogramMax;
        final long[] rawHistogram;
        final double rawHistogramMax;

        ZoneGrid(Rect rect, int cols, int rows, double maxValue, boolean withHistogram) {
            this.rect = rect;
            this.cols = cols;
            this.rows = rows;
            sums = new long[cols * rows];
            counts = new int[cols * rows];
            histogramMax = maxValue + 1;
            rawHistogramMax = maxValue + 1;
            histogram = withHistogram ? new long[1024] : null;
            rawHistogram = withHistogram ? new long[1024] : null;
        }

        void setHistogramMax(double maxValue) {
            histogramMax = maxValue + 1;
        }

        int zoneOf(int x, int y) {
            if (cols == 1 && rows == 1) return 0;
            int zx = Math.min(cols - 1, Math.max(0, (x - rect.left) * cols / Math.max(1, rect.width())));
            int zy = Math.min(rows - 1, Math.max(0, (y - rect.top) * rows / Math.max(1, rect.height())));
            return zy * cols + zx;
        }

        void add(int zone, int v) {
            add(zone, v, v);
        }

        /** Adds sample [v] to its zone; [corrected] (v with vignetting taken out) goes to the histogram. */
        void add(int zone, int v, double corrected) {
            sums[zone] += v;
            counts[zone]++;
            if (histogram != null) {
                int bin = (int) (corrected * histogram.length / histogramMax);
                histogram[Math.max(0, Math.min(histogram.length - 1, bin))]++;
                int rawBin = (int) (v * rawHistogram.length / rawHistogramMax);
                rawHistogram[Math.max(0, Math.min(rawHistogram.length - 1, rawBin))]++;
            }
        }

        FrameStat toStat(int saturated) {
            long sum = 0;
            int count = 0;
            for (int i = 0; i < sums.length; i++) {
                sum += sums[i];
                count += counts[i];
            }
            if (count == 0) return null;
            FrameStat stat = new FrameStat();
            stat.mean = (double) sum / count;
            stat.saturatedFraction = (double) saturated / count;
            if (sums.length > 1) {
                stat.zoneMeans = new double[sums.length];
                for (int i = 0; i < sums.length; i++) {
                    stat.zoneMeans[i] = counts[i] > 0 ? (double) sums[i] / counts[i] : Double.NaN;
                }
                stat.zoneCols = cols;
                stat.zoneRows = rows;
                stat.histogram = histogram;
                stat.histogramMax = histogramMax;
                stat.rawHistogram = rawHistogram;
                stat.rawHistogramMax = rawHistogramMax;
            }
            return stat;
        }
    }

    private FrameStat yuvStat(Image image, Rect rect, int cols, int rows, boolean histogram) {
        Image.Plane plane = image.getPlanes()[0];
        ByteBuffer buf = plane.getBuffer();
        int rowStride = plane.getRowStride();
        int pixelStride = plane.getPixelStride();
        int step = samplingStep(rect, 1);
        ZoneGrid grid = new ZoneGrid(rect, cols, rows, 255, histogram);
        int saturated = 0;
        int limit = buf.limit();
        for (int y = rect.top; y < rect.bottom; y += step) {
            for (int x = rect.left; x < rect.right; x += step) {
                int index = y * rowStride + x * pixelStride;
                if (index < 0 || index >= limit) continue;
                int v = buf.get(index) & 0xFF;
                grid.add(grid.zoneOf(x, y), v);
                if (v >= 250) saturated++;
            }
        }
        return grid.toStat(saturated);
    }

    private static int samplingStep(Rect rect, int multiple) {
        double area = (double) rect.width() * rect.height();
        int step = (int) Math.max(1, Math.round(Math.sqrt(area / 40000.0)));
        if (multiple == 2) {
            step = Math.max(2, step + (step & 1));
        }
        return step;
    }

    /**
     * Luminance from camera RGB. The colour transform maps CIE XYZ to camera RGB; its inverse gives Y from camera
     * RGB. Scaled so that a neutral grey under daylight (D65) has Y equal to its green value, which keeps the
     * daylight calibration valid while warm or cool light is now read as luminance rather than green alone.
     */
    private static double[] luminanceWeights(android.hardware.camera2.params.ColorSpaceTransform colour,
                                             android.hardware.camera2.params.ColorSpaceTransform calibration) {
        if (colour == null) return null;
        double[][] m = toMatrix(colour);
        if (calibration != null) m = multiply(toMatrix(calibration), m);
        double[][] inv = invert(m);
        if (inv == null) return null;
        double[] d65 = {0.9505, 1.0, 1.0890};
        double gD65 = m[1][0] * d65[0] + m[1][1] * d65[1] + m[1][2] * d65[2];
        if (!(gD65 > 0)) return null;
        return new double[]{inv[1][0] * gD65, inv[1][1] * gD65, inv[1][2] * gD65};
    }

    private static ColourTemperature colourTemperature(CameraCharacteristics chars) {
        android.hardware.camera2.params.ColorSpaceTransform c1 = chars.get(CameraCharacteristics.SENSOR_COLOR_TRANSFORM1);
        if (c1 == null) return null;
        double[][] m1 = toMatrix(c1);
        android.hardware.camera2.params.ColorSpaceTransform k1 = chars.get(CameraCharacteristics.SENSOR_CALIBRATION_TRANSFORM1);
        if (k1 != null) m1 = multiply(toMatrix(k1), m1);
        Integer i1 = chars.get(CameraCharacteristics.SENSOR_REFERENCE_ILLUMINANT1);
        double t1 = i1 != null ? ColourTemperature.illuminantKelvin(i1) : Double.NaN;
        if (Double.isNaN(t1)) t1 = 6504;
        double[][] m2 = null;
        double t2 = Double.NaN;
        android.hardware.camera2.params.ColorSpaceTransform c2 = chars.get(CameraCharacteristics.SENSOR_COLOR_TRANSFORM2);
        Byte i2 = chars.get(CameraCharacteristics.SENSOR_REFERENCE_ILLUMINANT2);
        if (c2 != null && i2 != null) {
            m2 = toMatrix(c2);
            android.hardware.camera2.params.ColorSpaceTransform k2 = chars.get(CameraCharacteristics.SENSOR_CALIBRATION_TRANSFORM2);
            if (k2 != null) m2 = multiply(toMatrix(k2), m2);
            t2 = ColourTemperature.illuminantKelvin(i2);
            if (Double.isNaN(t2)) m2 = null;
        }
        return new ColourTemperature(m1, t1, m2, t2);
    }

    private static double[][] toMatrix(android.hardware.camera2.params.ColorSpaceTransform t) {
        double[][] m = new double[3][3];
        for (int r = 0; r < 3; r++) {
            for (int c = 0; c < 3; c++) m[r][c] = t.getElement(c, r).doubleValue();
        }
        return m;
    }

    private static double[][] multiply(double[][] a, double[][] b) {
        double[][] o = new double[3][3];
        for (int r = 0; r < 3; r++) {
            for (int c = 0; c < 3; c++) {
                for (int k = 0; k < 3; k++) o[r][c] += a[r][k] * b[k][c];
            }
        }
        return o;
    }

    private static double[][] invert(double[][] m) {
        double det = m[0][0] * (m[1][1] * m[2][2] - m[1][2] * m[2][1])
                - m[0][1] * (m[1][0] * m[2][2] - m[1][2] * m[2][0])
                + m[0][2] * (m[1][0] * m[2][1] - m[1][1] * m[2][0]);
        if (Math.abs(det) < 1e-12) return null;
        double[][] o = new double[3][3];
        o[0][0] = (m[1][1] * m[2][2] - m[1][2] * m[2][1]) / det;
        o[0][1] = (m[0][2] * m[2][1] - m[0][1] * m[2][2]) / det;
        o[0][2] = (m[0][1] * m[1][2] - m[0][2] * m[1][1]) / det;
        o[1][0] = (m[1][2] * m[2][0] - m[1][0] * m[2][2]) / det;
        o[1][1] = (m[0][0] * m[2][2] - m[0][2] * m[2][0]) / det;
        o[1][2] = (m[0][2] * m[1][0] - m[0][0] * m[1][2]) / det;
        o[2][0] = (m[1][0] * m[2][1] - m[1][1] * m[2][0]) / det;
        o[2][1] = (m[0][1] * m[2][0] - m[0][0] * m[2][1]) / det;
        o[2][2] = (m[0][0] * m[1][1] - m[0][1] * m[1][0]) / det;
        return o;
    }

    /** Offsets of the red [0] and blue [1] photosites inside a 2x2 cell; null for non-Bayer sensors. */
    private int[][] redBlueOffsets() {
        switch (cfa) {
            case CameraMetadata.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT_RGGB:
                return new int[][]{{0, 0}, {1, 1}};
            case CameraMetadata.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT_BGGR:
                return new int[][]{{1, 1}, {0, 0}};
            case CameraMetadata.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT_GRBG:
                return new int[][]{{1, 0}, {0, 1}};
            case CameraMetadata.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT_GBRG:
                return new int[][]{{0, 1}, {1, 0}};
            default:
                return null;
        }
    }

    void setLuminanceMode(boolean on) {
        lumaMode = on;
    }

    /** Green photosite offsets inside a 2x2 cell, from the colour filter arrangement. */
    private int[][] greenOffsets() {
        switch (cfa) {
            case CameraMetadata.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT_RGGB:
            case CameraMetadata.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT_BGGR:
                return new int[][]{{1, 0}, {0, 1}};
            case CameraMetadata.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT_GRBG:
            case CameraMetadata.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT_GBRG:
                return new int[][]{{0, 0}, {1, 1}};
            default:
                return new int[][]{{0, 0}, {1, 0}, {0, 1}, {1, 1}};
        }
    }

    /** Average black level of the green channel; [black] is in row-major order of the 2x2 cell. */
    private double greenBlack(double[] black) {
        int[][] offsets = greenOffsets();
        double sum = 0;
        for (int[] o : offsets) sum += black[o[1] * 2 + o[0]];
        return sum / offsets.length;
    }

    private static double[] toDouble(float[] v) {
        double[] d = new double[v.length];
        for (int i = 0; i < v.length; i++) d[i] = v[i];
        return d;
    }

    private double lastColourStops;
    private double lastRedGreen = Double.NaN;
    private double lastBlueGreen = Double.NaN;
    private double lastKelvin = Double.NaN;
    private ColourTemperature colourTemp;

    /** Luminance / green for the measured area, or 0 to leave green alone. */
    private double colourFactor(FrameStat stat, double[] blackCells) {
        lastRedGreen = Double.NaN;
        lastBlueGreen = Double.NaN;
        lastKelvin = Double.NaN;
        double[] w = lumaWeights;
        int[][] rb = redBlueOffsets();
        if (rb == null || Double.isNaN(stat.rMean) || blackCells == null || blackCells.length != 4) {
            return 0;
        }
        double r = stat.rMean - blackCells[rb[0][1] * 2 + rb[0][0]];
        double b = stat.bMean - blackCells[rb[1][1] * 2 + rb[1][0]];
        double g = stat.gMean - greenBlack(blackCells);
        if (!(g > 2)) return 0;
        lastRedGreen = r / g;
        lastBlueGreen = b / g;
        ColourTemperature ct = colourTemp;
        if (ct != null) lastKelvin = ct.kelvin(r, g, b);
        double[] cal = colourCal;
        if (cal != null && lastRedGreen > 0) {
            // Measured against a reference meter in two lights: interpolate in log red/green.
            // Only between the two measured lights: past either end, keep that end's correction rather than
            // extrapolating a straight line into colours nobody measured.
            double f = ExposureMath.clamp(Math.log(lastRedGreen / cal[0]) / Math.log(cal[1] / cal[0]), 0, 1);
            return Math.pow(2, ExposureMath.clamp(cal[2] * f, -1.5, 1.5));
        }
        if (!lumaMode || w == null) return 0;
        double y = w[0] * r + w[1] * g + w[2] * b;
        double k = y / g;
        return k > 0.25 && k < 4 ? k : 0;
    }

    private void process(FrameMeta meta, FrameStat stat) {
        joinedFrames++;
        double black;
        double scale;
        double sensorScale; // white minus black: the sensor's range, before any colour factor
        double effectiveIso;
        if (MODE_RAW.equals(mode)) {
            black = !Double.isNaN(meta.black) ? meta.black : greenBlack(staticBlack);
            double white = !Double.isNaN(meta.white) ? meta.white : staticWhite;
            scale = Math.max(1.0, white - black);
            sensorScale = scale;
            effectiveIso = meta.iso; // RAW is captured before any post-RAW boost
            double k = colourFactor(stat, meta.blackCells != null ? meta.blackCells : staticBlack);
            if (k > 0) {
                // Folding the factor into the scale makes every signal below luminance instead of green.
                scale /= k;
                lastColourStops = ExposureMath.log2(k);
            } else {
                lastColourStops = 0;
            }
        } else {
            black = 0;
            scale = 255.0;
            sensorScale = scale;
            effectiveIso = meta.iso * meta.boost / 100.0;
            lastColourStops = 0;
        }
        LensShadingMap shading = MODE_RAW.equals(mode) && shadingMode ? meta.shading : null;
        lastShadingCentre = MODE_RAW.equals(mode) && meta.shading != null
                ? zoneGain(meta.shading, stat.area, 0, 0, 1, 1) : Double.NaN;
        if (linTesting) {
            collectLinearity(meta, (stat.mean - black) / scale * zoneGain(shading, stat.area, 0, 0, 1, 1), stat);
            return;
        }
        if (!calibrating && (meteringMode == METER_MULTI || meteringMode == METER_AUTO_ZONE)) {
            processPoints(meta, stat, black, scale, effectiveIso);
            return;
        }
        double signal = (stat.mean - black) / scale * zoneGain(shading, stat.area, 0, 0, 1, 1);
        boolean highlightClipped = false;
        double zoneMax = Double.NaN;
        if (stat.zoneMeans != null && !calibrating) {
            double[] zones = new double[stat.zoneMeans.length];
            for (int i = 0; i < zones.length; i++) {
                zones[i] = (stat.zoneMeans[i] - black) / scale * zoneGain(shading, stat.area,
                        i % stat.zoneCols, i / stat.zoneCols, stat.zoneCols, stat.zoneRows);
            }
            if (meteringMode == METER_AVERAGE || meteringMode == METER_CENTER || meteringMode == METER_MATRIX) {
                zoneMax = 0;
                for (double z : zones) if (!Double.isNaN(z)) zoneMax = Math.max(zoneMax, z);
                if (zoneDiagnostics) diagZones = displayGrid(zones, stat);
            }
            double m = Double.NaN;
            switch (meteringMode) {
                case METER_AVERAGE:
                    m = ExposureMath.averageSignal(zones);
                    break;
                case METER_CENTER:
                    m = ExposureMath.centerWeightedSignal(zones, stat.zoneCols, stat.zoneRows);
                    break;
                case METER_MATRIX:
                    m = ExposureMath.matrixSignal(
                            ExposureMath.regroup(zones, stat.zoneCols, stat.zoneRows, 5, 5));
                    break;
                case METER_HIGHLIGHT:
                    if (stat.histogram != null) {
                        double top = (ExposureMath.percentile(stat.histogram, HIGHLIGHT_PERCENTILE, stat.histogramMax)
                                - black) / scale;
                        // Clipping is judged on the sensor values, before the vignetting gain.
                        long[] rawHist = stat.rawHistogram != null ? stat.rawHistogram : stat.histogram;
                        double rawMax = stat.rawHistogram != null ? stat.rawHistogramMax : stat.histogramMax;
                        double rawTop = (ExposureMath.percentile(rawHist, HIGHLIGHT_PERCENTILE, rawMax) - black)
                                / sensorScale;
                        highlightClipped = rawTop > 0.9;
                        // The highlight should land HIGHLIGHT_PLACEMENT_STOPS above mid-grey.
                        m = top / Math.pow(2, highlightPlacement);
                    }
                    break;
                default:
                    break;
            }
            if (!Double.isNaN(m)) signal = m;
        }

        if (calibrating) {
            collectCalibration(meta, signal, effectiveIso, stat);
            return;
        }

        double ref = reference;
        if (!(ref > 0)) return;
        double h = meta.seconds * effectiveIso / 100.0;
        double minH = tMin * isoMin / 100.0;
        double maxH = tMax * isoMax / 100.0;
        // A spot must not clip at all; a whole-frame reading tolerates clipped lamps or windows in the frame.
        boolean saturated;
        if (meteringMode == METER_SPOT) {
            saturated = stat.saturatedFraction > 0.02 || signal > 0.9;
        } else if (meteringMode == METER_HIGHLIGHT) {
            saturated = highlightClipped;
        } else {
            // Whole-frame patterns hold bright zones to a few stops above the rest, so a clipped window or lamp
            // does not spoil the reading; only back off when the reading itself nears clipping. Treating clipped
            // windows as overexposure made the exposure swing up and down in high-contrast scenes.
            saturated = signal > 0.6 || stat.saturatedFraction > 0.9;
        }

        Reading reading = new Reading();
        if (diagZones != null && reference > 0) {
            reading.zoneEv = new double[diagZones.length];
            for (int i = 0; i < diagZones.length; i++) {
                reading.zoneEv[i] = diagZones[i] > 0 ? ExposureMath.sceneEv100(aperture, meta.seconds, effectiveIso,
                        diagZones[i], reference) : Double.NaN;
            }
            if (diagFine != null) {
                reading.fineEv = new double[diagFine.length];
                for (int i = 0; i < diagFine.length; i++) {
                    reading.fineEv[i] = diagFine[i] > 0 ? ExposureMath.sceneEv100(aperture, meta.seconds,
                            effectiveIso, diagFine[i], reference) : Double.NaN;
                }
                reading.fineX = diagFineX;
                reading.fineY = diagFineY;
            }
        }
        diagZones = null;
        diagFine = null;
        reading.signal = signal;
        reading.reference = ref;
        reading.phoneSeconds = meta.reportedSeconds;
        reading.phoneIso = meta.iso;
        reading.label = engineLabel();
        reading.shadingCorrected = shading != null;
        reading.shadingGain = lastShadingCentre;
        reading.histogram = latestHistogram;
        reading.gainRaised = meta.iso > isoMin * 1.15;
        reading.precise = precise;
        reading.timeCapped = !precise && tMax > LIVE_MAX_SECONDS * 1.5 && meta.seconds >= LIVE_MAX_SECONDS * 0.85;
        reading.colourStops = lastColourStops;
        reading.redGreen = lastRedGreen;
        reading.blueGreen = lastBlueGreen;
        reading.kelvin = Double.isNaN(meta.awbKelvin) ? lastKelvin : meta.awbKelvin;
        reading.sceneKelvin = lastKelvin;
        reading.lumaSource = lumaSource;

        if (saturated) {
            reading.saturated = true;
            reading.ev100 = ema;
            steer(Math.max(minH, h / (signal > 0.97 || stat.saturatedFraction > 0.9 ? 64 : 8)));
            publish(reading, true);
            return;
        }

        double s = Math.max(signal, 1e-5);
        double ev = ExposureMath.sceneEv100(aperture, meta.seconds, effectiveIso, s, ref);
        boolean atMax = h >= maxH * 0.9;
        boolean trusted = s >= ref / 16 && s <= 0.8;
        boolean belowRange = atMax && s < ref / 16;

        double desired = h * ref / s;
        if (zoneMax > 0) {
            // Whole-frame patterns: keep the brightest zone well below clipping (up to three stops of signal
            // given up for it). A clipped window reads darker than it is, the reading then shifts, the exposure
            // follows, and the preview pumped between bright and dark.
            desired = Math.max(Math.min(desired, h * 0.5 / zoneMax), desired / 8);
            // The reading does not depend on the phone exposure as long as nothing clips and the signal is
            // trusted, so accept anything from 0.8 stop under to 0.3 over the target. Re-aiming on every small
            // change (a window drifting in and out of a zone as the hand moves) made the preview flicker.
            steer(ExposureMath.clamp(desired, minH, maxH), 0.8, 0.3);
        } else {
            steer(ExposureMath.clamp(desired, minH, maxH));
        }

        if (trusted || belowRange) {
            if (Double.isNaN(ema) || Math.abs(ev - ema) > 0.7) {
                ema = ev;
                emaCount = 1;
            } else {
                ema += 0.25 * (ev - ema);
                emaCount++;
            }
        }
        reading.ev100 = ema;
        reading.belowRange = belowRange;
        // Whole-frame patterns may sit up to three stops under the reference on purpose (to keep highlights
        // linear), so only ask that the signal be trusted there.
        boolean nearTarget = zoneMax > 0 || Math.abs(ExposureMath.log2(s / ref)) < 1.5;
        reading.stable = emaCount >= 4 && trusted && nearTarget;
        // In green units with vignetting taken out, like the histogram's samples (the colour factor is not).
        histogramRef = s / Math.pow(2, lastColourStops);
        reading.previewUnderStops = ExposureMath.clamp(ExposureMath.log2(ref / s), 0, 4);
        publish(reading, false);
    }

    // Multi-spot / auto-zone state (camera thread only).
    private double[] pointEma;
    private int pointEmaCount;

    private void processPoints(FrameMeta meta, FrameStat stat, double black, double scale, double effectiveIso) {
        LensShadingMap shading = MODE_RAW.equals(mode) && shadingMode ? meta.shading : null;
        double ref = reference;
        if (!(ref > 0)) return;
        double[] signals;
        float[] px = null;
        float[] py = null;
        boolean clipped = false;
        if (meteringMode == METER_MULTI) {
            if (stat.pointMeans == null) return;
            signals = new double[stat.pointMeans.length];
            for (int i = 0; i < signals.length; i++) {
                signals[i] = (stat.pointMeans[i] - black) / scale
                        * (shading != null ? greenShadingGain(shading, stat.pointCx[i], stat.pointCy[i]) : 1.0);
                if (stat.pointSaturated[i] > 0.02) clipped = true;
            }
        } else {
            if (stat.zoneMeans == null) return;
            double[] zones = new double[stat.zoneMeans.length];
            for (int i = 0; i < zones.length; i++) {
                zones[i] = (stat.zoneMeans[i] - black) / scale * zoneGain(shading, stat.area,
                        i % stat.zoneCols, i / stat.zoneCols, stat.zoneCols, stat.zoneRows);
            }
            int[] picks = ExposureMath.autoZonePicks(zones);
            if (picks == null) return;
            signals = new double[picks.length];
            px = new float[picks.length];
            py = new float[picks.length];
            for (int i = 0; i < picks.length; i++) {
                signals[i] = zones[picks[i]];
                double[] a = stat.area != null ? stat.area : new double[]{0, 0, 1, 1};
                int col = picks[i] % stat.zoneCols;
                int row = picks[i] / stat.zoneCols;
                float[] centre = displayPointOfSensor(
                        (float) (a[0] + (col + 0.5) / stat.zoneCols * (a[2] - a[0])),
                        (float) (a[1] + (row + 0.5) / stat.zoneRows * (a[3] - a[1])));
                px[i] = centre[0];
                py[i] = centre[1];
            }
        }
        if (signals.length == 0) {
            resetAverage();
            Reading empty = new Reading();
            empty.reference = ref;
            empty.phoneSeconds = meta.reportedSeconds;
            empty.phoneIso = meta.iso;
            empty.label = engineLabel();
            empty.pointEv = new double[0];
            publish(empty, false);
            return;
        }
        double sMax = 0;
        for (double v : signals) sMax = Math.max(sMax, v);

        double h = meta.seconds * effectiveIso / 100.0;
        double minH = tMin * isoMin / 100.0;
        double maxH = tMax * isoMax / 100.0;

        Reading reading = new Reading();
        reading.reference = ref;
        reading.phoneSeconds = meta.reportedSeconds;
        reading.phoneIso = meta.iso;
        reading.label = engineLabel();
        reading.shadingCorrected = shading != null;
        reading.shadingGain = lastShadingCentre;
        reading.histogram = latestHistogram;
        reading.gainRaised = meta.iso > isoMin * 1.15;
        reading.precise = precise;
        reading.timeCapped = !precise && tMax > LIVE_MAX_SECONDS * 1.5 && meta.seconds >= LIVE_MAX_SECONDS * 0.85;
        reading.colourStops = lastColourStops;
        reading.redGreen = lastRedGreen;
        reading.blueGreen = lastBlueGreen;
        reading.kelvin = Double.isNaN(meta.awbKelvin) ? lastKelvin : meta.awbKelvin;
        reading.sceneKelvin = lastKelvin;
        reading.lumaSource = lumaSource;
        reading.signal = sMax;
        reading.pointX = px;
        reading.pointY = py;

        if (clipped || sMax > 0.9) {
            reading.saturated = true;
            reading.ev100 = ema;
            steer(Math.max(minH, h / (sMax > 0.97 ? 64 : 8)));
            publish(reading, true);
            return;
        }
        // Keep the brightest point two stops above the reference: room below clipping, and dark points stay
        // as high above the noise floor as possible.
        steer(ExposureMath.clamp(h * 4 * ref / Math.max(sMax, 1e-5), minH, maxH));

        double[] evs = new double[signals.length];
        boolean[] below = new boolean[signals.length];
        for (int i = 0; i < signals.length; i++) {
            double si = Math.max(signals[i], 1e-5);
            evs[i] = ExposureMath.sceneEv100(aperture, meta.seconds, effectiveIso, si, ref);
            below[i] = si < ref / 64;
        }
        if (pointEma == null || pointEma.length != evs.length) {
            pointEma = evs.clone();
            pointEmaCount = 1;
        } else {
            boolean jump = false;
            for (int i = 0; i < evs.length; i++) if (Math.abs(evs[i] - pointEma[i]) > 0.7) jump = true;
            if (jump) {
                pointEma = evs.clone();
                pointEmaCount = 1;
            } else {
                for (int i = 0; i < evs.length; i++) pointEma[i] += 0.25 * (evs[i] - pointEma[i]);
                pointEmaCount++;
            }
        }
        double sum = 0;
        for (double e : pointEma) sum += e;
        ema = sum / pointEma.length;
        reading.ev100 = ema;
        reading.pointEv = pointEma.clone();
        reading.pointBelowRange = below;
        boolean trusted = sMax >= ref / 2 && sMax <= 0.8;
        reading.stable = pointEmaCount >= 4 && trusted;
        reading.belowRange = h >= maxH * 0.9 && sMax < ref / 16;
        publish(reading, false);
    }

    private double[] diagZones;
    private double[] diagFine;
    private float[] diagFineX;
    private float[] diagFineY;

    /** Mean signal of the fine zones falling in each cell of a 5x5 grid over the frame, in display orientation. */
    private double[] displayGrid(double[] zones, FrameStat stat) {
        RectF fr = frameRegion;
        double[] sum = new double[25];
        int[] count = new int[25];
        double[] fine = new double[zones.length];
        float[] fx = new float[zones.length];
        float[] fy = new float[zones.length];
        for (int i = 0; i < zones.length; i++) {
            fine[i] = Double.NaN;
            int c = i % stat.zoneCols;
            int r = i / stat.zoneCols;
            float sx = (float) (stat.area[0] + (c + 0.5) / stat.zoneCols * (stat.area[2] - stat.area[0]));
            float sy = (float) (stat.area[1] + (r + 0.5) / stat.zoneRows * (stat.area[3] - stat.area[1]));
            float[] d = displayPointOfSensor(sx, sy);
            float ux = (d[0] - fr.left) / Math.max(1e-6f, fr.width());
            float uy = (d[1] - fr.top) / Math.max(1e-6f, fr.height());
            fx[i] = ux;
            fy[i] = uy;
            if (Double.isNaN(zones[i])) continue;
            fine[i] = zones[i];
            int dc = (int) Math.floor(ux * 5);
            int dr = (int) Math.floor(uy * 5);
            if (dc < 0 || dc > 4 || dr < 0 || dr > 4) continue;
            sum[dr * 5 + dc] += zones[i];
            count[dr * 5 + dc]++;
        }
        for (int i = 0; i < 25; i++) sum[i] = count[i] > 0 ? sum[i] / count[i] : Double.NaN;
        diagFine = fine;
        diagFineX = fx;
        diagFineY = fy;
        return sum;
    }

    /** A normalized sensor position in normalized display coordinates. */
    private float[] displayPointOfSensor(float x, float y) {
        switch (((sensorOrientation % 360) + 360) % 360) {
            case 90:
                return new float[]{1f - y, x};
            case 180:
                return new float[]{1f - x, 1f - y};
            case 270:
                return new float[]{y, 1f - x};
            default:
                return new float[]{x, y};
        }
    }

    /** Moves the phone exposure towards [desiredH] when it is more than about a third of a stop away. */
    private void steer(double desiredH) {
        steer(desiredH, 0.4, 0.4);
    }

    /**
     * Re-aims the phone exposure at [desiredH] only when the current request is more than [under] stops below
     * it or [over] stops above it.
     */
    private void steer(double desiredH, double under, double over) {
        if (Double.isNaN(requestedH)) {
            requestedH = desiredH;
            applyRequest();
            return;
        }
        double off = ExposureMath.log2(requestedH / desiredH);
        if (off < -under || off > over) {
            requestedH = desiredH;
            applyRequest();
        }
    }

    private void resetAverage() {
        histogramRef = Double.NaN;
        ema = Double.NaN;
        emaCount = 0;
        pointEma = null;
        pointEmaCount = 0;
    }

    private void publish(Reading reading, boolean force) {
        long now = SystemClock.elapsedRealtime();
        if (!force && now - lastPublishMs < 80) return;
        lastPublishMs = now;
        mainHandler.post(() -> listener.onReading(reading));
    }

    // ---------------------------------------------------------------------------------------------------------
    // Daylight calibration against the phone's own auto-exposure

    private void collectCalibration(FrameMeta meta, double signal, double effectiveIso, FrameStat stat) {
        long elapsed = SystemClock.elapsedRealtime() - calibrationStartMs;
        boolean converged = meta.aeState != null
                && (meta.aeState == CaptureResult.CONTROL_AE_STATE_CONVERGED
                || meta.aeState == CaptureResult.CONTROL_AE_STATE_LOCKED);
        if (elapsed > 1200 && converged && stat.saturatedFraction < 0.02 && signal > 0) {
            // Auto-exposure judges the final image, which includes any post-RAW digital boost. A RAW signal is
            // captured before that boost, so scale it up to the exposure auto-exposure actually intended.
            double boostFactor = MODE_RAW.equals(mode) ? meta.boost / 100.0 : 1.0;
            calibrationSamples.add(new double[]{
                    signal * boostFactor,
                    ExposureMath.exposureEv100(aperture, meta.seconds, effectiveIso * boostFactor)});
        }
        if (calibrationSamples.size() >= 15 || elapsed > 8000) {
            calibrating = false;
            if (calibrationSamples.size() < 5) {
                applyRequest();
                postCalibration(false, Double.NaN, Double.NaN, "系统自动曝光没有收敛，请对准均匀、明亮的区域重试");
                return;
            }
            double[] signals = new double[calibrationSamples.size()];
            double[] evs = new double[calibrationSamples.size()];
            for (int i = 0; i < signals.length; i++) {
                signals[i] = calibrationSamples.get(i)[0];
                evs[i] = calibrationSamples.get(i)[1];
            }
            double ref = ExposureMath.median(signals);
            double aeEv = ExposureMath.median(evs);
            // Keep the loop near the same exposure so the next reading arrives quickly.
            requestedH = ExposureMath.iso100Seconds(aperture, aeEv);
            reference = ref;
            resetAverage();
            applyRequest();
            postCalibration(true, ref, aeEv, null);
        }
    }

    // ---------------------------------------------------------------------------------------------------------
    // Helpers

    /**
     * Maps a rectangle in normalized display coordinates (portrait, as shown) to pixels of a sensor-oriented
     * buffer that the display shows rotated clockwise by [orientation] degrees.
     */
    static Rect mapRegion(RectF d, int orientation, int width, int height) {
        float[] a = corner(d.left, d.top, orientation);
        float[] b = corner(d.right, d.bottom, orientation);
        int left = Math.round(Math.min(a[0], b[0]) * width);
        int right = Math.round(Math.max(a[0], b[0]) * width);
        int top = Math.round(Math.min(a[1], b[1]) * height);
        int bottom = Math.round(Math.max(a[1], b[1]) * height);
        Rect r = new Rect(left, top, right, bottom);
        if (!r.intersect(0, 0, width, height) || r.width() < 2 || r.height() < 2) {
            return new Rect(0, 0, width, height);
        }
        return r;
    }

    private static float[] corner(float u, float v, int orientation) {
        switch (((orientation % 360) + 360) % 360) {
            case 90:
                return new float[]{v, 1f - u};
            case 180:
                return new float[]{1f - u, 1f - v};
            case 270:
                return new float[]{1f - v, u};
            default:
                return new float[]{u, v};
        }
    }

    private static Size largest43(Size[] sizes, int maxWidth) {
        if (sizes == null) return null;
        List<Size> candidates = new ArrayList<>();
        for (Size s : sizes) {
            if (s.getWidth() <= maxWidth && s.getWidth() * 3 == s.getHeight() * 4) candidates.add(s);
        }
        if (candidates.isEmpty()) return null;
        return Collections.max(candidates, (x, y) ->
                Long.compare((long) x.getWidth() * x.getHeight(), (long) y.getWidth() * y.getHeight()));
    }

    private static boolean hasCapability(CameraCharacteristics c, int capability) {
        return contains(c.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES), capability);
    }

    private static boolean contains(int[] values, int value) {
        if (values == null) return false;
        for (int v : values) if (v == value) return true;
        return false;
    }

    private void postReady() {
        final String id = cameraId;
        final String key = engineKey();
        final String label = engineLabel();
        final double n = aperture;
        final double eq = equivalentFocal();
        mainHandler.post(() -> listener.onEngineReady(id, key, label, n, eq));
    }

    /** 35 mm equivalent focal length of the phone camera, or 24 when the phone does not say. */
    private double equivalentFocal() {
        float[] focals = chars.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS);
        android.util.SizeF size = chars.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE);
        if (focals == null || focals.length == 0 || size == null) return 24;
        double diag = Math.hypot(size.getWidth(), size.getHeight());
        if (!(diag > 0)) return 24;
        double eq = focals[0] * CameraProfile.FULL_FRAME_DIAGONAL / diag;
        return eq > 8 && eq < 200 ? eq : 24;
    }

    private void postError(String message) {
        mainHandler.post(() -> listener.onEngineError(message));
    }

    private void postCalibration(boolean ok, double ref, double aeEv, String message) {
        mainHandler.post(() -> listener.onCalibrationDone(ok, ref, aeEv, message));
    }
}
