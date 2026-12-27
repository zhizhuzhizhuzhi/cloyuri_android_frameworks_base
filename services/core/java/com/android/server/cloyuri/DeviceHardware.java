// SPDX-License-Identifier: Apache-2.0
package com.android.server.cloyuri;

import android.annotation.Nullable;
import android.content.Context;
import android.hardware.Sensor;
import android.hardware.SensorManager;
import android.hardware.biometrics.fingerprint.IFingerprint;
import android.hardware.biometrics.fingerprint.SensorProps;
import android.hardware.health.HealthInfo;
import android.hardware.vibrator.IVibrator;
import android.os.Handler;
import android.os.IBinder;
import android.os.SystemProperties;
import android.os.VibrationEffect;
import android.util.Slog;
import android.util.Spline;
import android.view.MotionEvent;

import java.io.PrintWriter;
import java.util.function.BiConsumer;
import java.util.function.DoubleUnaryOperator;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * Optional adapters for nonstandard HALs. Only a class already on the system server
 * class path can be selected, by a read-only product property. No APK or path loading.
 * A board without a provider retains the standard framework paths.
 */
public class DeviceHardware {
    private static final DeviceHardware INSTANCE = load();

    public static DeviceHardware get() {
        return INSTANCE;
    }

    private static DeviceHardware load() {
        String name = SystemProperties.get("ro.cloyuri.hardware.class");
        if (!name.isEmpty()) {
            try {
                return Class.forName(name, false, DeviceHardware.class.getClassLoader())
                        .asSubclass(DeviceHardware.class).getConstructor().newInstance();
            } catch (ReflectiveOperationException | LinkageError | RuntimeException e) {
                Slog.e("DeviceHardware", "Cannot load device adapter " + name, e);
            }
        }
        return new DeviceHardware();
    }

    @Nullable
    public IFingerprint connectFingerprint(String instance, Function<String, IFingerprint> lookup) {
        return lookup.apply(IFingerprint.DESCRIPTOR + "/" + instance);
    }

    public void updateFingerprintLocation(SensorProps props) {}

    public void updateChargingLimits(HealthInfo info) {}

    public boolean dumpBattery(PrintWriter pw, String arg) {
        return false;
    }

    /** The normal vibration pipeline owns scaling, accounting, fallback and cancellation. */
    public interface Haptics {
        void connect();
        long play(String effect, IBinder completion);
        void stop();
    }

    @Nullable
    public Haptics createHaptics(Supplier<IVibrator> hal) {
        return null;
    }

    @Nullable
    public String selectHapticEffect(VibrationEffect effect, int usage, String caller,
            int feedbackConstant) {
        return null;
    }

    @Nullable
    public Spline hdrRatio(String display, boolean hlg) {
        return null;
    }

    public boolean supportsLightFusion(Sensor sensor) {
        return false;
    }

    /** Convert resource units for a panel which uses a nonstandard backlight range. */
    public float panelRampRate(int units, float frameworkRate) {
        return frameworkRate;
    }

    /** Access to the active panel calibration. Valid only on the display handler. */
    public record LightDisplay(com.android.server.display.DisplayDeviceConfig panel,
            com.android.server.display.BrightnessMappingStrategy mapper, float initialBrightness,
            int initialRate, int policy, int state, android.util.FloatProperty<?> hdrProperty,
            android.util.FloatProperty<?> sdrProperty, DoubleUnaryOperator brighteningThreshold,
            DoubleUnaryOperator darkeningThreshold) {}

    /** The active controller's sampling and debounce settings, in milliseconds. */
    public record LightSensorConfig(SensorManager manager, Sensor sensor, int rate, int warmUp,
            int shortHorizon, int longHorizon, long brightening, long darkening,
            @Nullable LightDisplay display) {
        public LightSensorConfig(SensorManager manager, Sensor sensor, int rate, int warmUp,
                int shortHorizon, int longHorizon, long brightening, long darkening) {
            this(manager, sensor, rate, warmUp, shortHorizon, longHorizon,
                    brightening, darkening, null);
        }
    }

    /**
     * All callbacks and policy changes run on the display handler. A lux-only provider
     * leaves the mapping, ramp and color sampling entirely under framework control.
     */
    public interface LightFusion extends AutoCloseable {
        /** Change-driven sensors may stay silent indefinitely after their first result. */
        default boolean continuous() { return false; }
        default boolean usesTouch() { return false; }
        default boolean isCovered(MotionEvent event, int rotation, int width) { return false; }
        default void displayNear(float near) {}
        default void covered(float covered) {}
        default void progress(float brightness) {}
        default void histogram(float value) {}
        default boolean needsHistogram(float lux) { return false; }
        default float brightness(float lux, float adjustment, int user) { return Float.NaN; }
        /** Optional second stage after the platform's standard ambient mapping. */
        default float mapBrightness(float lux, float standard, boolean manual) {
            return Float.NaN;
        }
        /** Defer an unconfirmed change without postponing a tighter panel limit. */
        default boolean pendingBrightness() { return false; }
        default void displayState(int state, int policy) {}
        default float ramp(float from, float to) { return Float.NaN; }
        @Nullable
        default DoubleUnaryOperator animation(float from, float to, float rate, int policy,
                boolean night) { return null; }
        @Override void close();
    }

    @Nullable
    public LightFusion createLightFusion(Context context, Handler handler,
            LightSensorConfig config, BiConsumer<Float, Float> receiver)
            throws ReflectiveOperationException {
        return null;
    }
}
