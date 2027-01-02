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
import com.android.systemui.res.R
import com.android.systemui.scene.shared.flag.SceneContainerFlag
import com.android.systemui.statusbar.notification.emptyshade.ui.view.EmptyShadeIconView
import com.android.systemui.statusbar.notification.emptyshade.ui.view.EmptyShadeView
import com.android.systemui.statusbar.notification.footer.ui.view.FooterView
import com.android.systemui.statusbar.notification.row.ExpandableNotificationRow
import com.android.systemui.statusbar.notification.row.ExpandableView
import com.android.systemui.statusbar.notification.stack.AmbientState
import com.android.systemui.statusbar.notification.stack.SectionHeaderView

/**
 * 通知列表下拉错峰入场动效，与控制中心瀑布流保持相同的 cubic ease-out 节奏。
 *
 * 不引用 SplitShade，确保 feature/notification-style 可独立编译。
 */
object NotificationMotionStyle {
    private const val MAX_STAGGER_CARDS = 6
    private const val STAGGER_STEP = 0.042f
    private const val BASE_OFFSET_DP = 16f
    private const val OFFSET_STEP_DP = 5f
    private const val MIN_SCALE = 0.965f

    @JvmStatic
    fun applyPullDownStagger(
        visibleChildren: List<ExpandableView>,
        ambientState: AmbientState,
        context: Context,
    ) {
        if (!ambientState.isOnKeyguard) ConversationStacks.place(visibleChildren)
        NotificationListEdge.updateFade(visibleChildren, ambientState)
        if (!NotificationStyle.enabled ||
            SceneContainerFlag.isEnabled ||
            ambientState.isOnKeyguard ||
            !ambientState.isExpansionChanging ||
            ambientState.isBouncerInTransit ||
            ambientState.qsExpansionFraction >= 0.05f
        ) {
            restoreScale(visibleChildren, 0)
            return
        }

        val expansion = ambientState.expansionFraction
        if (expansion <= 0f || expansion >= 1f) {
            restoreScale(visibleChildren, 0)
            return
        }

        val density = context.resources.displayMetrics.density
        val trackedHun = ambientState.trackedHeadsUpRow
        var cardIndex = 0

        for (i in visibleChildren.indices) {
            if (cardIndex >= MAX_STAGGER_CARDS) {
                restoreScale(visibleChildren, i)
                break
            }
            val view = visibleChildren[i]
            if (view is FooterView || view is EmptyShadeView || view is EmptyShadeIconView) {
                continue
            }
            if (view !is ExpandableNotificationRow && view !is SectionHeaderView && view !is StackTitle) {
                continue
            }
            if (view === trackedHun || view.isPinned || view.isHeadsUpAnimatingAway) {
                continue
            }

            val viewState = view.viewState ?: continue
            if (viewState.hidden) continue

            val delay = cardIndex * STAGGER_STEP
            val local = ((expansion - delay) / (1f - delay)).coerceIn(0f, 1f)
            val inv = 1f - local
            val eased = 1f - inv * inv * inv
            val offsetY = -(1f - eased) * (BASE_OFFSET_DP + cardIndex * OFFSET_STEP_DP) * density
            // 标题跟随下一张卡片，自己不占一个延迟档，也不缩放文字。
            val label = view is SectionHeaderView || view is StackTitle
            val scale = if (label) 1f else MIN_SCALE + (1f - MIN_SCALE) * eased

            viewState.setYTranslation(viewState.getYTranslation() + offsetY, "ext_pull_stagger")
            viewState.scaleX = scale
            viewState.scaleY = scale
            view.setTag(R.id.ext_pull_stagger_scaled, true)
            viewState.setAlpha((viewState.getAlpha() * eased).coerceIn(0f, 1f), "ext_pull_stagger")
            if (!label) cardIndex++
        }
    }

    /**
     * 把下拉动画缩小过的卡片恢复原大小。
     *
     * 系统每次重新排列时沿用卡片当前的缩放，而动画可能停在中途（例如很快甩开，或卡片排到了第六张以后），
     * 不还原的话卡片会一直偏窄。只处理本动画缩小过的，不影响系统自己的缩放。
     */
    private fun restoreScale(children: List<ExpandableView>, from: Int) {
        for (i in from until children.size) {
            val view = children[i]
            if (view.getTag(R.id.ext_pull_stagger_scaled) == null) continue
            val viewState = view.viewState ?: continue
            viewState.scaleX = 1f
            viewState.scaleY = 1f
            view.setTag(R.id.ext_pull_stagger_scaled, null)
        }
    }
}
