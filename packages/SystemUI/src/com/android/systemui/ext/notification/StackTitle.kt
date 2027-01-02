/*
 * Copyright (C) 2026 f19t
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.ext.notification

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import com.android.systemui.res.R
import com.android.systemui.statusbar.notification.collection.render.NodeController
import com.android.systemui.statusbar.notification.row.ExpandableNotificationRow
import com.android.systemui.statusbar.notification.row.StackScrollerDecorView
import kotlin.math.roundToInt

/** 一摞卡片散开后最上面的一行：应用名、“收起”和清除。叠着时高度为 0。 */
@SuppressLint("ViewConstructor")
internal class StackTitle(context: Context) : StackScrollerDecorView(context, null) {
    /** 列表按 [NodeController] 增删视图，这里没有子节点。 */
    val node: NodeController =
        object : NodeController {
            override val nodeLabel = "card stack title"
            override val view: View = this@StackTitle

            override fun offerToKeepInParentForAnimation() = false

            override fun removeFromParentIfKeptForAnimation() = false

            override fun resetKeepInParentForAnimation() {}
        }

    /** 这一摞的第一张卡片。 */
    var owner: ExpandableNotificationRow? = null
        private set

    private val dp = resources.displayMetrics.density
    private val fontScale = resources.configuration.fontScale
    private val night = NotificationStyle.isNight(context)
    val fullHeight = (maxOf(32f, 12f + 20f * fontScale) * dp).roundToInt()

    private val name = text(15f, 600)
    private val fold = text(13f, 500).apply { setText(R.string.ext_silent_notifications_collapse) }
    private val close = CloseButton(context)
    private val line =
        LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            val button = (maxOf(28f, 8f + 20f * fontScale) * dp).roundToInt()
            setPaddingRelative((14 * dp).roundToInt(), 0, 0, 0)
            addView(name, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            fold.gravity = Gravity.CENTER
            fold.setPadding((12 * dp).roundToInt(), 0, (12 * dp).roundToInt(), 0)
            fold.background = pill(button / 2f)
            addView(fold, LinearLayout.LayoutParams(WRAP_CONTENT, button).apply {
                marginStart = (8 * dp).roundToInt()
            })
            close.background = pill(button / 2f)
            addView(close, LinearLayout.LayoutParams(button, button).apply {
                marginStart = (8 * dp).roundToInt()
            })
        }

    init {
        // 列表直接添加这个视图，不设的话宽度会按内容收缩
        layoutParams = ViewGroup.LayoutParams(MATCH_PARENT, WRAP_CONTENT)
        addView(line, FrameLayout.LayoutParams(MATCH_PARENT, fullHeight))
        clipChildren = false
        // 不从布局文件生成，要自己走一遍父类的初始化
        onFinishInflate()
        setVisible(true /* visible */, false /* animate */)
        name.isAccessibilityHeading = true
    }

    fun bind(row: ExpandableNotificationRow, onFold: () -> Unit, onClear: () -> Unit) {
        owner = row
        val sbn = row.entryAdapter?.sbn
        val label = sbn?.let { AppTiles.label(context, it) }.orEmpty()
        if (!TextUtils.equals(name.text, label)) name.text = label
        fold.setOnClickListener { onFold() }
        close.setOnClickListener { onClear() }
        close.contentDescription = context.getString(R.string.ext_clear_group, label)
    }

    /** 散开到七成以后才出现，从下方 10dp 处移上来。 */
    fun show(amount: Float) {
        line.alpha = amount
        line.translationY = (1f - amount) * 10 * dp
        val visible = if (amount > 0.02f) View.VISIBLE else View.INVISIBLE
        if (line.visibility != visible) line.visibility = visible
    }

    fun isStale(): Boolean =
        night != NotificationStyle.isNight(context) ||
            dp != resources.displayMetrics.density ||
            fontScale != resources.configuration.fontScale

    override fun getIntrinsicHeight(): Int = ConversationStacks.titleHeight(this)

    override fun findContentView(): View = line

    override fun findSecondaryView(): View? = null

    override fun needsClippingToShelf(): Boolean = true

    // 自己按进度控制透明度，不用系统的淡入
    override fun setContentVisible(
        visible: Boolean,
        animate: Boolean,
        onAnimationEnded: java.util.function.Consumer<Boolean>?,
    ) {
        onAnimationEnded?.accept(false)
    }

    private fun text(size: Float, weight: Int) =
        TextView(context).apply {
            textSize = size
            typeface = Typeface.create(Typeface.DEFAULT, weight, false)
            setTextColor(NotificationStyle.textColor(context))
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
            includeFontPadding = false
        }

    private fun pill(radius: Float): RippleDrawable {
        fun shape(color: Int) =
            GradientDrawable().apply {
                cornerRadius = radius
                setColor(color)
            }
        return RippleDrawable(
            ColorStateList.valueOf(NotificationStyle.fillPressedColor(context)),
            shape(NotificationStyle.cardColor(context)),
            shape(-1),
        )
    }

    private class CloseButton(context: Context) : View(context) {
        private val paint =
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeCap = Paint.Cap.ROUND
                strokeWidth = 1.4f * resources.displayMetrics.density
                color = NotificationStyle.textColor(context)
            }

        override fun onDraw(canvas: Canvas) {
            val reach = 3.2f * resources.displayMetrics.density
            val x = width / 2f
            val y = height / 2f
            canvas.drawLine(x - reach, y - reach, x + reach, y + reach, paint)
            canvas.drawLine(x + reach, y - reach, x - reach, y + reach, paint)
        }
    }
}
