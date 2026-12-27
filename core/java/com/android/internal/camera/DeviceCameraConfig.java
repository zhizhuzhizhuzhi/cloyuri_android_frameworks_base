// SPDX-License-Identifier: Apache-2.0
package com.android.internal.camera;

import android.os.SystemProperties;

/** Optional camera contract. Resource loading cannot itself depend on resources. @hide */
public final class DeviceCameraConfig {
    private DeviceCameraConfig() {}

    private static final String PACKAGE = SystemProperties.get("ro.cloyuri.camera.package");
    private static final String APK_DIR = SystemProperties.get("ro.cloyuri.camera.apk_dir");
    public static final String RESOURCES = SystemProperties.get("ro.cloyuri.camera.resources");
    public static final String SPRING = SystemProperties.get("ro.cloyuri.camera.spring");
    public static final String NAMESPACE = SystemProperties.get("ro.cloyuri.camera.namespace");
    public static final String SCENE_TAG = SystemProperties.get("ro.cloyuri.camera.scene_tag");
    public static final String SCENE_PARENT = SystemProperties.get("ro.cloyuri.camera.scene_parent");
    public static final int SCENE_STRIDE = SystemProperties.getInt("ro.cloyuri.camera.scene_stride", 0);
    public static final int SCENE_INDEX = SystemProperties.getInt("ro.cloyuri.camera.scene_index", -1);

    public static boolean isClient(String name) {
        return !PACKAGE.isEmpty() && PACKAGE.equals(name);
    }

    public static boolean hasSceneMapping() {
        return !SCENE_TAG.isEmpty() && !SCENE_PARENT.isEmpty()
                && SCENE_STRIDE > 0 && SCENE_STRIDE <= 128
                && SCENE_INDEX >= 0 && SCENE_INDEX < SCENE_STRIDE;
    }

    public static boolean needsResources(String path) {
        return !PACKAGE.isEmpty() && !APK_DIR.isEmpty() && path != null
                && path.endsWith(".apk") && !path.contains("/../")
                && RESOURCES.startsWith("/system_ext/etc/") && !RESOURCES.contains("..")
                && (path.contains("/" + APK_DIR + "/") || path.contains("/" + PACKAGE + "-"));
    }
}
