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
                FaceDetectorResult fr = faces.detect(image);
                for (Detection d : fr.detections()) {
                    float score = d.categories().isEmpty() ? 0.6f : d.categories().get(0).score();
                    r.subjects.add(new ExposureAdvisor.Subject(box(d.boundingBox(), w, h), "人脸", score, true));
                }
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
                            .setScoreThreshold(0.4f)
                            .build());
                }
                ObjectDetectorResult or = objects.detect(image);
                for (Detection d : or.detections()) {
                    if (d.categories().isEmpty()) continue;
                    Category c = d.categories().get(0);
                    r.subjects.add(new ExposureAdvisor.Subject(box(d.boundingBox(), w, h),
                            chinese(c.categoryName()), c.score(), false));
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

    private static double[] box(RectF b, float w, float h) {
        return new double[]{clamp01(b.left / w), clamp01(b.top / h), clamp01(b.right / w), clamp01(b.bottom / h)};
    }

    private static double clamp01(double v) {
        return Math.max(0, Math.min(1, v));
    }

    /** ImageNet classes that change how a scene should be exposed. */
    static String sceneTag(String imagenetName) {
        String[] snow = {"alp", "ski", "snowmobile", "snowplow", "dogsled", "bobsled", "igloo"};
        String[] beach = {"seashore", "sandbar", "lakeside", "promontory", "breakwater"};
        for (String s : snow) if (imagenetName.equals(s) || imagenetName.startsWith(s + ",")) return "snow";
        for (String s : beach) if (imagenetName.equals(s) || imagenetName.startsWith(s + ",")) return "beach";
        return null;
    }

    private static final Map<String, String> NAMES = new HashMap<>();

    static {
        String[][] pairs = {{"person", "行人"}, {"bicycle", "自行车"}, {"car", "汽车"}, {"motorcycle", "摩托车"},
                {"bus", "公交车"}, {"truck", "卡车"}, {"train", "火车"}, {"boat", "船"},
                {"traffic light", "红绿灯"}, {"stop sign", "停车牌"}, {"bench", "长椅"}, {"bird", "鸟"},
                {"cat", "猫"}, {"dog", "狗"}, {"umbrella", "雨伞"}, {"chair", "椅子"}, {"potted plant", "盆栽"},
                {"dining table", "桌子"}, {"cup", "杯子"}, {"bottle", "瓶子"}, {"clock", "钟"},
                {"fire hydrant", "消防栓"}, {"horse", "马"}, {"airplane", "飞机"}};
        for (String[] p : pairs) NAMES.put(p[0], p[1]);
    }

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
