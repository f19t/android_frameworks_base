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

package android.view;

import static android.app.AdGuardApp.ACTION_CLOSE;
import static android.app.AdGuardApp.ACTION_MARK;
import static android.app.AdGuardApp.ACTION_SKIP;
import static android.app.AdGuardApp.SHAKE_ALWAYS;
import static android.app.AdGuardApp.SHAKE_OFF;

import android.annotation.NonNull;
import android.annotation.Nullable;
import android.app.Activity;
import android.app.ActivityTaskManager;
import android.app.ActivityThread;
import android.app.IAdGuardManager;
import android.graphics.Rect;
import android.hardware.Sensor;
import android.hardware.SensorManager;
import android.os.Bundle;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.os.RemoteException;
import android.os.SystemClock;
import android.util.Log;
import android.util.SparseArray;
import android.view.inspector.WindowInspector;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.io.OutputStream;
import java.lang.ref.WeakReference;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.WeakHashMap;

/**
 * 广告拦截在应用进程里的部分：跳过开屏广告、关闭弹窗、点用户标记过的按钮、拦摇一摇。名单和设置由系统服务里的
 * AdGuardController 管理。
 *
 * <p>设置在进程启动时传入，不在名单内的应用始终没有设置，各处只多一次判断。这里的代码运行在应用自己的进程里，
 * 任何异常都不能影响应用。
 *
 * @hide
 */
public final class AdGuard {
    private static final String TAG = "AdGuard";

    /** 随系统设置传入的键，只有名单内的应用能收到。 */
    public static final String KEY_CONFIG = "ext_ad_guard";

    /** 系统向窗口发的命令：列出能点的按钮、点其中一个、更新设置。 */
    public static final String COMMAND_FIND = "AD_GUARD_FIND";
    public static final String COMMAND_CLICK = "AD_GUARD_CLICK";
    public static final String COMMAND_UPDATE = "AD_GUARD_UPDATE";

    /** 打开后这么久以内，找“跳过”，并拦摇一摇。 */
    private static final long OPEN_WINDOW_MS = 10_000;
    private static final long OPEN_SCAN_MS = 100;
    private static final long OPEN_RESCAN_MS = 300;
    private static final long SCAN_MS = 500;
    /** 点击后等这么久，再看按钮是不是消失了。 */
    private static final long CHECK_MS = 500;
    private static final int MAX_TRIES = 2;

    private record Config(boolean skip, boolean close, int shake,
            List<AdGuardScanner.Mark> marks, Set<String> ignored) {}

    /** 为 null 时不处理这个应用。 */
    @Nullable
    private static volatile Config sConfig;
    /** 最近一次打开或切回的时间，0 表示还没有打开过界面。 */
    private static volatile long sOpenedAt;
    /** 拦摇一摇时，每个传感器一直重复的数据。 */
    private static final SparseArray<float[]> sStill = new SparseArray<>();

    // 以下只在主线程使用
    /** 启动时在名单里，或后来被标记过。 */
    private static boolean sListed;
    private static boolean sOpenedOnce;
    private static int sStarted;
    private static boolean sRelaunching;
    private static boolean sSkipped;
    /** 正在前台的界面，切到别的界面或应用的过程中为空。 */
    private static WeakReference<Activity> sResumed = new WeakReference<>(null);
    /** 启动过的界面，再次启动说明是切回来的。 */
    private static final Set<Activity> sKnown = Collections.newSetFromMap(new WeakHashMap<>());
    /** 切回之前就有的“跳过”。 */
    private static final Set<View> sOldSkips = Collections.newSetFromMap(new WeakHashMap<>());
    /** 等待得到焦点的窗口。 */
    private static final Set<View> sWaiting = Collections.newSetFromMap(new WeakHashMap<>());
    /** 每个窗口最多排一次检查。 */
    private static final WeakHashMap<View, Runnable> sScans = new WeakHashMap<>();
    /** 点过但没有消失的按钮和点过的次数。 */
    private static final WeakHashMap<View, Integer> sTries = new WeakHashMap<>();
    @Nullable
    private static View sClicked;
    /** 手动标记时列出的按钮。 */
    private static List<WeakReference<View>> sButtons = new ArrayList<>();

    private AdGuard() {}

