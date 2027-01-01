/*
 * Copyright (C) 2026 f19t
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.ext.notification

import android.app.Notification
import android.app.NotificationManager
import android.view.View
import com.android.internal.widget.NotificationExpandButton
import com.android.systemui.res.R
import com.android.systemui.statusbar.notification.collection.NotificationEntry
import com.android.systemui.statusbar.notification.collection.PipelineEntry
import com.android.systemui.statusbar.notification.row.ExpandableNotificationRow
import com.android.systemui.statusbar.notification.row.ExpandableView
import com.android.systemui.statusbar.notification.row.wrapper.NotificationViewWrapper
import com.android.systemui.statusbar.notification.stack.BUCKET_ALERTING
import com.android.systemui.statusbar.notification.stack.BUCKET_PEOPLE
import com.android.systemui.statusbar.notification.stack.BUCKET_PRIORITY_PEOPLE

/**
 * 每个通知列表单独持有状态。只在管线提交新列表时分组，不在滚动和下拉的每一帧解析通知。
 * 应用自带的 GroupEntry 和 BundleEntry 仍完全交给系统，原始行都留在树里供清除和更新。
 */
class ConversationStacks {
    private class Stack(val leader: ExpandableNotificationRow, val count: Int, var expanded: Boolean)

    private val mirrors = mutableListOf<ExpandableNotificationRow>()
    private var bound = emptyMap<ExpandableNotificationRow, Stack>()
    var showTitles = false
        private set

    fun arrange(entries: List<PipelineEntry>, unlocked: Boolean): List<PipelineEntry> {
        mirrors.forEach { it.setTag(R.id.ext_island_source, null) }
        mirrors.clear()
        val candidates = mutableListOf<ThreadItem>()
        val next = mutableMapOf<ExpandableNotificationRow, Stack>()
        var people = 0
        var alerts = 0
        if (unlocked) entries.forEachIndexed { index, entry ->
            if (entry is NotificationEntry && entry.sbn.packageName == "org.f19t.island" &&
                bindMirror(entries, entry)) return@forEachIndexed
            when (entry.section?.bucket) {
                BUCKET_ALERTING -> if (entry.section?.sectioner !== ShadeOrganizer.other) alerts++
                BUCKET_PEOPLE, BUCKET_PRIORITY_PEOPLE -> {
                    people++
                    if (entry is NotificationEntry) candidate(entry, index, next)?.let(candidates::add)
                }
            }
        }
        val groups = ConversationPlan.group(candidates)
        people -= groups.values.sumOf { it.size - 1 }
        showTitles = ConversationPlan.showTitles(people, alerts)
        if (groups.isEmpty() && next.isEmpty() && bound.isEmpty()) return entries
        val taken = BooleanArray(entries.size)
        val ordered = ArrayList<PipelineEntry>(entries.size)
        for (index in entries.indices) {
            if (taken[index]) continue
            val members = groups[index]
            if (members == null) {
                ordered.add(entries[index])
                continue
            }
            // 候选行已在同一主线程、同一轮渲染中验证过。
            val rows = members.map { requireNotNull((entries[it] as NotificationEntry).row) }
            val stack = Stack(rows.first(), rows.size, rows.any {
                bound[it]?.expanded ?: it.isUserExpanded
            })
            rows.forEach { next[it] = stack }
            for (i in members) {
                ordered.add(entries[i])
                taken[i] = true
            }
        }
        // 更新一轮完成后解除旧关联，包括转入原生分组、静音、锁屏以及被移除的行。
        for (row in bound.keys) if (row !in next) bind(row, null)
        for ((row, stack) in next) bind(row, stack)
        bound = next
        return ordered
    }

    // 只折叠这次渲染里有独立来源卡的进度副本，保留系统管线中的实时活动供岛上交互。
    private fun bindMirror(entries: List<PipelineEntry>, mirror: NotificationEntry): Boolean {
        val row = mirror.row ?: return false
        if (mirror.sbn.isGroup || protectedRow(row)) return false
        val extras = mirror.sbn.notification.extras
        val pkg = extras.getString("org.f19t.island.SOURCE_PACKAGE") ?: return false
        val hashes = extras.getIntArray("org.f19t.island.SOURCE_HASHES") ?: return false
        val source = entries.firstOrNull {
            it is NotificationEntry && it.sbn.packageName == pkg && it.sbn.user == mirror.sbn.user &&
                !it.sbn.isGroup && it.key.hashCode() in hashes && it.row != null &&
                it.section?.sectioner !== ShadeOrganizer.other &&
                it.section?.bucket != com.android.systemui.statusbar.notification.stack.BUCKET_SILENT
        } as? NotificationEntry ?: return false
        row.setTag(R.id.ext_island_source, source.row)
        mirrors.add(row)
        return true
    }

    private fun candidate(
        entry: NotificationEntry,
        index: Int,
        next: MutableMap<ExpandableNotificationRow, Stack>,
    ): ThreadItem? {
        val sbn = entry.sbn
        val n = sbn.notification
        val channel = entry.channel ?: return null
        if (sbn.isGroup || sbn.isOngoing || entry.isBubble || entry.isCanceled ||
            entry.importance < NotificationManager.IMPORTANCE_DEFAULT ||
            (!n.isStyle(Notification.MessagingStyle::class.java) && !entry.ranking.isConversation)
        ) return null
        val row = entry.row ?: return null
        val layout = row.privateLayout ?: return null
        val contracted = layout.contractedChild ?: return null
        if (contracted.tag != "conversation" && contracted.tag != "messaging") return null
        if (contracted.findViewById<View>(com.android.internal.R.id.expand_button)
            !is NotificationExpandButton) return null
        val busy = protectedRow(row) || entry.isRowDismissed
        // 应用也常用同一个通知 ID 更新整段对话。只取当前消息数组，不额外解析历史记录。
        if (layout.expandedChild != null && !busy) {
            val extras = n.extras
            val count = ConversationPlan.previewCount(
                extras.getInt(Notification.EXTRA_CONVERSATION_UNREAD_MESSAGE_COUNT),
                extras.getParcelableArray(Notification.EXTRA_MESSAGES, android.os.Bundle::class.java)
                    ?.size ?: 0,
            )
            if (count > 1) next[row] = Stack(row, count, bound[row]?.expanded ?: row.isUserExpanded)
        }
        val id = n.shortcutId?.takeIf { it.isNotBlank() }
            ?: channel.conversationId?.takeIf { it.isNotBlank() } ?: return null
        val key = ThreadKey(
            sbn.user.identifier, sbn.uid, sbn.packageName, channel.id, entry.sectionIndex, id
        )
        return ThreadItem(index, key, sbn.postTime, busy)
    }

