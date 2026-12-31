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
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.View
import com.android.systemui.statusbar.notification.row.ExpandableNotificationRow
import com.android.systemui.statusbar.notification.row.ExpandableView
import kotlin.math.abs

/**
 * 分组通知折叠态“叠层卡边”绘制器，在卡片下方绘制 1–2 层微缩半透明卡边。
 *
 * 复用 Paint 与 RectF，仅在 ExpandableNotificationRow.dispatchDraw 中主线程调用，零每帧分配。
 * 叠层底部最多超出 actualHeight 6.5dp，[extraGapAfterPx] 会把下一张卡片往下推同样的距离，
 * 这样叠层下面留出的空隙和其他卡片之间一样。
 */
object NotificationGroupStackDrawer {
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val rect = RectF()

    private val cardPath = Path()

    /** 叠层只在折叠、未置顶的分组上显示。 */
    private fun isStacked(row: ExpandableNotificationRow): Boolean =
        NotificationStyle.enabled &&
            row.isSummaryWithChildren &&
            !row.isGroupExpanded &&
            !row.isGroupExpansionChanging &&
            !row.isPinned &&
            !row.isHeadsUpAnimatingAway &&
            !row.isExpandAnimationRunning &&
            !row.isChildInGroup

    /** 卡片下方要多留多少不裁剪，叠层才露得出来。 */
    @JvmStatic
    fun extraClipBottomPx(view: ExpandableView): Int =
        if (
            view is ExpandableNotificationRow &&
                isStacked(view) &&
                view.clipBottomAmount == 0 &&
                view.bottomOverlap == 0
        ) {
            (EXTRA_BOTTOM_DP * view.resources.displayMetrics.density).toInt()
        } else {
            0
        }

    /**
     * 折叠的分组后面要多留多少间距。
     *
     * 不看“正在展开或收起”，否则动画结束时下一张卡片会跳一下。
     */
    @JvmStatic
    fun extraGapAfterPx(previous: View?): Int {
        val row = previous as? ExpandableNotificationRow ?: return 0
        if (!NotificationStyle.enabled || !row.isSummaryWithChildren || row.isGroupExpanded) return 0
        if (row.isPinned || row.isHeadsUpAnimatingAway) return 0
        val layers = row.childrenContainer?.notificationChildCount ?: 0
        val overhangDp = if (layers >= 3) BACK_LAYER_DP else if (layers == 2) FRONT_LAYER_DP else 0f
        return (overhangDp * row.resources.displayMetrics.density).toInt()
    }

    @JvmStatic
    fun drawBehind(canvas: Canvas, row: ExpandableNotificationRow) {
        if (!isStacked(row)) return

        val ctx = row.context
        val density = ctx.resources.displayMetrics.density
        val actualHeight = row.actualHeight
        if (row.clipBottomAmount > 0 || row.bottomOverlap > 0 || actualHeight < (44f * density).toInt()) {
            return
        }

        val childCount = row.childrenContainer?.notificationChildCount ?: 0
        if (childCount < 2) return

        val width = row.width.toFloat()
        if (width <= 0f) return
        val swipeFade = (1f - abs(row.translationX) / (width * 0.35f)).coerceIn(0f, 1f)
        if (swipeFade <= 0.01f) return

        val baseFill = NotificationStyle.cardColor(ctx)
        val baseStroke = NotificationStyle.cardStrokeColor(ctx)
        val strokeWidth = NotificationStyle.cardStrokeWidthPx(ctx).toFloat()
        strokePaint.strokeWidth = strokeWidth
        val top = (actualHeight - 20f * density).coerceAtLeast(0f)

        // 卡片是半透明的，叠层要避开卡片本身，否则会透出来压住文字
        val cardRadius = row.bottomCornerRadius
        rect.set(0f, 0f, width, actualHeight.toFloat())
        cardPath.rewind()
        cardPath.addRoundRect(rect, cardRadius, cardRadius, Path.Direction.CW)
        val saved = canvas.save()
        canvas.clipOutPath(cardPath)

        // 先画底层（第 2 层），再画上层（第 1 层）
        if (childCount >= 3) {
            drawLayer(
                canvas = canvas,
                left = 20f * density,
                top = top,
                right = width - 20f * density,
                bottom = actualHeight + BACK_LAYER_DP * density,
                radius = 16f * density,
                fillColor = scaleAlpha(baseFill, 0.38f * swipeFade),
                strokeColor = scaleAlpha(baseStroke, 0.45f * swipeFade),
            )
        }
        drawLayer(
            canvas = canvas,
            left = 10f * density,
            top = top,
            right = width - 10f * density,
            bottom = actualHeight + FRONT_LAYER_DP * density,
            radius = 18f * density,
            fillColor = scaleAlpha(baseFill, 0.62f * swipeFade),
            strokeColor = scaleAlpha(baseStroke, 0.70f * swipeFade),
        )
        canvas.restoreToCount(saved)
    }

    private const val EXTRA_BOTTOM_DP = 7.5f
    private const val FRONT_LAYER_DP = 3.5f
    private const val BACK_LAYER_DP = 6.5f

    private fun drawLayer(
        canvas: Canvas,
        left: Float,
        top: Float,
        right: Float,
        bottom: Float,
        radius: Float,
        fillColor: Int,
        strokeColor: Int,
    ) {
        if (right <= left || bottom <= top) return
        rect.set(left, top, right, bottom)
        fillPaint.color = fillColor
        canvas.drawRoundRect(rect, radius, radius, fillPaint)
        strokePaint.color = strokeColor
        canvas.drawRoundRect(rect, radius, radius, strokePaint)
    }

    private fun scaleAlpha(color: Int, factor: Float): Int {
        val alpha = (Color.alpha(color) * factor).toInt().coerceIn(0, 255)
        return (color and 0x00FFFFFF) or (alpha shl 24)
    }
}
