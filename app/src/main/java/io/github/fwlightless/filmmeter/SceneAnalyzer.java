package io.github.fwlightless.filmmeter;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.RectF;
import android.util.Log;

import com.google.mediapipe.framework.image.BitmapImageBuilder;
import com.google.mediapipe.framework.image.MPImage;
import com.google.mediapipe.tasks.components.containers.Category;
import com.google.mediapipe.tasks.components.containers.Detection;
import com.google.mediapipe.tasks.core.BaseOptions;
import com.google.mediapipe.tasks.vision.core.RunningMode;
import com.google.mediapipe.tasks.vision.facedetector.FaceDetector;
import com.google.mediapipe.tasks.vision.facedetector.FaceDetectorResult;
import com.google.mediapipe.tasks.vision.imageclassifier.ImageClassifier;
import com.google.mediapipe.tasks.vision.imageclassifier.ImageClassifierResult;
import com.google.mediapipe.tasks.vision.objectdetector.ObjectDetector;
import com.google.mediapipe.tasks.vision.objectdetector.ObjectDetectorResult;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * On-device recognition with MediaPipe: objects (EfficientDet-Lite0, COCO), faces (BlazeFace) and an image
 * classifier (EfficientNet-Lite0, ImageNet) used for scene tags. Models are bundled in the app's assets and
 * loaded on first use. Every model is optional: if one fails to load, the others still run.
 */
final class SceneAnalyzer implements AutoCloseable {
    private static final String TAG = "Lightless";
    static final String OBJECT_MODEL = "efficientdet_lite0.tflite";
    static final String FACE_MODEL = "blaze_face_short_range.tflite";
    static final String CLASSIFIER_MODEL = "efficientnet_lite0.tflite";

    private final Context context;
    private ObjectDetector objects;
    private FaceDetector faces;
    private ImageClassifier classifier;
    private boolean objectsFailed;
    private boolean facesFailed;
    private boolean classifierFailed;

    SceneAnalyzer(Context context) {
        this.context = context.getApplicationContext();
    }

    static final class Result {
        final List<ExposureAdvisor.Subject> subjects = new ArrayList<>();
        final List<String> tags = new ArrayList<>();
        /** Top classifier labels, for the record. */
        final List<String> labels = new ArrayList<>();
        final List<String> errors = new ArrayList<>();
        long millis;
    }

