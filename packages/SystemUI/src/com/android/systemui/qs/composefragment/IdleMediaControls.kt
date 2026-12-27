// SPDX-License-Identifier: Apache-2.0
package com.android.systemui.qs.composefragment

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioManager
import android.media.session.MediaSessionManager
import android.os.UserHandle
import android.view.KeyEvent
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.android.systemui.plugins.ActivityStarter
import com.android.systemui.res.R
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Keeps controls in the native carousel's slot when SystemUI has no media card. Never reads
 * or saves a song history. If Android remembers a target, let it route real media keys.
 */
@Composable
internal fun IdleMediaControls(
    active: Boolean,
    user: UserHandle,
    activityStarter: ActivityStarter,
    backgroundDispatcher: CoroutineDispatcher,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val audio = remember(context) { context.getSystemService(AudioManager::class.java) }
    val sessions = remember(context) { context.getSystemService(MediaSessionManager::class.java) }
    var routed by remember(user, active) { mutableStateOf(false) }
    DisposableEffect(sessions, user, active) {
        val listener =
            MediaSessionManager.OnMediaKeyEventSessionChangedListener { packageName, token ->
                routed = token != null || packageName.isNotBlank()
            }
        if (active) sessions?.addOnMediaKeyEventSessionChangedListener(context.mainExecutor, listener)
        onDispose { if (active) sessions?.removeOnMediaKeyEventSessionChangedListener(listener) }
    }

    val canSkip = active && routed && audio != null
    val openPlayer: () -> Unit = {
        scope.launch {
            val intent = withContext(backgroundDispatcher) { musicApp(context, user) }
            if (intent != null) {
                activityStarter.postStartActivityDismissingKeyguard(intent, 0, null, null, user)
            } else {
                Toast.makeText(context, R.string.cloyuri_qs_no_music_app, Toast.LENGTH_SHORT).show()
            }
        }
    }
    val colors = MaterialTheme.colorScheme
    Column(
        modifier =
            Modifier.fillMaxSize()
                .clip(RoundedCornerShape(28.dp))
                .background(colors.surfaceContainerHigh)
                .padding(horizontal = 6.dp, vertical = 12.dp),
    ) {
        Column(
            modifier =
                Modifier.weight(1f)
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(18.dp))
                    .clickable(enabled = active, role = Role.Button, onClick = openPlayer)
                    .padding(horizontal = 10.dp),
            verticalArrangement = Arrangement.Center,
        ) {
            Icon(
                painter = painterResource(R.drawable.ic_music_note),
                contentDescription = null,
                modifier = Modifier.size(26.dp),
                tint = colors.primary,
            )
            Spacer(Modifier.size(7.dp))
            Text(
                stringResource(if (canSkip) R.string.cloyuri_qs_music else R.string.cloyuri_qs_not_playing),
                style = MaterialTheme.typography.titleMedium,
                color = colors.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                stringResource(R.string.cloyuri_qs_open_music),
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceEvenly,
        ) {
            IconButton(
                enabled = canSkip,
                onClick = { audio?.sendMediaButton(KeyEvent.KEYCODE_MEDIA_PREVIOUS) },
            ) {
                Icon(
                    painterResource(R.drawable.ic_media_prev),
                    stringResource(R.string.controls_media_button_prev),
                    modifier = Modifier.size(18.dp),
                )
            }
            FilledIconButton(
                enabled = active,
                onClick = {
                    if (canSkip) audio?.sendMediaButton(KeyEvent.KEYCODE_MEDIA_PLAY)
                    else openPlayer()
                },
                modifier = Modifier.size(52.dp),
            ) {
                Icon(
                    painterResource(android.R.drawable.ic_media_play),
                    stringResource(R.string.controls_media_button_play),
                    modifier = Modifier.size(28.dp),
                )
            }
            IconButton(
                enabled = canSkip,
                onClick = { audio?.sendMediaButton(KeyEvent.KEYCODE_MEDIA_NEXT) },
            ) {
                Icon(
                    painterResource(R.drawable.ic_media_next),
                    stringResource(R.string.controls_media_button_next),
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}

private fun AudioManager.sendMediaButton(key: Int) {
    val down = KeyEvent(KeyEvent.ACTION_DOWN, key)
    dispatchMediaKeyEvent(down)
    dispatchMediaKeyEvent(KeyEvent.changeAction(down, KeyEvent.ACTION_UP))
}

private fun musicApp(context: Context, user: UserHandle): Intent? {
    val open = Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, Intent.CATEGORY_APP_MUSIC)
    return open.takeIf {
        context.packageManager.resolveActivityAsUser(
            it, PackageManager.MATCH_DEFAULT_ONLY, user.identifier
        ) != null
    }
}
