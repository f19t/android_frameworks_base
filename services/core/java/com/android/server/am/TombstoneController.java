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
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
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
import android.provider.Settings;
import android.util.ArrayMap;
import android.util.ArraySet;
import android.util.AtomicFile;
import android.util.Slog;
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
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 墓碑策略与链式启动拦截控制器。
 *
 * <p>规则按主用户保存于 {@code /data/system/users/<userId>/ext_tombstone.json}，
 * 不写入 {@code Settings.Secure}。总开关 {@code ext_features_enabled} 或功能开关
 * {@code ext_tombstone} 关闭时完全退回系统原生冻结与关联校验行为。
 */
public final class TombstoneController extends ITombstoneManager.Stub {
    private static final String TAG = "Tombstone";

    public static final int POLICY_NEVER_FREEZE = -1;
    public static final int POLICY_DEFAULT = 0;
    public static final int POLICY_FORCE_FREEZE = 1;

    public static final int FREEFORM_STATE_NONE = 0;
    public static final int FREEFORM_STATE_VISIBLE = 1;
    public static final int FREEFORM_STATE_EDGE_DOCKED = 2;
    private static final long EDGE_FREEZE_DELAY_MS = 180_000L;

    private static final String KEY_MASTER = "ext_features_enabled";
    private static final String KEY_ENABLED = "ext_tombstone";
    private static final String SYS_PROP = "sys." + KEY_ENABLED;
    private static final String FILE_NAME = "ext_tombstone.json";

    private static final int DEFAULT_STRICT_DELAY_SEC = 30;
    private static final int MIN_DELAY_SEC = 10;
    private static final int MAX_DELAY_SEC = 300;
    private static final long BLOCK_DEBOUNCE_MS = 1000L;
    private static final long SAVE_THROTTLE_MS = 10_000L;

    /** 严格档仍需豁免的前台服务类型（播放、通话、导航、录音、相机、下载/同步、投屏、外设）。 */
    private static final int EXEMPT_FGS_TYPES =
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
                    | ServiceInfo.FOREGROUND_SERVICE_TYPE_PHONE_CALL
                    | ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
                    | ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
                    | ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
                    | ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
                    | ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
                    | ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE;

    /** 不允许设为严格档、且作为发起方始终放行的关键包名。 */
    private static final Set<String> HARD_EXEMPT_PACKAGES = new ArraySet<>(Arrays.asList(
            "com.google.android.gms",
            "com.google.android.gsf",
            "com.android.vending",
            "com.xiaomi.xmsf",
            "top.trumeet.mipush",
            "org.f19t.settings",
            "org.f19t.island"
    ));

    private static volatile boolean sActive = false;
    private static volatile boolean sChainBlockEnabled = true;
    private static volatile long sStrictDelayMs = DEFAULT_STRICT_DELAY_SEC * 1000L;
    private static volatile SparseIntArray sUidTiers = new SparseIntArray();
    private static volatile Map<Integer, AppKey> sUidToKey = Collections.emptyMap();
    private static volatile String sDefaultImePackage = null;
    private static final Set<Integer> sActiveAudioUids = ConcurrentHashMap.newKeySet();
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
    private final Handler mBgHandler = BackgroundThread.getHandler();

