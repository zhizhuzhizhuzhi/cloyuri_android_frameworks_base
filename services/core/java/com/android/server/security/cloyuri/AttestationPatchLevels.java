// SPDX-License-Identifier: Apache-2.0
package com.android.server.security.cloyuri;

import java.time.LocalDate;
import java.util.Collections;
import java.util.Map;
import java.util.TreeMap;
import org.json.JSONObject;

/** Patch fields for the opt-in compatibility certificate view, not device patch status. */
final class AttestationPatchLevels {
    private AttestationPatchLevels() {}

    static Map<Integer, Integer> fromPifConfig(String raw) {
        if (raw == null || raw.isBlank()) return Map.of();
        try {
            JSONObject profile = new JSONObject(raw);
            LocalDate system = date(profile.getString("SECURITY_PATCH"));
            LocalDate vendor = date(profile.optString("ro.vendor.build.security_patch",
                    system.toString()));
            LocalDate boot = date(profile.optString("ro.bootimage.build.version.security_patch",
                    system.toString()));
            Map<Integer, Integer> values = new TreeMap<>();
            values.put(706, system.getYear() * 100 + system.getMonthValue());
            values.put(718, packed(vendor));
            values.put(719, packed(boot));
            return Collections.unmodifiableMap(values);
        } catch (Exception invalidProfile) {
            // An invalid or absent date must not invent a security patch level.
            return Map.of();
        }
    }

    private static LocalDate date(String value) {
        if (!value.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}")) {
            throw new IllegalArgumentException("Invalid security patch date");
        }
        LocalDate parsed = LocalDate.parse(value);
        if (parsed.getYear() < 2000) throw new IllegalArgumentException("Invalid patch year");
        return parsed;
    }

    private static int packed(LocalDate value) {
        return value.getYear() * 10000 + value.getMonthValue() * 100 + value.getDayOfMonth();
    }
}
