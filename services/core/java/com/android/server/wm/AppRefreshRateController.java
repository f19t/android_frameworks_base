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

package com.android.server.wm;

import android.annotation.NonNull;
import android.annotation.Nullable;
import android.content.BroadcastReceiver;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.database.ContentObserver;
import android.net.Uri;
import android.os.Binder;
import android.os.Environment;
import android.os.Handler;
import android.os.Process;
import android.os.SystemProperties;
import android.os.UserHandle;
import android.provider.Settings;
import android.util.AtomicFile;
import android.util.Slog;
import android.view.AppRefreshRateRule;
import android.view.Display;
import android.view.DisplayInfo;
import android.view.IAppRefreshRateManager;

import com.android.internal.annotations.GuardedBy;
import com.android.internal.os.BackgroundThread;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * 分应用刷新率上限控制器。
 *
 * <p>规则保存在 {@code /data/system/ext_refresh_rate.json}，不写入 {@code Settings.Secure}。
 * 运行时通过不可变快照 {@link #mActiveLimits} 供 {@link RefreshRatePolicy} 无锁读取；
 * 总开关或子开关关闭时快照为空表，完全恢复原生行为。
 */
final class AppRefreshRateController extends IAppRefreshRateManager.Stub {
    private static final String TAG = "AppRefreshRate";

    private static final String KEY_FEATURES_ENABLED = "ext_features_enabled";
    private static final String KEY_APP_REFRESH_RATE = "ext_app_refresh_rate";
    private static final String FILE_NAME = "ext_refresh_rate.json";

    private static final int MIN_REFRESH_RATE_HZ = 30;
    private static final int MAX_REFRESH_RATE_HZ = 240;

    private final WindowManagerService mWmService;
    private final Context mContext;
    private final Handler mHandler = BackgroundThread.getHandler();

    private final Object mLock = new Object();
    @GuardedBy("mLock")
    private final Map<String, Integer> mRules = new TreeMap<>();
    @GuardedBy("mLock")
    private boolean mEnabled;

    /** 无锁只读快照：包名 -> 允许的最高刷新率（Hz）。关闭时为空表。 */
    private volatile Map<String, Float> mActiveLimits = Collections.emptyMap();

    AppRefreshRateController(@NonNull WindowManagerService wmService, @NonNull Context context) {
        mWmService = wmService;
        mContext = context;
    }

    /** 系统服务就绪后调用一次。 */
    void start() {
        // 告诉设置 App 系统已包含此功能，否则入口会置灰。
        SystemProperties.set("sys." + KEY_APP_REFRESH_RATE, "1");
        synchronized (mLock) {
            loadLocked();
            mEnabled = isFeatureEnabled();
            publishLocked();
        }

        final ContentResolver resolver = mContext.getContentResolver();
        final ContentObserver observer = new ContentObserver(mHandler) {
            @Override
            public void onChange(boolean selfChange) {
                refreshEnabledState();
            }
        };
        resolver.registerContentObserver(Settings.Secure.getUriFor(KEY_FEATURES_ENABLED),
                false, observer, UserHandle.USER_ALL);
        resolver.registerContentObserver(Settings.Secure.getUriFor(KEY_APP_REFRESH_RATE),
                false, observer, UserHandle.USER_ALL);

        final IntentFilter packageFilter = new IntentFilter(Intent.ACTION_PACKAGE_FULLY_REMOVED);
        packageFilter.addDataScheme("package");
        mContext.registerReceiverAsUser(new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                onPackageRemoved(intent);
            }
        }, UserHandle.ALL, packageFilter, null, mHandler);
    }

    /** 供 RefreshRatePolicy 无锁调用。返回 0 表示不限制。 */
    float getMaxRefreshRateForPackage(@Nullable String packageName) {
        if (packageName == null) {
            return 0f;
        }
        final Float limit = mActiveLimits.get(packageName);
        return limit == null ? 0f : limit;
    }

    @Override
    public List<AppRefreshRateRule> getRules() {
        enforceSystemOrPlatformCaller();
        final List<AppRefreshRateRule> result = new ArrayList<>();
        synchronized (mLock) {
            for (Map.Entry<String, Integer> entry : mRules.entrySet()) {
                final AppRefreshRateRule rule = new AppRefreshRateRule();
                rule.packageName = entry.getKey();
                rule.maxRefreshRate = entry.getValue();
                result.add(rule);
            }
        }
        return result;
    }

    @Override
    public void setPackageMaxRefreshRate(String packageName, int maxRefreshRate) {
        enforceSystemOrPlatformCaller();
        if (packageName == null || packageName.isEmpty()) {
            throw new IllegalArgumentException("packageName is empty");
        }
        final String trimmed = packageName.trim();
        if (trimmed.isEmpty()) {
            throw new IllegalArgumentException("packageName is empty");
        }
        final int normalized = maxRefreshRate <= 0
                ? 0
                : Math.max(MIN_REFRESH_RATE_HZ, Math.min(MAX_REFRESH_RATE_HZ, maxRefreshRate));

        boolean changed;
        final String jsonText;
        synchronized (mLock) {
            if (normalized == 0) {
                changed = mRules.remove(trimmed) != null;
            } else {
                final Integer prev = mRules.put(trimmed, normalized);
                changed = prev == null || prev != normalized;
            }
            if (!changed) {
                return;
            }
            publishLocked();
            jsonText = serializeLocked();
        }
        saveAsync(jsonText);
        requestTraversal();
    }

    @Override
    public int[] getSupportedRefreshRates() {
        enforceSystemOrPlatformCaller();
        final TreeSet<Integer> rates = new TreeSet<>();
        synchronized (mWmService.mGlobalLock) {
            final DisplayContent dc = mWmService.getDefaultDisplayContentLocked();
            if (dc != null) {
                final DisplayInfo info = dc.getDisplayInfo();
                if (info != null && info.supportedModes != null) {
                    final Display.Mode defaultMode = info.getDefaultMode();
                    final int defaultW = defaultMode != null ? defaultMode.getPhysicalWidth() : 0;
                    final int defaultH = defaultMode != null ? defaultMode.getPhysicalHeight() : 0;
                    for (Display.Mode mode : info.supportedModes) {
                        if (defaultW > 0 && defaultH > 0
                                && (mode.getPhysicalWidth() != defaultW
                                || mode.getPhysicalHeight() != defaultH)) {
                            continue;
                        }
                        final int hz = Math.round(mode.getRefreshRate());
                        if (hz >= 60) {
                            rates.add(hz);
                        }
                    }
                }
            }
        }
        if (rates.isEmpty()) {
            return new int[] {60};
        }
        final int[] result = new int[rates.size()];
        int i = 0;
        for (int hz : rates) {
            result[i++] = hz;
        }
        return result;
    }

    void dump(@NonNull PrintWriter pw) {
        pw.println("App Refresh Rate Limits:");
        synchronized (mLock) {
            pw.println("  enabled=" + mEnabled + " rules=" + mRules.size());
            for (Map.Entry<String, Integer> entry : mRules.entrySet()) {
                pw.println("    " + entry.getKey() + " -> " + entry.getValue() + " Hz");
            }
        }
    }

    private void refreshEnabledState() {
        final boolean enabled = isFeatureEnabled();
        synchronized (mLock) {
            if (mEnabled == enabled) {
                return;
            }
            mEnabled = enabled;
            publishLocked();
        }
        requestTraversal();
    }

    private boolean isFeatureEnabled() {
        final long identity = Binder.clearCallingIdentity();
        try {
            final ContentResolver resolver = mContext.getContentResolver();
            return Settings.Secure.getIntForUser(resolver, KEY_FEATURES_ENABLED, 1,
                    UserHandle.USER_CURRENT) != 0
                    && Settings.Secure.getIntForUser(resolver, KEY_APP_REFRESH_RATE, 0,
                    UserHandle.USER_CURRENT) == 1;
        } finally {
            Binder.restoreCallingIdentity(identity);
        }
    }

    private void onPackageRemoved(@NonNull Intent intent) {
        if (intent.getBooleanExtra(Intent.EXTRA_REPLACING, false)) {
            return;
        }
        final Uri data = intent.getData();
        final String packageName = data == null ? null : data.getSchemeSpecificPart();
        if (packageName == null) {
            return;
        }
        final String jsonText;
        synchronized (mLock) {
            if (mRules.remove(packageName) == null) {
                return;
            }
            publishLocked();
            jsonText = serializeLocked();
        }
        saveAsync(jsonText);
        requestTraversal();
    }

    @GuardedBy("mLock")
    private void publishLocked() {
        if (!mEnabled || mRules.isEmpty()) {
            mActiveLimits = Collections.emptyMap();
            return;
        }
        final Map<String, Float> snapshot = new HashMap<>(mRules.size());
        for (Map.Entry<String, Integer> entry : mRules.entrySet()) {
            snapshot.put(entry.getKey(), entry.getValue().floatValue());
        }
        mActiveLimits = Collections.unmodifiableMap(snapshot);
    }

    private void requestTraversal() {
        synchronized (mWmService.mGlobalLock) {
            mWmService.requestTraversal();
        }
    }

    private void enforceSystemOrPlatformCaller() {
        final int uid = Binder.getCallingUid();
        if (UserHandle.getAppId(uid) == Process.SYSTEM_UID) {
            return;
        }
        if (mContext.getPackageManager().checkUidSignatures(Process.SYSTEM_UID, uid)
                != PackageManager.SIGNATURE_MATCH) {
            throw new SecurityException("Caller uid " + uid + " is not platform signed");
        }
    }

    private static AtomicFile getFile() {
        return new AtomicFile(new File(Environment.getDataSystemDirectory(), FILE_NAME));
    }

    @GuardedBy("mLock")
    private void loadLocked() {
        mRules.clear();
        try {
            final String text = new String(getFile().readFully(), StandardCharsets.UTF_8);
            final JSONObject root = new JSONObject(text);
            final JSONArray arr = root.optJSONArray("rules");
            if (arr == null) {
                return;
            }
            for (int i = 0; i < arr.length(); i++) {
                final JSONObject item = arr.optJSONObject(i);
                if (item == null) {
                    continue;
                }
                final String pkg = item.optString("package", "").trim();
                final int maxHz = item.optInt("maxHz", 0);
                if (!pkg.isEmpty() && maxHz >= MIN_REFRESH_RATE_HZ && maxHz <= MAX_REFRESH_RATE_HZ) {
                    mRules.put(pkg, maxHz);
                }
            }
        } catch (FileNotFoundException e) {
            // 首次运行尚无配置文件。
        } catch (IOException | JSONException e) {
            Slog.e(TAG, "cannot read " + FILE_NAME, e);
        }
    }

    @GuardedBy("mLock")
    private String serializeLocked() {
        try {
            final JSONArray arr = new JSONArray();
            for (Map.Entry<String, Integer> entry : mRules.entrySet()) {
                arr.put(new JSONObject()
                        .put("package", entry.getKey())
                        .put("maxHz", entry.getValue()));
            }
            return new JSONObject().put("rules", arr).toString();
        } catch (JSONException e) {
            throw new IllegalStateException(e);
        }
    }

    private void saveAsync(@NonNull String jsonText) {
        mHandler.post(() -> {
            final AtomicFile file = getFile();
            FileOutputStream stream = null;
            try {
                stream = file.startWrite();
                stream.write(jsonText.getBytes(StandardCharsets.UTF_8));
                file.finishWrite(stream);
            } catch (IOException e) {
                Slog.e(TAG, "cannot save " + FILE_NAME, e);
                file.failWrite(stream);
            }
        });
    }
}
