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

package com.android.systemui.ext.lockscreen

import android.content.Context
import android.graphics.Color
import android.view.CrossWindowBlurListeners
import com.android.internal.graphics.ColorUtils
import com.android.systemui.ext.notification.NotificationStyle
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map

internal enum class WallpaperTone {
    NORMAL,
    /** 大面积很亮，白色文字看不清。 */
    BRIGHT,
    /** 时钟附近明暗差别大，深色和浅色文字都可能看不清。 */
    BUSY,
}

/** [clockLuma] 是时钟附近的平均亮度，0 到 1，读不到壁纸时为空。 */
internal data class LockscreenWallpaper(
    val tone: WallpaperTone = WallpaperTone.NORMAL,
    val clockLuma: Float? = null,
)

/** 锁屏的颜色。数值来自主仓库 docs/视觉规范.md 的“锁屏”。 */
object LockscreenPalette {
    internal val wallpaper = MutableStateFlow(LockscreenWallpaper())

    /** 壁纸的亮暗变化时发出，收集时先发一次。 */
    @JvmStatic val changes: Flow<Unit> = wallpaper.map {}

    /** 时钟和日期。 */
    internal fun clock(context: Context, dark: Boolean = NotificationStyle.isNight(context)): Int =
        when (wallpaper.value.tone) {
            WallpaperTone.BRIGHT -> CLOCK_ON_BRIGHT
            WallpaperTone.BUSY -> Color.WHITE
            WallpaperTone.NORMAL -> readable(if (dark) CLOCK_DARK else CLOCK_LIGHT)
        }

    /** 指纹和锁的线条。 */
    @JvmStatic
    fun sensorIcon(): Int =
        if (wallpaper.value.tone == WallpaperTone.BRIGHT) {
            ColorUtils.setAlphaComponent(CLOCK_ON_BRIGHT, percent(80))
        } else {
            ColorUtils.setAlphaComponent(Color.WHITE, percent(94))
        }

    /** 息屏时的指纹。 */
    @JvmStatic fun sensorIconAod(): Int = ColorUtils.setAlphaComponent(AOD, percent(40))

    /** 省电模式等情况下系统会停用模糊，这时通知卡片改回不透明。 */
    @JvmStatic
    fun isBlurAvailable(): Boolean =
        CrossWindowBlurListeners.getInstance().isCrossWindowBlurEnabled

    /** 通知卡片，盖在模糊的壁纸上。 */
    @JvmStatic
    fun card(context: Context): Int {
        val tone = wallpaper.value.tone
        return if (NotificationStyle.isNight(context)) {
            val alpha = if (tone == WallpaperTone.BRIGHT) 84 else 62
            ColorUtils.setAlphaComponent(CARD_DARK, percent(alpha))
        } else {
            val alpha = if (tone == WallpaperTone.BUSY) 76 else 62
            ColorUtils.setAlphaComponent(Color.WHITE, percent(alpha))
        }
    }

    @JvmStatic
    fun cardStroke(context: Context): Int =
        ColorUtils.setAlphaComponent(
            Color.WHITE,
            percent(if (NotificationStyle.isNight(context)) 12 else 55),
        )

    /** 0.5dp，至少 1 像素。 */
    @JvmStatic
    fun cardStrokeWidthPx(context: Context): Int =
        LockscreenMetrics(context).dp(0.5f).coerceAtLeast(1)

    /** 圆形按钮的底色。按钮打开时（例如手电筒亮着）用实底。 */
    internal fun button(activated: Boolean): Int =
        ColorUtils.setAlphaComponent(
            Color.WHITE,
            percent(
                when {
                    activated -> 94
                    wallpaper.value.tone == WallpaperTone.BRIGHT -> 58
                    else -> 17
                }
            ),
        )

    internal fun buttonStroke(): Int =
        ColorUtils.setAlphaComponent(
            Color.WHITE,
            percent(if (wallpaper.value.tone == WallpaperTone.BRIGHT) 80 else 20),
        )

    internal fun buttonIcon(activated: Boolean): Int =
        if (activated || wallpaper.value.tone == WallpaperTone.BRIGHT) INK else Color.WHITE

    /** 首选颜色在壁纸上看不清时，换成另一种。例如浅色模式配了很暗的壁纸。 */
    private fun readable(preferred: Int): Int {
        val luma = wallpaper.value.clockLuma ?: return preferred
        val gray = (luma.coerceIn(0f, 1f) * 255).roundToInt()
        val background = Color.rgb(gray, gray, gray)
        val other = if (preferred == CLOCK_LIGHT) CLOCK_DARK else CLOCK_LIGHT
        val contrast = ColorUtils.calculateContrast(preferred, background)
        return if (
            contrast >= MIN_CONTRAST || contrast >= ColorUtils.calculateContrast(other, background)
        ) {
            preferred
        } else {
            other
        }
    }

    private fun percent(value: Int) = (value * 2.55f).roundToInt()

    /** 息屏时的文字和线条。 */
    internal const val AOD = 0xFFC6CCD8.toInt()
    private const val CLOCK_LIGHT = 0xFF17324F.toInt()
    private const val CLOCK_DARK = 0xFFEAF0FA.toInt()
    private const val CLOCK_ON_BRIGHT = 0xFF2A3746.toInt()
    private const val CARD_DARK = 0xFF1A2030.toInt()
    private const val INK = 0xFF15171B.toInt()
    private const val MIN_CONTRAST = 3.0
}
