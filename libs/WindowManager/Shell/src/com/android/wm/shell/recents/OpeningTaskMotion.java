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

package com.android.wm.shell.recents;

import android.graphics.Rect;
import android.graphics.RectF;
import android.os.Binder;
import android.os.Bundle;
import android.os.SystemClock;
import android.view.Choreographer;
import android.view.SurfaceControl;
import android.window.ITransactionReadyCallback;

import com.android.wm.shell.shared.OpeningTaskFrame;

/** Carries the opening task's velocity until Launcher submits the first gesture transform. */
final class OpeningTaskMotion extends ITransactionReadyCallback.Stub
        implements Choreographer.FrameCallback {
    private final Choreographer mChoreographer = Choreographer.getInstance();
    private final SurfaceControl mLeash;
    private final RectF mSource;
    private final RectF mBase;
    private final RectF mPrevious;
    private final RectF mNext = new RectF();
    private final Rect mCrop = new Rect();
    private final OpeningTaskFrame mFrame;
    private final SurfaceControl.Transaction mTransaction = new SurfaceControl.Transaction();
    private long mStartMs;
    private boolean mRetired;

    OpeningTaskMotion(SurfaceControl leash, RectF source, RectF base, RectF previous,
            OpeningTaskFrame frame, long startMs) {
        mStartMs = startMs;
        mLeash = leash;
        mSource = new RectF(source);
        mBase = new RectF(base);
        mPrevious = previous;
        mFrame = frame;
    }

    void start(Bundle opening) {
        if (mStartMs < 0) mStartMs = SystemClock.uptimeMillis();
        opening.putLong(OpeningTaskFrame.MOTION_START, mStartMs);
        opening.putBinder(OpeningTaskFrame.FIRST_FRAME, asBinder());
        mChoreographer.postFrameCallback(this);
    }

    @Override
    public synchronized void doFrame(long frameTimeNanos) {
        if (mRetired || !mLeash.isValid()) return;
        long ageMs = Math.max(0L, frameTimeNanos / 1_000_000L - mStartMs);
        boolean settled = ageMs >= 8 * OpeningTaskFrame.MOMENTUM_DECAY_MS;
        mFrame.evaluateBounds(mBase, mPrevious, ageMs, mNext);
        if (!mNext.isEmpty()) {
            applyBounds(mTransaction, mLeash, mSource, mNext, mFrame, mCrop);
            mTransaction.setAlpha(mLeash, mFrame.alphaAt(ageMs));
            mTransaction.setFrameTimelineVsync(mChoreographer.getVsyncId()).apply();
        }
        if (!settled) mChoreographer.postFrameCallback(this);
    }

    static void applyBounds(SurfaceControl.Transaction t, SurfaceControl leash, RectF source,
            RectF bounds, OpeningTaskFrame frame, Rect crop) {
        float scale = OpeningTaskFrame.fitSource(source, bounds, crop);
        t.setScale(leash, scale, scale)
                .setPosition(leash, bounds.left - crop.left * scale, bounds.top - crop.top * scale)
                .setWindowCrop(leash, crop)
                .setCornerRadius(leash, frame.radius() / scale)
                .setAlpha(leash, frame.alpha());
    }

    @Override
    public synchronized void onTransactionReady(SurfaceControl.Transaction first) {
        if (first == null) return;
        try {
            if (mRetired) return;
            first.sanitize(Binder.getCallingPid(), Binder.getCallingUid());
            stop();
            first.apply();
        } finally {
            first.close();
        }
    }

    synchronized void stop() {
        if (mRetired) return;
        mRetired = true;
        mChoreographer.removeFrameCallback(this);
        mTransaction.close();
    }
}