    //=================================================================
    // 启动和设置

    /** 进程启动时调用一次，要早于应用的任何代码。 */
    public static void init(@Nullable Bundle coreSettings) {
        final String config = coreSettings == null ? null : coreSettings.getString(KEY_CONFIG);
        if (config != null) {
            coreSettings.remove(KEY_CONFIG);
            sListed = true;
            setConfig(config);
        }
    }

    private static void setConfig(@Nullable String text) {
        Config config = null;
        if (text != null) {
            try {
                final JSONObject json = new JSONObject(text);
                final List<AdGuardScanner.Mark> marks = new ArrayList<>();
                final JSONArray array = json.getJSONArray("marks");
                for (int i = 0; i < array.length(); i++) {
                    marks.add(AdGuardScanner.Mark.fromJson(array.getJSONObject(i)));
                }
                final Set<String> ignored = new HashSet<>();
                final JSONArray keys = json.getJSONArray("ignored");
                for (int i = 0; i < keys.length(); i++) {
                    ignored.add(keys.getString(i));
                }
                config = new Config(json.getBoolean("skip"), json.getBoolean("close"),
                        json.getInt("shake"), marks, ignored);
            } catch (JSONException e) {
                Log.w(TAG, "bad config", e);
            }
        }
        sConfig = config;
    }

    //=================================================================
    // 界面的变化，由 Activity 直接调用：有的加固应用会换掉 Application，在它上面注册的回调收不到

    public static void onActivityStarted(Activity activity) {
        if (activity.isChild()) {
            return; // 旧式的内嵌界面，以外层为准
        }
        final boolean opened = sStarted++ == 0 && !sRelaunching;
        sRelaunching = false;
        if (!sListed) {
            return;
        }
        try {
            final boolean reopened = opened && sOpenedOnce;
            if (opened) {
                onOpened();
            }
            // 切走之前就有的“跳过”是页面自己的，例如答题和引导，不是广告。
            if (reopened) {
                for (View root : WindowInspector.getGlobalWindowViews()) {
                    new AdGuardScanner(root).collectSkips(sOldSkips);
                }
            } else if (sKnown.contains(activity)) {
                new AdGuardScanner(activity.getWindow().getDecorView()).collectSkips(sOldSkips);
            }
            sKnown.add(activity);
        } catch (Exception e) {
            Log.w(TAG, "cannot start", e);
        }
    }

    public static void onActivityResumed(Activity activity) {
        if (activity.isChild()) {
            return; // 旧式的内嵌界面，以外层为准
        }
        sResumed = new WeakReference<>(activity);
    }

    public static void onActivityPaused(Activity activity) {
        if (activity.isChild()) {
            return; // 旧式的内嵌界面，以外层为准
        }
        if (sResumed.get() == activity) {
            sResumed = new WeakReference<>(null);
        }
    }

    public static void onActivityStopped(Activity activity) {
        if (activity.isChild()) {
            return; // 旧式的内嵌界面，以外层为准
        }
        sStarted = Math.max(0, sStarted - 1);
        // 旋转屏幕等引起的重建不算重新打开。
        sRelaunching = sStarted == 0 && activity.isChangingConfigurations();
    }

    private static void onOpened() {
        try {
            synchronized (sStill) {
                sStill.clear();
            }
            sSkipped = false;
            sOpenedAt = SystemClock.uptimeMillis();
            final IAdGuardManager manager = getManager();
            if (manager != null) {
                setConfig(manager.open(!sOpenedOnce));
                sOpenedOnce = true;
            }
        } catch (Exception e) {
            Log.w(TAG, "cannot open", e);
        }
    }

    @Nullable
    private static IAdGuardManager getManager() throws RemoteException {
        return ActivityTaskManager.getService().getAdGuardManager();
    }

    private static boolean isJustOpened() {
        final long opened = sOpenedAt;
        return opened != 0 && SystemClock.uptimeMillis() - opened < OPEN_WINDOW_MS;
    }

    //=================================================================
    // 摇一摇

