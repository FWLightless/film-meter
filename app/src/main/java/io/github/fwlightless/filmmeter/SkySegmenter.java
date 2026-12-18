package io.github.fwlightless.filmmeter;

import android.content.Context;
import android.graphics.Bitmap;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.util.Collections;

import ai.onnxruntime.OnnxTensor;
import ai.onnxruntime.OrtEnvironment;
import ai.onnxruntime.OrtSession;

/**
 * Scene segmentation with SegFormer-B0 trained on ADE20K (150 classes of things and surfaces), run with ONNX
 * Runtime. The model (exported by tools/export_sky_model.py) takes a 384 x 384 picture and returns, for each
 * cell of a 96 x 96 grid, the probability of four groups: sky, water, sand and light sources. Unlike the colour
 * rules in SkyDetector it knows clouds, haze and dusk skies are sky, and that a pale wall is not; it sees how
 * much of the frame is beach or water, and where lamps are. Objects and faces are left to the detectors.
 */
final class SkySegmenter implements AutoCloseable {
    static final String MODEL = "sky_segformer_b0.onnx";
    private static final int SIZE = 384;
    private static final int OUT = SIZE / 4;
    static final int SKY = 0;
    static final int WATER = 1;
    static final int SAND = 2;
    static final int LIGHT = 3;
    static final int GROUPS = 4;

    /** What the model found: the sky (as SkyDetector reports it) and each group's share of the zones. */
    static final class Map {
        final SkyDetector.Result sky;
        /** [group][zone]: share of each 5x5 metering zone that is the group (0..1). */
        final double[][] zones;
        /** Share of the whole frame that is each group. */
        final double[] share;
        /** The model's own output: [group][cell] probabilities over a size x size grid. */
        final float[][] prob;
        final int size;

        Map(SkyDetector.Result sky, double[][] zones, double[] share, float[][] prob, int size) {
            this.sky = sky;
            this.zones = zones;
            this.share = share;
            this.prob = prob;
            this.size = size;
        }

        /**
         * Share of each fine metering cell (centres [fx], [fy], 0..1 of the frame, on a regular grid) that is
         * [group]. The 5x5 zones are too coarse at a skyline: a zone that is mostly buildings with a strip of
         * sky reads almost as bright as the sky.
         */
        double[] cellFractions(int group, float[] fx, float[] fy) {
            if (fx == null || fy == null || fx.length != fy.length || fx.length == 0) return null;
            int cols = distinct(fx);
            int rows = distinct(fy);
            if (cols < 2 || rows < 2) return null;
            double hw = 0.5 / cols;
            double hh = 0.5 / rows;
            double[] out = new double[fx.length];
            float[] p = prob[group];
            for (int i = 0; i < fx.length; i++) {
                // A hair inside the cell's edges, so float rounding never pulls in the neighbour's row.
                int x0 = clamp((int) Math.floor((fx[i] - hw) * size + 1e-3));
                int x1 = clamp((int) Math.ceil((fx[i] + hw) * size - 1e-3) - 1);
                int y0 = clamp((int) Math.floor((fy[i] - hh) * size + 1e-3));
                int y1 = clamp((int) Math.ceil((fy[i] + hh) * size - 1e-3) - 1);
                int n = 0;
                int in = 0;
                for (int y = y0; y <= y1; y++) {
                    for (int x = x0; x <= x1; x++) {
                        n++;
                        if (p[y * size + x] > 0.5f) in++;
                    }
                }
                out[i] = n > 0 ? (double) in / n : 0;
            }
            return out;
        }

        private int clamp(int v) {
            return Math.max(0, Math.min(size - 1, v));
        }

        private static int distinct(float[] v) {
            java.util.Set<Integer> seen = new java.util.HashSet<>();
            for (float f : v) seen.add(Math.round(f * 1000));
            return seen.size();
        }
    }
    private static final float[] MEAN = {0.485f, 0.456f, 0.406f};
    private static final float[] STD = {0.229f, 0.224f, 0.225f};

    private final OrtEnvironment env;
    private final OrtSession session;
    private final String input;

