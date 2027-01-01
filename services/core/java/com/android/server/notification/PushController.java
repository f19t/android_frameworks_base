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

package com.android.server.notification;

import android.annotation.NonNull;
import android.annotation.Nullable;
import android.app.ActivityManager;
import android.app.IPushManager;
import android.app.PushApp;
import android.app.PushSpoof;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.content.pm.Signature;
import android.content.pm.SigningInfo;
import android.content.pm.UserInfo;
import android.database.ContentObserver;
import android.net.Uri;
import android.os.Binder;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Process;
import android.os.RemoteException;
import android.os.SystemClock;
import android.os.SystemProperties;
import android.os.UserHandle;
import android.os.UserManager;
import android.provider.Settings;
import android.util.ArrayMap;
import android.util.ArraySet;
import android.util.AtomicFile;
import android.util.Slog;
import android.util.SparseArray;
import android.util.SparseIntArray;

import com.android.internal.R;
import com.android.internal.annotations.GuardedBy;
import com.android.server.am.TombstoneController;
import com.android.internal.os.BackgroundThread;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiConsumer;

/**
 * 国内推送控制器：管理每个应用的接收方式（小米推送或 FCM）、小米推送服务端（com.xiaomi.xmsf）
 * 代发通知的校验、随进程启动下发的机型伪装（coreSettings），以及与墓碑控制器的短时唤醒联动。
 *
 * <p>没有单独设置过的应用按安装包自动选择：只带 FCM 的用 FCM，其余用小米推送。系统应用和
 * {@link #EXEMPT_PACKAGES} 始终不参与。没有安装 xmsf 的用户不伪装，否则应用会各自保持小米长连接。
 *
 * <p>规则仅保存在 {@code /data/system_de/0/ext_push.json}，不写入 {@code Settings.Secure}。
 * 签名证书 SHA-256 指纹来自资源 {@code config_ext_push_xmsf_cert_sha256}（公开 fork 默认为空，
 * 空串时一律拒绝代发与唤醒放行，由私有主仓库 Overlay 注入）。
 */
public final class PushController extends IPushManager.Stub {
    private static final String TAG = "ExtPush";

    public static final String XMSF_PACKAGE = "com.xiaomi.xmsf";

    private static final String KEY_MASTER = "ext_features_enabled";
    private static final String KEY_ENABLED = "ext_push";
    /** 新装的应用首次打开时询问接收方式。 */
    private static final String KEY_ASK = "ext_push_ask";
    private static final String SYS_PROP = "sys." + KEY_ENABLED;
    private static final String FILE_NAME = "ext_push.json";

    /** 透传消息拉起目标应用后的短时临时解冻时长。 */
    public static final long TEMP_UNFREEZE_DURATION_MS = 8_000L;
    /** 同一目标 UID 的短时电源豁免限流间隔。必须明显短于豁免时长，否则连续消息之间会出现空档。 */
    private static final long TEMP_ALLOWLIST_RATE_LIMIT_MS = 3_000L;
    /** 批量安装应用时合并重建快照。 */
    private static final long REBUILD_DELAY_MS = 300L;
    /** 收到 FCM 的时间攒一段时间再写文件。 */
    private static final long SAVE_FCM_DELAY_MS = 10 * 60_000L;

    /**
     * 规则文件的格式版本。版本 2 只记录“不伪装”的应用，读取时转成 {@link #CHANNEL_OFF}；
     * 更早的文件记录的是“加入名单”，与现在的含义相反，直接忽略。
     */
    private static final int STORE_VERSION = 3;

    /** 小米推送 SDK 用来接收 xmsf 消息的广播和服务，各应用里的名称相同。 */
    private static final String ACTION_RECEIVE_MESSAGE = "com.xiaomi.mipush.RECEIVE_MESSAGE";
    private static final String[] PUSH_SERVICES = {
            "com.xiaomi.mipush.sdk.PushMessageHandler",
            "com.xiaomi.mipush.sdk.MessageHandleService",
    };

    private static final String GMS_PACKAGE = "com.google.android.gms";
    private static final String ACTION_FCM_RECEIVE = "com.google.android.c2dm.intent.RECEIVE";
    private static final String ACTION_FCM_SERVICE = "com.google.firebase.MESSAGING_EVENT";

    private static final int SUPPORT_MI = 1;
    private static final int SUPPORT_FCM = 1 << 1;
    private static final int SUPPORT_BOTH = SUPPORT_MI | SUPPORT_FCM;

    /** 本身就是小米手机时，选了 FCM 的应用要改成 Google，否则推送 SDK 不会启用 FCM。 */
    private static final boolean IS_XIAOMI_DEVICE = "Xiaomi".equalsIgnoreCase(Build.MANUFACTURER);

    /** 询问接收方式的界面所在的应用。 */
    static final String SETTINGS_PACKAGE = "org.f19t.settings";

    /** 即使不是系统应用也不参与的包。 */
    private static final Set<String> EXEMPT_PACKAGES = new ArraySet<>(Arrays.asList(
            GMS_PACKAGE,
            "com.google.android.gsf",
            "com.android.vending",
            XMSF_PACKAGE,
            SETTINGS_PACKAGE,
            "org.f19t.island",
            "org.f19t.transfer"
    ));

