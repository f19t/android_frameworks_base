/*
 * Copyright (C) 2027 f19t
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

package com.android.internal.os;

import android.app.ActivityThread;
import android.content.Context;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.os.SystemClock;
import android.os.SystemProperties;
import android.util.Log;

import org.json.JSONObject;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * ROM 内高德 AJX 穿戴通道定向注入器。
 *
 * <p>LSPlant 只在 64 位 Zygote 预载。业务 Hook 仅在高德主进程安装，所有异常都走原方法。
 *
 * @hide
 */
public final class AmapTransitInjector {
    private static final String TAG = "F19tAmapTransit";
    private static final String TARGET_PROCESS = "com.autonavi.minimap";
    private static final String TARGET_CLASS =
            "com.amap.bundle.wearable.ajx.NativesModuleWearable";
    private static final String TARGET_CLASS_PREFIX = "com.amap.bundle.wearable.";
    private static final String CAPABILITY_PROPERTY = "sys.ext_amap_transit";
    private static final String PROVIDER_AUTHORITY = "org.f19t.island.amap";
    private static final Uri PROVIDER_URI = Uri.parse("content://" + PROVIDER_AUTHORITY);
    private static final String METHOD_CAPABILITY = "capability";
    private static final String METHOD_FRAME = "frame";
    private static final String METHOD_END = "end";
    private static final String KEY_ENABLED = "enabled";
    private static final String KEY_BIZ_TYPE = "biz_type";
    private static final String KEY_PAYLOAD = "payload";
    private static final String KEY_ACCEPTED = "accepted";
    private static final Object CALL_ORIGINAL = new Object();

    private static final int BIZ_CARD = 103;
    private static final int BIZ_ROUTE = 113;
    private static final long CAPABILITY_CACHE_MS = 1_000;
    private static final long LOG_THROTTLE_MS = 60_000;

    private static final Set<String> WEARABLE_METHODS = new HashSet<>(Arrays.asList(
            "areActivitiesEnabled",
            "bizBegin",
            "bizBeginWithData",
            "bizEnd",
            "bizEndWithSessionId",
            "sendMessage",
            "sendMessageWithSessionId",
            "sendNotify",
            "sendLockScreenMessage"));

    private static final List<HookState> sHooks =
            Collections.synchronizedList(new ArrayList<>());
    private static final Set<Class<?>> sSeenClasses =
            Collections.synchronizedSet(new HashSet<>());

    private static boolean sPreloadAttempted;
    private static boolean sNativeReady;
    private static boolean sCapability;
    private static long sCapabilityAt;
    private static long sLastWarningAt;
    private static Handler sMainHandler;

    private AmapTransitInjector() {}

    /**
     * 由 ZygoteInit 在 fork 前调用。缺失库或初始化失败只禁用功能，不抛进 Zygote。
     */
    public static synchronized void preloadInZygote() {
        if (sPreloadAttempted || !Process.is64Bit()) {
            return;
        }
        sPreloadAttempted = true;
        try {
            System.loadLibrary("f19t_lsplant");
            sNativeReady = nativeIsReady();
            Log.i(TAG, sNativeReady
                    ? "LSPlant 已在 Zygote 初始化"
                    : "LSPlant 库已加载，但原生初始化未完成");
        } catch (Throwable error) {
            Log.e(TAG, "LSPlant 加载失败，高德定向注入保持关闭", error);
            sNativeReady = false;
        }
    }

    /**
     * ART/ZygoteHooks 的 fork 初始化完成后调用，只对高德主进程安装 ClassLoader Hook。
     */
    public static void onPostFork(
            String niceName, boolean isSystemServer, boolean isChildZygote) {
        if (!sNativeReady
                || isSystemServer
                || isChildZygote
                || !TARGET_PROCESS.equals(niceName)) {
            return;
        }
        try {
            installClassLoaderHooks();
            Log.i(TAG, "已在高德主进程安装 ClassLoader Hook");
        } catch (Throwable error) {
            Log.e(TAG, "安装高德 ClassLoader Hook 失败，保持原行为", error);
        }
    }

    /** SystemServer 在启动服务前登记运行能力，失败时不让系统启动受影响。 */
    public static void registerSystemProperty() {
        if (!sNativeReady) {
            Log.w(TAG, "LSPlant 未就绪，未登记 " + CAPABILITY_PROPERTY);
            return;
        }
        try {
            SystemProperties.set(CAPABILITY_PROPERTY, "1");
        } catch (Throwable error) {
            Log.e(TAG, "登记 " + CAPABILITY_PROPERTY + " 失败", error);
        }
    }

