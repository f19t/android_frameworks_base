/* SPDX-License-Identifier: Apache-2.0 */
package com.android.server.am;

/** Pure policy shared by system_server and the device/host regression tests. */
final class TombstonePolicy {
    static final int KEEP_LIMIT = 3;
    static final long KEEP_MS = 30 * 60_000L;
    static final long FAILURE_WINDOW_MS = 24 * 60 * 60_000L;
    /** 0 表示退出后立刻冻结。 */
    static final int DELAY_IMMEDIATE = 0;
    static final int MIN_DELAY_SEC = 10;
    static final int MAX_DELAY_SEC = 300;
    /** 旧版的默认值，旧文件里的 30 分不清是默认还是用户选的，一律当作默认。 */
    static final int LEGACY_DEFAULT_DELAY_SEC = 30;
    /** 与 ProcessStats.ADJ_MEM_FACTOR_MODERATE 一致，写成常量是为了能脱离框架测试。 */
    static final int MAX_KEEP_MEM_FACTOR = 1;
    /** 离开前台后多久以内算“刚退出”。应用停止页面最多要 11 秒，留一点余量。 */
    static final long EXIT_WINDOW_MS = 15_000L;
    /** 从这个版本起，规则文件只保存用户选过的档位，没有保存的按默认档位处理。 */
    static final int AUTO_TIER_STORE_VERSION = 3;
    private static final int SERVICE_ADJ = 500;
    private static final int PREVIOUS_APP_ADJ = 700;
    private static final int SERVICE_B_ADJ = 800;
    private static final int CACHED_APP_MIN_ADJ = 900;
    private static final long MIN_RSS_LIMIT_KB = 512 * 1024L;
    private static final long MAX_RSS_LIMIT_KB = 1024 * 1024L;

    private TombstonePolicy() {}

    /**
     * 用户刚退出时按设置的时间冻结。在后台被广播、任务等唤醒的，处理完仍留出原生的等待时间，
     * 让它把收到的内容处理完。
     */
    static long freezeDelay(boolean strict, long nativeMs, long configuredMs, boolean justExited) {
        if (!strict) return nativeMs;
        return justExited ? configuredMs : Math.max(nativeMs, configuredMs);
    }

    static boolean justExited(long lastTop, long now) {
        return lastTop > 0 && now >= lastTop && now - lastTop <= EXIT_WINDOW_MS;
    }

    /**
     * 退出后可以冻结的优先级：缓存，以及系统额外保留约一分钟的“上一个应用”和后台服务。
     * 前台、可见、用户能感知到的，以及桌面、备份等其他优先级都不冻结。
     */
    static boolean exitFreezable(int adj) {
        return adj >= CACHED_APP_MIN_ADJ || adj == PREVIOUS_APP_ADJ
                || adj == SERVICE_ADJ || adj == SERVICE_B_ADJ;
    }

    /** 旧文件会给只有拦截计数的应用也写上“系统默认”，那不是用户选的。自动降级的要保留。 */
    static boolean isChosenTier(int storeVersion, boolean nativeTier, boolean downgraded) {
        return storeVersion >= AUTO_TIER_STORE_VERSION || !nativeTier || downgraded;
    }

    static int normalizeDelaySec(int seconds) {
        if (seconds <= DELAY_IMMEDIATE) return DELAY_IMMEDIATE;
        return Math.max(MIN_DELAY_SEC, Math.min(MAX_DELAY_SEC, seconds));
    }

    static int loadDelaySec(int saved, boolean legacyFile) {
        return legacyFile && saved == LEGACY_DEFAULT_DELAY_SEC
                ? DELAY_IMMEDIATE : normalizeDelaySec(saved);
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
