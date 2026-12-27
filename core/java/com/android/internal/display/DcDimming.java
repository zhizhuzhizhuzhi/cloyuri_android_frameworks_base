// SPDX-License-Identifier: Apache-2.0
package com.android.internal.display;

import android.os.SystemProperties;

/** Per-boot capability published by a system display backend after a successful mode vote. @hide */
public final class DcDimming {
    public static final String SETTING = "dc_dimming_state";
    private static final String POLICY_DEFAULT = "sys.cloyuri.display.dc_default";

    private DcDimming() {}

    /** Returns -1 until a backend confirms support, or its default switch value (0 or 1). */
    public static int getPolicyDefault() {
        int value = SystemProperties.getInt(POLICY_DEFAULT, -1);
        return value == 0 || value == 1 ? value : -1;
    }

    public static void setPolicyCapability(boolean supported, boolean enabledByDefault) {
        int value = supported ? (enabledByDefault ? 1 : 0) : -1;
        if (getPolicyDefault() != value) {
            SystemProperties.set(POLICY_DEFAULT, Integer.toString(value));
        }
    }
}
