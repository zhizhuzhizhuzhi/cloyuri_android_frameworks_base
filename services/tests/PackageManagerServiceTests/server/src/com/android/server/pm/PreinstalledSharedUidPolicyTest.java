package com.android.server.pm;

import static org.junit.Assert.*;

import org.junit.Test;

public class PreinstalledSharedUidPolicyTest {
    private static final String PACKAGE = "com.example.oemservice";
    private static final String UID = "android.uid.system";
    private static final String APK = "/system_ext/app/OemService/OemService.apk";
    private static final String CERT = "1234567890abcdef".repeat(4);
    private static final PreinstalledSharedUidPolicy RULE =
            new PreinstalledSharedUidPolicy(PACKAGE, UID, APK, CERT);

    @Test public void exactPreinstalledIdentityAccepted() {
        assertTrue(RULE.matches(PACKAGE, UID, APK, new String[]{CERT}, true));
        assertTrue(RULE.matches(PACKAGE, UID, APK,
                new String[]{CERT.toUpperCase(java.util.Locale.ROOT)}, true));
    }

    @Test public void differentIdentitiesRejected() {
        assertFalse(RULE.matches("com.example.other", UID, APK, new String[]{CERT}, true));
        assertFalse(RULE.matches(PACKAGE, "android.uid.phone", APK, new String[]{CERT}, true));
        assertFalse(RULE.matches(PACKAGE, UID, APK, new String[]{"0".repeat(64)}, true));
        assertFalse(RULE.matches(PACKAGE, UID, APK, new String[]{CERT, CERT}, true));
        assertFalse(RULE.matches(PACKAGE, UID, APK, new String[]{null}, true));
        assertFalse(RULE.matches(PACKAGE, UID, APK, null, true));
        assertFalse(RULE.matches(PACKAGE, UID, APK, new String[0], true));
    }

    @Test public void dataInstallAndPathSubstitutionRejected() {
        assertFalse(RULE.matches(PACKAGE, UID, APK, new String[]{CERT}, false));
        assertFalse(RULE.matches(PACKAGE, UID, "/data/app/OemService/base.apk",
                new String[]{CERT}, true));
        assertFalse(RULE.matches(PACKAGE, UID, "/system_ext/app/Other/OemService.apk",
                new String[]{CERT}, true));
        assertFalse(RULE.matches(PACKAGE, UID,
                "/system_ext/app/Other/../OemService/OemService.apk", new String[]{CERT}, true));
    }

    @Test public void untrustedConfigurationPathsRejected() {
        assertTrue(PreinstalledSharedUidPolicy.isImmutablePath("/system/etc/sysconfig/oem.xml"));
        assertTrue(PreinstalledSharedUidPolicy.isImmutablePath("/system_ext/etc/sysconfig/oem.xml"));
        for (String path : new String[]{null, "", "/data/local/tmp/oem.xml",
                "/vendor/etc/sysconfig/oem.xml", "/product/etc/sysconfig/oem.xml",
                "/system_ext_evil/oem.xml", "/system_ext/../data/oem.xml"}) {
            assertFalse(PreinstalledSharedUidPolicy.isImmutablePath(path));
        }
    }

    private static void expectInvalid(Runnable action) {
        try { action.run(); } catch (IllegalArgumentException expected) { return; }
        fail("Invalid rule accepted");
    }

    @Test public void malformedRulesRejected() {
        for (String cert : new String[]{null, "", "0".repeat(63), "z".repeat(64)}) {
            expectInvalid(
                    () -> new PreinstalledSharedUidPolicy(PACKAGE, UID, APK, cert));
        }
        expectInvalid(
                () -> new PreinstalledSharedUidPolicy(PACKAGE, UID, "/data/app/a.apk", CERT));
        expectInvalid(
                () -> new PreinstalledSharedUidPolicy(PACKAGE, "", APK, CERT));
    }
}
