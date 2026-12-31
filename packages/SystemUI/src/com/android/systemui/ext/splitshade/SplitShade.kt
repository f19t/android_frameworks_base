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

package com.android.systemui.ext.splitshade

import android.content.Context
import android.view.MotionEvent
import android.view.View
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.android.systemui.CoreStartable
import com.android.systemui.dagger.SysUISingleton
import com.android.systemui.dagger.qualifiers.Application
import com.android.systemui.ext.ExtFeatureSettings
import com.android.systemui.res.R
import com.android.systemui.statusbar.StatusBarState
import dagger.Binds
import dagger.Module
import dagger.multibindings.ClassKey
import dagger.multibindings.IntoMap
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * 通知与控制中心分离的状态与分区判断，只在主线程使用。
 *
 * 独立于控制中心样式开关（ext_control_center）：
 * - 状态栏左右对半（50% / 50%）下拉，左看通知、右开控制中心（RTL 自动镜像）。
 * - 锁屏态允许从状态栏右半边下拉直接打开控制中心。
 * - 解锁态通知页与控制中心解耦，不通过上下继续下拉互切，改由横滑手势切换。
 */
object SplitShade {
    const val KEY = "ext_split_shade"

    private const val SPLIT_RATIO = 0.5f

    /** 用户是否打开了开关。 */
    internal var switchedOn by mutableStateOf(false)

    /** 横屏时系统自带的左右分栏面板已经同时显示控制中心和通知。 */
    private var nativeSplit by mutableStateOf(false)

    /**
     * 是否由本功能接管。系统自带的分栏面板生效时不接管，否则会把它右侧的通知藏掉。
     *
     * Compose 可观察状态，切换开关后 QSFragmentCompose 立即隐藏或恢复收起态磁贴行。
     */
    @JvmStatic
    val enabled: Boolean
        get() = switchedOn && !nativeSplit

    /** 屏幕旋转或尺寸变化时由 QuickSettingsControllerImpl 通知。 */
    @JvmStatic
    fun setNativeSplitActive(active: Boolean) {
        nativeSplit = active
        if (active) qsExclusiveSession = false
    }

    /** 是否正在进行通知中心与控制中心之间的横向滑动或弹簧切换。 */
    @JvmStatic
    var horizontalSwitching: Boolean = false
        internal set

    /** 横向切换进度：0 为通知中心，1 为控制中心（拖动过拉时可能略微超出该范围）。 */
    @JvmStatic
    var horizontalProgress: Float = 0f
        internal set

    /**
     * 控制中心独占会话标志。
     *
     * 右侧下拉展开或横滑切至控制中心后置 true；仅在面板完全收起、切回通知中心、
     * 进入锁屏或关闭开关时清 false。用于保证上滑关闭动画的末尾也不会闪出通知。
     */
    @JvmStatic
    var qsExclusiveSession: Boolean = false

    /** 解锁态控制中心独占期间，彻底隐藏通知列表和原生圆角通知大底框。 */
    @JvmStatic
    fun shouldHideNotificationsForQs(
        barState: Int,
        qsExpanded: Boolean,
        expandImmediate: Boolean,
        qsExpansionFraction: Float,
    ): Boolean =
        enabled &&
            !horizontalSwitching &&
            barState != StatusBarState.KEYGUARD &&
            (qsExclusiveSession || expandImmediate || qsExpanded || qsExpansionFraction > 0f)

    /** 锁屏态从右上角下拉控制中心时快速淡出通知卡片，避免叠在控制中心上。 */
    @JvmStatic
    fun keyguardNotificationFadeAlpha(barState: Int, qsExpansionFraction: Float): Float =
        if (enabled && !horizontalSwitching && barState == StatusBarState.KEYGUARD && qsExpansionFraction > 0f) {
            (1f - qsExpansionFraction * 3f).coerceIn(0f, 1f)
        } else {
            1f
        }

    private fun isRightHalf(localX: Float, width: Int, isRtl: Boolean): Boolean {
        if (width <= 0) return false
        val mid = width * SPLIT_RATIO
        return if (isRtl) localX < mid else localX >= mid
    }

    /** 解锁态从状态栏右半边下拉时直接打开控制中心。 */
    @JvmStatic
    fun opensQuickSettings(event: MotionEvent, qsView: View?, barState: Int): Boolean {
        if (!enabled || qsView == null || barState != StatusBarState.SHADE) return false
        val width = if (qsView.width > 0) qsView.width else qsView.measuredWidth
        return isRightHalf(event.x, width, qsView.isLayoutRtl)
    }

    /**
     * 手指按在解锁态通知页的列表上，此时上滑应当滚动列表，不能当作收起面板。
     *
     * 系统用控制中心头部的底边判断“按在头部上滑就收起”，但分离后通知页不显示那个头部，
     * 它的高度可能还是控制中心展开时留下的，会盖到通知上。
     */
    @JvmStatic
    fun isTouchOnNotificationList(
        barState: Int,
        qsExpanded: Boolean,
        downY: Float,
        listTop: Int,
    ): Boolean =
        enabled && barState != StatusBarState.KEYGUARD && !qsExpanded && downY >= listTop

    /**
     * 决定 QuickSettingsControllerImpl 是否拦截本次下拉/上滑手势。
     * 仅在 [enabled] 为 true 时调用。
     */
    @JvmStatic
    fun shouldInterceptQuickSettings(
        keyguardShowing: Boolean,
        qsExpanded: Boolean,
        onHeader: Boolean,
        x: Float,
        yDiff: Float,
        qsFrame: View?,
        inQsArea: Boolean,
    ): Boolean {
        if (keyguardShowing) {
            return if (qsExpanded) {
                onHeader || (yDiff < 0f && inQsArea)
            } else {
                val localX = x - (qsFrame?.x ?: 0f)
                val width = qsFrame?.width ?: 0
                val isRtl = qsFrame?.isLayoutRtl == true
                onHeader && isRightHalf(localX, width, isRtl)
            }
        }
        // 解锁态：
        // - 通知页下拉禁止继续展开控制中心；
        // - 控制中心上滑交回 NotificationPanelViewController 直接收起整个面板。
        return false
    }
}

/** 读取开关，并确认系统包含通知与控制中心分离。 */
@SysUISingleton
class SplitShadeStartable
@Inject
constructor(
    @Application private val context: Context,
    @Application private val scope: CoroutineScope,
    private val settings: ExtFeatureSettings,
) : CoreStartable {
    override fun start() {
        // 设置 App 靠这个资源判断系统是否包含该功能，在这里引用一次，避免编译时被裁剪
        if (!context.resources.getBoolean(R.bool.config_ext_split_shade)) return
        scope.launch {
            settings.isEnabled(SplitShade.KEY).collect { enabled ->
                SplitShade.switchedOn = enabled
                if (!enabled) SplitShade.qsExclusiveSession = false
            }
        }
    }
}

@Module
interface ExtSplitShadeModule {
    @Binds
    @IntoMap
    @ClassKey(SplitShadeStartable::class)
    fun bindSplitShadeStartable(startable: SplitShadeStartable): CoreStartable
}
