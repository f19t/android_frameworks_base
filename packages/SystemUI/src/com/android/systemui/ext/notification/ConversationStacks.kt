/*
 * Copyright (C) 2026 f19t
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.ext.notification

import android.app.Notification
import android.app.NotificationManager
import android.graphics.Canvas
import android.graphics.Path
import android.view.View
import com.android.systemui.ext.ui.ExtHaptics
import com.android.systemui.res.R
import com.android.systemui.statusbar.notification.collection.GroupEntry
import com.android.systemui.statusbar.notification.collection.NotificationEntry
import com.android.systemui.statusbar.notification.collection.PipelineEntry
import com.android.systemui.statusbar.notification.collection.render.NodeController
import com.android.systemui.statusbar.notification.row.ExpandableNotificationRow
import com.android.systemui.statusbar.notification.row.ExpandableView
import com.android.systemui.statusbar.notification.stack.BUCKET_ALERTING
import com.android.systemui.statusbar.notification.stack.BUCKET_PEOPLE
import com.android.systemui.statusbar.notification.stack.BUCKET_PRIORITY_PEOPLE
import com.android.systemui.statusbar.notification.stack.BUCKET_SILENT
import java.util.function.Consumer
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * 同一应用的分组、同一会话的多条消息，叠成一摞整张的卡片，点一下散开。
 *
 * 解锁后，提醒和会话里的系统分组在这里拆开，每条都按独立的通知交给列表，汇总通知不显示；锁屏、静音和
 * 系统自动归类的包仍按系统原来的方式处理。只在管线提交新列表时分组，不在每一帧解析通知。
 *
 * 散开时后面的卡片不参与排版，由 [place] 按弹簧进度逐帧摆放，它们占的高度算在第一张卡片后面的间距里
 * （[gapAfter]）。停稳后才交还给列表，两边算出的位置相同，所以不会跳。
 */
class ConversationStacks {
    private class Stack(
        val leader: ExpandableNotificationRow,
        /** 从新到旧，第一条就是 [leader]。只有一条通知但里面有多条消息时，也只有它自己。 */
        val members: List<ExpandableNotificationRow>,
        val count: Int,
    ) {
        var open = false
        var title: StackTitle? = null
        val motion = FoldMotion(0f, onChange = { frame() }, onSettled = { frame() })
        val several get() = members.size > 1
        val progress get() = motion.value
        /** 没有停稳在散开的位置，后面的卡片由 [place] 摆放。 */
        val folding get() = several && (motion.isRunning || motion.value != 1f)

        private fun frame() {
            for (member in members) member.invalidate()
            leader.notifyHeightChanged(false /* needsAnimation */, "ConversationStacks")
        }

        fun settle(open: Boolean) {
            this.open = open
            motion.set(if (open) 1f else 0f)
        }
    }

    private val mirrors = mutableListOf<ExpandableNotificationRow>()
    private var bound = emptyMap<ExpandableNotificationRow, Stack>()
    private val titles = mutableMapOf<String, StackTitle>()

