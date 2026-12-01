/*
 * Copyright (C) 2019 The PixelExperience Project
 * Copyright (C) 2024-2025 crDroid Android Project
 * Copyright (C) 2026 The Cloyuri OS Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.android.server.policy;

import android.content.Context;
import android.hardware.input.InputManager;
import android.os.Handler;
import android.os.Process;
import android.util.DisplayMetrics;
import android.util.Slog;
import android.view.Display;
import android.view.InputDevice;
import android.view.InputEvent;
import android.view.InputEventReceiver;
import android.view.InputMonitor;
import android.view.MotionEvent;

import com.android.server.ServiceThread;

import java.util.function.IntConsumer;
import java.util.function.IntPredicate;

/** Claims qualifying three-finger touchscreen gestures on the default display, once per stream. */
final class CloyuriThreeFingerScreenshotGesture {
    static final String SETTING = "cloyuri_three_finger_screenshot";
    private static final String TAG = "ThreeFingerScreenshot";
    private static final int FINGERS = 3;
    private static final long JOIN_TIMEOUT_MS = 350;
    private static final long SWIPE_TIMEOUT_MS = 900;
    private static final float TRAVEL_DP = 64;
    private static final float MAX_VERTICAL_SPREAD_DP = 150;
    private static final float MAX_TRAVEL_VARIATION_DP = 40;
    private static final float EDGE_GUARD_DP = 24;
    private static final int NONE = 0;
    private static final int STARTED = 1;
    private static final int TRACKING = 2;

    private final Context mContext;
    private final IntPredicate mCanClaim;
    private final IntConsumer mOnScreenshot;
    private final int[] mIds = new int[FINGERS];
    private final float[] mInitialX = new float[FINGERS];
    private final float[] mInitialY = new float[FINGERS];

    // Only configure() is called by the policy handler. All stream state lives on the monitor
    // thread, which never grabs PhoneWindowManager.mLock.
    private Handler mInputHandler;
    private InputMonitor mMonitor;
    private InputEventReceiver mReceiver;
    private int mMonitorUser;
    private int mState = NONE;
    private float mDensity;
    private long mStartTime;

    CloyuriThreeFingerScreenshotGesture(Context context, IntPredicate canClaim,
            IntConsumer onScreenshot) {
        mContext = context;
        mCanClaim = canClaim;
        mOnScreenshot = onScreenshot;
    }

    void configure(int userId, boolean enabled) {
        if (mInputHandler == null) {
            if (!enabled) {
                return;
            }
            final ServiceThread thread = new ServiceThread(TAG, Process.THREAD_PRIORITY_DISPLAY,
                    false /* allowIo */);
            thread.start();
            mInputHandler = new Handler(thread.getLooper());
        }
        mInputHandler.post(() -> configureMonitor(userId, enabled));
    }

    private void configureMonitor(int userId, boolean enabled) {
        if (mMonitor != null && enabled && mMonitorUser == userId) {
            return;
        }
        disposeMonitor();
        if (!enabled) {
            return;
        }
        mMonitorUser = userId;
        try {
            mMonitor = mContext.getSystemService(InputManager.class)
                    .monitorGestureInput(TAG, Display.DEFAULT_DISPLAY);
            mReceiver = new InputEventReceiver(mMonitor.getInputChannel(),
                    mInputHandler.getLooper()) {
                @Override
                public void onInputEvent(InputEvent event) {
                    try {
                        if (event instanceof MotionEvent motion
                                && event.isFromSource(InputDevice.SOURCE_TOUCHSCREEN)) {
                            onTouch(motion);
                        }
                    } finally {
                        finishInputEvent(event, false);
                    }
                }
            };
        } catch (RuntimeException e) {
            Slog.w(TAG, "Unable to start screenshot gesture monitor", e);
            disposeMonitor();
        }
    }

    private void disposeMonitor() {
        mState = NONE;
        if (mReceiver != null) {
            mReceiver.dispose();
            mReceiver = null;
        }
        if (mMonitor != null) {
            mMonitor.dispose();
            mMonitor = null;
        }
    }

    private void onTouch(MotionEvent event) {
        final int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            mState = STARTED;
            return;
        }
        if (mState == NONE) {
            return;
        }
        if (action == MotionEvent.ACTION_CANCEL || action == MotionEvent.ACTION_UP
                || action == MotionEvent.ACTION_POINTER_UP || event.getPointerCount() > FINGERS) {
            mState = NONE;
            return;
        }
        if (mState == STARTED && action == MotionEvent.ACTION_POINTER_DOWN
                && event.getPointerCount() == FINGERS) {
            startTracking(event);
            return;
        }
        if (mState != TRACKING || action != MotionEvent.ACTION_MOVE) {
            return;
        }
        if (event.getPointerCount() != FINGERS
                || event.getEventTime() - mStartTime > SWIPE_TIMEOUT_MS) {
            mState = NONE;
            return;
        }
        float minDy = Float.POSITIVE_INFINITY;
        float maxDy = Float.NEGATIVE_INFINITY;
        for (int i = 0; i < FINGERS; i++) {
            final int index = event.findPointerIndex(mIds[i]);
            if (index < 0) {
                mState = NONE;
                return;
            }
            final float dy = event.getY(index) - mInitialY[i];
            final float dx = Math.abs(event.getX(index) - mInitialX[i]);
            if (dy < -EDGE_GUARD_DP * mDensity
                    || dx > Math.max(EDGE_GUARD_DP * mDensity, dy * .5f)) {
                mState = NONE;
                return;
            }
            minDy = Math.min(minDy, dy);
            maxDy = Math.max(maxDy, dy);
        }
        if (minDy < TRAVEL_DP * mDensity
                || maxDy - minDy > MAX_TRAVEL_VARIATION_DP * mDensity) {
            return;
        }
        mState = NONE; // One claim per stream, only after all three pointers qualify.
        if (!mCanClaim.test(mMonitorUser)) {
            return;
        }
        try {
            // InputDispatcher delivers cancellation to competing app windows. No app-side IPC.
            mMonitor.pilferPointers();
        } catch (RuntimeException e) {
            Slog.w(TAG, "Unable to claim screenshot gesture", e);
            return;
        }
        mOnScreenshot.accept(mMonitorUser);
    }

    private void startTracking(MotionEvent event) {
        mState = NONE;
        if (event.getEventTime() - event.getDownTime() > JOIN_TIMEOUT_MS) {
            return;
        }
        final DisplayMetrics metrics = mContext.getResources().getDisplayMetrics();
        mDensity = metrics.density;
        final float edge = EDGE_GUARD_DP * mDensity;
        float minY = Float.POSITIVE_INFINITY;
        float maxY = Float.NEGATIVE_INFINITY;
        for (int i = 0; i < FINGERS; i++) {
            if (event.getToolType(i) != MotionEvent.TOOL_TYPE_FINGER) {
                return;
            }
            final float x = event.getX(i);
            final float y = event.getY(i);
            if (x < edge || x > metrics.widthPixels - edge || y < edge
                    || y > metrics.heightPixels - TRAVEL_DP * mDensity) {
                return;
            }
            mIds[i] = event.getPointerId(i);
            mInitialX[i] = x;
            mInitialY[i] = y;
            minY = Math.min(minY, y);
            maxY = Math.max(maxY, y);
        }
        if (maxY - minY <= MAX_VERTICAL_SPREAD_DP * mDensity) {
            mStartTime = event.getEventTime();
            mState = TRACKING;
        }
    }
}
