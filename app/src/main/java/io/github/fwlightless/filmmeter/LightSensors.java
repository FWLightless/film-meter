package io.github.fwlightless.filmmeter;

import android.content.Context;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.os.SystemClock;

import java.util.Locale;

/**
 * The phone's own colour sensors, where the maker exposes them. OPPO / OnePlus phones carry an RGB light sensor
 * on the back (facing the scene, "qti.sensor.rgb_rear") and one on the front ("...cct"), whose first value is
 * the correlated colour temperature worked out by the sensor's own firmware from its colour and infrared
 * channels. Unlike the camera picture it is not swayed by what colour the subject is. Phones without such a
 * sensor simply report nothing here.
 */
final class LightSensors implements SensorEventListener {
    private static final long FRESH_MS = 3000;

    private final SensorManager manager;
    private final Sensor rear;
    private final Sensor front;
    private final Sensor flicker;
    private volatile double rearKelvin = Double.NaN;
    private volatile long rearAt;
    private volatile double frontKelvin = Double.NaN;
    private volatile long frontAt;
    private volatile double flickerHz = Double.NaN;
    private volatile long flickerAt;

    LightSensors(Context context) {
        manager = (SensorManager) context.getSystemService(Context.SENSOR_SERVICE);
        Sensor r = null, f = null, fl = null;
        if (manager != null) {
            for (Sensor s : manager.getSensorList(Sensor.TYPE_ALL)) {
                String type = s.getStringType() == null ? "" : s.getStringType().toLowerCase(Locale.US);
                String name = s.getName() == null ? "" : s.getName().toLowerCase(Locale.US);
                if (r == null && (type.contains("rgb_rear") || name.contains("rgb sensor rear"))) r = s;
                else if (f == null && type.contains("cct")) f = s;
                else if (fl == null && (type.contains("flicker_rear") || name.contains("flicker sensor rear"))) fl = s;
            }
        }
        rear = r;
        front = f;
        flicker = fl;
    }

    boolean available() {
        return rear != null || front != null;
    }

    void start() {
        if (manager == null) return;
        for (Sensor s : new Sensor[]{rear, front, flicker}) {
            if (s == null) continue;
            try {
                manager.registerListener(this, s, SensorManager.SENSOR_DELAY_NORMAL);
            } catch (RuntimeException ignored) {
            }
        }
    }

    void stop() {
        if (manager != null) manager.unregisterListener(this);
    }

    /** Colour temperature from the rear sensor, else the front one; NaN if neither has a recent reading. */
    double kelvin() {
        long now = SystemClock.elapsedRealtime();
        if (!Double.isNaN(rearKelvin) && now - rearAt < FRESH_MS) return rearKelvin;
        if (!Double.isNaN(frontKelvin) && now - frontAt < FRESH_MS) return frontKelvin;
        return Double.NaN;
    }

    /** Which sensor kelvin() came from: "背面" / "正面" / null. */
    String source() {
        long now = SystemClock.elapsedRealtime();
        if (!Double.isNaN(rearKelvin) && now - rearAt < FRESH_MS) return "背面";
        if (!Double.isNaN(frontKelvin) && now - frontAt < FRESH_MS) return "正面";
        return null;
    }

    /** Flicker frequency the rear sensor reports (about 100 or 120 Hz under mains lighting), or NaN. */
    double flickerHz() {
        return SystemClock.elapsedRealtime() - flickerAt < FRESH_MS ? flickerHz : Double.NaN;
    }

    static boolean plausibleKelvin(float v) {
        return v >= 1500 && v <= 20000;
    }

    @Override
    public void onSensorChanged(SensorEvent e) {
        if (e.values == null || e.values.length == 0) return;
        long now = SystemClock.elapsedRealtime();
        float v = e.values[0];
        if (e.sensor == rear) {
            if (plausibleKelvin(v)) {
                rearKelvin = v;
                rearAt = now;
            }
        } else if (e.sensor == front) {
            if (plausibleKelvin(v)) {
                frontKelvin = v;
                frontAt = now;
            }
        } else if (e.sensor == flicker) {
            flickerHz = v >= 40 && v <= 1000 ? v : Double.NaN;
            flickerAt = now;
        }
    }

    @Override
    public void onAccuracyChanged(Sensor sensor, int accuracy) {
    }
}
