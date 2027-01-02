/*
 * Copyright (C) 2026 f19t
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.ext.notification

import android.content.res.Configuration
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import com.android.internal.R.id
import com.android.internal.widget.ImageFloatingTextView
import com.android.systemui.res.R
import com.android.systemui.statusbar.notification.row.ExpandableNotificationRow
import com.android.systemui.statusbar.notification.row.wrapper.NotificationDecoratedCustomViewWrapper
import kotlin.math.roundToInt

/** 仅在标准 RemoteViews 绑定时执行，保留原生的消息布局、头像徽标、时间更新和点击目标。 */
object ShadeTemplate {
    private val medium = Typeface.create(Typeface.DEFAULT, 500, false)

    /** 收起的标准卡片正文最多两行，还可能多一行验证码，高度不能按系统的一行来限制。 */
    @JvmStatic
    fun wraps(contracted: View?): Boolean =
        contracted?.tag == "base" && !NotificationDecoratedCustomViewWrapper.hasCustomView(contracted)

    @JvmStatic
    fun apply(root: View) {
        val tag = root.tag
        if (tag != "base" && tag != "big" && tag != "bigText" && tag != "bigPicture" &&
            tag != "messaging" && tag != "conversation" && tag != "inbox") return
        val context = root.context
        val ink = NotificationStyle.textColor(context)
        val detail = NotificationStyle.secondaryTextColor(context)
        val density = root.resources.displayMetrics.density
        fun dp(value: Int) = (value * density).roundToInt()
        fun style(view: TextView?, size: Float, color: Int, title: Boolean = false) {
            if (view == null) return
            view.setTextSize(TypedValue.COMPLEX_UNIT_SP, size)
            view.setTextColor(color)
            if (title) view.typeface = medium
        }

        style(root.findViewById(id.title), 15f, ink, true)
        style(root.findViewById(id.alt_title), 15f, ink, true)
        style(root.findViewById(id.text), 14f, ink)
        if (tag == "base") root.findViewById<TextView>(id.text)?.maxLines = 2
        style(root.findViewById(id.big_text), 14f, ink)
        if (tag == "messaging" || tag == "conversation") {
            styleMessages(root.findViewById<ViewGroup>(id.notification_messaging), ink)
        }
        val line = root.findViewById<ViewGroup>(id.notification_top_line) ?: return
        style(line.findViewById(id.app_name_text), 12f, detail)
        style(line.findViewById(id.header_text), 12f, detail)
        val time = line.findViewById<TextView>(id.time)
        style(time, 12f, NotificationStyle.timeColor(context))
        time?.fontFeatureSettings = "tnum"
        if (time != null && line.getTag(R.id.ext_notification_time_layout) == null) {
            line.setTag(R.id.ext_notification_time_layout, true)
            line.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> alignTime(line, time) }
        }

        // 标题、时间和应用名之间只靠间距分开，不显示“•”
        for (key in intArrayOf(id.app_name_text_divider, id.header_text_secondary_divider,
            id.header_text_divider, id.time_divider)) line.findViewById<View>(key)?.alpha = 0f
        root.findViewById<View>(id.right_icon)?.background = GradientDrawable().apply {
            cornerRadius = 12 * density
            setColor(0)
        }
        inlineTitle(root, line)

