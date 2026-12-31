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
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.content.pm.SigningInfo;
import android.content.pm.UserInfo;
import android.database.ContentObserver;
import android.net.Uri;
import android.os.Binder;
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

import com.android.internal.R;
import com.android.internal.annotations.GuardedBy;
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

/**
 * 国内推送控制器：管理小米推送服务端（com.xiaomi.xmsf）代发通知校验、
 * 伪装成小米手机的规则下发（coreSettings）以及与墓碑控制器的短时唤醒联动。
 *
 * <p>所有第三方应用默认伪装，也都允许由 xmsf 代发通知，只保存用户设为不伪装的应用。系统应用和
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
    private static final String SYS_PROP = "sys." + KEY_ENABLED;
    private static final String FILE_NAME = "ext_push.json";

    /** 透传消息拉起目标应用后的短时临时解冻时长。 */
    public static final long TEMP_UNFREEZE_DURATION_MS = 8_000L;
    /** 同一目标 UID 的短时电源豁免限流间隔。必须明显短于豁免时长，否则连续消息之间会出现空档。 */
    private static final long TEMP_ALLOWLIST_RATE_LIMIT_MS = 3_000L;
    /** 批量安装应用时合并重建快照。 */
    private static final long REBUILD_DELAY_MS = 300L;

    /** 规则文件的格式版本。没有版本号的旧文件记录的是“加入名单”，与现在的含义相反，直接忽略。 */
    private static final int STORE_VERSION = 2;

    /** 即使不是系统应用也不伪装、不代发的包。 */
    private static final Set<String> EXEMPT_PACKAGES = new ArraySet<>(Arrays.asList(
            "com.google.android.gms",
            "com.google.android.gsf",
            "com.android.vending",
            XMSF_PACKAGE,
            "org.f19t.settings",
            "org.f19t.island",
            "org.f19t.transfer"
    ));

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
                Collections.emptySet(), new SparseArray<>());

        final int xmsfState;
        final Set<Integer> verifiedXmsfUids;
        /** 装有 xmsf 的用户。 */
        final Set<Integer> xmsfUserIds;
        /** 系统应用和 {@link #EXEMPT_PACKAGES} 的 appId，各用户相同。 */
        final Set<Integer> exemptAppIds;
        final Set<Integer> excludedUids;
        /** 已安装的第三方应用。 */
        final SparseArray<Set<String>> packagesByUid;

        Snapshot(int xmsfState, Set<Integer> verifiedXmsfUids, Set<Integer> xmsfUserIds,
                Set<Integer> exemptAppIds, Set<Integer> excludedUids,
                SparseArray<Set<String>> packagesByUid) {
            this.xmsfState = xmsfState;
            this.verifiedXmsfUids = verifiedXmsfUids;
            this.xmsfUserIds = xmsfUserIds;
            this.exemptAppIds = exemptAppIds;
            this.excludedUids = excludedUids;
            this.packagesByUid = packagesByUid;
        }

        /** 刚安装、还没进快照的应用按默认值处理，所以判断的是“不在排除范围内”。 */
        boolean shouldSpoof(int uid) {
            return xmsfUserIds.contains(UserHandle.getUserId(uid))
                    && !exemptAppIds.contains(UserHandle.getAppId(uid))
                    && !excludedUids.contains(uid);
        }

        /** 已验签的 xmsf 是否可以代这个应用操作：同一用户，且是第三方应用。 */
        boolean isDelegateTarget(int xmsfUid, @Nullable String targetPkg, int targetUid) {
            if (targetPkg == null || !verifiedXmsfUids.contains(xmsfUid)
                    || UserHandle.getUserId(xmsfUid) != UserHandle.getUserId(targetUid)) {
                return false;
            }
            final Set<String> packages = packagesByUid.get(targetUid);
            return packages != null && packages.contains(targetPkg);
        }
    }

    private static volatile PushController sInstance;
    private static volatile boolean sActive = false;
    private static volatile Snapshot sSnapshot = Snapshot.EMPTY;

    private static final ConcurrentHashMap<Integer, Long> sTempUnfreezeUntilMs =
            new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<Integer, Long> sLastTempAllowlistMs =
            new ConcurrentHashMap<>();
    /** 最近一次由 xmsf 唤醒的时间，只保存在内存里，供设置页显示。 */
    private static final ConcurrentHashMap<Integer, Long> sLastPushTimeMs =
            new ConcurrentHashMap<>();

    private final Context mContext;
    private final Handler mBgHandler;
    private final String mExpectedCertSha256;
    private final Object mLock = new Object();

    @GuardedBy("mLock")
    private final Set<AppKey> mExcluded = new ArraySet<>();

    private final Runnable mRebuildRunnable = () -> {
        synchronized (mLock) {
            rebuildSnapshotLocked();
        }
    };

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
        SystemProperties.set(SYS_PROP, "1");
    }

    @Nullable
    public static PushController getInstance() {
        return sInstance;
    }

    private void init() {
        synchronized (mLock) {
            loadLocked();
            rebuildSnapshotLocked();
        }
        updateActiveState(false);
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
                if (Intent.ACTION_PACKAGE_REMOVED.equals(action)) {
                    if (replacing) return;
                    synchronized (mLock) {
                        if (mExcluded.remove(new AppKey(pkg, getSendingUserId()))) {
                            saveLocked();
                        }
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

    private void scheduleRebuild() {
        mBgHandler.removeCallbacks(mRebuildRunnable);
        mBgHandler.postDelayed(mRebuildRunnable, REBUILD_DELAY_MS);
    }

    private void updateActiveState(boolean refreshApps) {
        final ContentResolver resolver = mContext.getContentResolver();
        final boolean masterOn = Settings.Secure.getIntForUser(
                resolver, KEY_MASTER, 1, UserHandle.USER_SYSTEM) != 0;
        final boolean pushOn = Settings.Secure.getIntForUser(
                resolver, KEY_ENABLED, 0, UserHandle.USER_SYSTEM) == 1;
        final boolean next = masterOn && pushOn;
        final boolean prev = sActive;
        sActive = next;
        if (prev != next && refreshApps) {
            killBackgroundApps();
        }
    }

    /** 开关变化后结束后台的第三方应用，下次启动时生效。正在使用的不动，等用户自己重新打开。 */
    private void killBackgroundApps() {
        final Snapshot snapshot = sSnapshot;
        for (int i = 0; i < snapshot.packagesByUid.size(); i++) {
            final int uid = snapshot.packagesByUid.keyAt(i);
            if (!snapshot.shouldSpoof(uid)) continue;
            for (String pkg : snapshot.packagesByUid.valueAt(i)) {
                try {
                    ActivityManager.getService()
                            .killBackgroundProcesses(pkg, UserHandle.getUserId(uid));
                } catch (RemoteException e) {
                    Slog.w(TAG, "Failed to kill background " + pkg, e);
                }
            }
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
        } else {
            return coreSettings;
        }
        final Bundle settings = new Bundle(coreSettings);
        settings.putInt(PushSpoof.KEY_SPOOF_LEVEL, level);
        return settings;
    }

    /**
     * 五重校验：功能开启 + 调用包名为 xmsf + 已通过系统应用与证书 SHA-256 校验
     * + 同用户 + 目标是第三方应用且包名与 UID 相符。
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
        sTempUnfreezeUntilMs.put(
                targetUid, SystemClock.elapsedRealtime() + TEMP_UNFREEZE_DURATION_MS);
        sLastPushTimeMs.put(targetUid, System.currentTimeMillis());
        return true;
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
        final Map<AppKey, PushApp> out = new ArrayMap<>();
        synchronized (mLock) {
            for (AppKey key : mExcluded) {
                obtainApp(out, key).excluded = true;
            }
        }
        final Snapshot snapshot = sSnapshot;
        for (Map.Entry<Integer, Long> e : sLastPushTimeMs.entrySet()) {
            final int uid = e.getKey();
            final Set<String> packages = snapshot.packagesByUid.get(uid);
            if (packages == null) continue;
            for (String pkg : packages) {
                obtainApp(out, new AppKey(pkg, UserHandle.getUserId(uid))).lastPushTime =
                        e.getValue();
            }
        }
        return new ArrayList<>(out.values());
    }

    private static PushApp obtainApp(Map<AppKey, PushApp> map, AppKey key) {
        return map.computeIfAbsent(key, k -> {
            final PushApp app = new PushApp();
            app.packageName = k.packageName;
            app.userId = k.userId;
            return app;
        });
    }

    @Override
    public void setAppExcluded(@NonNull String packageName, int userId, boolean excluded) {
        enforcePlatformCaller();
        if (packageName == null || packageName.isEmpty()) {
            throw new IllegalArgumentException("packageName is empty");
        }
        final AppKey key = new AppKey(packageName, userId);
        final long token = Binder.clearCallingIdentity();
        try {
            synchronized (mLock) {
                final boolean changed = excluded ? mExcluded.add(key) : mExcluded.remove(key);
                if (!changed) return;
                rebuildSnapshotLocked();
                saveLocked();
            }
            if (sActive) {
                forceStopPackage(packageName, userId);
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
        final int flags = PackageManager.MATCH_DIRECT_BOOT_AWARE
                | PackageManager.MATCH_DIRECT_BOOT_UNAWARE
                | PackageManager.MATCH_DISABLED_COMPONENTS
                | PackageManager.MATCH_UNINSTALLED_PACKAGES;
        final Set<Integer> verifiedXmsf = new ArraySet<>();
        final Set<Integer> xmsfUsers = new ArraySet<>();
        final Set<Integer> exemptAppIds = new ArraySet<>();
        final Set<Integer> excludedUids = new ArraySet<>();
        final SparseArray<Set<String>> packagesByUid = new SparseArray<>();
        for (UserInfo user : users) {
            for (ApplicationInfo info : pm.getInstalledApplicationsAsUser(flags, user.id)) {
                final boolean installed = (info.flags & ApplicationInfo.FLAG_INSTALLED) != 0;
                if (XMSF_PACKAGE.equals(info.packageName) && installed && info.enabled) {
                    xmsfUsers.add(user.id);
                    if (isVerifiedXmsf(pm, info, user.id)) {
                        verifiedXmsf.add(info.uid);
                    }
                }
                if ((info.flags & ApplicationInfo.FLAG_SYSTEM) != 0
                        || EXEMPT_PACKAGES.contains(info.packageName)) {
                    exemptAppIds.add(UserHandle.getAppId(info.uid));
                    continue;
                }
                if (!installed) continue;
                Set<String> packages = packagesByUid.get(info.uid);
                if (packages == null) {
                    packages = new ArraySet<>();
                    packagesByUid.put(info.uid, packages);
                }
                packages.add(info.packageName);
                if (mExcluded.contains(new AppKey(info.packageName, user.id))) {
                    excludedUids.add(info.uid);
                }
            }
        }

        final int state;
        if (!verifiedXmsf.isEmpty()) {
            state = IPushManager.XMSF_VERIFIED;
        } else if (!xmsfUsers.isEmpty()) {
            state = IPushManager.XMSF_UNVERIFIED;
        } else {
            state = IPushManager.XMSF_MISSING;
        }
        sSnapshot = new Snapshot(
                state, verifiedXmsf, xmsfUsers, exemptAppIds, excludedUids, packagesByUid);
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

    @GuardedBy("mLock")
    private void loadLocked() {
        mExcluded.clear();
        final AtomicFile file = new AtomicFile(getStoreFile());
        try {
            final String content = new String(file.readFully(), StandardCharsets.UTF_8);
            final JSONObject root = new JSONObject(content);
            if (root.optInt("version", 1) < STORE_VERSION) {
                return;
            }
            final JSONArray apps = root.optJSONArray("excluded");
            if (apps == null) {
                return;
            }
            for (int i = 0; i < apps.length(); i++) {
                final JSONObject obj = apps.optJSONObject(i);
                if (obj == null) continue;
                final String pkg = obj.optString("package", "");
                if (pkg.isEmpty()) continue;
                mExcluded.add(new AppKey(pkg, obj.optInt("user", UserHandle.USER_SYSTEM)));
            }
        } catch (FileNotFoundException ignored) {
            // 首次使用尚未保存
        } catch (IOException | JSONException e) {
            Slog.w(TAG, "Failed to load push config", e);
        }
    }

    @GuardedBy("mLock")
    private void saveLocked() {
        final String json;
        try {
            final JSONArray apps = new JSONArray();
            for (AppKey key : mExcluded) {
                apps.put(new JSONObject()
                        .put("package", key.packageName)
                        .put("user", key.userId));
            }
            json = new JSONObject()
                    .put("version", STORE_VERSION)
                    .put("excluded", apps)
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
