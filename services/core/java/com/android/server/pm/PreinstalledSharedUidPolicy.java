/* Copyright (C) 2026 The Android Open Source Project
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 * Unless required by applicable law or agreed to in writing, software distributed
 * under the License is distributed on an "AS IS" BASIS, WITHOUT WARRANTIES OR
 * CONDITIONS OF ANY KIND, either express or implied.
 */
package com.android.server.pm;

import java.nio.file.Path;
import java.util.Locale;

/** An explicit image-owned admission rule, not a signing capability or lineage. */
public final class PreinstalledSharedUidPolicy {
    public final String packageName;
    private final String mSharedUid;
    private final String mBaseApkPath;
    private final String mCertificateSha256;

    public PreinstalledSharedUidPolicy(String packageName, String sharedUid,
            String baseApkPath, String certificateSha256) {
        if (packageName == null || !packageName.matches("[A-Za-z0-9_]+(\\.[A-Za-z0-9_]+)+")
                || sharedUid == null || sharedUid.isEmpty()
                || !isImmutablePath(baseApkPath) || !baseApkPath.endsWith(".apk")
                || certificateSha256 == null
                || !certificateSha256.matches("[0-9a-fA-F]{64}")) {
            throw new IllegalArgumentException("Invalid preinstalled shared UID policy");
        }
        this.packageName = packageName;
        mSharedUid = sharedUid;
        mBaseApkPath = baseApkPath;
        mCertificateSha256 = certificateSha256.toUpperCase(Locale.ROOT);
    }

    /** Only platform-owned partitions may define these rules or contain their APKs. */
    public static boolean isImmutablePath(String path) {
        if (path == null || !(path.startsWith("/system/")
                || path.startsWith("/system_ext/"))) return false;
        return Path.of(path).normalize().toString().equals(path);
    }

    public boolean matches(String packageName, String sharedUid, String baseApkPath,
            String[] currentCertificateSha256, boolean scannedFromSystemDirectory) {
        return scannedFromSystemDirectory
                && this.packageName.equals(packageName)
                && mSharedUid.equals(sharedUid)
                && mBaseApkPath.equals(baseApkPath)
                && currentCertificateSha256 != null
                && currentCertificateSha256.length == 1
                && mCertificateSha256.equalsIgnoreCase(currentCertificateSha256[0]);
    }
}