    SkySegmenter(Context context) throws Exception {
        byte[] model;
        try (InputStream in = context.getAssets().open(MODEL)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream(1 << 23);
            byte[] buf = new byte[1 << 16];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            model = out.toByteArray();
        }
        env = OrtEnvironment.getEnvironment();
        OrtSession.SessionOptions options = new OrtSession.SessionOptions();
        options.setIntraOpNumThreads(4);
        session = env.createSession(model, options);
        input = session.getInputNames().iterator().next();
    }

    /** Probability of each group for each of the 96 x 96 cells over [frame]: [group][cell], row-major. */
    float[][] probabilities(Bitmap frame) throws Exception {
        Bitmap small = Bitmap.createScaledBitmap(frame, SIZE, SIZE, true);
        int[] px = new int[SIZE * SIZE];
        small.getPixels(px, 0, SIZE, 0, 0, SIZE, SIZE);
        if (small != frame) small.recycle();
        FloatBuffer data = ByteBuffer.allocateDirect(3 * SIZE * SIZE * 4).order(ByteOrder.nativeOrder()).asFloatBuffer();
        int plane = SIZE * SIZE;
        for (int i = 0; i < plane; i++) {
            int c = px[i];
            data.put(i, (((c >> 16) & 0xff) / 255f - MEAN[0]) / STD[0]);
            data.put(plane + i, (((c >> 8) & 0xff) / 255f - MEAN[1]) / STD[1]);
            data.put(2 * plane + i, ((c & 0xff) / 255f - MEAN[2]) / STD[2]);
        }
        try (OnnxTensor tensor = OnnxTensor.createTensor(env, data, new long[]{1, 3, SIZE, SIZE});
             OrtSession.Result result = session.run(Collections.singletonMap(input, tensor))) {
            FloatBuffer out = ((OnnxTensor) result.get(0)).getFloatBuffer();
            float[][] p = new float[GROUPS][OUT * OUT];
            for (int g = 0; g < GROUPS; g++) out.get(p[g]);
            return p;
        }
    }

    Map analyze(Bitmap frame) throws Exception {
        float[][] p = probabilities(frame);
        double[][] zones = new double[GROUPS][];
        double[] share = new double[GROUPS];
        SkyDetector.Result sky = null;
        for (int g = 0; g < GROUPS; g++) {
            SkyDetector.Result r = toResult(p[g], OUT, OUT);
            zones[g] = r.zoneFraction;
            share[g] = r.share;
            if (g == SKY) sky = r;
        }
        return new Map(sky, zones, share, p, OUT);
    }

    static SkyDetector.Result toResult(float[] p, int w, int h) {
        double[] zone = new double[25];
        int[] count = new int[25];
        double total = 0;
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                boolean sky = p[y * w + x] > 0.5f;
                int z = Math.min(4, y * 5 / h) * 5 + Math.min(4, x * 5 / w);
                count[z]++;
                if (sky) {
                    zone[z]++;
                    total++;
                }
            }
        }
        for (int i = 0; i < 25; i++) zone[i] = count[i] > 0 ? zone[i] / count[i] : 0;
        // A coarser mask for the screen: a cell is sky when most of its four model cells are.
        int sw = Math.max(1, w / 2);
        int sh = Math.max(1, h / 2);
        boolean[] mask = new boolean[sw * sh];
        for (int y = 0; y < sh; y++) {
            for (int x = 0; x < sw; x++) {
                float s = 0;
                int n = 0;
                for (int dy = 0; dy < 2; dy++) {
                    for (int dx = 0; dx < 2; dx++) {
                        int yy = y * 2 + dy;
                        int xx = x * 2 + dx;
                        if (yy < h && xx < w) {
                            s += p[yy * w + xx];
                            n++;
                        }
                    }
                }
                mask[y * sw + x] = n > 0 && s / n > 0.5f;
            }
        }
        return new SkyDetector.Result(mask, sw, sh, zone, total / (w * h));
    }

    @Override
    public void close() {
        try {
            session.close();
        } catch (Exception ignored) {
        }
    }
}
