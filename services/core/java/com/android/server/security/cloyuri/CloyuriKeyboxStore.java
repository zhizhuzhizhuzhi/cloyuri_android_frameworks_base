// SPDX-License-Identifier: Apache-2.0
package com.android.server.security.cloyuri;

import android.content.Context;
import android.os.Environment;
import android.os.FileUtils;
import android.os.UserManager;
import android.provider.Settings;
import android.util.AtomicFile;
import android.util.LruCache;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.cert.Certificate;
import java.security.cert.CertificateFactory;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.Map;

/** Keeps imported keys in user-encrypted system storage; callers receive certificate chains. */
public final class CloyuriKeyboxStore {
    private static final int MAX_BYTES = 262144;
    private final Context context;
    private final Map<Integer, KeyBoxManager> managers = new HashMap<>();
    private final LruCache<String, byte[]> chains = new LruCache<>(128);
    public CloyuriKeyboxStore(Context context) { this.context = context; }

    private AtomicFile file(int user) {
        return new AtomicFile(new File(Environment.getDataSystemCeDirectory(user),
                "cloyuri/keybox.xml"));
    }

    private boolean unlocked(int user) {
        return context.getSystemService(UserManager.class).isUserUnlockingOrUnlocked(user);
    }

    public synchronized boolean present(int user) {
        return unlocked(user) && file(user).exists();
    }

    public synchronized boolean set(int user, String xml) {
        if (!unlocked(user)) return false;
        AtomicFile file = file(user);
        if (xml == null) {
            file.delete();
            managers.remove(user);
            chains.evictAll();
            return !file.exists();
        }
        byte[] data = xml.getBytes(StandardCharsets.UTF_8);
        if (data.length > MAX_BYTES) return false;
        KeyBoxManager manager = new KeyBoxManager();
        if (!manager.parseKeybox(xml)) return false;
        File parent = file.getBaseFile().getParentFile();
        if (!parent.isDirectory() && !parent.mkdirs()) return false;
        if (FileUtils.setPermissions(parent.getPath(), 0700, -1, -1) != 0) return false;
        FileOutputStream out = null;
        try {
            out = file.startWrite();
            if (FileUtils.setPermissions(out.getFD(), 0600, -1, -1) != 0) {
                throw new java.io.IOException("Keybox storage permissions");
            }
            out.write(data);
            file.finishWrite(out);
            managers.put(user, manager);
            chains.evictAll();
            return true;
        } catch (Exception ignored) {
            file.failWrite(out);
            return false;
        }
    }

    private boolean isSystemGoogleUid(int uid, int user) {
        android.content.pm.PackageManager pm = context.getPackageManager();
        String[] packages = pm.getPackagesForUid(uid);
        if (packages == null) return false;
        for (String name : packages) {
            if (!"com.google.android.gms".equals(name) && !"com.android.vending".equals(name)) {
                continue;
            }
            try {
                android.content.pm.ApplicationInfo app = pm.getApplicationInfoAsUser(name, 0, user);
                // Vanilla has no reserved installed Google packages. An ordinary
                // app must not acquire the user's signer by claiming those names.
                if (app.uid == uid && (app.flags &
                        (android.content.pm.ApplicationInfo.FLAG_SYSTEM
                        | android.content.pm.ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)) != 0) {
                    return true;
                }
            } catch (android.content.pm.PackageManager.NameNotFoundException ignored) { }
        }
        return false;
    }

    public synchronized byte[] apply(int uid, byte[] encoded) {
        int user = android.os.UserHandle.getUserId(uid);
        if (!unlocked(user)) {
            managers.remove(user);
            chains.evictAll();
            return null;
        }
        if (!file(user).exists()) {
            managers.remove(user);
            chains.evictAll();
            return null;
        }
        if (encoded == null || encoded.length > MAX_BYTES
                || Settings.Secure.getIntForUser(context.getContentResolver(),
                    "cloyuri_pif_enabled", 0, user) == 0) return null;
        if (!isSystemGoogleUid(uid, user)) return null;
        try {
            KeyBoxManager manager = managers.get(user);
            if (manager == null) {
                if (!file(user).exists()) return null;
                byte[] raw;
                try (var input = file(user).openRead()) { raw = input.readNBytes(MAX_BYTES + 1); }
                if (raw.length > MAX_BYTES) return null;
                manager = new KeyBoxManager();
                if (!manager.parseKeybox(new String(raw, StandardCharsets.UTF_8))) return null;
                managers.put(user, manager);
            }
            // Imported certificates may expire while system_server is still
            // running. Never keep serving a cached chain past its issuer validity.
            if (!manager.areCertificatesValidAt(new java.util.Date())) {
                chains.evictAll();
                return null;
            }
            String profile = Settings.Secure.getStringForUser(context.getContentResolver(),
                    "cloyuri_pif_config", user);
            Map<Integer, Integer> patchLevels = AttestationPatchLevels.fromPifConfig(profile);
            // A profile change must not replay a chain signed with old patch fields.
            String profileDigest = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest((profile == null ? "" : profile).getBytes(StandardCharsets.UTF_8)));
            String digest = user + "/" + profileDigest + "/" + HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(encoded));
            byte[] cached = chains.get(digest);
            if (cached != null) return cached.clone();
            Certificate[] original = CertificateFactory.getInstance("X.509").generateCertificates(
                    new ByteArrayInputStream(encoded)).toArray(new Certificate[0]);
            Certificate[] result = CertificateHacker.hackCertificateChain(original, manager, patchLevels);
            if (result == original) return null;
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            for (Certificate certificate : result) output.write(certificate.getEncoded());
            byte[] bytes = output.toByteArray();
            chains.put(digest, bytes);
            return bytes.clone();
        } catch (Exception ignored) {
            return null;
        }
    }
}
