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
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Outline
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.SurfaceControl
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewOutlineProvider
import android.view.WindowManager
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.abs

/**
 * 迷你小窗透明触摸拦截层 + 贴边 40×56dp 标签与 230dp 新消息气泡（WindowManager 顶层浮层承载）。
 */
class ExtMiniAndEdgeOverlay(
    private val context: Context,
    private val state: ExtFreeformTaskState,
    private val callbacks: Callbacks,
) {
    interface Callbacks {
        fun onMiniMove(state: ExtFreeformTaskState, x: Float, y: Float)
        fun onMiniMoveEnd(state: ExtFreeformTaskState, rawX: Float, rawY: Float, vx: Float, vy: Float)
        fun onMiniSingleTap(state: ExtFreeformTaskState)
        /** 长按直接回到全屏。 */
        fun onMiniLongPress(state: ExtFreeformTaskState)
        /** 向上甩出屏幕，[vy] 单位是像素每秒。 */
        fun onMiniDismiss(state: ExtFreeformTaskState, vy: Float)
        fun onEdgeTap(state: ExtFreeformTaskState)
    }

    private val windowManager = context.getSystemService(WindowManager::class.java)
    private val handler = Handler(Looper.getMainLooper())
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private val isDark: Boolean
        get() =
            (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
                Configuration.UI_MODE_NIGHT_YES

    private var miniView: View? = null
    private var miniLp: WindowManager.LayoutParams? = null
    private var edgeView: View? = null
    private var edgeLp: WindowManager.LayoutParams? = null
    private var bubbleView: View? = null
    private var bubbleLp: WindowManager.LayoutParams? = null

    /** 正在最近任务里，贴边标签和气泡先收起。 */
    private var edgeHidden = false
    private var lastScreenW = 0
    private var miniLongPressed = false

    private val hideBubbleRunnable = Runnable {
        removeViewSafe(bubbleView)
        bubbleView = null
    }

    private val miniLongPress = Runnable {
        val view = miniView ?: return@Runnable
        miniLongPressed = true
        view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        callbacks.onMiniLongPress(state)
    }

    private fun runOnMain(action: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            action()
        } else {
            handler.post(action)
        }
    }

    private fun removeViewSafe(view: View?) {
        if (view == null) return
        try {
            windowManager?.removeViewImmediate(view)
        } catch (_: Exception) {
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    fun update(@Suppress("UNUSED_PARAMETER") t: SurfaceControl.Transaction, screenWidthPx: Int) {
        runOnMain {
            val wm = windowManager ?: return@runOnMain
            lastScreenW = screenWidthPx
            when (state.mode) {
                ExtFreeformMode.MINI -> {
                    if (!state.isTaskVisible) {
                        // 画面已经不在了，触摸层也要撤，否则屏幕上会有一块点不动的区域
                        hideAllInternal()
                        return@runOnMain
                    }
                    removeViewSafe(edgeView)
                    edgeView = null
                    removeViewSafe(bubbleView)
                    bubbleView = null

                    val w = state.drawWidth
                    val h = state.drawHeight
                    val lp =
                        miniLp ?: createLp(w, h, "ExtMiniTouch#${state.taskId}").also { miniLp = it }
                    lp.width = w
                    lp.height = h
                    lp.x = state.drawX
                    lp.y = state.drawY
                    val existing = miniView
                    if (existing == null) {
                        val created = buildMiniTouchView()
                        try {
                            wm.addView(created, lp)
                            miniView = created
                        } catch (_: Exception) {
                        }
                    } else {
                        try {
                            wm.updateViewLayout(existing, lp)
                        } catch (_: Exception) {
                        }
                    }
                }
                ExtFreeformMode.EDGE -> {
                    removeMiniView()
                    if (!edgeHidden) showOrMoveEdgeTab(wm)
                }
                else -> hideAllInternal()
            }
        }
    }

    private fun showOrMoveEdgeTab(wm: WindowManager) {
        val tabW = ExtFreeformConfig.dpPx(context, ExtFreeformConfig.EDGE_TAB_WIDTH_DP)
        val tabH = ExtFreeformConfig.dpPx(context, ExtFreeformConfig.EDGE_TAB_HEIGHT_DP)
        val onLeft = state.edgeSide == ExtEdgeSide.LEFT
        val tabX = if (onLeft) 0 else lastScreenW - tabW
        val tabY = state.edgeY.toInt()
        val existing = edgeView
        val lp =
            edgeLp ?: createLp(tabW, tabH, "ExtEdgeTab#${state.taskId}").also { edgeLp = it }
        // 画面滑出时每帧都会走到这里，位置没变就不用更新窗口
        if (existing != null && lp.x == tabX && lp.y == tabY) return
        lp.width = tabW
        lp.height = tabH
        lp.x = tabX
        lp.y = tabY
        if (existing != null) {
            try {
                wm.updateViewLayout(existing, lp)
            } catch (_: Exception) {
            }
            return
        }
        val tab = buildEdgeTabView()
        // 标签从屏幕边滑进来，接上画面滑出去的动作
        val host = FrameLayout(context).apply { addView(tab, FrameLayout.LayoutParams(tabW, tabH)) }
        try {
            wm.addView(host, lp)
            edgeView = host
        } catch (_: Exception) {
            return
        }
        tab.translationX = if (onLeft) -tabW.toFloat() else tabW.toFloat()
        tab.animate()
            .translationX(0f)
            .setStartDelay(EDGE_TAB_ENTER_DELAY_MS)
            .setDuration(EDGE_TAB_ENTER_MS)
            .setInterpolator(PathInterpolator(0.2f, 0.9f, 0.2f, 1f))
            .start()
    }

    /** 进入最近任务时收起贴边标签，离开后再放回来。 */
    fun setEdgeHidden(hidden: Boolean) {
        runOnMain {
            if (edgeHidden == hidden) return@runOnMain
            edgeHidden = hidden
            if (state.mode != ExtFreeformMode.EDGE) return@runOnMain
            if (!hidden) {
                windowManager?.let { showOrMoveEdgeTab(it) }
                return@runOnMain
            }
            handler.removeCallbacks(hideBubbleRunnable)
            removeViewSafe(bubbleView)
            bubbleView = null
            val tab = edgeView ?: return@runOnMain
            edgeView = null
            // 用新的参数对象，淡出时再次显示也互不影响
            edgeLp = null
            tab.animate()
                .alpha(0f)
                .setDuration(EDGE_TAB_EXIT_MS)
                .withEndAction { removeViewSafe(tab) }
                .start()
        }
    }

    private fun removeMiniView() {
        handler.removeCallbacks(miniLongPress)
        removeViewSafe(miniView)
        miniView = null
    }

    fun showMessageBubble(sender: String?, text: String?, screenWidthPx: Int) {
        if (state.mode != ExtFreeformMode.EDGE) return
        val content = text?.trim().orEmpty()
        if (content.isEmpty()) return
        runOnMain {
            val wm = windowManager ?: return@runOnMain
            if (edgeHidden) return@runOnMain
            removeViewSafe(bubbleView)
            bubbleView = null

            val maxW = ExtFreeformConfig.dpPx(context, ExtFreeformConfig.EDGE_BUBBLE_MAX_WIDTH_DP)
            val bubbleH = ExtFreeformConfig.dpPx(context, 56f)
            val tabW = ExtFreeformConfig.dpPx(context, ExtFreeformConfig.EDGE_TAB_WIDTH_DP)
            val gap = ExtFreeformConfig.dpPx(context, ExtFreeformConfig.EDGE_BUBBLE_GAP_DP)
            val sheetBg =
                if (isDark) ExtFreeformConfig.COLOR_SHEET_DARK else ExtFreeformConfig.COLOR_SHEET_LIGHT
            val primaryText =
                if (isDark) ExtFreeformConfig.COLOR_TEXT_DARK else ExtFreeformConfig.COLOR_TEXT_LIGHT
            val secondaryText = if (isDark) 0xFFA2A8B3.toInt() else 0xFF626872.toInt()
            val outline =
                if (isDark) ExtFreeformConfig.COLOR_OUTLINE_DARK else ExtFreeformConfig.COLOR_OUTLINE_LIGHT

            val bubble = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                val padH = ExtFreeformConfig.dpPx(context, 16f)
                val padV = ExtFreeformConfig.dpPx(context, 8f)
                setPadding(padH, padV, padH, padV)
                background = GradientDrawable().apply {
                    setColor(sheetBg)
                    cornerRadius = ExtFreeformConfig.dp(context, ExtFreeformConfig.MINI_CORNER_RADIUS_DP)
                    setStroke(
                        ExtFreeformConfig.dpPx(context, ExtFreeformConfig.STROKE_WIDTH_DP)
                            .coerceAtLeast(1),
                        outline,
                    )
                }
                if (!sender.isNullOrBlank()) {
                    addView(TextView(context).apply {
                        this.text = sender
                        textSize = 13f
                        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                        setTextColor(secondaryText)
                        maxLines = 1
                        ellipsize = TextUtils.TruncateAt.END
                    })
                }
                addView(TextView(context).apply {
                    this.text = content
                    textSize = 14f
                    setTextColor(primaryText)
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                })
                setOnClickListener {
                    handler.removeCallbacks(hideBubbleRunnable)
                    removeViewSafe(bubbleView)
                    bubbleView = null
                    callbacks.onEdgeTap(state)
                }
            }
            val bx =
                if (state.edgeSide == ExtEdgeSide.LEFT) {
                    tabW + gap
                } else {
                    screenWidthPx - tabW - gap - maxW
                }
            val by = state.edgeY.toInt()
            val lp =
                createLp(maxW, bubbleH, "ExtEdgeBubble#${state.taskId}").apply {
                    x = bx
                    y = by
                }
            bubbleLp = lp
            try {
                wm.addView(bubble, lp)
                bubbleView = bubble
            } catch (_: Exception) {
            }
            handler.removeCallbacks(hideBubbleRunnable)
            handler.postDelayed(hideBubbleRunnable, ExtFreeformConfig.EDGE_BUBBLE_DURATION_MS)
        }
    }

    private fun hideAllInternal() {
        handler.removeCallbacks(hideBubbleRunnable)
        removeMiniView()
        removeViewSafe(edgeView)
        edgeView = null
        removeViewSafe(bubbleView)
        bubbleView = null
    }

    fun release() {
        runOnMain { hideAllInternal() }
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

    @SuppressLint("ClickableViewAccessibility")
    private fun buildMiniTouchView(): View {
        val view = View(context).apply { setBackgroundColor(Color.TRANSPARENT) }
        var downRawX = 0f
        var downRawY = 0f
        var startX = 0f
        var startY = 0f
        var dragging = false
        var tracker: VelocityTracker? = null
        view.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = event.rawX
                    downRawY = event.rawY
                    startX = state.x
                    startY = state.y
                    dragging = false
                    miniLongPressed = false
                    handler.removeCallbacks(miniLongPress)
                    handler.postDelayed(
                        miniLongPress,
                        ViewConfiguration.getLongPressTimeout().toLong(),
                    )
                    tracker?.recycle()
                    tracker = VelocityTracker.obtain().also { it.addMovement(event) }
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    tracker?.addMovement(event)
                    val dx = event.rawX - downRawX
                    val dy = event.rawY - downRawY
                    if (!dragging &&
                        !miniLongPressed &&
                        (abs(dx) > touchSlop || abs(dy) > touchSlop)
                    ) {
                        dragging = true
                        handler.removeCallbacks(miniLongPress)
                    }
                    if (dragging) {
                        callbacks.onMiniMove(state, startX + dx, startY + dy)
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    handler.removeCallbacks(miniLongPress)
                    val canceled = event.actionMasked == MotionEvent.ACTION_CANCEL
                    tracker?.addMovement(event)
                    tracker?.computeCurrentVelocity(1000)
                    val vx = tracker?.xVelocity ?: 0f
                    val vy = tracker?.yVelocity ?: 0f
                    tracker?.recycle()
                    tracker = null
                    if (!dragging) {
                        // 松手就恢复，不等双击
                        if (!canceled && !miniLongPressed) {
                            view.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                            callbacks.onMiniSingleTap(state)
                        }
                    } else if (canceled) {
                        // 被系统打断时只停到角落，不贴边也不甩出去
                        callbacks.onMiniMoveEnd(state, startX + state.visualWidth / 2f, startY, 0f, 0f)
                    } else {
                        val density = context.resources.displayMetrics.density
                        if (event.rawY - downRawY < -ExtFreeformConfig.dp(context, 72f) ||
                            vy / density < -ExtFreeformConfig.FLING_THRESHOLD_DP_PER_SEC
                        ) {
                            callbacks.onMiniDismiss(state, vy)
                        } else {
                            callbacks.onMiniMoveEnd(state, event.rawX, event.rawY, vx, vy)
                        }
                    }
                    true
                }
                else -> false
            }
        }
        return view
    }

    private fun buildEdgeTabView(): View {
        val radius = ExtFreeformConfig.dp(context, ExtFreeformConfig.MINI_CORNER_RADIUS_DP)
        val stroke = ExtFreeformConfig.dpPx(context, ExtFreeformConfig.STROKE_WIDTH_DP).coerceAtLeast(1)
        val radii = if (state.edgeSide == ExtEdgeSide.LEFT) {
            floatArrayOf(0f, 0f, radius, radius, radius, radius, 0f, 0f)
        } else {
            floatArrayOf(radius, radius, 0f, 0f, 0f, 0f, radius, radius)
        }
        val root = FrameLayout(context).apply {
            background = GradientDrawable().apply {
                setColor(ExtFreeformConfig.COLOR_EDGE_TAB)
                cornerRadii = radii
                setStroke(stroke, ExtFreeformConfig.COLOR_OUTLINE_DARK)
            }
            setOnClickListener {
                performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                callbacks.onEdgeTap(state)
            }
        }
        val iconSize = ExtFreeformConfig.dpPx(context, ExtFreeformConfig.EDGE_TAB_ICON_DP)
        val iconView = ImageView(context).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    outline.setRoundRect(
                        0,
                        0,
                        view.width,
                        view.height,
                        ExtFreeformConfig.dp(context, ExtFreeformConfig.EDGE_TAB_ICON_RADIUS_DP),
                    )
                }
            }
            clipToOutline = true
            state.packageName?.let { pkg ->
                try {
                    setImageDrawable(context.packageManager.getApplicationIcon(pkg))
                } catch (_: PackageManager.NameNotFoundException) {
                    // 忽略已卸载包。
                }
            }
        }
        root.addView(iconView, FrameLayout.LayoutParams(iconSize, iconSize, Gravity.CENTER))
        return root
    }

    private companion object {
        const val EDGE_TAB_ENTER_DELAY_MS = 90L
        const val EDGE_TAB_ENTER_MS = 240L
        const val EDGE_TAB_EXIT_MS = 120L
    }
}
