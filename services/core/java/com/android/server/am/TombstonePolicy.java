/* SPDX-License-Identifier: Apache-2.0 */
package com.android.server.am;

/** Pure policy shared by system_server and the device/host regression tests. */
final class TombstonePolicy {
    static final int KEEP_LIMIT = 3;
    static final long KEEP_MS = 30 * 60_000L;
    static final long FAILURE_WINDOW_MS = 24 * 60 * 60_000L;
    static final long MAX_RSS_KB = 512 * 1024L;

    private TombstonePolicy() {}

    static long freezeDelay(boolean strict, long nativeMs, long configuredMs) {
        return strict ? Math.max(nativeMs, configuredMs) : nativeMs;
    }

    static boolean canFreeze(boolean nativeCpuRequired, boolean veto) {
        return !nativeCpuRequired && !veto;
    }

    static boolean repeatedFailure(long previous, long now) {
        return previous > 0 && now >= previous && now - previous <= FAILURE_WINDOW_MS;
    }

    static boolean canAddKeep(int count, boolean alreadyKept) {
        return alreadyKept || count < KEEP_LIMIT;
    }

    static long remainingMs(long lastTop, long now) {
        if (lastTop <= 0 || now < lastTop) return 0;
        return Math.max(0L, KEEP_MS - (now - lastTop));
    }

    static int cachedAdj(int original, int min, int max, boolean keep, boolean reclaim,
            boolean normalMemory, long remaining, long rssKb) {
        if (original < min || original > max) return original;
        if (reclaim) return max;
        if (!keep || !normalMemory || remaining <= 0 || rssKb > MAX_RSS_KB) return original;
        // Prefer the recent UI process, leaving the best slot to Android's current MRU.
        return Math.min(original, min + 1);
    }

    static boolean blockChain(boolean callerBackground, boolean targetCachedOrGone,
            boolean protectedCaller, boolean protectedTarget) {
        return callerBackground && targetCachedOrGone && !protectedCaller && !protectedTarget;
    }
}
