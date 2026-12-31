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

package com.android.systemui.ext.notification

import android.content.Context
import android.content.om.OverlayManager
import android.content.om.OverlayManagerTransaction
import android.content.res.Configuration
import android.os.UserHandle
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import com.android.systemui.CoreStartable
import com.android.systemui.dagger.SysUISingleton
import com.android.systemui.dagger.qualifiers.Application
import com.android.systemui.dagger.qualifiers.Background
import com.android.systemui.ext.ExtFeatureSettings
import com.android.systemui.ext.splitshade.SplitShade
import com.android.systemui.ext.ui.ExtColors
import com.android.systemui.res.R
import com.android.systemui.statusbar.policy.ConfigurationController
import dagger.Binds
import dagger.Module
import dagger.multibindings.ClassKey
import dagger.multibindings.IntoMap
import javax.inject.Inject
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 通知卡片和面板的颜色。数值来自主仓库 docs/视觉规范.md。
 *
 * 系统在主题变化时重新读取这些颜色，所以不需要自己刷新界面。
 */
object NotificationStyle {
    const val KEY = "ext_notification_style"
    private const val SPLIT_SHADE_KEY = "ext_split_shade"

    @JvmStatic
    @Volatile
    var enabled = false
        internal set

    /** 同时开启通知样式与分离模式时，启用与控制中心对齐的统一顶部栏。 */
    @JvmStatic
    @Volatile
    var showUnifiedHeader = false
        internal set
        // 横屏用系统自带的分栏面板，时间已在左侧控制中心里
        get() = field && SplitShade.enabled

    internal var showUnifiedHeaderState by mutableStateOf(false)

    internal const val SPLIT_SHADE_SETTING_KEY = SPLIT_SHADE_KEY

    /** 盖在模糊面板上的卡片，半透明。 */
    @JvmStatic fun cardColor(context: Context): Int = colors(context).glass.toArgb()

    /** 横幅通知、锁屏通知，以及系统停用模糊时的卡片，不透明。 */
    @JvmStatic fun opaqueCardColor(context: Context): Int = colors(context).sheet.toArgb()

    /** 统一主文字色，保证在各种模糊壁纸上都清晰可读。 */
    @JvmStatic fun textColor(context: Context): Int = colors(context).text.toArgb()

    /** 次要文字色。 */
    @JvmStatic fun secondaryTextColor(context: Context): Int = colors(context).textSecondary.toArgb()

    /** 固定蓝色主色。 */
    @JvmStatic fun accentColor(context: Context): Int = colors(context).accent.toArgb()

    /** 半透明卡片内部按钮和进度条底色。 */
    @JvmStatic fun glassFillColor(context: Context): Int = colors(context).glassFill.toArgb()

    /** 浅填充按下态（胶囊按钮波纹）。 */
    @JvmStatic fun fillPressedColor(context: Context): Int = colors(context).fillPressed.toArgb()

    /** 卡片极细描边颜色：浅色淡灰边、深色淡白边，增强与模糊壁纸的边界感。 */
    @JvmStatic
    fun cardStrokeColor(context: Context): Int =
        if (isNight(context)) DARK_CARD_STROKE else LIGHT_CARD_STROKE

    /** 卡片极细描边宽度（0.75dp，至少 1px）。 */
    @JvmStatic
    fun cardStrokeWidthPx(context: Context): Int =
        kotlin.math.ceil(0.75f * context.resources.displayMetrics.density).toInt().coerceAtLeast(1)

    /** 横幅通知独立大圆角（28dp）。 */
    @JvmStatic
    fun headsUpCornerRadiusPx(context: Context): Float =
        28f * context.resources.displayMetrics.density

    /** 横幅通知悬浮高度（12dp）。 */
    @JvmStatic
    fun headsUpElevationPx(context: Context): Float =
        12f * context.resources.displayMetrics.density

    /** 通知卡片与横幅柔和投影颜色。 */
    @JvmStatic
    fun shadowColor(context: Context): Int =
        if (isNight(context)) DARK_SHADOW else LIGHT_SHADOW

