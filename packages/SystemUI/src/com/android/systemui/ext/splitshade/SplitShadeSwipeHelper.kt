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

package com.android.systemui.ext.splitshade

import android.animation.ValueAnimator
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowInsets
import androidx.dynamicanimation.animation.FloatValueHolder
import androidx.dynamicanimation.animation.SpringAnimation
import androidx.dynamicanimation.animation.SpringForce
import com.android.systemui.ext.ui.ExtHaptics
import kotlin.math.abs
import kotlin.math.max

/**
 * 解锁态通知中心（progress = 0）与控制中心（progress = 1）之间的左右横滑切换。
 *
 * 弹簧参数与速度分界对齐主仓库 docs/视觉规范.md：
 * - 切到控制中心（展开）：阻尼比 0.80，刚度 204
 * - 切回通知中心（收起）：阻尼比 0.90，刚度 305
 * - 快速滑动判定阈值：300 dp/s
 */
class SplitShadeSwipeHelper(
    private val panelView: View,
    private val host: Host,
) {
    /** 由 NotificationPanelViewController 提供，避免跨包访问 shade 包内私有方法。 */
    interface Host {
        fun isEligible(): Boolean

        fun isQsExpanded(): Boolean

        fun getNotificationView(): View?

        fun getQsFrame(): View?

        fun isBlockedByNotification(rawX: Float, rawY: Float): Boolean

        fun cancelNotificationLongPress()

        fun onSwitchStart()

        fun onSwitchProgressChanged()

        fun onSwitchFinished(expandQs: Boolean)

        fun onSwitchCanceled()
    }

    private val touchSlop = ViewConfiguration.get(panelView.context).scaledTouchSlop
    private val density = panelView.resources.displayMetrics.density
    private val velocityThresholdPx = VELOCITY_THRESHOLD_DP * density
    private val fallbackEdgePx = FALLBACK_EDGE_DP * density

    private var activePointerId = MotionEvent.INVALID_POINTER_ID
    private var lastDownEventTime = -1L
    private var downX = 0f
    private var downY = 0f
    private var dragStartX = 0f
    private var dragStartProgress = 0f
    private var isDragging = false
    private var blockedOnDown = false
    private var startFromQs = false
    private var crossedMid = false

    private var velocityTracker: VelocityTracker? = null
    private val progressHolder = FloatValueHolder(0f)
    private var spring: SpringAnimation? = null

    fun onInterceptTouchEvent(event: MotionEvent): Boolean {
        if (!SplitShade.enabled) {
            if (isDragging || spring?.isRunning == true || SplitShade.horizontalSwitching) {
                cancel()
            }
            return false
        }

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                lastDownEventTime = event.downTime
                if (spring?.isRunning == true) {
                    // 动画途中按下立即打断并跟手拖动
                    spring?.cancel()
                    spring = null
                    isDragging = true
                    blockedOnDown = false
                    activePointerId = event.getPointerId(0)
                    downX = event.x
                    downY = event.y
                    dragStartX = event.x
                    dragStartProgress = SplitShade.horizontalProgress
                    crossedMid = dragStartProgress >= 0.5f
                    startFromQs = host.isQsExpanded()
                    initVelocityTracker(event)
                    return true
                }

                blockedOnDown = !host.isEligible()
                if (blockedOnDown) return false

                activePointerId = event.getPointerId(0)
                downX = event.x
                downY = event.y
                startFromQs = host.isQsExpanded()

                if (isInBackGestureEdge(event.x)) {
                    blockedOnDown = true
                    return false
                }
                if (!startFromQs && host.isBlockedByNotification(event.rawX, event.rawY)) {
                    blockedOnDown = true
                    return false
                }
                return false
            }

            MotionEvent.ACTION_POINTER_UP -> {
                val upPointer = event.getPointerId(event.actionIndex)
                if (activePointerId == upPointer) {
                    val newIndex = if (event.actionIndex == 0) 1 else 0
                    if (newIndex < event.pointerCount) {
                        activePointerId = event.getPointerId(newIndex)
                        downX = event.getX(newIndex)
                        downY = event.getY(newIndex)
                    }
                }
                return false
            }

            MotionEvent.ACTION_MOVE -> {
                if (isDragging) return true
                if (blockedOnDown) return false

                val index = event.findPointerIndex(activePointerId)
                if (index < 0) return false
                val x = event.getX(index)
                val y = event.getY(index)
                val dx = x - downX
                val dy = y - downY

                if (abs(dy) > touchSlop && abs(dy) >= abs(dx)) {
                    blockedOnDown = true
                    return false
                }
                if (abs(dx) > touchSlop && abs(dx) > abs(dy) * HORIZONTAL_SLOPE_RATIO) {
                    if (!host.isEligible()) {
                        blockedOnDown = true
                        return false
                    }
                    val directedDx = if (panelView.isLayoutRtl) -dx else dx
                    val validDirection =
                        (!startFromQs && directedDx < 0f) || (startFromQs && directedDx > 0f)
                    if (!validDirection) {
                        blockedOnDown = true
                        return false
                    }

                    isDragging = true
                    dragStartX = x
                    dragStartProgress = if (startFromQs) 1f else 0f
                    crossedMid = dragStartProgress >= 0.5f
                    initVelocityTracker(event)
                    host.cancelNotificationLongPress()
                    SplitShade.horizontalSwitching = true
                    SplitShade.horizontalProgress = dragStartProgress
                    host.onSwitchStart()
                    applyVisualProgress(dragStartProgress)
                    return true
                }
                return false
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                blockedOnDown = false
                if (!isDragging) {
                    activePointerId = MotionEvent.INVALID_POINTER_ID
                    recycleVelocityTracker()
                }
                return false
            }
        }
        return false
    }

    fun onTouchEvent(event: MotionEvent): Boolean {
        if (!SplitShade.enabled) {
            if (isDragging || spring?.isRunning == true || SplitShade.horizontalSwitching) {
                cancel()
            }
            return false
        }
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            if (event.downTime != lastDownEventTime) {
                onInterceptTouchEvent(event)
            }
            return isDragging
        }
        if (!isDragging) {
            // 无子视图消费 ACTION_DOWN 时（如空白区域），后续事件直接进 onTouchEvent
            onInterceptTouchEvent(event)
            return isDragging
        }

        when (event.actionMasked) {
            MotionEvent.ACTION_POINTER_UP -> {
                val upPointer = event.getPointerId(event.actionIndex)
                if (activePointerId == upPointer) {
                    val newIndex = if (event.actionIndex == 0) 1 else 0
                    if (newIndex < event.pointerCount) {
                        activePointerId = event.getPointerId(newIndex)
                        dragStartX = event.getX(newIndex)
                        dragStartProgress = SplitShade.horizontalProgress
                    }
                }
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                val index = event.findPointerIndex(activePointerId)
                if (index < 0) return true
                velocityTracker?.addMovement(event)
                val x = event.getX(index)
                val width = panelView.width.coerceAtLeast(1)
                val directedDelta =
                    if (panelView.isLayoutRtl) -(x - dragStartX) else (x - dragStartX)
                val rawProgress = dragStartProgress - directedDelta / width
                val progress = applyOverdrag(rawProgress)
                val nowPastMid = progress >= 0.5f
                if (nowPastMid != crossedMid) {
                    crossedMid = nowPastMid
                    if (nowPastMid) {
                        ExtHaptics.thresholdConfirm(panelView)
                    } else {
                        ExtHaptics.thresholdCancel(panelView)
                    }
                }
                applyVisualProgress(progress)
                return true
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val isCancel = event.actionMasked == MotionEvent.ACTION_CANCEL
                velocityTracker?.addMovement(event)
                velocityTracker?.computeCurrentVelocity(1000)
                val rawVx =
                    if (activePointerId != MotionEvent.INVALID_POINTER_ID) {
                        velocityTracker?.getXVelocity(activePointerId) ?: 0f
                    } else {
                        0f
                    }
                val directedVx = if (panelView.isLayoutRtl) -rawVx else rawVx
                val width = panelView.width.coerceAtLeast(1)
                val vProgress = -directedVx / width

                val target =
                    when {
                        isCancel -> if (startFromQs) 1f else 0f
                        abs(directedVx) >= velocityThresholdPx -> if (directedVx < 0f) 1f else 0f
                        else -> if (SplitShade.horizontalProgress >= 0.5f) 1f else 0f
                    }
                val startTarget = if (startFromQs) 1f else 0f
                if (!isCancel && target != startTarget && (target == 1f) != crossedMid) {
                    ExtHaptics.thresholdConfirm(panelView)
                }

                isDragging = false
                blockedOnDown = false
                activePointerId = MotionEvent.INVALID_POINTER_ID
                recycleVelocityTracker()
                animateTo(target, vProgress)
                return true
            }
        }
        return true
    }

    /** 面板收起、状态切换或关闭开关时取消进行中的横滑切换并复位视图。 */
    fun cancel() {
        if (!isDragging && spring?.isRunning != true && !SplitShade.horizontalSwitching) return
        spring?.cancel()
        spring = null
        isDragging = false
        blockedOnDown = false
        activePointerId = MotionEvent.INVALID_POINTER_ID
        recycleVelocityTracker()
        resetViews()
        SplitShade.horizontalSwitching = false
        host.onSwitchCanceled()
    }

    private fun animateTo(target: Float, startVelocityProgress: Float) {
        if (!ValueAnimator.areAnimatorsEnabled()) {
            finish(target == 1f)
            return
        }
        val expandQs = target == 1f
        val startValue = SplitShade.horizontalProgress * SPRING_SCALE
        val finalValue = target * SPRING_SCALE
        progressHolder.value = startValue

        val anim =
            SpringAnimation(progressHolder).apply {
                setMinimumVisibleChange(1f)
                setStartVelocity(startVelocityProgress * SPRING_SCALE)
                this.spring =
                    SpringForce(finalValue).apply {
                        if (expandQs) {
                            dampingRatio = OPEN_DAMPING
                            stiffness = OPEN_STIFFNESS
                        } else {
                            dampingRatio = CLOSE_DAMPING
                            stiffness = CLOSE_STIFFNESS
                        }
                    }
                addUpdateListener { _, value, _ ->
                    applyVisualProgress(value / SPRING_SCALE)
                }
                addEndListener { _, canceled, _, _ ->
                    this@SplitShadeSwipeHelper.spring = null
                    if (!canceled) {
                        finish(expandQs)
                    }
                }
            }
        spring = anim
        anim.start()
    }

    private fun applyVisualProgress(progress: Float) {
        SplitShade.horizontalProgress = progress
        val clamped = progress.coerceIn(0f, 1f)
        val dir = if (panelView.isLayoutRtl) -1f else 1f
        val slide = panelView.width * SLIDE_FRACTION

        host.getNotificationView()?.let { notifView ->
            notifView.translationX = -dir * progress * slide
            notifView.transitionAlpha = (1f - clamped * 1.4f).coerceIn(0f, 1f)
            val scale = 1f - DEPTH_SCALE * clamped
            notifView.scaleX = scale
            notifView.scaleY = scale
        }

        host.getQsFrame()?.let { qsFrame ->
            qsFrame.translationX = dir * (1f - progress) * slide
            qsFrame.transitionAlpha = ((clamped - 0.15f) / 0.85f).coerceIn(0f, 1f)
            val scale = (1f - DEPTH_SCALE) + DEPTH_SCALE * clamped
            qsFrame.scaleX = scale
            qsFrame.scaleY = scale
        }

        host.onSwitchProgressChanged()
    }

    private fun applyOverdrag(raw: Float): Float =
        when {
            raw < 0f -> (raw * OVERDRAG_FACTOR).coerceAtLeast(-MAX_OVERDRAG)
            raw > 1f -> (1f + (raw - 1f) * OVERDRAG_FACTOR).coerceAtMost(1f + MAX_OVERDRAG)
            else -> raw
        }

    private fun finish(expandQs: Boolean) {
        resetViews()
        SplitShade.horizontalSwitching = false
        SplitShade.horizontalProgress = if (expandQs) 1f else 0f
        host.onSwitchFinished(expandQs)
    }

    private fun resetViews() {
        host.getNotificationView()?.let { notifView ->
            notifView.translationX = 0f
            notifView.transitionAlpha = 1f
            notifView.scaleX = 1f
            notifView.scaleY = 1f
        }

        host.getQsFrame()?.let { qsFrame ->
            qsFrame.translationX = 0f
            qsFrame.transitionAlpha = 1f
            qsFrame.scaleX = 1f
            qsFrame.scaleY = 1f
        }
    }

    private fun isInBackGestureEdge(x: Float): Boolean {
        val width = panelView.width
        if (width <= 0) return false
        val insets = panelView.rootWindowInsets?.getInsets(WindowInsets.Type.systemGestures())
        val leftEdge = max(insets?.left?.toFloat() ?: 0f, fallbackEdgePx)
        val rightEdge = max(insets?.right?.toFloat() ?: 0f, fallbackEdgePx)
        return x < leftEdge || x > width - rightEdge
    }

    private fun initVelocityTracker(event: MotionEvent) {
        recycleVelocityTracker()
        velocityTracker = VelocityTracker.obtain().also { it.addMovement(event) }
    }

    private fun recycleVelocityTracker() {
        velocityTracker?.recycle()
        velocityTracker = null
    }

    companion object {
        private const val VELOCITY_THRESHOLD_DP = 300f
        private const val FALLBACK_EDGE_DP = 24f
        private const val HORIZONTAL_SLOPE_RATIO = 1.5f
        private const val SLIDE_FRACTION = 0.35f
        private const val OVERDRAG_FACTOR = 0.15f
        private const val MAX_OVERDRAG = 0.08f
        private const val DEPTH_SCALE = 0.04f
        private const val SPRING_SCALE = 1000f
        private const val OPEN_DAMPING = 0.80f
        private const val OPEN_STIFFNESS = 204f
        private const val CLOSE_DAMPING = 0.90f
        private const val CLOSE_STIFFNESS = 305f
    }
}