    private static void installClassLoaderHooks() throws ReflectiveOperationException {
        for (Method method : ClassLoader.class.getDeclaredMethods()) {
            if (!"loadClass".equals(method.getName())
                    || method.getParameterCount() < 1
                    || method.getParameterTypes()[0] != String.class
                    || method.getReturnType() != Class.class) {
                continue;
            }
            method.setAccessible(true);
            installHook(method, HookState.KIND_CLASS_LOADER);
        }
    }

    private static void observeLoadedClass(Class<?> target) {
        if (!looksLikeWearableModule(target) || !sSeenClasses.add(target)) {
            return;
        }
        synchronized (sHooks) {
            int installed = 0;
            for (Method method : target.getDeclaredMethods()) {
                if (!WEARABLE_METHODS.contains(method.getName())
                        || !isSupportedWearableMethod(method)) {
                    continue;
                }
                try {
                    method.setAccessible(true);
                    installHook(method, HookState.KIND_WEARABLE);
                    installed++;
                } catch (Throwable error) {
                    warnThrottled(
                            "Hook 高德方法失败: " + method.getName(), error);
                }
            }
            if (installed == 0) {
                Log.w(TAG, "找到高德穿戴类，但没有可 Hook 的公开方法: " + target.getName());
            } else {
                Log.i(TAG, "高德穿戴 AJX Hook 已安装: " + installed);
            }
        }
    }

    private static boolean looksLikeWearableModule(Class<?> target) {
        final String name = target.getName();
        if (name.equals(TARGET_CLASS)) {
            return true;
        }
        if (!name.startsWith(TARGET_CLASS_PREFIX)) {
            return false;
        }
        boolean begin = false;
        boolean send = false;
        for (Method method : target.getDeclaredMethods()) {
            if ("bizBegin".equals(method.getName()) && hasIntFirstParameter(method)) {
                begin = true;
            } else if ("sendMessage".equals(method.getName())
                    && hasIntFirstParameter(method)
                    && method.getParameterCount() >= 2) {
                send = true;
            }
        }
        return begin && send;
    }

    private static boolean isSupportedWearableMethod(Method method) {
        if ("areActivitiesEnabled".equals(method.getName())) {
            return method.getParameterCount() == 0
                    && method.getReturnType() == boolean.class;
        }
        if ("bizEndWithSessionId".equals(method.getName())
                || "sendMessageWithSessionId".equals(method.getName())) {
            return method.getParameterCount() >= 1;
        }
        if ("sendLockScreenMessage".equals(method.getName())) {
            return method.getParameterCount() >= 2 && hasIntFirstParameter(method);
        }
        return hasIntFirstParameter(method);
    }

    private static boolean hasIntFirstParameter(Method method) {
        final Class<?>[] parameters = method.getParameterTypes();
        return parameters.length > 0
                && (parameters[0] == int.class || parameters[0] == Integer.class);
    }

    private static void installHook(Method target, int kind)
            throws ReflectiveOperationException {
        final Method callback =
                HookState.class.getDeclaredMethod("callback", Object[].class);
        callback.setAccessible(true);
        final HookState state = new HookState(target, kind);
        state.mBackup = nativeHook(target, state, callback);
        if (state.mBackup == null) {
            throw new IllegalStateException(
                    "LSPlant 未能 Hook " + target.getDeclaringClass().getName()
                            + "." + target.getName());
        }
        sHooks.add(state);
    }

    private static boolean capabilityEnabled() {
        final long now = SystemClock.uptimeMillis();
        synchronized (AmapTransitInjector.class) {
            if (now - sCapabilityAt < CAPABILITY_CACHE_MS) {
                return sCapability;
            }
            final Context context = ActivityThread.currentApplication();
            if (context == null) {
                return false;
            }
            try {
                final Bundle result = context.getContentResolver().call(
                        PROVIDER_URI, METHOD_CAPABILITY, null, null);
                sCapability = result != null && result.getBoolean(KEY_ENABLED, false);
            } catch (Throwable error) {
                sCapability = false;
                warnThrottled("查询高德定向注入能力失败", error);
            }
            sCapabilityAt = now;
            return sCapability;
        }
    }