    private final Object mLock = new Object();
    @GuardedBy("mLock")
    private int mOwnerUserId = UserHandle.USER_SYSTEM;
    @GuardedBy("mLock")
    private boolean mActiveSetting = true;
    @GuardedBy("mLock")
    private boolean mChainBlockSetting = true;
    @GuardedBy("mLock")
    private int mStrictDelaySec = DEFAULT_STRICT_DELAY_SEC;
    @GuardedBy("mLock")
    private final ArrayMap<AppKey, Integer> mTiers = new ArrayMap<>();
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
            rebuildSnapshotLocked();
        }

        final ContentResolver resolver = mContext.getContentResolver();
        final ContentObserver observer = new ContentObserver(mBgHandler) {
            @Override
            public void onChange(boolean selfChange) {
                synchronized (mLock) {
                    rebuildSnapshotLocked();
                    updateDefaultImeLocked();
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

        synchronized (mLock) {
            updateDefaultImeLocked();
        }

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
                sActiveAudioUids.clear();
                sActiveAudioUids.addAll(next);
            }
        }, mBgHandler);
    }

    private void registerPackageReceiver() {
        final IntentFilter filter = new IntentFilter(Intent.ACTION_PACKAGE_REMOVED);
        filter.addDataScheme("package");
        mContext.registerReceiverAsUser(new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                if (intent.getBooleanExtra(Intent.EXTRA_REPLACING, false)) {
                    return;
                }
                final Uri data = intent.getData();
                if (data == null) return;
                final String pkg = data.getSchemeSpecificPart();
                final int userId = getSendingUserId();
                if (pkg == null) return;
                synchronized (mLock) {
                    final AppKey key = new AppKey(pkg, userId);
                    final boolean changed = mTiers.remove(key) != null
                            | mSavedCounts.remove(key) != null;
                    if (changed) {
                        rebuildSnapshotLocked();
                        scheduleSaveLocked(SAVE_THROTTLE_MS);
                    }
                }
            }
        }, UserHandle.ALL, filter, null, mBgHandler);
    }

    /**
     * 供 {@link com.android.server.am.psc.OomAdjuster#getFreezePolicy} 调用的无锁快速路径。
     */
    public static int evaluateFreezePolicy(@Nullable ProcessRecordInternal proc) {
        if (!sActive || !(proc instanceof ProcessRecord pr)) {
            return POLICY_DEFAULT;
        }
        final int uid = pr.uid;
        if (uid < Process.FIRST_APPLICATION_UID) {
            return POLICY_DEFAULT;
        }
        final int tier = sUidTiers.get(uid, TombstoneApp.TIER_DEFAULT);
        if (tier == TombstoneApp.TIER_UNRESTRICTED) {
            return POLICY_NEVER_FREEZE;
        }
        if (tier != TombstoneApp.TIER_STRICT) {
            return POLICY_DEFAULT;
        }

        // 严格档安全豁免：系统常驻、调试中、可见/顶层/悬浮窗/小窗、正在出声、豁免类前台服务、默认输入法与白名单包。
        if (pr.isPersistent() || pr.isDebugging()) {
            return POLICY_DEFAULT;
        }
        if (pr.getProcState() <= ActivityManager.PROCESS_STATE_TOP
                || pr.getCurAdj() <= Constants.VISIBLE_APP_ADJ
                || pr.getHasTopUi()
                || pr.getHasOverlayUi()) {
            return POLICY_DEFAULT;
        }
        if (sActiveAudioUids.contains(uid)) {
            return POLICY_DEFAULT;
        }
        if (PushController.isTemporarilyUnfrozen(uid)) {
            return POLICY_DEFAULT;
        }
        if (isFreeformExemptUid(uid)) {
            return POLICY_NEVER_FREEZE;
        }
        if (pr.mServices != null && pr.mServices.hasForegroundServices()
                && (pr.mServices.getForegroundServiceTypes() & EXEMPT_FGS_TYPES) != 0) {
            return POLICY_DEFAULT;
        }
        final String imePkg = sDefaultImePackage;
        final AppKey key = sUidToKey.get(uid);
        if (key != null && (HARD_EXEMPT_PACKAGES.contains(key.packageName)
                || Objects.equals(key.packageName, imePkg))) {
            return POLICY_DEFAULT;
        }
        return POLICY_FORCE_FREEZE;
    }

    public static boolean isStrictUid(int uid) {
        return sActive && uid >= Process.FIRST_APPLICATION_UID
                && sUidTiers.get(uid, TombstoneApp.TIER_DEFAULT) == TombstoneApp.TIER_STRICT;
    }

    public static long getStrictFreezeDelayMs(@NonNull ProcessRecord pr) {
        if (isStrictUid(pr.uid) && pr.getCurAdj() < Constants.CACHED_APP_MIN_ADJ) {
            return sStrictDelayMs;
        }
        return 0L;
    }

    /**
     * 供 {@link ActivityManagerService#validateAssociationAllowedPerSystemLocked} 调用的链式启动校验。
     * 调用方或目标方处于前台/可见态时一律放行，避免影响登录、分享与支付。
     */
    public static boolean shouldAllowAssociationLocked(
            @NonNull ActivityManagerService am,
            @Nullable String pkg1, int uid1,
            @Nullable String pkg2, int uid2) {
        if (uid1 == uid2
                || uid1 < Process.FIRST_APPLICATION_UID
                || uid2 < Process.FIRST_APPLICATION_UID) {
            return true;
        }
        // 选了 FCM 或不使用小米推送的应用，与 xmsf 互相不能连接。
        if (PushController.isXmsfBlocked(pkg1, uid1, pkg2, uid2)) {
            return false;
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
        if (!sActive || !sChainBlockEnabled) {
            return true;
        }
        if (sUidTiers.get(uid2, TombstoneApp.TIER_DEFAULT) != TombstoneApp.TIER_STRICT) {
            return true;
        }
        // 没通过校验的 xmsf 不享受下面的固定豁免。
        if (PushController.XMSF_PACKAGE.equals(pkg1)) {
            recordBlockedWakeup(uid2);
            return false;
        }
        if (pkg1 != null && (HARD_EXEMPT_PACKAGES.contains(pkg1)
                || Objects.equals(pkg1, sDefaultImePackage))) {
            return true;
        }
        if (pkg2 != null && (HARD_EXEMPT_PACKAGES.contains(pkg2)
                || Objects.equals(pkg2, sDefaultImePackage))) {
            return true;
        }
        final int callerState = am.getUidStateLocked(uid1);
        final int targetState = am.getUidStateLocked(uid2);
        if (callerState <= ActivityManager.PROCESS_STATE_IMPORTANT_FOREGROUND
                || targetState <= ActivityManager.PROCESS_STATE_IMPORTANT_FOREGROUND) {
            return true;
        }
        recordBlockedWakeup(uid2);
        return false;
    }

    private static void recordBlockedWakeup(int targetUid) {
        final long now = SystemClock.elapsedRealtime();
        final Long last = sLastBlockTimeMs.get(targetUid);
        if (last != null && now - last < BLOCK_DEBOUNCE_MS) {
            return;
        }
        sLastBlockTimeMs.put(targetUid, now);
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
        final int clamped = Math.max(MIN_DELAY_SEC, Math.min(MAX_DELAY_SEC, seconds));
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
            for (AppKey key : keys) {
                final int tier = mTiers.getOrDefault(key, TombstoneApp.TIER_DEFAULT);
                final int blocked = mSavedCounts.getOrDefault(key, 0);
                if (tier == TombstoneApp.TIER_DEFAULT && blocked <= 0) {
                    continue;
                }
                final TombstoneApp app = new TombstoneApp();
                app.packageName = key.packageName;
                app.userId = key.userId;
                app.tier = tier;
                app.blockedCount = blocked;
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
        if (tier != TombstoneApp.TIER_UNRESTRICTED
                && tier != TombstoneApp.TIER_DEFAULT
                && tier != TombstoneApp.TIER_STRICT) {
            throw new IllegalArgumentException("invalid tier: " + tier);
        }
        if (tier == TombstoneApp.TIER_STRICT && isHardExemptPackage(packageName)) {
            throw new IllegalArgumentException("package is exempt from strict tier: "
                    + packageName);
        }
        synchronized (mLock) {
            final AppKey key = new AppKey(packageName, userId);
            if (tier == TombstoneApp.TIER_DEFAULT) {
                mTiers.remove(key);
            } else {
                mTiers.put(key, tier);
            }
            rebuildSnapshotLocked();
            scheduleSaveLocked(0L);
        }
        scheduleReevaluateFreeze();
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

    private boolean isHardExemptPackage(String packageName) {
        return HARD_EXEMPT_PACKAGES.contains(packageName)
                || Objects.equals(packageName, sDefaultImePackage);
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
        for (int i = 0; i < mTiers.size(); i++) {
            final AppKey key = mTiers.keyAt(i);
            final int tier = mTiers.valueAt(i);
            final long token = Binder.clearCallingIdentity();
            try {
                final int uid = pm.getPackageUidAsUser(key.packageName, 0, key.userId);
                if (uid >= Process.FIRST_APPLICATION_UID) {
                    nextTiers.put(uid, tier);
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

    private void scheduleReevaluateFreeze() {
        mAm.mHandler.post(() -> {
            synchronized (mAm) {
                mAm.updateOomAdjLocked(ActivityManagerInternal.OOM_ADJ_REASON_NONE);
            }
        });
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
        mSavedCounts.clear();
        final AtomicFile file = new AtomicFile(getStoreFile(userId));
        try {
            final String content = new String(file.readFully(), StandardCharsets.UTF_8);
            final JSONObject root = new JSONObject(content);
            mActiveSetting = root.optBoolean("active", true);
            mChainBlockSetting = root.optBoolean("chainBlock", true);
            mStrictDelaySec = Math.max(MIN_DELAY_SEC,
                    Math.min(MAX_DELAY_SEC, root.optInt("strictDelaySec",
                            DEFAULT_STRICT_DELAY_SEC)));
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
                    if (tier != TombstoneApp.TIER_DEFAULT) {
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
            for (AppKey key : keys) {
                final int tier = mTiers.getOrDefault(key, TombstoneApp.TIER_DEFAULT);
                final int blocked = mSavedCounts.getOrDefault(key, 0);
                if (tier == TombstoneApp.TIER_DEFAULT && blocked <= 0) continue;
                apps.put(new JSONObject()
                        .put("package", key.packageName)
                        .put("user", key.userId)
                        .put("tier", tier)
                        .put("blocked", blocked));
            }
            return new JSONObject()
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
