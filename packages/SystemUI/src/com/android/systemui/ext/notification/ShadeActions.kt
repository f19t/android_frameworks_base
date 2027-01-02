/*
 * Copyright (C) 2026 f19t
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.ext.notification

import android.app.KeyguardManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.StatusBarManager
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.service.notification.StatusBarNotification
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.android.systemui.ext.ui.ExtHaptics
import com.android.systemui.res.R
import com.android.systemui.statusbar.notification.row.ExpandableNotificationRow
import com.android.wm.shell.ext.freeform.ExtFreeformBridge
import java.util.concurrent.Executor

object ShadeActions {
    private var current: PopupWindow? = null
    internal var worker: Executor? = null
    /** 静音卡片里的一行。真正的通知行不显示，菜单要贴着这一行弹出。 */
    private var anchor: View? = null

    /** 从静音卡片里长按某一行。菜单内容和普通卡片一样，只是位置跟着这一行。 */
    internal fun showFrom(view: View, row: ExpandableNotificationRow) {
        anchor = view
        try {
            row.showShadeActions(row.width / 2, 0, true)
        } finally {
            anchor = null
        }
    }

    fun close() {
        current?.dismiss()
    }

    internal fun panel(context: Context, horizontal: Boolean): LinearLayout =
        LinearLayout(context).apply {
            val dp = resources.displayMetrics.density
            val pad = (6 * dp).toInt()
            orientation = if (horizontal) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(pad, pad, pad, pad)
            background = GradientDrawable().apply {
                cornerRadius = 24 * dp
                setColor(NotificationStyle.opaqueCardColor(context))
                setStroke(NotificationStyle.cardStrokeWidthPx(context), NotificationStyle.cardStrokeColor(context))
            }
        }

    internal fun button(context: Context, label: Int, accent: Boolean = false) =
        button(context, context.getText(label), accent)

    internal fun button(context: Context, label: CharSequence, accent: Boolean = false) =
        TextView(context).apply {
            val dp = resources.displayMetrics.density
            text = label
            setTextColor(if (accent) NotificationStyle.accentColor(context) else NotificationStyle.textColor(context))
            textSize = 15f
            gravity = Gravity.CENTER
            minHeight = (48 * dp).toInt()
            val pad = (18 * dp).toInt()
            setPadding(pad, 0, pad, 0)
            isFocusable = true
            background = RippleDrawable(ColorStateList.valueOf(NotificationStyle.fillPressedColor(context)),
                null, GradientDrawable().apply { cornerRadius = 18 * dp })
        }

    @JvmStatic
    fun available(row: ExpandableNotificationRow): Boolean =
        row.isAttachedToWindow && !row.isRemoved && !row.isOnKeyguard && !row.isPinned &&
            !row.isHeadsUp && !row.showingPulsing() && !row.areGutsExposed() &&
            row.showingLayout === row.privateLayout &&
            row.privateLayout.activeRemoteInputText == null && row.entryAdapter?.sbn != null &&
            row.context.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == false

    internal fun valid(row: ExpandableNotificationRow, sbn: StatusBarNotification): Boolean =
        available(row) && row.entryAdapter?.sbn === sbn && ShadeOrganizer.entry(sbn.key)?.sbn === sbn &&
            row.context.getSystemService(KeyguardManager::class.java)?.isDeviceLocked(
                // 系统通知可能发给所有用户，编号是 -1，直接传进去会抛异常，SystemUI 随之重启
                AppTiles.userId(sbn)
            ) == false

    @JvmStatic
    fun show(row: ExpandableNotificationRow, longPress: Boolean, manage: Runnable): Boolean {
        val sbn = row.entryAdapter?.sbn ?: return false
        val entry = ShadeOrganizer.entry(sbn.key) ?: return false
        if (!valid(row, sbn)) return false
        close()
        val from = anchor
        if (longPress && from == null) {
            // 叠着的分组长按是散开，单张卡片长按先展开，菜单排在展开后的卡片下面
            if (ConversationStacks.openOnTap(row)) return true
            CardExpansion.toggle(row, true)
        }
        val ctx = row.context
        val dp = ctx.resources.displayMetrics.density
        val content = panel(ctx, false)
        val scroll = ScrollView(ctx).apply {
            minimumWidth = (192 * dp).toInt()
            addView(content)
        }
        val popup = PopupWindow(scroll, WRAP_CONTENT, WRAP_CONTENT, true).apply {
            isOutsideTouchable = true
            elevation = 12 * dp
            setBackgroundDrawable(android.graphics.drawable.ColorDrawable(0))
            animationStyle = 0
        }
        fun action(label: CharSequence, perform: () -> Unit) {
            content.addView(button(ctx, label).apply {
                setOnClickListener {
                    popup.dismiss()
                    if (valid(row, sbn)) {
                        ExtHaptics.click(row)
                        perform()
                    }
                }
            })
        }
        fun action(label: Int, perform: () -> Unit) = action(ctx.getText(label), perform)
        // 静音卡片里的一行放不下按钮，通知自带的操作放到菜单最前面
        if (from != null) {
            val actions = row.privateLayout.expandedChild
                ?.findViewById<ViewGroup>(com.android.internal.R.id.actions)
            for (i in 0 until (actions?.childCount ?: 0)) {
                val source = actions?.getChildAt(i) as? TextView ?: continue
                if (source.visibility != View.VISIBLE || !source.hasOnClickListeners() ||
                    source.text.isNullOrBlank() ||
                    source.getTag(com.android.internal.R.id.remote_input_tag) != null) continue
                action(source.text) { source.performClick() }
            }
        }
        val pinned = ShadeOrganizer.isPinned(entry.key)
        if (longPress && (pinned || ShadeOrganizer.canPin(entry))) {
            action(if (pinned) R.string.ext_unpin else R.string.ext_pin) {
                ShadeOrganizer.togglePin(entry)
            }
        }
        if (longPress && ShadeOrganizer.canMove(entry) && ShadeOrganizer.matches(entry, true)) {
            val other = ShadeOrganizer.isOther(entry)
            action(if (other) R.string.ext_move_alert else R.string.ext_move_other) {
                ShadeOrganizer.move(entry, !other)
            }
        }
        val intent = sbn.notification.contentIntent
        if (intent?.isActivity == true && ExtFreeformBridge.isEnabled() &&
            sbn.user.identifier == android.app.ActivityManager.getCurrentUser() && intent.creatorUserHandle == sbn.user) {
            action(R.string.ext_window) {
                ExtFreeformBridge.openPendingIntentInFreeform(intent)
                ctx.getSystemService(StatusBarManager::class.java)?.collapsePanels()
            }
        }
        val channel = entry.channel
        if (channel != null && worker != null && channel.importance >= NotificationManager.IMPORTANCE_DEFAULT &&
            !channel.isImportanceLockedByCriticalDeviceFunction && !entry.isBundled &&
            !row.isSummaryWithChildren && entry.isBlockable) {
            action(R.string.ext_mute) {
                if (entry.channel?.id != channel.id || !entry.isBlockable) return@action
                row.entryAdapter?.onImportanceChanged()
                mute(ctx, sbn, channel)
            }
        }
        action(R.string.ext_manage) { manage.run() }
        val listener = object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) {}
            override fun onViewDetachedFromWindow(v: View) = popup.dismiss()
        }
        popup.setOnDismissListener {
            row.removeOnAttachStateChangeListener(listener)
            if (current === popup) current = null
        }
        return try {
            // Row measurement includes the fully expanded content. Anchor to actualHeight instead.
            val pos = IntArray(2)
            val target = from ?: row
            val height = from?.height ?: CardExpansion.targetHeight(row)
            target.getLocationInWindow(pos)
            val gap = (8 * dp).toInt()
            val frame = android.graphics.Rect()
            row.getWindowVisibleDisplayFrame(frame)
            val top = frame.top + gap
            val bottom = minOf(frame.bottom, row.rootView.height) - gap
            val maxHeight = bottom - top
            val maxWidth = minOf(target.width - gap * 2, (310 * dp).toInt())
            if (maxWidth <= 0 || maxHeight <= 0) return false
            scroll.measure(View.MeasureSpec.makeMeasureSpec(maxWidth, View.MeasureSpec.AT_MOST),
                View.MeasureSpec.makeMeasureSpec(maxHeight, View.MeasureSpec.AT_MOST))
            popup.width = scroll.measuredWidth
            popup.height = scroll.measuredHeight
            val below = pos[1] + height + gap
            val above = pos[1] - gap - popup.height
            val under = below + popup.height <= bottom ||
                (above < top && bottom - below > pos[1] - top)
            val y = (if (under) below else above).coerceIn(top, maxOf(top, bottom - popup.height))
            val rtl = row.layoutDirection == View.LAYOUT_DIRECTION_RTL
            val x = pos[0] + if (rtl) gap else target.width - popup.width - gap
            popup.showAtLocation(row, Gravity.TOP or Gravity.LEFT, x, y)
            if (!longPress) ExtHaptics.click(row)
            reveal(scroll, if (under) -gap else gap)
            row.addOnAttachStateChangeListener(listener)
            current = popup
            true
        } catch (_: android.view.WindowManager.BadTokenException) {
            false
        }
    }

    internal fun reveal(view: View, offset: Int) {
        if (!android.animation.ValueAnimator.areAnimatorsEnabled()) return
        view.alpha = 0f
        view.translationY = offset.toFloat()
        view.scaleX = 0.97f
        view.scaleY = 0.97f
        view.animate().alpha(1f).translationY(0f).scaleX(1f).scaleY(1f)
            .setInterpolator(android.view.animation.DecelerateInterpolator(1.5f))
            .setDuration(185L).start()
    }

    private fun mute(ctx: Context, sbn: StatusBarNotification, channel: NotificationChannel) {
        worker?.execute {
            val ok = runCatching {
                val nm = NotificationManager.getService()
                val live = nm.getNotificationChannelForPackage(
                    sbn.packageName, sbn.uid, channel.id, channel.conversationId, false
                ) ?: return@runCatching false
                if (live.importance < NotificationManager.IMPORTANCE_DEFAULT ||
                    live.isImportanceLockedByCriticalDeviceFunction) return@runCatching false
                live.importance = NotificationManager.IMPORTANCE_LOW
                live.lockFields(NotificationChannel.USER_LOCKED_IMPORTANCE)
                nm.updateNotificationChannelForPackage(sbn.packageName, sbn.uid, live)
                true
            }.getOrDefault(false)
            ctx.mainExecutor.execute {
                Toast.makeText(ctx, if (ok) R.string.ext_muted else R.string.ext_mute_failed, Toast.LENGTH_SHORT).show()
            }
        }
    }
}
