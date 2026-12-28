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

package android.widget;

import android.annotation.Nullable;
import android.content.ContentResolver;
import android.content.Context;
import android.database.ContentObserver;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemProperties;
import android.provider.Settings;

/**
 * 列表边缘保守弹性拉伸手感参数与开关监听。
 *
 * <p>仅优化原生 {@code TYPE_STRETCH} 拉伸弹簧刚度、阻尼与形变曲线，不修改坐标系，
 * 保持第三方下拉刷新组件完全兼容。开关关闭时与原生逐比特一致。
 *
 * @hide
 */
public final class ExtOverscroll {
    private static final String PROP_REGISTERED = "sys.ext_overscroll_bounce";
    private static final String KEY_MASTER = "ext_features_enabled";
    private static final String KEY_ENABLED = "ext_overscroll_bounce";

    /** 自然频率（对应系统收起弹簧刚度约 305）。 */
    static final double NATURAL_FREQUENCY = 17.5;
    /** 柔和回弹阻尼（原生 0.98）。 */
    static final double DAMPING_RATIO = 0.88;
    /** 快速触底吸能速度放大系数（原生 13.0）。 */
    static final float ON_ABSORB_VELOCITY_ADJUSTMENT = 16.5f;
    /** 线性拉伸系数（原生 0.016）。 */
    static final float LINEAR_STRETCH_INTENSITY = 0.024f;
    /** 指数拉伸系数（原生 0.016）。 */
    static final float EXP_STRETCH_INTENSITY = 0.026f;
    /** 指数拉伸影响区间（原生 0.33）。 */
    static final float SCROLL_DIST_AFFECTED_BY_EXP_STRETCH = 0.42f;
    /** 线性接管阈值（像素，原生 8.0）。 */
    static final double LINEAR_DISTANCE_TAKE_OVER = 3.0;

    private static volatile boolean sEnabled;
    private static volatile boolean sObserverRegistered;

    private ExtOverscroll() {}

    /** 在系统服务进程启动时登记属性，供设置 App 检测该功能是否已编入系统。 */
    public static void registerSystemProperty() {
        try {
            SystemProperties.set(PROP_REGISTERED, "1");
        } catch (Throwable ignored) {
            // 忽略异常，避免影响系统启动。
        }
    }

    static void initIfNeeded(@Nullable Context context) {
        if (context == null || sObserverRegistered) {
            return;
        }
        synchronized (ExtOverscroll.class) {
            if (sObserverRegistered) {
                return;
            }
            sObserverRegistered = true;
            final Context appCtx = context.getApplicationContext() != null
                    ? context.getApplicationContext() : context;
            updateEnabled(appCtx);
            try {
                final Looper mainLooper = Looper.getMainLooper();
                if (mainLooper != null) {
                    final ContentResolver resolver = appCtx.getContentResolver();
                    final ContentObserver observer = new ContentObserver(new Handler(mainLooper)) {
                        @Override
                        public void onChange(boolean selfChange) {
                            updateEnabled(appCtx);
                        }
                    };
                    resolver.registerContentObserver(
                            Settings.Secure.getUriFor(KEY_MASTER), false, observer);
                    resolver.registerContentObserver(
                            Settings.Secure.getUriFor(KEY_ENABLED), false, observer);
                }
            } catch (Throwable ignored) {
                // isolated 进程或无权限场景下安全回退。
            }
        }
    }

    private static void updateEnabled(Context context) {
        try {
            final ContentResolver resolver = context.getContentResolver();
            final int master = Settings.Secure.getInt(resolver, KEY_MASTER, 1);
            final int feature = Settings.Secure.getInt(resolver, KEY_ENABLED, 0);
            sEnabled = master != 0 && feature == 1;
        } catch (Throwable ignored) {
            sEnabled = false;
        }
    }

    static boolean isEnabled() {
        return sEnabled;
    }
}