    /** 面板的底色。系统停用模糊时提高不透明度，保证文字清楚。 */
    @JvmStatic
    fun panelColor(context: Context, blurSupported: Boolean): Int {
        val color: Color = colors(context).panel
        return (if (blurSupported) color else color.copy(alpha = NO_BLUR_ALPHA)).toArgb()
    }

    internal fun colors(context: Context): ExtColors =
        if (isNight(context)) ExtColors.Dark else ExtColors.Light

    internal fun isNight(context: Context): Boolean {
        val night = context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
        return night == Configuration.UI_MODE_NIGHT_YES
    }

    private const val NO_BLUR_ALPHA = 0.92f
    private const val LIGHT_CARD_STROKE = 0x1015171B
    private const val DARK_CARD_STROKE = 0x1AFFFFFF
    private const val LIGHT_SHADOW = 0x380A0C12
    private const val DARK_SHADOW = 0x8C000000.toInt()
}

/**
 * 读取开关，并替换通知的圆角和间距。
 *
 * 圆角和间距在系统里有十几处读取，逐处修改很难维护，所以用运行时资源覆盖层：SystemUI 给自己注册
 * 一个覆盖层，打开开关时启用，关闭时停用。换壁纸时更新系统配色用的是同一种办法。
 */
@SysUISingleton
class NotificationStyleStartable
@Inject
constructor(
    @Application private val context: Context,
    @Application private val scope: CoroutineScope,
    @Background private val backgroundDispatcher: CoroutineDispatcher,
    private val overlayManager: OverlayManager,
    private val configurationController: ConfigurationController,
    private val settings: ExtFeatureSettings,
) : CoreStartable {
    override fun start() {
        // 设置 App 靠这个资源判断系统是否包含新样式，在这里引用一次，避免编译时当作无用资源删掉
        if (!context.resources.getBoolean(R.bool.config_ext_notification_style)) return
        scope.launch {
            combine(
                    settings.isEnabled(NotificationStyle.KEY),
                    settings.isEnabled(NotificationStyle.SPLIT_SHADE_SETTING_KEY),
                ) { styleEnabled, splitShadeEnabled ->
                    styleEnabled to splitShadeEnabled
                }
                .distinctUntilChanged()
                .collect { (enabled, splitShadeEnabled) ->
                    val changed = NotificationStyle.enabled != enabled
                    NotificationStyle.enabled = enabled
                    val showHeader = enabled && splitShadeEnabled
                    NotificationStyle.showUnifiedHeader = showHeader
                    NotificationStyle.showUnifiedHeaderState = showHeader
                    withContext(backgroundDispatcher) { setOverlayEnabled(enabled) }
                    // 覆盖层没有变化时系统不会通知，例如开机时它已经启用
                    if (changed) configurationController.notifyThemeChanged()
                }
        }
    }

    private fun setOverlayEnabled(enabled: Boolean) {
        try {
            val overlay = NotificationOverlay.create()
            // SystemUI 只在系统用户里运行
            val existing =
                overlayManager
                    .getOverlayInfosForTarget(NotificationOverlay.PACKAGE, UserHandle.SYSTEM)
                    .associate { it.overlayIdentifier to it.isEnabled }
            val outdated = existing.keys.filter { NotificationOverlay.isOutdated(it) }
            val current = existing[overlay.identifier]
            val transaction = OverlayManagerTransaction.Builder()
            outdated.forEach { transaction.unregisterFabricatedOverlay(it) }
            if ((current == true) != enabled) {
                if (current == null) transaction.registerFabricatedOverlay(overlay)
                transaction.setEnabled(overlay.identifier, enabled, UserHandle.USER_SYSTEM)
            } else if (outdated.isEmpty()) {
                return
            }
            overlayManager.commit(transaction.build())
        } catch (e: RuntimeException) {
            // 只影响圆角和间距，不能让 SystemUI 崩溃
            Log.e(TAG, "切换通知样式的覆盖层失败", e)
        }
    }

    private companion object {
        const val TAG = "ExtNotificationStyle"
    }
}

@Module
interface ExtNotificationStyleModule {
    @Binds
    @IntoMap
    @ClassKey(NotificationStyleStartable::class)
    fun bindNotificationStyleStartable(startable: NotificationStyleStartable): CoreStartable
}
