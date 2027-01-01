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

package android.app;

import android.annotation.Nullable;
import android.os.Build;
import android.os.Bundle;
import android.util.Log;

import dalvik.system.VMRuntime;

import java.lang.reflect.Field;

/**
 * 国内推送在应用进程侧的伪装：让应用认为自己运行在小米手机上，从而注册小米推送。
 *
 * <p>只替换厂商、品牌和 MIUI 版本号，型号、设备代号和系统指纹不变。
 *
 * <p>复用 {@code coreSettings} 随进程启动下发，避免在 {@code user} 构建下依赖
 * {@code PlatformCompat}；改动规则后由系统服务结束目标进程以加载新值。
 *
 * @hide
 */
public final class PushSpoof {
    /** 随 coreSettings 传入的伪装级别键，只有需要伪装的应用和已验签的 xmsf 会收到。 */
    public static final String KEY_SPOOF_LEVEL = "ext_push_spoof";

    /** 不伪装。 */
    public static final int LEVEL_NONE = 0;
    /** 只有 MIUI 版本号，用于 xmsf 自身。 */
    public static final int LEVEL_MIUI_VERSION = 1;
    /** 再加上厂商和品牌，用于第三方应用。 */
    public static final int LEVEL_XIAOMI = 2;
    /**
     * 厂商和品牌改成 Google，不带 MIUI 版本号。只在本身是小米的手机上，用于选了 FCM 的应用：
     * 不改的话，推送 SDK 看到小米手机就不会启用 FCM。
     */
    public static final int LEVEL_GOOGLE = 3;

    private static final String TAG = "ExtPush";

    private static final String XIAOMI = "Xiaomi";
    private static final String PROP_MANUFACTURER = "ro.product.manufacturer";
    private static final String PROP_BRAND = "ro.product.brand";
    private static final String PROP_MIUI_VERSION_CODE = "ro.miui.ui.version.code";
    private static final String PROP_MIUI_VERSION_NAME = "ro.miui.ui.version.name";
    private static final int MIUI_VERSION_CODE = 15;
    private static final String MIUI_VERSION_CODE_STR = "15";
    private static final String MIUI_VERSION_NAME = "V816";

    private static volatile int sSpoofLevel = LEVEL_NONE;

    private PushSpoof() {}

    /** 进程启动时调用一次，早于应用自己的代码。读取后立即移除键以免暴露给应用代码。 */
    static void init(@Nullable Bundle coreSettings) {
        if (coreSettings == null) {
            return;
        }
        final int level = coreSettings.getInt(KEY_SPOOF_LEVEL, LEVEL_NONE);
        coreSettings.remove(KEY_SPOOF_LEVEL);
        if (level < LEVEL_MIUI_VERSION) {
            return;
        }
        sSpoofLevel = level;
        if (level == LEVEL_XIAOMI || level == LEVEL_GOOGLE) {
            replaceBuildFields(getManufacturer(level), getBrand(level));
        }
    }

    /**
     * 替换 {@link Build} 里已经由 zygote 初始化好的厂商和品牌。
     *
     * <p>运行时不允许目标版本为 Android 17 及以上的进程改写 {@code static final} 字段，判断依据是
     * 进程当前的目标版本，所以改写期间临时调低，随后立即恢复。此时应用的代码还没有运行。
     */
    private static void replaceBuildFields(String manufacturer, String brand) {
        final VMRuntime runtime = VMRuntime.getRuntime();
        final int targetSdk = runtime.getTargetSdkVersion();
        final boolean lower = targetSdk > Build.VERSION_CODES.BAKLAVA;
        try {
            if (lower) {
                runtime.setTargetSdkVersion(Build.VERSION_CODES.BAKLAVA);
            }
            setBuildField("MANUFACTURER", manufacturer);
            setBuildField("BRAND", brand);
        } catch (ReflectiveOperationException | RuntimeException e) {
            // 失败时应用看到真实的机型，只是可能收不到推送，不能影响启动
            Log.w(TAG, "Failed to replace build fields", e);
        } finally {
            if (lower) {
                runtime.setTargetSdkVersion(targetSdk);
            }
        }
    }

    private static String getManufacturer(int level) {
        return level == LEVEL_GOOGLE ? "Google" : XIAOMI;
    }

    private static String getBrand(int level) {
        return level == LEVEL_GOOGLE ? "google" : XIAOMI;
    }

    private static void setBuildField(String name, String value)
            throws ReflectiveOperationException {
        final Field field = Build.class.getDeclaredField(name);
        field.setAccessible(true);
        field.set(null, value);
    }

    /** 返回需要伪装的系统属性字符串值；不需要替换时返回 null。 */
    @Nullable
    public static String getSystemProperty(@Nullable String key, @Nullable String def) {
        final int level = sSpoofLevel;
        if (level < LEVEL_MIUI_VERSION || key == null) {
            return null;
        }
        if (level == LEVEL_XIAOMI || level == LEVEL_GOOGLE) {
            if (PROP_MANUFACTURER.equals(key)) {
                return getManufacturer(level);
            }
            if (PROP_BRAND.equals(key)) {
                return getBrand(level);
            }
        }
        if (level != LEVEL_GOOGLE) {
            if (PROP_MIUI_VERSION_CODE.equals(key)) {
                return MIUI_VERSION_CODE_STR;
            }
            if (PROP_MIUI_VERSION_NAME.equals(key)) {
                return MIUI_VERSION_NAME;
            }
        }
        return null;
    }

    /** 当前属性是否需要替换为伪装整型值。 */
    public static boolean hasSystemPropertyInt(@Nullable String key) {
        return sSpoofLevel >= LEVEL_MIUI_VERSION && sSpoofLevel != LEVEL_GOOGLE
                && PROP_MIUI_VERSION_CODE.equals(key);
    }

    /** 返回伪装整型值（配合 {@link #hasSystemPropertyInt} 使用）。 */
    public static int getSystemPropertyInt(@Nullable String key, int def) {
        if (hasSystemPropertyInt(key)) {
            return MIUI_VERSION_CODE;
        }
        return def;
    }
}