    fun arrange(entries: List<PipelineEntry>, unlocked: Boolean): List<PipelineEntry> {
        mirrors.forEach { it.setTag(R.id.ext_island_source, null) }
        mirrors.clear()
        val next = mutableMapOf<ExpandableNotificationRow, Stack>()
        val flat = if (unlocked) flatten(entries, next) else entries
        val candidates = mutableListOf<ThreadItem>()
        if (unlocked) flat.forEachIndexed { index, entry ->
            if (entry is NotificationEntry && entry.sbn.packageName == "org.f19t.island" &&
                bindMirror(flat, entry)) return@forEachIndexed
            val bucket = entry.section?.bucket
            if (entry is NotificationEntry && entry.row !in next &&
                (bucket == BUCKET_PEOPLE || bucket == BUCKET_PRIORITY_PEOPLE)) {
                candidate(entry, index, next)?.let(candidates::add)
            }
        }
        val groups = ConversationPlan.group(candidates)
        if (groups.isEmpty() && next.isEmpty() && bound.isEmpty()) return flat
        val taken = BooleanArray(flat.size)
        val ordered = ArrayList<PipelineEntry>(flat.size)
        for (index in flat.indices) {
            if (taken[index]) continue
            val members = groups[index]
            if (members == null) {
                ordered.add(flat[index])
                continue
            }
            // 候选行已在同一主线程、同一轮渲染中验证过。
            stack(members.map { requireNotNull((flat[it] as NotificationEntry).row) }, next)
            for (i in members) {
                ordered.add(flat[i])
                taken[i] = true
            }
        }
        // 更新一轮完成后解除旧关联，包括转入原生分组、静音、锁屏以及被移除的行。
        for (row in bound.keys) if (row !in next) bind(row, null)
        for ((row, stack) in next) bind(row, stack)
        bound = next
        return ordered
    }

    /** 散开后显示在这一摞最上面的标题。没有叠着多张卡片时返回 null。 */
    fun titleFor(entry: PipelineEntry): NodeController? {
        val row = (entry as? NotificationEntry)?.row ?: return null
        val stack = bound[row]?.takeIf { it.leader === row && it.several } ?: return null
        val key = titleKey(entry)
        val title = titles[key]?.takeIf { !it.isStale() } ?: StackTitle(row.context).also { titles[key] = it }
        title.bind(
            row,
            onFold = { toggle(row) },
            onClear = { clear(row) },
        )
        stack.title = title
        return title.node
    }

    /** 列表建好之后调用，丢掉不再用到的标题。 */
    fun trimTitles() {
        if (titles.isEmpty()) return
        val used = bound.values.mapNotNullTo(HashSet()) { it.title }
        titles.values.retainAll(used)
    }

    private fun titleKey(entry: NotificationEntry) =
        (entry.parent as? GroupEntry)?.takeIf { it !== GroupEntry.ROOT_ENTRY }?.key
            // 要和 ThreadKey 一样区分分区，两摞共用一个标题视图会让列表抛出重复节点异常
            ?: with(entry.sbn) {
                "${entry.sectionIndex}:${user.identifier}:$packageName:${entry.channel?.id}:${notification.shortcutId}"
            }

    /** 把提醒和会话里的系统分组拆成一条条通知。 */
    private fun flatten(
        entries: List<PipelineEntry>,
        next: MutableMap<ExpandableNotificationRow, Stack>,
    ): List<PipelineEntry> {
        if (entries.none { it is GroupEntry }) return entries
        val flat = ArrayList<PipelineEntry>(entries.size + 8)
        for (entry in entries) {
            val children = (entry as? GroupEntry)?.takeIf { splits(it) }?.children
            if (children == null) {
                flat.add(entry)
                continue
            }
            val sorted = children.sortedByDescending { it.sbn.postTime }
            flat.addAll(sorted)
            if (sorted.size > 1) stack(sorted.map { it.row }, next)
        }
        return flat
    }

    private fun splits(group: GroupEntry): Boolean {
        val section = group.section ?: return false
        when (section.bucket) {
            BUCKET_ALERTING, BUCKET_PEOPLE, BUCKET_PRIORITY_PEOPLE -> {}
            else -> return false
        }
        // 汇总通知正在横幅里显示或者打开应用时，不能中途换成另外几行
        val summary = group.summary?.row ?: return false
        if (summary.isPinned || summary.isHeadsUpAnimatingAway || summary.isExpandAnimationRunning ||
            summary.areGutsExposed()) return false
        return group.children.isNotEmpty() && group.children.all {
            val row = it.row
            // 子通知数量很多时，系统会释放靠后几条的内容，这时只能用原来的分组
            row != null && !it.sbn.isOngoing && it.section != null &&
                row.privateLayout?.contractedChild != null && !row.isExpandAnimationRunning
        }
    }