    /**
     * 传感器数据交给应用之前调用，可以在任何线程。
     *
     * @return 要交给应用的数据，不需要拦时就是 values
     */
    public static float[] filterSensor(int type, int handle, float[] values) {
        final Config config = sConfig;
        if (config == null || config.shake == SHAKE_OFF
                || (config.shake != SHAKE_ALWAYS && !isJustOpened())) {
            return values;
        }
        switch (type) {
            case Sensor.TYPE_ACCELEROMETER:
            case Sensor.TYPE_ACCELEROMETER_UNCALIBRATED:
            case Sensor.TYPE_GRAVITY:
            case Sensor.TYPE_LINEAR_ACCELERATION:
            case Sensor.TYPE_GYROSCOPE:
            case Sensor.TYPE_GYROSCOPE_UNCALIBRATED:
            case Sensor.TYPE_ROTATION_VECTOR:
            case Sensor.TYPE_GAME_ROTATION_VECTOR:
            case Sensor.TYPE_GEOMAGNETIC_ROTATION_VECTOR:
            case Sensor.TYPE_ORIENTATION:
                break;
            default:
                return values;
        }
        synchronized (sStill) {
            float[] still = sStill.get(handle);
            if (still == null || still.length != values.length) {
                still = makeStill(type, values);
                sStill.put(handle, still);
            }
            return still;
        }
    }

    /** 手机静止时的数据，方向取开始拦时的方向。第一份数据可能正好在晃动，不能原样重复。 */
    private static float[] makeStill(int type, float[] values) {
        final float[] still = values.clone();
        switch (type) {
            case Sensor.TYPE_LINEAR_ACCELERATION:
            case Sensor.TYPE_GYROSCOPE:
            case Sensor.TYPE_GYROSCOPE_UNCALIBRATED:
                for (int i = 0; i < Math.min(3, still.length); i++) {
                    still[i] = 0;
                }
                break;
            case Sensor.TYPE_ACCELEROMETER:
            case Sensor.TYPE_ACCELEROMETER_UNCALIBRATED:
            case Sensor.TYPE_GRAVITY:
                final double length = Math.sqrt(still[0] * still[0] + still[1] * still[1]
                        + still[2] * still[2]);
                if (length < 1) {
                    still[0] = 0;
                    still[1] = 0;
                    still[2] = SensorManager.GRAVITY_EARTH;
                } else {
                    for (int i = 0; i < 3; i++) {
                        still[i] *= (float) (SensorManager.GRAVITY_EARTH / length);
                    }
                }
                break;
            default:
                break;
        }
        return still;
    }

    //=================================================================
    // 自动点击

    /** 窗口布局有变化后调用。检查安排在布局之后，不在布局过程中点击。 */
    static void onLayout(View root) {
        final Config config = sConfig;
        if (config == null || root == null || Looper.myLooper() != Looper.getMainLooper()) {
            return;
        }
        if (needsScan(config)) {
            scheduleScan(root, isJustOpened() ? OPEN_SCAN_MS : SCAN_MS);
        }
    }

    private static boolean needsScan(Config config) {
        return config.close || !config.marks.isEmpty()
                || (config.skip && !sSkipped && isJustOpened());
    }

    private static void scheduleScan(View root, long delay) {
        if (sScans.containsKey(root)) {
            return;
        }
        final WeakReference<View> reference = new WeakReference<>(root);
        final Runnable scan = () -> {
            final View view = reference.get();
            if (view != null) {
                sScans.remove(view);
                scan(view);
            }
        };
        sScans.put(root, scan);
        if (!root.postDelayed(scan, delay)) {
            sScans.remove(root);
        }
    }

    private static void scan(View root) {
        final Config config = sConfig;
        if (config == null || !root.isAttachedToWindow() || root.getWidth() == 0) {
            return;
        }
        try {
            // 看不见以后再次出现的，重新计数。
            sTries.keySet().removeIf(view -> !AdGuardScanner.isVisible(view));
            if (sClicked == null) {
                findAndClick(config, root);
            }
        } catch (Exception e) {
            Log.w(TAG, "cannot scan", e);
        }
        // “跳过”可能稍后才显示，不一定引起布局变化。
        if (isJustOpened() && needsScan(config)) {
            scheduleScan(root, OPEN_RESCAN_MS);
        }
    }

