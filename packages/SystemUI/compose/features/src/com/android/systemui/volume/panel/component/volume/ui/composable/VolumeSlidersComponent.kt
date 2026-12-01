/*
 * Copyright (C) 2024 The Android Open Source Project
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

package com.android.systemui.volume.panel.component.volume.ui.composable

import android.content.Context
import android.database.ContentObserver
import android.media.AudioManager
import android.media.AudioPlaybackConfiguration
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.UserHandle
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.android.compose.PlatformSliderDefaults
import com.android.systemui.volume.panel.component.volume.slider.ui.viewmodel.SliderViewModel
import com.android.systemui.volume.panel.component.volume.ui.viewmodel.AudioVolumeComponentViewModel
import com.android.systemui.volume.panel.component.volume.ui.viewmodel.SlidersExpandableViewModel
import com.android.systemui.volume.panel.ui.composable.ComposeVolumePanelUiComponent
import com.android.systemui.volume.panel.ui.composable.VolumePanelComposeScope
import com.android.systemui.volume.panel.ui.composable.isPortrait
import javax.inject.Inject
import kotlin.math.roundToInt
import org.json.JSONObject

class VolumeSlidersComponent
@Inject
constructor(
    private val viewModel: AudioVolumeComponentViewModel,
) : ComposeVolumePanelUiComponent {

    @Composable
    override fun VolumePanelComposeScope.Content(modifier: Modifier) {
        val sliderViewModels: List<SliderViewModel> by
            viewModel.sliderViewModels.collectAsStateWithLifecycle()
        if (sliderViewModels.isEmpty()) {
            return
        }
        Column(modifier = modifier.fillMaxWidth()) {
            if (isLargeScreen) {
                GridVolumeSliders(
                    viewModels = sliderViewModels,
                    sliderColors = PlatformSliderDefaults.defaultPlatformSliderColors(),
                    modifier = Modifier.fillMaxWidth(),
                )
            } else {
                val expandableViewModel: SlidersExpandableViewModel by
                    viewModel
                        .isExpandable(isPortrait)
                        .collectAsStateWithLifecycle(SlidersExpandableViewModel.Unavailable)
                if (expandableViewModel is SlidersExpandableViewModel.Unavailable) {
                    return
                }
                val isExpanded =
                    (expandableViewModel as? SlidersExpandableViewModel.Expandable)?.isExpanded
                        ?: true
                ColumnVolumeSliders(
                    viewModels = sliderViewModels,
                    isExpanded = isExpanded,
                    onExpandedChanged = viewModel::onExpandedChanged,
                    sliderColors = PlatformSliderDefaults.defaultPlatformSliderColors(),
                    isExpandable = expandableViewModel is SlidersExpandableViewModel.Expandable,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            CloyuriActiveAppVolumeSliders()
        }
    }
}

private const val CLOYURI_APP_VOLUMES_KEY = "cloyuri_app_volumes"

private data class CloyuriActiveAppVolume(
    val packageName: String,
    val label: String,
    val percent: Int,
)

@Composable
private fun CloyuriActiveAppVolumeSliders() {
    val context = LocalContext.current
    var apps by remember { mutableStateOf(loadActiveAppVolumes(context)) }

    DisposableEffect(context) {
        val mainHandler = Handler(Looper.getMainLooper())
        val audioManager = context.getSystemService(AudioManager::class.java)
        val refresh = { apps = loadActiveAppVolumes(context) }

        val playbackCallback =
            object : AudioManager.AudioPlaybackCallback() {
                override fun onPlaybackConfigChanged(configs: List<AudioPlaybackConfiguration>) {
                    refresh()
                }
            }
        val observer =
            object : ContentObserver(mainHandler) {
                override fun onChange(selfChange: Boolean) {
                    refresh()
                }
            }

        audioManager?.registerAudioPlaybackCallback(playbackCallback, mainHandler)
        context.contentResolver.registerContentObserver(
            Settings.Global.getUriFor(CLOYURI_APP_VOLUMES_KEY),
            false,
            observer,
        )
        refresh()

        onDispose {
            audioManager?.unregisterAudioPlaybackCallback(playbackCallback)
            context.contentResolver.unregisterContentObserver(observer)
        }
    }

    if (apps.isEmpty()) return

    Column(
        modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        HorizontalDivider(modifier = Modifier.padding(bottom = 4.dp))
        apps.forEach { app ->
            var sliderValue by remember(app.packageName, app.percent) {
                mutableStateOf(app.percent.toFloat())
            }
            Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = app.label,
                        style = MaterialTheme.typography.titleSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f).padding(end = 8.dp),
                    )
                    Text(
                        text = "${sliderValue.roundToInt()}%",
                        style = MaterialTheme.typography.labelMedium,
                    )
                }
                Slider(
                    value = sliderValue,
                    onValueChange = { next ->
                        sliderValue = next
                        writeCloyuriAppVolume(context, app.packageName, next.roundToInt())
                    },
                    valueRange = 0f..100f,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

private fun loadActiveAppVolumes(context: Context): List<CloyuriActiveAppVolume> {
    val audioManager = context.getSystemService(AudioManager::class.java) ?: return emptyList()
    val pm = context.packageManager
    val saved = readCloyuriAppVolumes(context)
    val seen = LinkedHashMap<String, CloyuriActiveAppVolume>()
    val configs =
        try {
            audioManager.activePlaybackConfigurations
        } catch (_: Exception) {
            emptyList()
        }
    for (apc in configs) {
        if (UserHandle.getAppId(apc.clientUid) < Process.FIRST_APPLICATION_UID) continue
        val pkgs = pm.getPackagesForUid(apc.clientUid) ?: continue
        val pkg = pkgs.firstOrNull() ?: continue
        if (seen.containsKey(pkg)) continue
        val label =
            try {
                pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
            } catch (_: Exception) {
                pkg
            }
        seen[pkg] = CloyuriActiveAppVolume(pkg, label, saved[pkg] ?: 100)
    }
    return seen.values.toList()
}

private fun readCloyuriAppVolumes(context: Context): Map<String, Int> {
    val raw = Settings.Global.getString(context.contentResolver, CLOYURI_APP_VOLUMES_KEY)
    if (raw.isNullOrEmpty()) return emptyMap()
    val map = HashMap<String, Int>()
    try {
        val obj = JSONObject(raw)
        val keys = obj.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            map[k] = obj.optInt(k, 100).coerceIn(0, 100)
        }
    } catch (_: Exception) {
    }
    return map
}

private fun writeCloyuriAppVolume(context: Context, packageName: String, percent: Int) {
    val clamped = percent.coerceIn(0, 100)
    val raw = Settings.Global.getString(context.contentResolver, CLOYURI_APP_VOLUMES_KEY)
    val obj =
        try {
            if (raw.isNullOrEmpty()) JSONObject() else JSONObject(raw)
        } catch (_: Exception) {
            JSONObject()
        }
    if (clamped >= 100) {
        obj.remove(packageName)
    } else {
        obj.put(packageName, clamped)
    }
    try {
        Settings.Global.putString(
            context.contentResolver,
            CLOYURI_APP_VOLUMES_KEY,
            if (obj.length() == 0) "" else obj.toString(),
        )
    } catch (_: Exception) {
    }
}
