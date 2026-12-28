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

package com.android.wm.shell.transition;

import static android.app.ActivityOptions.ANIM_FROM_STYLE;
import static com.android.internal.policy.TransitionAnimation.WALLPAPER_TRANSITION_NONE;

import android.annotation.Nullable;
import android.app.ActivityManager;
import android.content.ContentResolver;
import android.content.Context;
import android.database.ContentObserver;
import android.graphics.Color;
import android.os.Handler;
import android.os.UserHandle;
import android.provider.Settings;
import android.view.View;
import android.view.animation.AlphaAnimation;
import android.view.animation.Animation;
import android.view.animation.AnimationSet;
import android.view.animation.Interpolator;
import android.view.animation.PathInterpolator;
import android.view.animation.TranslateAnimation;
import android.window.TransitionInfo;

import com.android.internal.R;

/**
 * Activity 页面推入/退出视差转场（iOS / ColorOS 风格）。
 *
 * WindowManager-Shell 先于 SystemUI 编译，不能反向依赖 com.android.systemui.ext.*，
 * 因此在此类内自包含监听 Settings.Secure 中的总开关与 ext_activity_transition。
 */
public final class ExtActivityTransition {
    private static final String KEY_MASTER = "ext_features_enabled";
    private static final String KEY_ENABLED = "ext_activity_transition";

    private static final long OPEN_DURATION_MS = 400L;
    private static final long CLOSE_DURATION_MS = 360L;
    private static final float PARALLAX_FRACTION = 0.28f;
    private static final float DIM_ALPHA = 0.86f;

    private static final Interpolator OPEN_INTERPOLATOR =
            new PathInterpolator(0.20f, 0.90f, 0.15f, 1.0f);
    private static final Interpolator CLOSE_INTERPOLATOR =
            new PathInterpolator(0.22f, 0.92f, 0.18f, 1.0f);

    private static Context sContext;
    private static boolean sInitialized;
    private static volatile boolean sEnabled;

    private ExtActivityTransition() {}

    /** 是否启用页面视差转场（同时供预测性侧滑返回对齐使用）。 */
    public static boolean isEnabled() {
        return sEnabled;
    }

    /** 关闭/返回动画时长（毫秒）。 */
    public static long getCloseDurationMs() {
        return CLOSE_DURATION_MS;
    }

    /** 关闭/返回插值曲线。 */
    public static Interpolator getCloseInterpolator() {
        return CLOSE_INTERPOLATOR;
    }

    /** 底层页视差位移比例。 */
    public static float getParallaxFraction() {
        return PARALLAX_FRACTION;
    }

    static void init(Context context, Handler mainHandler) {
        if (sInitialized || context == null || mainHandler == null) {
            return;
        }
        sInitialized = true;
        sContext = context.getApplicationContext() != null
                ? context.getApplicationContext() : context;
        updateEnabled();

        final ContentResolver resolver = sContext.getContentResolver();
        final ContentObserver observer = new ContentObserver(mainHandler) {
            @Override
            public void onChange(boolean selfChange) {
                updateEnabled();
            }
        };
        try {
            resolver.registerContentObserver(
                    Settings.Secure.getUriFor(KEY_MASTER),
                    false /* notifyForDescendants */,
                    observer,
                    UserHandle.USER_ALL);
            resolver.registerContentObserver(
                    Settings.Secure.getUriFor(KEY_ENABLED),
                    false /* notifyForDescendants */,
                    observer,
                    UserHandle.USER_ALL);
        } catch (RuntimeException e) {
            sEnabled = false;
        }
    }

    private static void updateEnabled() {
        if (sContext == null) {
            sEnabled = false;
            return;
        }
        try {
            final ContentResolver resolver = sContext.getContentResolver();
            final int userId = ActivityManager.getCurrentUser();
            final int master = Settings.Secure.getIntForUser(resolver, KEY_MASTER, 1, userId);
            final int feature = Settings.Secure.getIntForUser(resolver, KEY_ENABLED, 0, userId);
            sEnabled = master != 0 && feature == 1;
        } catch (RuntimeException e) {
            sEnabled = false;
        }
    }

