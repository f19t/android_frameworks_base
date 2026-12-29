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

package com.android.server.appop;

import android.annotation.NonNull;
import android.annotation.Nullable;
import android.app.ActivityManager;
import android.app.AppOpsManager;
import android.app.BlankPass;
import android.app.BlankPassApp;
import android.app.IBlankPassManager;
import android.app.role.RoleManager;
import android.content.BroadcastReceiver;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.PackageManager.NameNotFoundException;
import android.content.pm.PackageManagerInternal;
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
import android.provider.Settings;
import android.util.ArrayMap;
import android.util.ArraySet;
import android.util.AtomicFile;
import android.util.Slog;
import android.util.SparseArray;
import android.util.SparseIntArray;
import android.view.inputmethod.InputMethodInfo;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicIntegerArray;
import java.util.concurrent.atomic.AtomicLongArray;

import com.android.internal.annotations.GuardedBy;
import com.android.internal.os.BackgroundThread;
import com.android.internal.util.ArrayUtils;
import com.android.internal.util.Preconditions;
import com.android.server.LocalServices;
import com.android.server.inputmethod.InputMethodManagerInternal;
import com.android.server.pm.UserManagerInternal;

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
import java.util.List;
import java.util.Set;

/**
 * 空白通行证：名单内的应用照常拿到权限，读到的却是空的。
 *
 * <p>系统交出数据前都要检查 AppOps。{@code AppOpsPolicy} 用 {@link #shouldIgnoreNote} 和
 * {@link #shouldIgnoreCheck} 把名单内应用的检查结果换成“忽略”，数据提供方就会返回空结果。剪贴板、应用列表、
 * 手机号和插卡状态不完全经过 AppOps，由各自的模块用 {@link #isBlank} 判断。
 *
 * <p>应用拿的是真权限，全靠拦截才看不到真实数据，所以顺序不能错：打开时先保存规则、开始拦截，再授予权限；
 * 关闭时先收回权限，再停止拦截、删除规则。收回失败的项目继续拦截。
 *
 * <p>静态方法只读取一份不可变的快照，不加锁，可以在持有任何锁时调用。
 */
public final class BlankPassController extends IBlankPassManager.Stub {
    private static final String TAG = "BlankPass";

    private static final String KEY_FEATURES_ENABLED = "ext_features_enabled";
    private static final String KEY_BLANK_PASS = "ext_blank_pass";
    private static final String FILE_NAME = "ext_blank_pass.json";

    /**
     * 删除规则后，过一会儿才写入文件。权限状态由系统稍后写入，如果规则先没了、手机恰好在这时重启，权限会恢复
     * 成已授予，应用就能读到真实数据。
     */
    private static final long REMOVAL_SAVE_DELAY_MS = 30_000;
    private static final long RETRY_DELAY_MS = 60_000;

    private static final long MATCH_ANY = PackageManager.MATCH_DISABLED_COMPONENTS
            | PackageManager.MATCH_DIRECT_BOOT_AWARE | PackageManager.MATCH_DIRECT_BOOT_UNAWARE;

    private static final Set<String> GOOGLE_SERVICES =
            Set.of("com.google.android.gms", "com.google.android.gsf");

    /** 分享、登录和支付经常要用，隐藏后这些功能会失效，而且几乎人人都装，看到也说明不了什么。 */
    private static final Set<String> ALWAYS_VISIBLE_APPS = Set.of("com.tencent.mm",
            "com.tencent.mobileqq", "com.eg.android.AlipayGphone", "com.unionpay");

    /**
     * 需要权限的项目。
     *
     * @param ops 名单内的应用检查这些操作时返回“忽略”。同组的权限用户同意一个，其余会自动允许，所以要覆盖整组，
     *         否则应用能借此直接发短信、拨号
     * @param granted 打开时授予的权限，应用申请了其中任何一个，就算会用到这一项
     * @param related 关闭时一起收回的同组权限，打开时不主动授予
     */
    private record Item(int id, int[] ops, String[] granted, String[] related) {}