    /** Runs the enabled models on [frame] (the film frame only). Call off the main thread. */
    Result analyze(Bitmap frame, boolean doObjects, boolean doFaces, boolean doClassify) {
        long t0 = System.nanoTime();
        Result r = new Result();
        MPImage image = new BitmapImageBuilder(frame).build();
        float w = frame.getWidth();
        float h = frame.getHeight();
        if (doFaces && !facesFailed) {
            try {
                if (faces == null) {
                    faces = FaceDetector.createFromOptions(context, FaceDetector.FaceDetectorOptions.builder()
                            .setBaseOptions(BaseOptions.builder().setModelAssetPath(FACE_MODEL).build())
                            .setRunningMode(RunningMode.IMAGE)
                            .setMinDetectionConfidence(0.6f)
                            .build());
                }
                // BlazeFace (short range) sees the picture at 128 x 128, where a face a few metres away is a
                // handful of pixels. Look at the whole frame and then at overlapping squares of half its width,
                // and keep the best box for each face.
                List<ExposureAdvisor.Subject> found = new ArrayList<>();
                addFaces(found, faces.detect(image), 0, 0, w, h);
                int side = Math.round(Math.min(w, h) / 2);
                int step = Math.max(1, side / 2);
                if (side >= 64) {
                    for (int y = 0; ; y += step) {
                        int ty = Math.min(y, Math.round(h) - side);
                        for (int x = 0; ; x += step) {
                            int tx = Math.min(x, Math.round(w) - side);
                            Bitmap tile = Bitmap.createBitmap(frame, tx, ty, side, side);
                            addFaces(found, faces.detect(new BitmapImageBuilder(tile).build()), tx, ty, w, h);
                            if (tx + side >= w) break;
                        }
                        if (ty + side >= h) break;
                    }
                }
                r.subjects.addAll(found);
            } catch (Throwable e) {
                facesFailed = true;
                r.errors.add("人脸检测不可用");
                Log.w(TAG, "face detector", e);
            }
        }
        if (doObjects && !objectsFailed) {
            try {
                if (objects == null) {
                    objects = ObjectDetector.createFromOptions(context, ObjectDetector.ObjectDetectorOptions.builder()
                            .setBaseOptions(BaseOptions.builder().setModelAssetPath(OBJECT_MODEL).build())
                            .setRunningMode(RunningMode.IMAGE)
                            .setMaxResults(8)
                            .setScoreThreshold(0.45f)
                            .build());
                }
                ObjectDetectorResult or = objects.detect(image);
                for (Detection d : or.detections()) {
                    if (d.categories().isEmpty()) continue;
                    Category c = d.categories().get(0);
                    r.subjects.add(new ExposureAdvisor.Subject(box(d.boundingBox(), w, h),
                            chinese(c.categoryName()), c.score(), false,
                            canBeSubject(c.categoryName()) && c.score() >= SUBJECT_SCORE));
                }
            } catch (Throwable e) {
                objectsFailed = true;
                r.errors.add("物体检测不可用");
                Log.w(TAG, "object detector", e);
            }
        }
        if (doClassify && !classifierFailed) {
            try {
                if (classifier == null) {
                    classifier = ImageClassifier.createFromOptions(context,
                            ImageClassifier.ImageClassifierOptions.builder()
                                    .setBaseOptions(BaseOptions.builder().setModelAssetPath(CLASSIFIER_MODEL).build())
                                    .setRunningMode(RunningMode.IMAGE)
                                    .setMaxResults(5)
                                    .setScoreThreshold(0.08f)
                                    .build());
                }
                ImageClassifierResult cr = classifier.classify(image);
                if (!cr.classificationResult().classifications().isEmpty()) {
                    for (Category c : cr.classificationResult().classifications().get(0).categories()) {
                        String name = c.categoryName().toLowerCase(Locale.ROOT);
                        r.labels.add(String.format(Locale.US, "%s %.2f", name, c.score()));
                        String tag = sceneTag(name);
                        if (tag != null && !r.tags.contains(tag)) r.tags.add(tag);
                    }
                }
            } catch (Throwable e) {
                classifierFailed = true;
                r.errors.add("场景分类不可用");
                Log.w(TAG, "image classifier", e);
            }
        }
        r.millis = (System.nanoTime() - t0) / 1_000_000;
        return r;
    }

    /** Adds the faces of one detection pass (found in a square at [ox], [oy]), merging repeats. */
    private static void addFaces(List<ExposureAdvisor.Subject> found, FaceDetectorResult fr, float ox, float oy,
                                 float w, float h) {
        for (Detection d : fr.detections()) {
            float score = d.categories().isEmpty() ? 0.6f : d.categories().get(0).score();
            RectF b = new RectF(d.boundingBox());
            b.offset(ox, oy);
            mergeFace(found, new ExposureAdvisor.Subject(box(b, w, h), "人脸", score, true));
        }
    }

    /** Adds [face] unless an overlapping face is already there; keeps the more confident of the two. */
    static void mergeFace(List<ExposureAdvisor.Subject> found, ExposureAdvisor.Subject face) {
        for (int i = 0; i < found.size(); i++) {
            ExposureAdvisor.Subject f = found.get(i);
            if (overlap(f.box, face.box) > 0.3) {
                if (face.score > f.score) found.set(i, face);
                return;
            }
        }
        found.add(face);
    }

    /** Intersection over the smaller box. */
    static double overlap(double[] a, double[] b) {
        double iw = Math.max(0, Math.min(a[2], b[2]) - Math.max(a[0], b[0]));
        double ih = Math.max(0, Math.min(a[3], b[3]) - Math.max(a[1], b[1]));
        double small = Math.min((a[2] - a[0]) * (a[3] - a[1]), (b[2] - b[0]) * (b[3] - b[1]));
        return small > 0 ? iw * ih / small : 0;
    }

    private static double[] box(RectF b, float w, float h) {
        return new double[]{clamp01(b.left / w), clamp01(b.top / h), clamp01(b.right / w), clamp01(b.bottom / h)};
    }

    private static double clamp01(double v) {
        return Math.max(0, Math.min(1, v));
    }

    /** ImageNet classes that change how a scene should be exposed. */
    static String sceneTag(String imagenetName) {
        String[] snow = {"alp", "ski", "snowmobile", "snowplow", "dogsled", "bobsled", "igloo"};
        String[] beach = {"seashore", "sandbar"};
        for (String s : snow) if (imagenetName.equals(s) || imagenetName.startsWith(s + ",")) return "snow";
        for (String s : beach) if (imagenetName.equals(s) || imagenetName.startsWith(s + ",")) return "beach";
        return null;
    }