    private static void findAndClick(Config config, View root) {
        final Activity activity = sResumed.get();
        if (activity == null) {
            return;
        }
        final AdGuardScanner scanner = new AdGuardScanner(root);
        final boolean dialog = isDialog(activity, root);
        if (dialog) {
            // 透明的广告界面下面还能看到上一个界面，它也会有布局变化，不能当成当前界面。
            final Activity owner = scanner.findActivity();
            if (owner != null && owner != activity) {
                return;
            }
        }
        if (!hasFocus(root)) {
            waitForFocus(root);
            return;
        }
        final String page = activity.getClass().getName();
        if (config.skip && !sSkipped && isJustOpened()
                && click(config, scanner, scanner.findSkip(page, sOldSkips), ACTION_SKIP, page + "|skip")) {
            return;
        }
        for (AdGuardScanner.Mark mark : config.marks) {
            if (click(config, scanner, scanner.findMark(mark, page, dialog), ACTION_MARK,
                    mark.id())) {
                return;
            }
        }
        if (config.close) {
            final View close = scanner.findClose(page, dialog);
            if (close != null) {
                final AdGuardScanner.Mark description = scanner.describe(close, page, dialog);
                final String name = description.name().isEmpty()
                        ? Integer.toHexString(description.path().hashCode()) : description.name();
                click(config, scanner, close, ACTION_CLOSE, page + "|" + name);
            }
        }
    }

    /** 上面还有对话框或系统弹窗时，不能点下面的。本来就不要焦点的窗口除外。 */
    private static boolean hasFocus(View root) {
        return root.hasWindowFocus()
                || (root.getLayoutParams() instanceof WindowManager.LayoutParams params
                        && (params.flags & WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE) != 0);
    }

    private static void waitForFocus(View root) {
        if (!sWaiting.add(root)) {
            return;
        }
        root.getViewTreeObserver().addOnWindowFocusChangeListener(
                new ViewTreeObserver.OnWindowFocusChangeListener() {
                    @Override
                    public void onWindowFocusChanged(boolean hasFocus) {
                        if (hasFocus) {
                            root.getViewTreeObserver().removeOnWindowFocusChangeListener(this);
                            sWaiting.remove(root);
                            onLayout(root);
                        }
                    }
                });
    }

    private static boolean isDialog(@Nullable Activity activity, View root) {
        return activity == null || activity.getWindow() == null
                || activity.getWindow().peekDecorView() != root;
    }

    /** @return 是否点了 */
    private static boolean click(Config config, AdGuardScanner scanner, @Nullable View view,
            int action, String key) {
        if (view == null || config.ignored.contains(key)
                || sTries.getOrDefault(view, 0) >= MAX_TRIES || scanner.isCovered(view)) {
            return false;
        }
        sTries.merge(view, 1, Integer::sum);
        // 先告诉系统，点击引起闪退时才知道与它有关。
        report(0, key);
        sClicked = view;
        final Activity activity = sResumed.get();
        try {
            performClick(view);
        } catch (Exception e) {
            Log.w(TAG, "cannot click", e);
        }
        postCheck(() -> {
            sClicked = null;
            final Activity current = sResumed.get();
            if (current == null) {
                // 应用不在前台，可能是点开了广告，不算成功，也不再点。
                return;
            }
            // 已经换了界面时，旧界面上的按钮可能还没有移除，再点会重复打开。
            if (current != activity || !AdGuardScanner.isVisible(view)) {
                sTries.remove(view);
                sSkipped |= action == ACTION_SKIP;
                report(action, key);
            } else {
                // 没反应，再试一次。
                scheduleScan(view.getRootView(), 0);
            }
        });
        return true;
    }

    /** 窗口可能随点击一起消失，所以不能用它自己的消息队列。 */
    private static void postCheck(Runnable check) {
        ActivityThread.currentActivityThread().getHandler().postDelayed(() -> {
            try {
                check.run();
            } catch (Exception e) {
                sClicked = null;
                Log.w(TAG, "cannot check", e);
            }
        }, CHECK_MS);
    }

