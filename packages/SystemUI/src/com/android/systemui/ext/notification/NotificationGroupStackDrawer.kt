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
import android.graphics.Typeface
import android.util.TypedValue
import android.view.View
import com.android.systemui.statusbar.notification.row.ExpandableNotificationRow
import com.android.systemui.statusbar.notification.row.ExpandableView
import kotlin.math.abs

/**
 * 画叠着的分组后面露出的卡边，以及右下角的数量。
 *
 * 复用画笔和路径，只在主线程的 dispatchDraw 里调用，不在每一帧分配对象。卡边超出卡片底部，
 * [extraGapAfterPx] 把后面的卡片往下推同样的距离，空隙与其他卡片之间一样。
 */
object NotificationGroupStackDrawer {
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val countPaint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.CENTER
            typeface = Typeface.create(Typeface.DEFAULT, 600, false)
            fontFeatureSettings = "tnum"
        }
    private val rect = RectF()

    private val cardPath = Path()
    private val layerPath = Path()

    /** 锁屏上仍由系统管理的分组。 */
    private fun nativeLayers(row: ExpandableNotificationRow): Int =
        if (!row.isSummaryWithChildren || row.isGroupExpanded || row.isBundle) 0
        else ((row.childrenContainer?.notificationChildCount ?: 0) - 1).coerceIn(0, MAX_LAYERS)

    private fun busy(row: ExpandableNotificationRow): Boolean =
        row.isGroupExpansionChanging || row.isPinned || row.isHeadsUpAnimatingAway ||
            row.isExpandAnimationRunning || row.isChildInGroup

    private fun layers(row: ExpandableNotificationRow): Int =
        if (busy(row)) 0 else maxOf(nativeLayers(row), ConversationStacks.restingLayers(row))

    /** 卡片下方要多留多少不裁剪，叠层才露得出来。散开途中也留着，停稳时不用再重新裁剪。 */
    @JvmStatic
    fun extraClipBottomPx(view: ExpandableView): Int =
        if (
            view is ExpandableNotificationRow &&
                !busy(view) &&
                (nativeLayers(view) > 0 || ConversationStacks.isStack(view)) &&
                view.clipBottomAmount == 0 &&
                view.bottomOverlap == 0
        ) {
            (EXTRA_BOTTOM_DP * view.resources.displayMetrics.density).toInt()
        } else {
            0
        }

    /**
     * 这个视图后面要多留多少间距，标题行还没长好时是负数。
     *
     * 不看系统分组“正在展开或收起”，否则动画结束时下一张卡片会跳一下。
     */
    @JvmStatic
    fun extraGapAfterPx(previous: View?): Int {
        if (previous is StackTitle) return ConversationStacks.gapAfterTitle(previous)
        val row = previous as? ExpandableNotificationRow ?: return 0
        if (row.isPinned || row.isHeadsUpAnimatingAway) return 0
        val drop = ConversationStacks.LAYER_DROP_DP * row.resources.displayMetrics.density
        return (nativeLayers(row) * drop).toInt() + ConversationStacks.gapAfter(row)
    }

    /** 画在卡片内容上面的标记：置顶短线和数量。 */
    @JvmStatic
    fun drawMarks(canvas: Canvas, row: ExpandableNotificationRow) {
        drawPin(canvas, row)
        drawCount(canvas, row)
    }

    private fun drawCount(canvas: Canvas, row: ExpandableNotificationRow) {
        val count = ConversationStacks.badgeCount(row)
        if (count < 2 || row.areGutsExposed() || row.isExpandAnimationRunning) return
        val alpha = ConversationStacks.badgeAlpha(row)
        if (alpha <= 0.01f) return
        val context = row.context
        val metrics = row.resources.displayMetrics
        val dp = metrics.density
        val text = if (count > 99) "99+" else count.toString()
        countPaint.textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 12f, metrics)
        val line = countPaint.descent() - countPaint.ascent()
        val height = maxOf(20 * dp, line + 2 * dp)
        val width = maxOf(24 * dp, countPaint.measureText(text) + 14 * dp, height)
        val edge = 14 * dp
        val right = if (row.layoutDirection == View.LAYOUT_DIRECTION_RTL) edge + width else row.width - edge
        val bottom = row.actualHeight - edge
        rect.set(right - width, bottom - height, right, bottom)
        fillPaint.color = scaleAlpha(NotificationStyle.glassFillColor(context), alpha)
        canvas.drawRoundRect(rect, height / 2, height / 2, fillPaint)
        countPaint.color = scaleAlpha(NotificationStyle.textColor(context), alpha)
        canvas.drawText(
            text,
            rect.centerX(),
            rect.centerY() - (countPaint.ascent() + countPaint.descent()) / 2,
            countPaint,
        )
    }

    private fun drawPin(canvas: Canvas, row: ExpandableNotificationRow) {
        val key = row.entryAdapter?.sbn?.key ?: return
        if (!ShadeOrganizer.isPinned(key) || row.isOnKeyguard || row.isHeadsUp ||
            row.isChildInGroup || row.areGutsExposed() || row.isExpandAnimationRunning ||
            row.showingLayout !== row.privateLayout) return
        val dp = row.resources.displayMetrics.density
        val center = row.actualHeight * 0.5f
        if (center < 20 * dp) return
        val start = if (row.layoutDirection == View.LAYOUT_DIRECTION_RTL) row.width - 8 * dp else 5 * dp
        fillPaint.color = NotificationStyle.accentColor(row.context)
        canvas.drawRoundRect(start, center - 9 * dp, start + 3 * dp, center + 9 * dp,
            1.5f * dp, 1.5f * dp, fillPaint)
    }

    @JvmStatic
    fun drawBehind(canvas: Canvas, row: ExpandableNotificationRow) {
        val count = layers(row)
        if (count == 0 || row.clipBottomAmount > 0 || row.bottomOverlap > 0) return
        val dp = row.resources.displayMetrics.density
        val width = row.width.toFloat()
        val height = row.actualHeight.toFloat()
        if (width <= 0f || height < 44 * dp) return
        // 左右滑动时卡边先淡出
        val fade = (1f - abs(row.translationX) / (width * 0.35f)).coerceIn(0f, 1f)
        if (fade <= 0.01f) return

        val fill = NotificationStyle.cardColor(row.context)
        val stroke = NotificationStyle.cardStrokeColor(row.context)
        strokePaint.strokeWidth = NotificationStyle.cardStrokeWidthPx(row.context).toFloat()
        // 卡片是半透明的，叠层要避开前面的卡片，否则会透出来压住文字
        val radius = NotificationStyle.CARD_RADIUS_DP * dp
        rect.set(0f, 0f, width, height)
        cardPath.rewind()
        cardPath.addRoundRect(rect, radius, radius, Path.Direction.CW)
        val saved = canvas.save()
        canvas.clipOutPath(cardPath)
        for (layer in 1..count) {
            val inset = layer * ConversationStacks.LAYER_INSET_DP * dp
            val shade = fade * if (layer == 1) 0.85f else 0.62f
            rect.set(
                inset,
                (height - 2 * radius).coerceAtLeast(0f),
                width - inset,
                height + layer * ConversationStacks.LAYER_DROP_DP * dp,
            )
            fillPaint.color = scaleAlpha(fill, shade)
            canvas.drawRoundRect(rect, radius, radius, fillPaint)
            strokePaint.color = scaleAlpha(stroke, shade)
            canvas.drawRoundRect(rect, radius, radius, strokePaint)
            if (layer < count) {
                layerPath.rewind()
                layerPath.addRoundRect(rect, radius, radius, Path.Direction.CW)
                canvas.clipOutPath(layerPath)
            }
        }
        canvas.restoreToCount(saved)
    }

    private const val MAX_LAYERS = 2
    private const val EXTRA_BOTTOM_DP = 15f

    private fun scaleAlpha(color: Int, factor: Float): Int {
        val alpha = (Color.alpha(color) * factor).toInt().coerceIn(0, 255)
        return (color and 0x00FFFFFF) or (alpha shl 24)
    }
}
