// SPDX-License-Identifier: Apache-2.0
package com.android.systemui.statusbar.policy

import android.content.Context
import android.graphics.Typeface
import android.util.TypedValue
import android.view.Gravity
import android.widget.FrameLayout
import android.widget.TextView
import androidx.core.view.isVisible
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.android.systemui.dagger.SysUISingleton
import com.android.systemui.lifecycle.repeatWhenAttached
import com.android.systemui.res.R
import com.android.systemui.shared.settings.data.repository.SecureSettingsRepository
import com.android.systemui.statusbar.StatusBarIconView
import com.android.systemui.statusbar.StatusBarIconView.STATE_HIDDEN
import com.android.systemui.statusbar.phone.ui.StatusBarIconController
import com.android.systemui.statusbar.pipeline.icons.shared.model.BindableIcon
import com.android.systemui.statusbar.pipeline.icons.shared.model.ModernStatusBarViewCreator
import com.android.systemui.statusbar.pipeline.shared.ui.binder.ModernStatusBarViewBinding
import com.android.systemui.statusbar.pipeline.shared.ui.binder.ModernStatusBarViewVisibilityHelper
import com.android.systemui.statusbar.pipeline.shared.ui.view.ModernStatusBarView
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map

@SysUISingleton
class NetworkSpeedIcon(val text: Flow<String>) : BindableIcon {
    @Inject
    constructor(context: Context, settings: SecureSettingsRepository) : this(
        settings.stringSetting(StatusBarIconController.ICON_HIDE_LIST)
            .map { SLOT !in StatusBarIconController.getIconHideList(context, it) }
            .distinctUntilChanged()
            .flatMapLatest { enabled ->
                if (enabled) visibleText(context, settings) else flowOf("")
            }
            .distinctUntilChanged()
    )

    override val slot = SLOT
    override val shouldBindIcon = true
    override val initializer = ModernStatusBarViewCreator { context ->
        val view = ModernStatusBarView(context, null)
        val label = NetworkSpeedTextView(context)
        view.addView(
            label,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER,
            ),
        )
        view.initView(slot) {
            val dot = view.requireViewById<StatusBarIconView>(R.id.status_bar_dot)
            object : ModernStatusBarViewBinding {
                private var collecting = false

                init {
                    onVisibilityStateChanged(STATE_HIDDEN)
                    view.isVisible = false
                    view.repeatWhenAttached {
                        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                            collecting = true
                            try {
                                text.collect { value ->
                                    label.text = value
                                    view.isVisible = value.isNotEmpty()
                                }
                            } finally {
                                collecting = false
                            }
                        }
                    }
                }

                override fun getShouldIconBeVisible() = label.text.isNotEmpty()

                override fun onVisibilityStateChanged(state: Int) {
                    ModernStatusBarViewVisibilityHelper.setVisibilityState(state, label, dot)
                }

                override fun onIconTintChanged(newTint: Int, contrastTint: Int) {
                    label.setTextColor(newTint)
                }

                override fun onDecorTintChanged(newTint: Int) {
                    dot.setDecorColor(newTint)
                }

                override fun isCollecting() = collecting
            }
        }
        view
    }

    companion object {
        private const val SLOT = "network_speed"
        private const val HIDE_WHEN_IDLE = "cloyuri_network_speed_hide_when_idle"
        private const val HIDE_THRESHOLD = "cloyuri_network_speed_hide_threshold"
        private const val DEFAULT_THRESHOLD = 1
        private const val MAX_THRESHOLD = 10

        private fun visibleText(
            context: Context,
            settings: SecureSettingsRepository,
        ): Flow<String> {
            // A visibility change starts a fresh measurement, not a re-filter of
            // the last rate produced while the icon was hidden.
            return combine(
                settings.boolSetting(HIDE_WHEN_IDLE),
                settings.intSetting(HIDE_THRESHOLD, DEFAULT_THRESHOLD),
            ) { hideWhenIdle, setting ->
                if (hideWhenIdle) {
                    setting.coerceIn(DEFAULT_THRESHOLD, MAX_THRESHOLD) *
                        NetworkSpeedSampler.BYTES_PER_KILOBYTE
                } else {
                    0
                }
            }.distinctUntilChanged().flatMapLatest { threshold ->
                callbackFlow<String> {
                    val sampler = NetworkSpeedSampler.get(context)
                    val listener = NetworkSpeedSampler.Listener { label, speed ->
                        trySend(if (speed < threshold) "" else label)
                    }
                    sampler.addListener(listener)
                    awaitClose { sampler.removeListener(listener) }
                }.flowOn(Dispatchers.Main.immediate)
            }
        }
    }
}

/** The status bar uses the same two-line readout in both rendering paths. */
class NetworkSpeedTextView(context: Context) : TextView(context) {
    init {
        gravity = Gravity.CENTER
        includeFontPadding = false
        maxLines = 2
        setTextSize(TypedValue.COMPLEX_UNIT_DIP, 8f)
        setTypeface(Typeface.DEFAULT, Typeface.BOLD)
        fontFeatureSettings = "tnum"
        width = resources.getDimensionPixelSize(R.dimen.status_bar_icon_size)
    }
}
