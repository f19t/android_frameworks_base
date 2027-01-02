/*
 * Copyright (C) 2026 f19t
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.ext.notification

import com.android.systemui.res.R
import com.android.systemui.statusbar.notification.row.ExpandableNotificationRow
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * 用弹簧展开或收起一张卡片。
 *
 * 和手指往下拉走的是同一条路：卡片先进入“正在拖动”的状态，高度逐帧变化，系统按高度在收起和展开的
 * 内容之间过渡，停稳后才记下结果。途中再点一次会从当前高度往回走。
 */
internal object CardExpansion {
    private class Run(val row: ExpandableNotificationRow, var expand: Boolean) {
        val motion = FoldMotion(row.actualHeight.toFloat(), 1f, { frame() }, { finish() })

        private fun frame() {
            if (row.isRemoved || !row.isAttachedToWindow) {
                finish()
                return
            }
            row.setFinalActualHeight(motion.value.roundToInt().coerceAtLeast(1))
        }

        private fun finish() {
            if (row.getTag(R.id.ext_card_expansion) !== this) return
            row.setTag(R.id.ext_card_expansion, null)
            motion.set(motion.value)
            row.setUserExpanded(expand)
            row.setUserSwipingToExpandRow(false)
            row.notifyHeightChanged(false /* needsAnimation */, "CardExpansion")
        }
    }

    private fun run(row: ExpandableNotificationRow) = row.getTag(R.id.ext_card_expansion) as? Run

    fun isRunning(row: ExpandableNotificationRow): Boolean = run(row) != null

    fun canExpand(row: ExpandableNotificationRow): Boolean =
        row.isExpandable && !row.isSummaryWithChildren && !row.isPinned && !row.isOnKeyguard &&
            !row.areGutsExposed() && !ConversationStacks.isFolded(row) &&
            row.maxContentHeight > row.collapsedHeight

    /** 展开停稳后的高度，长按菜单按它定位。 */
    fun targetHeight(row: ExpandableNotificationRow): Int =
        run(row)?.let { if (it.expand) row.maxContentHeight else row.collapsedHeight } ?: row.actualHeight

    fun toggle(row: ExpandableNotificationRow, expand: Boolean) {
        val active = run(row)
        if (active == null && (row.isExpanded == expand || (expand && !canExpand(row)))) return
        // 手指正在拉这张卡片
        if (active == null && row.isUserSwipingToExpandRow) return
        val move = active ?: Run(row, expand).also { row.setTag(R.id.ext_card_expansion, it) }
        move.expand = expand
        row.setUserSwipingToExpandRow(true)
        val target = if (expand) row.maxContentHeight else row.collapsedHeight
        move.motion.to(target.toFloat(), if (expand) FoldSpring.OPEN else FoldSpring.CLOSE)
    }

    /** 手指接管时停在当前高度，后面由手势决定展开还是收起。 */
    @JvmStatic
    fun interrupt(row: ExpandableNotificationRow) {
        val active = run(row) ?: return
        row.setTag(R.id.ext_card_expansion, null)
        active.motion.set(active.motion.value)
    }

    /** 在展开的卡片上往上推，用来收起它。 */
    @JvmStatic
    fun startsPush(view: Any?, dx: Float, dy: Float, slop: Float): Boolean =
        view is ExpandableNotificationRow && dy < -slop && -dy > abs(dx) && view.isExpanded &&
            canExpand(view)
}
