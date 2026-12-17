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

    void start() {
        if (manager == null) return;
        // Readings from before a pause may be from another room.
        rearKelvin = Double.NaN;
        frontKelvin = Double.NaN;
        flickerHz = Double.NaN;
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

    /**
     * Whether a reading taken at [at] still holds. A sensor that reports on change goes quiet while the light
     * stays the same, so its last value holds until the listener stops; one that reports continuously must have
     * reported recently.
     */
    private static boolean fresh(Sensor s, double v, long at) {
        if (Double.isNaN(v)) return false;
        if (s.getReportingMode() == Sensor.REPORTING_MODE_ON_CHANGE) return true;
        return SystemClock.elapsedRealtime() - at < FRESH_MS;
    }

    /** Colour temperature from the rear sensor, else the front one; NaN if neither has a current reading. */
    double kelvin() {
        if (rear != null && fresh(rear, rearKelvin, rearAt)) return rearKelvin;
        if (front != null && fresh(front, frontKelvin, frontAt)) return frontKelvin;
        return Double.NaN;
    }

    /** Which sensor kelvin() came from: "背面" / "正面" / null. */
    String source() {
        if (rear != null && fresh(rear, rearKelvin, rearAt)) return "背面";
        if (front != null && fresh(front, frontKelvin, frontAt)) return "正面";
        return null;
    }

    /** Flicker frequency the rear sensor reports (about 100 or 120 Hz under mains lighting), or NaN. */
    double flickerHz() {
        return flicker != null && fresh(flicker, flickerHz, flickerAt) ? flickerHz : Double.NaN;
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
