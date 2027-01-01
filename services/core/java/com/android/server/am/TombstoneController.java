/*
 * Copyright (C) 2026 f19t
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.android.server.am;

import android.Manifest;
import android.annotation.NonNull;
import android.annotation.Nullable;
import android.app.ActivityManager;
import android.app.ActivityManagerInternal;
import android.app.ITombstoneManager;
import android.app.TombstoneApp;
import android.content.BroadcastReceiver;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.UserInfo;
import android.database.ContentObserver;
import android.media.AudioManager;
import android.media.AudioPlaybackConfiguration;
import android.net.Uri;
import android.os.Binder;
import android.os.Environment;
import android.os.Handler;
import android.os.PowerExemptionManager;
import android.os.Process;
import android.os.SystemClock;
import android.os.SystemProperties;
import android.os.UserHandle;
import android.os.UserManager;
import android.provider.Settings;
import android.util.ArrayMap;
import android.util.ArraySet;
import android.util.AtomicFile;
import android.util.Slog;
import android.util.SparseBooleanArray;
import android.util.SparseIntArray;

import com.android.internal.annotations.GuardedBy;
import com.android.internal.os.BackgroundThread;
import com.android.server.am.psc.Constants;
import com.android.server.am.psc.ProcessRecordInternal;
import com.android.server.notification.PushController;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 墓碑策略与链式启动拦截控制器。
 *
 * <p>用户安装的应用默认“退出即冻结”，系统应用和本系统自带的应用默认按原生规则处理。
 *
 * <p>规则按主用户保存于 {@code /data/system/users/<userId>/ext_tombstone.json}，
 * 不写入 {@code Settings.Secure}。总开关 {@code ext_features_enabled} 或功能开关
 * {@code ext_tombstone} 关闭时完全退回系统原生冻结与关联校验行为。
 */
public final class TombstoneController extends ITombstoneManager.Stub {
    private static final String TAG = "Tombstone";

    public static final int POLICY_NEVER_FREEZE = -1;
    public static final int POLICY_DEFAULT = 0;

    public static final int FREEFORM_STATE_NONE = 0;
    public static final int FREEFORM_STATE_VISIBLE = 1;
    public static final int FREEFORM_STATE_EDGE_DOCKED = 2;
    private static final long EDGE_FREEZE_DELAY_MS = 180_000L;

    private static final String KEY_MASTER = "ext_features_enabled";
    private static final String KEY_ENABLED = "ext_tombstone";
    private static final String SYS_PROP = "sys." + KEY_ENABLED;
    private static final String FILE_NAME = "ext_tombstone.json";

    /** 规则文件的格式版本。版本 2 起宽限秒数可以为 0，版本 3 起只保存用户选过的档位。 */
    private static final int STORE_VERSION = 3;
    private static final int DELAY_STORE_VERSION = 2;
    private static final int MATCH_ALL_STATES = PackageManager.MATCH_DISABLED_COMPONENTS
            | PackageManager.MATCH_DIRECT_BOOT_AWARE
            | PackageManager.MATCH_DIRECT_BOOT_UNAWARE;
    /** 本系统自带的应用，不参与默认冻结。 */
    private static final String OWN_PACKAGE_PREFIX = "org.f19t.";
    private static final long BLOCK_DEBOUNCE_MS = 1000L;
    private static final long SAVE_THROTTLE_MS = 10_000L;

    /** 不允许设为严格档、且作为发起方始终放行的关键包名。 */
    private static final Set<String> HARD_EXEMPT_PACKAGES = new ArraySet<>(Arrays.asList(
            "com.google.android.gms",
            "com.google.android.gsf",
            "com.android.vending",
            "com.xiaomi.xmsf",
            "top.trumeet.mipush"
    ));

    private static volatile boolean sActive = false;
    private static volatile boolean sChainBlockEnabled = true;
    private static volatile long sStrictDelayMs = 0L;
    private static volatile SparseIntArray sUidTiers = new SparseIntArray();
    /** 用户安装的应用，链式启动只拦它们发起的。 */
    private static volatile SparseBooleanArray sUserAppUids = new SparseBooleanArray();
    private static volatile Map<Integer, AppKey> sUidToKey = Collections.emptyMap();
    private static volatile String sDefaultImePackage = null;
    private static volatile Set<Integer> sActiveAudioUids = Collections.emptySet();
    private static volatile SparseIntArray sUidMemory = new SparseIntArray();
    private static volatile boolean sKeepAllowed = true;
    // Accessed under AMS lock only. One timeout per recently used, protected main process.
    private final Map<Integer, Long> mKeepDeadlines = new HashMap<>();
    private static final Set<Integer> sFreeformVisibleUids = ConcurrentHashMap.newKeySet();
    private static final ConcurrentHashMap<Integer, Long> sEdgeDockDeadlinesMs =
            new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<Integer, AtomicInteger> sBlockedCounts =
            new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<Integer, Long> sLastBlockTimeMs =
            new ConcurrentHashMap<>();
    private static volatile TombstoneController sInstance;

    private final ActivityManagerService mAm;
    private final Context mContext;
    private final long mRssLimitKb = TombstonePolicy.rssLimitKb(Process.getTotalMemory());
    private final Handler mBgHandler = BackgroundThread.getHandler();

    private final Object mLock = new Object();
    @GuardedBy("mLock")
    private int mOwnerUserId = UserHandle.USER_SYSTEM;
    @GuardedBy("mLock")
    private boolean mActiveSetting = true;
    @GuardedBy("mLock")
    private boolean mChainBlockSetting = true;
    @GuardedBy("mLock")
    private int mStrictDelaySec = TombstonePolicy.DELAY_IMMEDIATE;
    @GuardedBy("mLock")
    private final ArrayMap<AppKey, Integer> mTiers = new ArrayMap<>();
    /** 默认“退出即冻结”的应用。mTiers 里有用户的选择时以用户的为准。 */
    @GuardedBy("mLock")
    private Set<AppKey> mAutoStrict = Collections.emptySet();
    @GuardedBy("mLock")
    private final ArrayMap<AppKey, Integer> mMemory = new ArrayMap<>();
    @GuardedBy("mLock")
    private final ArrayMap<AppKey, Long> mLastFailure = new ArrayMap<>();
    @GuardedBy("mLock")
    private final Set<AppKey> mDowngraded = new ArraySet<>();
    @GuardedBy("mLock")
    private final ArrayMap<AppKey, Integer> mSavedCounts = new ArrayMap<>();
    @GuardedBy("mLock")
    private boolean mSaveScheduled = false;

