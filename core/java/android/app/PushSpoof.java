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
import android.os.Bundle;

/**
 * 国内推送在应用进程侧的 Level 1 属性伪装（仅 MIUI 版本号）。
 *
 * <p>复用 {@code coreSettings} 随进程启动下发，避免在 {@code user} 构建下依赖
 * {@code PlatformCompat}；改动规则后由系统服务结束目标进程以加载新值。
 *
 * @hide
 */
public final class PushSpoof {
    /** 随 coreSettings 传入的伪装级别键，仅名单内应用与已验签 xmsf 自身会收到。 */
    public static final String KEY_SPOOF_LEVEL = "ext_push_spoof";

    private static final String PROP_MIUI_VERSION_CODE = "ro.miui.ui.version.code";
    private static final String PROP_MIUI_VERSION_NAME = "ro.miui.ui.version.name";
    private static final int MIUI_VERSION_CODE = 15;
    private static final String MIUI_VERSION_CODE_STR = "15";
    private static final String MIUI_VERSION_NAME = "V816";

    private static volatile int sSpoofLevel = PushApp.SPOOF_NONE;

    private PushSpoof() {}

    /** 进程启动时调用一次，读取后立即移除键以免暴露给应用代码。 */
    static void init(@Nullable Bundle coreSettings) {
        if (coreSettings == null) {
            return;
        }
        final int level = coreSettings.getInt(KEY_SPOOF_LEVEL, PushApp.SPOOF_NONE);
        coreSettings.remove(KEY_SPOOF_LEVEL);
        if (level >= PushApp.SPOOF_MIUI_VERSION) {
            sSpoofLevel = level;
        }
    }

    /** 返回需要伪装的系统属性字符串值；不需要替换时返回 null。 */
    @Nullable
    public static String getSystemProperty(@Nullable String key, @Nullable String def) {
        if (sSpoofLevel < PushApp.SPOOF_MIUI_VERSION || key == null) {
            return null;
        }
        if (PROP_MIUI_VERSION_CODE.equals(key)) {
            return MIUI_VERSION_CODE_STR;
        }
        if (PROP_MIUI_VERSION_NAME.equals(key)) {
            return MIUI_VERSION_NAME;
        }
        return null;
    }

    /** 当前属性是否需要替换为伪装整型值。 */
    public static boolean hasSystemPropertyInt(@Nullable String key) {
        return sSpoofLevel >= PushApp.SPOOF_MIUI_VERSION && PROP_MIUI_VERSION_CODE.equals(key);
    }

    /** 返回伪装整型值（配合 {@link #hasSystemPropertyInt} 使用）。 */
    public static int getSystemPropertyInt(@Nullable String key, int def) {
        if (hasSystemPropertyInt(key)) {
            return MIUI_VERSION_CODE;
        }
        return def;
    }
}