    private static final Item[] ITEMS = {
            new Item(BlankPassApp.ITEM_CONTACTS,
                    new int[] {
                            AppOpsManager.OP_READ_CONTACTS,
                            AppOpsManager.OP_WRITE_CONTACTS,
                            AppOpsManager.OP_GET_ACCOUNTS,
                    },
                    new String[] {
                            android.Manifest.permission.READ_CONTACTS,
                            android.Manifest.permission.WRITE_CONTACTS,
                            android.Manifest.permission.GET_ACCOUNTS,
                    },
                    new String[] {}),
            new Item(BlankPassApp.ITEM_CALL_LOG,
                    new int[] {
                            AppOpsManager.OP_READ_CALL_LOG,
                            AppOpsManager.OP_WRITE_CALL_LOG,
                            AppOpsManager.OP_PROCESS_OUTGOING_CALLS,
                    },
                    new String[] {
                            android.Manifest.permission.READ_CALL_LOG,
                            android.Manifest.permission.WRITE_CALL_LOG,
                            android.Manifest.permission.PROCESS_OUTGOING_CALLS,
                    },
                    new String[] {}),
            new Item(BlankPassApp.ITEM_SMS,
                    new int[] {
                            AppOpsManager.OP_READ_SMS,
                            AppOpsManager.OP_RECEIVE_SMS,
                            AppOpsManager.OP_RECEIVE_MMS,
                            AppOpsManager.OP_RECEIVE_WAP_PUSH,
                            AppOpsManager.OP_READ_CELL_BROADCASTS,
                            AppOpsManager.OP_READ_ICC_SMS,
                            AppOpsManager.OP_SEND_SMS,
                    },
                    new String[] {
                            android.Manifest.permission.READ_SMS,
                            android.Manifest.permission.RECEIVE_SMS,
                            android.Manifest.permission.RECEIVE_MMS,
                            android.Manifest.permission.RECEIVE_WAP_PUSH,
                            android.Manifest.permission.READ_CELL_BROADCASTS,
                    },
                    new String[] {android.Manifest.permission.SEND_SMS}),
            new Item(BlankPassApp.ITEM_CALENDAR,
                    new int[] {
                            AppOpsManager.OP_READ_CALENDAR,
                            AppOpsManager.OP_WRITE_CALENDAR,
                    },
                    new String[] {
                            android.Manifest.permission.READ_CALENDAR,
                            android.Manifest.permission.WRITE_CALENDAR,
                    },
                    new String[] {}),
            new Item(BlankPassApp.ITEM_PHONE,
                    new int[] {
                            AppOpsManager.OP_READ_PHONE_STATE,
                            AppOpsManager.OP_READ_PHONE_NUMBERS,
                            AppOpsManager.OP_CALL_PHONE,
                            AppOpsManager.OP_ANSWER_PHONE_CALLS,
                            AppOpsManager.OP_ADD_VOICEMAIL,
                            AppOpsManager.OP_USE_SIP,
                            AppOpsManager.OP_ACCEPT_HANDOVER,
                    },
                    new String[] {
                            android.Manifest.permission.READ_PHONE_STATE,
                            android.Manifest.permission.READ_PHONE_NUMBERS,
                    },
                    new String[] {
                            android.Manifest.permission.CALL_PHONE,
                            android.Manifest.permission.ANSWER_PHONE_CALLS,
                            android.Manifest.permission.ADD_VOICEMAIL,
                            android.Manifest.permission.USE_SIP,
                            android.Manifest.permission.ACCEPT_HANDOVER,
                    }),
            // 拦住完整的相册权限后，相册模块会按“仅允许已选照片”处理，所以不拦
            // OP_READ_MEDIA_VISUAL_USER_SELECTED。后两个操作分别是旧应用的存储规则和“所有文件访问”，
            // 不拦就能绕过相册的限制。
            new Item(BlankPassApp.ITEM_PHOTOS,
                    new int[] {
                            AppOpsManager.OP_READ_MEDIA_IMAGES,
                            AppOpsManager.OP_READ_MEDIA_VIDEO,
                            AppOpsManager.OP_READ_EXTERNAL_STORAGE,
                            AppOpsManager.OP_ACCESS_MEDIA_LOCATION,
                            AppOpsManager.OP_LEGACY_STORAGE,
                            AppOpsManager.OP_MANAGE_EXTERNAL_STORAGE,
                    },
                    new String[] {
                            android.Manifest.permission.READ_MEDIA_IMAGES,
                            android.Manifest.permission.READ_MEDIA_VIDEO,
                            android.Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED,
                            android.Manifest.permission.READ_EXTERNAL_STORAGE,
                            android.Manifest.permission.ACCESS_MEDIA_LOCATION,
                    },
                    new String[] {android.Manifest.permission.WRITE_EXTERNAL_STORAGE}),
            new Item(BlankPassApp.ITEM_MICROPHONE,
                    new int[] {AppOpsManager.OP_RECORD_AUDIO},
                    new String[] {android.Manifest.permission.RECORD_AUDIO},
                    new String[] {"android.permission.RECORD_BACKGROUND_AUDIO"}),
            new Item(BlankPassApp.ITEM_BODY,
                    new int[] {
                            AppOpsManager.OP_ACTIVITY_RECOGNITION,
                            AppOpsManager.OP_BODY_SENSORS,
                            AppOpsManager.OP_READ_HEART_RATE,
                    },
                    new String[] {
                            android.Manifest.permission.ACTIVITY_RECOGNITION,
                            android.Manifest.permission.BODY_SENSORS,
                            "android.permission.health.READ_HEART_RATE",
                    },
                    new String[] {
                            android.Manifest.permission.BODY_SENSORS_BACKGROUND,
                            "android.permission.health.READ_HEALTH_DATA_IN_BACKGROUND",
                    }),
            new Item(BlankPassApp.ITEM_CAMERA,
                    new int[] {
                            AppOpsManager.OP_CAMERA,
                            AppOpsManager.OP_CAMERA_SANDBOXED,
                    },
                    new String[] {android.Manifest.permission.CAMERA},
                    new String[] {}),
    };

    private static final int ALL_ITEMS;
    /** 操作到项目。 */
    private static final SparseIntArray sOpItems = new SparseIntArray();

    static {
        int all = BlankPassApp.ITEMS_WITHOUT_PERMISSION;
        for (Item item : ITEMS) {
            all |= item.id;
            for (int op : item.ops) {
                sOpItems.put(op, item.id);
            }
        }
        ALL_ITEMS = all;
    }

    /** 通知正在监听某个操作的模块，它的结果变了。 */
    interface OpChangeNotifier {
        void onOpChanged(int code, int uid);
    }

    private record AppKey(String packageName, int userId) {}

    /** 一个主用户的数据。工作资料、克隆空间里的应用归主用户管理。 */
    private static final class UserState {
        /**
         * 名单是否生效，也就是权限是否由我们授予、还没有收回。以它为准决定是否拦截，而不是开关的当前值：开关
         * 关闭后，要等权限全部收回才能停止拦截。
         */
        boolean active;
        final ArrayMap<AppKey, Integer> items = new ArrayMap<>();
        final ArrayMap<AppKey, int[]> counts = new ArrayMap<>();
    }

    /** 同一应用、同一项数据在 1 秒内连续检查只计 1 次。 */
    private static final long COUNT_DEBOUNCE_MS = 1_000;
    private static final long COUNTS_SAVE_DELAY_MS = 60_000;

    /** 当前线程正在处理的，是不是名单内的应用直接发来的 AppOps 请求。 */
    private static final ThreadLocal<Boolean> sAppRequest = new ThreadLocal<>();

