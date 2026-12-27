/*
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

import static android.app.AdGuardApp.ACTION_JUMP;
import static android.app.AdGuardApp.ACTION_MARK;
import static android.app.AdGuardApp.ACTION_SKIP;
import static android.app.AdGuardApp.JUMP_ALLOW;
import static android.app.AdGuardApp.JUMP_ASK;
import static android.app.AdGuardApp.JUMP_DENY;
import static android.app.AdGuardApp.SHAKE_ALWAYS;
import static android.app.AdGuardApp.SHAKE_OFF;

import android.annotation.NonNull;
import android.annotation.Nullable;
import android.app.ActivityManager;
import android.app.ActivityOptions;
import android.app.AdGuardApp;
import android.app.AdGuardPage;
import android.app.ApplicationExitInfo;
import android.app.IAdGuardManager;
import android.app.Notification;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.role.RoleManager;
import android.content.ActivityNotFoundException;
import android.content.BroadcastReceiver;
import android.content.ContentResolver;
import android.content.Context;
import android.content.IIntentSender;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ActivityInfo;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.PackageManagerInternal;
import android.database.ContentObserver;
import android.graphics.Rect;
import android.net.Uri;
import android.os.Binder;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.ParcelFileDescriptor;
import android.os.Process;
import android.os.RemoteException;
import android.os.SystemClock;
import android.os.SystemProperties;
import android.os.UserHandle;
import android.provider.Settings;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import android.system.StructPollfd;
import android.util.ArrayMap;
import android.util.ArraySet;
import android.util.AtomicFile;
import android.util.Slog;
import android.util.SparseArray;
import android.view.AdGuard;
import android.view.IWindow;
import android.view.WindowManager;
import android.view.inputmethod.InputMethodInfo;
import android.widget.Toast;

import com.android.internal.R;
import com.android.internal.annotations.GuardedBy;
import com.android.internal.notification.SystemNotificationChannels;
import com.android.internal.os.BackgroundThread;
import com.android.internal.util.Preconditions;
import com.android.server.LocalServices;
import com.android.server.UiThread;
import com.android.server.inputmethod.InputMethodManagerInternal;
import com.android.server.pm.UserManagerInternal;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 广告拦截在系统里的部分：保存名单、标记和记录，决定应用能不能打开其他应用。找按钮、点击和拦摇一摇在应用自己的
 * 进程里做，见 {@link AdGuard}。
 *
 * <p>启动应用和启动界面时调用的静态方法只读取一份不可变的快照，不加锁，可以在持有任何锁时调用。持有 mLock 时不能
 * 调用窗口管理的代码。
 */
public final class AdGuardController extends IAdGuardManager.Stub {
    private static final String TAG = "AdGuard";

    private static final String KEY_FEATURES_ENABLED = "ext_features_enabled";
    private static final String KEY_AD_GUARD = "ext_ad_guard";
    private static final String KEY_TIP = "ext_ad_guard_tip";
    private static final String FILE_NAME = "ext_ad_guard.json";

    private static final String SETTINGS_PACKAGE = "org.f19t.settings";
    private static final String ACTION_CONFIRM_JUMP = "org.f19t.settings.action.CONFIRM_JUMP";
    private static final String ACTION_APP_PAGE = "org.f19t.settings.action.AD_GUARD_APP";

    private static final long MATCH_ANY = PackageManager.MATCH_DISABLED_COMPONENTS
            | PackageManager.MATCH_DIRECT_BOOT_AWARE | PackageManager.MATCH_DIRECT_BOOT_UNAWARE;

    /** 付款和聊天不能出错，不处理它们。 */
    private static final Set<String> NEVER_LISTED =
            Set.of("com.tencent.mm", "com.eg.android.AlipayGphone", "com.unionpay");

    /**
     * 其他应用用来登录、分享和付款的入口，始终放行。广告也会打开这些应用，所以只放行入口，不放行整个应用。
     */
    private static final Set<String> SERVICE_ENTRIES = Set.of(
            "com.tencent.mm/com.tencent.mm.plugin.base.stub.WXEntryActivity",
            "com.tencent.mm/com.tencent.mm.plugin.base.stub.WXPayEntryActivity",
            "com.tencent.mm/com.tencent.mm.plugin.wallet_index.ui.OrderHandlerUI",
            "com.tencent.mobileqq/com.tencent.open.agent.AgentActivity",
            "com.tencent.mobileqq/com.tencent.open.agent.PublicFragmentActivityForOpenSDK",
            "com.eg.android.AlipayGphone/com.alipay.android.app.TransProcessPayActivity");

    /** 广告常打开的系统应用，其他系统应用不问。 */
    private static final Set<String> ASK_SYSTEM_APPS =
            Set.of("com.android.vending", "com.android.chrome", "org.lineageos.jelly");

    private static final int MAX_LOGS = 20;
    private static final int MAX_MARKS = 20;
    private static final int MAX_IGNORED = 50;
    private static final int MAX_BUTTONS = 200;
    /** 应用给出的按钮列表只有三层，更深的一定是乱写的，解析时会耗尽栈。 */
    private static final int MAX_JSON_DEPTH = 5;
    private static final int MAX_MARK_TEXT_LENGTH = 1_500;
    private static final String[] MARK_TEXTS = {"page", "name", "type", "path", "shape"};
    private static final String[] MARK_NUMBERS = {"w", "h", "x", "y"};
    private static final int MAX_KEY_LENGTH = 300;
    private static final int MAX_PAGE_BYTES = 512 * 1024;
    private static final int MAX_REPORTS_PER_MINUTE = 30;
    private static final int COUNT_DAYS = 7;

    private static final long SAVE_DELAY_MS = 10_000;
    /** 处理后这么久以内闪退，算与处理有关。 */
    private static final long CRASH_WINDOW_MS = 10_000;
    private static final int MAX_CRASHES = 2;
    /** 有的应用自己接住异常再退出。时间放短，不把用户退出应用算进来。 */
    private static final long EXIT_WINDOW_MS = 3_000;
    /** 刚回答过不打开，短时间内再次跳转时不再询问，例如一直在晃手机。 */
    private static final long REPEAT_MS = 3_000;
    private static final long ASK_TIMEOUT_MS = 60_000;
    private static final long FIND_TIMEOUT_MS = 2_000;

    private record AppKey(String packageName, int userId) {}

