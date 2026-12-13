/*
 * Copyright (C) 2016 The ParanoidAndroid Project
 * SPDX-License-Identifier: Apache-2.0
 * HNAAP adaptation of PocketService and PocketLock for SystemUI.
 */
package com.android.systemui.doze;

import android.content.*;
import android.hardware.*;
import android.os.*;
import android.view.*;
import android.provider.Settings;
import com.android.systemui.statusbar.policy.KeyguardStateController;
import com.android.systemui.res.R;

public final class HonorPocketController implements KeyguardStateController.Callback,
        SensorEventListener {
    static HonorPocketController instance;
    public static void start(Context context, KeyguardStateController keyguard) {
        if (android.os.SystemProperties.getBoolean("ro.cloyuri.compat.pocket_mode", false) && instance == null) {
            instance = new HonorPocketController(context.getApplicationContext(), keyguard);
            instance.update();
        }
    }
    private final Context context;
    private final KeyguardStateController keyguard;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final PowerManager power;
    private final WindowManager windows;
    private final SensorManager sensors;
    private final Sensor proximity, light;
    private View lock;
    private boolean enabled, listening, dismissed;
    private Boolean vendor, near, dark;
    private Runnable pickup;
    private ServiceConnection connection;
    private Object session;
    private Messenger receiver;
    private final Runnable fallback = this::listenFallback;

    private HonorPocketController(Context c, KeyguardStateController k) {
        context = c;
        keyguard = k;
        windows = c.getSystemService(WindowManager.class);
        power = c.getSystemService(PowerManager.class);
        sensors = c.getSystemService(SensorManager.class);
        proximity = sensors.getDefaultSensor(Sensor.TYPE_PROXIMITY);
        light = sensors.getDefaultSensor(Sensor.TYPE_LIGHT);
        k.addCallback(this);
        IntentFilter f = new IntentFilter(Intent.ACTION_SCREEN_ON);
        f.addAction(Intent.ACTION_SCREEN_OFF);
        f.addAction(Intent.ACTION_USER_SWITCHED);
        f.addAction(Intent.ACTION_USER_PRESENT);
        c.registerReceiver(new BroadcastReceiver() {
            @Override public void onReceive(Context ignored, Intent i) {
                if (Intent.ACTION_SCREEN_OFF.equals(i.getAction())) dismissed = false;
                update();
            }
        }, f, Context.RECEIVER_NOT_EXPORTED);
        c.getContentResolver().registerContentObserver(Settings.Secure.getUriFor("pocket_judge"),
                false, new android.database.ContentObserver(handler) {
                    @Override public void onChange(boolean self) { update(); }
                }, UserHandle.USER_ALL);
    }
    @Override public void onKeyguardShowingChanged() { update(); }
    @Override public void onKeyguardGoingAwayChanged() { update(); }
    @Override public void onPrimaryBouncerShowingChanged() { update(); }
    void setPickup(Runnable r) { pickup = r; update(); }
    void clearPickup(Runnable r) { if (pickup == r) setPickup(null); }

    boolean covered() {
        if (Boolean.TRUE.equals(near)) return true;
        return Boolean.TRUE.equals(vendor);
    }
    private boolean inPocket() {
        if (vendor != null) return vendor;
        return Boolean.TRUE.equals(near) && !Boolean.FALSE.equals(dark);
    }
    private void update() {
        enabled = Settings.Secure.getIntForUser(context.getContentResolver(),
                "pocket_judge", 1, UserHandle.USER_CURRENT) != 0;
        boolean locked = keyguard.isShowing() && !keyguard.isOccluded()
                && !keyguard.isKeyguardGoingAway() && !keyguard.isPrimaryBouncerShowing();
        if (pickup != null || (enabled && (locked || !power.isInteractive()))) {
            connect();
        } else {
            disconnect();
            dismissed = false;
        }
        if (!inPocket()) dismissed = false;
        if (enabled && locked && power.isInteractive() && inPocket() && !dismissed) show();
        else hide();
    }
    private void show() {
        if (lock != null) return;
        View v = LayoutInflater.from(context).inflate(R.layout.pocket_lock_view, null);
        v.setVisibility(View.VISIBLE);
        v.setClickable(true);
        v.findViewById(R.id.pocket_mode_illustration).setOnLongClickListener(view -> {
            dismissed = true;
            hide();
            return true;
        });
        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_SYSTEM_ERROR,
                WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED
                | WindowManager.LayoutParams.FLAG_FULLSCREEN
                | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                | WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
                android.graphics.PixelFormat.TRANSLUCENT);
        lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
        lp.setTitle("PocketLock");
        try {
            windows.addView(v, lp);
            lock = v;
        } catch (RuntimeException e) {
            android.util.Log.w("HonorPocket", "Cannot display PocketLock", e);
        }
    }
    private void hide() {
        if (lock == null) return;
        windows.removeViewImmediate(lock);
        lock = null;
    }
    private void listenFallback() {
        if (listening || vendor != null || proximity == null) return;
        listening = sensors.registerListener(this, proximity, SensorManager.SENSOR_DELAY_NORMAL, handler);
        if (listening && light != null) sensors.registerListener(this, light,
                SensorManager.SENSOR_DELAY_NORMAL, handler);
    }
    private void stopFallback() {
        handler.removeCallbacks(fallback);
        if (listening) sensors.unregisterListener(this);
        listening = false;
        near = dark = null;
    }
    @Override public void onAccuracyChanged(Sensor s, int accuracy) {}
    @Override public void onSensorChanged(SensorEvent e) {
        if (!listening || vendor != null || e.values.length == 0) return;
        float value = e.values[0];
        if (!Float.isFinite(value) || value < 0) return;
        if (e.sensor == proximity) near = value < Math.min(5f, proximity.getMaximumRange());
        if (e.sensor == light) dark = value <= 3f;
        update();
    }
    private void connect() {
        if (connection != null) return;
        handler.removeCallbacks(fallback);
        handler.postDelayed(fallback, 1000);
        connection = new ServiceConnection() {
            @Override public void onServiceConnected(ComponentName name, IBinder binder) {
                if (connection != this) return;
                Object token = new Object();
                session = token;
                receiver = new Messenger(new Handler(handler.getLooper(), msg -> {
                    if (session != token) return true;
                    if (msg.what == 19 && (msg.arg1 == 0 || msg.arg1 == 1)) {
                        vendor = msg.arg1 == 1;
                        stopFallback();
                        android.util.Log.d("HonorTilt", "headDownAls=" + msg.arg1);
                        update();
                    } else if (msg.what == 1 && pickup != null && !covered()) {
                        pickup.run();
                    }
                    return true;
                }));
                Message request = Message.obtain(null, 1);
                request.replyTo = receiver;
                try { new Messenger(binder).send(request); }
                catch (RemoteException e) { android.util.Log.w("HonorPocket", "Bind failed", e); }
                finally { request.recycle(); }
            }
            @Override public void onServiceDisconnected(ComponentName name) {
                if (connection != this) return;
                session = null;
                vendor = null;
                hide();
                listenFallback();
            }
        };
        Intent intent = new Intent().setClassName("org.cloyuri.honor.motion",
                "org.cloyuri.honor.motion.MotionService");
        try {
            if (!context.bindServiceAsUser(intent, connection, Context.BIND_AUTO_CREATE,
                    UserHandle.SYSTEM)) connection = null;
        } catch (SecurityException e) {
            connection = null;
            android.util.Log.w("HonorPocket", "Service unavailable", e);
        }
    }
    private void disconnect() {
        stopFallback();
        if (connection != null) context.unbindService(connection);
        connection = null;
        session = receiver = null;
        vendor = null;
    }
    boolean clear() { return Boolean.FALSE.equals(vendor) || Boolean.FALSE.equals(near); }
}