    private fun stack(
        rows: List<ExpandableNotificationRow>,
        next: MutableMap<ExpandableNotificationRow, Stack>,
    ) {
        val previous = rows.firstNotNullOfOrNull { row -> bound[row]?.takeIf { it.several } }
        val same = previous != null && previous.leader === rows.first() && previous.members == rows
        val stack =
            if (same) requireNotNull(previous)
            else Stack(rows.first(), rows, rows.size).apply { settle(previous?.open == true) }
        rows.forEach { next[it] = stack }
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
                it.section?.bucket != BUCKET_SILENT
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
        val contracted = row.privateLayout?.contractedChild ?: return null
        if (contracted.tag != "conversation" && contracted.tag != "messaging") return null
        val busy = protectedRow(row) || entry.isRowDismissed
        // 应用也常用同一个通知 ID 更新整段对话。只取当前消息数组，不额外解析历史记录。
        if (!busy) {
            val extras = n.extras
            val count = ConversationPlan.previewCount(
                extras.getInt(Notification.EXTRA_CONVERSATION_UNREAD_MESSAGE_COUNT),
                extras.getParcelableArray(Notification.EXTRA_MESSAGES, android.os.Bundle::class.java)
                    ?.size ?: 0,
            )
            if (count > 1) {
                next[row] = bound[row]?.takeIf { !it.several && it.count == count }
                    ?: Stack(row, listOf(row), count)
            }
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
        if (old === stack) return
        row.setTag(R.id.ext_conversation_stack, stack)
        if (old != null && old.several) {
            old.motion.set(old.progress)
            row.setContentAlpha(1f)
            row.scaleX = 1f
        }
        if (!row.isRemoved && row.entryAdapter != null) {
            // 正文要给右下角的数量让位
            ShadeDetails.bind(row)
            row.requestLayout()
            row.invalidate()
        }
    }

    companion object {
        /** 后面露出的每一层往下的距离，以及两侧缩进。 */
        internal const val LAYER_DROP_DP = 7f
        internal const val LAYER_INSET_DP = 12f
        private const val MAX_LAYERS = 2

        private val path = Path()

        /** 由列表提供，一次清除多条通知，会带上拆开后不显示的汇总通知。 */
        @JvmStatic
        var dismisser: Consumer<List<NotificationEntry>>? = null

        private fun protectedRow(row: ExpandableNotificationRow): Boolean =
            row.isOnKeyguard || row.isPinned || row.isHeadsUp || row.isHeadsUpAnimatingAway ||
                row.isChildInGroup || row.isSummaryWithChildren || row.isExpandAnimationRunning ||
                row.showingPulsing() || row.areGutsExposed() ||
                (row.isUserSwipingToExpandRow && !CardExpansion.isRunning(row)) ||
                row.showingLayout !== row.privateLayout || row.showingLayout?.activeRemoteInputText != null

        private fun stack(row: ExpandableNotificationRow?) =
            row?.getTag(R.id.ext_conversation_stack) as? Stack

        /** 一摞里的第一张，且现在可以按一摞显示。 */
        private fun leading(row: ExpandableNotificationRow): Stack? =
            stack(row)?.takeIf {
                it.leader === row && it.several && !row.isOnKeyguard && !row.isPinned &&
                    !row.isHeadsUp && !row.isChildInGroup && row.showingLayout === row.privateLayout
            }

        /** 正叠在一起，点一下应该散开而不是打开应用。 */
        @JvmStatic
        fun isFolded(row: ExpandableNotificationRow?): Boolean =
            row != null && leading(row)?.open == false

        @JvmStatic
        fun isStack(row: ExpandableNotificationRow): Boolean = leading(row) != null

        /** 点叠着的卡片时散开。返回 false 时按普通卡片打开应用。 */
        @JvmStatic
        fun openOnTap(row: ExpandableNotificationRow): Boolean {
            if (!isFolded(row)) return false
            toggle(row)
            return true
        }

        @JvmStatic
        fun toggle(row: ExpandableNotificationRow) {
            val group = stack(row)?.takeIf { it.several } ?: return
            // 叠着时第一张始终是紧凑的样子，正文跟着一起收起。要在改变状态之前判断它是不是展开的
            if (group.open) CardExpansion.toggle(group.leader, false)
            group.open = !group.open
            ExtHaptics.toggle(row, group.open)
            group.motion.to(
                if (group.open) 1f else 0f,
                if (group.open) FoldSpring.OPEN else FoldSpring.CLOSE,
            )
        }

        /** 合上面板后回到叠着的样子。 */
        @JvmStatic
        fun reset(row: ExpandableNotificationRow) {
            val group = stack(row)?.takeIf { it.leader === row && it.several } ?: return
            if (!group.open && !group.motion.isRunning) return
            group.settle(false)
            for (member in group.members) member.setContentAlpha(1f)
            row.notifyHeightChanged(false /* needsAnimation */, "ConversationStacks.reset")
        }

        /** 右下角数量胶囊的数字和透明度都从这里取，数字为 0 时不显示。 */
        internal fun badgeCount(row: ExpandableNotificationRow): Int {
            val group = stack(row) ?: return 0
            if (group.leader !== row || row.isOnKeyguard || row.isPinned || row.isHeadsUp ||
                row.isChildInGroup || row.showingLayout !== row.privateLayout) return 0
            return group.count
        }

        internal fun badgeAlpha(row: ExpandableNotificationRow): Float {
            val group = stack(row) ?: return 0f
            if (group.several) return 1f - ramp(0f, 0.4f, group.progress)
            // 展开后消息都能看到，数量随卡片长高淡出
            val grown = row.actualHeight - row.collapsedHeight
            return 1f - (grown / (24 * row.resources.displayMetrics.density)).coerceIn(0f, 1f)
        }

        /** 叠着停稳时，后面要画出几层卡边。 */
        internal fun restingLayers(row: ExpandableNotificationRow): Int {
            val group = leading(row) ?: return 0
            return if (group.motion.isRunning || group.progress > 0f) 0
            else min(group.members.size - 1, MAX_LAYERS)
        }

        /** 第一张卡片后面要多留的高度：叠着时是露出的卡边，散开途中是已经展开的那部分。 */
        internal fun gapAfter(row: ExpandableNotificationRow): Int {
            val group = leading(row)?.takeIf { it.folding } ?: return 0
            val dp = row.resources.displayMetrics.density
            val layers = min(group.members.size - 1, MAX_LAYERS) * LAYER_DROP_DP * dp
            val space = cardSpacing(row)
            var open = 0f
            for (i in 1 until group.members.size) open += group.members[i].intrinsicHeight + space
            return mix(layers, open, group.progress).roundToInt().coerceAtLeast(0)
        }

        private fun cardSpacing(row: ExpandableNotificationRow) =
            row.resources.getDimensionPixelSize(R.dimen.notification_divider_height)

        /** 标题占的高度，随散开的进度长高。 */
        internal fun titleHeight(title: StackTitle): Int {
            val group = title.owner?.let { leading(it) } ?: return 1
            return (title.fullHeight * group.progress).roundToInt().coerceAtLeast(1)
        }

        /** 列表固定在每个视图后面留一段间距，标题还没长好时按进度扣掉，否则第一帧会跳一下。 */
        internal fun gapAfterTitle(title: StackTitle): Int {
            val row = title.owner ?: return 0
            val group = leading(row) ?: return 0
            val space = cardSpacing(row)
            val wanted = (title.fullHeight + space) * group.progress
            return (wanted - titleHeight(title) - space).roundToInt()
        }

        private fun mirrorSource(view: ExpandableView): ExpandableNotificationRow? {
            val row = view as? ExpandableNotificationRow ?: return null
            val original = row.getTag(R.id.ext_island_source) as? ExpandableNotificationRow ?: return null
            return original.takeIf {
                !it.isRemoved && it.parent === row.parent && it.visibility != View.GONE && !protectedRow(row)
            }
        }

        /** 叠在 [view] 前面的那一摞。不需要收起时返回 null。 */
        private fun foldingStack(view: ExpandableView): Stack? {
            val row = view as? ExpandableNotificationRow ?: return null
            val group = stack(row)?.takeIf { it.folding } ?: return null
            val leader = group.leader
            if (leader === row || leader.parent !== row.parent || leader.visibility == View.GONE ||
                leader.isRemoved || protectedRow(row) || leading(leader) == null) return null
            return group
        }

        private fun titleHidden(title: StackTitle): Boolean {
            val group = title.owner?.let { leading(it) } ?: return true
            return !group.open && !group.motion.isRunning && group.progress <= 0f
        }

        /** 不参与列表排版的视图。计算高度和排版必须用同一个判断。 */
        @JvmStatic
        fun isHidden(view: ExpandableView): Boolean =
            if (view is StackTitle) titleHidden(view)
            else mirrorSource(view) != null || foldingStack(view) != null

        /** 排版之前调用。返回 true 时列表跳过这个视图，位置由 [place] 决定。 */
        @JvmStatic
        fun fold(view: ExpandableView): Boolean {
            if (!isHidden(view)) {
                restore(view)
                return false
            }
            val state = view.viewState ?: return false
            val anchor: View = mirrorSource(view) ?: foldingStack(view)?.leader ?: view
            state.hidden = true
            state.height = 0
            state.scaleX = 1f
            state.scaleY = 1f
            state.setAlpha(0f, "card stack")
            if (anchor is ExpandableView && anchor !== view) {
                state.setYTranslation(anchor.translationY + anchor.actualHeight, "card stack")
            }
            return true
        }

        /** 散开停稳之后，把途中改过的内容透明度还原。 */
        private fun restore(view: ExpandableView) {
            val row = view as? ExpandableNotificationRow ?: return
            if (row.getTag(R.id.ext_stack_flying) == null) return
            row.setTag(R.id.ext_stack_flying, null)
            row.viewState?.apply {
                scaleX = 1f
                setZTranslation(0f)
            }
            row.setContentAlpha(1f)
            row.invalidate()
        }

        /**
         * 所有卡片排好之后，摆放正在散开或收起的后几张。
         *
         * 叠着停稳时它们不显示，露出的卡边由 [NotificationGroupStackDrawer] 画。
         */
        internal fun place(visible: List<ExpandableView>) {
            for (i in visible.indices) {
                val view = visible[i]
                if (view is StackTitle) {
                    view.show(ramp(0.72f, 1f, stack(view.owner)?.progress ?: 0f))
                    continue
                }
                val leader = view as? ExpandableNotificationRow ?: continue
                val group = leading(leader)?.takeIf { it.folding } ?: continue
                if (!group.motion.isRunning && group.progress <= 0f) continue
                place(group, leader)
            }
        }

        private fun place(group: Stack, leader: ExpandableNotificationRow) {
            val top = leader.viewState ?: return
            val dp = leader.resources.displayMetrics.density
            val v = group.progress
            val within = v.coerceIn(0f, 1f)
            val width = leader.width.toFloat()
            if (width <= 0f) return
            val bottom = top.yTranslation + top.height
            val space = cardSpacing(leader)
            var target = bottom + space
            for (i in 1 until group.members.size) {
                val row = group.members[i]
                val height = row.intrinsicHeight
                val openTop = target
                target += height + space
                val state = row.viewState ?: continue
                if (foldingStack(row) !== group) continue
                val layer = min(i, MAX_LAYERS)
                val startHeight = min(top.height, height)
                val startTop = bottom + layer * LAYER_DROP_DP * dp - startHeight
                state.hidden = false
                state.location = top.location
                state.hideSensitive = top.hideSensitive
                state.inShelf = false
                state.clipTopAmount = 0
                state.height = mix(startHeight.toFloat(), height.toFloat(), v).roundToInt().coerceAtLeast(1)
                state.setYTranslation(mix(startTop, openTop, v), "card stack")
                // 后面的卡片先画，被前一张盖住的部分在 clipUnder 里挖掉
                state.setZTranslation(-i * 0.01f * dp)
                state.scaleX = mix(1f - 2 * layer * LAYER_INSET_DP * dp / width, 1f, within)
                val shade = if (i == 1) 0.85f else if (i == 2) 0.62f else 0f
                state.setAlpha(mix(shade, 1f, within) * top.alpha, "card stack")
                row.setTag(R.id.ext_stack_flying, true)
                row.setContentAlpha(ramp(0.62f, 0.95f, v))
            }
        }

        /**
         * 卡片是半透明的，飞行途中要把被前一张盖住的部分挖掉，否则两张叠着的地方颜色会变深。
         *
         * 在这一行画内容之前调用，只影响它自己。
         */
        @JvmStatic
        fun clipUnder(canvas: Canvas, row: ExpandableNotificationRow) {
            if (row.getTag(R.id.ext_stack_flying) == null) return
            val group = stack(row)?.takeIf { it.folding } ?: return
            val index = group.members.indexOf(row)
            if (index < 1) return
            cutOut(canvas, row, group.members[index - 1])
            if (index > 1) cutOut(canvas, row, group.leader)
        }

        private fun cutOut(
            canvas: Canvas,
            row: ExpandableNotificationRow,
            front: ExpandableNotificationRow,
        ) {
            val offset = front.translationY - row.translationY
            val bottom = offset + front.actualHeight
            if (bottom <= 0f || row.scaleX <= 0f) return
            val half = row.width / 2f
            val reach = half * front.scaleX / row.scaleX
            val radius = NotificationStyle.CARD_RADIUS_DP * row.resources.displayMetrics.density
            path.rewind()
            path.addRoundRect(half - reach, offset, half + reach, bottom, radius, radius, Path.Direction.CW)
            canvas.clipOutPath(path)
        }

        /** 叠着整摞清除时，第一张由系统移除，这里返回其余要一起清除的通知。 */
        @JvmStatic
        fun foldedRest(row: ExpandableNotificationRow): List<NotificationEntry> {
            val group = leading(row)?.takeIf { !it.open } ?: return emptyList()
            return group.members.drop(1).mapNotNull { clearable(it) }
        }

        private fun clearable(row: ExpandableNotificationRow): NotificationEntry? {
            val sbn = row.entryAdapter?.sbn ?: return null
            return ShadeOrganizer.entry(sbn.key)?.takeIf {
                it.sbn === sbn && it.isClearable && !it.sbn.isOngoing && !ShadeOrganizer.isPinned(it.key)
            }
        }

        private fun clear(row: ExpandableNotificationRow) {
            val group = stack(row) ?: return
            ExtHaptics.click(row)
            val targets = group.members.mapNotNull { clearable(it) }
            if (targets.isNotEmpty()) dismisser?.accept(targets)
        }

        /**
         * 分组拆开后，汇总通知不在列表里。它的内容全部清除时要一起清除，否则会单独冒出来。
         */
        @JvmStatic
        fun withSummaries(entries: List<NotificationEntry>): List<NotificationEntry> {
            var result: MutableList<NotificationEntry>? = null
            val keys = entries.mapTo(HashSet()) { it.key }
            for (entry in entries) {
                val group = entry.parent as? GroupEntry ?: continue
                if (group === GroupEntry.ROOT_ENTRY) continue
                val summary = group.summary ?: continue
                if (summary === entry || summary.key in keys || !summary.isClearable) continue
                if (group.children.any { it.key !in keys && !it.isRowDismissed }) continue
                keys.add(summary.key)
                (result ?: entries.toMutableList().also { result = it }).add(summary)
            }
            return result ?: entries
        }
    }
}
