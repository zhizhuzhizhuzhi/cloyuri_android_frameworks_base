/*
 * Copyright (C) 2026 The Android Open Source Project
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *      http://www.apache.org/licenses/LICENSE-2.0
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.android.server.pm;

import static org.junit.Assert.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import android.content.pm.Signature;
import android.content.pm.SigningDetails;
import android.os.UserHandle;
import android.util.ArraySet;
import android.util.PackageUtils;

import androidx.test.ext.junit.runners.AndroidJUnit4;

import com.android.internal.pm.parsing.pkg.ParsedPackage;
import com.android.internal.pm.pkg.parsing.ParsingPackageUtils;
import com.android.server.SystemConfig;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.File;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Exercises the real reconciliation transaction; fixtures never install a package. */
@RunWith(AndroidJUnit4.class)
public class PreinstalledSharedUidReconcileTest {
    private static final String PACKAGE = "com.example.oemservice";
    private static final String APK = "/system_ext/app/OemService/OemService.apk";
    private static final SigningDetails PLATFORM = signer("0102");
    private static final SigningDetails OEM = signer("0304");
    private SharedUserSetting mShared;
    private Settings mSettings;
    private SharedLibrariesImpl mLibraries;
    private KeySetManagerService mKeys;
    private SystemConfig mConfig;

    private static SigningDetails signer(String bytes) {
        return new SigningDetails(new Signature[]{new Signature(bytes)},
                SigningDetails.SignatureSchemeVersion.SIGNING_BLOCK_V3, new ArraySet<>(), null);
    }

    @Before public void setUp() {
        mShared = new SharedUserSetting("android.uid.system", 0, 0);
        mShared.signatures.mSigningDetails = PLATFORM;
        mShared.signaturesChanged = Boolean.FALSE;
        mSettings = mock(Settings.class);
        when(mSettings.getSharedUserSettingLPr(any(PackageSetting.class))).thenReturn(mShared);
        mLibraries = mock(SharedLibrariesImpl.class);
        mKeys = mock(KeySetManagerService.class);
        mConfig = mock(SystemConfig.class);
        PreinstalledSharedUidPolicy rule = new PreinstalledSharedUidPolicy(
                PACKAGE, "android.uid.system", APK,
                PackageUtils.computeSignaturesSha256Digests(OEM.getSignatures())[0]);
        when(mConfig.isPreinstalledSharedUidAllowed(anyString(), anyString(), anyString(),
                any(String[].class), anyBoolean())).thenAnswer(call -> rule.matches(
                        call.getArgument(0), call.getArgument(1), call.getArgument(2),
                        call.getArgument(3), call.getArgument(4)));
    }

    private ReconciledPackage reconcile(SigningDetails incoming, SigningDetails existing,
            String path, boolean system) throws PackageManagerException {
        ParsedPackage parsed = mock(ParsedPackage.class);
        when(parsed.getPackageName()).thenReturn(PACKAGE);
        when(parsed.getBaseApkPath()).thenReturn(path);
        when(parsed.getSigningDetails()).thenReturn(incoming);
        PackageSetting pkg = new PackageSetting(PACKAGE, null, new File(path),
                0, 0, UUID.randomUUID());
        pkg.setSigningDetails(existing);
        ScanResult scan = new ScanResult(null, pkg, false, -1, null, null, null);
        InstallRequest request = new InstallRequest(parsed,
                system ? ParsingPackageUtils.PARSE_IS_SYSTEM_DIR : 0,
                PackageManagerService.SCAN_BOOTING, UserHandle.SYSTEM, scan, null, null, false);
        Settings.VersionInfo version = new Settings.VersionInfo();
        version.databaseVersion = Integer.MAX_VALUE;
        return ReconcilePackageUtils.reconcilePackages(List.of(request), Map.of(),
                Map.of(PACKAGE, version), mLibraries, mKeys, mSettings, mConfig).get(0);
    }

    private void assertPlatformUnchanged() {
        assertSame(PLATFORM, mShared.signatures.mSigningDetails);
        assertEquals(Boolean.FALSE, mShared.signaturesChanged);
        assertFalse(PLATFORM.checkCapability(OEM, SigningDetails.CertCapabilities.PERMISSION));
    }

    @Test public void originalSignerRetainedWithoutChangingSharedSigner() throws Exception {
        ReconciledPackage result = reconcile(OEM, SigningDetails.UNKNOWN, APK, true);
        assertSame(OEM, result.mSigningDetails);
        assertFalse(result.mSharedUserSignaturesChanged);
        assertPlatformUnchanged();
    }

    @Test public void systemImageReplacementDoesNotRotatePlatformSigner() throws Exception {
        ReconciledPackage result = reconcile(OEM, PLATFORM, APK, true);
        assertSame(OEM, result.mSigningDetails);
        assertFalse(result.mSharedUserSignaturesChanged);
        assertPlatformUnchanged();
    }

    @Test public void ordinaryPlatformPackageStillReconcilesAfterOem() throws Exception {
        reconcile(OEM, SigningDetails.UNKNOWN, APK, true);
        ReconciledPackage result = reconcile(PLATFORM, SigningDetails.UNKNOWN,
                "/system/app/Platform/Platform.apk", true);
        assertSame(PLATFORM, result.mSigningDetails);
        assertPlatformUnchanged();
    }

    @Test public void dataInstallAndUpdatesRemainRejected() throws Exception {
        for (SigningDetails existing : new SigningDetails[]{SigningDetails.UNKNOWN, OEM}) {
            try {
                reconcile(OEM, existing, "/data/app/OemService/base.apk", false);
                fail("OEM data install joined system UID");
            } catch (ReconcileFailure expected) {
                assertTrue(expected.getMessage().contains("shared user"));
            }
            assertPlatformUnchanged();
        }
    }

    @Test public void wrongCertificateOrPathCannotUsePin() throws Exception {
        rejectSystem(signer("0506"), APK);
        rejectSystem(OEM, "/system_ext/app/Other/Other.apk");
    }

    private void rejectSystem(SigningDetails signer, String path) throws Exception {
        try {
            reconcile(signer, SigningDetails.UNKNOWN, path, true);
            fail("Unpinned system package joined system UID");
        } catch (ReconcileFailure expected) {
            assertTrue(expected.getMessage().contains("Signature mismatch"));
        } catch (IllegalStateException expected) {
            assertTrue(expected.getMessage().contains("Signature mismatch"));
        }
        assertPlatformUnchanged();
    }
}
