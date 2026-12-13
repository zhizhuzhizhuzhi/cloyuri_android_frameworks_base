/*
 * Copyright (C) 2017 The Android Open Source Project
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
 * limitations under the License
 */

package com.android.systemui.doze;

import android.app.AlarmManager;
import android.os.Handler;

import com.android.systemui.dagger.qualifiers.Main;
import com.android.systemui.doze.dagger.DozeScope;
import com.android.systemui.util.AlarmTimeout;

import javax.inject.Inject;

/**
 * Schedules the proximity pause and the optional per-session AOD timeout.
 */
@DozeScope
public class DozePauser implements DozeMachine.Part {
    public static final String TAG = DozePauser.class.getSimpleName();
    private final AlarmTimeout mPauseTimeout;
    private final AlarmTimeout mAlwaysOnTimeout;
    private DozeMachine mMachine;
    private final AlwaysOnDisplayPolicy mPolicy;

    @Inject
    public DozePauser(@Main Handler handler, AlarmManager alarmManager,
            AlwaysOnDisplayPolicy policy) {
        mPauseTimeout = new AlarmTimeout(alarmManager, this::onTimeout, TAG, handler);
        mAlwaysOnTimeout = new AlarmTimeout(alarmManager, this::onAlwaysOnTimeout,
                "DozePauser#alwaysOnTimeout", handler);
        mPolicy = policy;
    }

    @Override
    public void setDozeMachine(DozeMachine dozeMachine) {
        mMachine = dozeMachine;
    }

    @Override
    public void transitionTo(DozeMachine.State oldState, DozeMachine.State newState) {
        if (newState == DozeMachine.State.FINISH) {
            mAlwaysOnTimeout.cancel();
        } else if (newState.isUndockedAlwaysOn() && !mAlwaysOnTimeout.isScheduled()) {
            int timeout = mPolicy.getAlwaysOnTimeoutMs();
            if (timeout > 0) {
                mAlwaysOnTimeout.schedule(timeout, AlarmTimeout.MODE_IGNORE_IF_SCHEDULED);
            }
        }

        switch (newState) {
            case DOZE_AOD_PAUSING:
                mPauseTimeout.schedule(mPolicy.proxScreenOffDelayMs,
                        AlarmTimeout.MODE_IGNORE_IF_SCHEDULED);
                break;
            default:
                mPauseTimeout.cancel();
                break;
        }
    }

    @Override
    public void destroy() {
        mAlwaysOnTimeout.cancel();
        mPauseTimeout.cancel();
    }

    private void onAlwaysOnTimeout() {
        mMachine.expireAlwaysOnDisplay();
    }

    private void onTimeout() {
        mMachine.requestState(DozeMachine.State.DOZE_AOD_PAUSED);
    }
}