    private static Object interceptWearable(HookState state, Object[] args) {
        if (!capabilityEnabled()) {
            return CALL_ORIGINAL;
        }

        final String name = state.mTarget.getName();
        if ("areActivitiesEnabled".equals(name)) {
            return Boolean.TRUE;
        }

        int biz = name.endsWith("WithSessionId")
                ? bizTypeFromSessionArgs(args)
                : firstInt(args);
        if ("bizEndWithSessionId".equals(name) && biz < 0) {
            biz = BIZ_CARD;
        }
        final boolean supportedBiz = biz == BIZ_CARD || biz == BIZ_ROUTE;
        if (!supportedBiz) {
            return CALL_ORIGINAL;
        }

        switch (name) {
            case "bizBegin":
            case "bizBeginWithData":
                fireCallbackAsync(args, connectSuccess());
                return null;
            case "bizEnd":
            case "bizEndWithSessionId":
                if (callEnd(biz)) {
                    return null;
                }
                break;
            case "sendMessage":
            case "sendMessageWithSessionId":
                final String payload = longestString(args);
                if (payload != null && callFrame(name, biz, payload)) {
                    fireCallbackAsync(args, sendSuccess());
                    return null;
                }
                break;
            case "sendNotify":
            case "sendLockScreenMessage":
                fireCallbackAsync(args, sendSuccess());
                return null;
            default:
                break;
        }
        return CALL_ORIGINAL;
    }

    private static boolean callFrame(String method, int biz, String payload) {
        final Bundle extras = new Bundle();
        extras.putInt(KEY_BIZ_TYPE, biz);
        extras.putString(KEY_PAYLOAD, payload);
        return callProvider(METHOD_FRAME, method, extras);
    }

    private static boolean callEnd(int biz) {
        final Bundle extras = new Bundle();
        extras.putInt(KEY_BIZ_TYPE, biz);
        return callProvider(METHOD_END, null, extras);
    }

    private static boolean callProvider(String method, String arg, Bundle extras) {
        final Context context = ActivityThread.currentApplication();
        if (context == null) {
            return false;
        }
        try {
            final Bundle result =
                    context.getContentResolver().call(PROVIDER_URI, method, arg, extras);
            return result != null && result.getBoolean(KEY_ACCEPTED, false);
        } catch (Throwable error) {
            warnThrottled("ExtIsland Provider 调用失败: " + method, error);
            return false;
        }
    }

    private static JSONObject connectSuccess() {
        try {
            return new JSONObject()
                    .put("code", 1)
                    .put("message", resultMessage(
                            "connect_success", "OPPO", "OppoIntelligentCard"))
                    .put("displayName", "OppoIntelligentCard")
                    .put("silentConnect", true);
        } catch (Throwable error) {
            throw new IllegalStateException("无法生成高德连接回调", error);
        }
    }

    private static JSONObject sendSuccess() {
        try {
            return new JSONObject()
                    .put("code", 1)
                    .put("message", resultMessage(
                            "send_success", "OPPO", "thid_sdk_template_oppo_intelligent"));
        } catch (Throwable error) {
            throw new IllegalStateException("无法生成高德发送回调", error);
        }
    }

    private static String resultMessage(String message, String manufacturer, String device) {
        try {
            return new JSONObject()
                    .put("msg", message)
                    .put("manufacturer", manufacturer)
                    .put("device_name", device)
                    .toString();
        } catch (Throwable error) {
            throw new IllegalStateException("无法生成高德回调消息", error);
        }
    }

    private static void fireCallbackAsync(Object[] args, JSONObject payload) {
        final Object callback = findCallback(args);
        if (callback == null) {
            return;
        }
        final Handler handler = mainHandler();
        handler.post(() -> invokeCallback(callback, payload));
    }

    private static Handler mainHandler() {
        final Handler handler = sMainHandler;
        if (handler != null) {
            return handler;
        }
        synchronized (AmapTransitInjector.class) {
            if (sMainHandler == null) {
                sMainHandler = new Handler(Looper.getMainLooper());
            }
            return sMainHandler;
        }
    }

    private static void invokeCallback(Object callback, JSONObject payload) {
        try {
            final Method method = callbackMethod(callback.getClass());
            if (method == null) {
                warnThrottled("高德回调对象没有 callback(Object[]) 方法", null);
                return;
            }
            method.setAccessible(true);
            final Class<?>[] parameterTypes = method.getParameterTypes();
            if (parameterTypes.length != 1) {
                return;
            }
            final Class<?> parameter = parameterTypes[0];
            if (parameter.isArray() && parameter.getComponentType() == Object.class) {
                method.invoke(callback, new Object[] { new Object[] { payload } });
            } else if (parameter == String.class || parameter == CharSequence.class) {
                method.invoke(callback, payload.toString());
            } else {
                method.invoke(callback, payload);
            }
        } catch (Throwable error) {
            warnThrottled("调用高德 AJX 回调失败", error);
        }
    }

