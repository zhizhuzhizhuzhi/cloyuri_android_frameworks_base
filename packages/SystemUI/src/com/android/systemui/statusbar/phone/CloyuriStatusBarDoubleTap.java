// SPDX-License-Identifier: Apache-2.0
package com.android.systemui.statusbar.phone;

final class CloyuriStatusBarDoubleTap {
    private final float touchSlop2, doubleTapSlop2;
    private final long tapTimeout, minGap, maxGap;
    private long down = -1, firstUp = -1;
    private float downX, downY, firstX, firstY;
    private int user = -1;

    CloyuriStatusBarDoubleTap(float touchSlop, float doubleTapSlop, long tapTimeout,
            long minGap, long maxGap) {
        touchSlop2 = touchSlop * touchSlop;
        doubleTapSlop2 = doubleTapSlop * doubleTapSlop;
        this.tapTimeout = tapTimeout;
        this.minGap = minGap;
        this.maxGap = maxGap;
    }
    void reset() { down = firstUp = -1; user = -1; }
    void down(int currentUser, long t, float x, float y) {
        if (down >= 0 || user != currentUser) reset();
        user = currentUser;
        if (firstUp >= 0 && (t - firstUp < minGap || t - firstUp > maxGap
                || dist(x, y, firstX, firstY) > doubleTapSlop2)) firstUp = -1;
        down = t;
        downX = x;
        downY = y;
    }
    void move(long t, float x, float y) {
        if (down >= 0 && (t < down || t - down > tapTimeout
                || dist(x, y, downX, downY) > touchSlop2)) reset();
    }
    boolean up(int currentUser, long t, float x, float y) {
        if (user != currentUser) reset();
        move(t, x, y);
        if (down < 0) return false;
        boolean doubleTap = firstUp >= 0;
        if (doubleTap) {
            reset();
        } else {
            firstUp = t;
            firstX = downX;
            firstY = downY;
            down = -1;
        }
        return doubleTap;
    }
    private static float dist(float ax, float ay, float bx, float by) {
        float x = ax - bx, y = ay - by;
        return x * x + y * y;
    }
}
