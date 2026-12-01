// SPDX-License-Identifier: Apache-2.0
package com.android.server;

import android.content.Context;
import android.os.DropBoxManager;
import android.os.Environment;
import android.os.Process;
import android.os.SystemClock;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import android.system.StructStat;
import android.util.AtomicFile;
import android.util.Slog;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/** Bounded, one-shot phone-local snapshot of existing system-owned boot and crash DropBox tags. */
final class CloyuriBootDropBoxSnapshot {
    private static final String TAG = "CloyuriBootDropBox";
    private static final AtomicBoolean STARTED = new AtomicBoolean();
    private static final int SLOTS = 4;
    private static final int ENTRY_CAP = 256 * 1024;
    private static final int DATA_CAP = 2 * 1024 * 1024;
    private static final int MAX_PER_TAG = 12;
    private static final long LOOKBACK_MS = TimeUnit.DAYS.toMillis(2);
    private static final long WORK_BUDGET_MS = 3000;
    // Process-tagged system_server entries only. Generic app tombstones and app crash tags are
    // intentionally excluded. Android already holds those in its existing privileged stores.
    private static final String[] PREVIOUS_TAGS = {
        "system_server_watchdog", "system_server_pre_watchdog", "system_server_crash",
        "system_server_native_crash", "system_server_anr", "system_server_wtf",
    };
    // The stock BootReceiver writes these tags on this boot about persistent earlier diagnostics.
    private static final String[] BOOT_DIAGNOSTIC_TAGS = {
        "SYSTEM_LAST_KMSG", "SYSTEM_RECOVERY_LOG", "SYSTEM_RECOVERY_KMSG", "SYSTEM_AUDIT",
        "SYSTEM_FSCK",
    };

    private CloyuriBootDropBoxSnapshot() {}

    static void capture(Context context) {
        if (!STARTED.compareAndSet(false, true)) return;
        try {
            captureInternal(context.getSystemService(DropBoxManager.class));
        } catch (ErrnoException | IOException | RuntimeException e) {
            // Do not put captured content, timestamps, paths or dropbox data in logcat.
            Slog.w(TAG, "Local boot diagnostic snapshot unavailable: "
                    + e.getClass().getSimpleName());
        }
    }

    private static void captureInternal(DropBoxManager db) throws ErrnoException, IOException {
        File dir = new File(Environment.getDataSystemDirectory(), "cloyuri_boot_history");
        try {
            Os.mkdir(dir.getPath(), 0700);
        } catch (ErrnoException e) {
            if (e.errno != OsConstants.EEXIST) throw e;
        }
        StructStat st = Os.lstat(dir.getPath());
        if (!OsConstants.S_ISDIR(st.st_mode) || st.st_uid != Process.SYSTEM_UID
                || (st.st_mode & 077) != 0) {
            return;
        }

        final String bootId;
        try (InputStream in = new FileInputStream("/proc/sys/kernel/random/boot_id")) {
            bootId = new String(in.readNBytes(64), StandardCharsets.US_ASCII).trim();
        }
        if (!bootId.matches("[a-f0-9]{8}(-[a-f0-9]{4}){3}-[a-f0-9]{12}")) return;
        final String header = "version=1\nboot_id=" + bootId + "\n";
        final AtomicFile current = new AtomicFile(slot(dir, 0));
        try (InputStream in = current.openRead()) {
            if (new String(in.readNBytes(header.length()), StandardCharsets.US_ASCII)
                    .equals(header)) return;
        } catch (java.io.FileNotFoundException e) {
            // First snapshot.
        }

        final long now = System.currentTimeMillis();
        final long bootWall = now - SystemClock.elapsedRealtime();
        final long deadline = SystemClock.elapsedRealtime() + WORK_BUDGET_MS;
        final ByteArrayOutputStream records = new ByteArrayOutputStream();
        final StringBuilder manifest = new StringBuilder(header);
        manifest.append("source=system-owned Android DropBox\n")
                .append("estimated_boot_wall_ms=").append(bootWall).append('\n')
                .append("previous_window_ms=").append(LOOKBACK_MS).append('\n')
                .append("time_attribution=estimated_realtime; wall clock may adjust\n")
                .append("generic_tombstones=stock-only; mixed app and system scope\n");
        if (db == null || bootWall < LOOKBACK_MS) {
            manifest.append("dropbox=").append(db == null ? "service-unavailable" : "clock-unusable")
                    .append('\n');
        } else {
            for (String tag : PREVIOUS_TAGS) {
                copyTag(db, tag, bootWall - LOOKBACK_MS, bootWall - 1, deadline, records, manifest);
            }
            for (String tag : BOOT_DIAGNOSTIC_TAGS) {
                copyTag(db, tag, bootWall - 1, now, deadline, records, manifest);
            }
        }
        FileOutputStream out = current.startWrite();
        try {
            Os.fchmod(out.getFD(), 0600);
            write(out, manifest.toString());
            write(out, "\n-- diagnostics by exact byte length --\n");
            records.writeTo(out);
            out.getFD().sync();
            for (int i = SLOTS - 1; i > 0; --i) {
                final File from = slot(dir, i - 1);
                final File to = slot(dir, i);
                if (from.exists()) {
                    Os.rename(from.getPath(), to.getPath());
                } else if (to.exists() && !to.delete()) {
                    throw new IOException("Unable to rotate diagnostic slot");
                }
            }
            current.finishWrite(out);
        } catch (IOException | ErrnoException | RuntimeException e) {
            current.failWrite(out);
            throw e;
        }
    }