    private static final class Log {
        long id;
        int action;
        long time;
        /** 应用上报的位置，或跳转的目标应用。撤销后据此不再处理。 */
        String key;
        boolean undone;
    }

    private static final class App {
        boolean paused;
        boolean skip;
        boolean close;
        int shake;
        int jump;
        /** 应用进程给出的描述，加上 id 和 time。 */
        final List<JSONObject> marks = new ArrayList<>();
        /** 目标应用到 JUMP_ALLOW 或 JUMP_DENY。 */
        final ArrayMap<String, Integer> jumps = new ArrayMap<>();
        /** 新的在前。 */
        final List<Log> logs = new ArrayList<>();
        /** 撤销过的位置。 */
        final ArraySet<String> ignored = new ArraySet<>();
        /** 1970 年以来的天数到次数。 */
        final ArrayMap<Long, Integer> counts = new ArrayMap<>();

        // 以下不保存
        /** 最近一次即将点击的时间，0 表示之后没有闪退过或已经判断过。 */
        long clickTime;
        int crashes;
        long reportWindow;
        int reports;
    }

    /** 启动应用和界面时要用到的内容。 */
    private record Snapshot(AppKey key, String config, int jump, Map<String, Integer> jumps) {}

    /** 正在询问的一次跳转。 */
    private record Ask(int id, int uid, AppKey source, String target, PendingIntent start,
            long time) {}

    private record Refused(String target, long time) {}

    /** 手动标记时找到的页面。 */
    private record Page(AppKey key, int uid, IWindow window, JSONArray buttons) {}

    @Nullable
    private static volatile AdGuardController sInstance;
    /** uid 到设置，每次改动都整份替换。总开关关闭时为空。 */
    private static volatile SparseArray<Snapshot> sApps = new SparseArray<>(0);

    private final ActivityTaskManagerService mService;
    private final Context mContext;
    private final Handler mHandler = BackgroundThread.getHandler();
    private final PackageManagerInternal mPackageManager =
            LocalServices.getService(PackageManagerInternal.class);
    private final UserManagerInternal mUserManager =
            LocalServices.getService(UserManagerInternal.class);

    private final Object mLock = new Object();
    /** 主用户到名单。工作资料、克隆空间里的应用归主用户管理。 */
    @GuardedBy("mLock")
    private final SparseArray<ArrayMap<AppKey, App>> mStates = new SparseArray<>();
    @GuardedBy("mLock")
    private final ArraySet<Integer> mPendingSaves = new ArraySet<>();
    @GuardedBy("mLock")
    private long mLastLogId;
    @GuardedBy("mLock")
    @Nullable
    private Page mPage;

    /** 应用最近一次打开的时间，只用于在询问时显示。 */
    private final Map<Integer, Long> mOpened = new ConcurrentHashMap<>();
    /** uid 到正在询问的跳转，每个应用最多一个。 */
    private final Map<Integer, Ask> mAsks = new ConcurrentHashMap<>();
    private final Map<Integer, Refused> mRefused = new ConcurrentHashMap<>();
    @GuardedBy("ActivityTaskManagerService.mGlobalLock")
    private int mLastAskId;

    //=================================================================
    // 供各模块判断

    /** 应用启动时，把它自己的设置附在系统设置里一起传过去。不在名单内的应用原样返回，其他应用看不到。 */
    public static Bundle addAppSettings(int uid, Bundle coreSettings) {
        final Snapshot app = sApps.get(uid);
        if (app == null) {
            return coreSettings;
        }
        final Bundle settings = new Bundle(coreSettings);
        settings.putString(AdGuard.KEY_CONFIG, app.config);
        return settings;
    }

    /**
     * 应用要打开另一个应用时，是否先拦下。拦下后应用会以为已经打开成功。需要询问时在这里安排弹窗，用户同意后再
     * 由系统打开。
     *
     * @param needsResult 应用在等返回结果，拦下会让它收到“已取消”，所以不处理
     */
    @GuardedBy("ActivityTaskManagerService.mGlobalLock")
    static boolean shouldAbortStart(int callingUid, int realCallingUid,
            @Nullable String callingPackage, @Nullable String callingFeatureId, Intent intent,
            @Nullable String resolvedType, ActivityInfo target, int userId, boolean needsResult) {
        final Snapshot app = sApps.get(callingUid);
        final AdGuardController controller = sInstance;
        if (app == null || controller == null || app.jump == JUMP_ALLOW || needsResult
                // 用户点通知或桌面图标打开的，不是应用自己跳转
                || realCallingUid != callingUid
                // 后台启动界面由系统原有的规则处理
                || !controller.mService.hasActiveVisibleWindow(callingUid)
                || target.applicationInfo.uid == callingUid
                || (target.applicationInfo.isSystemApp()
                        && !ASK_SYSTEM_APPS.contains(target.packageName))
                || isServiceEntry(intent, target)) {
            return false;
        }
        try {
            return controller.abortStart(app, callingUid, callingPackage, callingFeatureId, intent,
                    resolvedType, target.packageName, userId);
        } catch (RuntimeException e) {
            // 出错时宁可放行，不能影响启动界面。
            Slog.e(TAG, "cannot check start of " + target.packageName, e);
            return false;
        }
    }

    private static boolean isServiceEntry(Intent intent, ActivityInfo target) {
        final String action = intent.getAction();
        if (Intent.ACTION_SEND.equals(action) || Intent.ACTION_SEND_MULTIPLE.equals(action)
                || target.packageName.equals("com.unionpay")
                || SERVICE_ENTRIES.contains(target.packageName + "/" + target.name)) {
            return true;
        }
        final Uri data = intent.getData();
        if (data == null || !data.isHierarchical()) {
            return false;
        }
        // QQ 分享，以及网页付款时打开的微信和支付宝收银台
        return ("mqqapi".equals(data.getScheme()) && "share".equals(data.getHost()))
                || ("weixin".equals(data.getScheme()) && "wap".equals(data.getHost()))
                || ("alipays".equals(data.getScheme())
                        && "20000125".equals(data.getQueryParameter("appId")));
    }

    static void start(ActivityTaskManagerService service) {
        try {
            final AdGuardController controller = new AdGuardController(service);
            controller.init();
            sInstance = controller;
        } catch (RuntimeException e) {
            // 在开机流程中，出错会反复重启。没有这个功能也能正常使用。
            sApps = new SparseArray<>(0);
            Slog.e(TAG, "cannot start", e);
            return;
        }
        // 告诉设置 App 系统里有这个功能，否则它的入口是灰的。
        SystemProperties.set("sys." + KEY_AD_GUARD, "1");
    }

