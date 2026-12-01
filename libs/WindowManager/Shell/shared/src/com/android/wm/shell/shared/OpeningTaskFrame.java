/*
 * Copyright (C) 2023 The Android Open Source Project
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

package com.android.wm.shell.shared;

import android.graphics.Matrix;
import android.graphics.Rect;
import android.graphics.RectF;
import android.os.Bundle;
import android.os.SystemClock;
import android.util.RotationUtils;

import androidx.annotation.Nullable;

/** A fullscreen app's last icon-launch frame, carried into the next recents transition. */
public record OpeningTaskFrame(
        int taskId, RectF bounds, int rotation, int displayWidth, int displayHeight,
        float alpha, float radius, long sampledAt, @Nullable RectF previousBounds,
        int sampleIntervalMs, @Nullable RectF sourceCrop) {
    public OpeningTaskFrame(int taskId, RectF bounds, int rotation, int displayWidth, int displayHeight,
            float alpha, float radius, long sampledAt, @Nullable RectF previousBounds, int sampleIntervalMs) {
        this(taskId, bounds, rotation, displayWidth, displayHeight, alpha, radius, sampledAt,
                previousBounds, sampleIntervalMs, null);
    }

    public static final String EXTRA =
            "com.android.wm.shell.extra.RECENTS_OPENING_TASK_FRAME";
    public static final String SUBSCRIBE = "subscribeOpeningFrames";
    public static final String FINAL_SAMPLE = "finalOpeningSample";
    public static final String RECEIVER = "openingFrameReceiver";

    public static final String CONTINUE_MOTION = "continueOpeningMotion";
    public static final String MOTION_START = "openingMotionStart";
    public static final String FIRST_FRAME = "openingMotionFirstFrame";
    public static final float MOMENTUM_DECAY_MS = 24f;

    /** Displacement in sample intervals for critically damped motion starting at zero offset. */
    public float momentumWeight(long elapsedMs) {
        if (sampleIntervalMs <= 0 || elapsedMs <= 0) return 0f;
        return elapsedMs * (float) Math.exp(-elapsedMs / MOMENTUM_DECAY_MS) / sampleIntervalMs;
    }

    public static final String RETIRE_OPENING = "retireOpeningMotion";

    public void evaluateBounds(RectF base, RectF previous, long ageMs, RectF result) {
        float k = momentumWeight(ageMs);
        result.set(base.left + k * (base.left - previous.left),
                base.top + k * (base.top - previous.top),
                base.right + k * (base.right - previous.right),
                base.bottom + k * (base.bottom - previous.bottom));
        if (result.isEmpty()) result.set(base);
    }

    /** Step response paired with the outgoing velocity's critically damped displacement. */
    public static float gestureResponse(long elapsedMs) {
        float age = Math.max(0, elapsedMs) / MOMENTUM_DECAY_MS;
        return 1f - (1f + age) * (float) Math.exp(-age);
    }

    public float alphaAt(long elapsedMs) {
        float age = Math.max(0, elapsedMs) / MOMENTUM_DECAY_MS;
        return 1f + (alpha - 1f) * (1f + age) * (float) Math.exp(-age);
    }

    private static final long MAX_AGE_MS = 300;

    public boolean isRecent() {
        long age = SystemClock.uptimeMillis() - sampledAt;
        return age >= 0 && age <= MAX_AGE_MS;
    }

    /** Fits the sampled source viewport uniformly, preserving its original center in the buffer. */
    public static float fitSource(RectF source, RectF destination, Rect crop) {
        float scale = Math.max(destination.width() / source.width(),
                destination.height() / source.height());
        int width = Math.max(1, Math.round(destination.width() / scale));
        int height = Math.max(1, Math.round(destination.height() / scale));
        int left = Math.round(source.centerX() - width * .5f);
        int top = Math.round(source.centerY() - height * .5f);
        crop.set(left, top, left + width, top + height);
        return scale;
    }

    /** Portion of the app buffer shown by the opening producer, in task-local pixels. */
    @Nullable
    public RectF sourceCropInRotation(int targetRotation) {
        return sourceCrop == null ? null : mapBounds(sourceCrop, targetRotation);
    }

    public RectF boundsInRotation(int targetRotation) {
        return mapBounds(bounds, targetRotation);
    }

    @Nullable
    public RectF previousBoundsInRotation(int targetRotation) {
        return previousBounds == null ? null : mapBounds(previousBounds, targetRotation);
    }

    private RectF mapBounds(RectF source, int targetRotation) {
        RectF result = new RectF(source);
        if (targetRotation >= 0 && targetRotation <= 3 && rotation != targetRotation) {
            Matrix transform = new Matrix();
            RotationUtils.transformPhysicalToLogicalCoordinates(
                    RotationUtils.deltaRotation(rotation, targetRotation),
                    displayWidth, displayHeight, transform);
            transform.mapRect(result);
        }
        return result;
    }

    public Bundle toBundle() {
        Bundle bundle = new Bundle(10);
        bundle.putInt("task", taskId);
        bundle.putParcelable("bounds", bounds);
        if (sourceCrop != null) bundle.putParcelable("sourceCrop", sourceCrop);
        bundle.putInt("rotation", rotation);
        bundle.putInt("width", displayWidth);
        bundle.putInt("height", displayHeight);
        bundle.putFloat("alpha", alpha);
        bundle.putFloat("radius", radius);
        bundle.putLong("sampledAt", sampledAt);
        if (previousBounds != null) {
            bundle.putParcelable("previousBounds", previousBounds);
            bundle.putInt("sampleIntervalMs", sampleIntervalMs);
        }
        return bundle;
    }

    @Nullable
    public static OpeningTaskFrame fromBundle(@Nullable Bundle bundle) {
        if (bundle == null) {
            return null;
        }
        int task = bundle.getInt("task", -1);
        RectF bounds = bundle.getParcelable("bounds", RectF.class);
        int rotation = bundle.getInt("rotation", -1);
        int width = bundle.getInt("width");
        int height = bundle.getInt("height");
        float alpha = bundle.getFloat("alpha", 1f);
        float radius = bundle.getFloat("radius");
        long sampledAt = bundle.getLong("sampledAt");
        if (task < 0 || rotation < 0 || rotation > 3 || width <= 0 || height <= 0
                || bounds == null || !(bounds.width() >= 1f && bounds.height() >= 1f)
                || !(bounds.left >= -width && bounds.right <= 2f * width
                        && bounds.top >= -height && bounds.bottom <= 2f * height)
                || !(alpha >= 0f && alpha <= 1f) || !(radius >= 0f && radius <= width)) {
            return null;
        }
        RectF previous = bundle.getParcelable("previousBounds", RectF.class);
        int interval = bundle.getInt("sampleIntervalMs");
        if (interval <= 0 || interval > 64 || previous == null
                || !(previous.left >= -width && previous.right <= 2f * width
                        && previous.top >= -height && previous.bottom <= 2f * height
                        && previous.width() >= 1f && previous.height() >= 1f)) {
            previous = null;
            interval = 0;
        }
        RectF crop = bundle.getParcelable("sourceCrop", RectF.class);
        if (crop != null && !(crop.width() >= 1 && crop.height() >= 1
                && crop.left >= -width && crop.right <= 2f * width
                && crop.top >= -height && crop.bottom <= 2f * height)) crop = null;
        return new OpeningTaskFrame(task, bounds, rotation, width, height, alpha, radius,
                sampledAt, previous, interval, crop);
    }
}