    private final Runnable mSaveRunnable = this::flushSave;

    private static final class AppKey {
        final String packageName;
        final int userId;

        AppKey(String packageName, int userId) {
            this.packageName = packageName;
            this.userId = userId;
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) return true;
            if (!(o instanceof AppKey other)) return false;
            return userId == other.userId && Objects.equals(packageName, other.packageName);
        }

        @Override
        public int hashCode() {
            return Objects.hash(packageName, userId);
        }
    }

    TombstoneController(@NonNull ActivityManagerService am, @NonNull Context context) {
        mAm = am;
        mContext = context;
        sInstance = this;
    }

    void systemReady() {
        SystemProperties.set(SYS_PROP, "1");
        synchronized (mLock) {
            loadLocked(mOwnerUserId);
            updateDefaultImeLocked();
            rebuildSnapshotLocked();
        }

        final ContentResolver resolver = mContext.getContentResolver();
        final ContentObserver observer = new ContentObserver(mBgHandler) {
            @Override
            public void onChange(boolean selfChange) {
                synchronized (mLock) {
                    updateDefaultImeLocked();
                    rebuildSnapshotLocked();
                }
                scheduleReevaluateFreeze();
            }
        };
        resolver.registerContentObserver(Settings.Secure.getUriFor(KEY_MASTER),
                false, observer, UserHandle.USER_ALL);
        resolver.registerContentObserver(Settings.Secure.getUriFor(KEY_ENABLED),
                false, observer, UserHandle.USER_ALL);
        resolver.registerContentObserver(
                Settings.Secure.getUriFor(Settings.Secure.DEFAULT_INPUT_METHOD),
                false, observer, UserHandle.USER_ALL);

        registerAudioPlaybackCallback();
        registerPackageReceiver();
    }

    private void registerAudioPlaybackCallback() {
        final AudioManager audio = mContext.getSystemService(AudioManager.class);
        if (audio == null) {
            return;
        }
        audio.registerAudioPlaybackCallback(new AudioManager.AudioPlaybackCallback() {
            @Override
            public void onPlaybackConfigChanged(List<AudioPlaybackConfiguration> configs) {
                final Set<Integer> next = ConcurrentHashMap.newKeySet();
                if (configs != null) {
                    for (AudioPlaybackConfiguration cfg : configs) {
                        if (cfg != null && cfg.isActive()) {
                            next.add(cfg.getClientUid());
                        }
                    }
                }
                if (!next.equals(sActiveAudioUids)) {
                    sActiveAudioUids = next;
                    if (sActive) scheduleReevaluateFreeze();
                }
            }
        }, mBgHandler);
    }

    private void registerPackageReceiver() {
        final IntentFilter filter = new IntentFilter(Intent.ACTION_PACKAGE_REMOVED);
        filter.addAction(Intent.ACTION_PACKAGE_ADDED);
        filter.addDataScheme("package");
        mContext.registerReceiverAsUser(new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                if (Intent.ACTION_PACKAGE_REMOVED.equals(intent.getAction())
                        && intent.getBooleanExtra(Intent.EXTRA_REPLACING, false)) {
                    return;
                }
                final Uri data = intent.getData();
                if (data == null) return;
                final String pkg = data.getSchemeSpecificPart();
                final int uid = intent.getIntExtra(Intent.EXTRA_UID, -1);
                if (uid < 0) return;
                final int userId = UserHandle.getUserId(uid);
                if (pkg == null) return;
                synchronized (mLock) {
                    final AppKey key = new AppKey(pkg, userId);
                    if (Intent.ACTION_PACKAGE_REMOVED.equals(intent.getAction())) {
                        mTiers.remove(key);
                        mMemory.remove(key);
                        mLastFailure.remove(key);
                        mDowngraded.remove(key);
                        mSavedCounts.remove(key);
                        sBlockedCounts.remove(uid);
                        sLastBlockTimeMs.remove(uid);
                        sFreeformVisibleUids.remove(uid);
                        sEdgeDockDeadlinesMs.remove(uid);
                        scheduleSaveLocked(0);
                    }
                    rebuildSnapshotLocked();
                }
                scheduleReevaluateFreeze();
            }
        }, UserHandle.ALL, filter, null, mBgHandler);
    }

    /** Only veto freezing. Android owns the final CPU-capability and dependency checks. */
    public static int evaluateFreezePolicy(@Nullable ProcessRecordInternal proc) {
        if (!sActive || !(proc instanceof ProcessRecord pr)) return POLICY_DEFAULT;
        final int uid = policyUid(pr);
        final int tier = sUidTiers.get(uid, TombstoneApp.TIER_DEFAULT);
        if (tier == TombstoneApp.TIER_UNRESTRICTED || isFreeformExemptUid(uid)) {
            return POLICY_NEVER_FREEZE;
        }
        if (tier != TombstoneApp.TIER_STRICT) return POLICY_DEFAULT;
        if (pr.isPersistent() || pr.isDebugging() || pr.hasActiveInstrumentation()
                || pr.getHasForegroundActivities() || pr.getHasTopUi() || pr.getHasOverlayUi()
                || !TombstonePolicy.exitFreezable(pr.getCurAdj())
                || pr.getReceivers().isReceivingBroadcast()
                || pr.getServices().hasExecutingServices() || pr.getServices().hasForegroundServices()
                || (pr.getUidRecord() != null && pr.getUidRecord().isCurAllowListed())
                || isProtectedUid(uid) || Objects.equals(pr.getPackageName(), sDefaultImePackage)) {
            return POLICY_NEVER_FREEZE;
        }
        for (int i = pr.getServices().numberOfRunningServices() - 1; i >= 0; --i) {
            final String permission = pr.getServices().getRunningServiceAt(i).permission;
            if (Manifest.permission.BIND_VPN_SERVICE.equals(permission)
                    || Manifest.permission.BIND_ACCESSIBILITY_SERVICE.equals(permission)
                    // 手环等应用靠读取通知工作，原生允许冻结空闲的通知监听服务。
                    || Manifest.permission.BIND_NOTIFICATION_LISTENER_SERVICE.equals(permission)) {
                return POLICY_NEVER_FREEZE;
            }
        }
        return POLICY_DEFAULT;
    }

    /** 隔离进程（例如网页渲染进程）跟随使用它的应用。 */
    private static int policyUid(ProcessRecordInternal proc) {
        return UserHandle.isIsolated(proc.uid) ? proc.getApplicationUid() : proc.uid;
    }

    /**
     * 系统会给“上一个应用”和启动过后台服务的应用保留约一分钟 CPU 资格。用户已经离开的应用不给。
     * 播放、前台服务、处理广播等另有明确的 CPU 资格，由 OomAdjuster 单独判断，不受影响。
     *
     * <p>按整个应用判断是否离开。页面还没停止，或者应用的其他进程还在前台时，
     * 它的服务进程也不能冻结，否则应用调用自己的服务会失败。
     */
    public static boolean dropsIdleCpuTime(ProcessRecordInternal proc, int adj) {
        if (!sActive || !TombstonePolicy.exitFreezable(adj)
                || proc.getMaxAdj() < Constants.CACHED_APP_MIN_ADJ) {
            return false;
        }
        final int uid = policyUid(proc);
        return isStrictUid(uid) && !isProtectedUid(uid) && !hasActiveSibling(proc, uid);
    }

    /**
     * 应用的其他进程是否还在使用。持有 AMS 锁时调用。
     *
     * <p>不看进程自己：计算到这里时，它自己的前台页面标记和进程状态还是上一次的值。
     * 它有没有前台页面由优先级和明确的 CPU 资格决定。
     */
    private static boolean hasActiveSibling(ProcessRecordInternal proc, int uid) {
        final TombstoneController inst = sInstance;
        if (inst == null) return true;
        final UidRecord record = inst.mAm.mProcessList.getUidRecordLOSP(uid);
        if (record == null) return false;
        for (int i = record.getNumOfProcs() - 1; i >= 0; --i) {
            final ProcessRecord other = record.getProcessRecordByIndex(i);
            if (other != proc && (other.getHasForegroundActivities()
                    || !ActivityManager.isProcStateBackground(other.getSetProcState()))) {
                return true;
            }
        }
        return false;
    }

    private static boolean isProtectedUid(int uid) {
        return sActiveAudioUids.contains(uid) || isFreeformExemptUid(uid)
                || PushController.isTemporarilyUnfrozen(uid);
    }

    public static boolean isStrictUid(int uid) {
        return sActive && sUidTiers.get(uid, TombstoneApp.TIER_DEFAULT)
                == TombstoneApp.TIER_STRICT;
    }

    static boolean isEnabled() {
        return sActive;
    }

    /** 是否设置了退出后的等待时间。没有设置时，沿用原生的立即冻结路径。 */
    static boolean hasExtraDelay(ProcessRecordInternal proc) {
        return sStrictDelayMs > 0 && isStrictUid(policyUid(proc));
    }

    public static boolean canFreeze(ProcessRecordInternal proc, boolean nativeCpuRequired) {
        return TombstonePolicy.canFreeze(nativeCpuRequired,
                evaluateFreezePolicy(proc) == POLICY_NEVER_FREEZE);
    }

    static String diagnostics() {
        return "ext_tombstone_v4 active=" + sActive + " chain=" + (sActive && sChainBlockEnabled)
                + " delayMs=" + sStrictDelayMs + " freezeRules=" + sUidTiers.size()
                + " memoryRules=" + sUidMemory.size() + " keepAllowed=" + sKeepAllowed;
    }

    static boolean shouldRecheck(ProcessRecordInternal proc) {
        final int uid = policyUid(proc);
        return sActive && (sUidTiers.indexOfKey(uid) >= 0 || isFreeformExemptUid(uid));
    }

    /** 持有 AMS 锁时调用。 */
    static long freezeDelay(ProcessRecord proc, long nativeDelay) {
        final TombstoneController inst = sInstance;
        final int uid = policyUid(proc);
        if (inst == null || !isStrictUid(uid)) return nativeDelay;
        final UidRecord record = inst.mAm.mProcessList.getUidRecordLOSP(uid);
        final long now = SystemClock.uptimeMillis();
        long lastTop = proc.getLastTopTime();
        final int count = record != null ? record.getNumOfProcs() : 0;
        for (int i = count - 1; i >= 0; --i) {
            final ProcessRecord each = record.getProcessRecordByIndex(i);
            // 直接从前台变为停止时，系统在这之后才更新离开时间。
            final boolean leaving = each.getSetProcState() == ActivityManager.PROCESS_STATE_TOP
                    && !each.getHasForegroundActivities();
            lastTop = Math.max(lastTop, leaving ? now : each.getLastTopTime());
        }
        final boolean justExited = TombstonePolicy.justExited(lastTop, now);
        // 退出时系统往往只重新计算主进程，推送等没有绑定关系的进程要再算一次才会一起冻结。
        if (justExited && count > 1) inst.scheduleReevaluateFreeze();
        return TombstonePolicy.freezeDelay(true, nativeDelay, sStrictDelayMs, justExited);
    }

    /**
     * 用户回到应用时，先解冻它的服务进程，再让主进程运行。系统这时往往只重新计算主进程，
     * 主进程调用还冻着的服务会失败，系统还会结束那个服务进程。持有 AMS 锁和进程锁时调用。
     */
    static void onProcessActiveLSP(ActivityManagerService am, ProcessRecordInternal proc) {
        if (!sActive || !proc.getHasForegroundActivities() || !isStrictUid(proc.uid)) return;
        final UidRecord record = am.mProcessList.getUidRecordLOSP(proc.uid);
        if (record == null) return;
        boolean changed = false;
        for (int i = record.getNumOfProcs() - 1; i >= 0; --i) {
            final ProcessRecord other = record.getProcessRecordByIndex(i);
            // 已经进入缓存的由系统自己处理。只管已冻结的，解冻后至少 10 秒才会再冻结，不会反复触发。
            if (other == proc || !other.isFrozen()
                    || other.getCurAdj() >= Constants.CACHED_APP_MIN_ADJ) {
                continue;
            }
            am.getCachedAppOptimizer().unfreezeTemporarily(other,
                    CachedAppOptimizer.UNFREEZE_REASON_ACTIVITY);
            changed = true;
        }
        final TombstoneController inst = sInstance;
        if (changed && inst != null) inst.scheduleReevaluateFreeze();
    }

    /** PushController calls after validating the sender. No binder or PM calls on this path. */
    public static void onPushWindow(int uid) {
        final TombstoneController inst = sInstance;
        if (inst == null || !isStrictUid(uid)) return;
        inst.scheduleReevaluateFreeze();
        inst.mBgHandler.postDelayed(inst::scheduleReevaluateFreeze,
                PushController.TEMP_UNFREEZE_DURATION_MS);
    }

    /** 内存等级在轻度以内来回变化时不用重新计算，只在跨过撤销保留的界限时触发。 */
    static void onMemoryLevelChanged(int memFactor) {
        final boolean keepAllowed = TombstonePolicy.keepAllowed(memFactor);
        if (sKeepAllowed == keepAllowed) return;
        sKeepAllowed = keepAllowed;
        final TombstoneController inst = sInstance;
        if (inst != null && sActive && sUidMemory.size() != 0) inst.scheduleReevaluateFreeze();
    }

    /** Called under the AMS lock only for cached UI processes with no connection grouping. */
    public static int adjustCachedUi(ProcessRecordInternal proc, int adj) {
        final TombstoneController inst = sInstance;
        if (inst == null || !sActive) return adj;
        final int uid = proc.uid;
        final int policy = sUidMemory.get(uid, TombstoneApp.MEMORY_DEFAULT);
        if (policy == TombstoneApp.MEMORY_DEFAULT || uid != proc.getApplicationUid()
                || !proc.processName.equals(proc.getPackageName())) return adj;
        final long now = SystemClock.uptimeMillis();
        final long remaining = TombstonePolicy.remainingMs(proc.getLastTopTime(), now);
        final int result = TombstonePolicy.cachedAdj(adj, Constants.CACHED_APP_MIN_ADJ,
                Constants.CACHED_APP_MAX_ADJ, policy == TombstoneApp.MEMORY_KEEP,
                policy == TombstoneApp.MEMORY_RECLAIM, sKeepAllowed, remaining,
                proc.getLastRss(), inst.mRssLimitKb);
        if (result < adj && inst.mKeepDeadlines.getOrDefault(uid, 0L) <= now) {
            // Re-evaluate at expiry even if the user does nothing. A new visit refreshes the
            // last-top timestamp, so an older timeout can only cause another evaluation.
            inst.mKeepDeadlines.put(uid, now + remaining);
            inst.mAm.mHandler.postDelayed(() -> {
                synchronized (inst.mAm) {
                    inst.mKeepDeadlines.remove(uid);
                }
                if (sActive) inst.scheduleReevaluateFreeze();
            }, remaining);
        }
        return result;
    }

    /** One notification per actual kill, independent of the optional statistics service. */
    static void onFreezerKill(ProcessRecord proc) {
        final TombstoneController inst = sInstance;
        final int uid = proc.uid;
        if (inst == null || !isStrictUid(uid)) return;
        final AppKey key = sUidToKey.get(uid);
        if (key == null || !key.packageName.equals(proc.getPackageName())) return;
        final long now = System.currentTimeMillis();
        inst.mBgHandler.post(() -> {
            synchronized (inst.mLock) {
                if (!isStrictUid(uid) || !key.equals(sUidToKey.get(uid))) return;
                final Long previous = inst.mLastFailure.put(key, now);
                if (previous != null && TombstonePolicy.repeatedFailure(previous, now)) {
                    inst.syncLiveCountsLocked();
                    inst.mTiers.put(key, TombstoneApp.TIER_DEFAULT);
                    inst.mDowngraded.add(key);
                    inst.rebuildSnapshotLocked();
                    inst.scheduleReevaluateFreeze();
                }
                inst.scheduleSaveLocked(0);
            }
        });
    }

    private static boolean isAllowlisted(ActivityManagerService am, int uid) {
        final UidRecord record = am.mProcessList.getUidRecordLOSP(uid);
        return record != null && record.isCurAllowListed();
    }

    /**
     * 选了 FCM 或不使用小米推送的应用，与 xmsf 互相不能连接。
     * 供 {@link ActivityManagerService#validateAssociationAllowedPerSystemLocked} 对所有关联类型调用。
     */
    static boolean isPushBlocked(@Nullable String pkg1, int uid1,
            @Nullable String pkg2, int uid2) {
        return uid1 != uid2 && UserHandle.isApp(uid1) && UserHandle.isApp(uid2)
                && PushController.isXmsfBlocked(pkg1, uid1, pkg2, uid2);
    }

    /**
     * 链式启动校验。只拦用户安装的应用在后台发起的，系统应用发送的下载完成、日历提醒等都放行。
     * 调用方或目标方处于前台/可见态时一律放行，避免影响登录、分享与支付。
     *
     * <p>广播由 {@link ActivityManagerService#validateAssociationAllowedPerSystemLocked} 调用，
     * 拦下后只是跳过投递。服务和 ContentProvider 由 ActiveServices、ContentProviderHelper
     * 在查找时调用，拦下后按“找不到”返回。走关联校验会给发起方抛 SecurityException，
     * 没有捕获的应用会崩溃。
     */
    public static boolean shouldAllowAssociationLocked(
            @NonNull ActivityManagerService am,
            @Nullable String pkg1, int uid1,
            @Nullable String pkg2, int uid2) {
        if (uid1 == uid2 || !UserHandle.isApp(uid1) || !UserHandle.isApp(uid2)) {
            return true;
        }
        // 已验签的小米推送服务（xmsf）唤醒第三方应用时放行，并临时解冻、授予短时有界电源豁免。
        // 不受墓碑和链式拦截开关影响：系统自带的后台启动限制和冻结一直存在，没有豁免应用就起不了推送服务。
        if (PushController.XMSF_PACKAGE.equals(pkg1)
                && PushController.shouldAllowXmsfWakeup(uid1, pkg2, uid2)) {
            if (PushController.shouldGrantTempAllowlist(uid2)) {
                am.tempAllowlistUidLocked(
                        uid2,
                        PushController.TEMP_UNFREEZE_DURATION_MS,
                        PowerExemptionManager.REASON_PUSH_MESSAGING,
                        "ext-push",
                        PowerExemptionManager.TEMPORARY_ALLOW_LIST_TYPE_FOREGROUND_SERVICE_NOT_ALLOWED,
                        uid1);
            }
            return true;
        }
        if (!sActive || !sChainBlockEnabled || pkg1 == null || pkg2 == null) {
            return true;
        }
        if (sUidTiers.get(uid2, TombstoneApp.TIER_DEFAULT) != TombstoneApp.TIER_STRICT) {
            return true;
        }
        // 没通过校验的 xmsf 不享受下面的固定豁免。
        if (PushController.XMSF_PACKAGE.equals(pkg1)) {
            recordBlockedWakeup(pkg1, pkg2, uid2);
            return false;
        }
        if (!sUserAppUids.get(uid1) || isHardExemptPackage(pkg1) || isHardExemptPackage(pkg2)) {
            return true;
        }
        final int callerState = am.getUidStateLocked(uid1);
        final int targetState = am.getUidStateLocked(uid2);
        if (!TombstonePolicy.blockChain(
                callerState > ActivityManager.PROCESS_STATE_IMPORTANT_FOREGROUND,
                targetState >= ActivityManager.PROCESS_STATE_CACHED_ACTIVITY,
                isProtectedUid(uid1) || isAllowlisted(am, uid1),
                isProtectedUid(uid2) || isAllowlisted(am, uid2))) {
            return true;
        }
        recordBlockedWakeup(pkg1, pkg2, uid2);
        return false;
    }

    private static void recordBlockedWakeup(String caller, String target, int targetUid) {
        final long now = SystemClock.elapsedRealtime();
        final Long last = sLastBlockTimeMs.get(targetUid);
        if (last != null && now - last < BLOCK_DEBOUNCE_MS) {
            return;
        }
        sLastBlockTimeMs.put(targetUid, now);
        Slog.i(TAG, "Blocked background wakeup: " + caller + " -> " + target);
        sBlockedCounts.computeIfAbsent(targetUid, k -> new AtomicInteger()).incrementAndGet();
        final TombstoneController inst = sInstance;
        if (inst != null) {
            inst.mBgHandler.post(() -> {
                synchronized (inst.mLock) {
                    inst.scheduleSaveLocked(SAVE_THROTTLE_MS);
                }
            });
        }
    }

    // ==================== ITombstoneManager ====================

    @Override
    public boolean isActive() {
        enforceCallerAndGetOwner();
        synchronized (mLock) {
            return mActiveSetting;
        }
    }

    @Override
    public void setActive(boolean active) {
        enforceCallerAndGetOwner();
        synchronized (mLock) {
            if (mActiveSetting == active) return;
            mActiveSetting = active;
            rebuildSnapshotLocked();
            scheduleSaveLocked(0L);
        }
        scheduleReevaluateFreeze();
    }

    @Override
    public boolean isChainBlockEnabled() {
        enforceCallerAndGetOwner();
        synchronized (mLock) {
            return mChainBlockSetting;
        }
    }

    @Override
    public void setChainBlockEnabled(boolean enabled) {
        enforceCallerAndGetOwner();
        synchronized (mLock) {
            if (mChainBlockSetting == enabled) return;
            mChainBlockSetting = enabled;
            sChainBlockEnabled = enabled;
            scheduleSaveLocked(0L);
        }
    }

    @Override
    public int getStrictDelaySeconds() {
        enforceCallerAndGetOwner();
        synchronized (mLock) {
            return mStrictDelaySec;
        }
    }

    @Override
    public void setStrictDelaySeconds(int seconds) {
        enforceCallerAndGetOwner();
        final int clamped = TombstonePolicy.normalizeDelaySec(seconds);
        synchronized (mLock) {
            if (mStrictDelaySec == clamped) return;
            mStrictDelaySec = clamped;
            sStrictDelayMs = clamped * 1000L;
            scheduleSaveLocked(0L);
        }
    }

    @Override
    public List<TombstoneApp> getApps() {
        enforceCallerAndGetOwner();
        final List<TombstoneApp> result = new ArrayList<>();
        synchronized (mLock) {
            syncLiveCountsLocked();
            final Set<AppKey> keys = new ArraySet<>(mTiers.keySet());
            keys.addAll(mSavedCounts.keySet());
            keys.addAll(mMemory.keySet());
            keys.addAll(mLastFailure.keySet());
            keys.addAll(mAutoStrict);
            for (AppKey key : keys) {
                final int tier = effectiveTierLocked(key);
                final int blocked = mSavedCounts.getOrDefault(key, 0);
                final TombstoneApp app = new TombstoneApp();
                app.packageName = key.packageName;
                app.userId = key.userId;
                app.tier = tier;
                app.custom = tier != defaultTierLocked(key);
                app.blockedCount = blocked;
                app.memoryPolicy = mMemory.getOrDefault(key, TombstoneApp.MEMORY_DEFAULT);
                app.lastFreezerExitMs = mLastFailure.getOrDefault(key, 0L);
                app.autoDowngraded = mDowngraded.contains(key);
                result.add(app);
            }
        }
        return result;
    }

    @Override
    public void setAppTier(@NonNull String packageName, int userId, int tier) {
        enforceCallerAndGetOwner();
        if (packageName == null || packageName.isEmpty()) {
            throw new IllegalArgumentException("packageName is empty");
        }
        if (tier != TombstoneApp.TIER_AUTO && tier != TombstoneApp.TIER_UNRESTRICTED
                && tier != TombstoneApp.TIER_DEFAULT
                && tier != TombstoneApp.TIER_STRICT) {
            throw new IllegalArgumentException("invalid tier: " + tier);
        }
        if (tier == TombstoneApp.TIER_UNRESTRICTED || tier == TombstoneApp.TIER_STRICT) {
            requireSinglePackage(packageName, userId);
        }
        if (tier == TombstoneApp.TIER_STRICT && isHardExemptPackage(packageName)) {
            throw new IllegalArgumentException("package is exempt from strict tier: "
                    + packageName);
        }
        synchronized (mLock) {
            final AppKey key = new AppKey(packageName, userId);
            syncLiveCountsLocked();
            final int defaultTier = defaultTierLocked(key);
            final int next = tier == TombstoneApp.TIER_AUTO ? defaultTier : tier;
            if (next != effectiveTierLocked(key) || mDowngraded.contains(key)) {
                mLastFailure.remove(key);
                mDowngraded.remove(key);
            }
            if (next == defaultTier) {
                mTiers.remove(key);
            } else {
                mTiers.put(key, next);
            }
            rebuildSnapshotLocked();
            scheduleSaveLocked(0L);
        }
        scheduleReevaluateFreeze();
    }

    @Override
    public boolean setMemoryPolicy(String packageName, int userId, int policy) {
        enforceCallerAndGetOwner();
        if (packageName == null || packageName.isEmpty() || userId < 0
                || (policy != TombstoneApp.MEMORY_DEFAULT && policy != TombstoneApp.MEMORY_KEEP
                && policy != TombstoneApp.MEMORY_RECLAIM)) {
            throw new IllegalArgumentException("Invalid memory policy");
        }
        if (policy != TombstoneApp.MEMORY_DEFAULT) requireSinglePackage(packageName, userId);
        final AppKey key = new AppKey(packageName, userId);
        synchronized (mLock) {
            if (policy == TombstoneApp.MEMORY_KEEP) {
                int count = 0;
                for (int i = 0; i < mMemory.size(); ++i) {
                    if (mMemory.valueAt(i) == TombstoneApp.MEMORY_KEEP) ++count;
                }
                if (!TombstonePolicy.canAddKeep(count,
                        mMemory.getOrDefault(key, 0) == TombstoneApp.MEMORY_KEEP)) return false;
            }
            if (policy == TombstoneApp.MEMORY_DEFAULT) mMemory.remove(key);
            else mMemory.put(key, policy);
            rebuildSnapshotLocked();
            scheduleSaveLocked(0L);
        }
        scheduleReevaluateFreeze();
        return true;
    }

    @Override
    public void clearBlockedCounts() {
        enforceCallerAndGetOwner();
        synchronized (mLock) {
            sBlockedCounts.clear();
            sLastBlockTimeMs.clear();
            mSavedCounts.clear();
            scheduleSaveLocked(0L);
        }
    }

    private static boolean isFreeformExemptUid(int uid) {
        if (sFreeformVisibleUids.contains(uid)) {
            return true;
        }
        final Long deadline = sEdgeDockDeadlinesMs.get(uid);
        if (deadline == null) {
            return false;
        }
        if (SystemClock.uptimeMillis() < deadline) {
            return true;
        }
        sEdgeDockDeadlinesMs.remove(uid, deadline);
        return false;
    }

    @Override
    public void setFreeformTaskState(@NonNull String packageName, int userId, int state) {
        enforceCallerAndGetOwner();
        if (packageName == null || packageName.isEmpty()) {
            return;
        }
        final int uid;
        final long token = Binder.clearCallingIdentity();
        try {
            uid = mContext.getPackageManager().getPackageUidAsUser(packageName, 0, userId);
        } catch (PackageManager.NameNotFoundException e) {
            return;
        } finally {
            Binder.restoreCallingIdentity(token);
        }
        if (uid < Process.FIRST_APPLICATION_UID) {
            return;
        }
        switch (state) {
            case FREEFORM_STATE_VISIBLE:
                sFreeformVisibleUids.add(uid);
                sEdgeDockDeadlinesMs.remove(uid);
                break;
            case FREEFORM_STATE_EDGE_DOCKED: {
                sFreeformVisibleUids.remove(uid);
                final long deadline = SystemClock.uptimeMillis() + EDGE_FREEZE_DELAY_MS;
                sEdgeDockDeadlinesMs.put(uid, deadline);
                mBgHandler.postDelayed(() -> {
                    if (sEdgeDockDeadlinesMs.remove(uid, deadline)) {
                        scheduleReevaluateFreeze();
                    }
                }, EDGE_FREEZE_DELAY_MS);
                break;
            }
            case FREEFORM_STATE_NONE:
            default:
                sFreeformVisibleUids.remove(uid);
                sEdgeDockDeadlinesMs.remove(uid);
                break;
        }
        scheduleReevaluateFreeze();
    }

    // A per-package switch cannot safely change the behavior of another package sharing a UID.
    private void requireSinglePackage(String packageName, int userId) {
        final long identity = Binder.clearCallingIdentity();
        try {
            final PackageManager pm = mContext.getPackageManager();
            final int uid = pm.getPackageUidAsUser(packageName, 0, userId);
            final String[] names = pm.getPackagesForUid(uid);
            if (!UserHandle.isApp(uid) || userId != UserHandle.getUserId(uid) || names == null
                    || names.length != 1 || !packageName.equals(names[0])) {
                throw new IllegalArgumentException("Package needs a dedicated application UID");
            }
        } catch (PackageManager.NameNotFoundException e) {
            throw new IllegalArgumentException("Unknown application", e);
        } finally {
            Binder.restoreCallingIdentity(identity);
        }
    }

    private static boolean isHardExemptPackage(String packageName) {
        return HARD_EXEMPT_PACKAGES.contains(packageName)
                || packageName.startsWith(OWN_PACKAGE_PREFIX)
                || Objects.equals(packageName, sDefaultImePackage);
    }

    @GuardedBy("mLock")
    private int defaultTierLocked(AppKey key) {
        return mAutoStrict.contains(key) ? TombstoneApp.TIER_STRICT : TombstoneApp.TIER_DEFAULT;
    }

    @GuardedBy("mLock")
    private int effectiveTierLocked(AppKey key) {
        return mTiers.getOrDefault(key, defaultTierLocked(key));
    }

    /** 所有用户空间里由用户安装的应用。更新过的系统应用仍算系统应用。 */
    private List<ApplicationInfo> queryUserApps() {
        final List<ApplicationInfo> result = new ArrayList<>();
        final UserManager um = mContext.getSystemService(UserManager.class);
        if (um == null) return result;
        final PackageManager pm = mContext.getPackageManager();
        final long token = Binder.clearCallingIdentity();
        try {
            for (UserInfo user : um.getUsers()) {
                for (ApplicationInfo info
                        : pm.getInstalledApplicationsAsUser(MATCH_ALL_STATES, user.id)) {
                    if (UserHandle.isApp(info.uid)
                            && (info.flags & ApplicationInfo.FLAG_SYSTEM) == 0) {
                        result.add(info);
                    }
                }
            }
        } finally {
            Binder.restoreCallingIdentity(token);
        }
        return result;
    }

    private int enforceCallerAndGetOwner() {
        final int callingUid = Binder.getCallingUid();
        if (callingUid != Process.SYSTEM_UID
                && mContext.getPackageManager().checkSignatures(callingUid, Process.SYSTEM_UID)
                != PackageManager.SIGNATURE_MATCH) {
            throw new SecurityException("Tombstone requires platform signature");
        }
        return UserHandle.USER_SYSTEM;
    }

    private void updateDefaultImeLocked() {
        final String flat = Settings.Secure.getStringForUser(
                mContext.getContentResolver(), Settings.Secure.DEFAULT_INPUT_METHOD,
                mOwnerUserId);
        if (flat == null || flat.isEmpty()) {
            sDefaultImePackage = null;
            return;
        }
        final int slash = flat.indexOf('/');
        sDefaultImePackage = slash > 0 ? flat.substring(0, slash) : flat;
    }

    private boolean isFeatureSwitchEnabled() {
        final ContentResolver resolver = mContext.getContentResolver();
        final boolean master = Settings.Secure.getIntForUser(
                resolver, KEY_MASTER, 1, UserHandle.USER_SYSTEM) != 0;
        final boolean enabled = Settings.Secure.getIntForUser(
                resolver, KEY_ENABLED, 0, UserHandle.USER_SYSTEM) == 1;
        return master && enabled;
    }

    @GuardedBy("mLock")
    private void rebuildSnapshotLocked() {
        final boolean featureOn = isFeatureSwitchEnabled();
        sActive = featureOn && mActiveSetting;
        sChainBlockEnabled = mChainBlockSetting;
        sStrictDelayMs = mStrictDelaySec * 1000L;

        final SparseIntArray nextTiers = new SparseIntArray();
        final Map<Integer, AppKey> nextUidMap = new ArrayMap<>();
        final PackageManager pm = mContext.getPackageManager();
        final SparseIntArray memory = new SparseIntArray();
        final SparseBooleanArray userAppUids = new SparseBooleanArray();
        final Set<AppKey> autoCandidates = new ArraySet<>();
        for (ApplicationInfo info : queryUserApps()) {
            userAppUids.put(info.uid, true);
            if (!isHardExemptPackage(info.packageName)) {
                autoCandidates.add(
                        new AppKey(info.packageName, UserHandle.getUserId(info.uid)));
            }
        }
        final Set<AppKey> autoStrict = new ArraySet<>();
        final Set<AppKey> keys = new ArraySet<>(mTiers.keySet());
        keys.addAll(mMemory.keySet());
        keys.addAll(autoCandidates);
        for (AppKey key : keys) {
            final long token = Binder.clearCallingIdentity();
            try {
                final int uid = pm.getPackageUidAsUser(key.packageName, 0, key.userId);
                final String[] packages = pm.getPackagesForUid(uid);
                if (UserHandle.isApp(uid) && packages != null && packages.length == 1
                        && packages[0].equals(key.packageName)) {
                    final boolean auto = autoCandidates.contains(key);
                    if (auto) autoStrict.add(key);
                    final int tier = mTiers.getOrDefault(key,
                            auto ? TombstoneApp.TIER_STRICT : TombstoneApp.TIER_DEFAULT);
                    if (tier != TombstoneApp.TIER_DEFAULT
                            && !(tier == TombstoneApp.TIER_STRICT && isHardExemptPackage(key.packageName))) {
                        nextTiers.put(uid, tier);
                    }
                    if (mMemory.containsKey(key)) memory.put(uid, mMemory.get(key));
                    nextUidMap.put(uid, key);
                    final Integer saved = mSavedCounts.get(key);
                    if (saved != null && saved > 0) {
                        sBlockedCounts.computeIfAbsent(uid, k -> new AtomicInteger(saved));
                    }
                }
            } catch (PackageManager.NameNotFoundException ignored) {
                // 已卸载应用跳过。
            } finally {
                Binder.restoreCallingIdentity(token);
            }
        }
        mAutoStrict = autoStrict;
        sUserAppUids = userAppUids;
        sUidMemory = memory;
        sUidTiers = nextTiers;
        sUidToKey = nextUidMap;
    }

    @GuardedBy("mLock")
    private void syncLiveCountsLocked() {
        final Map<Integer, AppKey> uidMap = sUidToKey;
        for (Map.Entry<Integer, AtomicInteger> entry : sBlockedCounts.entrySet()) {
            final AppKey key = uidMap.get(entry.getKey());
            if (key != null) {
                final int count = entry.getValue().get();
                if (count > 0) {
                    mSavedCounts.put(key, count);
                }
            }
        }
    }

    private final Runnable mReevaluate = this::reevaluate;

    private void reevaluate() {
        synchronized (mAm) {
            mAm.updateOomAdjLocked(ActivityManagerInternal.OOM_ADJ_REASON_NONE);
        }
    }

    private void scheduleReevaluateFreeze() {
        if (!mAm.mHandler.hasCallbacks(mReevaluate)) mAm.mHandler.post(mReevaluate);
    }

    private File getStoreFile(int userId) {
        return new File(Environment.getDataSystemDeDirectory(userId), FILE_NAME);
    }

    @GuardedBy("mLock")
    private void scheduleSaveLocked(long delayMs) {
        if (mSaveScheduled) {
            if (delayMs == 0L) {
                mBgHandler.removeCallbacks(mSaveRunnable);
                mBgHandler.post(mSaveRunnable);
            }
            return;
        }
        mSaveScheduled = true;
        mBgHandler.postDelayed(mSaveRunnable, delayMs);
    }

    private void flushSave() {
        final String json;
        final int owner;
        synchronized (mLock) {
            mSaveScheduled = false;
            owner = mOwnerUserId;
            syncLiveCountsLocked();
            json = toJsonLocked();
        }
        if (json == null) return;
        final AtomicFile file = new AtomicFile(getStoreFile(owner));
        FileOutputStream fos = null;
        try {
            fos = file.startWrite();
            fos.write(json.getBytes(StandardCharsets.UTF_8));
            file.finishWrite(fos);
        } catch (IOException e) {
            if (fos != null) file.failWrite(fos);
            Slog.w(TAG, "Failed to save tombstone config", e);
        }
    }

    @GuardedBy("mLock")
    private void loadLocked(int userId) {
        mOwnerUserId = userId;
        mTiers.clear();
        mMemory.clear();
        mLastFailure.clear();
        mDowngraded.clear();
        mSavedCounts.clear();
        final AtomicFile file = new AtomicFile(getStoreFile(userId));
        try {
            final String content = new String(file.readFully(), StandardCharsets.UTF_8);
            final JSONObject root = new JSONObject(content);
            mActiveSetting = root.optBoolean("active", true);
            mChainBlockSetting = root.optBoolean("chainBlock", true);
            final int version = root.optInt("version", 1);
            mStrictDelaySec = TombstonePolicy.loadDelaySec(
                    root.optInt("strictDelaySec", TombstonePolicy.DELAY_IMMEDIATE),
                    version < DELAY_STORE_VERSION);
            final JSONArray apps = root.optJSONArray("apps");
            if (apps != null) {
                for (int i = 0; i < apps.length(); i++) {
                    final JSONObject obj = apps.optJSONObject(i);
                    if (obj == null) continue;
                    final String pkg = obj.optString("package", "");
                    if (pkg.isEmpty()) continue;
                    final int u = obj.optInt("user", userId);
                    final int tier = obj.optInt("tier", TombstoneApp.TIER_DEFAULT);
                    final int blocked = Math.max(0, obj.optInt("blocked", 0));
                    final AppKey key = new AppKey(pkg, u);
                    final int memory = obj.optInt("memory", TombstoneApp.MEMORY_DEFAULT);
                    if (memory == TombstoneApp.MEMORY_KEEP || memory == TombstoneApp.MEMORY_RECLAIM) {
                        mMemory.put(key, memory);
                    }
                    final long last = obj.optLong("lastFreezerExitMs", 0L);
                    if (last > 0) {
                        mLastFailure.put(key, last);
                        if (obj.optBoolean("downgraded", false)) mDowngraded.add(key);
                    }
                    if (obj.has("tier") && TombstonePolicy.isChosenTier(version,
                            tier == TombstoneApp.TIER_DEFAULT, mDowngraded.contains(key))) {
                        mTiers.put(key, tier);
                    }
                    if (blocked > 0) {
                        mSavedCounts.put(key, blocked);
                    }
                }
            }
        } catch (FileNotFoundException e) {
            // 首次使用尚未保存。
        } catch (IOException | JSONException e) {
            Slog.w(TAG, "Failed to load tombstone config", e);
        }
    }

    @GuardedBy("mLock")
    private @Nullable String toJsonLocked() {
        try {
            final JSONArray apps = new JSONArray();
            final Set<AppKey> keys = new ArraySet<>(mTiers.keySet());
            keys.addAll(mSavedCounts.keySet());
            keys.addAll(mMemory.keySet());
            keys.addAll(mLastFailure.keySet());
            for (AppKey key : keys) {
                final int blocked = mSavedCounts.getOrDefault(key, 0);
                // put 的值为 null 时不写入，读取时按默认档位处理。
                apps.put(new JSONObject()
                        .put("package", key.packageName)
                        .put("user", key.userId)
                        .put("tier", mTiers.get(key))
                        .put("memory", mMemory.getOrDefault(key, TombstoneApp.MEMORY_DEFAULT))
                        .put("lastFreezerExitMs", mLastFailure.getOrDefault(key, 0L))
                        .put("downgraded", mDowngraded.contains(key))
                        .put("blocked", blocked));
            }
            return new JSONObject()
                    .put("version", STORE_VERSION)
                    .put("active", mActiveSetting)
                    .put("chainBlock", mChainBlockSetting)
                    .put("strictDelaySec", mStrictDelaySec)
                    .put("apps", apps)
                    .toString();
        } catch (JSONException e) {
            Slog.w(TAG, "Failed to serialize tombstone config", e);
            return null;
        }
    }
}
