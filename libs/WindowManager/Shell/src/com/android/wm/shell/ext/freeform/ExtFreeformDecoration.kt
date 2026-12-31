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

package com.android.wm.shell.ext.freeform

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.StateListDrawable
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.TypedValue
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.SurfaceControl
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewOutlineProvider
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.android.wm.shell.R
import kotlin.math.abs

/**
 * 物理 1:1 尺寸的小窗外框装饰层（使用 WindowManager 顶层浮层承载，确保父层级正确显示与触摸命中）：
 * - 顶区 24dp（居中 44×4 横条）：拖动、上方两角进迷你、左右边贴边、点按弹 4 项操作条（全屏/分屏/迷你/关闭）
 * - 底区 22dp（居中 72×4 横条）：下滑全屏、上滑退到后台
 * - 左下/右下 40×40dp 弧线缩放热区：75%–130% 等比缩放
 */
class ExtFreeformDecoration(
    private val context: Context,
    private val state: ExtFreeformTaskState,
    private val callbacks: Callbacks,
) {
    interface Callbacks {
        fun onMoveStart(state: ExtFreeformTaskState)
        fun onMove(state: ExtFreeformTaskState, x: Float, y: Float)
        fun onMoveEnd(state: ExtFreeformTaskState, rawX: Float, rawY: Float, vx: Float, vy: Float)
        fun onScale(state: ExtFreeformTaskState, anchorRight: Boolean, deltaPx: Float)
        fun onScaleEnd(state: ExtFreeformTaskState)
        /** 按住底部横条移动，窗口要跟手。 */
        fun onBottomDrag(state: ExtFreeformTaskState, dyPx: Float)
        fun onBottomDragEnd(state: ExtFreeformTaskState, dyPx: Float, vyDpPerSec: Float)
        fun onRequestFullscreen(state: ExtFreeformTaskState)
        fun onRequestSplit(state: ExtFreeformTaskState)
        fun onRequestMini(state: ExtFreeformTaskState)
        fun onRequestClose(state: ExtFreeformTaskState)
    }

    private val windowManager = context.getSystemService(WindowManager::class.java)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private val isDark: Boolean
        get() =
            (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
                Configuration.UI_MODE_NIGHT_YES

    private var topBarView: View? = null
    private var topLp: WindowManager.LayoutParams? = null
    private var bottomBarView: View? = null
    private var bottomLp: WindowManager.LayoutParams? = null
    private var actionBarView: View? = null
    private var actionBarLp: WindowManager.LayoutParams? = null
    private var actionBarVisible = false
    private var outsideHiddenAt = 0L

    /** 上下两条的底色和横条、弧线，深浅色或应用背景变化时直接换色，不重建窗口。只在主线程访问。 */
    private val barShapes = ArrayList<GradientDrawable>()
    private val pillShapes = ArrayList<GradientDrawable>()
    private val cornerArcs = ArrayList<Pair<View, Paint>>()
    private var appliedBackground = 0
    private var appliedDark: Boolean? = null

    private fun runOnMain(action: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            action()
        } else {
            mainHandler.post(action)
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    fun attachOrUpdate(@Suppress("UNUSED_PARAMETER") t: SurfaceControl.Transaction) {
        runOnMain {
            if (state.mode != ExtFreeformMode.FREEFORM || !state.isTaskVisible) {
                hideInternal()
                return@runOnMain
            }
            val wm = windowManager ?: return@runOnMain
            val w = state.drawWidth
            val h = state.drawHeight
            val topH = ExtFreeformConfig.dpPx(context, ExtFreeformConfig.TOP_HANDLE_AREA_HEIGHT_DP)
            val bottomH =
                ExtFreeformConfig.dpPx(context, ExtFreeformConfig.BOTTOM_HANDLE_AREA_HEIGHT_DP)
            val cornerSize = ExtFreeformConfig.dpPx(context, ExtFreeformConfig.CORNER_TOUCH_SIZE_DP)
            val bottomHostH = maxOf(bottomH, cornerSize)

            val curTopLp =
                topLp ?: createLp(w, topH, "ExtFreeformTop#${state.taskId}").also { topLp = it }
            curTopLp.width = w
            // 上下两条都往内容里多盖 1 像素，避免缩放取整后露出背景
            curTopLp.height = topH + 1
            curTopLp.x = state.drawX
            curTopLp.y = state.drawY - topH
            val curTopView = topBarView
            if (curTopView == null) {
                val created = buildTopBarView()
                try {
                    wm.addView(created, curTopLp)
                    topBarView = created
                } catch (_: Exception) {
                }
            } else {
                try {
                    wm.updateViewLayout(curTopView, curTopLp)
                } catch (_: Exception) {
                }
            }

            val curBottomLp =
                bottomLp
                    ?: createLp(w, bottomHostH, "ExtFreeformBottom#${state.taskId}").also {
                        bottomLp = it
                    }
            curBottomLp.width = w
            curBottomLp.height = bottomHostH
            curBottomLp.x = state.drawX
            curBottomLp.y = state.drawY + h - 1 - (bottomHostH - bottomH)
            val curBottomView = bottomBarView
            if (curBottomView == null) {
                val created = buildBottomBarView()
                try {
                    wm.addView(created, curBottomLp)
                    bottomBarView = created
                } catch (_: Exception) {
                }
            } else {
                try {
                    wm.updateViewLayout(curBottomView, curBottomLp)
                } catch (_: Exception) {
                }
            }

            applyColors()
            if (actionBarVisible) {
                updateActionBarPosition(wm)
            }
        }
    }

    /** 系统深浅色切换。应用自己的背景色稍后随任务信息更新，到时会再换一次。 */
    fun onThemeChanged() {
        runOnMain {
            // 操作条停留时间很短，收起即可，下次打开就是新配色
            hideActionBarInternal()
            applyColors()
        }
    }

    private fun applyColors() {
        if (topBarView == null && bottomBarView == null) return
        val background = resolveAppBackground()
        val dark = isDark
        if (background == appliedBackground && dark == appliedDark) return
        appliedBackground = background
        appliedDark = dark
        val stroke = strokePx()
        barShapes.forEach {
            it.setColor(background)
            it.setStroke(stroke, outlineColor())
        }
        val handle = handleColor(background)
        pillShapes.forEach { it.setColor(handle) }
        cornerArcs.forEach { (view, paint) ->
            paint.color = handle
            view.invalidate()
        }
    }

    fun hide(@Suppress("UNUSED_PARAMETER") t: SurfaceControl.Transaction) {
        runOnMain { hideInternal() }
    }

    private fun hideInternal() {
        removeViewSafe(topBarView)
        topBarView = null
        removeViewSafe(bottomBarView)
        bottomBarView = null
        barShapes.clear()
        pillShapes.clear()
        cornerArcs.clear()
        appliedDark = null
        hideActionBarInternal()
    }

    fun release() {
        runOnMain { hideInternal() }
    }

    private fun removeViewSafe(view: View?) {
        if (view == null) return
        try {
            windowManager?.removeViewImmediate(view)
        } catch (_: Exception) {
        }
    }

    private fun createLp(width: Int, height: Int, title: String): WindowManager.LayoutParams =
        WindowManager.LayoutParams(
            width,
            height,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            this.title = title
        }

    private fun resolveAppBackground(): Int {
        val color = state.taskInfo.taskDescription?.backgroundColor ?: 0
        if (color != 0) return color or 0xFF000000.toInt()
        return if (isDark) ExtFreeformConfig.COLOR_SHEET_DARK else ExtFreeformConfig.COLOR_SHEET_LIGHT
    }

    /** 横条画在应用背景上，按背景的明暗取色，应用与系统深浅色不同时也看得清。 */
    private fun handleColor(background: Int): Int =
        if (Color.luminance(background) < 0.5f) ExtFreeformConfig.COLOR_HANDLE_DARK
        else ExtFreeformConfig.COLOR_HANDLE_LIGHT

    private fun strokePx(): Int =
        ExtFreeformConfig.dpPx(context, ExtFreeformConfig.STROKE_WIDTH_DP).coerceAtLeast(1)

    private fun outlineColor(): Int =
        if (isDark) ExtFreeformConfig.COLOR_OUTLINE_DARK else ExtFreeformConfig.COLOR_OUTLINE_LIGHT

    @SuppressLint("ClickableViewAccessibility")
    private fun buildTopBarView(): View {
        val radius = ExtFreeformConfig.dp(context, ExtFreeformConfig.WINDOW_CORNER_RADIUS_DP)
        val stroke = strokePx()
        // 颜色统一由 applyColors 填
        val shape = GradientDrawable().apply {
            cornerRadii = floatArrayOf(radius, radius, radius, radius, 0f, 0f, 0f, 0f)
        }
        barShapes.add(shape)
        val root = FrameLayout(context).apply {
            background = LayerDrawable(arrayOf(shape)).apply {
                setLayerInset(0, 0, 0, 0, -stroke)
            }
        }
        val pill = View(context).apply {
            background = GradientDrawable().apply {
                cornerRadius = ExtFreeformConfig.dp(context, ExtFreeformConfig.TOP_PILL_HEIGHT_DP) / 2f
                pillShapes.add(this)
            }
        }
        val pillW = ExtFreeformConfig.dpPx(context, ExtFreeformConfig.TOP_PILL_WIDTH_DP)
        val pillH = ExtFreeformConfig.dpPx(context, ExtFreeformConfig.TOP_PILL_HEIGHT_DP)
        root.addView(pill, FrameLayout.LayoutParams(pillW, pillH, Gravity.CENTER))

        var downRawX = 0f
        var downRawY = 0f
        var startX = 0f
        var startY = 0f
        var dragging = false
        var tracker: VelocityTracker? = null

        root.setOnTouchListener { view, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = event.rawX
                    downRawY = event.rawY
                    startX = state.x
                    startY = state.y
                    dragging = false
                    tracker?.recycle()
                    tracker = VelocityTracker.obtain().also { it.addMovement(event) }
                    callbacks.onMoveStart(state)
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    tracker?.addMovement(event)
                    val dx = event.rawX - downRawX
                    val dy = event.rawY - downRawY
                    if (!dragging && (abs(dx) > touchSlop || abs(dy) > touchSlop)) {
                        dragging = true
                        hideActionBar()
                    }
                    if (dragging) {
                        callbacks.onMove(state, startX + dx, startY + dy)
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    tracker?.addMovement(event)
                    tracker?.computeCurrentVelocity(1000)
                    val vx = tracker?.xVelocity ?: 0f
                    val vy = tracker?.yVelocity ?: 0f
                    tracker?.recycle()
                    tracker = null
                    if (dragging) {
                        callbacks.onMoveEnd(state, event.rawX, event.rawY, vx, vy)
                    } else if (event.actionMasked == MotionEvent.ACTION_UP) {
                        view.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                        toggleActionBar()
                    }
                    true
                }
                else -> false
            }
        }
        return root
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun buildBottomBarView(): View {
        val bottomH =
            ExtFreeformConfig.dpPx(context, ExtFreeformConfig.BOTTOM_HANDLE_AREA_HEIGHT_DP)
        val cornerSize = ExtFreeformConfig.dpPx(context, ExtFreeformConfig.CORNER_TOUCH_SIZE_DP)
        val radius = ExtFreeformConfig.dp(context, ExtFreeformConfig.WINDOW_CORNER_RADIUS_DP)
        val stroke = strokePx()

        val container = FrameLayout(context)
        val barShape = GradientDrawable().apply {
            cornerRadii = floatArrayOf(0f, 0f, 0f, 0f, radius, radius, radius, radius)
        }
        barShapes.add(barShape)
        val bar = FrameLayout(context).apply {
            background = LayerDrawable(arrayOf(barShape)).apply {
                setLayerInset(0, 0, -stroke, 0, 0)
            }
        }
        val pillW = ExtFreeformConfig.dpPx(context, ExtFreeformConfig.BOTTOM_PILL_WIDTH_DP)
        val pillH = ExtFreeformConfig.dpPx(context, ExtFreeformConfig.BOTTOM_PILL_HEIGHT_DP)
        val pill = View(context).apply {
            background = GradientDrawable().apply {
                cornerRadius = pillH / 2f
                pillShapes.add(this)
            }
        }
        bar.addView(pill, FrameLayout.LayoutParams(pillW, pillH, Gravity.CENTER))
        container.addView(
            bar,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                bottomH,
                Gravity.BOTTOM,
            ),
        )

        var downY = 0f
        var dragging = false
        var tracker: VelocityTracker? = null
        bar.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downY = event.rawY
                    dragging = false
                    tracker?.recycle()
                    tracker = VelocityTracker.obtain().also { it.addMovement(event) }
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    tracker?.addMovement(event)
                    val dy = event.rawY - downY
                    if (!dragging && abs(dy) > touchSlop) {
                        dragging = true
                        hideActionBar()
                    }
                    if (dragging) callbacks.onBottomDrag(state, dy)
                    true
                }
                MotionEvent.ACTION_UP -> {
                    tracker?.addMovement(event)
                    tracker?.computeCurrentVelocity(1000)
                    val vyPx = tracker?.yVelocity ?: 0f
                    tracker?.recycle()
                    tracker = null
                    val density = context.resources.displayMetrics.density
                    callbacks.onBottomDragEnd(state, event.rawY - downY, vyPx / density)
                    true
                }
                MotionEvent.ACTION_CANCEL -> {
                    tracker?.recycle()
                    tracker = null
                    // 被系统打断时放回原处
                    if (dragging) callbacks.onBottomDragEnd(state, 0f, 0f)
                    true
                }
                else -> false
            }
        }

        container.addView(
            buildCornerView(isLeft = true),
            FrameLayout.LayoutParams(cornerSize, cornerSize, Gravity.BOTTOM or Gravity.START),
        )
        container.addView(
            buildCornerView(isLeft = false),
            FrameLayout.LayoutParams(cornerSize, cornerSize, Gravity.BOTTOM or Gravity.END),
        )
        return container
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun buildCornerView(isLeft: Boolean): View {
        val arcPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = ExtFreeformConfig.dp(context, 2.5f)
            strokeCap = Paint.Cap.ROUND
        }
        val view = object : View(context) {
            override fun onDraw(canvas: Canvas) {
                super.onDraw(canvas)
                // 与窗口圆角同心，只画中间一小段
                val pad = ExtFreeformConfig.dp(context, 6f)
                val size =
                    2 * (ExtFreeformConfig.dp(context, ExtFreeformConfig.WINDOW_CORNER_RADIUS_DP) - pad)
                val rect = if (isLeft) {
                    RectF(pad, height - pad - size, pad + size, height - pad)
                } else {
                    RectF(width - pad - size, height - pad - size, width - pad, height - pad)
                }
                canvas.drawArc(rect, if (isLeft) 110f else 20f, 50f, false, arcPaint)
            }
        }
        cornerArcs.add(view to arcPaint)
        var lastRawX = 0f
        view.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    lastRawX = event.rawX
                    hideActionBar()
                    view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val delta = event.rawX - lastRawX
                    lastRawX = event.rawX
                    callbacks.onScale(state, anchorRight = isLeft, deltaPx = delta)
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    callbacks.onScaleEnd(state)
                    true
                }
                else -> false
            }
        }
        return view
    }

    private val autoHideActionBar = Runnable { hideActionBarInternal() }

    private fun toggleActionBar() {
        val wm = windowManager ?: return
        // 点标题栏时，操作条已经先因为“点到外面”收起了，不要再打开
        if (SystemClock.uptimeMillis() - outsideHiddenAt < OUTSIDE_TOGGLE_GUARD_MS) return
        actionBarVisible = !actionBarVisible
        if (actionBarVisible) {
            showActionBar(wm)
        } else {
            hideActionBarInternal()
        }
    }

    private fun hideActionBar() {
        runOnMain { hideActionBarInternal() }
    }

    private fun hideActionBarInternal() {
        actionBarVisible = false
        mainHandler.removeCallbacks(autoHideActionBar)
        val bar = actionBarView ?: return
        actionBarView = null
        bar.animate()
            .alpha(0f)
            .translationY(-ExtFreeformConfig.dp(context, ACTION_BAR_TRAVEL_DP))
            .setDuration(ACTION_BAR_EXIT_MS)
            .withEndAction { removeViewSafe(bar) }
            .start()
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun showActionBar(wm: WindowManager) {
        removeViewSafe(actionBarView)
        val padH = ExtFreeformConfig.dpPx(context, 16f)
        val padTop = ExtFreeformConfig.dpPx(context, 8f)
        val topH = ExtFreeformConfig.dpPx(context, ExtFreeformConfig.TOP_HANDLE_AREA_HEIGHT_DP)
        val sideMargin =
            ExtFreeformConfig.dpPx(context, ExtFreeformConfig.ACTION_BAR_SIDE_MARGIN_DP)
        val cardW = (state.visualWidth.toInt() - sideMargin * 2).coerceAtLeast(
            ExtFreeformConfig.dpPx(context, 224f),
        )
        val bar = buildActionBarView()
        val lp =
            createLp(
                cardW + padH * 2,
                WindowManager.LayoutParams.WRAP_CONTENT,
                "ExtFreeformActionBar#${state.taskId}",
            ).apply {
                x = actionBarX(width)
                flags = flags or WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH
                y = (state.y - topH + ExtFreeformConfig.dp(context, ExtFreeformConfig.ACTION_BAR_TOP_OFFSET_DP) - padTop).toInt()
            }
        actionBarLp = lp
        try {
            bar.setOnTouchListener { _, event ->
                if (event.actionMasked == MotionEvent.ACTION_OUTSIDE) {
                    outsideHiddenAt = SystemClock.uptimeMillis()
                    hideActionBarInternal()
                }
                false
            }
            bar.alpha = 0f
            bar.translationY = -ExtFreeformConfig.dp(context, ACTION_BAR_TRAVEL_DP)
            wm.addView(bar, lp)
            actionBarView = bar
            bar.animate().alpha(1f).translationY(0f).setDuration(ACTION_BAR_ENTER_MS).start()
            mainHandler.removeCallbacks(autoHideActionBar)
            mainHandler.postDelayed(autoHideActionBar, ACTION_BAR_TIMEOUT_MS)
        } catch (_: Exception) {
            actionBarView = null
            actionBarVisible = false
        }
    }

    private fun updateActionBarPosition(wm: WindowManager) {
        val bar = actionBarView ?: return
        val lp = actionBarLp ?: return
        val padH = ExtFreeformConfig.dpPx(context, 16f)
        val padTop = ExtFreeformConfig.dpPx(context, 8f)
        val topH = ExtFreeformConfig.dpPx(context, ExtFreeformConfig.TOP_HANDLE_AREA_HEIGHT_DP)
        val sideMargin =
            ExtFreeformConfig.dpPx(context, ExtFreeformConfig.ACTION_BAR_SIDE_MARGIN_DP)
        val cardW = (state.visualWidth.toInt() - sideMargin * 2).coerceAtLeast(
            ExtFreeformConfig.dpPx(context, 224f),
        )
        lp.width = cardW + padH * 2
        lp.height = WindowManager.LayoutParams.WRAP_CONTENT
        lp.x = actionBarX(lp.width)
        lp.y = (state.y - topH + ExtFreeformConfig.dp(context, ExtFreeformConfig.ACTION_BAR_TOP_OFFSET_DP) - padTop).toInt()
        try {
            wm.updateViewLayout(bar, lp)
        } catch (_: Exception) {
        }
    }

    /** 以窗口为中心；窗口缩得很小时操作条比窗口宽，不能超出屏幕。 */
    private fun actionBarX(barWidth: Int): Int {
        val screenW = context.resources.displayMetrics.widthPixels
        val centered = state.drawX + (state.drawWidth - barWidth) / 2
        return centered.coerceIn(0, (screenW - barWidth).coerceAtLeast(0))
    }

    /** 按下缩小到 96% 并变色，松开带一点回弹。底色的圆角与操作条的圆角同心。 */
    @SuppressLint("ClickableViewAccessibility")
    private fun addPressFeedback(item: View) {
        val pressedColor =
            if (isDark) ExtFreeformConfig.COLOR_PRESSED_DARK else ExtFreeformConfig.COLOR_PRESSED_LIGHT
        item.background = StateListDrawable().apply {
            setExitFadeDuration(PRESS_RELEASE_MS.toInt())
            addState(
                intArrayOf(android.R.attr.state_pressed),
                GradientDrawable().apply {
                    setColor(pressedColor)
                    cornerRadius = ExtFreeformConfig.dp(context, ACTION_ITEM_RADIUS_DP)
                },
            )
            addState(intArrayOf(), GradientDrawable().apply { setColor(Color.TRANSPARENT) })
        }
        // 只看不拦，点击仍由 OnClickListener 处理
        item.setOnTouchListener { view, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN ->
                    view.animate()
                        .scaleX(PRESSED_SCALE)
                        .scaleY(PRESSED_SCALE)
                        .setInterpolator(DecelerateInterpolator())
                        .setDuration(PRESS_DOWN_MS)
                        .start()
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL ->
                    view.animate()
                        .scaleX(1f)
                        .scaleY(1f)
                        .setInterpolator(OvershootInterpolator())
                        .setDuration(PRESS_RELEASE_MS)
                        .start()
            }
            false
        }
    }

    private fun buildActionBarView(): View {
        val sheetBg =
            if (isDark) ExtFreeformConfig.COLOR_SHEET_DARK else ExtFreeformConfig.COLOR_SHEET_LIGHT
        val textColor =
            if (isDark) ExtFreeformConfig.COLOR_TEXT_DARK else ExtFreeformConfig.COLOR_TEXT_LIGHT
        val dangerColor =
            if (isDark) ExtFreeformConfig.COLOR_DANGER_DARK else ExtFreeformConfig.COLOR_DANGER_LIGHT

        val shadowPadH = ExtFreeformConfig.dpPx(context, 16f)
        val shadowPadTop = ExtFreeformConfig.dpPx(context, 8f)
        val shadowPadBottom = ExtFreeformConfig.dpPx(context, 24f)

        val wrapper = FrameLayout(context).apply {
            clipChildren = false
            clipToPadding = false
            setPadding(shadowPadH, shadowPadTop, shadowPadH, shadowPadBottom)
        }

        val card = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            val padV = ExtFreeformConfig.dpPx(context, 8f)
            val padH = ExtFreeformConfig.dpPx(context, 4f)
            setPadding(padH, padV, padH, padV)
            background = GradientDrawable().apply {
                setColor(sheetBg)
                cornerRadius = ExtFreeformConfig.dp(context, ExtFreeformConfig.WINDOW_CORNER_RADIUS_DP)
                setStroke(
                    ExtFreeformConfig.dpPx(context, ExtFreeformConfig.STROKE_WIDTH_DP).coerceAtLeast(1),
                    outlineColor(),
                )
            }
            outlineProvider = ViewOutlineProvider.BACKGROUND
            elevation = ExtFreeformConfig.dp(context, 12f)
        }

        val iconSize = ExtFreeformConfig.dpPx(context, 24f)
        val iconGap = ExtFreeformConfig.dpPx(context, 4f)

        fun addItem(label: String, iconRes: Int, color: Int, action: () -> Unit) {
            val item = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                minimumWidth = ExtFreeformConfig.dpPx(context, 56f)
                setPadding(
                    0,
                    ExtFreeformConfig.dpPx(context, 6f),
                    0,
                    ExtFreeformConfig.dpPx(context, 6f),
                )
                setOnClickListener {
                    performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                    hideActionBarInternal()
                    action()
                }
            }
            addPressFeedback(item)
            val iv = ImageView(context).apply {
                setImageResource(iconRes)
                imageTintList = ColorStateList.valueOf(color)
            }
            item.addView(iv, LinearLayout.LayoutParams(iconSize, iconSize))
            val tv = TextView(context).apply {
                text = label
                textSize = 12f
                setLineHeight(TypedValue.COMPLEX_UNIT_SP, 17f)
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                setTextColor(color)
                gravity = Gravity.CENTER
            }
            item.addView(
                tv,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply { topMargin = iconGap },
            )
            card.addView(item, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        }

        addItem("全屏", R.drawable.ic_ext_ff_full, textColor) { callbacks.onRequestFullscreen(state) }
        addItem("分屏", R.drawable.ic_ext_ff_split, textColor) { callbacks.onRequestSplit(state) }
        addItem("迷你", R.drawable.ic_ext_ff_mini, textColor) { callbacks.onRequestMini(state) }
        addItem("关闭", R.drawable.ic_ext_ff_close, dangerColor) { callbacks.onRequestClose(state) }
        wrapper.addView(
            card,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
            ),
        )
        return wrapper
    }

    private companion object {
        const val ACTION_BAR_TRAVEL_DP = 8f
        const val ACTION_BAR_ENTER_MS = 180L
        const val ACTION_BAR_EXIT_MS = 120L
        const val ACTION_BAR_TIMEOUT_MS = 3_000L
        const val OUTSIDE_TOGGLE_GUARD_MS = 500L
        const val ACTION_ITEM_RADIUS_DP = 16f
        const val PRESSED_SCALE = 0.96f
        const val PRESS_DOWN_MS = 100L
        const val PRESS_RELEASE_MS = 200L
    }
}
