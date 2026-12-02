// SPDX-License-Identifier: Apache-2.0
package com.android.systemui.statusbar.policy;

import android.annotation.ColorInt;
import android.content.Context;
import android.content.res.TypedArray;
import android.database.ContentObserver;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.os.Handler;
import android.os.Looper;
import android.os.UserHandle;
import android.provider.Settings;
import android.util.AttributeSet;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.TextView;

import com.android.systemui.Dependency;
import com.android.systemui.plugins.DarkIconDispatcher;

import java.util.ArrayList;
import java.util.Arrays;

public final class NetworkSpeedView extends FrameLayout implements DarkIconDispatcher.DarkReceiver,
        NetworkSpeedSampler.Listener {
    private static final String HIDDEN = "icon_blacklist";
    private static final String HIDE_WHEN_IDLE = "cloyuri_network_speed_hide_when_idle";
    private static final String HIDE_THRESHOLD = "cloyuri_network_speed_hide_threshold";
    private static final int DEFAULT_THRESHOLD_KB_PER_SECOND = 1;
    private static final int MAX_THRESHOLD_KB_PER_SECOND = 10;

    private final TextView label;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final NetworkSpeedSampler sampler;
    private final ContentObserver settings = new ContentObserver(main) {
        @Override public void onChange(boolean selfChange) { syncVisibility(); }
    };
    private boolean sampling;
    private boolean hideWhenIdle;
    private int thresholdBytesPerSecond;
    private double bytesPerSecond;
    private boolean followBarTint;

    public NetworkSpeedView(Context context, AttributeSet attrs) {
        super(context, attrs);
        sampler = NetworkSpeedSampler.get(context);
        label = new TextView(context);
        TypedArray appearance = context.obtainStyledAttributes(attrs,
                new int[] { android.R.attr.textAppearance });
        try {
            int style = appearance.getResourceId(0, 0);
            if (style != 0) label.setTextAppearance(style);
        } finally {
            appearance.recycle();
        }
        label.setGravity(Gravity.CENTER);
        label.setIncludeFontPadding(false);
        label.setMaxLines(2);
        label.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 9.0f);
        label.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        label.setFontFeatureSettings("tnum");
        label.setPaddingRelative(dp(2), 0, dp(2), 0);
        label.setMinWidth(dp(27));
        addView(label, new FrameLayout.LayoutParams(LayoutParams.WRAP_CONTENT,
                LayoutParams.WRAP_CONTENT, Gravity.CENTER));
    }
    private int dp(float v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        followBarTint = getId() == com.android.systemui.res.R.id.cloyuri_home_speed;
        if (followBarTint) Dependency.get(DarkIconDispatcher.class).addDarkReceiver(this);
        getContext().getContentResolver().registerContentObserver(Settings.Secure.getUriFor(HIDDEN),
                false, settings, UserHandle.USER_ALL);
        getContext().getContentResolver().registerContentObserver(
                Settings.Secure.getUriFor(HIDE_WHEN_IDLE), false, settings, UserHandle.USER_ALL);
        getContext().getContentResolver().registerContentObserver(
                Settings.Secure.getUriFor(HIDE_THRESHOLD), false, settings, UserHandle.USER_ALL);
        syncVisibility();
    }
    private void syncVisibility() {
        String blocked = Settings.Secure.getStringForUser(getContext().getContentResolver(), HIDDEN,
                UserHandle.USER_CURRENT);
        boolean hidden = blocked != null && Arrays.asList(blocked.split(",")).contains("network_speed");
        hideWhenIdle = Settings.Secure.getIntForUser(getContext().getContentResolver(),
                HIDE_WHEN_IDLE, 0, UserHandle.USER_CURRENT) != 0;
        int thresholdKbPerSecond = Settings.Secure.getIntForUser(getContext().getContentResolver(),
                HIDE_THRESHOLD, DEFAULT_THRESHOLD_KB_PER_SECOND, UserHandle.USER_CURRENT);
        thresholdBytesPerSecond = Math.clamp(thresholdKbPerSecond, DEFAULT_THRESHOLD_KB_PER_SECOND,
                MAX_THRESHOLD_KB_PER_SECOND) * NetworkSpeedSampler.BYTES_PER_KILOBYTE;
        updateLabelVisibility();
        setVisibility(hidden ? View.GONE : View.VISIBLE);
    }
    private void updateLabelVisibility() {
        // Collapse only the label: stopping the host subscription would never detect new traffic.
        label.setVisibility(hideWhenIdle && bytesPerSecond < thresholdBytesPerSecond
                ? View.GONE : View.VISIBLE);
    }
    @Override protected void onDetachedFromWindow() {
        stop();
        getContext().getContentResolver().unregisterContentObserver(settings);
        if (followBarTint) Dependency.get(DarkIconDispatcher.class).removeDarkReceiver(this);
        super.onDetachedFromWindow();
    }
    private void stop() {
        if (sampling) sampler.removeListener(this);
        sampling = false;
        bytesPerSecond = 0;
        updateLabelVisibility();
    }
    @Override public void onVisibilityAggregated(boolean visible) {
        super.onVisibilityAggregated(visible);
        if (!visible) { stop(); return; }
        if (!sampling && isAttachedToWindow()) {
            sampling = true;
            sampler.addListener(this);
        }
    }
    @Override public void onNetworkSpeed(String text, double speed) {
        if (!sampling) return;
        bytesPerSecond = speed;
        if (!text.contentEquals(label.getText())) label.setText(text);
        updateLabelVisibility();
    }
    /** Applies the shade's foreground tint to the child label without changing visibility. */
    public void setTextColor(@ColorInt int color) {
        label.setTextColor(color);
    }

    @Override public void onDarkChanged(ArrayList<Rect> areas, float intensity, int tint) {
        setTextColor(DarkIconDispatcher.getTint(areas, this, tint));
    }
}
