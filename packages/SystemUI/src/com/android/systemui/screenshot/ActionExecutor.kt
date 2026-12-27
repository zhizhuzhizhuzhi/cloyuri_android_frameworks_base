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

package com.android.systemui.screenshot

import android.app.ActivityOptions
import android.app.BroadcastOptions
import android.app.ExitTransitionCoordinator
import android.app.ExitTransitionCoordinator.ExitTransitionCallbacks
import android.app.PendingIntent
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentProvider
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.PersistableBundle
import android.os.UserHandle
import android.provider.MediaStore
import android.util.Log
import android.util.Pair
import android.view.Window
import android.widget.Toast
import com.android.app.tracing.coroutines.launchTraced as launch
import com.android.internal.app.ChooserActivity
import com.android.systemui.clipboardoverlay.ClipboardListener.EXTRA_SUPPRESS_OVERLAY
import com.android.systemui.dagger.qualifiers.Application
import com.android.systemui.dagger.qualifiers.Background
import com.android.systemui.res.R
import com.android.systemui.user.data.repository.UserRepository
import com.android.systemui.user.utils.UserScopedService
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.withContext

class ActionExecutor
@AssistedInject
constructor(
    private val context: Context,
    private val intentExecutor: ActionIntentExecutor,
    private val userRepository: UserRepository,
    private val clipboardManager: UserScopedService<ClipboardManager>,
    @param:Application private val applicationScope: CoroutineScope,
    @param:Background private val backgroundDispatcher: CoroutineDispatcher,
    @Assisted val window: Window,
    @Assisted val viewProxy: ScreenshotShelfViewProxy,
    @Assisted val finishDismiss: () -> Unit,
) {

    var isPendingSharedTransition = false
        private set

    private val currentUserHandle: UserHandle
        get() = userRepository.getSelectedUserInfo().userHandle

    fun startSharedTransition(intent: Intent, user: UserHandle, overrideTransition: Boolean) {
        isPendingSharedTransition = true
        viewProxy.fadeForSharedTransition()
        val windowTransition = createWindowTransition()
        applicationScope.launch("$TAG#launchIntentAsync") {
            intentExecutor.launchIntent(
                intent,
                user,
                overrideTransition,
                windowTransition.first,
                windowTransition.second,
            )
        }
    }

    fun sendPendingIntent(pendingIntent: PendingIntent) {
        try {
            val options = BroadcastOptions.makeBasic()
            options.setInteractive(true)
            options.setPendingIntentBackgroundActivityStartMode(
                ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED
            )
            pendingIntent.send(options.toBundle())
            viewProxy.requestDismissal(null)
        } catch (e: PendingIntent.CanceledException) {
            Log.e(TAG, "Intent cancelled", e)
        }
    }

    fun deleteScreenshot(uri: Uri, user: UserHandle) {
        // ImageExporter may include a profile ID. Never accept a collection, a different
        // profile, or a URI carrying provider-specific arguments.
        val owner = user.identifier
        if (owner < 0 || ContentProvider.getUserIdFromUri(uri, owner) != owner) return
        val item = ContentProvider.getUriWithoutUserId(uri)
        val id = item.lastPathSegment?.toLongOrNull() ?: return
        if (id <= 0 || item != Uri.withAppendedPath(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                id.toString(),
            )
        ) return

        viewProxy.requestDismissal(null)
        applicationScope.launch {
            val deleted = withContext(backgroundDispatcher) {
                try {
                    val ownedUri = ContentProvider.maybeAddUserId(item, owner)
                    context.contentResolver.delete(ownedUri, null, null) == 1
                } catch (e: RuntimeException) {
                    Log.w(TAG, "Could not delete screenshot", e)
                    false
                }
            }
            if (!deleted) {
                Toast.makeText(context, R.string.cloyuri_screenshot_delete_failed, Toast.LENGTH_SHORT)
                    .show()
            }
        }
    }

    // TODO(b/458072887): Fix the image data being pasteable as text when right-clicking.
    // Copying the screenshot to clipboard avoids the Clipboard overlay UI.
    fun copyScreenshotToClipboard(uri: Uri) {
        val clipData = ClipData.newUri(context.contentResolver, "Screenshot", uri)
        clipData.description.extras =
            PersistableBundle().apply { putBoolean(EXTRA_SUPPRESS_OVERLAY, true) }
        clipboardManager.forUser(currentUserHandle).setPrimaryClip(clipData)
        viewProxy.requestDismissal(null)
    }

    /**
     * Supplies the necessary bits for the shared element transition to share sheet. Note that once
     * called, the action intent to share must be sent immediately after.
     */
    private fun createWindowTransition(): Pair<ActivityOptions, ExitTransitionCoordinator> {
        val callbacks: ExitTransitionCallbacks =
            object : ExitTransitionCallbacks {
                override fun isReturnTransitionAllowed(): Boolean {
                    return false
                }

                override fun hideSharedElements() {
                    isPendingSharedTransition = false
                    finishDismiss.invoke()
                }

                override fun onFinish() {}
            }
        val transition =
            ActivityOptions.startSharedElementAnimation(
                window,
                callbacks,
                null,
                Pair.create(
                    viewProxy.screenshotPreview,
                    ChooserActivity.FIRST_IMAGE_PREVIEW_TRANSITION_NAME,
                ),
            )
        transition.first.launchDisplayId = window.context.displayId
        return transition
    }

    @AssistedFactory
    interface Factory {
        fun create(
            window: Window,
            viewProxy: ScreenshotShelfViewProxy,
            finishDismiss: (() -> Unit),
        ): ActionExecutor
    }

    companion object {
        private const val TAG = "ActionExecutor"
    }
}
