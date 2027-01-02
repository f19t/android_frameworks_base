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

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Shader
import android.view.View
import com.android.systemui.res.R
import com.android.systemui.scene.shared.flag.SceneContainerFlag
import com.android.systemui.statusbar.notification.row.ExpandableView
import com.android.systemui.statusbar.notification.stack.AmbientState

/** 通知列表上下两端的外观：底部不收成图标架，而是渐隐，顶部按卡片的圆角裁剪。 */
object NotificationListEdge {
    private const val FADE_DP = 50f
    private val fadePaint = Paint().apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_OUT) }
    private var fadeBounds = 0f to 0f

    /** 下面还有没显示完的内容时，底部渐隐。每次排版后调用，数值变了才重画。 */
    internal fun updateFade(children: List<ExpandableView>, ambientState: AmbientState) {
        val host = children.firstOrNull()?.parent as? View ?: return
        val last = children.last().viewState
        val length = FADE_DP * host.resources.displayMetrics.density
        val overflow =
            if (last == null || !hidesShelf(ambientState)) 0f
            else last.yTranslation + last.height - host.height
        val fade = (overflow / length).coerceIn(0f, 1f)
        if (fade == (host.getTag(R.id.ext_list_fade) as? Float ?: 0f)) return
        host.setTag(R.id.ext_list_fade, fade)
        host.invalidate()
    }

    /** 画子视图之前调用，返回值交给 [endFade]。不需要渐隐时返回 -1，没有额外开销。 */
    @JvmStatic
    fun beginFade(canvas: Canvas, host: View): Int {
        val fade = host.getTag(R.id.ext_list_fade) as? Float ?: 0f
        if (fade <= 0f || !canvas.isHardwareAccelerated) return -1
        return canvas.saveUnclippedLayer(0, fadeTop(host), host.width, host.height)
    }

    @JvmStatic
    fun endFade(canvas: Canvas, host: View, saved: Int) {
        if (saved == -1) return
        val fade = host.getTag(R.id.ext_list_fade) as? Float ?: 0f
        val top = fadeTop(host).toFloat()
        val bottom = host.height.toFloat()
        if (fadePaint.shader == null || fadeBounds != top to bottom) {
            fadeBounds = top to bottom
            fadePaint.shader =
                LinearGradient(0f, top, 0f, bottom, 0, Color.BLACK, Shader.TileMode.CLAMP)
        }
        fadePaint.alpha = (fade * 255).toInt()
        canvas.restoreUnclippedLayer(saved, fadePaint)
    }

    private fun fadeTop(host: View) =
        (host.height - FADE_DP * host.resources.displayMetrics.density).toInt().coerceAtLeast(0)

    /**
     * 解锁后的通知面板不显示底部的图标架，没显示完的卡片直接在屏幕底边截断。
     *
     * 原生的图标架与卡片同宽，在这套样式里看着像一张空白通知。锁屏上它是一个小胶囊，仍然保留。
     */
    @JvmStatic
    fun hidesShelf(ambientState: AmbientState): Boolean =
        NotificationStyle.enabled &&
            !SceneContainerFlag.isEnabled &&
            ambientState.isShadeExpanded &&
            !ambientState.isOnKeyguard &&
            !ambientState.isDozing

    /**
     * 列表的裁剪范围。
     *
     * 原生的圆角在屏幕两侧，而卡片左右有边距，滚动时卡片顶部会被切成直角。这里把上面两个圆角挪到
     * 卡片的边上，圆角以下仍是整个宽度，左右滑动卡片时不会被切掉。
     *
     * @param radii 与 [Path.addRoundRect] 相同，依次是左上、右上、右下、左下的横纵半径
     * @return 没有启用样式时返回 false，由调用处按原来的方式处理
     */
    @JvmStatic
    fun addListClip(
        path: Path,
        left: Float,
        top: Float,
        right: Float,
        bottom: Float,
        radii: FloatArray,
        sidePadding: Int,
        cardRadius: Int,
    ): Boolean {
        if (!NotificationStyle.enabled || radii[0] <= 0f || cardRadius <= 0) return false
        val radius = cardRadius.toFloat()
        val cardLeft = left + sidePadding
        val cardRight = right - sidePadding
        if (cardRight - cardLeft < radius * 2 || bottom - top < radius * 2) return false
        path.addRoundRect(
            cardLeft,
            top,
            cardRight,
            top + radius * 2,
            floatArrayOf(radius, radius, radius, radius, 0f, 0f, 0f, 0f),
            Path.Direction.CW,
        )
        path.addRoundRect(
            left,
            top + radius,
            right,
            bottom,
            floatArrayOf(0f, 0f, 0f, 0f, radii[4], radii[5], radii[6], radii[7]),
            Path.Direction.CW,
        )
        return true
    }
}