    private static File slot(File dir, int num) {
        return new File(dir, "boot-" + num + ".dropbox");
    }

    private static void copyTag(DropBoxManager db, String tag, long cursor, long until,
            long deadline, ByteArrayOutputStream records, StringBuilder manifest) throws IOException {
        manifest.append("tag=").append(tag);
        try {
            if (!db.isTagEnabled(tag)) {
                manifest.append(" status=disabled\n");
                return;
            }
            int count = 0;
            int captured = 0;
            String coverage = "exhausted-or-unavailable";
            for (; count < MAX_PER_TAG; ++count) {
                if (SystemClock.elapsedRealtime() >= deadline) {
                    coverage = "deadline";
                    break;
                }
                // Reserve a small margin for the framing strings.
                int remaining = DATA_CAP - records.size() - 512;
                if (remaining <= 0) {
                    coverage = "total-quota";
                    break;
                }
                try (DropBoxManager.Entry e = db.getNextEntry(tag, cursor)) {
                    if (e == null) break;
                    long timestamp = e.getTimeMillis();
                    if (timestamp > until || timestamp <= cursor) break;
                    cursor = timestamp;
                    int cap = Math.min(remaining, ENTRY_CAP);
                    try (InputStream in = e.getInputStream()) {
                        if (in == null) {
                            manifest.append(" empty_timestamp_ms=").append(timestamp);
                            continue;
                        }
                        byte[] bytes = in.readNBytes(cap + 1);
                        int length = Math.min(bytes.length, cap);
                        if (length == 0) {
                            manifest.append(" empty_timestamp_ms=").append(timestamp);
                            continue;
                        }
                        write(records, "-- " + tag + " timestamp_ms=" + timestamp
                                + " bytes=" + length + " truncated=" + (length < bytes.length)
                                + " --\n");
                        records.write(bytes, 0, length);
                        write(records, "\n-- end entry --\n");
                        captured++;
                    } catch (IOException eRead) {
                        manifest.append(" unreadable_timestamp_ms=").append(timestamp);
                    }
                }
            }
            if (count == MAX_PER_TAG) coverage = "per-tag-count-cap";
            manifest.append(" captured=").append(captured).append(" limit=").append(coverage)
                    .append('\n');
        } catch (SecurityException e) {
            manifest.append(" status=inaccessible\n");
        } catch (RuntimeException e) {
            manifest.append(" status=service-error\n");
        }
    }

    private static void write(java.io.OutputStream out, String value) throws IOException {
        out.write(value.getBytes(StandardCharsets.UTF_8));
    }
}