    @Nullable
    private static volatile BlankPassController sInstance;
    /** uid 到正在给空白的项目，每次改动都整份替换。 */
    private static volatile SparseIntArray sBlank = new SparseIntArray(0);
    private static volatile Set<String> sCameraBlankPackages = Set.of();
    /** 无锁读取计数：uid -> 长度 ITEM_COUNT 的计数数组。 */
    private static final ConcurrentHashMap<Integer, AtomicIntegerArray> sUidCounts =
            new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<Integer, AtomicLongArray> sUidLastRecordMs =
            new ConcurrentHashMap<>();

    private final Context mContext;
    private final OpChangeNotifier mNotifier;
    private final Handler mHandler = BackgroundThread.getHandler();
    private final AtomicBoolean mCountsSaveScheduled = new AtomicBoolean(false);
    private final PackageManagerInternal mPackageManager =
            LocalServices.getService(PackageManagerInternal.class);
    private final UserManagerInternal mUserManager =
            LocalServices.getService(UserManagerInternal.class);

    /** 授权和收权也在锁内进行，避免两次改动交错。 */
    private final Object mLock = new Object();
    @GuardedBy("mLock")
    private final SparseArray<UserState> mStates = new SparseArray<>();

    //=================================================================
    // 供各模块判断

    /** 这个应用的某一项是否给空白。 */
    public static boolean isBlank(int uid, int item) {
        final SparseIntArray blank = sBlank;
        if (blank.size() == 0 || item == 0) {
            return false;
        }
        return (blank.get(normalizeUid(uid)) & item) != 0;
    }

    /** 与 {@link #isBlank} 相同，但命中时按 1 秒防抖记录一次拦截计数（用于数据读取拦截点）。 */
    public static boolean isBlankAndRecord(int uid, int item) {
        if (!isBlank(uid, item)) {
            return false;
        }
        recordBlocked(uid, item);
        return true;
    }

    /** 应用查询已安装的应用时，要不要对它隐藏这个应用。系统应用和有来往的应用由调用者排除。 */
    public static boolean isAppHidden(int callingUid, String packageName) {
        if (isBlank(callingUid, BlankPassApp.ITEM_APPS)
                && !ALWAYS_VISIBLE_APPS.contains(packageName)) {
            recordBlocked(callingUid, BlankPassApp.ITEM_APPS);
            return true;
        }
        return false;
    }

    /** 即将把数据交给应用时的检查，是否按“忽略”处理。 */
    public static boolean shouldIgnoreNote(int code, int uid) {
        final int item = sOpItems.get(code);
        if (isBlank(uid, item)) {
            recordBlocked(uid, item);
            return true;
        }
        return false;
    }

    /**
     * 只查询、不记录的检查，是否按“忽略”处理。应用直接查询自己时返回真实结果，让它看到权限正常。
     *
     * <p>系统服务替应用查询时，调用者看起来也可能是该应用，而且有的服务查询之后就直接执行，例如接听和挂断电话，
     * 所以不能只比较 uid，见 {@link #beginRequest}。
     */
    public static boolean shouldIgnoreCheck(int code, int uid) {
        final int item = sOpItems.get(code);
        if (!isBlank(uid, item)) {
            return false;
        }
        if (Binder.getCallingUid() == uid && sAppRequest.get() != null) {
            return false;
        }
        recordBlocked(uid, item);
        return true;
    }

    private static int normalizeUid(int uid) {
        return Process.isPrivateComputeCoreUid(uid)
                ? Process.getAppUidForPrivateComputeCoreUid(uid)
                : uid;
    }

    private static void recordBlocked(int rawUid, int item) {
        final int index = Integer.numberOfTrailingZeros(item);
        if (index < 0 || index >= BlankPassApp.ITEM_COUNT) {
            return;
        }
        final int uid = normalizeUid(rawUid);
        final long now = SystemClock.elapsedRealtime();
        final AtomicLongArray lastTimes = sUidLastRecordMs.computeIfAbsent(
                uid, k -> new AtomicLongArray(BlankPassApp.ITEM_COUNT));
        final long prev = lastTimes.get(index);
        if (prev != 0 && now - prev < COUNT_DEBOUNCE_MS) {
            return;
        }
        if (!lastTimes.compareAndSet(index, prev, now)) {
            return;
        }
        final AtomicIntegerArray counts = sUidCounts.computeIfAbsent(
                uid, k -> new AtomicIntegerArray(BlankPassApp.ITEM_COUNT));
        counts.incrementAndGet(index);
        final BlankPassController instance = sInstance;
        if (instance != null) {
            instance.scheduleCountsSave();
        }
    }

    private void scheduleCountsSave() {
        if (mCountsSaveScheduled.compareAndSet(false, true)) {
            mHandler.postDelayed(() -> {
                mCountsSaveScheduled.set(false);
                synchronized (mLock) {
                    for (int i = 0; i < mStates.size(); i++) {
                        final int owner = mStates.keyAt(i);
                        final UserState state = mStates.valueAt(i);
                        if (syncCountsFromLiveLocked(state)) {
                            save(owner, toJsonLocked(state));
                        }
                    }
                }
            }, COUNTS_SAVE_DELAY_MS);
        }
    }

    @GuardedBy("mLock")
    private boolean syncCountsFromLiveLocked(UserState state) {
        boolean changed = false;
        for (int i = 0; i < state.items.size(); i++) {
            final AppKey key = state.items.keyAt(i);
            final int uid = getUid(key);
            if (uid < 0) {
                continue;
            }
            final AtomicIntegerArray live = sUidCounts.get(uid);
            if (live == null) {
                continue;
            }
            int[] saved = state.counts.get(key);
            if (saved == null) {
                saved = new int[BlankPassApp.ITEM_COUNT];
                state.counts.put(key, saved);
            }
            for (int j = 0; j < BlankPassApp.ITEM_COUNT; j++) {
                final int v = live.get(j);
                if (v != saved[j]) {
                    saved[j] = v;
                    changed = true;
                }
            }
        }
        return changed;
    }

