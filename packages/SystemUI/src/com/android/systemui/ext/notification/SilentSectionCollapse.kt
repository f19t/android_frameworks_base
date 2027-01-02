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

import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.LinearLayout
import com.android.systemui.res.R
import com.android.systemui.statusbar.notification.row.ExpandableNotificationRow
import com.android.systemui.statusbar.notification.row.ExpandableView
import com.android.systemui.statusbar.notification.stack.AmbientState
import com.android.systemui.statusbar.notification.stack.BUCKET_SILENT
import com.android.systemui.statusbar.notification.stack.SectionHeaderView
import java.lang.ref.WeakReference

/**
 * 把静音通知和其他通知收进各自分区标题里的一张 [FoldCard]。
 *
 * 分区里的通知行始终不参与排版，展开后也由 [FoldCard] 显示，所以展开和收起只有一张卡片的高度在变。
 * 锁屏上不收纳，恢复系统原来的标题。
 */
object SilentSectionCollapse {
    private class Section(val other: Boolean) {
        var open = false
        var slot: WeakReference<Slot>? = null
    }

    /** 装进标题视图里的卡片，以及标题原来的样子。 */
    private class Slot(val header: SectionHeaderView, val content: ViewGroup, var card: FoldCard) {
        var active = false
        var clearVisible = false
        private val height = header.layoutParams?.height ?: WRAP_CONTENT
        private val padding =
            intArrayOf(header.paddingLeft, header.paddingTop, header.paddingRight, header.paddingBottom)
        private val gravity = (content.layoutParams as? FrameLayout.LayoutParams)?.gravity ?: Gravity.BOTTOM

        fun show() {
            if (active) return
            active = true
            clearVisible = header.findViewById<View>(R.id.btn_clear_all)?.visibility == View.VISIBLE
            card.setClearable(clearVisible)
            for (i in 0 until content.childCount) {
                val child = content.getChildAt(i)
                child.visibility = if (child === card) View.VISIBLE else View.GONE
            }
            header.setPadding(0, 0, 0, 0)
            resize(WRAP_CONTENT, Gravity.TOP)
        }

        fun hide() {
            if (!active) return
            active = false
            for (i in 0 until content.childCount) {
                val child = content.getChildAt(i)
                child.visibility =
                    if (child === card || (child.id == R.id.btn_clear_all && !clearVisible)) View.GONE
                    else View.VISIBLE
            }
            header.setPadding(padding[0], padding[1], padding[2], padding[3])
            resize(height, gravity)
        }

        private fun resize(height: Int, gravity: Int) {
            header.layoutParams?.let {
                it.height = height
                header.layoutParams = it
            }
            (content.layoutParams as? FrameLayout.LayoutParams)?.let {
                it.gravity = gravity
                content.layoutParams = it
            }
        }
    }

    private val silentSection = Section(false)
    private val otherSection = Section(true)

    // 每一帧复用，只在主线程访问，用完就清空
    private val rows = ArrayList<ExpandableNotificationRow>()
    private val items = ArrayList<ExpandableNotificationRow>()

    @JvmStatic
    fun resetOnShadeClosed() {
        ShadeActions.close()
        for (section in arrayOf(silentSection, otherSection)) {
            section.open = false
            section.slot?.get()?.card?.setOpen(false, animate = false)
        }
    }

    @JvmStatic
    fun markSilentHeader(view: SectionHeaderView?) {
        view?.setTag(R.id.ext_silent_header_tag, true)
    }

    private fun slotOf(view: View): Slot? = view.getTag(R.id.ext_fold_card) as? Slot

    /** 卡片当前的高度。没有收纳时返回 0，标题用自己原来的高度。 */
    @JvmStatic
    fun heightOf(view: View): Int = slotOf(view)?.takeIf { it.active }?.card?.currentHeight ?: 0

    /** 收纳卡片自己处理左右滑动，列表不能抢走手势。 */
    @JvmStatic
    fun handlesSwipe(view: View?): Boolean = view != null && slotOf(view)?.active == true

    /** 卡片显示时，系统的清除按钮不显示，是否可清除转告卡片里的“清除”。 */
    @JvmStatic
    fun deferClearButton(view: View, enabled: Boolean): Boolean {
        val slot = slotOf(view)?.takeIf { it.active } ?: return false
        slot.clearVisible = enabled
        slot.card.setClearable(enabled)
        return true
    }