        // 各种边距由系统资源覆盖统一改过，这里只处理窄屏、横屏和大字号。
        val nativeInset = root.resources.getDimensionPixelSize(
            com.android.internal.R.dimen.notification_2025_content_margin_start
        )
        val conversation = tag == "conversation"
        val compact = root.resources.configuration.run {
            fontScale > 1.25f || screenWidthDp < 360 ||
                orientation == Configuration.ORIENTATION_LANDSCAPE
        }
        val inset = if (!conversation && compact) dp(56) else nativeInset
        for (key in intArrayOf(id.notification_headerless_view_row, id.notification_top_line,
            id.notification_main_column, id.notification_messaging,
            id.notification_material_reply_container, id.smart_reply_container)) {
            val target = root.findViewById<View>(key) ?: continue
            val params = target.layoutParams as? ViewGroup.MarginLayoutParams ?: continue
            if (params.marginStart == nativeInset) {
                params.marginStart = inset
                target.layoutParams = params
            }
        }
        if (line.paddingStart == nativeInset) {
            line.setPaddingRelative(inset, line.paddingTop, line.paddingEnd, line.paddingBottom)
        }
        if (!conversation && compact) {
            for (key in intArrayOf(id.icon, id.left_icon)) {
                val icon = root.findViewById<View>(key) ?: continue
                val lp = icon.layoutParams as? ViewGroup.MarginLayoutParams ?: continue
                if (lp.width != root.resources.getDimensionPixelSize(
                        com.android.internal.R.dimen.notification_2025_icon_circle_size)) continue
                lp.width = dp(32)
                lp.height = lp.width
                lp.marginStart = dp(12)
                icon.layoutParams = lp
            }
        }
    }

    private fun styleMessages(parent: ViewGroup?, color: Int) {
        if (parent == null) return
        for (i in 0 until parent.childCount) {
            val child = parent.getChildAt(i)
            if (child is ViewGroup) styleMessages(child, color)
            else if (child is TextView && child.id == id.message_text) {
                child.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                child.setTextColor(color)
            }
        }
    }

    private fun alignTime(line: ViewGroup, time: TextView) {
        if (time.visibility != View.VISIBLE || time.width <= 0) return
        // 工作资料、安全提示、最近响铃等徽标必须留下。测量仍由 NotificationTopLineView 完成。
        val index = line.indexOfChild(time)
        if (index < 0) return
        val rtl = line.layoutDirection == View.LAYOUT_DIRECTION_RTL
        var bound = if (rtl) line.paddingLeft else line.width - line.paddingRight
        for (i in index + 1 until line.childCount) {
            val child = line.getChildAt(i)
            if (child.visibility != View.VISIBLE || child.width == 0) continue
            val gap = (4 * line.resources.displayMetrics.density).roundToInt()
            bound = if (rtl) child.right + gap else child.left - gap
            break
        }
        val offset = if (rtl) (bound - time.left).coerceAtMost(0)
            else (bound - time.right).coerceAtLeast(0)
        time.offsetLeftAndRight(offset)
    }

    /**
     * 展开后标题留在第一行，不再先显示一行应用名。
     *
     * 收起和展开时标题在同一个位置，卡片只是往下长。标题一行放不下时保持系统的排版，不截断。
     */
    private fun inlineTitle(root: View, line: ViewGroup) {
        val header = root.findViewById<View>(id.notification_header) ?: return
        val density = root.resources.displayMetrics.density
        // 展开箭头不显示，原来由它撑开的右边距要补上
        (line.layoutParams as? ViewGroup.MarginLayoutParams)?.let {
            it.marginEnd = (EDGE_DP * density).roundToInt()
            line.layoutParams = it
        }
        val title = root.findViewById<TextView>(id.title) ?: return
        val inline = line.findViewById<TextView>(id.alt_title) ?: return
        val column = root.findViewById<View>(id.notification_main_column) ?: return
        if (title.visibility != View.VISIBLE || title.text.isNullOrEmpty() ||
            inline.visibility == View.VISIBLE || header.isAncestorOf(title)) return
        val config = root.resources.configuration
        val image = root.findViewById<View>(id.right_icon)
        val hasImage = image?.visibility == View.VISIBLE
        val screen = if (config.orientation == Configuration.ORIENTATION_LANDSCAPE)
            config.screenWidthDp / 2 else config.screenWidthDp
        var room = screen - 2 * CARD_MARGIN_DP - TEXT_START_DP - EDGE_DP - TIME_DP * config.fontScale
        if (hasImage) room -= image!!.layoutParams.width / density + IMAGE_GAP_DP
        if (title.paint.measureText(title.text, 0, title.text.length) > room * density) return

        inline.text = title.text
        inline.visibility = View.VISIBLE
        title.visibility = View.GONE
        for (key in intArrayOf(id.app_name_text, id.app_name_text_divider, id.header_text_divider,
            id.header_text_secondary_divider)) line.findViewById<View>(key)?.visibility = View.GONE
        val body = listOf(id.text, id.big_text).firstNotNullOfOrNull { key ->
            root.findViewById<TextView>(key)?.takeIf { it.visibility == View.VISIBLE }
        }
        // 正文第一行挨着缩略图，要让开
        if (hasImage) (body as? ImageFloatingTextView)?.setNumIndentLines(1)
        val lp = column.layoutParams as? ViewGroup.MarginLayoutParams ?: return
        val above = (body?.layoutParams as? ViewGroup.MarginLayoutParams)?.topMargin ?: 0
        lp.topMargin = ((EDGE_DP + 2) * density).roundToInt() + inline.lineHeight - above
        column.layoutParams = lp
    }

    private fun View.isAncestorOf(view: View): Boolean {
        var parent = view.parent
        while (parent is View) {
            if (parent === this) return true
            parent = parent.parent
        }
        return false
    }

    /** 右下角显示数量时，正文不能压到它。 */
    internal fun reserveCount(row: ExpandableNotificationRow) {
        val root = row.privateLayout?.contractedChild ?: return
        val target = when (root.tag) {
            "base" -> root.findViewById<View>(id.text)
            "messaging", "conversation" -> root.findViewById(id.notification_messaging)
            else -> null
        } ?: return
        val saved = target.getTag(R.id.ext_count_padding) as? Int
        val reserve = ConversationStacks.badgeCount(row) > 1
        if (!reserve && saved == null) return
        val base = saved ?: target.paddingEnd.also { target.setTag(R.id.ext_count_padding, it) }
        val end = if (reserve) base + (COUNT_ROOM_DP * root.resources.displayMetrics.density).roundToInt()
            else base
        if (target.paddingEnd != end) {
            target.setPaddingRelative(target.paddingStart, target.paddingTop, end, target.paddingBottom)
        }
        if (!reserve) target.setTag(R.id.ext_count_padding, null)
    }

    private const val CARD_MARGIN_DP = 16
    private const val EDGE_DP = 14
    private const val TEXT_START_DP = 62
    private const val TIME_DP = 72
    private const val IMAGE_GAP_DP = 12
    private const val COUNT_ROOM_DP = 34
}