    /** 查找组件时不受启用状态和是否解锁影响。 */
    private static final int MATCH_ALL_STATES = PackageManager.MATCH_DISABLED_COMPONENTS
            | PackageManager.MATCH_DIRECT_BOOT_AWARE
            | PackageManager.MATCH_DIRECT_BOOT_UNAWARE;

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

    /** 供系统服务持锁时读取的只读快照，整体替换。 */
    private static final class Snapshot {
        static final Snapshot EMPTY = new Snapshot(IPushManager.XMSF_MISSING,
                Collections.emptySet(), Collections.emptySet(), Collections.emptySet(),
                Collections.emptySet(), new SparseIntArray(), Collections.emptySet(),
                new SparseArray<>());

        final int xmsfState;
        final Set<Integer> verifiedXmsfUids;
        /** 装有 xmsf 的用户。 */
        final Set<Integer> xmsfUserIds;
        /** 系统应用和 {@link #EXEMPT_PACKAGES} 的 appId，各用户相同。 */
        final Set<Integer> exemptAppIds;
        final Set<Integer> homeUids;
        /** 各第三方应用实际使用的接收方式。 */
        final SparseIntArray channels;
        /** 首次打开时要询问的应用。 */
        final Set<Integer> askUids;
        /** 已安装的第三方应用，值为 SUPPORT_* 的组合。 */
        final SparseArray<Map<String, Integer>> packagesByUid;

        Snapshot(int xmsfState, Set<Integer> verifiedXmsfUids, Set<Integer> xmsfUserIds,
                Set<Integer> exemptAppIds, Set<Integer> homeUids, SparseIntArray channels,
                Set<Integer> askUids, SparseArray<Map<String, Integer>> packagesByUid) {
            this.xmsfState = xmsfState;
            this.verifiedXmsfUids = verifiedXmsfUids;
            this.xmsfUserIds = xmsfUserIds;
            this.exemptAppIds = exemptAppIds;
            this.homeUids = homeUids;
            this.channels = channels;
            this.askUids = askUids;
            this.packagesByUid = packagesByUid;
        }

        /** 刚安装、还没进快照的应用按小米推送处理。系统应用等不参与的返回 CHANNEL_AUTO。 */
        int getChannel(int uid) {
            if (exemptAppIds.contains(UserHandle.getAppId(uid))) {
                return CHANNEL_AUTO;
            }
            return channels.get(uid, CHANNEL_MI);
        }

        boolean shouldSpoof(int uid) {
            return xmsfUserIds.contains(UserHandle.getUserId(uid))
                    && getChannel(uid) == CHANNEL_MI;
        }

        /** 已验签的 xmsf 是否可以代这个应用操作：同一用户，且是使用小米推送的第三方应用。 */
        boolean isDelegateTarget(int xmsfUid, @Nullable String targetPkg, int targetUid) {
            if (targetPkg == null || !verifiedXmsfUids.contains(xmsfUid)
                    || UserHandle.getUserId(xmsfUid) != UserHandle.getUserId(targetUid)
                    || getChannel(targetUid) != CHANNEL_MI) {
                return false;
            }
            final Map<String, Integer> packages = packagesByUid.get(targetUid);
            return packages != null && packages.containsKey(targetPkg);
        }

        /** 找不到时返回 -1。 */
        int findUid(AppKey key) {
            for (int i = 0; i < packagesByUid.size(); i++) {
                final int uid = packagesByUid.keyAt(i);
                if (UserHandle.getUserId(uid) == key.userId
                        && packagesByUid.valueAt(i).containsKey(key.packageName)) {
                    return uid;
                }
            }
            return -1;
        }
    }

    private static volatile PushController sInstance;
    private static volatile boolean sActive = false;
    private static volatile boolean sAskEnabled = true;
    private static volatile Snapshot sSnapshot = Snapshot.EMPTY;

    private static final ConcurrentHashMap<Integer, Long> sTempUnfreezeUntilMs =
            new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<Integer, Long> sLastTempAllowlistMs =
            new ConcurrentHashMap<>();
    /** 最近一次收到 FCM 的时间，供设置页显示。 */
    private static final ConcurrentHashMap<Integer, Long> sLastFcmTimeMs =
            new ConcurrentHashMap<>();

    private final Context mContext;
    private final Handler mBgHandler;
    private final String mExpectedCertSha256;
    private final Object mLock = new Object();

    /** 用户选过的接收方式，没选过的不在里面。 */
    @GuardedBy("mLock")
    private final Map<AppKey, Integer> mChannels = new ArrayMap<>();

    /** 新装后还没问过的应用，两种推送都支持的才会加入。 */
    @GuardedBy("mLock")
    private final Set<AppKey> mPendingAsk = new ArraySet<>();

    private final Runnable mSaveRunnable = () -> {
        synchronized (mLock) {
            saveLocked();
        }
    };

    private final Runnable mRebuildRunnable = () -> {
        synchronized (mLock) {
            rebuildSnapshotLocked();
        }
    };

    private final Runnable mRestoreRunnable = this::restorePushComponents;

    private PushController(@NonNull Context context) {
        mContext = context;
        mBgHandler = BackgroundThread.getHandler();
        mExpectedCertSha256 = normalizeSha256(
                context.getString(R.string.config_ext_push_xmsf_cert_sha256));
    }

