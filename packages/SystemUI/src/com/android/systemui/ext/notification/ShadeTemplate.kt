/*
 * Copyright (C) 2026 f19t
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.ext.notification

import android.graphics.Typeface
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import com.android.internal.R.id
import com.android.systemui.res.R
import kotlin.math.roundToInt

/** 仅在标准 RemoteViews 绑定时执行，保留原生的消息布局、头像徽标、时间更新和点击目标。 */
object ShadeTemplate {
    private val medium = Typeface.create(Typeface.DEFAULT, 500, false)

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
        style(root.findViewById(id.big_text), 14f, ink)
        if (tag == "messaging" || tag == "conversation") {
            styleMessages(root.findViewById<ViewGroup>(id.notification_messaging), ink)
        }
        val line = root.findViewById<ViewGroup>(id.notification_top_line) ?: return
        style(line.findViewById(id.app_name_text), 12f, detail)
        style(line.findViewById(id.header_text), 12f, detail)
        val time = line.findViewById<TextView>(id.time)
        style(time, 12f, detail)
        time?.fontFeatureSettings = "tnum"
        if (time != null && line.getTag(R.id.ext_notification_time_layout) == null) {
            line.setTag(R.id.ext_notification_time_layout, true)
            line.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> alignTime(line, time) }
        }

        // 只收紧原生 72dp 的起始栏。自适应缩进、带图片的特殊模板保持原值。
        val nativeInset = root.resources.getDimensionPixelSize(
            com.android.internal.R.dimen.notification_2025_content_margin_start
        )
        val conversation = tag == "conversation"
        val compact = root.resources.configuration.run {
            fontScale > 1.25f || screenWidthDp < 360 ||
                orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
        }
        val inset = dp(if (conversation) 68 else if (compact) 56 else 62)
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
        if (!conversation) {
            for (key in intArrayOf(id.icon, id.left_icon)) {
                val icon = root.findViewById<View>(key) ?: continue
                val lp = icon.layoutParams as? ViewGroup.MarginLayoutParams ?: continue
                if (lp.width != root.resources.getDimensionPixelSize(
                        com.android.internal.R.dimen.notification_2025_icon_circle_size)) continue
                lp.width = dp(if (compact) 32 else 36)
                lp.height = lp.width
                lp.marginStart = dp(if (compact) 12 else 14)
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
        val divider = line.findViewById<View>(id.time_divider)
        if (divider != null) divider.alpha = if (kotlin.math.abs(offset) >
            6 * line.resources.displayMetrics.density) 0f else 1f
    }
}
