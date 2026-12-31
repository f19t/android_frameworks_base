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

package com.android.server.location;

import android.annotation.NonNull;
import android.annotation.Nullable;
import android.app.ActivityManager;
import android.app.ActivityManagerInternal;
import android.app.AlarmManager;
import android.app.AppOpsManager;
import android.app.UidObserver;
import android.content.BroadcastReceiver;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.content.pm.PackageManagerInternal;
import android.database.ContentObserver;
import android.location.IVirtualLocationManager;
import android.location.Location;
import android.location.LocationManager;
import android.location.LocationResult;
import android.location.VirtualLocation;
import android.location.VirtualLocationRule;
import android.location.VirtualPlace;
import android.location.util.identity.CallerIdentity;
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
import android.util.ArraySet;
import android.util.AtomicFile;
import android.util.Slog;
import android.util.SparseArray;

import com.android.internal.annotations.GuardedBy;
import com.android.internal.os.BackgroundThread;
import com.android.internal.util.Preconditions;
import com.android.server.LocalServices;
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
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * 虚拟定位：让指定应用收到选好的地点，其他应用不受影响。
 *
 * <p>系统定位服务把位置交给应用之前，用 {@link #replace} 换掉坐标，之后再按权限模糊成大致位置。卫星原始
 * 数据含有真实坐标，不发给这些应用。
 *
 * <p>应用还能从基站、Wi-Fi、蓝牙等信息推算位置。系统交出这些信息前都要检查定位权限，所以名单内的应用，
 * 除了定位服务自己的检查，其余一律按“忽略”处理，见 {@link #shouldIgnoreLocationOp}。
 *
 * <p>谷歌服务直接把位置交给应用，不经过这里，应用从它那里仍会得到真实位置。
 *
 * <p>给定位服务和 AppOps 用的静态方法只读取一份不可变的快照，不加锁，可以在持有任何锁时调用。
 */
public final class VirtualLocationController extends IVirtualLocationManager.Stub {
    private static final String TAG = "VirtualLocation";

    private static final String KEY_FEATURES_ENABLED = "ext_features_enabled";
    private static final String KEY_VIRTUAL_LOCATION = "ext_virtual_location";

    private static final String GMS_PACKAGE = "com.google.android.gms";

    /** 规则到期后通知设置 App，由它显示提醒。接收端是 VirtualLocationExpiryReceiver。 */
    private static final String SETTINGS_PACKAGE = "org.f19t.settings";
    private static final String EXPIRY_RECEIVER =
            SETTINGS_PACKAGE + ".virtual.VirtualLocationExpiryReceiver";
    private static final String ACTION_EXPIRED =
            "org.f19t.settings.action.VIRTUAL_LOCATION_EXPIRED";

    private static final String FILE_NAME = "ext_virtual_location.json";
    private static final long HOUR_MS = 60 * 60 * 1000;
    private static final int MAX_PLACES = 200;
    private static final int MAX_TEXT_LENGTH = 100;
    /** 还没有真实位置可参考时使用的精度，米。 */
    private static final float DEFAULT_ACCURACY_M = 20;

    /** 查找应用时，不论应用是否停用、手机是否解锁都要找到。 */
    private static final long MATCH_ANY = PackageManager.MATCH_DISABLED_COMPONENTS
            | PackageManager.MATCH_DIRECT_BOOT_AWARE | PackageManager.MATCH_DIRECT_BOOT_UNAWARE;

    /** 正在生效的地点，内容不可变。 */
    private record Target(double latitude, double longitude, long expiresAt) {}

    /** 刚到期、要提醒用户的规则。 */
    private record Expired(int owner, VirtualLocationRule rule, String placeName) {}

    /** 一个主用户的数据。工作资料、克隆空间里的应用归主用户管理。 */
    private static final class UserState {
        final List<VirtualPlace> places = new ArrayList<>();
        final List<VirtualLocationRule> rules = new ArrayList<>();
        /** “仅限这一次”的规则中，应用已经打开过的。之后应用退出，规则才结束。 */
        final Set<VirtualLocationRule> opened = new ArraySet<>();
    }

    @Nullable
    private static volatile VirtualLocationController sInstance;
    /** uid 到地点，每次改动都整份替换。 */
    private static volatile SparseArray<Target> sTargets = new SparseArray<>(0);
    /** 名单或地点改动后，在改动的线程上立即调用，此时不持有 mLock。 */
    private static final List<Runnable> sListeners = new CopyOnWriteArrayList<>();
    /** 当前线程正在进行定位服务自己的权限检查。 */
    private static final ThreadLocal<Boolean> sLocationServiceCheck = new ThreadLocal<>();

    private final Context mContext;
    private final Handler mHandler = BackgroundThread.getHandler();
    private final PackageManagerInternal mPackageManager =
            LocalServices.getService(PackageManagerInternal.class);
    private final UserManagerInternal mUserManager =
            LocalServices.getService(UserManagerInternal.class);
    private final ActivityManagerInternal mActivityManager =
            LocalServices.getService(ActivityManagerInternal.class);
    private final AlarmManager mAlarmManager;
    private final AlarmManager.OnAlarmListener mExpirationListener = this::update;

    private final Object mLock = new Object();
    @GuardedBy("mLock")
    private final SparseArray<UserState> mStates = new SparseArray<>();

    //=================================================================
    // 供定位服务和 AppOps 调用

    /** 系统服务就绪后调用一次。 */
    static void start(Context context) {
        final VirtualLocationController controller = new VirtualLocationController(context);
        controller.init();
        sInstance = controller;
        // 告诉设置 App 系统里有这个功能，否则它的入口是灰的。
        SystemProperties.set("sys." + KEY_VIRTUAL_LOCATION, "1");
    }

    @Nullable
    static VirtualLocationController getInstance() {
        return sInstance;
    }

    /** 这个应用是否正在使用虚拟位置。 */
    public static boolean isVirtual(int uid) {
        return findTarget(uid) != null;
    }

    /** 名单内的应用换成所选地点，其他应用原样返回。 */
    @Nullable
    public static LocationResult replace(CallerIdentity identity, @Nullable LocationResult result) {
        final Target target = result == null ? null : findTarget(identity.getUid());
        return target == null ? result : result.map(location -> move(location, target));
    }

    /**
     * 与 {@link #replace} 相同，用于“上次的位置”。名单内的应用在没有真实位置时，也返回所选地点。
     *
     * @param provider 定位来源的名称
     */
    @Nullable
    public static Location replaceLast(CallerIdentity identity, String provider,
            @Nullable Location location) {
        final Target target = findTarget(identity.getUid());
        if (target == null) {
            return location;
        }
        if (location == null) {
            // 被动来源的结果总是来自别的来源，没有就是没有。
            if (LocationManager.PASSIVE_PROVIDER.equals(provider)) {
                return null;
            }
            location = new Location(provider);
            location.setTime(System.currentTimeMillis());
            location.setElapsedRealtimeNanos(SystemClock.elapsedRealtimeNanos());
            location.setAccuracy(DEFAULT_ACCURACY_M);
        }
        return move(location, target);
    }

    /** 与 {@link #replace} 相同，用于单个 Location（例如地理围栏判断）。 */
    @Nullable
    public static Location replaceLocation(CallerIdentity identity, @Nullable Location location) {
        final Target target = location == null ? null : findTarget(identity.getUid());
        return target == null ? location : move(location, target);
    }

    /** 没有真实信号时，按指定 provider 生成一条带当前时间戳的虚拟位置。 */
    @Nullable
    public static Location createLocation(int uid, String provider) {
        if (LocationManager.PASSIVE_PROVIDER.equals(provider)) {
            return null;
        }
        final Target target = findTarget(uid);
        if (target == null) {
            return null;
        }
        final Location location = new Location(provider);
        location.setTime(System.currentTimeMillis());
        location.setElapsedRealtimeNanos(SystemClock.elapsedRealtimeNanos());
        location.setAccuracy(DEFAULT_ACCURACY_M);
        return move(location, target);
    }

    /**
     * 应用进程启动时，将当前虚拟目标坐标注入 coreSettings，供 {@link VirtualLocation}
     * 在 {@link Location#CREATOR} 中替换经由谷歌服务交付的位置。跳过系统和 GMS 进程。
     */
    public static Bundle addAppSettings(int uid, Bundle coreSettings) {
        if (!UserHandle.isApp(uid)) {
            return coreSettings;
        }
        final Target target = findTarget(uid);
        if (target == null) {
            return coreSettings;
        }
        final Bundle settings = new Bundle(coreSettings);
        settings.putBoolean(VirtualLocation.KEY_ACTIVE, true);
        settings.putDouble(VirtualLocation.KEY_LAT, target.latitude);
        settings.putDouble(VirtualLocation.KEY_LON, target.longitude);
        return settings;
    }

    /**
     * 名单内的应用，除定位服务外的系统组件检查定位权限时，是否按“忽略”处理。
     *
     * <p>另一个普通应用（例如谷歌服务）代为检查时不拦，否则走谷歌服务定位的应用会完全拿不到位置。
     */
    public static boolean shouldIgnoreLocationOp(int code, int uid) {
        if (code != AppOpsManager.OP_FINE_LOCATION && code != AppOpsManager.OP_COARSE_LOCATION) {
            return false;
        }
        if (!isVirtual(uid) || sLocationServiceCheck.get() != null) {
            return false;
        }
        final int callingUid = Binder.getCallingUid();
        return callingUid == uid || !UserHandle.isApp(callingUid);
    }

    /** 标记当前线程开始、结束定位服务自己的权限检查，两次调用必须成对。 */
    public static void setLocationServiceCheck(boolean checking) {
        if (checking) {
            sLocationServiceCheck.set(true);
        } else {
            sLocationServiceCheck.remove();
        }
    }

    /** 名单或地点改动后通知，只有卫星数据需要，它要据此停止或恢复。 */
    public static void addListener(Runnable listener) {
        sListeners.add(listener);
    }

    public static void removeListener(Runnable listener) {
        sListeners.remove(listener);
    }

    static void dump(PrintWriter pw) {
        final VirtualLocationController controller = sInstance;
        if (controller == null) {
            return;
        }
        // 不输出坐标和地点名称。
        pw.println("Virtual Location:");
        synchronized (controller.mLock) {
            for (int i = 0; i < controller.mStates.size(); i++) {
                final UserState state = controller.mStates.valueAt(i);
                pw.println("  user " + controller.mStates.keyAt(i) + ": places="
                        + state.places.size());
                for (VirtualLocationRule rule : state.rules) {
                    pw.println("    " + rule.packageName + "/u" + rule.userId + " place="
                            + rule.placeId + " duration=" + rule.duration);
                }
            }
        }
        pw.println("  active uids=" + sTargets.size());
    }

    @Nullable
    private static Target findTarget(int uid) {
        final Target target = sTargets.get(uid);
        // 闹钟可能晚到，到期以这里的判断为准。
        return target == null || isExpired(target.expiresAt) ? null : target;
    }

    private static boolean isExpired(long expiresAt) {
        return expiresAt != 0 && System.currentTimeMillis() >= expiresAt;
    }

    /** 保留时间、精度和来源，换掉坐标，并去掉会透露真实位置或移动状态的内容。 */
    private static Location move(Location real, Target target) {
        final Location location = new Location(real);
        location.setLatitude(target.latitude);
        location.setLongitude(target.longitude);
        location.removeAltitude();
        location.removeVerticalAccuracy();
        location.removeMslAltitude();
        location.removeMslAltitudeAccuracy();
        location.removeBearing();
        location.removeBearingAccuracy();
        if (location.hasSpeed()) {
            location.setSpeed(0);
        }
        location.setExtras(null);
        return location;
    }

    //=================================================================
    // 供设置 App 调用

    @Override
    public List<VirtualPlace> getPlaces() {
        final int owner = enforceCallerAndGetOwner();
        synchronized (mLock) {
            return new ArrayList<>(getStateLocked(owner).places);
        }
    }

    @Override
    public long savePlace(VirtualPlace place) {
        final int owner = enforceCallerAndGetOwner();
        checkPlace(place);
        synchronized (mLock) {
            final List<VirtualPlace> places = getStateLocked(owner).places;
            if (place.id == 0) {
                Preconditions.checkArgument(places.size() < MAX_PLACES, "too many places");
                for (VirtualPlace existing : places) {
                    place.id = Math.max(place.id, existing.id);
                }
                place.id++;
                places.add(place);
            } else {
                final int index = indexOfPlace(places, place.id);
                Preconditions.checkArgument(index >= 0, "no such place");
                places.set(index, place);
            }
            saveLocked(owner);
        }
        update();
        return place.id;
    }

    @Override
    public void removePlace(long id) {
        final int owner = enforceCallerAndGetOwner();
        synchronized (mLock) {
            final UserState state = getStateLocked(owner);
            state.rules.removeIf(rule -> rule.placeId == id);
            state.places.removeIf(place -> place.id == id);
            saveLocked(owner);
        }
        update();
    }

    @Override
    public List<VirtualLocationRule> getRules() {
        final int owner = enforceCallerAndGetOwner();
        final List<VirtualLocationRule> rules;
        synchronized (mLock) {
            rules = new ArrayList<>(getStateLocked(owner).rules);
        }
        rules.removeIf(rule -> isExpired(rule.expiresAt));
        return rules;
    }

    @Override
    public void setRule(String packageName, int userId, long placeId, int duration) {
        final int owner = enforceCallerAndGetOwner();
        Preconditions.checkArgument(duration >= VirtualLocationRule.DURATION_ALWAYS
                && duration <= VirtualLocationRule.DURATION_ONCE, "bad duration");
        final int uid = getUid(owner, packageName, userId);
        // 系统组件和谷歌服务必须用真实位置，后者还要把位置交给别的应用。规则按 uid 生效，所以比较 uid，
        // 与它共用 uid 的应用也不能用。
        Preconditions.checkArgument(UserHandle.isApp(uid)
                        && uid != mPackageManager.getPackageUid(GMS_PACKAGE, MATCH_ANY, userId),
                "cannot use virtual location: " + packageName);

        final VirtualLocationRule rule = new VirtualLocationRule();
        rule.packageName = packageName;
        rule.userId = userId;
        rule.placeId = placeId;
        rule.duration = duration;
        rule.expiresAt = duration == VirtualLocationRule.DURATION_HOUR
                ? System.currentTimeMillis() + HOUR_MS : 0;
        // 分屏时，应用可能正开着。
        final boolean open = duration == VirtualLocationRule.DURATION_ONCE
                && mActivityManager.getUidProcessState(uid) <= ActivityManager.PROCESS_STATE_TOP;
        synchronized (mLock) {
            final UserState state = getStateLocked(owner);
            Preconditions.checkArgument(indexOfPlace(state.places, placeId) >= 0, "no such place");
            state.rules.removeIf(existing -> isFor(existing, packageName, userId));
            state.rules.add(rule);
            if (open) {
                state.opened.add(rule);
            }
            saveLocked(owner);
        }
        update();
    }

    @Override
    public void removeRule(String packageName, int userId) {
        final int owner = enforceCallerAndGetOwner();
        synchronized (mLock) {
            getStateLocked(owner).rules.removeIf(rule -> isFor(rule, packageName, userId));
            saveLocked(owner);
        }
        update();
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
                throw new SecurityException("uid " + uid + " cannot manage virtual location");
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

    /** 应用的 uid。应用不存在，或不属于这个主用户时抛出异常。 */
    private int getUid(int owner, String packageName, int userId) {
        final long identity = Binder.clearCallingIdentity();
        try {
            Preconditions.checkArgument(mUserManager.getProfileParentId(userId) == owner,
                    "user " + userId + " is not a profile of " + owner);
            final int uid = mPackageManager.getPackageUid(packageName, MATCH_ANY, userId);
            Preconditions.checkArgument(uid >= 0, "no such package: " + packageName);
            return uid;
        } finally {
            Binder.restoreCallingIdentity(identity);
        }
    }

    private static void checkPlace(VirtualPlace place) {
        Preconditions.checkArgument(place.name != null && !place.name.isBlank()
                && place.name.length() <= MAX_TEXT_LENGTH, "bad name");
        if (place.description == null) {
            place.description = "";
        }
        Preconditions.checkArgument(place.description.length() <= MAX_TEXT_LENGTH,
                "bad description");
        // NaN 和无穷大也在这里被拒绝。
        Preconditions.checkArgument(Math.abs(place.latitude) <= 90
                && Math.abs(place.longitude) <= 180, "bad coordinates");
        Preconditions.checkArgument(Double.isFinite(place.inputLatitude)
                && Double.isFinite(place.inputLongitude), "bad input coordinates");
    }

    private static int indexOfPlace(List<VirtualPlace> places, long id) {
        for (int i = 0; i < places.size(); i++) {
            if (places.get(i).id == id) {
                return i;
            }
        }
        return -1;
    }

    private static boolean isFor(VirtualLocationRule rule, String packageName, int userId) {
        return rule.userId == userId && rule.packageName.equals(packageName);
    }

    //=================================================================
    // 状态

    private VirtualLocationController(Context context) {
        mContext = context;
        mAlarmManager = context.getSystemService(AlarmManager.class);
    }

    private void init() {
        final ContentObserver observer = new ContentObserver(mHandler) {
            @Override
            public void onChange(boolean selfChange) {
                update();
            }
        };
        final ContentResolver resolver = mContext.getContentResolver();
        resolver.registerContentObserver(Settings.Secure.getUriFor(KEY_FEATURES_ENABLED), false,
                observer, UserHandle.USER_ALL);
        resolver.registerContentObserver(Settings.Secure.getUriFor(KEY_VIRTUAL_LOCATION), false,
                observer, UserHandle.USER_ALL);

        final BroadcastReceiver receiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                onPackageOrUserRemoved(intent);
            }
        };
        final IntentFilter packageFilter = new IntentFilter(Intent.ACTION_PACKAGE_REMOVED);
        packageFilter.addDataScheme("package");
        mContext.registerReceiverForAllUsers(receiver, packageFilter, null, mHandler);
        mContext.registerReceiverForAllUsers(receiver,
                new IntentFilter(Intent.ACTION_USER_REMOVED), null, mHandler);
        // 解锁前到期的规则留到这时清理和提醒，见 update()。
        mContext.registerReceiverForAllUsers(new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                update();
            }
        }, new IntentFilter(Intent.ACTION_USER_UNLOCKED), null, mHandler);

        try {
            ActivityManager.getService().registerUidObserver(new UidObserver() {
                @Override
                public void onUidStateChanged(int uid, int procState, long procStateSeq,
                        int capability) {
                    if (procState <= ActivityManager.PROCESS_STATE_TOP) {
                        mHandler.post(() -> onAppOpened(uid));
                    }
                }

                @Override
                public void onUidGone(int uid, boolean disabled) {
                    mHandler.post(() -> onAppExited(uid));
                }
            }, ActivityManager.UID_OBSERVER_PROCSTATE | ActivityManager.UID_OBSERVER_GONE,
                    ActivityManager.PROCESS_STATE_TOP, "android");
        } catch (RemoteException e) {
            throw e.rethrowFromSystemServer();
        }

        synchronized (mLock) {
            for (int userId : mUserManager.getUserIds()) {
                if (mUserManager.getProfileParentId(userId) == userId) {
                    getStateLocked(userId);
                }
            }
        }
        // 第三方应用此时还没有启动，在这里同步生效，避免它们先拿到真实位置。
        update();
    }

    /** 重新计算哪些应用正在使用虚拟位置，清掉已到期的并提醒用户，再安排下一次到期。 */
    private void update() {
        final long identity = Binder.clearCallingIdentity();
        try {
            final List<Expired> expired = new ArrayList<>();
            synchronized (mLock) {
                final SparseArray<Target> targets = new SparseArray<>();
                long nextExpiration = Long.MAX_VALUE;
                for (int i = 0; i < mStates.size(); i++) {
                    final int owner = mStates.keyAt(i);
                    final UserState state = mStates.valueAt(i);
                    final boolean enabled = isEnabled(owner);
                    // 重启后、解锁前设置 App 收不到广播，已到期的先留着，解锁后再清理和提醒。
                    final boolean unlocked = mUserManager.isUserUnlocked(owner);
                    if (unlocked
                            && removeExpiredLocked(owner, state, enabled ? expired : null)) {
                        saveLocked(owner);
                    }
                    for (VirtualLocationRule rule : state.rules) {
                        if (!unlocked && isExpired(rule.expiresAt)) {
                            continue;
                        }
                        if (rule.expiresAt != 0) {
                            nextExpiration = Math.min(nextExpiration, rule.expiresAt);
                        }
                        final int index = indexOfPlace(state.places, rule.placeId);
                        final int uid = mPackageManager.getPackageUid(rule.packageName, MATCH_ANY,
                                rule.userId);
                        if (enabled && index >= 0 && uid >= 0) {
                            final VirtualPlace place = state.places.get(index);
                            targets.put(uid, new Target(place.latitude, place.longitude,
                                    rule.expiresAt));
                        }
                    }
                }
                sTargets = targets;

                mAlarmManager.cancel(mExpirationListener);
                if (nextExpiration != Long.MAX_VALUE) {
                    // 不唤醒手机：休眠时晚到也没关系，findTarget() 会检查是否到期。
                    mAlarmManager.setExact(AlarmManager.RTC, nextExpiration, TAG,
                            mExpirationListener, mHandler);
                }
            }
            // 直接调用而不是交给后台线程，否则名单生效后卫星数据还会再发一会儿。
            sListeners.forEach(Runnable::run);
            if (!expired.isEmpty()) {
                mHandler.post(() -> expired.forEach(this::notifyExpired));
            }
        } finally {
            Binder.restoreCallingIdentity(identity);
        }
    }

    /**
     * 清掉已到期的规则，返回是否有改动。
     *
     * @param out 收集要提醒的规则；功能关闭时为 null，应用本来就在用真实位置，不用提醒
     */
    @GuardedBy("mLock")
    private boolean removeExpiredLocked(int owner, UserState state, @Nullable List<Expired> out) {
        return state.rules.removeIf(rule -> {
            if (!isExpired(rule.expiresAt)) {
                return false;
            }
            final int index = indexOfPlace(state.places, rule.placeId);
            if (out != null && index >= 0) {
                out.add(new Expired(owner, rule, state.places.get(index).name));
            }
            return true;
        });
    }

    /** 让设置 App 显示到期提醒。要求接收方持有特权权限，避免地点名称发给冒名的应用。 */
    private void notifyExpired(Expired expired) {
        final Intent intent = new Intent(ACTION_EXPIRED)
                .setClassName(SETTINGS_PACKAGE, EXPIRY_RECEIVER)
                .putExtra(Intent.EXTRA_PACKAGE_NAME, expired.rule.packageName)
                .putExtra(Intent.EXTRA_USER_ID, expired.rule.userId)
                .putExtra("place_id", expired.rule.placeId)
                .putExtra("place_name", expired.placeName);
        try {
            mContext.sendBroadcastAsUser(intent, UserHandle.of(expired.owner),
                    android.Manifest.permission.WRITE_SECURE_SETTINGS);
        } catch (RuntimeException e) {
            // 提醒发不出去不影响规则到期。
            Slog.e(TAG, "cannot notify expiration", e);
        }
    }

    private boolean isEnabled(int userId) {
        final ContentResolver resolver = mContext.getContentResolver();
        return Settings.Secure.getIntForUser(resolver, KEY_FEATURES_ENABLED, 1, userId) != 0
                && Settings.Secure.getIntForUser(resolver, KEY_VIRTUAL_LOCATION, 0, userId) == 1;
    }

    /** 用户打开了应用。 */
    private void onAppOpened(int uid) {
        synchronized (mLock) {
            for (int i = 0; i < mStates.size(); i++) {
                final UserState state = mStates.valueAt(i);
                for (VirtualLocationRule rule : state.rules) {
                    if (isOnceFor(rule, uid)) {
                        state.opened.add(rule);
                    }
                }
            }
        }
    }

    /**
     * 应用的所有进程都已退出，“仅限这一次”的规则到此为止。
     *
     * <p>还没有打开过的不算：应用可能一直在后台，用户设好规则、还没打开它，系统就先回收了进程。
     */
    private void onAppExited(int uid) {
        boolean changed = false;
        synchronized (mLock) {
            for (int i = 0; i < mStates.size(); i++) {
                final UserState state = mStates.valueAt(i);
                changed |= state.rules.removeIf(
                        rule -> isOnceFor(rule, uid) && state.opened.contains(rule));
                state.opened.retainAll(state.rules);
            }
        }
        if (changed) {
            update();
        }
    }

    private boolean isOnceFor(VirtualLocationRule rule, int uid) {
        return rule.duration == VirtualLocationRule.DURATION_ONCE
                && rule.userId == UserHandle.getUserId(uid)
                && mPackageManager.getPackageUid(rule.packageName, MATCH_ANY, rule.userId) == uid;
    }

    private void onPackageOrUserRemoved(Intent intent) {
        final int userId = intent.getIntExtra(Intent.EXTRA_USER_HANDLE, UserHandle.USER_NULL);
        final Uri data = intent.getData();
        final String packageName = data == null ? null : data.getSchemeSpecificPart();
        if (packageName != null && intent.getBooleanExtra(Intent.EXTRA_REPLACING, false)) {
            return;
        }
        synchronized (mLock) {
            if (packageName == null) {
                mStates.remove(userId);
            }
            for (int i = 0; i < mStates.size(); i++) {
                if (mStates.valueAt(i).rules.removeIf(rule -> rule.userId == userId
                        && (packageName == null || rule.packageName.equals(packageName)))) {
                    saveLocked(mStates.keyAt(i));
                }
            }
        }
        update();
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
            final JSONArray places = json.getJSONArray("places");
            for (int i = 0; i < places.length(); i++) {
                final JSONObject item = places.getJSONObject(i);
                final VirtualPlace place = new VirtualPlace();
                place.id = item.getLong("id");
                place.name = item.getString("name");
                place.description = item.getString("description");
                place.latitude = item.getDouble("latitude");
                place.longitude = item.getDouble("longitude");
                place.inputLatitude = item.getDouble("inputLatitude");
                place.inputLongitude = item.getDouble("inputLongitude");
                place.inputSource = item.getInt("inputSource");
                state.places.add(place);
            }
            final JSONArray rules = json.getJSONArray("rules");
            for (int i = 0; i < rules.length(); i++) {
                final JSONObject item = rules.getJSONObject(i);
                final VirtualLocationRule rule = new VirtualLocationRule();
                rule.packageName = item.getString("package");
                rule.userId = item.getInt("user");
                rule.placeId = item.getLong("place");
                rule.duration = item.getInt("duration");
                rule.expiresAt = item.getLong("expiresAt");
                state.rules.add(rule);
            }
        } catch (FileNotFoundException e) {
            // 还没有保存过。
        } catch (IOException | JSONException e) {
            Slog.e(TAG, "cannot read virtual location of user " + owner, e);
        }
        return state;
    }

    /** 在后台线程写入。“仅限这一次”的规则不保存，重启手机后应用必然已经退出。 */
    @GuardedBy("mLock")
    private void saveLocked(int owner) {
        final UserState state = getStateLocked(owner);
        final String text;
        try {
            final JSONArray places = new JSONArray();
            for (VirtualPlace place : state.places) {
                places.put(new JSONObject()
                        .put("id", place.id)
                        .put("name", place.name)
                        .put("description", place.description)
                        .put("latitude", place.latitude)
                        .put("longitude", place.longitude)
                        .put("inputLatitude", place.inputLatitude)
                        .put("inputLongitude", place.inputLongitude)
                        .put("inputSource", place.inputSource));
            }
            final JSONArray rules = new JSONArray();
            for (VirtualLocationRule rule : state.rules) {
                if (rule.duration != VirtualLocationRule.DURATION_ONCE) {
                    rules.put(new JSONObject()
                            .put("package", rule.packageName)
                            .put("user", rule.userId)
                            .put("place", rule.placeId)
                            .put("duration", rule.duration)
                            .put("expiresAt", rule.expiresAt));
                }
            }
            text = new JSONObject().put("places", places).put("rules", rules).toString();
        } catch (JSONException e) {
            // 只有 NaN 和无穷大会到这里，savePlace() 已经拒绝。
            throw new IllegalStateException(e);
        }
        mHandler.post(() -> {
            final AtomicFile file = getFile(owner);
            FileOutputStream stream = null;
            try {
                stream = file.startWrite();
                stream.write(text.getBytes(StandardCharsets.UTF_8));
                file.finishWrite(stream);
            } catch (IOException e) {
                Slog.e(TAG, "cannot save virtual location of user " + owner, e);
                file.failWrite(stream);
            }
        });
    }
}