    /**
     * AppOps 服务收到跨进程请求时调用，处理完后调用 {@link #endRequest}。系统服务在同一个进程里直接调用，不经过
     * 这里，据此区分是谁在查询。
     */
    static void beginRequest() {
        if (sBlank.indexOfKey(Binder.getCallingUid()) >= 0) {
            sAppRequest.set(true);
        }
    }

    static void endRequest() {
        if (sAppRequest.get() != null) {
            sAppRequest.remove();
        }
    }

    /**
     * 应用启动时，把它自己的进程需要知道的内容附在系统设置里一起传过去。不在名单内的应用原样返回，其他应用
     * 看不到。
     */
    public static Bundle addAppSettings(int uid, Bundle coreSettings) {
        if (!isBlank(uid, BlankPassApp.ITEM_NO_SIM)) {
            return coreSettings;
        }
        final Bundle settings = new Bundle(coreSettings);
        settings.putBoolean(BlankPass.KEY_NO_SIM, true);
        return settings;
    }

    /** 系统服务就绪、第三方应用启动之前调用一次。 */
    static void start(Context context, OpChangeNotifier notifier) {
        final BlankPassController controller = new BlankPassController(context, notifier);
        controller.init();
        sInstance = controller;
        // 告诉设置 App 系统里有这个功能，否则它的入口是灰的。
        SystemProperties.set("sys." + KEY_BLANK_PASS, "1");
    }

    @Nullable
    static BlankPassController getInstance() {
        return sInstance;
    }

    static void dump(PrintWriter pw) {
        final BlankPassController controller = sInstance;
        if (controller == null) {
            return;
        }
        pw.println("Blank Pass:");
        synchronized (controller.mLock) {
            for (int i = 0; i < controller.mStates.size(); i++) {
                final UserState state = controller.mStates.valueAt(i);
                pw.println("  user " + controller.mStates.keyAt(i) + ": active=" + state.active);
                for (int j = 0; j < state.items.size(); j++) {
                    final AppKey key = state.items.keyAt(j);
                    pw.println("    " + key.packageName + "/u" + key.userId + " items=0x"
                            + Integer.toHexString(state.items.valueAt(j)));
                }
            }
        }
        pw.println("  uids=" + sBlank);
    }

    //=================================================================
    // 供设置 App 调用