    private static Object findCallback(Object[] args) {
        for (Object value : args) {
            if (value == null
                    || value instanceof Number
                    || value instanceof String
                    || value instanceof Boolean) {
                continue;
            }
            if (callbackMethod(value.getClass()) != null) {
                return value;
            }
        }
        return null;
    }

    private static Method callbackMethod(Class<?> type) {
        for (Method method : type.getMethods()) {
            if ("callback".equals(method.getName())
                    && Arrays.equals(
                            method.getParameterTypes(), new Class<?>[] { Object[].class })) {
                return method;
            }
        }
        for (Method method : type.getDeclaredMethods()) {
            if ("callback".equals(method.getName())
                    && Arrays.equals(
                            method.getParameterTypes(), new Class<?>[] { Object[].class })) {
                return method;
            }
        }
        for (Method method : type.getMethods()) {
            if ("callback".equals(method.getName()) && method.getParameterCount() == 1) {
                return method;
            }
        }
        for (Method method : type.getDeclaredMethods()) {
            if ("callback".equals(method.getName()) && method.getParameterCount() == 1) {
                return method;
            }
        }
        return null;
    }

    private static int firstInt(Object[] args) {
        for (Object value : args) {
            if (value instanceof Number) {
                return ((Number) value).intValue();
            }
        }
        return -1;
    }

    private static int bizTypeFromSessionArgs(Object[] args) {
        final String payload = longestString(args);
        if (payload == null) {
            return -1;
        }
        if (payload.contains("\"cardData\"")) {
            return BIZ_CARD;
        }
        if (payload.contains("\"datas\"") || payload.contains("\"segmentlist\"")) {
            return BIZ_ROUTE;
        }
        return -1;
    }

    private static String longestString(Object[] args) {
        String result = null;
        for (Object value : args) {
            if (value instanceof String) {
                final String candidate = (String) value;
                if (result == null || candidate.length() > result.length()) {
                    result = candidate;
                }
            }
        }
        return result;
    }

    private static void warnThrottled(String message, Throwable error) {
        final long now = SystemClock.uptimeMillis();
        synchronized (AmapTransitInjector.class) {
            if (now - sLastWarningAt < LOG_THROTTLE_MS) {
                return;
            }
            sLastWarningAt = now;
        }
        if (error == null) {
            Log.w(TAG, message);
        } else {
            Log.w(TAG, message, error);
        }
    }

    private static native boolean nativeIsReady();

    private static native Method nativeHook(
            Method target, Object hooker, Method callback);

    private static native boolean nativeUnhook(Method target);

    private static final class HookState {
        static final int KIND_CLASS_LOADER = 1;
        static final int KIND_WEARABLE = 2;

        final Method mTarget;
        final int mKind;
        Method mBackup;

        HookState(Method target, int kind) {
            mTarget = target;
            mKind = kind;
        }

        /** LSPlant 要求回调签名必须是 public Object callback(Object[] args)。 */
        public Object callback(Object[] args) throws Throwable {
            if (mKind == KIND_CLASS_LOADER) {
                final Object loaded = invokeOriginal(args);
                if (loaded instanceof Class<?>) {
                    try {
                        observeLoadedClass((Class<?>) loaded);
                    } catch (Throwable error) {
                        warnThrottled("观察高德类加载失败: "
                                + ((Class<?>) loaded).getName(), error);
                    }
                }
                return loaded;
            }
            final Object replacement;
            try {
                replacement = interceptWearable(this, args);
            } catch (Throwable error) {
                warnThrottled("高德穿戴 Hook 处理失败，调用原方法: "
                        + mTarget.getName(), error);
                return invokeOriginal(args);
            }
            return replacement == CALL_ORIGINAL ? invokeOriginal(args) : replacement;
        }

        Object invokeOriginal(Object[] args) throws Throwable {
            final boolean isStatic = Modifier.isStatic(mTarget.getModifiers());
            final Object receiver = isStatic ? null : args[0];
            final Object[] parameters =
                    isStatic ? args : Arrays.copyOfRange(args, 1, args.length);
            try {
                return mBackup.invoke(receiver, parameters);
            } catch (InvocationTargetException error) {
                throw error.getCause();
            }
        }
    }
}
