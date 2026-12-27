// SPDX-License-Identifier: Apache-2.0
package com.android.server.am;

import android.annotation.NonNull;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.database.ContentObserver;
import android.net.Uri;
import android.os.UserHandle;
import android.provider.Settings;
import android.text.TextUtils;
import android.util.ArraySet;
import android.util.Slog;

import com.android.internal.os.BackgroundThread;
import com.android.server.SystemService;

import java.util.Collection;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Per-user boot and package-update receiver policy. No resolver calls or disk reads on
 * the broadcast dispatch path, which may run with the ActivityManager lock held.
 */
public final class AppAutoStartPolicy extends SystemService {
    private static final String KEY = "cloyuri_autostart_denied";
    private final ConcurrentHashMap<Integer, Set<String>> mDenied = new ConcurrentHashMap<>();

    public AppAutoStartPolicy(Context context) {
        super(context);
    }

    @Override
    public void onStart() {
        getContext().getContentResolver().registerContentObserver(
                Settings.Secure.getUriFor(KEY), false,
                new ContentObserver(BackgroundThread.getHandler()) {
                    @Override
                    public void onChange(boolean selfChange, Collection<Uri> uris,
                            int flags, int userId) {
                        if (userId == UserHandle.USER_ALL) {
                            for (int id : mDenied.keySet()) reload(id);
                        } else if (mDenied.containsKey(userId)) {
                            reload(userId);
                        }
                    }
                }, UserHandle.USER_ALL);
        publishLocalService(AppAutoStartPolicy.class, this);
    }

    @Override
    public void onUserStarting(@NonNull TargetUser user) {
        int id = user.getUserIdentifier();
        mDenied.put(id, Set.of());
        reload(id);
    }

    @Override
    public void onUserStopped(@NonNull TargetUser user) {
        mDenied.remove(user.getUserIdentifier());
    }

    private synchronized void reload(int userId) {
        try {
            String saved = Settings.Secure.getStringForUser(
                    getContext().getContentResolver(), KEY, userId);
            Set<String> entries = new ArraySet<>();
            if (!TextUtils.isEmpty(saved)) {
                for (String value : saved.split(",")) {
                    if (!value.isEmpty()) entries.add(value);
                }
            }
            mDenied.replace(userId, entries);
        } catch (RuntimeException e) {
            Slog.w("AppAutoStartPolicy", "Cannot read policy for user " + userId, e);
        }
    }

    static boolean covers(String action) {
        return Intent.ACTION_LOCKED_BOOT_COMPLETED.equals(action)
                || Intent.ACTION_BOOT_COMPLETED.equals(action)
                || Intent.ACTION_MY_PACKAGE_REPLACED.equals(action);
    }

    boolean isBlocked(ApplicationInfo app, int uid) {
        if (!UserHandle.isApp(uid) || app.isSystemApp() || app.isUpdatedSystemApp()) return false;
        Set<String> denied = mDenied.get(UserHandle.getUserId(uid));
        return denied != null && denied.contains(app.packageName + ":" + uid);
    }
}