    /** 系统服务就绪阶段调用一次。 */
    public static void start(@NonNull Context context) {
        if (sInstance != null) {
            return;
        }
        final PushController controller = new PushController(context);
        controller.init();
        sInstance = controller;
        PushFirstLaunch.register();
        SystemProperties.set(SYS_PROP, "1");
    }

    @Nullable
    public static PushController getInstance() {
        return sInstance;
    }

    private void init() {
        synchronized (mLock) {
            final Map<AppKey, Long> fcmTimes = loadLocked();
            rebuildSnapshotLocked();
            for (Map.Entry<AppKey, Long> e : fcmTimes.entrySet()) {
                final int uid = sSnapshot.findUid(e.getKey());
                if (uid >= 0) {
                    sLastFcmTimeMs.put(uid, e.getValue());
                }
            }
        }
        updateActiveState(false);
        scheduleRestore();
        registerObservers();
        registerReceivers();
    }

    private void registerObservers() {
        final ContentResolver resolver = mContext.getContentResolver();
        final ContentObserver observer = new ContentObserver(mBgHandler) {
            @Override
            public void onChange(boolean selfChange) {
                updateActiveState(true);
            }
        };
        resolver.registerContentObserver(
                Settings.Secure.getUriFor(KEY_MASTER), false, observer, UserHandle.USER_ALL);
        resolver.registerContentObserver(
                Settings.Secure.getUriFor(KEY_ENABLED), false, observer, UserHandle.USER_ALL);
        resolver.registerContentObserver(
                Settings.Secure.getUriFor(KEY_ASK), false, observer, UserHandle.USER_ALL);
    }

