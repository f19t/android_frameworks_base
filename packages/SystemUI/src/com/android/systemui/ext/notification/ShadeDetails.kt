/*
 * Copyright (C) 2026 f19t
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.ext.notification

import android.app.Notification
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.PersistableBundle
import android.text.SpannableString
import android.text.Spanned
import android.text.TextPaint
import android.text.style.CharacterStyle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.TextView
import com.android.internal.R.id
import com.android.systemui.ext.notification.NotificationPolicy.Kind
import com.android.systemui.ext.ui.ExtHaptics
import com.android.systemui.res.R
import com.android.systemui.statusbar.notification.row.ExpandableNotificationRow
import com.android.systemui.statusbar.notification.row.wrapper.NotificationDecoratedCustomViewWrapper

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
        val root = row.privateLayout?.contractedChild ?: return
        if (root.tag != "base" || NotificationDecoratedCustomViewWrapper.hasCustomView(root)) return
        val body = root.findViewById<TextView>(id.text) ?: return
        val title = root.findViewById<TextView>(id.title)
        val holder = body.parent as? FrameLayout ?: return
        val previous = holder.findViewById<TextView>(R.id.ext_detail_chip)
        if (previous != null) {
            previous.visibility = View.GONE
            previous.setOnClickListener(null)
            previous.text = null
            previous.contentDescription = null
            val end = body.getTag(R.id.ext_detail_padding) as? Int ?: 0
            body.setPaddingRelative(body.paddingStart, body.paddingTop, end, body.paddingBottom)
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
        if (detail == null || body.visibility != View.VISIBLE || n.isGroupSummary ||
            root.findViewById<View>(id.right_icon)?.visibility == View.VISIBLE) return

        val ctx = row.context
        val code = detail.kind == Kind.OTP || detail.kind == Kind.PICKUP
        if (code && sbn.user.identifier != android.app.ActivityManager.getCurrentUser()) return
        if (!code && n.flags and Notification.FLAG_PROMOTED_ONGOING != 0) return
        val label = when (detail.kind) {
            Kind.OTP, Kind.PICKUP -> ctx.getString(R.string.ext_copy)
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
        chip.isClickable = code
        chip.isFocusable = code
        body.setPaddingRelative(body.paddingStart, body.paddingTop, reserve, body.paddingBottom)
        if (!code) return
        val value = detail.value ?: return
        chip.contentDescription = ctx.getString(if (detail.kind == Kind.OTP) R.string.ext_copy_otp
            else R.string.ext_copy_pickup)
        chip.setOnClickListener {
            if (!ShadeActions.valid(row, sbn) || row.privateLayout?.contractedChild !== root ||
                sbn.user.identifier != android.app.ActivityManager.getCurrentUser()) return@setOnClickListener
            val data = ClipData.newPlainText(null, value)
            data.description.extras = PersistableBundle().apply {
                putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
            }
            ctx.createContextAsUser(sbn.user, 0)
                .getSystemService(ClipboardManager::class.java)?.setPrimaryClip(data)
            ExtHaptics.click(chip)
        }
    }
}
