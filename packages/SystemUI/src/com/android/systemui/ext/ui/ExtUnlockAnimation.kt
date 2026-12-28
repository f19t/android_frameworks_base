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

package com.android.systemui.ext.ui

import android.animation.ValueAnimator
import android.app.ActivityManager
import android.content.Context
import android.database.ContentObserver
import android.os.Handler
import android.os.UserHandle
import android.provider.Settings
import android.view.animation.PathInterpolator
import com.android.app.animation.Interpolators
import com.android.systemui.CoreStartable
import com.android.systemui.dagger.SysUISingleton
import com.android.systemui.dagger.qualifiers.Application
import com.android.systemui.dagger.qualifiers.Main
import com.android.systemui.keyguard.UNLOCK_ANIMATION_DURATION_MS
import com.android.systemui.keyguard.UNLOCK_ANIMATION_SURFACE_BEHIND_START_DELAY_MS
import com.android.systemui.res.R
import dagger.Binds
import dagger.Module
import dagger.multibindings.ClassKey
import dagger.multibindings.IntoMap
import javax.inject.Inject

/**
 * 解锁进桌面与后台窗口落位动画参数与开关监听。
 *
 * 开关关闭时，所有方法均返回原生默认值，保证与原版行为完全一致。
 */
object ExtUnlockAnimation {
    private const val KEY_MASTER = "ext_features_enabled"
    private const val KEY_ENABLED = "ext_unlock_animation"

    const val UNLOCK_DURATION_MS = 400L
    const val LAUNCHER_ICONS_DURATION_MS = 480L
    const val SWIPE_LAUNCHER_ICONS_DURATION_MS = 380L
    const val START_SCALE = 0.92f
    const val START_TRANSLATION_Y = 0.025f
    const val SCALE_PIVOT_Y = 0.50f

    private val UNLOCK_INTERPOLATOR = PathInterpolator(0.18f, 0.92f, 0.16f, 1.0f)

    private var appContext: Context? = null
    private var initialized = false
    @Volatile private var enabled = false

    fun init(context: Context, handler: Handler) {
        if (initialized) return
        initialized = true
        val ctx = context.applicationContext ?: context
        appContext = ctx
        updateEnabled()

        val resolver = ctx.contentResolver
        val observer =
            object : ContentObserver(handler) {
                override fun onChange(selfChange: Boolean) {
                    updateEnabled()
                }
            }
        try {
            resolver.registerContentObserver(
                Settings.Secure.getUriFor(KEY_MASTER),
                /* notifyForDescendants= */ false,
                observer,
                UserHandle.USER_ALL,
            )
            resolver.registerContentObserver(
                Settings.Secure.getUriFor(KEY_ENABLED),
                /* notifyForDescendants= */ false,
                observer,
                UserHandle.USER_ALL,
            )
        } catch (_: RuntimeException) {
            enabled = false
        }
    }

    private fun updateEnabled() {
        val ctx = appContext
        if (ctx == null) {
            enabled = false
            return
        }
        enabled =
            try {
                val resolver = ctx.contentResolver
                val userId = ActivityManager.getCurrentUser()
                val master = Settings.Secure.getIntForUser(resolver, KEY_MASTER, 1, userId)
                val feature = Settings.Secure.getIntForUser(resolver, KEY_ENABLED, 0, userId)
                master != 0 && feature == 1
            } catch (_: RuntimeException) {
                false
            }
    }

    fun isEnabled(): Boolean = enabled

    fun applySurfaceBehindAnimatorParams(animator: ValueAnimator) {
        if (enabled) {
            animator.duration = UNLOCK_DURATION_MS
            animator.startDelay = 0L
            animator.interpolator = UNLOCK_INTERPOLATOR
        } else {
            animator.duration = UNLOCK_ANIMATION_DURATION_MS
            animator.startDelay = UNLOCK_ANIMATION_SURFACE_BEHIND_START_DELAY_MS
            animator.interpolator = Interpolators.TOUCH_RESPONSE
        }
    }

    fun launcherIconsDurationMs(defaultMs: Long): Long =
        if (enabled) LAUNCHER_ICONS_DURATION_MS else defaultMs

    fun launcherStartDelayMs(defaultMs: Long): Long = if (enabled) 0L else defaultMs

    fun swipeLauncherIconsDurationMs(defaultMs: Long): Long =
        if (enabled) SWIPE_LAUNCHER_ICONS_DURATION_MS else defaultMs
}

/** 登记并初始化解锁落位动画，引用资源防止被裁剪。 */
@SysUISingleton
class UnlockAnimationStartable
@Inject
constructor(
    @Application private val context: Context,
    @Main private val handler: Handler,
) : CoreStartable {
    override fun start() {
        context.resources.getBoolean(R.bool.config_ext_unlock_animation)
        ExtUnlockAnimation.init(context, handler)
    }
}

@Module
interface ExtUnlockAnimationModule {
    @Binds
    @IntoMap
    @ClassKey(UnlockAnimationStartable::class)
    fun bindUnlockAnimationStartable(startable: UnlockAnimationStartable): CoreStartable
}
