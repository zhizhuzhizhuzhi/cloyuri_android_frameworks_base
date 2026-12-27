// SPDX-License-Identifier: Apache-2.0
package com.android.systemui.qs.composefragment

import android.app.ActivityManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioManager
import android.os.UserHandle
import android.os.UserManager
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.dimensionResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.android.systemui.brightness.domain.model.GammaBrightness
import com.android.systemui.brightness.ui.viewmodel.BrightnessSliderViewModel
import com.android.systemui.brightness.ui.viewmodel.Drag
import com.android.systemui.res.R
import com.android.systemui.util.policy.PolicyRestriction
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

/** Uses the parent QS scroller, media carousel and tile lifecycle. No nested page gestures. */
@Composable
internal fun ContinuousQuickPanel(
    brightness: BrightnessSliderViewModel,
    showBrightness: Boolean,
    listening: () -> Boolean,
    media: @Composable () -> Unit,
    tiles: @Composable () -> Unit,
) {
    // Keep the carousel footprint stable as playback starts, pauses or ends. The native
    // shade header provides time and date, and the unmodified tile grid owns all spans.
    val active = listening()
    Column(
        verticalArrangement = Arrangement.spacedBy(dimensionResource(R.dimen.qs_tile_margin_vertical))
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().height(196.dp),
            horizontalArrangement =
                Arrangement.spacedBy(dimensionResource(R.dimen.qs_tile_margin_horizontal)),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.weight(1f), contentAlignment = Alignment.Center) { media() }
            if (showBrightness) BrightnessLevel(brightness, active)
            MediaLevel(active)
        }
        tiles()
    }
}