    @Nullable
    static Animation createAnimationIfNeeded(
            int animAttr,
            boolean isTask,
            boolean isFreeform,
            boolean translucent,
            boolean isDreamTransition,
            int wallpaperTransit,
            int overrideType,
            @Nullable TransitionInfo.AnimationOptions options,
            @Nullable TransitionInfo.AnimationOptions.CustomActivityTransition customTransition) {
        if (!sEnabled
                || isTask
                || isFreeform
                || translucent
                || isDreamTransition
                || wallpaperTransit != WALLPAPER_TRANSITION_NONE) {
            return null;
        }
        // 尊重应用自定义转场样式与 overridePendingTransition
        if (overrideType == ANIM_FROM_STYLE) {
            if (customTransition != null) {
                return null;
            }
            if (options != null && options.getAnimations() != 0) {
                final String pkg = options.getPackageName();
                if (pkg != null && !"android".equals(pkg)) {
                    return null;
                }
            }
        }

        final boolean isRtl = sContext != null
                && sContext.getResources().getConfiguration().getLayoutDirection()
                        == View.LAYOUT_DIRECTION_RTL;
        final float dir = isRtl ? -1f : 1f;

        if (animAttr == R.styleable.WindowAnimation_activityOpenEnterAnimation) {
            return buildSlideTop(dir * 1f, 0f, OPEN_DURATION_MS, OPEN_INTERPOLATOR);
        } else if (animAttr == R.styleable.WindowAnimation_activityOpenExitAnimation) {
            return buildParallaxBack(0f, -dir * PARALLAX_FRACTION, 1f, DIM_ALPHA,
                    OPEN_DURATION_MS, OPEN_INTERPOLATOR);
        } else if (animAttr == R.styleable.WindowAnimation_activityCloseEnterAnimation) {
            return buildParallaxBack(-dir * PARALLAX_FRACTION, 0f, DIM_ALPHA, 1f,
                    CLOSE_DURATION_MS, CLOSE_INTERPOLATOR);
        } else if (animAttr == R.styleable.WindowAnimation_activityCloseExitAnimation) {
            return buildSlideTop(0f, dir * 1f, CLOSE_DURATION_MS, CLOSE_INTERPOLATOR);
        }
        return null;
    }

    private static Animation buildSlideTop(
            float fromX, float toX, long durationMs, Interpolator interpolator) {
        final TranslateAnimation anim = new TranslateAnimation(
                Animation.RELATIVE_TO_SELF, fromX,
                Animation.RELATIVE_TO_SELF, toX,
                Animation.RELATIVE_TO_SELF, 0f,
                Animation.RELATIVE_TO_SELF, 0f);
        anim.setDuration(durationMs);
        anim.setInterpolator(interpolator);
        anim.setHasRoundedCorners(true);
        anim.setZAdjustment(Animation.ZORDER_TOP);
        return anim;
    }

    private static Animation buildParallaxBack(
            float fromX, float toX, float fromAlpha, float toAlpha,
            long durationMs, Interpolator interpolator) {
        final AnimationSet set = new AnimationSet(true /* shareInterpolator */);
        final TranslateAnimation translate = new TranslateAnimation(
                Animation.RELATIVE_TO_SELF, fromX,
                Animation.RELATIVE_TO_SELF, toX,
                Animation.RELATIVE_TO_SELF, 0f,
                Animation.RELATIVE_TO_SELF, 0f);
        final AlphaAnimation alpha = new AlphaAnimation(fromAlpha, toAlpha);
        set.addAnimation(translate);
        set.addAnimation(alpha);
        set.setDuration(durationMs);
        set.setInterpolator(interpolator);
        set.setHasRoundedCorners(true);
        set.setShowBackdrop(true);
        set.setBackdropColor(Color.BLACK);
        return set;
    }
}
