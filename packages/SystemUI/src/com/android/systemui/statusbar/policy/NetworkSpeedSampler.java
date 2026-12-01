// SPDX-License-Identifier: Apache-2.0
package com.android.systemui.statusbar.policy;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.LinkProperties;
import android.net.Network;
import android.net.TrafficStats;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;

import java.text.NumberFormat;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/** One speed sample shared by the collapsed bar and expanded shade. */
final class NetworkSpeedSampler {
    interface Listener { void onNetworkSpeed(String label, boolean hasTraffic); }
    private static final String[] UNITS = {"B/s", "kB/s", "MB/s", "GB/s", "TB/s"};
    private static final long HANDOFF_GRACE_MS = 1500;
    private static NetworkSpeedSampler instance;

    static synchronized NetworkSpeedSampler get(Context context) {
        if (instance == null) instance = new NetworkSpeedSampler(context.getApplicationContext());
        return instance;
    }

    private final Handler main = new Handler(Looper.getMainLooper());
    private final ScheduledExecutorService worker = Executors.newSingleThreadScheduledExecutor();
    private final ConnectivityManager connectivity;
    // All subscription state and deliveries are owned by the main thread.
    private final Set<Listener> listeners = new LinkedHashSet<>();
    private final Runnable stopWhenUnused = this::stopWhenUnused;
    private ScheduledFuture<?> job;
    private int generation;
    private String latest = "";
    private long latestAt;
    private boolean latestHasTraffic;

    private NetworkSpeedSampler(Context context) {
        connectivity = context.getSystemService(ConnectivityManager.class);
    }

    void addListener(Listener listener) {
        main.removeCallbacks(stopWhenUnused);
        listeners.add(listener);
        boolean fresh = SystemClock.elapsedRealtime() - latestAt <= 2500;
        listener.onNetworkSpeed(fresh ? latest : "", fresh && latestHasTraffic);
        if (job == null) {
            int session = ++generation;
            job = worker.scheduleWithFixedDelay(new Sample(session), 0, 1, TimeUnit.SECONDS);
        }
    }

    void removeListener(Listener listener) {
        listeners.remove(listener);
        if (listeners.isEmpty()) {
            main.removeCallbacks(stopWhenUnused);
            // The status bar can disappear one frame before the shade becomes visible.
            // Keep its baseline through that handoff, then stop when the display is idle.
            main.postDelayed(stopWhenUnused, HANDOFF_GRACE_MS);
        }
    }

    private void stopWhenUnused() {
        if (!listeners.isEmpty()) return;
        generation++;
        if (job != null) job.cancel(false);
        job = null;
        latest = "";
        latestAt = 0;
        latestHasTraffic = false;
    }

    private final class Sample implements Runnable {
        private final int session;
        private Network lastNetwork;
        private String lastIface;
        private long lastTime, lastRx = -1, lastTx = -1;
        private final NumberFormat format = NumberFormat.getNumberInstance();

        Sample(int session) { this.session = session; }

        @Override public void run() {
            String label = "";
            boolean hasTraffic = false;
            long now = SystemClock.elapsedRealtime();
            try {
                Network network = connectivity.getActiveNetwork();
                LinkProperties links = network == null ? null : connectivity.getLinkProperties(network);
                String iface = links == null ? null : links.getInterfaceName();
                long rx = iface == null ? -1 : TrafficStats.getRxBytes(iface);
                long tx = iface == null ? -1 : TrafficStats.getTxBytes(iface);
                boolean valid = rx >= 0 && tx >= 0;
                double rate = 0;
                if (network != null && network.equals(lastNetwork) && iface != null
                        && iface.equals(lastIface) && valid && lastRx >= 0 && lastTx >= 0
                        && rx >= lastRx && tx >= lastTx
                        && now > lastTime) {
                    hasTraffic = rx > lastRx || tx > lastTx;
                    rate = ((double) (rx - lastRx) + (tx - lastTx)) * 1000d / (now - lastTime);
                }
                lastNetwork = network;
                lastIface = iface;
                lastRx = rx;
                lastTx = tx;
                lastTime = now;
                int unit = 0;
                while (rate >= 1000 && unit < UNITS.length - 1) { rate /= 1000; unit++; }
                format.setMaximumFractionDigits(unit > 0 && rate < 10 ? 1 : 0);
                if (valid) label = format.format(rate) + "\n" + UNITS[unit];
            } catch (RuntimeException unavailable) {
                // A transient connectivity-service failure must not terminate the periodic job.
                lastNetwork = null;
                lastIface = null;
                lastRx = -1;
                lastTx = -1;
                lastTime = now;
            }
            String result = label;
            boolean active = hasTraffic;
            main.post(() -> {
                if (session != generation) return;
                latest = result;
                latestAt = now;
                latestHasTraffic = active;
                for (Listener listener : listeners) listener.onNetworkSpeed(result, active);
            });
        }
    }
}
