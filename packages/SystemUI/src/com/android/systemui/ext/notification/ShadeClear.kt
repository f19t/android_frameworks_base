/*
 * Copyright (C) 2026 f19t
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.ext.notification

import android.service.notification.StatusBarNotification
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.accessibility.AccessibilityManager
import android.widget.PopupWindow
import android.widget.TextView
import com.android.systemui.res.R
import com.android.systemui.statusbar.notification.collection.NotificationEntry
import com.android.systemui.statusbar.notification.collection.listbuilder.pluggable.NotifFilter
import com.android.systemui.statusbar.notification.row.ExpandableNotificationRow
import java.util.function.Consumer

/** Defer server dismissal. The original entries stay alive, so Undo never reposts a notification. */
object ShadeClear {
    private class Item(val sbn: StatusBarNotification, val delay: Long) {
        // Ranking can update the override group key in place, even with the same SBN.
        private val group = sbn.groupKey
        fun matches(entry: NotificationEntry) =
            sbn === entry.sbn && group == entry.sbn.groupKey && eligible(entry)
    }
    private var pending = emptyMap<String, Item>()
    private var undo: PopupWindow? = null

    val filter = object : NotifFilter("PendingClear") {
        override fun shouldFilterOut(entry: NotificationEntry, now: Long) =
            pending[entry.key]?.matches(entry) == true
    }

    private fun eligible(entry: NotificationEntry) =
        !entry.isCanceled && !entry.isRowDismissed && !entry.isBubble && !entry.sbn.isOngoing &&
            entry.sbn.isClearable && !ShadeOrganizer.isPinned(entry.key)

    @JvmStatic
    fun delay(view: View): Long {
        val sbn = (view as? ExpandableNotificationRow)?.entryAdapter?.sbn ?: return 0L
        return pending[sbn.key]?.takeIf { it.sbn === sbn }?.delay ?: 0L
    }

    private var finish: Runnable? = null

    @JvmStatic fun finishOnClose() {
        val action = finish ?: return
        // Closing the shade may happen inside a list render. Defer collection mutations.
        undo?.contentView?.post { if (finish === action) action.run() }
    }

    fun cancel() {
        undo?.dismiss()
    }

    private fun snapshot(rows: List<ExpandableNotificationRow>): Map<String, Item> {
        val items = linkedMapOf<String, Item>()
        val entries = rows.mapNotNull { row ->
            val sbn = row.entryAdapter?.sbn ?: return@mapNotNull null
            ShadeOrganizer.entry(sbn.key)?.takeIf { it.sbn === sbn && eligible(it) }
        }
        // 拆开的分组，汇总通知不在列表里，要一起清除
        for (entry in ConversationStacks.withSummaries(entries)) {
            if (eligible(entry)) items[entry.key] = Item(entry.sbn, minOf(6, items.size) * 18L)
        }
        // Avoid showing a whole group disappearing and then coming back if one member is protected.
        val allowed = targets(items).mapTo(hashSetOf()) { it.key }
        items.keys.retainAll(allowed)
        return items
    }

    private fun targets(items: Map<String, Item>) =
        confirmedClear(ShadeOrganizer.all(), { if (it.sbn.isGroup) it.sbn.groupKey else null }) {
            items[it.key]?.matches(it) == true
        }

    /** The lockscreen uses native swipe animations without the undo popup. Check updates there too. */
    @JvmStatic
    fun afterAnimation(rows: MutableList<ExpandableNotificationRow>, done: Runnable): Runnable {
        val items = snapshot(rows)
        return Runnable {
            val allowed = targets(items).associateBy { it.key }
            rows.removeAll { row ->
                val sbn = row.entryAdapter?.sbn
                val skip = sbn == null || allowed[sbn.key]?.sbn !== sbn
                if (skip && !row.isRemoved) {
                    row.resetTranslation()
                    row.setContentAlpha(1f)
                }
                skip
            }
            done.run()
        }
    }

    @JvmStatic
    fun stage(host: View, rows: List<ExpandableNotificationRow>, commit: Consumer<List<NotificationEntry>>) {
        if (undo != null || !host.isAttachedToWindow) return
        val items = snapshot(rows)
        if (items.isEmpty()) return
        val ctx = host.context
        val dp = host.resources.displayMetrics.density
        val config = host.resources.configuration
        val horizontal = config.fontScale < 1.5f && config.screenWidthDp >= 340
        val panel = ShadeActions.panel(ctx, horizontal)
        val popup = PopupWindow(panel, WRAP_CONTENT, WRAP_CONTENT, false).apply {
            elevation = 12 * dp
            animationStyle = 0
        }
        panel.addView(TextView(ctx).apply {
            val count = items.values.count { !it.sbn.notification.isGroupSummary }
            text = ctx.getString(R.string.ext_cleared, count.coerceAtLeast(1))
            setTextColor(NotificationStyle.textColor(ctx))
            textSize = 14f
            val pad = (14 * dp).toInt()
            setPaddingRelative(pad, if (horizontal) 0 else pad, if (horizontal) 0 else pad, 0)
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        })
        panel.addView(ShadeActions.button(ctx, R.string.ext_undo, true).apply {
            setOnClickListener { popup.dismiss() }
        })
        val timeout = Runnable {
            if (undo !== popup) return@Runnable
            val targets = targets(items)
            popup.dismiss()
            if (targets.isNotEmpty()) commit.accept(targets)
        }
        val handler = host.handler ?: return
        val listener = object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) {}
            override fun onViewDetachedFromWindow(v: View) = popup.dismiss()
        }
        popup.setOnDismissListener {
            handler.removeCallbacks(timeout)
            host.removeOnAttachStateChangeListener(listener)
            finish = null
            undo = null
            pending = emptyMap()
            filter.invalidateList("End pending clear")
        }
        try {
            popup.showAtLocation(host, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL, 0, (86 * dp).toInt())
        } catch (_: android.view.WindowManager.BadTokenException) {
            return
        }
        ShadeActions.reveal(panel, (12 * dp).toInt())
        host.addOnAttachStateChangeListener(listener)
        finish = timeout
        undo = popup
        pending = items
        filter.invalidateList("Begin pending clear")
        val duration = ctx.getSystemService(AccessibilityManager::class.java)?.getRecommendedTimeoutMillis(
            4500, AccessibilityManager.FLAG_CONTENT_TEXT or AccessibilityManager.FLAG_CONTENT_CONTROLS
        ) ?: 4500
        handler.postDelayed(timeout, duration.toLong())
    }
}