    @Override
    public List<BlankPassApp> getApps() {
        final int owner = enforceCallerAndGetOwner();
        final long identity = Binder.clearCallingIdentity();
        try {
            final List<BlankPassApp> apps = new ArrayList<>();
            // 不列出已锁定隐藏的私密空间。
            for (int userId : mUserManager.getProfileIdsExcludingHidden(owner, true)) {
                final Set<String> excluded = getExcludedPackages(userId);
                for (PackageInfo info : mContext.getPackageManager().getInstalledPackagesAsUser(
                        PackageManager.PackageInfoFlags.of(
                                PackageManager.GET_PERMISSIONS | MATCH_ANY), userId)) {
                    final BlankPassApp app = describe(owner, info, userId);
                    // 后来成为默认应用的也要列出，否则没法关闭。
                    if (app.blank != 0 || isAllowed(info, userId, excluded)) {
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
    public BlankPassApp getApp(String packageName, int userId) {
        final int owner = enforceCallerAndGetOwner();
        final long identity = Binder.clearCallingIdentity();
        try {
            enforceProfile(owner, userId);
            final PackageInfo info = getPackageInfo(packageName, userId);
            return info == null ? null : describe(owner, info, userId);
        } finally {
            Binder.restoreCallingIdentity(identity);
        }
    }

    @Override
    public void setBlank(String packageName, int userId, int items, boolean blank) {
        final int owner = enforceCallerAndGetOwner();
        Preconditions.checkFlagsArgument(items, ALL_ITEMS);
        final long identity = Binder.clearCallingIdentity();
        try {
            enforceProfile(owner, userId);
            final PackageInfo info = getPackageInfo(packageName, userId);
            Preconditions.checkArgument(info != null, "no such package: " + packageName);
            if (blank) {
                Preconditions.checkArgument(
                        isAllowed(info, userId, getExcludedPackages(userId)),
                        "cannot use blank pass: " + packageName);
                addItems(owner, info, userId, items);
            } else {
                removeItems(owner, info.applicationInfo.uid, items);
            }
        } finally {
            Binder.restoreCallingIdentity(identity);
        }
    }

    private void addItems(int owner, PackageInfo info, int userId, int items) {
        // 应用能从 SIM 卡列表里看到卡，所以两项要一起打开。
        if ((items & BlankPassApp.ITEM_NO_SIM) != 0) {
            items |= BlankPassApp.ITEM_PHONE;
        }
        items &= getAvailable(info);
        if (items == 0) {
            return;
        }
        synchronized (mLock) {
            final UserState state = getStateLocked(owner);
            final AppKey key = new AppKey(info.packageName, userId);
            final Integer old = state.items.get(key);
            state.items.put(key, (old == null ? 0 : old) | items);
            // 规则写入文件之后才能授予权限。
            if (!save(owner, toJsonLocked(state))) {
                if (old == null) {
                    state.items.remove(key);
                } else {
                    state.items.put(key, old);
                }
                throw new IllegalStateException("cannot save");
            }
            publishLocked();
            if (state.active) {
                grant(info, items);
            }
        }
    }

    private void removeItems(int owner, int uid, int items) {
        if ((items & BlankPassApp.ITEM_PHONE) != 0) {
            items |= BlankPassApp.ITEM_NO_SIM;
        }
        final int failed;
        synchronized (mLock) {
            final UserState state = getStateLocked(owner);
            final int current = getItemsLocked(state, uid);
            failed = state.active ? revoke(uid, items & current) : 0;
            // 权限和拦截都按 uid 生效，共用 uid 的应用要一起改。
            final int removed = items & ~failed;
            for (int i = state.items.size() - 1; i >= 0; i--) {
                if (getUid(state.items.keyAt(i)) == uid) {
                    final int left = state.items.valueAt(i) & ~removed;
                    if (left == 0) {
                        final AppKey removedKey = state.items.keyAt(i);
                        state.items.removeAt(i);
                        state.counts.remove(removedKey);
                        sUidCounts.remove(normalizeUid(uid));
                        sUidLastRecordMs.remove(normalizeUid(uid));
                    } else {
                        state.items.setValueAt(i, left);
                    }
                }
            }
            saveLaterLocked(owner);
            publishLocked();
        }
        Preconditions.checkState(failed == 0, "cannot revoke 0x" + Integer.toHexString(failed));
    }

    @Override
    public void clearReadCounts(String packageName, int userId) {
        final int owner = enforceCallerAndGetOwner();
        final long identity = Binder.clearCallingIdentity();
        try {
            enforceProfile(owner, userId);
            final AppKey key = new AppKey(packageName, userId);
            final int uid = getUid(key);
            if (uid >= 0) {
                sUidCounts.remove(normalizeUid(uid));
                sUidLastRecordMs.remove(normalizeUid(uid));
            }
            synchronized (mLock) {
                final UserState state = getStateLocked(owner);
                if (state.counts.remove(key) != null) {
                    saveLaterLocked(owner);
                }
            }
        } finally {
            Binder.restoreCallingIdentity(identity);
        }
    }

    /** 供 SensorPrivacyService 无锁查询：指定用户的包是否启用了相机黑画面。 */
    public static boolean isCameraBlankPackage(@Nullable String packageName, int userId) {
        if (packageName == null || packageName.isEmpty()) {
            return false;
        }
        final Set<String> set = sCameraBlankPackages;
        if (set.isEmpty()) {
            return false;
        }
        return set.contains(userId + ":" + packageName);
    }

    /** 只允许系统、平台签名应用和持有授权权限的 PermissionController 调用，返回调用者所属的主用户。 */
    private int enforceCallerAndGetOwner() {
        final int uid = Binder.getCallingUid();
        final boolean hasGrantPerm = mContext.checkCallingPermission(
                android.Manifest.permission.GRANT_RUNTIME_PERMISSIONS)
                == PackageManager.PERMISSION_GRANTED;
        final long identity = Binder.clearCallingIdentity();
        try {
            if (!isAuthorizedCaller(uid, hasGrantPerm)) {
                throw new SecurityException("uid " + uid + " cannot manage blank pass");
            }
            return mUserManager.getProfileParentId(UserHandle.getUserId(uid));
        } finally {
            Binder.restoreCallingIdentity(identity);
        }
    }

    private boolean isAuthorizedCaller(int uid, boolean hasGrantPerm) {
        if (uid == Process.SYSTEM_UID) {
            return true;
        }
        final PackageManager pm = mContext.getPackageManager();
        if (pm.checkSignatures(uid, Process.SYSTEM_UID) == PackageManager.SIGNATURE_MATCH) {
            return true;
        }
        if (!hasGrantPerm) {
            return false;
        }
        final String pcPkg = pm.getPermissionControllerPackageName();
        if (pcPkg == null) {
            return false;
        }
        final String[] pkgs = pm.getPackagesForUid(uid);
        if (pkgs == null) {
            return false;
        }
        for (String p : pkgs) {
            if (pcPkg.equals(p)) {
                return true;
            }
        }
        return false;
    }

    private void enforceProfile(int owner, int userId) {
        Preconditions.checkArgument(mUserManager.getProfileParentId(userId) == owner,
                "user " + userId + " is not a profile of " + owner);
    }

    //=================================================================
    // 应用

    @Nullable
    private PackageInfo getPackageInfo(String packageName, int userId) {
        try {
            return mContext.getPackageManager().getPackageInfoAsUser(packageName,
                    PackageManager.PackageInfoFlags.of(PackageManager.GET_PERMISSIONS | MATCH_ANY),
                    userId);
        } catch (NameNotFoundException e) {
            return null;
        }
    }

    /** 已归档或保留数据卸载的应用也有 uid：权限还在，重新安装后要立刻拦截。 */
    private int getUid(AppKey key) {
        return mPackageManager.getPackageUid(key.packageName,
                MATCH_ANY | PackageManager.MATCH_KNOWN_PACKAGES, key.userId);
    }

    /** 默认的电话和短信应用、已启用的输入法、谷歌服务。它们靠这些数据工作。 */
    private Set<String> getExcludedPackages(int userId) {
        final Set<String> packages = new ArraySet<>(GOOGLE_SERVICES);
        final RoleManager roleManager = mContext.getSystemService(RoleManager.class);
        final UserHandle user = UserHandle.of(userId);
        packages.addAll(roleManager.getRoleHoldersAsUser(RoleManager.ROLE_DIALER, user));
        packages.addAll(roleManager.getRoleHoldersAsUser(RoleManager.ROLE_SMS, user));
        for (InputMethodInfo method : InputMethodManagerInternal.get()
                .getEnabledInputMethodListAsUser(userId)) {
            packages.add(method.getPackageName());
        }
        return packages;
    }

    /** 规则按 uid 生效，所以共用 uid 的应用也都要检查。 */
    private boolean isAllowed(PackageInfo info, int userId, Set<String> excluded) {
        final int uid = info.applicationInfo.uid;
        if (!UserHandle.isApp(uid) || info.applicationInfo.isSystemApp()) {
            return false;
        }
        if (info.sharedUserId == null) {
            return !excluded.contains(info.packageName);
        }
        for (String packageName : getPackages(uid)) {
            final ApplicationInfo other = mPackageManager.getApplicationInfo(packageName, MATCH_ANY,
                    Process.SYSTEM_UID, userId);
            if (excluded.contains(packageName) || (other != null && other.isSystemApp())) {
                return false;
            }
        }
        return true;
    }

    private String[] getPackages(int uid) {
        final String[] packages = mContext.getPackageManager().getPackagesForUid(uid);
        return packages == null ? new String[0] : packages;
    }

    private static int getAvailable(PackageInfo info) {
        int available = BlankPassApp.ITEMS_WITHOUT_PERMISSION;
        for (Item item : ITEMS) {
            for (String permission : item.granted) {
                if (ArrayUtils.contains(info.requestedPermissions, permission)) {
                    available |= item.id;
                    break;
                }
            }
        }
        if (requestsAllFiles(info)) {
            available |= BlankPassApp.ITEM_PHOTOS;
        }
        return available;
    }

    private static boolean requestsAllFiles(PackageInfo info) {
        return ArrayUtils.contains(info.requestedPermissions,
                android.Manifest.permission.MANAGE_EXTERNAL_STORAGE);
    }

    private static boolean isGranted(@Nullable PackageInfo info, String permission) {
        final int index = info == null ? -1
                : ArrayUtils.indexOf(info.requestedPermissions, permission);
        return index >= 0 && (info.requestedPermissionsFlags[index]
                & PackageInfo.REQUESTED_PERMISSION_GRANTED) != 0;
    }

    private BlankPassApp describe(int owner, PackageInfo info, int userId) {
        final BlankPassApp app = new BlankPassApp();
        app.packageName = info.packageName;
        app.userId = userId;
        app.available = getAvailable(info);
        for (Item item : ITEMS) {
            for (String permission : item.granted) {
                // 只有“已选照片”权限，不算能看到相册。
                if (isGranted(info, permission) && !android.Manifest.permission
                        .READ_MEDIA_VISUAL_USER_SELECTED.equals(permission)) {
                    app.granted |= item.id;
                }
            }
        }
        // 有“所有文件访问”的应用不需要相册权限也能看到整个相册。
        if (requestsAllFiles(info) && mContext.getSystemService(AppOpsManager.class)
                .unsafeCheckOpNoThrow(AppOpsManager.OPSTR_MANAGE_EXTERNAL_STORAGE,
                        info.applicationInfo.uid, info.packageName)
                == AppOpsManager.MODE_ALLOWED) {
            app.granted |= BlankPassApp.ITEM_PHOTOS;
        }
        synchronized (mLock) {
            final UserState state = getStateLocked(owner);
            app.blank = getItemsLocked(state, info.applicationInfo.uid);
            final int[] counts = new int[BlankPassApp.ITEM_COUNT];
            final AtomicIntegerArray live = sUidCounts.get(normalizeUid(info.applicationInfo.uid));
            if (live != null) {
                for (int i = 0; i < BlankPassApp.ITEM_COUNT; i++) {
                    counts[i] = live.get(i);
                }
            } else {
                final int[] saved = state.counts.get(new AppKey(info.packageName, userId));
                if (saved != null) {
                    System.arraycopy(saved, 0, counts, 0,
                            Math.min(saved.length, BlankPassApp.ITEM_COUNT));
                }
            }
            app.readCounts = counts;
        }
        return app;
    }

    //=================================================================
    // 授权和收权

    /**
     * 授予几项数据的权限，没能授予时应用只是读不到，不会泄露，所以不报错。例如从网页下载安装的应用，可能不允许
     * 使用短信权限。
     */
    private void grant(PackageInfo info, int items) {
        final PackageManager packageManager = mContext.getPackageManager();
        final UserHandle user = UserHandle.getUserHandleForUid(info.applicationInfo.uid);
        for (Item item : ITEMS) {
            if ((items & item.id) == 0) {
                continue;
            }
            for (String permission : item.granted) {
                if (!ArrayUtils.contains(info.requestedPermissions, permission)
                        || isFixed(info.packageName, permission, user)) {
                    continue;
                }
                try {
                    // 去掉“仅限这一次”，否则应用退出后权限会被系统收回。
                    updateFlags(info.packageName, permission, user,
                            PackageManager.FLAG_PERMISSION_USER_SET);
                    packageManager.grantRuntimePermission(info.packageName, permission, user);
                } catch (RuntimeException e) {
                    Slog.w(TAG, "cannot grant " + permission + " to " + info.packageName, e);
                }
            }
        }
    }

    /**
     * 收回几项数据的权限，应用再用到时会重新申请。
     *
     * @return 没能收回的项目，必须继续拦截
     */
    private int revoke(int uid, int items) {
        final PackageManager packageManager = mContext.getPackageManager();
        final int userId = UserHandle.getUserId(uid);
        final UserHandle user = UserHandle.of(userId);
        int failed = 0;
        for (String packageName : getPackages(uid)) {
            final PackageInfo info = getPackageInfo(packageName, userId);
            if (info == null) {
                continue;
            }
            for (Item item : ITEMS) {
                if ((items & item.id) == 0) {
                    continue;
                }
                for (String permission : ArrayUtils.concat(String.class, item.granted,
                        item.related)) {
                    if (!ArrayUtils.contains(info.requestedPermissions, permission)
                            || isFixed(packageName, permission, user)) {
                        continue;
                    }
                    try {
                        packageManager.revokeRuntimePermission(packageName, permission, user);
                        updateFlags(packageName, permission, user, 0);
                    } catch (RuntimeException e) {
                        Slog.e(TAG, "cannot revoke " + permission + " from " + packageName, e);
                    }
                    if (isGranted(getPackageInfo(packageName, userId), permission)) {
                        failed |= item.id;
                    }
                }
            }
            if ((items & BlankPassApp.ITEM_PHOTOS) != 0 && requestsAllFiles(info)) {
                // “所有文件访问”不是普通权限，要在这里关掉，否则停止拦截后应用立刻能看到整个相册。
                mContext.getSystemService(AppOpsManager.class).setUidMode(
                        AppOpsManager.OP_MANAGE_EXTERNAL_STORAGE, uid, AppOpsManager.MODE_ERRORED);
            }
        }
        return failed;
    }

    /** 由系统或设备管理员固定的权限，我们改不了，也不应该改。 */
    private boolean isFixed(String packageName, String permission, UserHandle user) {
        return (mContext.getPackageManager().getPermissionFlags(permission, packageName, user)
                & (PackageManager.FLAG_PERMISSION_SYSTEM_FIXED
                        | PackageManager.FLAG_PERMISSION_POLICY_FIXED)) != 0;
    }

    private void updateFlags(String packageName, String permission, UserHandle user, int flags) {
        mContext.getPackageManager().updatePermissionFlags(permission, packageName,
                PackageManager.FLAG_PERMISSION_USER_SET | PackageManager.FLAG_PERMISSION_USER_FIXED
                        | PackageManager.FLAG_PERMISSION_ONE_TIME, flags, user);
    }

    //=================================================================
    // 状态

    private BlankPassController(Context context, OpChangeNotifier notifier) {
        mContext = context;
        mNotifier = notifier;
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

        // 调用者持有 ActivityManagerService 的锁，所以放在 mLock 之外，开始监听之后就可能有别的线程持有 mLock。
        final ContentObserver observer = new ContentObserver(mHandler) {
            @Override
            public void onChange(boolean selfChange) {
                applySwitches();
            }
        };
        final ContentResolver resolver = mContext.getContentResolver();
        resolver.registerContentObserver(Settings.Secure.getUriFor(KEY_FEATURES_ENABLED), false,
                observer, UserHandle.USER_ALL);
        resolver.registerContentObserver(Settings.Secure.getUriFor(KEY_BLANK_PASS), false,
                observer, UserHandle.USER_ALL);

        final BroadcastReceiver receiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                onPackageOrUserChanged(intent);
            }
        };
        // 保留数据的卸载不删除规则：权限也会保留，重新安装后仍然要拦截。
        final IntentFilter packageFilter = new IntentFilter(Intent.ACTION_PACKAGE_FULLY_REMOVED);
        packageFilter.addAction(Intent.ACTION_PACKAGE_ADDED);
        packageFilter.addDataScheme("package");
        mContext.registerReceiverForAllUsers(receiver, packageFilter, null, mHandler);
        mContext.registerReceiverForAllUsers(receiver,
                new IntentFilter(Intent.ACTION_USER_REMOVED), null, mHandler);

        // 授权和收权较慢。上次关闭时没做完的，在这里继续。
        mHandler.post(this::applySwitches);
    }

    /** 按开关的当前值，让名单生效或停用。 */
    private void applySwitches() {
        synchronized (mLock) {
            for (int i = 0; i < mStates.size(); i++) {
                final int owner = mStates.keyAt(i);
                final UserState state = mStates.valueAt(i);
                final boolean enabled = isEnabled(owner);
                if (enabled == state.active) {
                    continue;
                }
                if (enabled) {
                    state.active = true;
                    if (!save(owner, toJsonLocked(state))) {
                        state.active = false;
                        continue;
                    }
                    publishLocked();
                    for (int j = 0; j < state.items.size(); j++) {
                        final AppKey key = state.items.keyAt(j);
                        final PackageInfo info = getPackageInfo(key.packageName, key.userId);
                        if (info != null) {
                            grant(info, state.items.valueAt(j));
                        }
                    }
                } else {
                    int failed = 0;
                    for (int j = 0; j < state.items.size(); j++) {
                        final int uid = getUid(state.items.keyAt(j));
                        if (uid >= 0) {
                            failed |= revoke(uid, state.items.valueAt(j));
                        }
                    }
                    if (failed == 0) {
                        state.active = false;
                        saveLaterLocked(owner);
                        publishLocked();
                    } else {
                        // 继续拦截，过一会儿再试。
                        mHandler.postDelayed(this::applySwitches, RETRY_DELAY_MS);
                    }
                }
            }
        }
    }

    private boolean isEnabled(int userId) {
        final ContentResolver resolver = mContext.getContentResolver();
        return Settings.Secure.getIntForUser(resolver, KEY_FEATURES_ENABLED, 1, userId) != 0
                && Settings.Secure.getIntForUser(resolver, KEY_BLANK_PASS, 0, userId) == 1;
    }

    @GuardedBy("mLock")
    private int getItemsLocked(UserState state, int uid) {
        int items = 0;
        for (int i = 0; i < state.items.size(); i++) {
            if (getUid(state.items.keyAt(i)) == uid) {
                items |= state.items.valueAt(i);
            }
        }
        return items;
    }

    /** 重新计算快照，并通知有变化的模块和应用。 */
    @GuardedBy("mLock")
    private void publishLocked() {
        final SparseIntArray blank = new SparseIntArray();
        final Set<String> cameraBlank = new ArraySet<>();
        for (int i = 0; i < mStates.size(); i++) {
            final UserState state = mStates.valueAt(i);
            for (int j = 0; j < state.items.size(); j++) {
                final AppKey key = state.items.keyAt(j);
                final int itemFlags = state.items.valueAt(j);
                if (state.active && (itemFlags & BlankPassApp.ITEM_CAMERA) != 0) {
                    cameraBlank.add(key.userId + ":" + key.packageName);
                }
                final int uid = getUid(key);
                if (uid >= 0) {
                    final int normUid = normalizeUid(uid);
                    final int[] saved = state.counts.get(key);
                    if (saved != null) {
                        sUidCounts.computeIfAbsent(normUid, k -> {
                            final AtomicIntegerArray arr =
                                    new AtomicIntegerArray(BlankPassApp.ITEM_COUNT);
                            for (int c = 0; c < Math.min(saved.length, BlankPassApp.ITEM_COUNT);
                                    c++) {
                                arr.set(c, saved[c]);
                            }
                            return arr;
                        });
                    }
                    if (state.active) {
                        blank.put(uid, blank.get(uid) | state.items.valueAt(j));
                    }
                }
            }
        }
        final SparseIntArray old = sBlank;
        sBlank = blank;
        sCameraBlankPackages = cameraBlank.isEmpty() ? Set.of() : cameraBlank;
        if (sInstance == null) {
            // 正在开机，还没有应用需要通知。
            return;
        }

        final Set<Integer> uids = new ArraySet<>();
        for (int i = 0; i < old.size(); i++) {
            uids.add(old.keyAt(i));
        }
        for (int i = 0; i < blank.size(); i++) {
            uids.add(blank.keyAt(i));
        }
        for (int uid : uids) {
            onItemsChanged(uid, old.get(uid), blank.get(uid));
        }
    }

    private void onItemsChanged(int uid, int oldItems, int newItems) {
        final int changed = oldItems ^ newItems;
        // 相册会记住应用的权限，录音要据此切换静音，都等着这个通知。
        for (int i = 0; i < sOpItems.size(); i++) {
            if ((changed & sOpItems.valueAt(i)) != 0) {
                mNotifier.onOpChanged(sOpItems.keyAt(i), uid);
            }
        }
        if ((changed & BlankPassApp.ITEM_APPS) != 0) {
            // 应用的进程里可能还缓存着查询过的应用。
            PackageManager.invalidatePackageInfoCache();
        }
        // 是否当作没有插卡，只在启动时告诉应用。已经在监听通话状态的应用，系统不会再检查它。都要让它重新启动。
        if ((changed & BlankPassApp.ITEM_NO_SIM) != 0
                || (newItems & ~oldItems & BlankPassApp.ITEM_PHONE) != 0) {
            mHandler.post(() -> {
                try {
                    ActivityManager.getService().killUid(UserHandle.getAppId(uid),
                            UserHandle.getUserId(uid), "blank pass changed");
                } catch (RemoteException e) {
                    throw e.rethrowFromSystemServer();
                }
            });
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
                    final UserState state = mStates.valueAt(i);
                    final ArrayMap<AppKey, Integer> items = state.items;
                    if (items.keySet().removeIf(key -> {
                        final boolean match = key.userId == userId
                                && (packageName == null || key.packageName.equals(packageName));
                        if (match) {
                            state.counts.remove(key);
                        }
                        return match;
                    })) {
                        saveLaterLocked(mStates.keyAt(i));
                    }
                }
            } else if (!intent.getBooleanExtra(Intent.EXTRA_REPLACING, false)) {
                // 名单停用时，已归档的应用还收不回权限，等重新安装后再收。
                final AppKey key = new AppKey(packageName, userId);
                for (int i = 0; i < mStates.size(); i++) {
                    final UserState state = mStates.valueAt(i);
                    final Integer items = state.items.get(key);
                    if (items != null && !state.active) {
                        revoke(getUid(key), items);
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
    private UserState getStateLocked(int owner) {
        UserState state = mStates.get(owner);
        if (state == null) {
            state = load(owner);
            mStates.put(owner, state);
            if (sInstance != null && state.active != isEnabled(owner)) {
                // 开机后新建的用户，打开开关时还没有加载。
                mHandler.post(this::applySwitches);
            }
        }
        return state;
    }

    private static AtomicFile getFile(int owner) {
        return new AtomicFile(new File(Environment.getUserSystemDirectory(owner), FILE_NAME));
    }

    private static UserState load(int owner) {
        final UserState state = new UserState();
        try {
            final JSONObject json = new JSONObject(
                    new String(getFile(owner).readFully(), StandardCharsets.UTF_8));
            state.active = json.getBoolean("active");
            final JSONArray apps = json.getJSONArray("apps");
            for (int i = 0; i < apps.length(); i++) {
                final JSONObject app = apps.getJSONObject(i);
                final AppKey key = new AppKey(app.getString("package"), app.getInt("user"));
                state.items.put(key, app.getInt("items") & ALL_ITEMS);
                final JSONArray countsJson = app.optJSONArray("counts");
                if (countsJson != null) {
                    final int[] counts = new int[BlankPassApp.ITEM_COUNT];
                    for (int j = 0; j < Math.min(countsJson.length(), BlankPassApp.ITEM_COUNT);
                            j++) {
                        counts[j] = Math.max(0, countsJson.optInt(j, 0));
                    }
                    state.counts.put(key, counts);
                }
            }
        } catch (FileNotFoundException e) {
            // 还没有保存过。
        } catch (IOException | JSONException e) {
            Slog.e(TAG, "cannot read blank pass of user " + owner, e);
        }
        return state;
    }

    @GuardedBy("mLock")
    private static String toJsonLocked(UserState state) {
        try {
            final JSONArray apps = new JSONArray();
            for (int i = 0; i < state.items.size(); i++) {
                final AppKey key = state.items.keyAt(i);
                final JSONObject obj = new JSONObject()
                        .put("package", key.packageName)
                        .put("user", key.userId)
                        .put("items", state.items.valueAt(i));
                final int[] counts = state.counts.get(key);
                if (counts != null) {
                    final JSONArray arr = new JSONArray();
                    for (int c : counts) {
                        arr.put(c);
                    }
                    obj.put("counts", arr);
                }
                apps.put(obj);
            }
            return new JSONObject().put("active", state.active).put("apps", apps).toString();
        } catch (JSONException e) {
            throw new IllegalStateException(e);
        }
    }

    private static boolean save(int owner, String text) {
        final AtomicFile file = getFile(owner);
        FileOutputStream stream = null;
        try {
            stream = file.startWrite();
            stream.write(text.getBytes(StandardCharsets.UTF_8));
            file.finishWrite(stream);
            return true;
        } catch (IOException e) {
            Slog.e(TAG, "cannot save blank pass of user " + owner, e);
            file.failWrite(stream);
            return false;
        }
    }

    /** 见 {@link #REMOVAL_SAVE_DELAY_MS}。写入的是届时的最新内容，期间的其他改动不会丢。 */
    @GuardedBy("mLock")
    private void saveLaterLocked(int owner) {
        mHandler.postDelayed(() -> {
            synchronized (mLock) {
                final UserState state = mStates.get(owner);
                if (state != null) {
                    syncCountsFromLiveLocked(state);
                    save(owner, toJsonLocked(state));
                }
            }
        }, REMOVAL_SAVE_DELAY_MS);
    }
}
