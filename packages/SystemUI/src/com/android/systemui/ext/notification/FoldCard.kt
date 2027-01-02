/*
 * Copyright (C) 2027 f19t
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.systemui.ext.notification

import android.app.Notification
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.graphics.drawable.RippleDrawable
import android.service.notification.StatusBarNotification
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.DateTimeView
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.android.systemui.ext.ui.ExtHaptics
import com.android.systemui.res.R
import com.android.systemui.statusbar.notification.row.ExpandableNotificationRow
import com.android.systemui.statusbar.notification.stack.SectionHeaderView
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * 静音通知和其他通知的收纳卡片。
 *
 * 收起和展开是同一张卡片长高：视图按展开后的高度排版，[currentHeight] 由弹簧推动，每一帧告诉列表新的
 * 高度，其他卡片只跟着移动。真正的通知行始终不显示，由这里画紧凑的一行，所以中途不会换样式，也不会
 * 出现两份文字。
 */
internal class FoldCard(
    private val header: SectionHeaderView,
    private val other: Boolean,
    private val onToggle: () -> Unit,
) : FrameLayout(header.context) {
    /** 卡片里的一条通知。 */
    private class Entry(
        val row: ExpandableNotificationRow,
        val sbn: StatusBarNotification,
        /** 是否可以显示正文。系统要求隐藏内容时为 false。 */
        val open: Boolean,
    )

    private val dp = resources.displayMetrics.density
    private val fontScale = resources.configuration.fontScale
    private val night = NotificationStyle.isNight(context)
    private val textColor = NotificationStyle.textColor(context)
    private val timeColor = NotificationStyle.timeColor(context)
    private val headPx = (maxOf(54f, 26f + 21f * fontScale) * dp).roundToInt()
    private val rowPx = (maxOf(52f, 15f + 37f * fontScale) * dp).roundToInt()
    private val tailPx = (4 * dp).roundToInt()
    private val iconPx = (ICON_OPEN * dp).roundToInt()

    private val lines = ArrayList<Line>()
    private var leads = 0
    /** 条数变化前的条数，与 [shift] 一起让高度平滑过渡。 */
    private var previousCount = 0f
    private var clearable = false

    private val fold = FoldMotion(0f, onChange = { onHeightFrame() })
    /** 增减条目时从 1 走到 0，各行从原来的位置移到新位置。 */
    private val shift = FoldMotion(0f, onChange = { onHeightFrame() })

    private val fillPaint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply { color = NotificationStyle.cardColor(context) }
    private val strokePaint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = NotificationStyle.cardStrokeWidthPx(context).toFloat()
            color = NotificationStyle.cardStrokeColor(context)
        }
    private val linePaint = Paint().apply { color = NotificationStyle.lineColor(context) }
    private val lineAlpha = linePaint.alpha
    private val arrowPaint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 2 * dp
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            color = timeColor
        }
    private val rect = RectF()
    private val clip = Path()
    private val arrow =
        Path().apply {
            moveTo(-5 * dp, -2.5f * dp)
            lineTo(0f, 2.5f * dp)
            lineTo(5 * dp, -2.5f * dp)
        }

    private val title = label(15f, textColor, bold = true)
    private val count =
        label(12f, textColor, bold = true).apply {
            typeface = Typeface.create(Typeface.DEFAULT, 600, false)
            fontFeatureSettings = "tnum"
            gravity = Gravity.CENTER
            minWidth = (24 * dp).roundToInt()
            val pad = (7 * dp).roundToInt()
            setPadding(pad, 0, pad, 0)
            background = pill(10f, NotificationStyle.glassFillColor(context))
        }
    private val head =
        LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding((14 * dp).roundToInt(), 0, 0, 0)
            background = press()
            title.setText(if (other) R.string.ext_other_title else R.string.ext_silent_notifications_title)
            addView(title, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
            addView(
                count,
                LinearLayout.LayoutParams(WRAP_CONTENT, maxOf(20 * dp, 20 * dp * fontScale).roundToInt())
                    .apply { marginStart = (8 * dp).roundToInt() },
            )
            setOnClickListener {
                ExtHaptics.click(it)
                onToggle()
            }
            isAccessibilityHeading = true
        }
    private val clear =
        label(13f, textColor, bold = true).apply {
            setText(R.string.ext_clear_section)
            gravity = Gravity.CENTER
            val inset = ((headPx - 28 * dp) / 2).roundToInt().coerceAtLeast(0)
            val pad = (12 * dp).roundToInt()
            background = InsetDrawable(pill(14f, NotificationStyle.glassFillColor(context)), 0, inset, 0, inset)
            setPadding(pad, 0, pad, 0)
            visibility = View.INVISIBLE
            setOnClickListener {
                ExtHaptics.click(it)
                header.findViewById<View>(R.id.btn_clear_all)?.performClick()
            }
        }

    init {
        clipChildren = false
        addView(head, LayoutParams(MATCH_PARENT, headPx))
        addView(
            clear,
            LayoutParams(WRAP_CONTENT, headPx, Gravity.TOP or Gravity.END).apply {
                marginEnd = (42 * dp).roundToInt()
            },
        )
    }

    /** 深浅色、字号或屏幕密度变了就要重建。 */
    fun isStale(): Boolean =
        night != NotificationStyle.isNight(context) ||
            dp != resources.displayMetrics.density ||
            fontScale != resources.configuration.fontScale

    val currentHeight: Int
        get() {
            val rows = mix(lines.size.toFloat(), previousCount, shift.value.coerceIn(0f, 1f))
            val open = headPx + rows * rowPx + tailPx
            return mix(headPx.toFloat(), open, fold.value).roundToInt().coerceAtLeast(headPx / 2)
        }

    val rowHeight: Int
        get() = if (fold.value > 0.5f) rowPx else headPx

    /** 某条通知在卡片里的位置，打开应用的动画从这里开始。 */
    fun topOf(row: ExpandableNotificationRow): Int {
        if (fold.value <= 0.5f) return 0
        for (i in lines.indices) if (lines[i].entry.row === row) return headPx + i * rowPx
        return 0
    }

    fun setOpen(open: Boolean, animate: Boolean) {
        val target = if (open) 1f else 0f
        if (animate && isAttachedToWindow) {
            fold.to(target, if (open) FoldSpring.OPEN else FoldSpring.CLOSE)
        } else if (fold.value != target || fold.isRunning) {
            shift.set(0f)
            fold.set(target)
            if (isAttachedToWindow) onHeightFrame()
        }
        describe(open)
    }

    fun setClearable(value: Boolean) {
        if (clearable == value) return
        clearable = value
        place()
    }

    /** 每一帧都会调用。内容没变时只比较引用，不分配对象。 */
    fun bind(rows: List<ExpandableNotificationRow>, open: Boolean) {
        var same = rows.size == lines.size
        if (same) {
            for (i in rows.indices) {
                val row = rows[i]
                val shown = lines[i].entry
                if (row !== shown.row || row.entryAdapter?.sbn !== shown.sbn ||
                    isOpen(row) != shown.open) {
                    same = false
                    break
                }
            }
        }
        if (same) return
        val entries = rows.mapNotNull { row ->
            row.entryAdapter?.sbn?.let { Entry(row, it, isOpen(row)) }
        }
        val moving = shift.value.coerceIn(0f, 1f)
        val shownCount = mix(lines.size.toFloat(), previousCount, moving)
        val old = lines.associateBy { it.entry.sbn.key }
        for (line in lines) line.from = line.position(moving)
        val next = ArrayList<Line>(entries.size)
        entries.forEachIndexed { index, entry ->
            val line = old[entry.sbn.key] ?: Line(entry)
            line.fresh = line.from < 0f
            if (line.fresh) line.from = index.toFloat()
            line.index = index
            line.bind(entry)
            next.add(line)
        }
        for (line in lines) if (line !in next) line.detach()
        val first = lines.isEmpty()
        lines.clear()
        lines.addAll(next)
        pickLeads()
        count.text = lines.size.toString()
        describe(open)
        previousCount = if (first) lines.size.toFloat() else shownCount
        if (first || fold.value < 0.01f || !isAttachedToWindow) {
            shift.set(0f)
        } else {
            shift.set(1f)
            shift.to(0f, FoldSpring.CLOSE)
        }
        requestLayout()
        place()
    }

    private fun isOpen(row: ExpandableNotificationRow) = row.showingLayout === row.privateLayout

    /** 收起时最多露出三个不同应用的图标。 */
    private fun pickLeads() {
        val seen = ArrayList<String>(MAX_LEADS)
        for (line in lines) {
            val pkg = line.entry.sbn.packageName
            line.slot = if (seen.size < MAX_LEADS && pkg !in seen) seen.size else -1
            if (line.slot >= 0) seen.add(pkg)
        }
        leads = seen.size
    }

    private fun describe(open: Boolean) {
        head.contentDescription =
            context.getString(
                if (other) R.string.ext_other_count else R.string.ext_silent_notifications_count,
                lines.size,
            )
        head.stateDescription =
            context.getString(
                if (open) com.android.internal.R.string.content_description_expanded
                else com.android.internal.R.string.content_description_collapsed
            )
    }

    private fun onHeightFrame() {
        place()
        header.notifyHeightChanged(false /* needsAnimation */, "FoldCard")
    }

    /** 按当前进度摆放所有内容，只改位移和透明度，不触发排版。 */
    private fun place() {
        val v = fold.value
        val open = v.coerceIn(0f, 1f)
        val showClear = if (clearable) ramp(0.5f, 1f, open) else 0f
        clear.alpha = showClear
        clear.visibility = if (showClear > 0f) View.VISIBLE else View.INVISIBLE
        for (i in lines.indices) lines[i].place(v, open)
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val rows = maxOf(lines.size.toFloat(), previousCount)
        val height = (headPx + rows * rowPx + tailPx).roundToInt()
        // 标题不能压到右侧的图标或“清除”
        val reserve = maxOf(leads * ICON_STEP, 24f + 40f * fontScale) + 14f + 48f + 32f * fontScale
        title.maxWidth = (width - reserve * dp).roundToInt().coerceAtLeast((40 * dp).roundToInt())
        super.onMeasure(
            MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY),
        )
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        place()
    }

    override fun dispatchDraw(canvas: Canvas) {
        val height = currentHeight.toFloat()
        val radius = NotificationStyle.CARD_RADIUS_DP * dp
        rect.set(0f, 0f, width.toFloat(), height)
        canvas.drawRoundRect(rect, radius, radius, fillPaint)
        clip.rewind()
        clip.addRoundRect(rect, radius, radius, Path.Direction.CW)
        val saved = canvas.save()
        canvas.clipPath(clip)
        val open = fold.value.coerceIn(0f, 1f)
        val hair = maxOf(1f, 0.5f * dp)
        for (i in lines.indices) {
            val line = lines[i]
            if (line.textAlpha <= 0f) continue
            linePaint.alpha = (lineAlpha * line.textAlpha).roundToInt()
            val y = line.top(open)
            val start = if (isRtl) 14 * dp else TEXT_START * dp
            val end = width - if (isRtl) TEXT_START * dp else 14 * dp
            canvas.drawRect(start, y, end, y + hair, linePaint)
        }
        super.dispatchDraw(canvas)
        val arrowSave = canvas.save()
        canvas.translate(if (isRtl) 23 * dp else width - 23 * dp, headPx / 2f)
        canvas.rotate(mix(0f, 180f, fold.value))
        canvas.drawPath(arrow, arrowPaint)
        canvas.restoreToCount(arrowSave)
        canvas.restoreToCount(saved)
        val half = strokePaint.strokeWidth / 2
        rect.inset(half, half)
        canvas.drawRoundRect(rect, radius - half, radius - half, strokePaint)
    }

    private val isRtl: Boolean
        get() = layoutDirection == View.LAYOUT_DIRECTION_RTL

    // ---- 往右滑清除单条 ----

    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private var velocity: VelocityTracker? = null
    private var touched: Line? = null
    private var dragging = false
    private var downX = 0f
    private var downY = 0f

    override fun onInterceptTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> begin(event)
            MotionEvent.ACTION_MOVE -> tryDrag(event)
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> end()
        }
        return dragging
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> begin(event)
            MotionEvent.ACTION_MOVE -> {
                if (!dragging) tryDrag(event)
                if (dragging) {
                    velocity?.addMovement(event)
                    touched?.swipe?.snap((event.x - downX).coerceAtLeast(0f))
                }
            }
            MotionEvent.ACTION_UP -> {
                if (dragging) release(event)
                end()
            }
            MotionEvent.ACTION_CANCEL -> {
                if (dragging) touched?.swipe?.to(0f, FoldSpring.CLOSE)
                end()
            }
        }
        return true
    }

    private fun begin(event: MotionEvent) {
        end()
        downX = event.x
        downY = event.y
        touched =
            if (fold.value < 0.9f || event.y < headPx) null
            else lines.getOrNull(((event.y - headPx) / rowPx).toInt())
    }

    private fun tryDrag(event: MotionEvent) {
        val line = touched ?: return
        if (dragging) return
        val dx = event.x - downX
        if (dx < slop || dx < abs(event.y - downY) * 1.2f || !line.entry.row.canViewBeDismissed()) return
        dragging = true
        downX = event.x
        velocity = VelocityTracker.obtain()
        parent?.requestDisallowInterceptTouchEvent(true)
    }

    private fun release(event: MotionEvent) {
        val line = touched ?: return
        val tracker = velocity ?: return
        tracker.addMovement(event)
        tracker.computeCurrentVelocity(1000)
        val speed = tracker.xVelocity
        val far = line.swipe.value > width * 0.35f && speed > -200 * dp
        if (far || speed > 500 * dp) line.dismiss() else line.swipe.to(0f, FoldSpring.CLOSE)
    }

    private fun end() {
        velocity?.recycle()
        velocity = null
        dragging = false
        touched = null
    }

    // ---- 样式 ----

    private fun label(size: Float, color: Int, bold: Boolean = false) =
        TextView(context).apply {
            textSize = size
            setTextColor(color)
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
            includeFontPadding = false
            if (bold) typeface = Typeface.create(Typeface.DEFAULT, 500, false)
        }

    private fun pill(radius: Float, color: Int) =
        GradientDrawable().apply {
            cornerRadius = radius * dp * maxOf(1f, fontScale)
            setColor(color)
        }

    private fun press() =
        RippleDrawable(
            ColorStateList.valueOf(NotificationStyle.glassFillColor(context)),
            null,
            ColorDrawable(Color.WHITE),
        )

    /** 一条通知：图标和文字是两个视图，收起时图标停在右侧，展开时飞到行首。 */
    private inner class Line(var entry: Entry) {
        var index = 0
        /** 条目变化前所在的位置，负数表示刚出现。 */
        var from = -1f
        var fresh = true
        /** 收起时的图标位，-1 表示不露出。 */
        var slot = -1
        var textAlpha = 0f
            private set

        val swipe = FoldMotion(0f, 1f, onChange = { place() })

        private val icon =
            ImageView(context).apply {
                scaleType = ImageView.ScaleType.FIT_XY
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                pivotX = 0f
                pivotY = 0f
            }
        private val name = label(14f, textColor, bold = true)
        private val body = label(13f, textColor)
        private val time =
            DateTimeView(context).apply {
                setShowRelativeTime(true)
                textSize = 12f
                setTextColor(timeColor)
                includeFontPadding = false
                isSingleLine = true
            }
        private val box =
            LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_VERTICAL
                setPaddingRelative((TEXT_START * dp).roundToInt(), 0, (14 * dp).roundToInt(), 0)
                background = press()
                val top = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
                top.addView(name, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
                top.addView(
                    time,
                    LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply {
                        marginStart = (10 * dp).roundToInt()
                    },
                )
                addView(top, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
                addView(
                    body,
                    LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                        topMargin = (3 * dp).roundToInt()
                    },
                )
                setOnClickListener { entry.row.performClick() }
                setOnLongClickListener {
                    ShadeActions.showFrom(it, entry.row)
                    true
                }
            }

        init {
            addView(box, LayoutParams(MATCH_PARENT, rowPx))
            addView(icon, ViewGroup.LayoutParams(iconPx, iconPx))
            box.accessibilityDelegate =
                object : View.AccessibilityDelegate() {
                    override fun onInitializeAccessibilityNodeInfo(
                        host: View,
                        info: android.view.accessibility.AccessibilityNodeInfo,
                    ) {
                        super.onInitializeAccessibilityNodeInfo(host, info)
                        if (entry.row.canViewBeDismissed()) {
                            info.addAction(
                                android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction
                                    .ACTION_DISMISS
                            )
                        }
                    }

                    override fun performAccessibilityAction(
                        host: View,
                        action: Int,
                        args: android.os.Bundle?,
                    ): Boolean {
                        if (action == android.view.accessibility.AccessibilityNodeInfo.ACTION_DISMISS) {
                            dismiss()
                            return true
                        }
                        return super.performAccessibilityAction(host, action, args)
                    }
                }
        }

        fun detach() {
            swipe.set(0f)
            removeView(box)
            removeView(icon)
        }

        fun position(moving: Float) = mix(index.toFloat(), from, moving)

        fun top(open: Float) =
            headPx + position(shift.value.coerceIn(0f, 1f)) * rowPx - (1f - open) * 12 * dp

        fun bind(value: Entry) {
            val replaced = entry.sbn !== value.sbn
            entry = value
            val n = value.sbn.notification
            val app = n.loadHeaderAppName(context)
            val heading = if (value.open) n.extras.getCharSequence(Notification.EXTRA_TITLE) else null
            name.text = (heading?.takeIf { it.isNotBlank() } ?: app).toString()
            val content =
                if (value.open) summary(n)
                else context.getString(com.android.internal.R.string.notification_hidden_text)
            body.text = content
            body.visibility = if (content.isBlank()) View.GONE else View.VISIBLE
            time.visibility = if (n.showsTime()) View.VISIBLE else View.GONE
            time.setTime(n.getWhen())
            box.contentDescription = listOf(app, name.text, content).distinct().joinToString("，")
            if (replaced && swipe.value != 0f && !dragging) swipe.to(0f, FoldSpring.CLOSE)
            loadIcon()
        }

        /** 单行正文。多行通知取最新一条，只有进度的通知显示百分比。 */
        private fun summary(n: Notification): String {
            val extras = n.extras
            val message =
                Notification.MessagingStyle.Message.getMessagesFromBundleArray(
                        extras.getParcelableArray(
                            Notification.EXTRA_MESSAGES,
                            android.os.Parcelable::class.java,
                        )
                    )
                    .lastOrNull()
                    ?.text
            val text =
                message
                    ?: extras.getCharSequence(Notification.EXTRA_TEXT)?.takeIf { it.isNotBlank() }
                    ?: extras.getCharSequence(Notification.EXTRA_BIG_TEXT)
                    ?: extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES)?.lastOrNull()
            if (!text.isNullOrBlank()) return text.take(200).toString().replace('\n', ' ').trim()
            val max = extras.getInt(Notification.EXTRA_PROGRESS_MAX)
            if (max <= 0 || extras.getBoolean(Notification.EXTRA_PROGRESS_INDETERMINATE)) return ""
            return "${extras.getInt(Notification.EXTRA_PROGRESS).coerceIn(0, max) * 100L / max}%"
        }

        private fun loadIcon() {
            val sbn = entry.sbn
            AppTiles.cached(context, sbn)?.let {
                icon.setImageDrawable(it)
                return
            }
            ShadeActions.worker?.execute {
                val tile = AppTiles.load(context, sbn)
                context.mainExecutor.execute {
                    // 等待期间这一行可能已经换成别的通知
                    if (entry.sbn === sbn && tile != null) icon.setImageDrawable(tile)
                }
            }
        }

        fun dismiss() {
            val sbn = entry.sbn
            ExtHaptics.thresholdConfirm(box)
            swipe.to(width.toFloat(), FoldSpring.FADE)
            postDelayed({ if (entry.sbn === sbn) entry.row.performDismiss(false) }, 120L)
            // 没能清除的通知要滑回来，不能留一行空白
            postDelayed(
                { if (entry.sbn === sbn && this in lines) swipe.to(0f, FoldSpring.CLOSE) },
                1500L,
            )
        }

        fun place(v: Float = fold.value, open: Float = v.coerceIn(0f, 1f)) {
            val width = this@FoldCard.width.toFloat()
            if (width <= 0f) return
            val appear = if (fresh) 1f - shift.value.coerceIn(0f, 1f) else 1f
            val gone = 1f - ramp(0f, width, swipe.value)
            val step = minOf(index, 3) * 0.04f
            textAlpha = ramp(0.74f + step, 0.88f + step, open) * appear
            val y = top(open)
            box.alpha = textAlpha * gone
            box.visibility = if (textAlpha > 0f) View.VISIBLE else View.INVISIBLE
            box.translationX = swipe.value
            box.translationY = y

            val size = mix(ICON_CLOSED, ICON_OPEN, open) * dp
            // 先横移再落到行上，不从文字上扫过
            val slide = if (v < 1f) 1f - (1f - open).pow(2.2f) else v
            val spot = if (slot >= 0) slot else leads - 1
            val closedX = width - (40f + ICON_CLOSED + (leads - 1 - spot) * ICON_STEP) * dp
            val x = mix(closedX, 14 * dp, slide)
            val rowY = headPx + position(shift.value.coerceIn(0f, 1f)) * rowPx
            val scale = size / iconPx
            icon.scaleX = scale
            icon.scaleY = scale
            icon.translationX = (if (isRtl) width - x - size else x) + swipe.value
            icon.translationY =
                mix((headPx - ICON_CLOSED * dp) / 2, rowY + (rowPx - iconPx) / 2f, v)
            val pinned = slot >= 0 && fontScale <= 1.3f
            icon.alpha = (if (pinned) 1f else ramp(0.35f, 0.8f, open)) * appear * gone
        }
    }

    private companion object {
        const val MAX_LEADS = 3
        const val ICON_CLOSED = 26f
        const val ICON_OPEN = 32f
        const val ICON_STEP = 32f
        const val TEXT_START = 58f
    }
}
