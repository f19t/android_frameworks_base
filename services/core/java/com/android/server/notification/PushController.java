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
import android.util.SparseIntArray;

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
 * Level 0/1 属性伪装规则下发（coreSettings）以及与墓碑控制器的短时唤醒联动。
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
    /** 同一目标 UID 的短时电源豁免限流间隔。 */
    private static final long TEMP_ALLOWLIST_RATE_LIMIT_MS = 10_000L;

    /** 银行、支付及系统关键包：硬禁止伪装（Level 1/2）。 */
    private static final Set<String> PROTECTED_PACKAGES = new ArraySet<>(Arrays.asList(
            "com.eg.android.AlipayGphone",
            "com.unionpay",
            "com.icbc",
            "com.android.bankabc",
            "com.chinamworld.main",
            "com.chinamworld.bocmbci",
            "com.bankcomm.Bankcomm",
            "com.yitong.mbank.psbc",
            "cmb.pb",
            "com.pingan.paces.ccms",
            "com.cib.cibmb",
            "com.ecitic.bank.mobile",
            "com.cebbank.mobile.cemb",
            "cn.com.spdb.mobilebank.per",
            "com.hxb.mobile.client",
            "cn.com.cmbc.newmbank",
            "com.cgbchina.xpt",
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

    private static final class Rule {
        final boolean allowDelegate;
        final int spoofLevel;

        Rule(boolean allowDelegate, int spoofLevel) {
            this.allowDelegate = allowDelegate;
            this.spoofLevel = spoofLevel;
        }
    }

    private static volatile PushController sInstance;
    private static volatile boolean sActive = false;
    private static volatile boolean sXmsfInstalled = false;
    private static volatile boolean sXmsfVerified = false;
    private static volatile Set<Integer> sVerifiedXmsfUids = Collections.emptySet();
    private static volatile Set<Integer> sDelegateAllowedUids = Collections.emptySet();
    private static volatile SparseArray<String> sUidToPackage = new SparseArray<>();
    private static volatile SparseIntArray sUidSpoofLevels = new SparseIntArray();

    private static final ConcurrentHashMap<Integer, Long> sTempUnfreezeUntilMs =
            new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<Integer, Long> sLastTempAllowlistMs =
            new ConcurrentHashMap<>();

    private final Context mContext;
    private final Handler mBgHandler;
    private final String mExpectedCertSha256;
    private final Object mLock = new Object();

    @GuardedBy("mLock")
    private final Map<AppKey, Rule> mRules = new ArrayMap<>();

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
                final int userId = getSendingUserId();
                synchronized (mLock) {
                    if (Intent.ACTION_PACKAGE_REMOVED.equals(action) && !replacing) {
                        if (mRules.remove(new AppKey(pkg, userId)) != null) {
                            saveLocked();
                        }
                    }
                    if (XMSF_PACKAGE.equals(pkg)
                            || hasRuleForPackageLocked(pkg, userId)) {
                        rebuildSnapshotLocked();
                    }
                }
            }
        }, UserHandle.ALL, pkgFilter, null, mBgHandler);

        final IntentFilter userFilter = new IntentFilter(Intent.ACTION_USER_STARTED);
        mContext.registerReceiverAsUser(new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                synchronized (mLock) {
                    rebuildSnapshotLocked();
                }
            }
        }, UserHandle.ALL, userFilter, null, mBgHandler);
    }

    @GuardedBy("mLock")
    private boolean hasRuleForPackageLocked(String pkg, int userId) {
        return mRules.containsKey(new AppKey(pkg, userId));
    }

    private void updateActiveState(boolean stopSpoofedOnDisable) {
        final ContentResolver resolver = mContext.getContentResolver();
        final boolean masterOn = Settings.Secure.getIntForUser(
                resolver, KEY_MASTER, 1, UserHandle.USER_SYSTEM) != 0;
        final boolean pushOn = Settings.Secure.getIntForUser(
                resolver, KEY_ENABLED, 0, UserHandle.USER_SYSTEM) == 1;
        final boolean next = masterOn && pushOn;
        final boolean prev = sActive;
        sActive = next;
        if (prev && !next && stopSpoofedOnDisable) {
            final List<AppKey> toStop = new ArrayList<>();
            synchronized (mLock) {
                for (Map.Entry<AppKey, Rule> e : mRules.entrySet()) {
                    if (e.getValue().spoofLevel > PushApp.SPOOF_NONE) {
                        toStop.add(e.getKey());
                    }
                }
            }
            for (AppKey key : toStop) {
                forceStopPackage(key.packageName, key.userId);
            }
        }
    }

    // ==================== 静态无锁快速路径（供 AMS/NMS/Tombstone 调用） ====================

    /**
     * 随进程启动下发 Level 1 属性伪装级别。
     * 已验签的 xmsf 自身也会收到 MIUI 版本号，使其走 notifyAsPackage 建渠道分支。
     */
    public static Bundle addAppSettings(int uid, Bundle coreSettings) {
        if (!sActive || uid < Process.FIRST_APPLICATION_UID) {
            return coreSettings;
        }
        int level = PushApp.SPOOF_NONE;
        if (sVerifiedXmsfUids.contains(uid)) {
            level = PushApp.SPOOF_MIUI_VERSION;
        } else {
            level = sUidSpoofLevels.get(uid, PushApp.SPOOF_NONE);
        }
        if (level < PushApp.SPOOF_MIUI_VERSION) {
            return coreSettings;
        }
        final Bundle settings = new Bundle(coreSettings);
        settings.putInt(PushSpoof.KEY_SPOOF_LEVEL, level);
        return settings;
    }

    /**
     * 五重校验：功能开启 + 调用包名为 xmsf + 已通过系统应用与证书 SHA-256 校验
     * + 同用户 + 目标 UID 在允许名单内且与 targetPkg 精确匹配。
     */
    public static boolean canDelegateNotification(
            @Nullable String callingPkg, int callingUid,
            @Nullable String targetPkg, int targetUid, int userId) {
        if (!sActive || !XMSF_PACKAGE.equals(callingPkg) || targetPkg == null) {
            return false;
        }
        if (!sVerifiedXmsfUids.contains(callingUid)) {
            return false;
        }
        if (UserHandle.getUserId(callingUid) != userId
                || UserHandle.getUserId(targetUid) != userId) {
            return false;
        }
        return sDelegateAllowedUids.contains(targetUid)
                && targetPkg.equals(sUidToPackage.get(targetUid));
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
     * 已验签的 xmsf 拉起或绑定允许名单内的目标应用时放行，并记录短时临时解冻窗口。
     */
    public static boolean shouldAllowXmsfWakeup(
            int callerUid, @Nullable String targetPkg, int targetUid) {
        if (!sActive || targetPkg == null) {
            return false;
        }
        if (!sVerifiedXmsfUids.contains(callerUid)) {
            return false;
        }
        if (UserHandle.getUserId(callerUid) != UserHandle.getUserId(targetUid)) {
            return false;
        }
        if (!sDelegateAllowedUids.contains(targetUid)
                || !targetPkg.equals(sUidToPackage.get(targetUid))) {
            return false;
        }
        final long now = SystemClock.elapsedRealtime();
        sTempUnfreezeUntilMs.put(targetUid, now + TEMP_UNFREEZE_DURATION_MS);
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
    public boolean isXmsfInstalled() {
        enforcePlatformCaller();
        return sXmsfInstalled;
    }

    @Override
    public boolean isXmsfVerified() {
        enforcePlatformCaller();
        return sXmsfVerified;
    }

    @Override
    public List<PushApp> getApps() {
        enforcePlatformCaller();
        final List<PushApp> out = new ArrayList<>();
        synchronized (mLock) {
            for (Map.Entry<AppKey, Rule> e : mRules.entrySet()) {
                final PushApp app = new PushApp();
                app.packageName = e.getKey().packageName;
                app.userId = e.getKey().userId;
                app.allowDelegate = e.getValue().allowDelegate;
                app.spoofLevel = e.getValue().spoofLevel;
                out.add(app);
            }
        }
        return out;
    }

    @Override
    public void setAppRule(
            @NonNull String packageName, int userId, boolean allowDelegate, int spoofLevel) {
        enforcePlatformCaller();
        if (packageName == null || packageName.isEmpty()) {
            throw new IllegalArgumentException("packageName is empty");
        }
        if (spoofLevel < PushApp.SPOOF_NONE || spoofLevel > PushApp.SPOOF_MIUI_VERSION) {
            throw new IllegalArgumentException("unsupported spoofLevel: " + spoofLevel);
        }
        if (spoofLevel > PushApp.SPOOF_NONE && PROTECTED_PACKAGES.contains(packageName)) {
            throw new IllegalArgumentException("protected package cannot be spoofed: "
                    + packageName);
        }
        final boolean spoofChanged;
        synchronized (mLock) {
            final AppKey key = new AppKey(packageName, userId);
            final Rule prev = mRules.get(key);
            final int prevSpoof = prev != null ? prev.spoofLevel : PushApp.SPOOF_NONE;
            if (!allowDelegate && spoofLevel == PushApp.SPOOF_NONE) {
                mRules.remove(key);
            } else {
                mRules.put(key, new Rule(allowDelegate, spoofLevel));
            }
            spoofChanged = prevSpoof != spoofLevel;
            rebuildSnapshotLocked();
            saveLocked();
        }
        if (spoofChanged && sActive) {
            forceStopPackage(packageName, userId);
        }
    }

    @Override
    public void removeApp(@NonNull String packageName, int userId) {
        enforcePlatformCaller();
        if (packageName == null || packageName.isEmpty()) {
            return;
        }
        final boolean hadSpoof;
        synchronized (mLock) {
            final Rule removed = mRules.remove(new AppKey(packageName, userId));
            hadSpoof = removed != null && removed.spoofLevel > PushApp.SPOOF_NONE;
            if (removed != null) {
                rebuildSnapshotLocked();
                saveLocked();
            }
        }
        if (hadSpoof && sActive) {
            forceStopPackage(packageName, userId);
        }
    }

    @Override
    public boolean isProtectedPackage(@NonNull String packageName) {
        enforcePlatformCaller();
        return packageName != null && PROTECTED_PACKAGES.contains(packageName);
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

        boolean installed = false;
        final Set<Integer> verifiedXmsf = new ArraySet<>();
        for (UserInfo user : users) {
            try {
                final PackageInfo pi = pm.getPackageInfoAsUser(
                        XMSF_PACKAGE,
                        PackageManager.GET_SIGNING_CERTIFICATES
                                | PackageManager.MATCH_DIRECT_BOOT_AUTO,
                        user.id);
                if (pi == null || pi.applicationInfo == null) {
                    continue;
                }
                if ((pi.applicationInfo.flags & ApplicationInfo.FLAG_SYSTEM) == 0) {
                    continue;
                }
                installed = true;
                if (matchesExpectedCertificate(pi)) {
                    verifiedXmsf.add(pi.applicationInfo.uid);
                }
            } catch (PackageManager.NameNotFoundException ignored) {
                // 该用户未安装 xmsf
            }
        }

        final Set<Integer> delegateUids = new ArraySet<>();
        final SparseArray<String> uidToPkg = new SparseArray<>();
        final SparseIntArray spoofLevels = new SparseIntArray();
        for (Map.Entry<AppKey, Rule> e : mRules.entrySet()) {
            final AppKey key = e.getKey();
            final Rule rule = e.getValue();
            try {
                final int uid = pm.getPackageUidAsUser(
                        key.packageName, PackageManager.MATCH_DIRECT_BOOT_AUTO, key.userId);
                if (uid < Process.FIRST_APPLICATION_UID) {
                    continue;
                }
                uidToPkg.put(uid, key.packageName);
                if (rule.allowDelegate) {
                    delegateUids.add(uid);
                }
                if (rule.spoofLevel > PushApp.SPOOF_NONE
                        && !PROTECTED_PACKAGES.contains(key.packageName)) {
                    spoofLevels.put(uid, rule.spoofLevel);
                }
            } catch (PackageManager.NameNotFoundException ignored) {
                // 目标应用暂未安装
            }
        }

        sXmsfInstalled = installed;
        sXmsfVerified = !verifiedXmsf.isEmpty();
        sVerifiedXmsfUids = Collections.unmodifiableSet(verifiedXmsf);
        sDelegateAllowedUids = Collections.unmodifiableSet(delegateUids);
        sUidToPackage = uidToPkg;
        sUidSpoofLevels = spoofLevels;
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
        mRules.clear();
        final AtomicFile file = new AtomicFile(getStoreFile());
        try {
            final String content = new String(file.readFully(), StandardCharsets.UTF_8);
            final JSONObject root = new JSONObject(content);
            final JSONArray apps = root.optJSONArray("apps");
            if (apps == null) {
                return;
            }
            for (int i = 0; i < apps.length(); i++) {
                final JSONObject obj = apps.optJSONObject(i);
                if (obj == null) continue;
                final String pkg = obj.optString("package", "");
                if (pkg.isEmpty()) continue;
                final int userId = obj.optInt("user", UserHandle.USER_SYSTEM);
                final boolean allowDelegate = obj.optBoolean("allowDelegate", true);
                int spoofLevel = obj.optInt("spoofLevel", PushApp.SPOOF_NONE);
                if (spoofLevel < PushApp.SPOOF_NONE || spoofLevel > PushApp.SPOOF_MIUI_VERSION
                        || PROTECTED_PACKAGES.contains(pkg)) {
                    spoofLevel = PushApp.SPOOF_NONE;
                }
                if (!allowDelegate && spoofLevel == PushApp.SPOOF_NONE) {
                    continue;
                }
                mRules.put(new AppKey(pkg, userId), new Rule(allowDelegate, spoofLevel));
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
            for (Map.Entry<AppKey, Rule> e : mRules.entrySet()) {
                apps.put(new JSONObject()
                        .put("package", e.getKey().packageName)
                        .put("user", e.getKey().userId)
                        .put("allowDelegate", e.getValue().allowDelegate)
                        .put("spoofLevel", e.getValue().spoofLevel));
            }
            json = new JSONObject().put("apps", apps).toString();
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
