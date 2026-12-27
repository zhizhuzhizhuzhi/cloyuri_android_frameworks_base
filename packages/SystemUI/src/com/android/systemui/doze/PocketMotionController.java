/*
 * Copyright (C) 2016 The ParanoidAndroid Project
 * SPDX-License-Identifier: Apache-2.0
 * Pocket lock UI for devices with a motion service.
 */
package com.android.systemui.doze;

import android.content.*;
import android.os.*;
import android.view.*;
import android.provider.Settings;
import com.android.systemui.statusbar.policy.KeyguardStateController;
import com.android.systemui.res.R;

public final class PocketMotionController implements KeyguardStateController.Callback {
    // Messenger protocol shared with device motion services.
    private static final int MSG_REGISTER = 1;
    private static final int MSG_PICKUP = 1;
    private static final int MSG_COVERED = 19;
    static PocketMotionController instance;
    public static void start(Context context, KeyguardStateController keyguard) {
        if (instance == null && motionService(context) != null) {
            instance = new PocketMotionController(context.getApplicationContext(), keyguard);
            instance.update();
        }
    }
    private static ComponentName motionService(Context context) {
        return ComponentName.unflattenFromString(context.getString(
                com.android.internal.R.string.config_cloyuriPocketMotionService));
    }

    private final Context context;
    private final KeyguardStateController keyguard;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final PowerManager power;
    private final WindowManager windows;
    private View lock;
    private boolean enabled, dismissed;
    private Boolean motionCovered;
    private Runnable pickup;
    private ServiceConnection connection;
    private Object session;
    private Messenger receiver;

    private PocketMotionController(Context c, KeyguardStateController k) {
        context = c;
        keyguard = k;
        windows = c.getSystemService(WindowManager.class);
        power = c.getSystemService(PowerManager.class);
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

    boolean covered() { return Boolean.TRUE.equals(motionCovered); }
    private void update() {
        enabled = Settings.Secure.getIntForUser(context.getContentResolver(),
                "pocket_judge", 1, UserHandle.USER_CURRENT) != 0;
        boolean locked = keyguard.isShowing() && !keyguard.isOccluded()
                && !keyguard.isKeyguardGoingAway() && !keyguard.isPrimaryBouncerShowing();
        // Keep the sensor active while a pickup gesture is armed.
        if (pickup != null || (enabled && locked)) connect();
        else disconnect();
        if (!covered()) dismissed = false;
        if (enabled && locked && power.isInteractive() && covered() && !dismissed) show();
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
            android.util.Log.i("PocketMotion", "PocketLock shown");
        } catch (RuntimeException e) {
            android.util.Log.w("PocketMotion", "Cannot display PocketLock", e);
        }
    }
    private void hide() {
        if (lock == null) return;
        windows.removeViewImmediate(lock);
        lock = null;
        android.util.Log.i("PocketMotion", "PocketLock hidden");
    }
    private void connect() {
        if (connection != null) return;
        connection = new ServiceConnection() {
            @Override public void onServiceConnected(ComponentName name, IBinder binder) {
                if (connection != this) return;
                Object token = new Object();
                session = token;
                receiver = new Messenger(new Handler(handler.getLooper(), msg -> {
                    if (session != token) return true;
                    if (msg.what == MSG_COVERED && (msg.arg1 == 0 || msg.arg1 == 1)) {
                        motionCovered = msg.arg1 == 1;
                        android.util.Log.i("PocketMotion", "covered=" + motionCovered);
                        update();
                    } else if (msg.what == MSG_PICKUP && pickup != null && !covered()) {
                        pickup.run();
                    }
                    return true;
                }));
                Message request = Message.obtain(null, MSG_REGISTER);
                request.replyTo = receiver;
                try { new Messenger(binder).send(request); }
                catch (RemoteException e) { android.util.Log.w("PocketMotion", "Bind failed", e); }
                finally { request.recycle(); }
            }
            @Override public void onServiceDisconnected(ComponentName name) {
                if (connection != this) return;
                session = null;
                motionCovered = null;
                update();
            }
        };
        ComponentName service = motionService(context);
        if (service == null) {
            connection = null;
            return;
        }
        Intent intent = new Intent().setComponent(service);
        try {
            if (!context.bindServiceAsUser(intent, connection, Context.BIND_AUTO_CREATE,
                    UserHandle.SYSTEM)) connection = null;
        } catch (SecurityException e) {
            connection = null;
            android.util.Log.w("PocketMotion", "Service unavailable", e);
        }
    }
    private void disconnect() {
        if (connection != null) context.unbindService(connection);
        connection = null;
        session = receiver = null;
        motionCovered = null;
    }
    boolean clear() { return Boolean.FALSE.equals(motionCovered); }
}