    private static final Map<String, String> NAMES = new HashMap<>();

    static {
        // All 80 COCO classes, so no English label reaches the screen.
        String[][] pairs = {{"person", "行人"}, {"bicycle", "自行车"}, {"car", "汽车"}, {"motorcycle", "摩托车"},
                {"airplane", "飞机"}, {"bus", "公交车"}, {"train", "火车"}, {"truck", "卡车"}, {"boat", "船"},
                {"traffic light", "红绿灯"}, {"fire hydrant", "消防栓"}, {"stop sign", "停车牌"},
                {"parking meter", "停车计费器"}, {"bench", "长椅"}, {"bird", "鸟"}, {"cat", "猫"}, {"dog", "狗"},
                {"horse", "马"}, {"sheep", "羊"}, {"cow", "牛"}, {"elephant", "大象"}, {"bear", "熊"},
                {"zebra", "斑马"}, {"giraffe", "长颈鹿"}, {"backpack", "背包"}, {"umbrella", "雨伞"},
                {"handbag", "手提包"}, {"tie", "领带"}, {"suitcase", "行李箱"}, {"frisbee", "飞盘"},
                {"skis", "滑雪板"}, {"snowboard", "单板"}, {"sports ball", "球"}, {"kite", "风筝"},
                {"baseball bat", "棒球棒"}, {"baseball glove", "棒球手套"}, {"skateboard", "滑板"},
                {"surfboard", "冲浪板"}, {"tennis racket", "网球拍"}, {"bottle", "瓶子"}, {"wine glass", "酒杯"},
                {"cup", "杯子"}, {"fork", "叉子"}, {"knife", "刀"}, {"spoon", "勺子"}, {"bowl", "碗"},
                {"banana", "香蕉"}, {"apple", "苹果"}, {"sandwich", "三明治"}, {"orange", "橙子"},
                {"broccoli", "西兰花"}, {"carrot", "胡萝卜"}, {"hot dog", "热狗"}, {"pizza", "披萨"},
                {"donut", "甜甜圈"}, {"cake", "蛋糕"}, {"chair", "椅子"}, {"couch", "沙发"},
                {"potted plant", "盆栽"}, {"bed", "床"}, {"dining table", "桌子"}, {"toilet", "马桶"},
                {"tv", "电视"}, {"laptop", "笔记本电脑"}, {"mouse", "鼠标"}, {"remote", "遥控器"},
                {"keyboard", "键盘"}, {"cell phone", "手机"}, {"microwave", "微波炉"}, {"oven", "烤箱"},
                {"toaster", "烤面包机"}, {"sink", "水槽"}, {"refrigerator", "冰箱"}, {"book", "书"},
                {"clock", "钟"}, {"vase", "花瓶"}, {"scissors", "剪刀"}, {"teddy bear", "玩偶"},
                {"hair drier", "吹风机"}, {"toothbrush", "牙刷"}};
        for (String[] p : pairs) NAMES.put(p[0], p[1]);
    }

    /**
     * Only people, animals and vehicles can be the subject the exposure is for. Furniture, street furniture
     * and household things are still boxed, but the small detector mistakes a chair for a bed or a curtain for
     * a person often enough that they must not move the exposure.
     */
    static boolean canBeSubject(String coco) {
        switch (coco) {
            case "person":
            case "bicycle":
            case "car":
            case "motorcycle":
            case "airplane":
            case "bus":
            case "train":
            case "truck":
            case "boat":
            case "bird":
            case "cat":
            case "dog":
            case "horse":
            case "sheep":
            case "cow":
            case "elephant":
            case "bear":
            case "zebra":
            case "giraffe":
                return true;
            default:
                return false;
        }
    }

    /** Confidence an object needs before it may be the subject (weaker finds are only boxed). */
    static final float SUBJECT_SCORE = 0.6f;

    static String chinese(String coco) {
        String n = NAMES.get(coco);
        return n != null ? n : coco;
    }

    @Override
    public void close() {
        try {
            if (objects != null) objects.close();
            if (faces != null) faces.close();
            if (classifier != null) classifier.close();
        } catch (Throwable ignored) {
        }
        objects = null;
        faces = null;
        classifier = null;
    }
}
