/* SPDX-License-Identifier: Apache-2.0 */
package android.app;

/** @hide Array positions correspond to the PIDs in the request. Negative values are unavailable. */
parcelable CloyuriProcessUsage {
    float totalCpuPercent;
    int gpuBusyPercent;
    int[] uids;
    float[] cpuPercentOfOneCore;
    long[] residentKiB;
    long[] cachedStartSequences;
}