@Composable
private fun BrightnessLevel(viewModel: BrightnessSliderViewModel, active: Boolean) {
    val gamma = viewModel.currentBrightness.value
    val restriction by viewModel.policyRestriction.collectAsStateWithLifecycle(
        initialValue = PolicyRestriction.NoRestriction
    )
    val overridden by viewModel.brightnessOverriddenByWindow.collectAsStateWithLifecycle()
    val auto by viewModel.automaticBrightnessEnabled.collectAsStateWithLifecycle(initialValue = false)
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val min = viewModel.minBrightness.value
    val max = viewModel.maxBrightness.value
    val enabled = active && gamma >= min && max > min
    val policy = restriction
    val value = ((gamma - min).toFloat() / (max - min).coerceAtLeast(1)).coerceIn(0f, 1f)
    Column(Modifier.width(52.dp).fillMaxHeight(), horizontalAlignment = Alignment.CenterHorizontally) {
        LevelControl(
            value = value,
            label = stringResource(R.string.accessibility_brightness),
            drawable = R.drawable.ic_brightness_full,
            enabled = enabled,
            modifier = Modifier.weight(1f),
        ) { level, finished ->
            if (policy is PolicyRestriction.Restricted) {
                if (finished) viewModel.showPolicyRestrictionDialog(policy)
            } else if (overridden) {
                if (finished) {
                    viewModel.showToast(context, com.android.internal.R.string.brightness_unable_adjust_msg)
                }
            } else {
                val next = GammaBrightness((min + level * (max - min)).roundToInt())
                if (finished) viewModel.emitBrightnessTouchForFalsing()
                scope.launch {
                    viewModel.onDrag(if (finished) Drag.Stopped(next) else Drag.Dragging(next))
                }
            }
        }
        if (viewModel.supportsAutomaticBrightness) {
            IconToggleButton(
                checked = auto,
                onCheckedChange = { on ->
                    if (policy is PolicyRestriction.Restricted) {
                        viewModel.showPolicyRestrictionDialog(policy)
                    } else {
                        scope.launch { viewModel.setAutomaticBrightness(on) }
                    }
                },
                enabled = enabled,
            ) {
                Icon(
                    painterResource(if (auto) R.drawable.ic_qs_brightness_auto_on
                        else R.drawable.ic_qs_brightness_auto_off),
                    stringResource(if (auto) R.string.cloyuri_auto_brightness_on
                        else R.string.cloyuri_auto_brightness_off),
                    tint = if (auto) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun MediaLevel(active: Boolean) {
    val context = LocalContext.current
    val audio = remember(context) { context.getSystemService(AudioManager::class.java) } ?: return
    val users = remember(context) { context.getSystemService(UserManager::class.java) } ?: return
    val music = AudioManager.STREAM_MUSIC
    var level by remember { mutableIntStateOf(0) }
    var min by remember { mutableIntStateOf(0) }
    var max by remember { mutableIntStateOf(1) }
    var adjustable by remember { mutableStateOf(false) }
    DisposableEffect(active, context) {
        fun refresh() {
            min = audio.getStreamMinVolume(music)
            max = audio.getStreamMaxVolume(music)
            level = audio.getStreamVolume(music)
            adjustable = !audio.isVolumeFixed &&
                !users.hasUserRestriction(
                    UserManager.DISALLOW_ADJUST_VOLUME, UserHandle.of(ActivityManager.getCurrentUser())
                )
        }
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (intent.getIntExtra(AudioManager.EXTRA_VOLUME_STREAM_TYPE, music) == music) refresh()
            }
        }
        if (active) {
            context.registerReceiver(receiver, IntentFilter(AudioManager.VOLUME_CHANGED_ACTION),
                Context.RECEIVER_NOT_EXPORTED)
            refresh()
        }
        onDispose { if (active) context.unregisterReceiver(receiver) }
    }
    LevelControl(
        value = ((level - min).toFloat() / (max - min).coerceAtLeast(1)).coerceIn(0f, 1f),
        label = stringResource(R.string.cloyuri_qs_media_level),
        drawable = if (level == min) R.drawable.ic_volume_media_mute else R.drawable.ic_volume_media,
        enabled = active && adjustable && max > min,
        modifier = Modifier.width(52.dp).fillMaxHeight(),
    ) { next, finished ->
        val index = (min + next * (max - min)).roundToInt()
        try {
            if (index != level) audio.setStreamVolume(music, index, 0)
            level = if (finished) audio.getStreamVolume(music) else index
        } catch (_: SecurityException) {
            adjustable = false
        }
    }
}

@Composable
private fun LevelControl(
    value: Float,
    label: String,
    drawable: Int,
    enabled: Boolean,
    modifier: Modifier,
    onValue: (Float, Boolean) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    var moving by remember { mutableStateOf(false) }
    var drag by remember { mutableFloatStateOf(value) }
    val currentAction by rememberUpdatedState(onValue)
    val level = if (moving) drag else value
    Box(
        modifier.fillMaxWidth().clip(RoundedCornerShape(28.dp))
            .background(colors.surfaceContainerHigh)
            .semantics {
                contentDescription = label
                progressBarRangeInfo = ProgressBarRangeInfo(level, 0f..1f)
                if (enabled) {
                    setProgress { currentAction(it.coerceIn(0f, 1f), true); true }
                } else disabled()
            }
            .pointerInput(enabled) {
                if (!enabled) return@pointerInput
                awaitEachGesture {
                    val down = awaitFirstDown()
                    down.consume()
                    fun fraction(y: Float) = (1f - y / size.height.coerceAtLeast(1)).coerceIn(0f, 1f)
                    moving = true
                    drag = fraction(down.position.y)
                    try {
                        while (true) {
                            val pointer = awaitPointerEvent().changes.firstOrNull { it.id == down.id }
                                ?: break
                            if (pointer.isConsumed) break
                            pointer.consume()
                            drag = fraction(pointer.position.y)
                            if (!pointer.pressed) break
                            currentAction(drag, false)
                        }
                    } finally {
                        moving = false
                        currentAction(drag, true)
                    }
                }
            },
        contentAlignment = Alignment.BottomCenter,
    ) {
        Box(
            Modifier.fillMaxHeight(level).fillMaxWidth()
                .clip(RoundedCornerShape(topStart = 12.dp, topEnd = 12.dp))
                .background(if (enabled) colors.primary else colors.outline)
        ) {
            if (level > .24f) {
                Spacer(Modifier.align(Alignment.TopCenter).padding(top = 8.dp)
                    .size(18.dp, 3.dp).background(colors.onPrimary, RoundedCornerShape(3.dp)))
            }
        }
        Icon(
            painterResource(drawable), contentDescription = null,
            modifier = Modifier.padding(bottom = 14.dp).size(22.dp),
            tint = if (level > .2f) colors.onPrimary else colors.onSurface,
        )
    }
}
