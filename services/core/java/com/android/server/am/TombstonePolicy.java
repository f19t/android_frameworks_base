/* SPDX-License-Identifier: Apache-2.0 */
package com.android.server.am;

/** Pure policy shared by system_server and the device/host regression tests. */
final class TombstonePolicy {
    static final int KEEP_LIMIT = 3;
    static final long KEEP_MS = 30 * 60_000L;
    static final long FAILURE_WINDOW_MS = 24 * 60 * 60_000L;
    /** 0 表示跟随系统原生的冻结时间。 */
    static final int DELAY_FOLLOW_SYSTEM = 0;
    static final int MIN_DELAY_SEC = 10;
    static final int MAX_DELAY_SEC = 300;
    /** 旧版的默认值，旧文件里的 30 分不清是默认还是用户选的，一律当作默认。 */
    static final int LEGACY_DEFAULT_DELAY_SEC = 30;
    /** 与 ProcessStats.ADJ_MEM_FACTOR_MODERATE 一致，写成常量是为了能脱离框架测试。 */
    static final int MAX_KEEP_MEM_FACTOR = 1;
    private static final long MIN_RSS_LIMIT_KB = 512 * 1024L;
    private static final long MAX_RSS_LIMIT_KB = 1024 * 1024L;

    private TombstonePolicy() {}

    static long freezeDelay(boolean strict, long nativeMs, long configuredMs) {
        return strict ? Math.max(nativeMs, configuredMs) : nativeMs;
    }

    static int normalizeDelaySec(int seconds) {
        if (seconds <= DELAY_FOLLOW_SYSTEM) return DELAY_FOLLOW_SYSTEM;
        return Math.max(MIN_DELAY_SEC, Math.min(MAX_DELAY_SEC, seconds));
    }

    static int loadDelaySec(int saved, boolean legacyFile) {
        return legacyFile && saved == LEGACY_DEFAULT_DELAY_SEC
                ? DELAY_FOLLOW_SYSTEM : normalizeDelaySec(saved);
    }

    /** 轻度压力下继续保留，更严重时把内存让给前台。 */
    static boolean keepAllowed(int memFactor) {
        return memFactor <= MAX_KEEP_MEM_FACTOR;
    }

    /** 单个进程的保留上限取总内存的十分之一，限制在 512 MiB 到 1 GiB 之间。 */
    static long rssLimitKb(long totalMemoryBytes) {
        return Math.max(MIN_RSS_LIMIT_KB,
                Math.min(MAX_RSS_LIMIT_KB, totalMemoryBytes / 1024 / 10));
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
            boolean keepAllowed, long remaining, long rssKb, long rssLimitKb) {
        if (original < min || original > max) return original;
        if (reclaim) return max;
        if (!keep || !keepAllowed || remaining <= 0 || rssKb > rssLimitKb) return original;
        // Prefer the recent UI process, leaving the best slot to Android's current MRU.
        return Math.min(original, min + 1);
    }

    static boolean blockChain(boolean callerBackground, boolean targetCachedOrGone,
            boolean protectedCaller, boolean protectedTarget) {
        return callerBackground && targetCachedOrGone && !protectedCaller && !protectedTarget;
    }
}