    private void registerReceivers() {
        final IntentFilter pkgFilter = new IntentFilter();
        pkgFilter.addAction(Intent.ACTION_PACKAGE_ADDED);
        pkgFilter.addAction(Intent.ACTION_PACKAGE_CHANGED);
        pkgFilter.addAction(Intent.ACTION_PACKAGE_REPLACED);
        pkgFilter.addAction(Intent.ACTION_PACKAGE_REMOVED);
        pkgFilter.addDataScheme("package");
        mContext.registerReceiverAsUser(new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                final Uri data = intent.getData();
                if (data == null) return;
                final String pkg = data.getSchemeSpecificPart();
                if (pkg == null) return;
                final String action = intent.getAction();
                final boolean replacing = intent.getBooleanExtra(Intent.EXTRA_REPLACING, false);
                final AppKey key = new AppKey(pkg, getSendingUserId());
                if (Intent.ACTION_PACKAGE_REMOVED.equals(action)) {
                    if (replacing) return;
                    onPackageRemoved(key);
                } else if (Intent.ACTION_PACKAGE_ADDED.equals(action)) {
                    if (!replacing) {
                        onPackageInstalled(key);
                    }
                } else if (Intent.ACTION_PACKAGE_CHANGED.equals(action)
                        && !XMSF_PACKAGE.equals(pkg)) {
                    return;
                }
                scheduleRebuild();
            }
        }, UserHandle.ALL, pkgFilter, null, mBgHandler);

        final IntentFilter userFilter = new IntentFilter(Intent.ACTION_USER_STARTED);
        mContext.registerReceiverAsUser(new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                scheduleRebuild();
            }
        }, UserHandle.ALL, userFilter, null, mBgHandler);
    }

    /** 只问新装的应用。更新时不再问；刷机时已经装好的不问。 */
    private void onPackageInstalled(AppKey key) {
        if (!sActive || !sAskEnabled || EXEMPT_PACKAGES.contains(key.packageName)) {
            return;
        }
        final Integer support = querySupport(key.userId, key.packageName).get(key.packageName);
        if (support == null || support != SUPPORT_BOTH) {
            return;
        }
        synchronized (mLock) {
            if (!mChannels.containsKey(key) && mPendingAsk.add(key)) {
                saveLocked();
            }
        }
    }

    private void onPackageRemoved(AppKey key) {
        synchronized (mLock) {
            final int uid = sSnapshot.findUid(key);
            if (uid >= 0) {
                sTempUnfreezeUntilMs.remove(uid);
                sLastTempAllowlistMs.remove(uid);
            }
            final boolean changed = mChannels.remove(key) != null
                    | mPendingAsk.remove(key)
                    | (uid >= 0 && sLastFcmTimeMs.remove(uid) != null);
            if (changed) {
                saveLocked();
            }
        }
    }

    private void scheduleRebuild() {
        mBgHandler.removeCallbacks(mRebuildRunnable);
        mBgHandler.postDelayed(mRebuildRunnable, REBUILD_DELAY_MS);
    }

    private void scheduleRestore() {
        mBgHandler.removeCallbacks(mRestoreRunnable);
        mBgHandler.post(mRestoreRunnable);
    }

    private void updateActiveState(boolean refreshApps) {
        final ContentResolver resolver = mContext.getContentResolver();
        final boolean masterOn = Settings.Secure.getIntForUser(
                resolver, KEY_MASTER, 1, UserHandle.USER_SYSTEM) != 0;
        final boolean pushOn = Settings.Secure.getIntForUser(
                resolver, KEY_ENABLED, 1, UserHandle.USER_SYSTEM) != 0;
        sAskEnabled = Settings.Secure.getIntForUser(
                resolver, KEY_ASK, 1, UserHandle.USER_SYSTEM) != 0;
        final boolean next = masterOn && pushOn;
        final boolean prev = sActive;
        sActive = next;
        if (prev != next && refreshApps) {
            killBackgroundApps();
            restorePushComponents();
        }
    }

    /** 开关变化后结束后台的第三方应用，下次启动时生效。正在使用的不动，等用户自己重新打开。 */
    private void killBackgroundApps() {
        final Snapshot snapshot = sSnapshot;
        for (int i = 0; i < snapshot.packagesByUid.size(); i++) {
            final int uid = snapshot.packagesByUid.keyAt(i);
            if (!snapshot.shouldSpoof(uid)) continue;
            for (String pkg : snapshot.packagesByUid.valueAt(i).keySet()) {
                try {
                    ActivityManager.getService()
                            .killBackgroundProcesses(pkg, UserHandle.getUserId(uid));
                } catch (RemoteException e) {
                    Slog.w(TAG, "Failed to kill background " + pkg, e);
                }
            }
        }
    }

    /**
     * 恢复应用里被推送 SDK 自己禁用的小米推送接收组件。
     *
     * <p>有的聚合推送 SDK 会按机型禁用其他厂商的组件，并且永久保存。应用只要以真实机型运行过一次，
     * 之后伪装成小米也收不到注册结果和消息。伪装生效期间 SDK 不会再禁用它们，所以只需要在伪装开始
     * 生效时处理：开机、打开开关、改为使用小米推送，以及用户空间里新装了 xmsf。
     */
    private void restorePushComponents() {
        if (!sActive) {
            return;
        }
        final Snapshot snapshot = sSnapshot;
        for (int i = 0; i < snapshot.packagesByUid.size(); i++) {
            final int uid = snapshot.packagesByUid.keyAt(i);
            if (!snapshot.shouldSpoof(uid)) continue;
            for (String pkg : snapshot.packagesByUid.valueAt(i).keySet()) {
                restorePushComponents(pkg, UserHandle.getUserId(uid));
            }
        }
    }

    private void restorePushComponents(@NonNull String packageName, int userId) {
        final PackageManager pm = mContext.createContextAsUser(UserHandle.of(userId), 0)
                .getPackageManager();
        for (String service : PUSH_SERVICES) {
            restoreComponent(pm, new ComponentName(packageName, service));
        }
        // 接收器由应用或聚合 SDK 自己命名，按广播查找
        final Intent intent = new Intent(ACTION_RECEIVE_MESSAGE).setPackage(packageName);
        final List<ResolveInfo> receivers = pm.queryBroadcastReceivers(intent, MATCH_ALL_STATES);
        for (ResolveInfo info : receivers) {
            if (info.activityInfo != null) {
                restoreComponent(pm, info.activityInfo.getComponentName());
            }
        }
    }

    /** 只处理明确禁用的组件，恢复成安装包里声明的默认状态。应用没有这个组件时什么也不做。 */
    private static void restoreComponent(PackageManager pm, ComponentName component) {
        try {
            if (pm.getComponentEnabledSetting(component)
                    != PackageManager.COMPONENT_ENABLED_STATE_DISABLED) {
                return;
            }
            pm.setComponentEnabledSetting(component,
                    PackageManager.COMPONENT_ENABLED_STATE_DEFAULT, PackageManager.DONT_KILL_APP);
            Slog.i(TAG, "Restored " + component.flattenToShortString());
        } catch (IllegalArgumentException | SecurityException e) {
            // 应用没有集成这个组件，或者刚被卸载
        }
    }

    // ==================== 静态无锁快速路径（供 AMS/NMS/Tombstone 调用） ====================

    /**
     * 随进程启动下发伪装级别。
     * 已验签的 xmsf 自身只收到 MIUI 版本号，使其走 notifyAsPackage 建渠道分支。
     */
    public static Bundle addAppSettings(int uid, Bundle coreSettings) {
        if (!sActive || UserHandle.getAppId(uid) < Process.FIRST_APPLICATION_UID) {
            return coreSettings;
        }
        final Snapshot snapshot = sSnapshot;
        final int level;
        if (snapshot.verifiedXmsfUids.contains(uid)) {
            level = PushSpoof.LEVEL_MIUI_VERSION;
        } else if (snapshot.shouldSpoof(uid)) {
            level = PushSpoof.LEVEL_XIAOMI;
        } else if (IS_XIAOMI_DEVICE && snapshot.getChannel(uid) == CHANNEL_FCM) {
            level = PushSpoof.LEVEL_GOOGLE;
        } else {
            return coreSettings;
        }
        final Bundle settings = new Bundle(coreSettings);
        settings.putInt(PushSpoof.KEY_SPOOF_LEVEL, level);
        return settings;
    }

    /**
     * 五重校验：功能开启 + 调用包名为 xmsf + 已通过系统应用与证书 SHA-256 校验
     * + 同用户 + 目标是使用小米推送的第三方应用且包名与 UID 相符。
     */
    public static boolean canDelegateNotification(
            @Nullable String callingPkg, int callingUid,
            @Nullable String targetPkg, int targetUid, int userId) {
        return sActive && XMSF_PACKAGE.equals(callingPkg)
                && UserHandle.getUserId(targetUid) == userId
                && sSnapshot.isDelegateTarget(callingUid, targetPkg, targetUid);
    }

    /**
     * 校验当前 Binder 调用方是否为已验签的 xmsf，且可代为操作目标包/UID。
     * 用于创建/更新/查询通知渠道等不显式传入 callingPkg 的接口。
     */
    public static boolean canDelegateForCaller(@Nullable String targetPkg, int targetUid) {
        final int callingUid = Binder.getCallingUid();
        return canDelegateNotification(
                XMSF_PACKAGE, callingUid, targetPkg, targetUid, UserHandle.getUserId(targetUid));
    }

    /**
     * 供 TombstoneController.shouldAllowAssociationLocked 调用：
     * 已验签的 xmsf 拉起或绑定第三方应用时放行，并记录短时临时解冻窗口。
     */
    public static boolean shouldAllowXmsfWakeup(
            int callerUid, @Nullable String targetPkg, int targetUid) {
        if (!sActive || !sSnapshot.isDelegateTarget(callerUid, targetPkg, targetUid)) {
            return false;
        }
        openDeliveryWindow(targetUid);
        return true;
    }

    /**
     * 供 TombstoneController.shouldAllowAssociationLocked 调用：没有使用小米推送的应用与 xmsf
     * 互相不能连接。推送 SDK 只要发现装有 xmsf 就会去注册，不看机型，所以必须在这里拦住；
     * 改用 FCM 之前注册过的，xmsf 还会收到旧消息，也不能再投递。
     */
    public static boolean isXmsfBlocked(
            @Nullable String pkg1, int uid1, @Nullable String pkg2, int uid2) {
        if (!sActive) {
            return false;
        }
        final int appUid;
        if (XMSF_PACKAGE.equals(pkg2)) {
            appUid = uid1;
        } else if (XMSF_PACKAGE.equals(pkg1)) {
            appUid = uid2;
        } else {
            return false;
        }
        final int channel = sSnapshot.getChannel(appUid);
        return channel == CHANNEL_FCM || channel == CHANNEL_OFF;
    }

    private static void openDeliveryWindow(int uid) {
        final long now = SystemClock.elapsedRealtime();
        // Keep a bounded window even on a burst. No extra power allowlist for FCM.
        final Long until = sTempUnfreezeUntilMs.get(uid);
        if (until != null && until > now) return;
        sTempUnfreezeUntilMs.put(uid, now + TEMP_UNFREEZE_DURATION_MS);
        TombstoneController.onPushWindow(uid);
    }

    /** 供 BroadcastSkipPolicy 调用：谷歌服务向应用投递 FCM 消息时记下时间。 */
    public static void noteBroadcast(
            @Nullable String callerPackage, @NonNull Intent intent, int receiverUid) {
        if (!sActive || !GMS_PACKAGE.equals(callerPackage)
                || !ACTION_FCM_RECEIVE.equals(intent.getAction())) {
            return;
        }
        openDeliveryWindow(receiverUid);
        sLastFcmTimeMs.put(receiverUid, System.currentTimeMillis());
        final PushController controller = sInstance;
        if (controller != null && !controller.mBgHandler.hasCallbacks(controller.mSaveRunnable)) {
            controller.mBgHandler.postDelayed(controller.mSaveRunnable, SAVE_FCM_DELAY_MS);
        }
    }

    /**
     * 供 PushFirstLaunch 调用：这次打开前要不要先询问接收方式。只在从桌面或系统界面打开时问，
     * 被其他应用拉起（登录、支付、分享）时不打断，等下次从桌面打开再问。
     */
    static boolean shouldAsk(int targetUid, int realCallingUid) {
        if (!sActive || !sAskEnabled) {
            return false;
        }
        final Snapshot snapshot = sSnapshot;
        if (!snapshot.askUids.contains(targetUid)) {
            return false;
        }
        final int callingAppId = UserHandle.getAppId(realCallingUid);
        return callingAppId < Process.FIRST_APPLICATION_UID
                || snapshot.exemptAppIds.contains(callingAppId)
                || snapshot.homeUids.contains(realCallingUid);
    }

    /** 对同一目标 UID 做限流，决定本次唤醒是否需要顺带授予短时电源豁免。 */
    public static boolean shouldGrantTempAllowlist(int targetUid) {
        final long now = SystemClock.elapsedRealtime();
        final Long last = sLastTempAllowlistMs.get(targetUid);
        if (last != null && now - last < TEMP_ALLOWLIST_RATE_LIMIT_MS) {
            return false;
        }
        sLastTempAllowlistMs.put(targetUid, now);
        return true;
    }

    /** 供 TombstoneController.evaluateFreezePolicy 调用：透传唤醒窗口期内暂不强制冻结。 */
    public static boolean isTemporarilyUnfrozen(int uid) {
        if (!sActive) {
            return false;
        }
        final Long until = sTempUnfreezeUntilMs.get(uid);
        if (until == null) {
            return false;
        }
        if (SystemClock.elapsedRealtime() < until) {
            return true;
        }
        sTempUnfreezeUntilMs.remove(uid, until);
        return false;
    }

    // ==================== IPushManager 实现 ====================

    @Override
    public boolean isActive() {
        enforcePlatformCaller();
        return sActive;
    }

    @Override
    public int getXmsfState() {
        enforcePlatformCaller();
        return sSnapshot.xmsfState;
    }

    @Override
    public List<PushApp> getApps() {
        enforcePlatformCaller();
        final Snapshot snapshot = sSnapshot;
        final List<PushApp> out = new ArrayList<>();
        for (int i = 0; i < snapshot.packagesByUid.size(); i++) {
            final int uid = snapshot.packagesByUid.keyAt(i);
            for (Map.Entry<String, Integer> e : snapshot.packagesByUid.valueAt(i).entrySet()) {
                out.add(toPushApp(snapshot, uid, e.getKey(), e.getValue()));
            }
        }
        return out;
    }

    @Override
    @Nullable
    public PushApp getApp(@NonNull String packageName, int userId) {
        enforcePlatformCaller();
        final Snapshot snapshot = sSnapshot;
        final int uid = snapshot.findUid(new AppKey(packageName, userId));
        return uid < 0 ? null : toPushApp(snapshot, uid, packageName,
                snapshot.packagesByUid.get(uid).get(packageName));
    }

    private static PushApp toPushApp(Snapshot snapshot, int uid, String packageName, int support) {
        final PushApp app = new PushApp();
        app.packageName = packageName;
        app.userId = UserHandle.getUserId(uid);
        app.channel = snapshot.getChannel(uid);
        app.supportsMi = (support & SUPPORT_MI) != 0;
        app.supportsFcm = (support & SUPPORT_FCM) != 0;
        final Long fcmTime = sLastFcmTimeMs.get(uid);
        app.lastFcmTime = fcmTime != null ? fcmTime : 0L;
        return app;
    }

    @Override
    public void setAppChannel(@NonNull String packageName, int userId, int channel) {
        enforcePlatformCaller();
        if (packageName == null || packageName.isEmpty()) {
            throw new IllegalArgumentException("packageName is empty");
        }
        if (channel < CHANNEL_AUTO || channel > CHANNEL_OFF) {
            throw new IllegalArgumentException("Unknown channel " + channel);
        }
        final AppKey key = new AppKey(packageName, userId);
        final long token = Binder.clearCallingIdentity();
        try {
            final int before;
            final int after;
            synchronized (mLock) {
                final int uid = sSnapshot.findUid(key);
                if (uid < 0) {
                    throw new IllegalArgumentException("Not a managed app: " + packageName);
                }
                before = sSnapshot.getChannel(uid);
                // 同一个 uid 的应用运行身份相同，接收方式必须一致
                for (String pkg : sSnapshot.packagesByUid.get(uid).keySet()) {
                    final AppKey member = new AppKey(pkg, userId);
                    mPendingAsk.remove(member);
                    if (channel == CHANNEL_AUTO) {
                        mChannels.remove(member);
                    } else {
                        mChannels.put(member, channel);
                    }
                }
                rebuildSnapshotLocked();
                saveLocked();
                after = sSnapshot.getChannel(uid);
            }
            if (sActive && before != after) {
                forceStopPackage(packageName, userId);
                if (after == CHANNEL_MI) {
                    mBgHandler.post(() -> restorePushComponents(packageName, userId));
                }
            }
        } finally {
            Binder.restoreCallingIdentity(token);
        }
    }

    // ==================== 验签、快照与持久化 ====================

    private void enforcePlatformCaller() {
        final int callingUid = Binder.getCallingUid();
        if (callingUid != Process.SYSTEM_UID
                && mContext.getPackageManager().checkSignatures(callingUid, Process.SYSTEM_UID)
                != PackageManager.SIGNATURE_MATCH) {
            throw new SecurityException("PushManager requires platform signature");
        }
    }

    private void forceStopPackage(String packageName, int userId) {
        final long token = Binder.clearCallingIdentity();
        try {
            ActivityManager.getService().forceStopPackage(packageName, userId);
        } catch (RemoteException e) {
            Slog.w(TAG, "Failed to stop " + packageName + " for user " + userId, e);
        } finally {
            Binder.restoreCallingIdentity(token);
        }
    }

    @GuardedBy("mLock")
    private void rebuildSnapshotLocked() {
        final PackageManager pm = mContext.getPackageManager();
        final UserManager um = mContext.getSystemService(UserManager.class);
        final List<UserInfo> users = um != null ? um.getUsers() : Collections.emptyList();

        // 停用或对该用户卸载的系统应用也要认出来，它们以后可能重新启用
        final int flags = MATCH_ALL_STATES | PackageManager.MATCH_UNINSTALLED_PACKAGES;
        final Set<Integer> verifiedXmsf = new ArraySet<>();
        final Set<Integer> xmsfUsers = new ArraySet<>();
        final Set<Integer> exemptAppIds = new ArraySet<>();
        final Set<Integer> settingsUsers = new ArraySet<>();
        final Set<Integer> homeUids = new ArraySet<>();
        final Set<Integer> askUids = new ArraySet<>();
        final SparseIntArray userChoices = new SparseIntArray();
        final SparseArray<Map<String, Integer>> packagesByUid = new SparseArray<>();
        for (UserInfo user : users) {
            final Map<String, Integer> support = querySupport(user.id, null);
            for (ResolveInfo home : pm.queryIntentActivitiesAsUser(
                    new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME),
                    MATCH_ALL_STATES, user.id)) {
                homeUids.add(home.activityInfo.applicationInfo.uid);
            }
            for (ApplicationInfo info : pm.getInstalledApplicationsAsUser(flags, user.id)) {
                final boolean installed = (info.flags & ApplicationInfo.FLAG_INSTALLED) != 0;
                if (XMSF_PACKAGE.equals(info.packageName) && installed && info.enabled) {
                    xmsfUsers.add(user.id);
                    if (isVerifiedXmsf(pm, info, user.id)) {
                        verifiedXmsf.add(info.uid);
                    }
                }
                if (SETTINGS_PACKAGE.equals(info.packageName) && installed && info.enabled) {
                    settingsUsers.add(user.id);
                }
                if ((info.flags & ApplicationInfo.FLAG_SYSTEM) != 0
                        || EXEMPT_PACKAGES.contains(info.packageName)) {
                    exemptAppIds.add(UserHandle.getAppId(info.uid));
                    continue;
                }
                if (!installed) continue;
                Map<String, Integer> packages = packagesByUid.get(info.uid);
                if (packages == null) {
                    packages = new ArrayMap<>();
                    packagesByUid.put(info.uid, packages);
                }
                packages.put(info.packageName, support.getOrDefault(info.packageName, 0));
                final AppKey key = new AppKey(info.packageName, user.id);
                final Integer choice = mChannels.get(key);
                if (choice != null) {
                    userChoices.put(info.uid, choice);
                }
                if (mPendingAsk.contains(key)) {
                    askUids.add(info.uid);
                }
            }
        }

        // 询问界面由设置应用提供，要在同一个用户里打开；没装 xmsf 时也没有可选的
        askUids.removeIf(uid -> !settingsUsers.contains(UserHandle.getUserId(uid))
                || !xmsfUsers.contains(UserHandle.getUserId(uid)));

        final SparseIntArray channels = new SparseIntArray();
        for (int i = 0; i < packagesByUid.size(); i++) {
            final int uid = packagesByUid.keyAt(i);
            int support = 0;
            for (int value : packagesByUid.valueAt(i).values()) {
                support |= value;
            }
            channels.put(uid, resolveChannel(userChoices.get(uid, CHANNEL_AUTO), support));
        }

        final int state;
        if (!verifiedXmsf.isEmpty()) {
            state = IPushManager.XMSF_VERIFIED;
        } else if (!xmsfUsers.isEmpty()) {
            state = IPushManager.XMSF_UNVERIFIED;
        } else {
            state = IPushManager.XMSF_MISSING;
        }
        final boolean newXmsfUser = !sSnapshot.xmsfUserIds.containsAll(xmsfUsers);
        sSnapshot = new Snapshot(
                state, verifiedXmsf, xmsfUsers, exemptAppIds, homeUids, channels, askUids,
                packagesByUid);
        if (newXmsfUser) {
            scheduleRestore();
        }
    }

    /**
     * 用户的选择优先，没选过时按安装包决定。FCM 和不使用对应用来说都是不走小米推送，区别只在安装包
     * 有没有 FCM，所以按当前安装包归一，应用更新后加入或去掉 FCM 也不会停在不可用的选项上。
     */
    private static int resolveChannel(int choice, int support) {
        final boolean hasFcm = (support & SUPPORT_FCM) != 0;
        if (choice == CHANNEL_FCM || choice == CHANNEL_OFF) {
            return hasFcm ? CHANNEL_FCM : CHANNEL_OFF;
        }
        if (choice == CHANNEL_AUTO && support == SUPPORT_FCM) {
            return CHANNEL_FCM;
        }
        return CHANNEL_MI;
    }

    /** 按清单里的接收组件判断支持哪些推送，不需要运行应用。packageName 为 null 时查全部应用。 */
    private Map<String, Integer> querySupport(int userId, @Nullable String packageName) {
        final PackageManager pm = mContext.getPackageManager();
        final Map<String, Integer> out = new ArrayMap<>();
        for (ResolveInfo info : pm.queryBroadcastReceiversAsUser(
                new Intent(ACTION_RECEIVE_MESSAGE).setPackage(packageName),
                MATCH_ALL_STATES, userId)) {
            out.merge(info.activityInfo.packageName, SUPPORT_MI, (a, b) -> a | b);
        }
        for (ResolveInfo info : pm.queryBroadcastReceiversAsUser(
                new Intent(ACTION_FCM_RECEIVE).setPackage(packageName),
                MATCH_ALL_STATES, userId)) {
            out.merge(info.activityInfo.packageName, SUPPORT_FCM, (a, b) -> a | b);
        }
        for (ResolveInfo info : pm.queryIntentServicesAsUser(
                new Intent(ACTION_FCM_SERVICE).setPackage(packageName),
                MATCH_ALL_STATES, userId)) {
            out.merge(info.serviceInfo.packageName, SUPPORT_FCM, (a, b) -> a | b);
        }
        return out;
    }

    private boolean isVerifiedXmsf(PackageManager pm, ApplicationInfo info, int userId) {
        if ((info.flags & ApplicationInfo.FLAG_SYSTEM) == 0) {
            return false;
        }
        try {
            final PackageInfo pi = pm.getPackageInfoAsUser(XMSF_PACKAGE,
                    PackageManager.GET_SIGNING_CERTIFICATES
                            | PackageManager.MATCH_DIRECT_BOOT_AUTO,
                    userId);
            return pi != null && matchesExpectedCertificate(pi);
        } catch (PackageManager.NameNotFoundException e) {
            return false;
        }
    }

    private boolean matchesExpectedCertificate(@NonNull PackageInfo pi) {
        if (mExpectedCertSha256.isEmpty()) {
            return false;
        }
        final SigningInfo signingInfo = pi.signingInfo;
        if (signingInfo == null || signingInfo.hasMultipleSigners()) {
            return false;
        }
        final Signature[] signers = signingInfo.getApkContentsSigners();
        if (signers == null || signers.length != 1) {
            return false;
        }
        final String actual = sha256Hex(signers[0].toByteArray());
        return mExpectedCertSha256.equals(actual);
    }

    private static String normalizeSha256(@Nullable String raw) {
        if (raw == null) {
            return "";
        }
        final String cleaned = raw.replace(":", "").replace(" ", "").trim()
                .toLowerCase(Locale.ROOT);
        if (cleaned.length() != 64) {
            return "";
        }
        for (int i = 0; i < 64; i++) {
            final char c = cleaned.charAt(i);
            if (!((c >= '0' && c <= '9') || (c >= 'a' && c <= 'f'))) {
                return "";
            }
        }
        return cleaned;
    }

    @Nullable
    private static String sha256Hex(byte[] bytes) {
        try {
            final byte[] digest = MessageDigest.getInstance("SHA-256").digest(bytes);
            final StringBuilder sb = new StringBuilder(64);
            for (byte b : digest) {
                final int v = b & 0xff;
                if (v < 0x10) sb.append('0');
                sb.append(Integer.toHexString(v));
            }
            return sb.toString();
        } catch (NoSuchAlgorithmException e) {
            return null;
        }
    }

    private File getStoreFile() {
        return new File(Environment.getDataSystemDeDirectory(UserHandle.USER_SYSTEM), FILE_NAME);
    }

    /** 读取规则，返回保存过的 FCM 时间。 */
    @GuardedBy("mLock")
    private Map<AppKey, Long> loadLocked() {
        mChannels.clear();
        mPendingAsk.clear();
        final Map<AppKey, Long> fcmTimes = new ArrayMap<>();
        final AtomicFile file = new AtomicFile(getStoreFile());
        try {
            final String content = new String(file.readFully(), StandardCharsets.UTF_8);
            final JSONObject root = new JSONObject(content);
            final int version = root.optInt("version", 1);
            if (version == 2) {
                forEachApp(root, "excluded", (key, obj) -> mChannels.put(key, CHANNEL_OFF));
            } else if (version >= STORE_VERSION) {
                forEachApp(root, "channels", (key, obj) -> {
                    final int channel = obj.optInt("channel", CHANNEL_AUTO);
                    if (channel > CHANNEL_AUTO && channel <= CHANNEL_OFF) {
                        mChannels.put(key, channel);
                    }
                });
                forEachApp(root, "ask", (key, obj) -> mPendingAsk.add(key));
                forEachApp(root, "fcm", (key, obj) -> fcmTimes.put(key, obj.optLong("time", 0L)));
            }
        } catch (FileNotFoundException ignored) {
            // 首次使用尚未保存
        } catch (IOException | JSONException e) {
            Slog.w(TAG, "Failed to load push config", e);
        }
        return fcmTimes;
    }

    private static void forEachApp(JSONObject root, String name,
            BiConsumer<AppKey, JSONObject> consumer) {
        final JSONArray apps = root.optJSONArray(name);
        if (apps == null) {
            return;
        }
        for (int i = 0; i < apps.length(); i++) {
            final JSONObject obj = apps.optJSONObject(i);
            if (obj == null) continue;
            final String pkg = obj.optString("package", "");
            if (pkg.isEmpty()) continue;
            consumer.accept(new AppKey(pkg, obj.optInt("user", UserHandle.USER_SYSTEM)), obj);
        }
    }

    private static JSONObject toJson(AppKey key) throws JSONException {
        return new JSONObject().put("package", key.packageName).put("user", key.userId);
    }

    @GuardedBy("mLock")
    private void saveLocked() {
        final String json;
        try {
            final JSONArray channels = new JSONArray();
            for (Map.Entry<AppKey, Integer> e : mChannels.entrySet()) {
                channels.put(toJson(e.getKey()).put("channel", e.getValue()));
            }
            final JSONArray ask = new JSONArray();
            for (AppKey key : mPendingAsk) {
                ask.put(toJson(key));
            }
            final JSONArray fcm = new JSONArray();
            final Snapshot snapshot = sSnapshot;
            for (Map.Entry<Integer, Long> e : sLastFcmTimeMs.entrySet()) {
                final Map<String, Integer> packages = snapshot.packagesByUid.get(e.getKey());
                if (packages == null) continue;
                for (String pkg : packages.keySet()) {
                    fcm.put(toJson(new AppKey(pkg, UserHandle.getUserId(e.getKey())))
                            .put("time", e.getValue()));
                }
            }
            json = new JSONObject()
                    .put("version", STORE_VERSION)
                    .put("channels", channels)
                    .put("ask", ask)
                    .put("fcm", fcm)
                    .toString();
        } catch (JSONException e) {
            Slog.w(TAG, "Failed to serialize push config", e);
            return;
        }
        final AtomicFile file = new AtomicFile(getStoreFile());
        FileOutputStream fos = null;
        try {
            fos = file.startWrite();
            fos.write(json.getBytes(StandardCharsets.UTF_8));
            file.finishWrite(fos);
        } catch (IOException e) {
            if (fos != null) file.failWrite(fos);
            Slog.w(TAG, "Failed to save push config", e);
        }
    }
}