    @Nullable
    static AdGuardController getInstance() {
        return sInstance;
    }

    //=================================================================
    // 跳转

    /** 在启动界面的流程中调用，不能加 mLock，也不能做慢的事情。 */
    @GuardedBy("ActivityTaskManagerService.mGlobalLock")
    private boolean abortStart(Snapshot app, int uid, String callingPackage,
            String callingFeatureId, Intent intent, String resolvedType, String target,
            int userId) {
        final int decision = app.jumps.getOrDefault(target, app.jump);
        if (decision == JUMP_ALLOW) {
            return false;
        }
        final long now = SystemClock.elapsedRealtime();
        if (decision == JUMP_DENY) {
            mHandler.post(() -> onJumpRefused(app.key, target));
            return true;
        }
        final Refused refused = mRefused.get(uid);
        if (refused != null && refused.target.equals(target) && now - refused.time < REPEAT_MS) {
            return true;
        }
        final Ask current = mAsks.get(uid);
        if (current != null && now - current.time < ASK_TIMEOUT_MS) {
            // 已经在询问，多出来的跳转直接丢掉。
            return true;
        }

        final IIntentSender sender = mService.getIntentSenderLocked(
                ActivityManager.INTENT_SENDER_ACTIVITY, callingPackage, callingFeatureId, uid,
                userId, null /* token */, null /* resultWho */, 0 /* requestCode */,
                new Intent[] {new Intent(intent)}, new String[] {resolvedType},
                PendingIntent.FLAG_CANCEL_CURRENT | PendingIntent.FLAG_ONE_SHOT
                        | PendingIntent.FLAG_IMMUTABLE,
                ActivityOptions.makeBasic().setPendingIntentCreatorBackgroundActivityStartMode(
                        ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED).toBundle());
        if (sender == null) {
            return false;
        }
        final Ask ask = new Ask(++mLastAskId, uid, app.key, target, new PendingIntent(sender), now);
        mAsks.put(uid, ask);
        mHandler.post(() -> showAsk(ask));
        return true;
    }

