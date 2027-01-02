/*
 * Copyright (C) 2026 f19t
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.ext.notification

import android.app.ActivityManager
import android.app.Notification
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.PersistableBundle
import android.os.UserHandle
import android.text.SpannableString
import android.text.Spanned
import android.text.TextPaint
import android.text.TextUtils
import android.text.style.CharacterStyle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import com.android.internal.R.id
import com.android.systemui.ext.notification.NotificationPolicy.Kind
import com.android.systemui.ext.ui.ExtHaptics
import com.android.systemui.res.R
import com.android.systemui.statusbar.notification.row.ExpandableNotificationRow
import com.android.systemui.statusbar.notification.row.wrapper.NotificationDecoratedCustomViewWrapper
import kotlin.math.roundToInt

/** Only the private, standard collapsed template gets an accessory. No rewritten RemoteViews. */
object ShadeDetails {
    private class Emphasis(val accent: Int) : CharacterStyle() {
        override fun updateDrawState(paint: TextPaint) {
            paint.color = accent
            paint.isFakeBoldText = true
        }
    }

    private fun emphasize(view: TextView?, value: String?) {
        if (view == null) return
        val text = view.text
        val old = (text as? Spanned)?.getSpans(0, text.length, Emphasis::class.java)
        val index = if (value == null) -1 else text.indexOf(value)
        if (index < 0 && old.isNullOrEmpty()) return
        val styled = SpannableString(text)
        old?.forEach { styled.removeSpan(it) }
        if (index >= 0 && value != null) {
            styled.setSpan(Emphasis(NotificationStyle.accentColor(view.context)), index,
                index + value.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        view.text = styled
    }

    @JvmStatic
    fun bind(row: ExpandableNotificationRow) {
        ShadeTemplate.reserveCount(row)
        val root = row.privateLayout?.contractedChild ?: return
        if (root.tag != "base" || NotificationDecoratedCustomViewWrapper.hasCustomView(root)) return
        val body = root.findViewById<TextView>(id.text) ?: return
        val title = root.findViewById<TextView>(id.title)
        val holder = body.parent as? FrameLayout ?: return
        val codeRow = root.findViewById<CodeRow>(R.id.ext_detail_code)
        codeRow?.hide()
        body.maxLines = 2
        val previous = holder.findViewById<TextView>(R.id.ext_detail_chip)
        if (previous != null) {
            previous.visibility = View.GONE
            previous.setOnClickListener(null)
            previous.text = null
            previous.contentDescription = null
            val end = body.getTag(R.id.ext_detail_padding) as? Int ?: 0
            if (body.getTag(R.id.ext_count_padding) == null) body.setPaddingRelative(body.paddingStart, body.paddingTop, end, body.paddingBottom)
        }
        val sbn = row.entryAdapter?.sbn ?: return
        val n = sbn.notification
        val heading = if (title?.visibility == View.VISIBLE) title.text.take(160) else ""
        val text = heading.toString() + " " +
            if (body.visibility == View.VISIBLE) body.text.take(320) else ""
        val timer = n.extras.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER)
        val max = n.extras.getInt(Notification.EXTRA_PROGRESS_MAX)
        val detail = if (row.isOnKeyguard || sbn.packageName == "org.f19t.island") null
            else NotificationPolicy.detail(text, timer, max > 0)
        emphasize(body, detail?.value)
        emphasize(title, detail?.value)
        if (detail == null || body.visibility != View.VISIBLE || n.isGroupSummary) return

        val ctx = row.context
        val code = detail.kind == Kind.OTP || detail.kind == Kind.PICKUP
        if (code) {
            bindCode(row, root, holder, body, codeRow, detail)
            return
        }
        if (ConversationStacks.badgeCount(row) > 1 ||
            root.findViewById<View>(id.right_icon)?.visibility == View.VISIBLE) return
        if (n.flags and Notification.FLAG_PROMOTED_ONGOING != 0) return
        val label = when (detail.kind) {
            Kind.OTP, Kind.PICKUP -> return
            Kind.RIDE -> ctx.getString(R.string.ext_ride)
            Kind.DELIVERY -> ctx.getString(R.string.ext_delivery)
            Kind.TIMER -> {
                root.findViewById<TextView>(id.chronometer)?.fontFeatureSettings = "tnum"
                if (!n.extras.getBoolean(Notification.EXTRA_CHRONOMETER_COUNT_DOWN)) return
                ctx.getString(R.string.ext_timer)
            }
            Kind.DOWNLOAD -> {
                if (max <= 0 || detail.value != null ||
                    n.extras.getBoolean(Notification.EXTRA_PROGRESS_INDETERMINATE)) return
                val progress = n.extras.getInt(Notification.EXTRA_PROGRESS).coerceIn(0, max)
                "${progress * 100L / max}%"
            }
        }
        val dp = ctx.resources.displayMetrics.density
        val chip = previous ?: TextView(ctx).apply {
            setId(R.id.ext_detail_chip)
            // A failed width check must not leave an empty pill in the RemoteViews hierarchy.
            visibility = View.GONE
            textSize = 12f
            fontFeatureSettings = "tnum"
            gravity = Gravity.CENTER
            setSingleLine()
            minWidth = (48 * dp).toInt()
            minHeight = (30 * dp).toInt()
            val pad = (9 * dp).toInt()
            setPadding(pad, 0, pad, 0)
            setTextColor(NotificationStyle.accentColor(ctx))
            val pill = GradientDrawable().apply {
                cornerRadius = 24 * dp
                setColor(NotificationStyle.glassFillColor(ctx))
            }
            background = RippleDrawable(ColorStateList.valueOf(NotificationStyle.fillPressedColor(ctx)), pill, null)
            holder.addView(this, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT,
                Gravity.END or Gravity.CENTER_VERTICAL))
            body.setTag(R.id.ext_detail_padding, body.paddingEnd)
        }
        val reserve = maxOf(chip.minWidth, chip.paint.measureText(label).toInt() +
            chip.paddingStart + chip.paddingEnd) + (8 * dp).toInt()
        // Avoid pushing the code itself off-screen on narrow split panes and large type.
        val config = root.resources.configuration
        val paneWidth = if (config.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE)
            config.screenWidthDp / 2 else config.screenWidthDp
        val usable = if (holder.width > 0) holder.width else ((paneWidth - 124) * dp).toInt()
        if (usable - reserve < maxOf(96 * dp, body.paint.measureText(detail.value.orEmpty()))) return
        chip.text = label
        chip.visibility = View.VISIBLE
        body.setPaddingRelative(body.paddingStart, body.paddingTop, reserve, body.paddingBottom)
    }

