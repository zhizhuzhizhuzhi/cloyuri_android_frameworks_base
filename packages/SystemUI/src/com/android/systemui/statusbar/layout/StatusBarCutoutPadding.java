// SPDX-License-Identifier: Apache-2.0

package com.android.systemui.statusbar.layout;

import android.annotation.Nullable;
import android.content.Context;
import android.content.res.Resources;
import android.graphics.Rect;
import android.view.Display;
import android.view.DisplayCutout;

import com.android.internal.R;

/** Aligns the status icons, lock screen, privacy chip and collapsed shade on the main panel. */
public final class StatusBarCutoutPadding {
    private StatusBarCutoutPadding() {}

    public static boolean hasCalibration(Resources resources) {
        return getCenterPercent(resources) != 0;
    }

    private static int getCenterPercent(Resources resources) {
        int center = resources.getInteger(R.integer.config_cloyuriCameraCenterPercent);
        return center > 50 && center < 100 ? center : 0;
    }

    public static int get(Context context, @Nullable DisplayCutout cutout) {
        return get(context, cutout, null);
    }

    public static int get(Context context, @Nullable DisplayCutout cutout,
            @Nullable Integer targetRotation) {
        if (cutout == null || context.getDisplayId() != Display.DEFAULT_DISPLAY) return 0;
        Resources res = context.getResources();
        int center = getCenterPercent(res);
        if (center == 0) return 0;

        // Use the same display bounds as the status bar content insets, including fixed rotation.
        Rect bounds = res.getConfiguration().windowConfiguration.getMaxBounds();
        if (bounds.isEmpty()) return 0;
        int width = bounds.width();
        if (targetRotation != null) {
            Display display = context.getDisplay();
            if (display == null) return 0;
            int rotation = display.getRotation();
            if (rotation != targetRotation) {
                cutout = cutout.getRotated(width, bounds.height(), rotation, targetRotation);
                if (((rotation ^ targetRotation) & 1) != 0) width = bounds.height();
            }
        }
        Rect top = cutout.getBoundingRectTop();
        if (top.isEmpty() || top.top != 0 || top.left <= 0 || top.right >= width) return 0;
        return Math.round(top.height() * ((center - 50) / 50f));
    }
}
