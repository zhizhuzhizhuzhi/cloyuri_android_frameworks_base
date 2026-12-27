// SPDX-License-Identifier: Apache-2.0
package com.android.systemui.statusbar.notification.icon.ui.viewbinder

import android.content.pm.PackageManager
import android.os.UserHandle
import com.android.systemui.dagger.SysUISingleton
import com.android.systemui.dagger.qualifiers.Application
import com.android.systemui.dagger.qualifiers.Background
import com.android.systemui.statusbar.StatusBarIconView
import com.android.systemui.statusbar.notification.row.icon.AppIconProviderImpl
import com.android.systemui.user.data.repository.UserRepository
import com.android.systemui.util.settings.SecureSettings
import com.android.systemui.util.settings.SettingsProxyExt.observerFlow
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.withContext

/** Only binds existing status-bar and shelf views. AOD and notification filtering stay upstream. */
@SysUISingleton
class NotificationAppIconBinder
@Inject
constructor(
    private val appIcons: AppIconProviderImpl,
    userRepository: UserRepository,
    secureSettings: SecureSettings,
    @Application scope: CoroutineScope,
    @Background private val background: CoroutineDispatcher,
) {
    private val enabled =
        userRepository.selectedUserInfo
            .flatMapLatest { user ->
                val id = user.userHandle.identifier
                secureSettings
                    .observerFlow(id, MODE)
                    .onStart { emit(Unit) }
                    .map { secureSettings.getIntForUser(MODE, 0, id) == 1 }
            }
            .flowOn(background)
            .stateIn(scope, SharingStarted.WhileSubscribed(replayExpirationMillis = 0), false)

    suspend fun bind(view: StatusBarIconView) {
        val notification = view.notification ?: return
        val user = notification.user
        if (user == UserHandle.ALL || notification.packageName == "android") return
        try {
            enabled.collectLatest { useAppIcon ->
                val drawable =
                    if (useAppIcon) {
                        withContext(background) {
                            try {
                                appIcons.getColorIcon(notification.packageName, user)
                            } catch (cancel: CancellationException) {
                                throw cancel
                            } catch (_: PackageManager.NameNotFoundException) {
                                null
                            } catch (_: RuntimeException) {
                                // A package can disappear or its profile can become unavailable.
                                null
                            }
                        }
                    } else {
                        null
                    }
                if (view.notification?.key == notification.key) {
                    view.setNotificationAppIcon(drawable)
                }
            }
        } finally {
            if (view.notification?.key == notification.key) view.setNotificationAppIcon(null)
        }
    }

    private companion object {
        const val MODE = "cloyuri_notification_icon_style"
    }
}