    /** 验证码和取件码单独一行大号显示，右侧是“复制”。 */
    private fun bindCode(
        row: ExpandableNotificationRow,
        root: View,
        holder: View,
        body: TextView,
        existing: CodeRow?,
        detail: NotificationPolicy.Detail,
    ) {
        val sbn = row.entryAdapter?.sbn ?: return
        if (AppTiles.userId(sbn) != ActivityManager.getCurrentUser()) return
        val value = detail.value ?: return
        val column = holder.parent as? LinearLayout ?: return
        val line = existing ?: CodeRow(row.context).also {
            it.id = R.id.ext_detail_code
            column.addView(it, column.indexOfChild(holder) + 1, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
        // 号码已经单独一行，正文只留一行说明
        body.maxLines = 1
        val label = row.context.getString(
            if (detail.kind == Kind.OTP) R.string.ext_copy_otp else R.string.ext_copy_pickup
        )
        line.reserveCount(ConversationStacks.badgeCount(row) > 1)
        line.show(value, label) {
            if (!ShadeActions.valid(row, sbn) || row.privateLayout?.contractedChild !== root ||
                AppTiles.userId(sbn) != ActivityManager.getCurrentUser()) return@show
            val data = ClipData.newPlainText(null, value)
            data.description.extras = PersistableBundle().apply {
                putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
            }
            row.context.createContextAsUser(UserHandle.of(AppTiles.userId(sbn)), 0)
                .getSystemService(ClipboardManager::class.java)?.setPrimaryClip(data)
            ExtHaptics.click(line)
        }
    }

    private class CodeRow(context: Context) : LinearLayout(context) {
        private val dp = resources.displayMetrics.density
        private val number = TextView(context).apply {
            textSize = 22f
            typeface = Typeface.create(Typeface.DEFAULT, 600, false)
            fontFeatureSettings = "tnum"
            letterSpacing = 0.02f
            includeFontPadding = false
            setSingleLine()
            ellipsize = TextUtils.TruncateAt.END
            setTextColor(NotificationStyle.textColor(context))
        }
        private val copy = TextView(context).apply {
            textSize = 13f
            typeface = Typeface.create(Typeface.DEFAULT, 500, false)
            setText(R.string.ext_copy)
            gravity = Gravity.CENTER
            setSingleLine()
            minHeight = (30 * dp).roundToInt()
            val pad = (14 * dp).roundToInt()
            setPadding(pad, 0, pad, 0)
            setTextColor(NotificationStyle.textColor(context))
            fun pill(color: Int) = GradientDrawable().apply {
                cornerRadius = 15 * dp
                setColor(color)
            }
            background = RippleDrawable(ColorStateList.valueOf(NotificationStyle.fillPressedColor(context)),
                pill(NotificationStyle.glassFillColor(context)), pill(-1))
        }

        init {
            gravity = Gravity.CENTER_VERTICAL
            addView(number, LayoutParams(0, WRAP_CONTENT, 1f))
            addView(copy, LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
            hide()
        }

        /** 右下角有数量时，“复制”往里让开。 */
        fun reserveCount(shown: Boolean) {
            val end = ((if (shown) 48 else 14) * dp).roundToInt()
            setPaddingRelative(0, (2 * dp).roundToInt(), end, (4 * dp).roundToInt())
        }

        fun show(value: String, label: String, onCopy: () -> Unit) {
            // 六位数字中间空开，方便照着念
            number.text = if (value.length == 6 && value.all { it.isDigit() })
                "${value.take(3)} ${value.drop(3)}" else value
            number.contentDescription = value
            copy.contentDescription = label
            copy.setOnClickListener { onCopy() }
            visibility = View.VISIBLE
        }

        fun hide() {
            visibility = View.GONE
            number.text = null
            number.contentDescription = null
            copy.setOnClickListener(null)
        }
    }
}