    @JvmStatic
    fun processVisibleChildren(
        hostView: ViewGroup,
        visibleChildren: MutableList<ExpandableView>,
        ambientState: AmbientState,
    ) {
        val other = visibleChildren.firstOrNull { it.getTag(R.id.ext_other_header) == true }
        val silent = visibleChildren.firstOrNull { it.getTag(R.id.ext_silent_header_tag) == true }
        if (other is SectionHeaderView) {
            update(hostView, visibleChildren, ambientState, other, otherSection)
        }
        if (silent is SectionHeaderView) {
            update(hostView, visibleChildren, ambientState, silent, silentSection)
        }
    }

    private fun update(
        host: ViewGroup,
        children: MutableList<ExpandableView>,
        ambient: AmbientState,
        header: SectionHeaderView,
        section: Section,
    ) {
        if (ambient.isOnKeyguard) {
            slotOf(header)?.hide()
            return
        }
        // 从列表取，不从可见的行取：合并成一组的对话只有第一条可见，卡片里要逐条列出
        for (i in 0 until host.childCount) {
            val child = host.getChildAt(i)
            if (child is ExpandableNotificationRow && belongs(child, section.other)) rows.add(child)
        }
        if (rows.isEmpty()) {
            slotOf(header)?.hide()
            return
        }
        // 一次整理完，逐个删除在通知很多时会变慢
        var kept = 0
        for (i in children.indices) {
            val child = children[i]
            if (child is ExpandableNotificationRow && belongs(child, section.other)) continue
            if (i != kept) children[kept] = child
            kept++
        }
        while (children.size > kept) children.removeAt(children.lastIndex)

        for (i in rows.indices) {
            val row = rows[i]
            val nested = if (row.isSummaryWithChildren) row.attachedChildren else null
            if (nested.isNullOrEmpty()) collect(row)
            else for (k in nested.indices) collect(nested[k])
        }
        val slot = ensureSlot(header, section)
        if (slot != null) {
            slot.show()
            slot.card.bind(items, section.open)
            for (i in rows.indices) {
                val row = rows[i]
                row.viewState?.apply {
                    hidden = true
                    scaleX = 1f
                    scaleY = 1f
                    setAlpha(0f, "fold section")
                    // 打开应用的动画从通知行的位置开始，所以停在卡片里对应的那一行
                    height = slot.card.rowHeight
                    setYTranslation(header.translationY + slot.card.topOf(row), "fold section")
                }
            }
        }
        rows.clear()
        items.clear()
    }

    private fun collect(row: ExpandableNotificationRow) {
        if (row.entryAdapter?.sbn != null) items.add(row)
    }

    private fun ensureSlot(header: SectionHeaderView, section: Section): Slot? {
        val existing = slotOf(header)
        if (existing != null && !existing.card.isStale()) return existing
        val content = header.findViewById<ViewGroup>(R.id.content) ?: return null
        val card = FoldCard(header, section.other) { toggle(section) }
        card.setOpen(section.open, animate = false)
        if (existing != null) {
            content.removeView(existing.card)
            existing.card = card
            card.setClearable(existing.clearVisible)
        }
        content.addView(card, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        val slot = existing ?: Slot(header, content, card)
        header.setTag(R.id.ext_fold_card, slot)
        section.slot = WeakReference(slot)
        return slot
    }

    private fun toggle(section: Section) {
        section.open = !section.open
        section.slot?.get()?.card?.setOpen(section.open, animate = true)
    }

    /** 这一行是否已经收进卡片。计算能放下多少条通知时用，必须与 [processVisibleChildren] 一致。 */
    fun hidden(view: ExpandableView, hasOther: Boolean, hasSilent: Boolean): Boolean =
        view is ExpandableNotificationRow &&
            ((hasOther && belongs(view, true)) || (hasSilent && belongs(view, false)))

    private fun belongs(view: ExpandableNotificationRow, other: Boolean): Boolean {
        val adapter = view.entryAdapter ?: return false
        val matches = if (other) adapter.isInOtherSection else adapter.sectionBucket == BUCKET_SILENT
        if (!matches) return false
        return view.visibility != View.GONE && !view.isPinned && !view.isHeadsUp &&
            !view.isHeadsUpAnimatingAway && !view.showingPulsing() && !view.areGutsExposed() &&
            view.showingLayout?.activeRemoteInputText == null
    }
}
