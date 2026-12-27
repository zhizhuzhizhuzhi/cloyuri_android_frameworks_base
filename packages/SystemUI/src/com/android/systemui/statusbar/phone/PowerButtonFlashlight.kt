// SPDX-License-Identifier: Apache-2.0
package com.android.systemui.statusbar.phone

import android.app.ActivityManager
import com.android.systemui.flashlight.domain.interactor.FlashlightInteractor
import com.android.systemui.flashlight.flags.FlashlightStrength
import com.android.systemui.statusbar.policy.FlashlightController
import dagger.Lazy
import javax.inject.Inject

/** Follow the QS backend selection and leave a busy camera alone. */
class PowerButtonFlashlight @Inject constructor(
    private val controller: Lazy<FlashlightController>,
    private val interactor: Lazy<FlashlightInteractor>,
) {
    fun toggle() {
        if (ActivityManager.isUserAMonkey()) return
        if (FlashlightStrength.isEnabled) {
            interactor.get().toggle()
        } else {
            val flashlight = controller.get()
            if (flashlight.isAvailable) flashlight.setFlashlight(!flashlight.isEnabled)
        }
    }
}
