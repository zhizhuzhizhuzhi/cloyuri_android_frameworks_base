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
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/** One speed sample shared by the collapsed bar and expanded shade. */
final class NetworkSpeedSampler {
    interface Listener { void onNetworkSpeed(String label, double bytesPerSecond); }
    static final int BYTES_PER_KILOBYTE = 1000;
    private static final String[] UNITS = {"B/s", "kB/s", "MB/s", "GB/s", "TB/s"};
    private static final long SAMPLE_MS = 1000;
    private static final long MAX_INTERVAL_MS = 2 * SAMPLE_MS;
    private static NetworkSpeedSampler instance;

    static synchronized NetworkSpeedSampler get(Context context) {
        if (instance == null) instance = new NetworkSpeedSampler(context.getApplicationContext());
        return instance;
    }

    private final Handler main = new Handler(Looper.getMainLooper());
    private final ScheduledExecutorService worker = Executors.newSingleThreadScheduledExecutor();
    private final ConnectivityManager connectivity;
    // All subscription state and deliveries are owned by the main thread.
    // Each collector may resume independently. Never replay a previous collector's rate.
    private final Map<Listener, Long> listeners = new LinkedHashMap<>();
    private ScheduledFuture<?> job;
    private int generation;
    private long stoppedAt = -SAMPLE_MS;

    private NetworkSpeedSampler(Context context) {
        connectivity = context.getSystemService(ConnectivityManager.class);
    }

    void addListener(Listener listener) {
        long now = SystemClock.elapsedRealtime();
        listeners.put(listener, now);
        listener.onNetworkSpeed("", 0);
        if (job == null) {
            // A rapid toggle can still hit TrafficStats' one-second interface cache.
            long delay = Math.max(0, stoppedAt + SAMPLE_MS - now);
            job = worker.scheduleWithFixedDelay(
                    new Sample(++generation), delay, SAMPLE_MS, TimeUnit.MILLISECONDS);
        }
    }

    void removeListener(Listener listener) {
        if (listeners.remove(listener) != null && listeners.isEmpty()) {
            generation++;
            job.cancel(false);
            job = null;
            stoppedAt = SystemClock.elapsedRealtime();
        }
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
            double bytesPerSecond = 0;
            long intervalStart = lastTime;
            long now = SystemClock.elapsedRealtime();
            try {
                Network network = connectivity.getActiveNetwork();
                LinkProperties links = network == null ? null : connectivity.getLinkProperties(network);
                String iface = links == null ? null : links.getInterfaceName();
                long rx = iface == null ? -1 : TrafficStats.getRxBytes(iface);
                long tx = iface == null ? -1 : TrafficStats.getTxBytes(iface);
                boolean valid = rx >= 0 && tx >= 0;
                if (network != null && network.equals(lastNetwork) && iface != null
                        && iface.equals(lastIface) && valid && lastRx >= 0 && lastTx >= 0
                        && rx >= lastRx && tx >= lastTx
                        && now > lastTime && now - lastTime <= MAX_INTERVAL_MS) {
                    bytesPerSecond = ((double) (rx - lastRx) + (tx - lastTx))
                            * 1000d / (now - lastTime);
                }
                lastNetwork = network;
                lastIface = iface;
                lastRx = rx;
                lastTx = tx;
                lastTime = now;
                double rate = bytesPerSecond;
                int unit = 0;
                // Promote before rounding would render a four-digit value in one icon slot.
                while (rate >= BYTES_PER_KILOBYTE - 0.5 && unit < UNITS.length - 1) {
                    rate /= BYTES_PER_KILOBYTE;
                    unit++;
                }
                format.setMaximumFractionDigits(unit > 0 && rate < 9.95 ? 1 : 0);
                if (valid) label = format.format(rate) + "\n" + UNITS[unit];
            } catch (RuntimeException unavailable) {
                // A transient connectivity-service failure must not terminate the periodic job.
                bytesPerSecond = 0;
                lastNetwork = null;
                lastIface = null;
                lastRx = -1;
                lastTx = -1;
                lastTime = now;
            }
            String result = label;
            double measuredSpeed = bytesPerSecond;
            main.post(() -> {
                if (session != generation) return;
                for (Map.Entry<Listener, Long> entry : listeners.entrySet()) {
                    if (measuredSpeed == 0 || intervalStart >= entry.getValue()) {
                        entry.getKey().onNetworkSpeed(result, measuredSpeed);
                    }
                }
            });
        }
    }
}