    private fun bind(row: ExpandableNotificationRow, stack: Stack?) {
        val old = bound[row]
        // 同组内所有行必须引用同一个状态，即使本轮成员变化但数量不变。
        row.setTag(R.id.ext_conversation_stack, stack)
        if (old?.leader === stack?.leader && old?.count == stack?.count &&
            old?.expanded == stack?.expanded) return
        if (stack?.leader === row || old?.leader === row) {
            if (!row.isRemoved && row.entryAdapter != null) {
                row.privateLayout?.updateExpandButtons(row.isExpandable)
                row.requestLayout()
                row.invalidate()
            }
        }
    }

    companion object {
        private fun protectedRow(row: ExpandableNotificationRow): Boolean =
            row.isOnKeyguard || row.isPinned || row.isHeadsUp || row.isHeadsUpAnimatingAway ||
                row.isChildInGroup || row.isSummaryWithChildren || row.isExpandAnimationRunning ||
                row.showingPulsing() || row.areGutsExposed() || row.isUserSwipingToExpandRow ||
                row.showingLayout !== row.privateLayout || row.showingLayout?.activeRemoteInputText != null

        private fun stack(row: ExpandableNotificationRow?) =
            row?.getTag(R.id.ext_conversation_stack) as? Stack

        @JvmStatic
        fun isLeader(row: ExpandableNotificationRow?): Boolean =
            row != null && stack(row)?.leader === row && !row.isOnKeyguard &&
                !row.isPinned && !row.isHeadsUp && !row.isChildInGroup &&
                row.showingLayout === row.privateLayout

        @JvmStatic
        fun isOpen(row: ExpandableNotificationRow) = stack(row)?.expanded == true

        fun collapsedCount(row: ExpandableNotificationRow): Int =
            if (isLeader(row) && !isOpen(row)) stack(row)?.count ?: 0 else 0

        @JvmStatic
        fun setOpen(row: ExpandableNotificationRow, open: Boolean, byUser: Boolean) {
            val group = stack(row) ?: return
            if (group.leader !== row || group.expanded == open) return
            group.expanded = open
            if (byUser) NotificationGroupStackDrawer.animateEdge(row, open, group.count)
            row.privateLayout.updateExpandButtons(row.isExpandable)
            row.invalidate()
            row.notifyHeightChanged(byUser, "ConversationStacks")
        }

        /** 只覆盖私有布局的按钮；退组时归还原生未读数。 */
        @JvmStatic
        fun bindButton(row: ExpandableNotificationRow, wrapper: NotificationViewWrapper?) {
            val button = wrapper?.expandButton as? NotificationExpandButton ?: return
            val group = stack(row)
            if (group != null && isLeader(row)) {
                val count = if (group.expanded) 0 else group.count
                button.setNumber(count)
                val signature = if (group.expanded) -group.count else group.count
                if (button.getTag(R.id.ext_conversation_count) != signature) {
                    button.setTag(R.id.ext_conversation_count, signature)
                    button.setExpanded(group.expanded)
                    button.contentDescription = row.context.getString(
                        if (group.expanded) R.string.ext_notif_collapse_thread
                        else R.string.ext_notif_expand_thread, group.count
                    )
                }
            } else if (button.getTag(R.id.ext_conversation_count) != null) {
                button.setTag(R.id.ext_conversation_count, null)
                button.setNumber(row.entryAdapter?.sbn?.notification?.extras
                    ?.getInt(Notification.EXTRA_CONVERSATION_UNREAD_MESSAGE_COUNT) ?: 0)
                button.setExpanded(row.isExpanded)
            }
        }

        private fun anchor(view: ExpandableView): ExpandableNotificationRow? {
            val row = view as? ExpandableNotificationRow ?: return null
            val original = row.getTag(R.id.ext_island_source) as? ExpandableNotificationRow
            if (original != null && !original.isRemoved && original.parent === row.parent &&
                original.visibility != View.GONE && !protectedRow(row)) return original
            val group = stack(row) ?: return null
            val leader = group.leader
            if (group.expanded || leader === row || leader.parent !== row.parent ||
                leader.visibility == View.GONE || leader.isRemoved || protectedRow(row) ||
                !isLeader(leader)) return null
            return leader
        }

        @JvmStatic fun isHidden(view: ExpandableView) = anchor(view) != null

        /** 与原生组共用高度、位移和淡入淡出动画。收起时回到首张卡片下沿。 */
        @JvmStatic
        fun fold(view: ExpandableView): Boolean {
            val leader = anchor(view) ?: return false
            val state = view.viewState ?: return false
            state.hidden = true
            state.height = 0
            state.scaleX = 1f
            state.scaleY = 1f
            state.setAlpha(0f, "conversation stack")
            state.setYTranslation(leader.translationY + leader.actualHeight, "conversation stack")
            return true
        }
    }
}