    private void showAsk(Ask ask) {
        final Long opened = mOpened.get(ask.uid);
        final Intent intent = new Intent(ACTION_CONFIRM_JUMP).setPackage(SETTINGS_PACKAGE)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_NO_ANIMATION
                        | Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS)
                .putExtra(Intent.EXTRA_PACKAGE_NAME, ask.source.packageName)
                .putExtra(Intent.EXTRA_USER_ID, ask.source.userId)
                .putExtra("target", ask.target)
                .putExtra("id", ask.id)
                .putExtra("since_open", opened == null ? -1L : ask.time - opened);
        try {
            mContext.startActivityAsUser(intent,
                    UserHandle.of(mUserManager.getProfileParentId(ask.source.userId)));
        } catch (ActivityNotFoundException | SecurityException e) {
            Slog.e(TAG, "cannot ask", e);
            mAsks.remove(ask.uid, ask);
            open(ask);
        }
    }

    private void open(Ask ask) {
        try {
            // 以系统的身份发出，不会再次询问。
            ask.start.send(ActivityOptions.makeBasic().setPendingIntentBackgroundActivityStartMode(
                    ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED).toBundle());
        } catch (PendingIntent.CanceledException e) {
            Slog.w(TAG, "cannot open " + ask.target, e);
        }
    }

    @Override
    public void answerJump(int id, boolean open, boolean remember) {
        enforceCallerAndGetOwner();
        final long identity = Binder.clearCallingIdentity();
        try {
            for (Ask ask : mAsks.values()) {
                if (ask.id != id || !mAsks.remove(ask.uid, ask)) {
                    continue;
                }
                if (remember) {
                    final int owner = mUserManager.getProfileParentId(ask.source.userId);
                    synchronized (mLock) {
                        final App app = getStateLocked(owner).get(ask.source);
                        if (app != null) {
                            app.jumps.put(ask.target, open ? JUMP_ALLOW : JUMP_DENY);
                            saveLocked(owner);
                            publishLocked();
                        }
                    }
                }
                if (open) {
                    open(ask);
                } else {
                    mRefused.put(ask.uid, new Refused(ask.target, SystemClock.elapsedRealtime()));
                    onJumpRefused(ask.source, ask.target);
                }
                return;
            }
        } finally {
            Binder.restoreCallingIdentity(identity);
        }
    }

    private void onJumpRefused(AppKey key, String target) {
        final int owner = mUserManager.getProfileParentId(key.userId);
        synchronized (mLock) {
            final App app = getStateLocked(owner).get(key);
            if (app == null || !canReportLocked(app)) {
                return;
            }
            addLogLocked(owner, app, ACTION_JUMP, target);
        }
        final ApplicationInfo info = mPackageManager.getApplicationInfo(target, MATCH_ANY,
                Process.SYSTEM_UID, key.userId);
        showTip(owner, "没有打开" + (info == null ? target
                : info.loadLabel(mContext.getPackageManager())));
    }

    //=================================================================
    // 供应用自己的进程调用，内容不可信，只影响它自己

    @Override
    @Nullable
    public String open(boolean cold) {
        final int uid = Binder.getCallingUid();
        final Snapshot snapshot = sApps.get(uid);
        if (snapshot == null) {
            return null;
        }
        mOpened.put(uid, SystemClock.elapsedRealtime());
        if (!cold) {
            return snapshot.config;
        }
        final long identity = Binder.clearCallingIdentity();
        try {
            checkCrash(snapshot.key);
        } finally {
            Binder.restoreCallingIdentity(identity);
        }
        final Snapshot latest = sApps.get(uid);
        return latest == null ? null : latest.config;
    }

    /** 上次处理后很快就闪退，连续两次就停用，免得应用一直打不开。 */
    private void checkCrash(AppKey key) {
        final int owner = mUserManager.getProfileParentId(key.userId);
        final long clickTime;
        synchronized (mLock) {
            final App app = getStateLocked(owner).get(key);
            if (app == null || app.clickTime == 0) {
                return;
            }
            clickTime = app.clickTime;
        }
        boolean crashed = false;
        try {
            for (ApplicationExitInfo exit : ActivityManager.getService()
                    .getHistoricalProcessExitReasons(key.packageName, 0 /* pid */, 5 /* maxNum */,
                            key.userId).getList()) {
                final int reason = exit.getReason();
                final long delay = exit.getTimestamp() - clickTime;
                final long window = switch (reason) {
                    case ApplicationExitInfo.REASON_CRASH,
                            ApplicationExitInfo.REASON_CRASH_NATIVE -> CRASH_WINDOW_MS;
                    case ApplicationExitInfo.REASON_EXIT_SELF,
                            ApplicationExitInfo.REASON_SIGNALED -> EXIT_WINDOW_MS;
                    default -> 0;
                };
                crashed |= delay >= 0 && delay < window;
            }
        } catch (RemoteException e) {
            throw e.rethrowFromSystemServer();
        }
        synchronized (mLock) {
            final App app = getStateLocked(owner).get(key);
            if (app == null || app.clickTime != clickTime) {
                return;
            }
            if (!crashed && System.currentTimeMillis() - clickTime < CRASH_WINDOW_MS) {
                // 应用的另一个进程刚打开界面，还不能判断。
                return;
            }
            app.clickTime = 0;
            app.crashes = crashed ? app.crashes + 1 : 0;
            if (app.crashes < MAX_CRASHES) {
                return;
            }
            app.crashes = 0;
            app.paused = true;
            saveLocked(owner);
            publishLocked();
        }
        Slog.w(TAG, "paused " + key.packageName + " after crashes");
        mHandler.post(() -> notifyPaused(owner, key));
    }

    private void notifyPaused(int owner, AppKey key) {
        final ApplicationInfo info = mPackageManager.getApplicationInfo(key.packageName, MATCH_ANY,
                Process.SYSTEM_UID, key.userId);
        if (info == null) {
            return;
        }
        final Intent intent = new Intent(ACTION_APP_PAGE).setPackage(SETTINGS_PACKAGE)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                .putExtra(Intent.EXTRA_PACKAGE_NAME, key.packageName)
                .putExtra(Intent.EXTRA_USER_ID, key.userId);
        final Notification notification =
                new Notification.Builder(mContext, SystemNotificationChannels.ALERTS)
                        .setSmallIcon(R.drawable.stat_sys_warning)
                        .setContentTitle("已停止处理“" + info.loadLabel(mContext.getPackageManager())
                                + "”的广告")
                        .setContentText("它在处理后连续闪退。点按可以查看或重新启用")
                        .setContentIntent(PendingIntent.getActivityAsUser(mContext, 0, intent,
                                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT,
                                null /* options */, UserHandle.of(owner)))
                        .setAutoCancel(true)
                        .build();
        mContext.getSystemService(NotificationManager.class).notifyAsUser(
                TAG + key.packageName + key.userId, 0, notification, UserHandle.of(owner));
    }

    @Override
    public void report(int action, String key) {
        final Snapshot snapshot = sApps.get(Binder.getCallingUid());
        if (snapshot == null || key == null || key.length() > MAX_KEY_LENGTH
                || action < 0 || action > ACTION_MARK) {
            return;
        }
        final long identity = Binder.clearCallingIdentity();
        try {
            final int owner = mUserManager.getProfileParentId(snapshot.key.userId);
            synchronized (mLock) {
                final App app = getStateLocked(owner).get(snapshot.key);
                if (app == null) {
                    return;
                }
                if (action == 0) {
                    app.clickTime = System.currentTimeMillis();
                    return;
                }
                if (!canReportLocked(app)) {
                    return;
                }
                addLogLocked(owner, app, action, key);
            }
            showTip(owner, action == ACTION_SKIP ? "已跳过广告" : "已关闭广告");
        } finally {
            Binder.restoreCallingIdentity(identity);
        }
    }

    @GuardedBy("mLock")
    private static boolean canReportLocked(App app) {
        final long now = SystemClock.elapsedRealtime();
        if (app.reportWindow == 0 || now - app.reportWindow > 60_000) {
            app.reportWindow = now;
            app.reports = 0;
        }
        return ++app.reports <= MAX_REPORTS_PER_MINUTE;
    }

    @GuardedBy("mLock")
    private void addLogLocked(int owner, App app, int action, String key) {
        final Log log = new Log();
        log.time = System.currentTimeMillis();
        log.id = mLastLogId = Math.max(mLastLogId + 1, log.time);
        log.action = action;
        log.key = key;
        app.logs.add(0, log);
        while (app.logs.size() > MAX_LOGS) {
            app.logs.remove(app.logs.size() - 1);
        }
        final long today = getDay();
        app.counts.put(today, app.counts.getOrDefault(today, 0) + 1);
        app.counts.keySet().removeIf(day -> day <= today - COUNT_DAYS || day > today);
        // 记录不重要，攒一会儿再写文件。
        if (mPendingSaves.add(owner)) {
            mHandler.postDelayed(() -> {
                synchronized (mLock) {
                    if (mPendingSaves.contains(owner) && mStates.contains(owner)) {
                        saveLocked(owner);
                    }
                }
            }, SAVE_DELAY_MS);
        }
    }

    private static long getDay() {
        return System.currentTimeMillis() / (24 * 60 * 60 * 1000L);
    }

    private void showTip(int owner, String text) {
        if (Settings.Secure.getIntForUser(mContext.getContentResolver(), KEY_TIP, 1, owner) != 0) {
            UiThread.getHandler().post(
                    () -> Toast.makeText(mContext, text, Toast.LENGTH_SHORT).show());
        }
    }

    //=================================================================
    // 手动标记

    @Override
    @Nullable
    public AdGuardPage findButtons() {
        enforceCallerAndGetOwner();
        final long identity = Binder.clearCallingIdentity();
        try {
            final AppKey key;
            final int uid;
            final List<IWindow> windows = new ArrayList<>();
            final List<Boolean> large = new ArrayList<>();
            synchronized (mService.mGlobalLock) {
                final ActivityRecord top = mService.mRootWindowContainer.getTopResumedActivity();
                if (top == null) {
                    return null;
                }
                uid = top.getUid();
                key = new AppKey(top.packageName, UserHandle.getUserId(uid));
                // 从上到下，广告可能是单独的窗口。
                mService.mRootWindowContainer.forAllWindows(window -> {
                    if (window.getOwningUid() == uid && window.isVisible()
                            && window.mAttrs.type <= WindowManager.LayoutParams.LAST_SUB_WINDOW
                            && window.getDisplayId() == top.getDisplayId()) {
                        windows.add(window.mClient);
                        final Rect frame = window.getFrame();
                        final Rect screen = window.getDisplayFrame();
                        large.add((long) frame.width() * frame.height() * 2
                                >= (long) screen.width() * screen.height());
                    }
                }, true /* traverseTopToBottom */);
            }
            final AdGuardPage page = new AdGuardPage();
            page.packageName = key.packageName;
            page.userId = key.userId;
            page.buttons = new AdGuardPage.Button[0];
            page.allowed = isAllowed(key);
            synchronized (mLock) {
                mPage = null;
            }
            if (!page.allowed) {
                return page;
            }
            final long deadline = SystemClock.uptimeMillis() + FIND_TIMEOUT_MS;
            for (int i = 0; i < windows.size(); i++) {
                final IWindow window = windows.get(i);
                final String text = sendCommand(window, AdGuard.COMMAND_FIND, null, deadline);
                try {
                    final JSONArray buttons = parseButtons(text);
                    if (buttons.length() == 0) {
                        if (large.get(i)) {
                            // 例如网页做的整屏广告。下面的窗口被它盖住，不能标记。
                            break;
                        }
                        continue;
                    }
                    page.buttons = readButtons(buttons);
                    synchronized (mLock) {
                        mPage = new Page(key, uid, window, buttons);
                    }
                    break;
                } catch (JSONException e) {
                    Slog.w(TAG, "bad buttons from " + key.packageName);
                }
            }
            return page;
        } finally {
            Binder.restoreCallingIdentity(identity);
        }
    }

    /** 内容来自应用，可能是乱写的。标记只留下认识的内容，它们会保存下来并传回给应用。 */
    private static JSONArray parseButtons(String text) throws JSONException {
        int depth = 0;
        for (int i = 0; i < text.length(); i++) {
            final char c = text.charAt(i);
            if (c == '[' || c == '{') {
                depth++;
            } else if (c == ']' || c == '}') {
                depth--;
            }
            if (depth > MAX_JSON_DEPTH) {
                throw new JSONException("too deep");
            }
        }
        final JSONArray buttons = new JSONArray(text);
        if (buttons.length() > MAX_BUTTONS) {
            throw new JSONException("too many buttons");
        }
        for (int i = 0; i < buttons.length(); i++) {
            final JSONObject button = buttons.getJSONObject(i);
            final JSONObject mark = button.getJSONObject("mark");
            final JSONObject result =
                    new JSONObject().put("dialog", mark.getBoolean("dialog"));
            int length = 0;
            for (String key : MARK_TEXTS) {
                final String value = mark.getString(key);
                length += value.length();
                result.put(key, value);
            }
            for (String key : MARK_NUMBERS) {
                result.put(key, mark.getInt(key));
            }
            if (length > MAX_MARK_TEXT_LENGTH) {
                throw new JSONException("mark too long");
            }
            button.put("mark", result);
        }
        return buttons;
    }

    private static AdGuardPage.Button[] readButtons(JSONArray array) throws JSONException {
        final AdGuardPage.Button[] buttons = new AdGuardPage.Button[array.length()];
        for (int i = 0; i < buttons.length; i++) {
            final JSONObject json = array.getJSONObject(i);
            final AdGuardPage.Button button = new AdGuardPage.Button();
            button.bounds = new Rect(json.getInt("l"), json.getInt("t"), json.getInt("r"),
                    json.getInt("b"));
            button.guess = json.optBoolean("guess");
            button.large = json.optBoolean("large");
            buttons[i] = button;
        }
        return buttons;
    }

    @Override
    public boolean clickButton(int index) {
        enforceCallerAndGetOwner();
        final Page page = getPage(index);
        final long identity = Binder.clearCallingIdentity();
        try {
            return "1".equals(sendCommand(page.window, AdGuard.COMMAND_CLICK, String.valueOf(index),
                    SystemClock.uptimeMillis() + FIND_TIMEOUT_MS));
        } finally {
            Binder.restoreCallingIdentity(identity);
        }
    }

    @Override
    public void saveButton(int index) {
        enforceCallerAndGetOwner();
        final Page page = getPage(index);
        final long identity = Binder.clearCallingIdentity();
        try {
            Preconditions.checkArgument(isAllowed(page.key), "cannot add " + page.key);
            final int owner = mUserManager.getProfileParentId(page.key.userId);
            final String config;
            synchronized (mLock) {
                final ArrayMap<AppKey, App> state = getStateLocked(owner);
                App app = state.get(page.key);
                if (app == null) {
                    // 只启用这个标记。
                    app = new App();
                    state.put(page.key, app);
                }
                try {
                    final JSONObject mark = new JSONObject(
                            page.buttons.getJSONObject(index).getJSONObject("mark").toString());
                    mark.put("id", UUID.randomUUID().toString());
                    mark.put("time", System.currentTimeMillis());
                    app.marks.add(0, mark);
                } catch (JSONException e) {
                    throw new IllegalArgumentException("bad button", e);
                }
                while (app.marks.size() > MAX_MARKS) {
                    app.marks.remove(app.marks.size() - 1);
                }
                saveLocked(owner);
                publishLocked(page.uid);
                final Snapshot snapshot = sApps.get(page.uid);
                config = snapshot == null ? null : snapshot.config;
            }
            if (config != null) {
                try {
                    page.window.executeCommand(AdGuard.COMMAND_UPDATE, config, null);
                } catch (RemoteException e) {
                    // 应用已经退出，下次打开时会收到新的设置。
                }
            }
        } finally {
            Binder.restoreCallingIdentity(identity);
        }
    }

    private Page getPage(int index) {
        synchronized (mLock) {
            Preconditions.checkState(mPage != null, "no page");
            Preconditions.checkArgument(index >= 0 && index < mPage.buttons.length(), "no button");
            return mPage;
        }
    }

    /** 向应用的窗口发命令，等它写完结果。应用可能没有响应，或写入过多内容。 */
    @NonNull
    private static String sendCommand(IWindow window, String command, @Nullable String parameters,
            long deadline) {
        try {
            final ParcelFileDescriptor[] pipe = ParcelFileDescriptor.createPipe();
            try (ParcelFileDescriptor in = pipe[0]) {
                try (ParcelFileDescriptor out = pipe[1]) {
                    window.executeCommand(command, parameters, out);
                }
                final StructPollfd poll = new StructPollfd();
                poll.fd = in.getFileDescriptor();
                poll.events = (short) OsConstants.POLLIN;
                final byte[] result = new byte[MAX_PAGE_BYTES];
                int size = 0;
                while (true) {
                    final long left = deadline - SystemClock.uptimeMillis();
                    if (left <= 0 || size == result.length
                            || Os.poll(new StructPollfd[] {poll}, (int) left) == 0) {
                        return "";
                    }
                    final int count = Os.read(in.getFileDescriptor(), result, size,
                            result.length - size);
                    if (count <= 0) {
                        return new String(result, 0, size, StandardCharsets.UTF_8);
                    }
                    size += count;
                }
            }
        } catch (IOException | ErrnoException | RemoteException e) {
            Slog.w(TAG, "cannot send " + command, e);
            return "";
        }
    }

    //=================================================================
    // 供设置 App 调用

    @Override
    public List<AdGuardApp> getApps() {
        final int owner = enforceCallerAndGetOwner();
        final long identity = Binder.clearCallingIdentity();
        try {
            final List<AdGuardApp> apps = new ArrayList<>();
            // 不列出已锁定隐藏的私密空间。
            for (int userId : mUserManager.getProfileIdsExcludingHidden(owner, true)) {
                final Set<String> excluded = getExcludedPackages(userId);
                for (ApplicationInfo info : mContext.getPackageManager()
                        .getInstalledApplicationsAsUser(
                                PackageManager.ApplicationInfoFlags.of(MATCH_ANY), userId)) {
                    final AdGuardApp app = describe(owner, new AppKey(info.packageName, userId));
                    // 后来成为输入法或桌面的也要列出，否则没法移除。
                    if (app.listed || isAllowed(info, excluded)) {
                        apps.add(app);
                    }
                }
            }
            return apps;
        } finally {
            Binder.restoreCallingIdentity(identity);
        }
    }

    @Override
    @Nullable
    public AdGuardApp getApp(String packageName, int userId) {
        final int owner = enforceCallerAndGetOwner();
        final long identity = Binder.clearCallingIdentity();
        try {
            enforceProfile(owner, userId);
            final AppKey key = new AppKey(packageName, userId);
            return getUid(key) < 0 ? null : describe(owner, key);
        } finally {
            Binder.restoreCallingIdentity(identity);
        }
    }

    @Override
    public void setApp(AdGuardApp app) {
        final int owner = enforceCallerAndGetOwner();
        Preconditions.checkArgumentInRange(app.shake, SHAKE_OFF, SHAKE_ALWAYS, "shake");
        Preconditions.checkArgumentInRange(app.jump, JUMP_ALLOW, JUMP_DENY, "jump");
        final long identity = Binder.clearCallingIdentity();
        try {
            enforceProfile(owner, app.userId);
            final AppKey key = new AppKey(app.packageName, app.userId);
            // 已经在名单里的可以修改，即使后来成了输入法或桌面。
            final boolean allowed = !app.listed || isAllowed(key);
            synchronized (mLock) {
                final ArrayMap<AppKey, App> state = getStateLocked(owner);
                App current = state.get(key);
                if (!app.listed) {
                    state.remove(key);
                } else {
                    Preconditions.checkArgument(allowed || current != null, "cannot add " + key);
                    if (current == null) {
                        current = new App();
                        state.put(key, current);
                    }
                    current.paused = false;
                    current.crashes = 0;
                    current.skip = app.skip;
                    current.close = app.close;
                    current.shake = app.shake;
                    current.jump = app.jump;
                }
                saveLocked(owner);
                publishLocked();
            }
        } finally {
            Binder.restoreCallingIdentity(identity);
        }
    }

    @Override
    public void removeMark(String packageName, int userId, String id) {
        edit(packageName, userId,
                app -> app.marks.removeIf(mark -> mark.optString("id").equals(id)));
    }

    @Override
    public void setJump(String packageName, int userId, String target, int decision) {
        Preconditions.checkArgumentInRange(decision, JUMP_ALLOW, JUMP_DENY, "decision");
        edit(packageName, userId, app -> {
            if (decision == JUMP_ASK) {
                app.jumps.remove(target);
            } else {
                app.jumps.put(target, decision);
            }
        });
    }

    @Override
    public void undo(String packageName, int userId, long logId) {
        edit(packageName, userId, app -> {
            for (Log log : app.logs) {
                if (log.id != logId) {
                    continue;
                }
                if (log.action == ACTION_JUMP) {
                    app.jumps.put(log.key, JUMP_ALLOW);
                } else if (log.action == ACTION_MARK) {
                    app.marks.removeIf(mark -> mark.optString("id").equals(log.key));
                } else {
                    app.ignored.add(log.key);
                    while (app.ignored.size() > MAX_IGNORED) {
                        app.ignored.removeAt(0);
                    }
                }
                for (Log other : app.logs) {
                    other.undone |= other.action == log.action && other.key.equals(log.key);
                }
                return;
            }
        });
    }

    private interface Edit {
        void apply(App app);
    }

    private void edit(String packageName, int userId, Edit edit) {
        final int owner = enforceCallerAndGetOwner();
        final long identity = Binder.clearCallingIdentity();
        try {
            enforceProfile(owner, userId);
            synchronized (mLock) {
                final App app = getStateLocked(owner).get(new AppKey(packageName, userId));
                if (app != null) {
                    edit.apply(app);
                    saveLocked(owner);
                    publishLocked();
                }
            }
        } finally {
            Binder.restoreCallingIdentity(identity);
        }
    }

    private AdGuardApp describe(int owner, AppKey key) {
        final AdGuardApp result = new AdGuardApp();
        result.packageName = key.packageName;
        result.userId = key.userId;
        result.marks = new AdGuardApp.Mark[0];
        result.jumps = new AdGuardApp.Jump[0];
        result.logs = new AdGuardApp.Log[0];
        synchronized (mLock) {
            final App app = getStateLocked(owner).get(key);
            if (app == null) {
                return result;
            }
            result.listed = true;
            result.paused = app.paused;
            result.skip = app.skip;
            result.close = app.close;
            result.shake = app.shake;
            result.jump = app.jump;
            final long today = getDay();
            app.counts.forEach((day, count) -> {
                if (day > today - COUNT_DAYS && day <= today) {
                    result.count += count;
                }
            });
            result.marks = app.marks.stream().map(json -> {
                final AdGuardApp.Mark mark = new AdGuardApp.Mark();
                mark.id = json.optString("id");
                final String page = json.optString("page");
                mark.page = page.substring(page.lastIndexOf('.') + 1);
                mark.time = json.optLong("time");
                return mark;
            }).toArray(AdGuardApp.Mark[]::new);
            result.jumps = app.jumps.entrySet().stream().map(entry -> {
                final AdGuardApp.Jump jump = new AdGuardApp.Jump();
                jump.target = entry.getKey();
                jump.decision = entry.getValue();
                return jump;
            }).toArray(AdGuardApp.Jump[]::new);
            result.logs = app.logs.stream().map(item -> {
                final AdGuardApp.Log log = new AdGuardApp.Log();
                log.id = item.id;
                log.action = item.action;
                log.time = item.time;
                log.target = item.action == ACTION_JUMP ? item.key : null;
                log.undone = item.undone;
                return log;
            }).toArray(AdGuardApp.Log[]::new);
        }
        return result;
    }

    /** 只允许系统和用平台密钥签名的应用调用，返回调用者所属的主用户。 */
    private int enforceCallerAndGetOwner() {
        final int uid = Binder.getCallingUid();
        final long identity = Binder.clearCallingIdentity();
        try {
            if (uid != Process.SYSTEM_UID && mContext.getPackageManager().checkSignatures(uid,
                    Process.SYSTEM_UID) != PackageManager.SIGNATURE_MATCH) {
                throw new SecurityException("uid " + uid + " cannot manage ad guard");
            }
            return mUserManager.getProfileParentId(UserHandle.getUserId(uid));
        } finally {
            Binder.restoreCallingIdentity(identity);
        }
    }

    private void enforceProfile(int owner, int userId) {
        Preconditions.checkArgument(mUserManager.getProfileParentId(userId) == owner,
                "user " + userId + " is not a profile of " + owner);
    }

    //=================================================================
    // 应用

    private int getUid(AppKey key) {
        return mPackageManager.getPackageUid(key.packageName, MATCH_ANY, key.userId);
    }

    /** 桌面和已启用的输入法。 */
    private Set<String> getExcludedPackages(int userId) {
        final Set<String> packages = new ArraySet<>(NEVER_LISTED);
        packages.addAll(mContext.getSystemService(RoleManager.class).getRoleHoldersAsUser(
                RoleManager.ROLE_HOME, UserHandle.of(userId)));
        for (InputMethodInfo method : InputMethodManagerInternal.get()
                .getEnabledInputMethodListAsUser(userId)) {
            packages.add(method.getPackageName());
        }
        return packages;
    }

    private boolean isAllowed(AppKey key) {
        final ApplicationInfo info = mPackageManager.getApplicationInfo(key.packageName, MATCH_ANY,
                Process.SYSTEM_UID, key.userId);
        return info != null && isAllowed(info, getExcludedPackages(key.userId));
    }

    private static boolean isAllowed(ApplicationInfo info, Set<String> excluded) {
        return UserHandle.isApp(info.uid) && !info.isSystemApp()
                && !excluded.contains(info.packageName);
    }

    //=================================================================
    // 状态

    private AdGuardController(ActivityTaskManagerService service) {
        mService = service;
        mContext = service.mContext;
    }

    private void init() {
        synchronized (mLock) {
            for (int userId : mUserManager.getUserIds()) {
                if (mUserManager.getProfileParentId(userId) == userId) {
                    getStateLocked(userId);
                }
            }
            // 第三方应用此时还没有启动，在这里同步生效。
            publishLocked();
        }

        final ContentObserver observer = new ContentObserver(mHandler) {
            @Override
            public void onChange(boolean selfChange) {
                synchronized (mLock) {
                    publishLocked();
                }
            }
        };
        final ContentResolver resolver = mContext.getContentResolver();
        resolver.registerContentObserver(Settings.Secure.getUriFor(KEY_FEATURES_ENABLED), false,
                observer, UserHandle.USER_ALL);
        resolver.registerContentObserver(Settings.Secure.getUriFor(KEY_AD_GUARD), false,
                observer, UserHandle.USER_ALL);

        final BroadcastReceiver receiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                onPackageOrUserChanged(intent);
            }
        };
        final IntentFilter packageFilter = new IntentFilter(Intent.ACTION_PACKAGE_FULLY_REMOVED);
        packageFilter.addAction(Intent.ACTION_PACKAGE_ADDED);
        packageFilter.addDataScheme("package");
        mContext.registerReceiverForAllUsers(receiver, packageFilter, null, mHandler);
        mContext.registerReceiverForAllUsers(receiver,
                new IntentFilter(Intent.ACTION_USER_REMOVED), null, mHandler);
    }

    private boolean isEnabled(int userId) {
        final ContentResolver resolver = mContext.getContentResolver();
        return Settings.Secure.getIntForUser(resolver, KEY_FEATURES_ENABLED, 1, userId) != 0
                && Settings.Secure.getIntForUser(resolver, KEY_AD_GUARD, 0, userId) == 1;
    }

    @GuardedBy("mLock")
    private void publishLocked() {
        publishLocked(Process.INVALID_UID);
    }

    /**
     * 重新计算快照。设置在应用启动时传入，刚生效的应用如果已经在运行，要让它重新启动。
     *
     * @param liveUid 正在显示、会直接收到新设置的应用，不用重新启动
     */
    @GuardedBy("mLock")
    private void publishLocked(int liveUid) {
        final SparseArray<Snapshot> apps = new SparseArray<>();
        for (int i = 0; i < mStates.size(); i++) {
            if (!isEnabled(mStates.keyAt(i))) {
                continue;
            }
            mStates.valueAt(i).forEach((key, app) -> {
                final int uid = app.paused ? -1 : getUid(key);
                if (uid >= 0) {
                    apps.put(uid, new Snapshot(key, toConfig(app), app.jump, Map.copyOf(app.jumps)));
                }
            });
        }
        final SparseArray<Snapshot> old = sApps;
        sApps = apps;
        // 开机时应用还没有启动。
        for (int i = 0; i < apps.size() && sInstance != null; i++) {
            final int uid = apps.keyAt(i);
            if (uid != liveUid && !old.contains(uid)) {
                mHandler.post(() -> restartApp(uid));
            }
        }
    }

    private static void restartApp(int uid) {
        try {
            ActivityManager.getService().killUid(UserHandle.getAppId(uid),
                    UserHandle.getUserId(uid), "ad guard enabled");
        } catch (RemoteException e) {
            throw e.rethrowFromSystemServer();
        }
    }

    /** 传给应用进程的设置，{@link AdGuard} 读取。 */
    private static String toConfig(App app) {
        try {
            return new JSONObject().put("skip", app.skip).put("close", app.close)
                    .put("shake", app.shake).put("marks", new JSONArray(app.marks))
                    .put("ignored", new JSONArray(app.ignored)).toString();
        } catch (JSONException e) {
            throw new IllegalStateException(e);
        }
    }

    private void onPackageOrUserChanged(Intent intent) {
        final int userId = intent.getIntExtra(Intent.EXTRA_USER_HANDLE, UserHandle.USER_NULL);
        final Uri data = intent.getData();
        final String packageName = data == null ? null : data.getSchemeSpecificPart();
        synchronized (mLock) {
            if (!Intent.ACTION_PACKAGE_ADDED.equals(intent.getAction())) {
                if (packageName == null) {
                    mStates.remove(userId);
                }
                for (int i = 0; i < mStates.size(); i++) {
                    if (mStates.valueAt(i).keySet().removeIf(key -> key.userId == userId
                            && (packageName == null || key.packageName.equals(packageName)))) {
                        saveLocked(mStates.keyAt(i));
                    }
                }
            }
            publishLocked();
        }
    }

    //=================================================================
    // 保存

    @GuardedBy("mLock")
    @NonNull
    private ArrayMap<AppKey, App> getStateLocked(int owner) {
        ArrayMap<AppKey, App> state = mStates.get(owner);
        if (state == null) {
            state = load(owner);
            mStates.put(owner, state);
        }
        return state;
    }

    private static AtomicFile getFile(int owner) {
        return new AtomicFile(new File(Environment.getUserSystemDirectory(owner), FILE_NAME));
    }

    private static ArrayMap<AppKey, App> load(int owner) {
        final ArrayMap<AppKey, App> state = new ArrayMap<>();
        try {
            final JSONArray apps = new JSONArray(
                    new String(getFile(owner).readFully(), StandardCharsets.UTF_8));
            for (int i = 0; i < apps.length(); i++) {
                final JSONObject json = apps.getJSONObject(i);
                state.put(new AppKey(json.getString("package"), json.getInt("user")), toApp(json));
            }
        } catch (FileNotFoundException e) {
            // 还没有保存过。
        } catch (IOException | JSONException | RuntimeException e) {
            Slog.e(TAG, "cannot read ad guard of user " + owner, e);
        }
        return state;
    }

    private static App toApp(JSONObject json) throws JSONException {
        final App app = new App();
        app.paused = json.getBoolean("paused");
        app.skip = json.getBoolean("skip");
        app.close = json.getBoolean("close");
        app.shake = json.getInt("shake");
        app.jump = json.getInt("jump");
        final JSONArray marks = json.getJSONArray("marks");
        for (int i = 0; i < marks.length(); i++) {
            app.marks.add(marks.getJSONObject(i));
        }
        final JSONObject jumps = json.getJSONObject("jumps");
        for (String target : jumps.keySet()) {
            app.jumps.put(target, jumps.getInt(target));
        }
        final JSONArray logs = json.getJSONArray("logs");
        for (int i = 0; i < logs.length(); i++) {
            final JSONObject item = logs.getJSONObject(i);
            final Log log = new Log();
            log.id = item.getLong("id");
            log.action = item.getInt("action");
            log.time = item.getLong("time");
            log.key = item.getString("key");
            log.undone = item.getBoolean("undone");
            app.logs.add(log);
        }
        final JSONArray ignored = json.getJSONArray("ignored");
        for (int i = 0; i < ignored.length(); i++) {
            app.ignored.add(ignored.getString(i));
        }
        final JSONObject counts = json.getJSONObject("counts");
        for (String day : counts.keySet()) {
            app.counts.put(Long.valueOf(day), counts.getInt(day));
        }
        return app;
    }

    private static JSONObject toJson(AppKey key, App app) throws JSONException {
        final JSONArray logs = new JSONArray();
        for (Log log : app.logs) {
            logs.put(new JSONObject().put("id", log.id).put("action", log.action)
                    .put("time", log.time).put("key", log.key).put("undone", log.undone));
        }
        final JSONObject jumps = new JSONObject();
        for (Map.Entry<String, Integer> jump : app.jumps.entrySet()) {
            jumps.put(jump.getKey(), jump.getValue());
        }
        final JSONObject counts = new JSONObject();
        for (Map.Entry<Long, Integer> count : app.counts.entrySet()) {
            counts.put(String.valueOf(count.getKey()), count.getValue());
        }
        return new JSONObject().put("package", key.packageName).put("user", key.userId)
                .put("paused", app.paused).put("skip", app.skip).put("close", app.close)
                .put("shake", app.shake).put("jump", app.jump)
                .put("marks", new JSONArray(app.marks)).put("jumps", jumps).put("logs", logs)
                .put("ignored", new JSONArray(app.ignored)).put("counts", counts);
    }

    /** 内容当场生成，稍后按顺序写入，不让其他线程等文件。 */
    @GuardedBy("mLock")
    private void saveLocked(int owner) {
        mPendingSaves.remove(owner);
        final JSONArray apps = new JSONArray();
        try {
            for (Map.Entry<AppKey, App> entry : getStateLocked(owner).entrySet()) {
                apps.put(toJson(entry.getKey(), entry.getValue()));
            }
        } catch (JSONException e) {
            throw new IllegalStateException(e);
        }
        final byte[] content = apps.toString().getBytes(StandardCharsets.UTF_8);
        mHandler.post(() -> write(owner, content));
    }

    private static void write(int owner, byte[] content) {
        final AtomicFile file = getFile(owner);
        FileOutputStream stream = null;
        try {
            stream = file.startWrite();
            stream.write(content);
            file.finishWrite(stream);
        } catch (IOException e) {
            Slog.e(TAG, "cannot save ad guard of user " + owner, e);
            file.failWrite(stream);
        }
    }
}