    /** 直接触发按钮本身。没有设置点击监听的，模拟一次触摸。 */
    private static void performClick(View view) {
        if (view.hasOnClickListeners()) {
            final boolean sound = view.isSoundEffectsEnabled();
            view.setSoundEffectsEnabled(false);
            try {
                view.performClick();
            } finally {
                view.setSoundEffectsEnabled(sound);
            }
            return;
        }
        final View root = view.getRootView();
        final int[] position = new int[2];
        view.getLocationInWindow(position);
        final float x = position[0] + view.getWidth() / 2f;
        final float y = position[1] + view.getHeight() / 2f;
        final long time = SystemClock.uptimeMillis();
        dispatchTouch(root, time, MotionEvent.ACTION_DOWN, x, y);
        root.postDelayed(() -> {
            try {
                dispatchTouch(root, time, MotionEvent.ACTION_UP, x, y);
            } catch (Exception e) {
                Log.w(TAG, "cannot click", e);
            }
        }, 50);
    }

    private static void dispatchTouch(View root, long downTime, int action, float x, float y) {
        final MotionEvent event = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), action,
                x, y, 0 /* metaState */);
        event.setSource(InputDevice.SOURCE_TOUCHSCREEN);
        try {
            root.dispatchTouchEvent(event);
        } finally {
            event.recycle();
        }
    }

    private static void report(int action, String key) {
        try {
            final IAdGuardManager manager = getManager();
            if (manager != null) {
                manager.report(action, key);
            }
        } catch (RemoteException e) {
            throw e.rethrowFromSystemServer();
        }
    }

    //=================================================================
    // 手动标记

    /**
     * 系统向窗口发来的命令，调用者已经检查过权限。
     *
     * @return 是不是给广告拦截的
     */
    static boolean executeCommand(ViewRootImpl root, String command, @Nullable String parameters,
            @Nullable ParcelFileDescriptor out) {
        switch (command) {
            case COMMAND_FIND:
                root.mHandler.post(() -> write(out, findButtons(root.mView)));
                return true;
            case COMMAND_CLICK:
                root.mHandler.post(() -> clickButton(Integer.parseInt(parameters), out));
                return true;
            case COMMAND_UPDATE:
                root.mHandler.post(() -> update(root.mView, parameters));
                return true;
            default:
                return false;
        }
    }

    @NonNull
    private static String findButtons(@Nullable View root) {
        sButtons = new ArrayList<>();
        final JSONArray result = new JSONArray();
        try {
            if (root == null || Looper.myLooper() != Looper.getMainLooper()) {
                return result.toString();
            }
            final AdGuardScanner scanner = new AdGuardScanner(root);
            final Activity resumed = sResumed.get();
            final Activity activity = resumed != null ? resumed : scanner.findActivity();
            final String page = activity == null ? "" : activity.getClass().getName();
            for (AdGuardScanner.Button button : scanner.findButtons()) {
                final Rect bounds = button.bounds();
                result.put(new JSONObject().put("l", bounds.left).put("t", bounds.top)
                        .put("r", bounds.right).put("b", bounds.bottom)
                        .put("guess", button.guess()).put("large", button.large())
                        .put("mark", scanner.describe(button.view(), page,
                                isDialog(activity, root)).toJson()));
                sButtons.add(new WeakReference<>(button.view()));
            }
        } catch (Exception e) {
            Log.w(TAG, "cannot find buttons", e);
            return "[]";
        }
        return result.toString();
    }

    private static void clickButton(int index, ParcelFileDescriptor out) {
        final View view = index < sButtons.size() ? sButtons.get(index).get() : null;
        try {
            if (view != null && view.isAttachedToWindow()) {
                performClick(view);
            }
        } catch (Exception e) {
            Log.w(TAG, "cannot click", e);
        }
        ActivityThread.currentActivityThread().getHandler().postDelayed(
                () -> write(out, view == null || !AdGuardScanner.isVisible(view) ? "1" : "0"),
                CHECK_MS);
    }

    private static void update(@Nullable View root, String config) {
        setConfig(config);
        sListed = true;
        sOpenedOnce = true;
        onLayout(root);
    }

    /** 内容多时会等系统读取，不能占用主线程。 */
    private static void write(ParcelFileDescriptor out, String text) {
        new Thread(() -> {
            try (OutputStream stream = new ParcelFileDescriptor.AutoCloseOutputStream(out)) {
                stream.write(text.getBytes(StandardCharsets.UTF_8));
            } catch (IOException e) {
                Log.w(TAG, "cannot write", e);
            }
        }, TAG).start();
    }
}
